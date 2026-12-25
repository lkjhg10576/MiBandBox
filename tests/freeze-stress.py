#!/usr/bin/env python3
"""BandBox 整机冻结复现 / 回归压力台（PLAN.md 第二、四、五节）。

可重复运行：起隔离 Vela 模拟器 → 装包 → 种子数据 → 驱动 A~F 组 → 统计**实际收到**
的控件事件数（以界面是否真的变化为准，不把模拟器注入次数当成完成次数）→
采集内存 / 线程 / 振动 / 异常 → 出报告。单次操作 >2s 记异常，>5s 触发故障现场采集。
分页到达页尾的空操作单独计 `edge_noop`（先按 commanded_page/page_count 预判，非边界无变化
再探测反方向），只有双向都无响应才记 `freeze`，健康包默认 240 次翻页 freeze=0、退出 0。

测试组（前置 → BandBox 操作）：
    A  干净启动                    快速翻页（默认 ≥240/轮）
    B  使用四个系统应用             快速翻页 + 工具往返（默认 ≥60/轮）
    C  使用三个第三方快应用         快速翻页（C~F 默认各 ≥3 轮）
    D  使用四个第三方快应用         快速进入工具并返回（≥60/轮）
    E  使用四个第三方快应用         翻页 / 进工具 / 返回混合（≥300/轮）
    F  多轮重复第三方应用使用流程   重复启动、操作、退出 BandBox

第三方快应用只来自 tests/thirdparty/apps.json 登记的独立包名，落在本地忽略目录
.shots/thirdparty/，不打入 BandBox。每个应用实际操作 15~30 秒，经正常返回 / 切回表盘退出；
连续使用期间不重启模拟器、不主动清理后台、不强制回收内存。

依赖仓库本地工具链（tools/ 被 .gitignore 忽略，不随仓库开源）：
    .venv-emu/bin/python tests/freeze-stress.py --profile band10 \
        --rpk beta/BandBox-0.2.3-429/com.lkjhg.bandbox.debug.0.2.3.rpk \
        --thirdparty-dir .shots/thirdparty --label 429 --out .shots/freeze/429

    tests/freeze-stress.py --list                 # 查看机型 / 几何 / AVD
    tests/freeze-stress.py ... --observe-min 35    # 末尾加 35 分钟观察，核对自行恢复
    tests/freeze-stress.py ... --avd Vela_Band9V4  # 覆盖默认 AVD（band9 运行时用 V4、布局用 V5）
"""
import argparse
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from PIL import Image, ImageChops

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))
try:
    import emu as E  # noqa: E402
except Exception as exc:  # pragma: no cover - 缺工具链时给出明确提示
    E = None
    EMU_IMPORT_ERROR = exc

ADB_CANDIDATES = [
    os.path.expanduser("~/.vela/sdk/tools/adb/linux/adb"),
    os.path.expanduser("~/.vela/sdk/tools/adb"),
    "adb",
]
# Vela 模拟器默认在 ~/.vela/vvd 找 AVD；未显式设置时补上，便于并行实例。
if not os.environ.get("ANDROID_AVD_HOME") and os.path.isdir(os.path.expanduser("~/.vela/vvd")):
    os.environ["ANDROID_AVD_HOME"] = os.path.expanduser("~/.vela/vvd")
EMU_BIN = os.path.expanduser("~/.vela/sdk/emulator/linux-x86_64/emulator")
PKG = "com.lkjhg.bandbox"
STORE = "/data/files/%s/bandbox/store.json" % PKG
LAYOUT_FLAG = "/data/files/%s/bandbox/layout.txt" % PKG
PERF_TXT = "/data/files/%s/bandbox/perf.txt" % PKG
# band9 的 @system.storage 镜像（UnQLite）落在这个库；seed 时要清掉，否则旧镜像可能盖过 store.json。
STORAGE_DB = "/data/quickapp/system/%s/usr.db" % PKG

# B 组「四个系统应用」白名单：只认模拟器预装的独立系统包，避免把第三方/其它 BandBox 变体当系统应用。
SYSTEM_APPS = [
    "com.example.calculator.vela",   # 科学计算器
    "com.vela.calculator",           # 计算器
    "com.kugou.xiaomi",              # 酷狗音乐
    "com.ximalaya.wearsmart",        # 喜马拉雅
    "com.xiaomi.smarthome.watch",    # smarthome
    "fistPower",                     # 拳力挑战
    "com.netease.vela",              # 网易云音乐
    "com.watch.qq.vela",             # QQ音乐
    "com.baidu.BaiduMap",            # 百度地图
    "com.tencent.wechatrtos",        # 微信
]

# AVD：band9 默认用 V5（192×490 1:1，可驱动）；运行时验证用 V4 时显式 --avd Vela_Band9V4。
AVD = {
    "band10": "Vela_Band10",
    "pro336": "Vela_BandPro",
    "band9": "Vela_Band9V5",
    "rw432": "Vela_RedmiWatch",
}

