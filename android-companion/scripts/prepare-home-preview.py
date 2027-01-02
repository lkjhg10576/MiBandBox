#!/usr/bin/env python3
"""从手环端真源生成 Android 预览资源与几何参数。

输入真源：
  - src/data/apps.js（53 个工具目录、顺序、名称、图标）
  - src/utils/homeTools.js（SETTINGS_TILE / buildFavTile 图标）
  - src/common/icons/*.png（原始工具图标 + fav.png + settings.png）
  - src/common/images/homeGlow.png（首页氛围光 PNG）
  - src/pages/home/home.ux & src/components/PageHead.ux（基线 CSS）
  - profiles/{band9,band10,pro336,rw432,watch466,watch466_41,watch480}.json（七套设备配置）

输出产物：
  - android-companion/app/src/main/assets/home_preview/icons/*.png
  - android-companion/app/src/main/assets/home_preview/homeGlow.png
  - android-companion/app/src/main/assets/home_preview/homeGlowCircle.png
  - android-companion/app/src/main/java/com/lkjhg/bandbox/feature/homelayout/HomePreviewCatalogData.kt

用法：
  python3 android-companion/scripts/prepare-home-preview.py
  python3 android-companion/scripts/prepare-home-preview.py --check
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID_DIR = ROOT / "android-companion"
OUT_ASSETS = ANDROID_DIR / "app" / "src" / "main" / "assets" / "home_preview"
OUT_ICONS = OUT_ASSETS / "icons"
OUT_GLOW = OUT_ASSETS / "homeGlow.png"
OUT_GLOW_CIRCLE = OUT_ASSETS / "homeGlowCircle.png"
OUT_KT = (
    ANDROID_DIR
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "lkjhg"
    / "bandbox"
    / "feature"
    / "homelayout"
    / "HomePreviewCatalogData.kt"
)

TARGET_PROFILES = ["band9", "band10", "pro336", "rw432", "watch466", "watch466_41", "watch480"]

# 外观展示名（仅作回退，实际连接时优先使用手环上报的设备名）。
PROFILE_LABELS = {
    "band9": "小米手环 9",
    "band10": "小米手环 10 / 11",
    "pro336": "小米手环 9 / 10 Pro",
    "rw432": "REDMI Watch 5 / 6",
    "watch466": "小米手表 S3 / S4 / S4 Sport",
    "watch466_41": "小米手表 S4 / S5 41mm",
    "watch480": "小米手表 S5 46mm",
}


def load_watch_apps() -> list[dict]:
    script = (
        "import apps from './src/data/apps.js';"
        "console.log(JSON.stringify(apps));"
    )
    res = subprocess.run(
        ["node", "--input-type=module", "-e", script],
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
    )
    data = json.loads(res.stdout.strip())
    if not isinstance(data, list) or len(data) == 0:
        raise RuntimeError("无法读取 src/data/apps.js")
    return data


def apply_replacements(text: str, pairs: list[list[str]]) -> str:
    out = text
    for pair in pairs:
        if len(pair) != 2:
            raise RuntimeError(f"非法替换对：{pair!r}")
        find, repl = pair
        if find not in out:
            raise RuntimeError(f"替换对未命中基线：{find!r}")
        out = out.replace(find, repl)
    return out


def extract_css_block(ux_text: str, selector: str) -> str:
    style_m = re.search(r"<style>([\s\S]*?)</style>", ux_text)
    if not style_m:
        raise RuntimeError("缺少 <style> 段")
    css = re.sub(r"/\*[\s\S]*?\*/", "", style_m.group(1))
    pat = re.escape(selector) + r"\s*\{([^}]*)\}"
    m = re.search(pat, css)
    if not m:
        raise RuntimeError(f"找不到 CSS 选择器：{selector}")
    return m.group(1)


def css_px(block: str, prop: str, default: int | None = None) -> int:
    m = re.search(rf"(?<![\w-]){re.escape(prop)}\s*:\s*(-?\d+(?:\.\d+)?)px", block)
    if not m:
        if default is not None:
            return default
        raise RuntimeError(f"找不到属性 {prop}：{block!r}")
    return int(round(float(m.group(1))))


def css_padding_h(block: str) -> int:
    m = re.search(r"(?<![\w-])padding\s*:\s*([^;]+);", block)
    if not m:
        return 0
    vals = [int(round(float(v.replace("px", "")))) for v in m.group(1).strip().split()]
    if len(vals) == 1:
        return vals[0]
    if len(vals) == 2:
        return vals[1]
    if len(vals) == 4:
        return vals[1]
    return vals[0]


def css_margin_all(block: str) -> tuple[int, int, int, int]:
    m = re.search(r"(?<![\w-])margin\s*:\s*([^;]+);", block)
    if not m:
        return (0, 0, 0, 0)
    vals = [int(round(float(v.replace("px", "")))) for v in m.group(1).strip().split()]
    if len(vals) == 1:
        return (vals[0], vals[0], vals[0], vals[0])
    if len(vals) == 2:
        return (vals[0], vals[1], vals[0], vals[1])
    if len(vals) == 4:
        return (vals[0], vals[1], vals[2], vals[3])
    return (0, 0, 0, 0)


def css_padding_top(block: str) -> int:
    m = re.search(r"(?<![\w-])padding-top\s*:\s*(\d+(?:\.\d+)?)px", block)
    if m:
        return int(round(float(m.group(1))))
    m2 = re.search(r"(?<![\w-])padding\s*:\s*([^;]+);", block)
    if m2:
        vals = [int(round(float(v.replace("px", "")))) for v in m2.group(1).strip().split()]
        return vals[0]
    return 0


def parse_profile_spec(profile_id: str, home_base: str, ph_base: str) -> dict:
    p_data = json.loads((ROOT / "profiles" / f"{profile_id}.json").read_text("utf-8"))
    files = p_data.get("files", {})
    home_src = apply_replacements(home_base, files.get("src/pages/home/home.ux", []))
    ph_src = apply_replacements(ph_base, files.get("src/components/PageHead.ux", []))

    screen = p_data["screen"]
    home_layout = p_data["layout"]["home"]

    ph_clock = extract_css_block(ph_src, ".phClockBig")
    ph_title = extract_css_block(ph_src, ".phTitleBig")

    today = extract_css_block(home_src, ".today")
    today_top = extract_css_block(home_src, ".todayTop")
    date_b = extract_css_block(home_src, ".date")
    go_b = extract_css_block(home_src, ".go")
    event_b = extract_css_block(home_src, ".event")
    delta_b = extract_css_block(home_src, ".delta")

    apps_pg = extract_css_block(home_src, ".appsPg")
    apps_pg_up = extract_css_block(home_src, ".appsPgUp")

    pager = extract_css_block(home_src, ".pager")
    pager_top = extract_css_block(home_src, ".pagerTop")
    pager_top_up = extract_css_block(home_src, ".pagerTopUp")
    pg_btn = extract_css_block(home_src, ".pgBtn")
    pg_arr = extract_css_block(home_src, ".pgArr")
    pg_num = extract_css_block(home_src, ".pgNum")

    list_apps = extract_css_block(home_src, ".listApps")
    grid_list = extract_css_block(home_src, ".gridList")
    grid_row = extract_css_block(home_src, ".gridRow")
    grid_pad = extract_css_block(home_src, ".gridPad")
    cell = extract_css_block(home_src, ".cell")
    cell2 = extract_css_block(home_src, ".cell2")
    icon_b = extract_css_block(home_src, ".icon")
    name_b = extract_css_block(home_src, ".name")

    row_cell = extract_css_block(home_src, ".rowCell")
    row_icon = extract_css_block(home_src, ".rowIcon")
    row_name = extract_css_block(home_src, ".rowName")
    list_pad = extract_css_block(home_src, ".listPad")

    cols = int(home_layout["cols"])
    shape = str(screen["shape"])
    is_circle = shape == "circle"
    safe = p_data.get("layout", {}).get("safe", {})
    mask = screen.get("mask", {})
    # 2 列机型（band9/band10）双栏使用 .cell；3 列机型（pro336/rw432）双栏使用 .cell2。
    dual_cell = cell if cols == 2 else cell2
    dual_margin = css_margin_all(dual_cell)
    row_margin = css_margin_all(row_cell)

    pager_c = extract_css_block(home_src, ".pagerC")
    pg_btn_c = extract_css_block(home_src, ".pgBtnC")
    pg_num_c = extract_css_block(home_src, ".pgNumC")

    return {
        "id": profile_id,
        "label": PROFILE_LABELS[profile_id],
        "screenW": int(screen["w"]),
        "screenH": int(screen["h"]),
        "shape": shape,
        "capRadius": int(screen.get("cap", 0)),
        "defaultCols": cols,
        "homeRowH": int(home_layout["rowH"]),
        "homePadBottom": int(home_layout["padBottom"]),
        "defaultLowPerf": profile_id == "band9",
        "isCircle": is_circle,
        "maskCx": int(mask.get("cx", int(screen["w"]) // 2)) if is_circle else 0,
        "maskCy": int(mask.get("cy", int(screen["h"]) // 2)) if is_circle else 0,
        "maskR": int(mask.get("r", min(int(screen["w"]), int(screen["h"])) // 2)) if is_circle else 0,
        "contentTop": int(safe.get("contentTop", 92)),
        "contentBottom": int(safe.get("contentBottom", 466)),
        "circlePageSize": int(home_layout.get("circlePageSize", 8)) if is_circle else 8,
        "circleRows": [int(x) for x in home_layout.get("circleRows", [])] if is_circle else [],
        "circleCellW": int(home_layout.get("circleCellW", 0)) if is_circle else 0,
        "circlePagerLeft": css_px(pager_c, "left", 0) if is_circle else 0,
        "circlePagerTop": css_px(pager_c, "top", 0) if is_circle else 0,
        "circlePagerW": css_px(pager_c, "width", 0) if is_circle else 0,
        "circlePagerH": css_px(pager_c, "height", 40) if is_circle else 40,
        "circlePagerBtnW": css_px(pg_btn_c, "width", 0) if is_circle else 0,
        "circlePgNumLeft": css_px(pg_num_c, "left", 0) if is_circle else 0,
        "circlePgNumTop": css_px(pg_num_c, "top", 0) if is_circle else 0,
        "circlePgNumW": css_px(pg_num_c, "width", 120) if is_circle else 120,
        "circlePgNumH": css_px(pg_num_c, "height", 28) if is_circle else 28,
        "circlePgNumFont": css_px(pg_num_c, "font-size", 21) if is_circle else 21,
        "circleListLeft": css_px(list_apps, "left", 0) if is_circle else 0,
        # PageHead big mode
        "clockTop": css_px(ph_clock, "top"),
        "clockH": css_px(ph_clock, "height"),
        "clockFont": css_px(ph_clock, "font-size"),
        "titleTop": css_px(ph_title, "top"),
        "titleH": css_px(ph_title, "height"),
        "titleFont": css_px(ph_title, "font-size"),
        # Today card
        "todayLeft": css_px(today, "left"),
        "todayTop": css_px(today, "top"),
        "todayW": css_px(today, "width"),
        "todayH": css_px(today, "height"),
        "todayRadius": css_px(today, "border-radius"),
        "todayPadV": css_padding_top(today),
        "todayPadH": css_padding_h(today),
        "todayTopH": css_px(today_top, "height"),
        "todayDateFont": css_px(date_b, "font-size"),
        "todayGoFont": css_px(go_b, "font-size"),
        "todayEventH": css_px(event_b, "height"),
        "todayEventFont": css_px(event_b, "font-size"),
        "todayDeltaH": css_px(delta_b, "height"),
        "todayDeltaFont": css_px(delta_b, "font-size"),
        # Pager bar
        "pagerLeft": css_px(pager, "left"),
        "pagerTop": css_px(pager_top, "top"),
        "pagerTopUp": css_px(pager_top_up, "top"),
        "pagerW": css_px(pager, "width"),
        "pagerH": css_px(pager, "height"),
        "pagerBtnW": css_px(pg_btn, "width"),
        "pagerBtnH": css_px(pg_btn, "height"),
        "pagerBtnRadius": css_px(pg_btn, "border-radius"),
        "pagerArrFont": css_px(pg_arr, "font-size"),
        "pagerNumW": css_px(pg_num, "width"),
        "pagerNumFont": css_px(pg_num, "font-size"),
        "pagerNumOffsetY": css_px(pg_num, "top", 0),
        # List viewport
        "listTop": css_px(apps_pg, "top"),
        "listH": css_px(apps_pg, "height"),
        "listTopUp": css_px(apps_pg_up, "top"),
        "listHUp": css_px(apps_pg_up, "height"),
        # Dual grid (grid on 2-col / grid2 on 3-col)
        "gridPadH": css_padding_h(grid_list),
        "gridRowH": css_px(grid_row, "height"),
        "gridPadBottom": css_px(grid_pad, "height"),
        "cellW": css_px(dual_cell, "width"),
        "cellH": css_px(dual_cell, "height"),
        "cellMargin": dual_margin[0],
        "cellRadius": css_px(dual_cell, "border-radius"),
        "cellPadTop": css_padding_top(dual_cell),
        "cellIconSize": css_px(icon_b, "width"),
        "cellNameW": css_px(name_b, "width"),
        "cellNameH": css_px(name_b, "height"),
        "cellNameFont": css_px(name_b, "font-size"),
        # Single list
        "listPadH": css_padding_h(list_apps),
        "rowW": css_px(row_cell, "width"),
        "rowH": css_px(row_cell, "height"),
        "rowGap": row_margin[2],
        "rowRadius": css_px(row_cell, "border-radius"),
        "rowPadH": css_padding_h(row_cell),
        "rowIconSize": css_px(row_icon, "width"),
        "rowIconGap": css_px(row_icon, "margin-right"),
        "rowNameFont": css_px(row_name, "font-size"),
        "listPadBottom": css_px(list_pad, "height"),
    }


def kt_str(s: str) -> str:
    return (
        '"'
        + s.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("\n", "\\n")
        .replace("$", "\\$")
        + '"'
    )


def build_kt(apps: list[dict], specs: list[dict]) -> str:
    lines: list[str] = [
        "// 自动生成文件，勿手改。",
        "// 真源：src/data/apps.js、src/utils/homeTools.js、src/pages/home/home.ux、",
        "//       src/components/PageHead.ux 与 profiles/{band9,band10,pro336,rw432,watch466,watch466_41,watch480}.json。",
        "// 重新生成：python3 android-companion/scripts/prepare-home-preview.py",
        "package com.lkjhg.bandbox.feature.homelayout",
        "",
        "/** 单个手环工具的本地元数据（图标资源位于 assets/home_preview/icons/）。 */",
        "data class WatchToolMeta(",
        "    val id: String,",
        "    val name: String,",
        "    val desc: String,",
        "    val iconAsset: String,",
        ")",
        "",
        "/** 手环主页某套设备配置的物化几何参数（单位：手环 CSS px，1:1 对应实际布局）。 */",
        "data class WatchProfileSpec(",
        "    val id: String,",
        "    val label: String,",
        "    val screenW: Int,",
        "    val screenH: Int,",
        "    val shape: String,",
        "    val capRadius: Int,",
        "    val defaultCols: Int,",
        "    val homeRowH: Int,",
        "    val homePadBottom: Int,",
        "    val defaultLowPerf: Boolean,",
        "    val isCircle: Boolean = false,",
        "    val maskCx: Int = 0,",
        "    val maskCy: Int = 0,",
        "    val maskR: Int = 0,",
        "    val contentTop: Int = 92,",
        "    val contentBottom: Int = 466,",
        "    val circlePageSize: Int = 8,",
        "    val circleRows: List<Int> = emptyList(),",
        "    val circleCellW: Int = 0,",
        "    val circlePagerLeft: Int = 0,",
        "    val circlePagerTop: Int = 0,",
        "    val circlePagerW: Int = 0,",
        "    val circlePagerH: Int = 40,",
        "    val circlePagerBtnW: Int = 0,",
        "    val circlePgNumLeft: Int = 0,",
        "    val circlePgNumTop: Int = 0,",
        "    val circlePgNumW: Int = 120,",
        "    val circlePgNumH: Int = 28,",
        "    val circlePgNumFont: Int = 21,",
        "    val circleListLeft: Int = 0,",
        "    val clockTop: Int,",
        "    val clockH: Int,",
        "    val clockFont: Int,",
        "    val titleTop: Int,",
        "    val titleH: Int,",
        "    val titleFont: Int,",
        "    val todayLeft: Int,",
        "    val todayTop: Int,",
        "    val todayW: Int,",
        "    val todayH: Int,",
        "    val todayRadius: Int,",
        "    val todayPadV: Int,",
        "    val todayPadH: Int,",
        "    val todayTopH: Int,",
        "    val todayDateFont: Int,",
        "    val todayGoFont: Int,",
        "    val todayEventH: Int,",
        "    val todayEventFont: Int,",
        "    val todayDeltaH: Int,",
        "    val todayDeltaFont: Int,",
        "    val pagerLeft: Int,",
        "    val pagerTop: Int,",
        "    val pagerTopUp: Int,",
        "    val pagerW: Int,",
        "    val pagerH: Int,",
        "    val pagerBtnW: Int,",
        "    val pagerBtnH: Int,",
        "    val pagerBtnRadius: Int,",
        "    val pagerArrFont: Int,",
        "    val pagerNumW: Int,",
        "    val pagerNumFont: Int,",
        "    val pagerNumOffsetY: Int,",
        "    val listTop: Int,",
        "    val listH: Int,",
        "    val listTopUp: Int,",
        "    val listHUp: Int,",
        "    val gridPadH: Int,",
        "    val gridRowH: Int,",
        "    val gridPadBottom: Int,",
        "    val cellW: Int,",
        "    val cellH: Int,",
        "    val cellMargin: Int,",
        "    val cellRadius: Int,",
        "    val cellPadTop: Int,",
        "    val cellIconSize: Int,",
        "    val cellNameW: Int,",
        "    val cellNameH: Int,",
        "    val cellNameFont: Int,",
        "    val listPadH: Int,",
        "    val rowW: Int,",
        "    val rowH: Int,",
        "    val rowGap: Int,",
        "    val rowRadius: Int,",
        "    val rowPadH: Int,",
        "    val rowIconSize: Int,",
        "    val rowIconGap: Int,",
        "    val rowNameFont: Int,",
        "    val listPadBottom: Int,",
        ")",
        "",
        "object HomePreviewCatalogData {",
        "    const val GLOW_ASSET: String = \"home_preview/homeGlow.png\"",
        "    const val GLOW_CIRCLE_ASSET: String = \"home_preview/homeGlowCircle.png\"",
        "    const val HOME_PAGE_SIZE: Int = 8",
        "    const val MAX_PIN: Int = 4",
        "",
        "    val FAV_TILE: WatchToolMeta = WatchToolMeta(",
        "        id = \"__favtools__\",",
        "        name = \"收藏功能\",",
        "        desc = \"0 个收藏\",",
        "        iconAsset = \"home_preview/icons/fav.png\",",
        "    )",
        "",
        "    val SETTINGS_TILE: WatchToolMeta = WatchToolMeta(",
        "        id = \"__settings__\",",
        "        name = \"设置\",",
        "        desc = \"首页样式 · 关于\",",
        "        iconAsset = \"home_preview/icons/settings.png\",",
        "    )",
        "",
        "    val DEFAULT_TOOLS: List<WatchToolMeta> = listOf(",
    ]

    for app in apps:
        icon_name = os.path.basename(app["icon"])
        lines.append(
            f"        WatchToolMeta({kt_str(app['id'])}, {kt_str(app['name'])}, "
            f"{kt_str(app.get('desc', ''))}, {kt_str('home_preview/icons/' + icon_name)}),"
        )

    lines += [
        "    )",
        "",
        "    val PROFILES: Map<String, WatchProfileSpec> = linkedMapOf(",
    ]

    for s in specs:
        lines.append(f"        {kt_str(s['id'])} to WatchProfileSpec(")
        for k, v in s.items():
            if isinstance(v, bool):
                lit = "true" if v else "false"
            elif isinstance(v, int):
                lit = str(v)
            elif isinstance(v, list):
                lit = "emptyList()" if not v else "listOf(" + ", ".join(str(x) for x in v) + ")"
            else:
                lit = kt_str(v)
            lines.append(f"            {k} = {lit},")
        lines.append("        ),")

    lines += [
        "    )",
        "}",
        "",
    ]
    return "\n".join(lines)


def main() -> int:
    check_mode = "--check" in sys.argv[1:]
    apps = load_watch_apps()
    home_base = (ROOT / "src" / "pages" / "home" / "home.ux").read_text("utf-8")
    ph_base = (ROOT / "src" / "components" / "PageHead.ux").read_text("utf-8")

    specs = [parse_profile_spec(pid, home_base, ph_base) for pid in TARGET_PROFILES]

    # 核对计划里锁定的可视高度（防静默漂移）。
    expected_heights = {
        "band9": (192, 490, 244, 334),
        "band10": (212, 520, 278, 368),
        "pro336": (336, 480, 218, 308),
        "rw432": (432, 514, 278, 368),
        "watch466": (466, 466, 204, 274),
        "watch466_41": (466, 466, 192, 262),
        "watch480": (480, 480, 212, 282),
    }
    for s in specs:
        got = (s["screenW"], s["screenH"], s["listH"], s["listHUp"])
        exp = expected_heights[s["id"]]
        if got != exp:
            raise RuntimeError(f"profile {s['id']} 几何不符：got={got}, expected={exp}")

    icon_sources: dict[str, Path] = {}
    for app in apps:
        rel = app["icon"].lstrip("/")
        src_path = ROOT / "src" / rel
        if not src_path.is_file():
            raise RuntimeError(f"找不到工具图标：{src_path}")
        icon_sources[src_path.name] = src_path
    for extra in ("fav.png", "settings.png"):
        src_path = ROOT / "src" / "common" / "icons" / extra
        if not src_path.is_file():
            raise RuntimeError(f"找不到内置图标：{src_path}")
        icon_sources[extra] = src_path

    glow_src = ROOT / "src" / "common" / "images" / "homeGlow.png"
    if not glow_src.is_file():
        raise RuntimeError(f"找不到氛围光资源：{glow_src}")
    glow_circle_src = ROOT / "src" / "common" / "images" / "homeGlowCircle.png"
    if not glow_circle_src.is_file():
        raise RuntimeError(f"找不到圆屏氛围光资源：{glow_circle_src}")

    kt_content = build_kt(apps, specs)

    if check_mode:
        errors: list[str] = []
        if not OUT_KT.is_file() or OUT_KT.read_text("utf-8") != kt_content:
            errors.append(f"漂移：{OUT_KT.relative_to(ROOT)}")
        if not OUT_GLOW.is_file() or OUT_GLOW.read_bytes() != glow_src.read_bytes():
            errors.append(f"漂移：{OUT_GLOW.relative_to(ROOT)}")
        if not OUT_GLOW_CIRCLE.is_file() or OUT_GLOW_CIRCLE.read_bytes() != glow_circle_src.read_bytes():
            errors.append(f"漂移：{OUT_GLOW_CIRCLE.relative_to(ROOT)}")
        actual_icons = {p.name for p in OUT_ICONS.glob("*.png")} if OUT_ICONS.is_dir() else set()
        expected_icons = set(icon_sources.keys())
        if actual_icons != expected_icons:
            errors.append(f"图标集合不一致：extra={actual_icons - expected_icons}, missing={expected_icons - actual_icons}")
        for name, src_path in sorted(icon_sources.items()):
            dst_path = OUT_ICONS / name
            if not dst_path.is_file() or dst_path.read_bytes() != src_path.read_bytes():
                errors.append(f"图标内容漂移：{name}")
        if errors:
            for e in errors:
                print(f"✗ {e}", file=sys.stderr)
            return 1
        print(f"prepare-home-preview --check: OK（{len(apps)} 工具，{len(icon_sources)} 图标，{len(specs)} 机型）")
        return 0

    if OUT_ICONS.is_dir():
        shutil.rmtree(OUT_ICONS)
    OUT_ICONS.mkdir(parents=True, exist_ok=True)
    for name, src_path in sorted(icon_sources.items()):
        shutil.copy2(src_path, OUT_ICONS / name)
    shutil.copy2(glow_src, OUT_GLOW)
    shutil.copy2(glow_circle_src, OUT_GLOW_CIRCLE)
    OUT_KT.parent.mkdir(parents=True, exist_ok=True)
    OUT_KT.write_text(kt_content, "utf-8")

    print(
        f"prepare-home-preview: 生成 {len(apps)} 个工具、{len(icon_sources)} 张图标、"
        f"{len(specs)} 套机型几何 -> {OUT_KT.relative_to(ROOT)}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