# 首页几何：pager 左/宽来自基线 CSS 与 profiles/*.json 的替换对；按钮 64×40，
# pagerTop = 182（目标日卡常驻，默认）/ 92（todayAuto 打开且无目标日）。
# grid_x/row0/pitch 与 tools/shoot-routes.py 一致。
GEO = {
    "band10": dict(w=212, h=520, pager_left=8, pager_w=196, pager_top=182,
                   grid_x=[55, 157], row0=265, pitch=86, cols=2,
                   back=(46, 56), content_top=92, content_bottom=466),
    "pro336": dict(w=336, h=480, pager_left=3, pager_w=330, pager_top=182,
                   grid_x=[58, 168, 278], row0=265, pitch=86, cols=3,
                   back=(46, 56), content_top=92, content_bottom=440),
    "band9": dict(w=192, h=490, pager_left=3, pager_w=186, pager_top=182,
                  grid_x=[50, 143], row0=265, pitch=86, cols=2,
                  back=(46, 56), content_top=92, content_bottom=466),
    "rw432": dict(w=432, h=514, pager_left=8, pager_w=416, pager_top=182,
                  grid_x=[78, 216, 354], row0=266, pitch=88, cols=3,
                  back=(46, 56), content_top=92, content_bottom=500),
}

# 首行工具格（calculator / notebook / fluorescence），往返用它们，避开特殊页。
ROUND_TRIP_TILES = [0, 1, 2]

SEED_QUOTES = ["分页测试第%02d条" % i for i in range(1, 13)]


def count_tools():
    """apps.js 条目数 = 工具总数唯一口径（与 R16 一致）。"""
    try:
        text = (ROOT / "src/data/apps.js").read_text(encoding="utf-8")
        return len(re.findall(r"\{\s*id:\s*'", text))
    except Exception:
        return 50


def adb_bin():
    for c in ADB_CANDIDATES:
        if c == "adb" or os.path.exists(c):
            return c
    raise SystemExit("找不到 adb（检查 ~/.vela/sdk/tools/adb）")


ADB = adb_bin()


def sh(args, timeout=60):
    return subprocess.run(args, capture_output=True, text=True, timeout=timeout)


def adb(*args, timeout=60):
    return sh([ADB, *args], timeout=timeout)


def adb_shell(serial, cmd, timeout=60):
    return adb("-s", serial, "shell", cmd, timeout=timeout)


def connect(grpc_port):
    """连模拟器 gRPC；连不上返回 None（不 sys.exit，便于 --no-launch 复用）。"""
    if E is None:
        raise SystemExit("缺少 tools/emu.py（仓库本地工具链）：%s" % EMU_IMPORT_ERROR)
    try:
        import grpc
        ch = grpc.insecure_channel("localhost:%d" % grpc_port)
        grpc.channel_ready_future(ch).result(timeout=2)
        return E.pbg.EmulatorControllerStub(ch)
    except Exception:
        return None


def shot_bytes(stub):
    fmt = E.pb.ImageFormat(format=E.pb.ImageFormat.PNG)
    img = stub.getScreenshot(fmt, timeout=10)
    return img.image


def to_img(data):
    return Image.open(io.BytesIO(data)).convert("RGB")


def diff_pixels(a, b, box, tol=12):
    """box 内差异像素数（任一通道 > tol）。尺寸不一致返回大数。"""
    if a.size != b.size:
        return 10 ** 9
    ra, rb = a.crop(box), b.crop(box)
    if ra.size != rb.size:
        return 10 ** 9
    raw = ImageChops.difference(ra, rb).tobytes()
    n = 0
    for i in range(0, len(raw), 3):
        if raw[i] > tol or raw[i + 1] > tol or raw[i + 2] > tol:
            n += 1
    return n


def launch_emulator(avd, port, grpc):
    args = [EMU_BIN, "-vela", "-avd", avd, "-port", str(port), "-grpc", str(grpc),
            "-no-window", "-show-kernel", "-qemu", "-read-only",
            "-device", "virtio-snd,bus=virtio-mmio-bus.2",
            "-allow-host-audio", "-semihosting", "-smp", "2"]
    print("launch:", " ".join(args), flush=True)
    log = open("/tmp/freeze-stress-%s.log" % avd, "wb")
    return subprocess.Popen(args, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)


def wait_device(serial, timeout=240):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if serial in adb("devices").stdout:
            return True
        time.sleep(2)
    return False


def wait_boot(serial, timeout=90):
    """Vela 镜像多数不暴露 sys.boot_completed：先探它，再用 wm size 兜底。"""
    t0 = time.time()
    while time.time() - t0 < timeout:
        r = adb_shell(serial, "getprop sys.boot_completed", timeout=10)
        if r.stdout.strip() == "1":
            return True
        w = adb_shell(serial, "wm size", timeout=10)
        if "size" in (w.stdout or "").lower():
            return True
        time.sleep(3)
    return False


def wait_registered(serial, pkg, timeout=120):
    """Vela 的 pm install 是异步的：等注册表 / 应用目录出现包名。"""
    t0 = time.time()
    while time.time() - t0 < timeout:
        r = adb_shell(serial, "cat /data/apps.json; ls /data/quickapp/app")
        if pkg in (r.stdout or ""):
            return True
        time.sleep(2)
    return False


def install_rpk(serial, rpk, pkg=PKG):
    print("安装 %s → %s" % (rpk, serial), flush=True)
    adb_shell(serial, "am stop %s" % pkg)
    adb("-s", serial, "push", rpk, "/data/app/freeze_stress.rpk", timeout=240)
    adb("-s", serial, "shell", "pm install /data/app/freeze_stress.rpk", timeout=240)
    if not wait_registered(serial, pkg):
        raise SystemExit("错误：%s 安装超时未注册" % pkg)
    time.sleep(2)


def seed_store(serial, profile):
    """清空布局标志 + 写种子存档（12 条收藏 → 收藏页 3 页；home=grid 让首页走网格分页）。

    同时清掉 pinApps/hideApps/favApps，让工具数恒为 apps.js 的工具总数，分页页数可预期；
    band9 额外删掉 @system.storage 的 UnQLite 镜像库，否则 chooseBand9Record() 可能
    用旧镜像盖过刚 push 的 store.json（同机二次 --seed 时种子不生效）。
    """
    adb_shell(serial, "am stop %s" % PKG)
    time.sleep(1)
    adb_shell(serial, "mkdir -p /data/files/%s/bandbox" % PKG)
    adb_shell(serial, "rm -f %s" % LAYOUT_FLAG)
    if profile == "band9":
        adb_shell(serial, "rm -f %s" % STORAGE_DB)
    store = {"home": "grid", "quoteFavs": SEED_QUOTES,
             "pinApps": [], "favApps": [], "hideApps": []}
    fd, tmp = tempfile.mkstemp(suffix=".json")
    with os.fdopen(fd, "w") as f:
        json.dump(store, f, ensure_ascii=False)
    adb("-s", serial, "push", tmp, STORE, timeout=60)
    os.unlink(tmp)
    print("种子 store:", adb_shell(serial, "cat %s" % STORE).stdout.strip()[:160], flush=True)


class Harness:
    def __init__(self, args, stub, serial, out_dir):
        self.a = args
        self.stub = stub
        self.serial = serial
        self.out = Path(out_dir)
        self.out.mkdir(parents=True, exist_ok=True)
        self.geo = GEO[args.profile]
        self.commanded_depth = 0
        self.commanded_page = 0
        self.pager_dir = 1
        self.tool_count = count_tools()
        self.page_size = 9 if self.geo["cols"] == 3 else 8
        self.page_count = max(1, (self.tool_count + self.page_size - 1) // self.page_size)
        self.content_box = (0, self.geo["content_top"], self.geo["w"], self.geo["content_bottom"])
        self.pager_box = (self.geo["pager_left"], self.geo["pager_top"],
                          self.geo["pager_left"] + self.geo["pager_w"], self.geo["pager_top"] + 40)
        self.anomalies = []
        self.sites = []
        self.obs = []
        self.commanded_depth = 0
        self.result = {
            "label": args.label,
            "profile": args.profile,
            "rpk": args.rpk,
            "avd": args.avd,
            "started_at": time.strftime("%Y-%m-%d %H:%M:%S"),
            "groups": {},
            "thirdparty_plays": [],
            "first_interactive_s": None,
            "anomalies": self.anomalies,
            "sites": self.sites,
            "observation": self.obs,
        }

    # ---------- 基础 ----------
    def shot(self):
        return to_img(shot_bytes(self.stub))

    def tap(self, x, y, hold=0.06):
        E.do_tap(self.stub, x, y, hold=hold)

    def app(self, verb, pkg=PKG):
        adb_shell(self.serial, "am %s %s" % (verb, pkg))

    def start_app(self, pkg=PKG):
        self.app("start", pkg)

    def ready(self, timeout=60):
        """首页真的画出来：正文区非黑像素占比 > 2%。"""
        t0 = time.time()
        while time.time() - t0 < timeout:
            try:
                im = self.shot()
            except Exception:
                time.sleep(1)
                continue
            w, h = im.size
            cnt = 0
            step = 4
            for y in range(self.geo["content_top"], min(h, self.geo["content_bottom"]), step):
                for x in range(0, w, step):
                    r, g, b = im.getpixel((x, y))
                    if r > 20 or g > 20 or b > 20:
                        cnt += 1
            total = max(1, (w // step) * ((min(h, self.geo["content_bottom"]) - self.geo["content_top"]) // step))
            if cnt > total * 0.02:
                return True
            time.sleep(1.5)
            self.start_app()
        return False

    def restart_app(self, wait=8):
        self.app("stop")
        time.sleep(1.2)
        self.reset_nav_state()
        self.start_app()
        time.sleep(wait)
        return self.ready()

    def reset_nav_state(self):
        """应用重启/开始新组后，命令推算的页数与栈深归零。"""
        self.commanded_depth = 0
        self.commanded_page = 0
        self.pager_dir = 1

    # ---------- 采集 ----------
    def mem(self):
        r = adb_shell(self.serial, "free")
        for line in (r.stdout or "").splitlines():
            if "Umem" in line:
                p = line.split()
                try:
                    return {"total": int(p[0]), "used": int(p[1]), "free": int(p[2]),
                            "maxused": int(p[3]), "maxfree": int(p[4]),
                            "nused": int(p[5]), "nfree": int(p[6]), "raw": line.strip()}
                except Exception:
                    return {"raw": line.strip()}
        return {"raw": (r.stdout or "").strip()}

    def tasks(self):
        # Vela 的 nsh：`ps -A` 不支持（只回表头），必须用裸 `ps` 才列出任务。
        r = adb_shell(self.serial, "ps")
        lines = [l for l in (r.stdout or "").splitlines() if l.strip()]
        rows = [l for l in lines if not l.lstrip().startswith("PID")]
        app_tasks = [l for l in rows if PKG in l]
        return {"total": len(rows), "app_tasks": len(app_tasks),
                "app_sample": app_tasks[:4], "raw": "\n".join(lines[:8])}

    def perf(self):
        """原生振动次数：正常 rpk 上不可得（见 reason），不伪造。"""
        r = adb_shell(self.serial, "cat %s" % PERF_TXT)
        text = r.stdout or ""
        lines = [l for l in text.splitlines() if l.strip()]
        ok = bool(lines) and not any("open failed" in l or "not found" in l for l in lines)
        if ok:
            return {"available": True, "lines": len(lines), "sample": lines[:6]}
        return {"available": False, "lines": 0, "sample": [],
                "reason": "src/utils/perf.js 的 ENABLED 恒 false，正常 rpk 不写 perf.txt；"
                          "模拟器无 logcat，系统侧也无从计数，故本项不可得（需要插桩构建才有）"}

    def stack_depth(self):
        """页面栈深度：产品不写 stack.txt，实际用 commanded（由 harness 的进入/返回命令推算）。"""
        r = adb_shell(self.serial, "cat /data/files/%s/bandbox/stack.txt" % PKG)
        v = (r.stdout or "").strip()
        if not v or "open failed" in v or "not found" in v:
            v = ""
        return {"marker": v or None, "commanded": self.commanded_depth,
                "source": "marker" if v else "commanded"}
    
    def sample(self, tag):
        s = {"tag": tag, "at": time.strftime("%H:%M:%S"),
             "mem": self.mem(), "tasks": self.tasks(), "perf": self.perf(),
             "stack": self.stack_depth()}
        self.obs.append(s)
        return s

    # ---------- 操作与判定 ----------
    def site_capture(self, label, group, rnd):
        name = "site_%s_r%s_%s_%s.png" % (group, rnd, label, int(time.time() * 1000) % 100000)
        path = self.out / name
        try:
            Path(path).write_bytes(shot_bytes(self.stub))
        except Exception as exc:
            print("  现场截图失败：", exc)
        site = {"group": group, "round": rnd, "label": label, "shot": str(path),
                "sample": self.sample("site_%s_r%s_%s" % (group, rnd, label))}
        self.sites.append(site)
        print("  [现场] %s -> %s" % (label, path), flush=True)
        return site

    def tap_verify(self, x, y, watch, label, group, rnd):
        """注入一次点按并轮询界面是否变化；>2s 记异常，>5s 记现场。返回 (是否收到, 延迟, 结果)。"""
        before = self.shot()
        t0 = time.monotonic()
        self.tap(x, y)
        changed_at = None
        while time.monotonic() - t0 < self.a.freeze_s:
            time.sleep(0.08)
            try:
                now = self.shot()
            except Exception:
                continue
            if diff_pixels(before, now, watch) > 8:
                changed_at = time.monotonic() - t0
                break
        lat = changed_at if changed_at is not None else self.a.freeze_s
        res = {"label": label, "x": x, "y": y, "latency_s": round(lat, 3)}
        if changed_at is None:
            res["result"] = "freeze"
            self.site_capture(label, group, rnd)
        elif changed_at >= self.a.warn_s:
            res["result"] = "warn"
            self.anomalies.append(dict(res, group=group, round=rnd))
        else:
            res["result"] = "ok"
        return changed_at is not None, lat, res

    def wait_home(self, home_ref, timeout=None):
        timeout = timeout or self.a.freeze_s
        t0 = time.time()
        box = self.content_box
        total = max(1, (box[2] - box[0]) * (box[3] - box[1]))
        while time.time() - t0 < timeout:
            time.sleep(0.1)
            try:
                now = self.shot()
            except Exception:
                continue
            if diff_pixels(home_ref, now, box) < total * 0.004:
                return time.time() - t0
        return None

    # ---------- 计数容器 ----------
    def new_round(self, group, rnd):
        return {"group": group, "round": rnd, "injected": 0, "received": 0,
                "edge_noop": 0, "ok": 0, "warn": 0, "freeze": 0,
                "lat_sum": 0.0, "lat_max": 0.0,
                "mem_start": self.mem(), "tasks_start": self.tasks(),
                "mem_end": None, "tasks_end": None, "ops": []}

    def record(self, rd, received, lat, res):
        rd["injected"] += 1
        if received:
            rd["received"] += 1
            rd["lat_sum"] += lat
            rd["lat_max"] = max(rd["lat_max"], lat)
        rd[res["result"]] += 1
        if res["result"] != "ok":
            rd["ops"].append(res)

    def finish_round(self, rd):
        rd["mem_end"] = self.mem()
        rd["tasks_end"] = self.tasks()
        n = max(1, rd["received"])
        rd["lat_avg"] = round(rd["lat_sum"] / n, 3)
        print("  [%s r%s] 注入 %d / 收到 %d / 边界空操作 %d / ok %d / warn %d / freeze %d / 平均 %.2fs / 峰值 %.2fs"
              % (rd["group"], rd["round"], rd["injected"], rd["received"], rd["edge_noop"],
                 rd["ok"], rd["warn"], rd["freeze"], rd["lat_avg"], rd["lat_max"]), flush=True)
        self.result["groups"].setdefault(rd["group"], []).append(rd)

    # ---------- A~F 组 ----------
    def pager_targets(self):
        g = self.geo
        left = (g["pager_left"] + 32, g["pager_top"] + 20)
        right = (g["pager_left"] + g["pager_w"] - 32, g["pager_top"] + 20)
        return left, right

    def _wait_change(self, before, watch, timeout):
        """轮询截图直到 watch 区像素变化，返回延迟；超时返回 None。"""
        t0 = time.monotonic()
        while time.monotonic() - t0 < timeout:
            time.sleep(0.08)
            try:
                now = self.shot()
            except Exception:
                continue
            if diff_pixels(before, now, watch) > 8:
                return time.monotonic() - t0
        return None

    def pager_tap(self, rd, group, rnd, label="pager"):
        """翻页注入并分类：真实翻页 / 边界空操作 edge_noop / 真冻结 freeze。

        到页尾时 home.ux 的 goPageStep() 在 next === page 直接 return（不渲染），
        界面零变化——这是正常边界行为，不是故障。判据：
          1) 由 commanded_page/page_count 预判边界 → 短确认（edge_s）后计 edge_noop；
          2) 非边界却无变化 → 探测反方向，能翻页说明 UI 活着，原注入计 edge_noop；
          3) 双向都无响应才是真无响应，计 freeze 并采集现场。
        """
        left, right = self.pager_targets()
        direction = self.pager_dir
        x, y = right if direction == 1 else left
        nxt = self.commanded_page + direction

        if nxt < 0 or nxt >= self.page_count:
            # 已知边界：短确认即可，不拖到 freeze_s
            before = self.shot()
            self.tap(x, y)
            changed = self._wait_change(before, self.content_box, self.a.edge_s)
            if changed is not None:
                # 页码跟踪漂移：实际翻页了，按实际情况修正
                self.record(rd, True, changed, self._pager_res(label, x, y, changed, group, rnd))
                self.commanded_page = max(0, min(self.page_count - 1, nxt))
                return "changed"
            self.record(rd, False, self.a.edge_s,
                        {"label": label, "x": x, "y": y,
                         "latency_s": round(self.a.edge_s, 3), "result": "edge_noop"})
            self.pager_dir = -direction
            return "edge"

        before = self.shot()
        self.tap(x, y)
        changed = self._wait_change(before, self.content_box, self.a.freeze_s)
        if changed is not None:
            self.record(rd, True, changed, self._pager_res(label, x, y, changed, group, rnd))
            self.commanded_page = nxt
            return "changed"

        # 非边界却无变化：探测反方向
        opp = -direction
        ox, oy = right if opp == 1 else left
        opp_before = self.shot()
        self.tap(ox, oy)
        opp_changed = self._wait_change(opp_before, self.content_box, self.a.freeze_s)
        if opp_changed is not None:
            self.record(rd, False, self.a.freeze_s,
                        {"label": label, "x": x, "y": y,
                         "latency_s": self.a.freeze_s, "result": "edge_noop"})
            self.record(rd, True, opp_changed,
                        {"label": "probe", "x": ox, "y": oy,
                         "latency_s": round(opp_changed, 3), "result": "ok"})
            self.commanded_page = max(0, min(self.page_count - 1, self.commanded_page + opp))
            self.pager_dir = opp
            return "edge"

        # 双向都无响应 = 真冻结
        res = {"label": label, "x": x, "y": y,
               "latency_s": self.a.freeze_s, "result": "freeze"}
        self.record(rd, False, self.a.freeze_s, res)
        self.site_capture(label, group, rnd)
        return "freeze"

    def _pager_res(self, label, x, y, changed, group, rnd):
        res = {"label": label, "x": x, "y": y, "latency_s": round(changed, 3),
               "result": "warn" if changed >= self.a.warn_s else "ok"}
        if res["result"] == "warn":
            self.anomalies.append(dict(res, group=group, round=rnd))
        return res

    def do_paging(self, rd, count, group, rnd):
        self.pager_dir = 1
        self.commanded_page = 0
        for _ in range(count):
            self.pager_tap(rd, group, rnd)
        return rd

    def do_round_trips(self, rd, count, group, rnd):
        g = self.geo
        time.sleep(0.5)          # 等分页转场落定，避免 home_ref 取到中间帧
        home_ref = self.shot()
        tiles = [i for i in ROUND_TRIP_TILES if i < g["cols"]]
        for i in range(count):
            idx = tiles[i % len(tiles)]
            tx, ty = g["grid_x"][idx], g["row0"]
            got, lat, res = self.tap_verify(tx, ty, self.content_box, "enter", group, rnd)
            self.record(rd, got, lat, res)
            if got:
                self.commanded_depth += 1
                b = g["back"]
                got2, lat2, res2 = self.tap_verify(b[0], b[1], self.content_box, "back", group, rnd)
                self.record(rd, got2, lat2, res2)
                if got2:
                    self.commanded_depth = max(0, self.commanded_depth - 1)
                back_lat = self.wait_home(home_ref)
                if back_lat is None:
                    rd["freeze"] += 1
                    self.site_capture("no_return", group, rnd)
                home_ref = self.shot()
        return rd

    def do_mixed(self, rd, count, group, rnd):
        g = self.geo
        time.sleep(0.5)
        home_ref = self.shot()
        self.pager_dir = 1
        i = 0
        while i < count:
            # 翻页 3 次（pager_tap 会在边界自动换向，不把页尾空操作当故障）
            for _ in range(3):
                if i >= count:
                    break
                self.pager_tap(rd, group, rnd)
                i += 1
            # 工具往返 1 次。翻页已换页，home_ref 必须在进入工具前重新取当前页，
            # 否则返回时对比的是起始页（第 1 页）而误判 no_return。
            if i < count:
                time.sleep(0.3)
                home_ref = self.shot()
                idx = ROUND_TRIP_TILES[i % len(ROUND_TRIP_TILES)] % g["cols"]
                got, lat, res = self.tap_verify(g["grid_x"][idx], g["row0"], self.content_box,
                                                "enter", group, rnd)
                self.record(rd, got, lat, res)
                i += 1
                if got:
                    self.commanded_depth += 1
                    b = g["back"]
                    got2, lat2, res2 = self.tap_verify(b[0], b[1], self.content_box, "back", group, rnd)
                    self.record(rd, got2, lat2, res2)
                    if got2:
                        self.commanded_depth = max(0, self.commanded_depth - 1)
                    if self.wait_home(home_ref) is None:
                        rd["freeze"] += 1
                        self.site_capture("no_return", group, rnd)
                    home_ref = self.shot()
        return rd

    # ---------- 第三方 / 系统应用 ----------
    def play_app(self, pkg, rpk, seconds, install_it):
        if install_it:
            install_rpk(self.serial, rpk, pkg)
        self.start_app(pkg)
        time.sleep(3)
        g = self.geo
        t0 = time.time()
        actions = 0
        script = [
            ("tap", g["w"] // 2, int(g["h"] * 0.30)),
            ("tap", g["w"] // 2, int(g["h"] * 0.55)),
            ("swipe", g["w"] // 2, int(g["h"] * 0.65), g["w"] // 2, int(g["h"] * 0.35)),
            ("tap", int(g["w"] * 0.30), int(g["h"] * 0.50)),
            ("tap", int(g["w"] * 0.70), int(g["h"] * 0.50)),
            ("swipe", g["w"] // 2, int(g["h"] * 0.35), g["w"] // 2, int(g["h"] * 0.65)),
        ]
        while time.time() - t0 < seconds:
            for step in script:
                if time.time() - t0 >= seconds:
                    break
                try:
                    if step[0] == "tap":
                        self.tap(step[1], step[2])
                    else:
                        E.do_swipe(self.stub, step[1], step[2], step[3], step[4], ms=250)
                        time.sleep(0.5)
                except Exception:
                    pass
                actions += 1
                time.sleep(0.5)
        # 正常返回 / 切回表盘退出；不主动清理后台、不强制回收内存
        for _ in range(4):
            E.do_key(self.stub, "GoBack")
            time.sleep(0.8)
        adb_shell(self.serial, "am start -a android.intent.action.MAIN -c android.intent.category.HOME")
        time.sleep(1.5)
        rec = {"package": pkg, "seconds": seconds, "actions": actions}
        self.result["thirdparty_plays"].append(rec)
        return rec

    def load_thirdparty(self):
        reg = json.loads((ROOT / "tests/thirdparty/apps.json").read_text(encoding="utf-8"))
        base = Path(self.a.thirdparty_dir)
        apps = []
        for app in reg["apps"]:
            rpk = base / app["rpk"]
            if not rpk.exists():
                print("警告：缺少第三方包 %s（跳过 %s）" % (rpk, app["name"]), flush=True)
                continue
            apps.append(dict(app, rpk=str(rpk)))
        return apps

    def installed_packages(self):
        """已安装包名：优先 /data/apps.json（Vela 5），否则列 /data/quickapp/app（Vela 4）。"""
        out = []
        r = adb_shell(self.serial, "cat /data/apps.json")
        try:
            data = json.loads(r.stdout or "")
            out = [a.get("package") for a in data.get("InstalledApps", []) if a.get("package")]
        except Exception:
            out = []
        if not out:
            r2 = adb_shell(self.serial, "ls /data/quickapp/app")
            out = [l.strip().strip("/") for l in (r2.stdout or "").splitlines() if l.strip()]
        return out

    def system_apps(self):
        """B 组的四个系统应用：显式白名单 ∩ 已安装，顺序确定，与组顺序无关。"""
        installed = set(self.installed_packages())
        picked = [p for p in self.a.system_apps if p in installed]
        if not picked:
            picked = [p for p in SYSTEM_APPS if p in installed]
        return picked[:4]

    def group_A(self):
        print("\n=== A 干净启动 → 快速翻页 ===", flush=True)
        self.restart_app()
        rd = self.new_round("A", 1)
        self.do_paging(rd, self.a.paging_ops, "A", 1)
        self.finish_round(rd)

    def group_B(self):
        print("\n=== B 四个系统应用 → 翻页 + 工具往返 ===", flush=True)
        sysapps = self.system_apps()
        print("系统应用：", sysapps, flush=True)
        for p in sysapps:
            self.play_app(p, None, self.a.app_play_sec, install_it=False)
        self.restart_app()
        rd = self.new_round("B", 1)
        self.do_paging(rd, self.a.paging_ops, "B", 1)
        self.do_round_trips(rd, self.a.tool_ops, "B", 1)
        self.finish_round(rd)

    def group_C(self):
        print("\n=== C 三个第三方快应用 → 快速翻页 ===", flush=True)
        apps = self.load_thirdparty()[:3]
        for rnd in range(1, self.a.rounds + 1):
            for app in apps:
                self.play_app(app["package"], app["rpk"], self.a.app_play_sec, install_it=(rnd == 1))
            self.restart_app()
            rd = self.new_round("C", rnd)
            self.do_paging(rd, self.a.paging_ops, "C", rnd)
            self.finish_round(rd)

    def group_D(self):
        print("\n=== D 四个第三方快应用 → 快速进入工具并返回 ===", flush=True)
        apps = self.load_thirdparty()[:4]
        for rnd in range(1, self.a.rounds + 1):
            for app in apps:
                self.play_app(app["package"], app["rpk"], self.a.app_play_sec, install_it=(rnd == 1))
            self.restart_app()
            rd = self.new_round("D", rnd)
            self.do_round_trips(rd, self.a.tool_ops, "D", rnd)
            self.finish_round(rd)

    def group_E(self):
        print("\n=== E 四个第三方快应用 → 混合压力 ===", flush=True)
        apps = self.load_thirdparty()[:4]
        for rnd in range(1, self.a.rounds + 1):
            for app in apps:
                self.play_app(app["package"], app["rpk"], self.a.app_play_sec, install_it=(rnd == 1))
            self.restart_app()
            rd = self.new_round("E", rnd)
            self.do_mixed(rd, self.a.mixed_ops, "E", rnd)
            self.finish_round(rd)

    def group_F(self):
        print("\n=== F 多轮第三方流程 → 重复启动/操作/退出 BandBox ===", flush=True)
        apps = self.load_thirdparty()[:4]
        for rnd in range(1, self.a.rounds + 1):
            for app in apps:
                self.play_app(app["package"], app["rpk"], self.a.app_play_sec, install_it=(rnd == 1))
            # 重复启动、操作、退出 BandBox
            self.restart_app()
            rd = self.new_round("F", rnd)
            self.do_paging(rd, max(40, self.a.paging_ops // 4), "F", rnd)
            self.do_round_trips(rd, max(20, self.a.tool_ops // 3), "F", rnd)
            self.finish_round(rd)
            self.app("stop")   # 退出 BandBox（正常退出，不清理后台）
            time.sleep(2)

    # ---------- 观察 ----------
    def observe(self, minutes):
        print("\n=== 长时观察 %d 分钟（核对自行恢复）===" % minutes, flush=True)
        if not hasattr(self, "obs_rd"):
            self.obs_rd = self.new_round("OBS", 0)
        end = time.time() + minutes * 60
        while time.time() < end:
            s = self.sample("observe")
            kind = self.pager_tap(self.obs_rd, "OBS", 0, label="observe")
            s["probe"] = {"result": kind, "commanded_page": self.commanded_page,
                          "commanded_depth": self.commanded_depth}
            print("  [%s] free=%s maxfree=%s tasks=%s app_tasks=%s probe=%s page=%s depth=%s"
                  % (s["at"], s["mem"].get("free"), s["mem"].get("maxfree"),
                     s["tasks"].get("total"), s["tasks"].get("app_tasks"),
                     kind, self.commanded_page, self.commanded_depth), flush=True)
            time.sleep(max(5, self.a.observe_interval))

    # ---------- 报告 ----------
    def write_report(self):
        self.result["finished_at"] = time.strftime("%Y-%m-%d %H:%M:%S")
        self.result["config"] = {
            "paging_ops": self.a.paging_ops, "tool_ops": self.a.tool_ops,
            "mixed_ops": self.a.mixed_ops, "rounds": self.a.rounds,
            "warn_s": self.a.warn_s, "freeze_s": self.a.freeze_s,
            "app_play_sec": self.a.app_play_sec,
        }
        js = self.out / "result.json"
        js.write_text(json.dumps(self.result, ensure_ascii=False, indent=2), encoding="utf-8")
        md = self.out / "report.md"
        lines = ["# 冻结压力报告 · %s · %s" % (self.a.label, self.a.profile), "",
                 "- rpk：`%s`" % self.a.rpk, "- AVD：%s" % self.a.avd,
                 "- 开始：%s　结束：%s" % (self.result["started_at"], self.result["finished_at"]),
                 "- 阈值：> %.1fs 记异常，> %.1fs 触发现场（边界空操作单独计 edge_noop，不算 freeze）"
                 % (self.a.warn_s, self.a.freeze_s), "",
                 "| 组 | 轮 | 注入 | 收到 | 边界空操作 | ok | warn | freeze | 平均延迟 | 峰值 | 起始 free | 结束 free |",
                 "|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for g in sorted(self.result["groups"]):
            for rd in self.result["groups"][g]:
                lines.append("| %s | %d | %d | %d | %d | %d | %d | %d | %.2fs | %.2fs | %s | %s |" % (
                    g, rd["round"], rd["injected"], rd["received"], rd["edge_noop"],
                    rd["ok"], rd["warn"], rd["freeze"], rd.get("lat_avg", 0), rd["lat_max"],
                    rd["mem_start"].get("free"), rd["mem_end"].get("free")))
        lines += ["", "## 异常（> %.1fs）" % self.a.warn_s, ""]
        if not self.anomalies:
            lines.append("无")
        else:
            for a in self.anomalies:
                lines.append("- %s r%s %s：%.2fs" % (a["group"], a["round"], a["label"], a["latency_s"]))
        lines += ["", "## 故障现场（> %.1fs）" % self.a.freeze_s, ""]
        if not self.sites:
            lines.append("无")
        else:
            for s in self.sites:
                lines.append("- %s r%s %s → `%s`" % (s["group"], s["round"], s["label"], s["shot"]))
        lines += ["", "## 采集口径", "",
                  "- 内存：guest `free` 的 Umem 行；`maxfree` 即最大连续可用块。",
                  "- 线程：guest 裸 `ps` 的任务数与本包任务数（Vela 的 `ps -A` 只回表头，不可用）。",
                  "- 振动：**不可得**。src/utils/perf.js 的 ENABLED 恒 false，正常 rpk 不写 perf.txt；"
                  "模拟器无 logcat，系统侧也无从计数。仅插桩构建（tools/measure-boot.sh 专用）才有此数据。",
                  "- 页面栈深度：产品不写 stack.txt，报 commanded 值（harness 按「进入工具 +1 / 返回 -1 /"
                  " 重启归零」推算）；source 字段标 marker（读到标记文件）或 commanded（推算）。",
                  "- 异常：无 logcat，靠「注入后界面无变化 + 进程/任务存活」判定；"
                  "边界空操作先探测反方向，双向都无响应才记 freeze。", ""]
        md.write_text("\n".join(lines), encoding="utf-8")
        print("\n报告：", md, flush=True)
        print("原始数据：", js, flush=True)


def main():
    ap = argparse.ArgumentParser(description="BandBox 冻结复现 / 回归压力台")
    ap.add_argument("--profile", choices=sorted(GEO))
    ap.add_argument("--rpk")
    ap.add_argument("--thirdparty-dir", default=str(ROOT / ".shots/thirdparty"))
    ap.add_argument("--out", default=str(ROOT / ".shots/freeze"))
    ap.add_argument("--label", default="run")
    ap.add_argument("--avd", default=None)
    ap.add_argument("--port", type=int, default=0)
    ap.add_argument("--grpc", type=int, default=0)
    ap.add_argument("--serial", default="")
    ap.add_argument("--groups", default="A,B,C,D,E,F")
    ap.add_argument("--rounds", type=int, default=3)
    ap.add_argument("--paging-ops", type=int, default=240)
    ap.add_argument("--tool-ops", type=int, default=60)
    ap.add_argument("--mixed-ops", type=int, default=300)
    ap.add_argument("--app-play-sec", type=int, default=20)
    ap.add_argument("--warn-s", type=float, default=2.0)
    ap.add_argument("--freeze-s", type=float, default=5.0)
    ap.add_argument("--edge-s", type=float, default=0.8,
                    help="已知分页边界的短确认窗口（秒），避免把页尾空操作拖成 freeze")
    ap.add_argument("--observe-min", type=float, default=0)
    ap.add_argument("--observe-interval", type=int, default=30)
    ap.add_argument("--no-launch", action="store_true")
    ap.add_argument("--no-install", action="store_true")
    ap.add_argument("--keep", action="store_true")
    ap.add_argument("--seed", action="store_true", help="重写种子存档")
    ap.add_argument("--system-apps", default=",".join(SYSTEM_APPS),
                    help="B 组系统应用包名白名单（逗号分隔），默认取预装系统应用")
    ap.add_argument("--list", action="store_true")
    a = ap.parse_args()
    a.system_apps = [p.strip() for p in a.system_apps.split(",") if p.strip()]

    if a.list:
        print(json.dumps({"avd": AVD, "geo": GEO}, ensure_ascii=False, indent=2))
        return 0
    if not a.profile or not a.rpk:
        ap.error("--profile 与 --rpk 必填（--list 除外）")

    a.avd = a.avd or AVD[a.profile]
    port = a.port or {"band10": 5554, "pro336": 5556, "band9": 5558, "rw432": 5562}[a.profile]
    grpc = a.grpc or (3000 + port)
    serial = a.serial or ("emulator-%d" % port)

    proc = None
    if not a.no_launch:
        proc = launch_emulator(a.avd, port, grpc)
        if not wait_device(serial):
            print("错误：模拟器 %s 未上线（日志 /tmp/freeze-stress-%s.log）" % (serial, a.avd))
            return 2
        wait_boot(serial)
        time.sleep(6)
    elif not any(serial in l for l in adb("devices").stdout.splitlines()):
        print("错误：--no-launch 但 %s 不在线" % serial)
        return 2

    stub = connect(grpc)
    if stub is None:
        print("错误：gRPC :%d 连不上（模拟器是否带 -grpc %d？）" % (grpc, grpc))
        return 2

    out_dir = Path(a.out) / ("%s_%s" % (a.label, a.profile))
    h = Harness(a, stub, serial, out_dir)

    try:
        if not a.no_install:
            install_rpk(serial, a.rpk)
        if a.seed:
            seed_store(serial, a.profile)
        t_ready = time.monotonic()
        h.start_app()
        if not h.ready():
            print("错误：首页在 60s 内没有渲染", flush=True)
            return 3
        h.result["first_interactive_s"] = round(time.monotonic() - t_ready, 3)
        print("首页首次可交互：%.2fs" % h.result["first_interactive_s"], flush=True)
        groups = [g.strip() for g in a.groups.split(",") if g.strip()]
        for g in groups:
            {"A": h.group_A, "B": h.group_B, "C": h.group_C,
             "D": h.group_D, "E": h.group_E, "F": h.group_F}[g]()
        if a.observe_min > 0:
            h.observe(a.observe_min)
    finally:
        h.reset_nav_state()
        h.write_report()
        if proc and not a.keep:
            proc.terminate()

    freezes = sum(rd["freeze"] for rds in h.result["groups"].values() for rd in rds)
    edges = sum(rd["edge_noop"] for rds in h.result["groups"].values() for rd in rds)
    print("\n汇总：freeze=%d 边界空操作=%d warn=%d 现场=%d" % (freezes, edges, len(h.anomalies), len(h.sites)))
    return 1 if freezes else 0


if __name__ == "__main__":
    sys.exit(main())
