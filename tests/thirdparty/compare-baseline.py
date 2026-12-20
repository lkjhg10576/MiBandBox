#!/usr/bin/env python3
"""把多次 freeze-stress.py 的 result.json 拼成对照表（424 / 429 / 430 三版本对照）。

用法：
    python3 tests/thirdparty/compare-baseline.py --title "430 对照" \
        --run 424=/path/result.json --run 429=/path/result.json [--run 430=...] \
        [--md docs/freeze-430-baseline.md]

只读 result.json，不碰产物；输出 Markdown 到 stdout 或 --md 指定文件。
"""
import argparse
import json
import sys
from pathlib import Path


def load(label, path):
    d = json.loads(Path(path).read_text(encoding="utf-8"))
    rows = {}
    for g, rds in (d.get("groups") or {}).items():
        for rd in rds:
            rows[(g, rd["round"])] = rd
    return {
        "label": label,
        "profile": d.get("profile"),
        "rpk": d.get("rpk"),
        "started_at": d.get("started_at"),
        "rows": rows,
        "anomalies": d.get("anomalies") or [],
        "sites": d.get("sites") or [],
        "obs": d.get("observation") or [],
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--title", default="冻结压力对照")
    ap.add_argument("--run", action="append", required=True,
                    help="label=result.json，可重复")
    ap.add_argument("--md", default=None)
    a = ap.parse_args()

    runs = []
    for spec in a.run:
        label, _, path = spec.partition("=")
        runs.append(load(label, path))

    lines = ["# %s" % a.title, ""]
    for r in runs:
        lines.append("- **%s**：`%s`（%s，开始 %s）" % (r["label"], r["rpk"], r["profile"], r["started_at"]))
    lines += ["", "| 组 | 轮 | " + " | ".join("%s 收到/注入" % r["label"] for r in runs) +
              " | " + " | ".join("%s 边界空操作" % r["label"] for r in runs) +
              " | " + " | ".join("%s freeze" % r["label"] for r in runs) +
              " | " + " | ".join("%s 平均延迟" % r["label"] for r in runs) + " |",
              "|---|---|" + "---|" * (len(runs) * 4)]
    keys = sorted({k for r in runs for k in r["rows"]})
    for key in keys:
        g, rnd = key
        cells = []
        for r in runs:
            rd = r["rows"].get(key)
            cells.append("%d/%d" % (rd["received"], rd["injected"]) if rd else "-")
        for r in runs:
            rd = r["rows"].get(key)
            cells.append(str(rd.get("edge_noop", 0)) if rd else "-")
        for r in runs:
            rd = r["rows"].get(key)
            cells.append(str(rd["freeze"]) if rd else "-")
        for r in runs:
            rd = r["rows"].get(key)
            cells.append("%.2fs" % rd.get("lat_avg", 0) if rd else "-")
        lines.append("| %s | %d | %s |" % (g, rnd, " | ".join(cells)))

    lines += ["", "## 内存趋势（free / maxfree，KB）", ""]
    for r in runs:
        for key in sorted(r["rows"]):
            g, rnd = key
            rd = r["rows"][key]
            ms, me = rd.get("mem_start") or {}, rd.get("mem_end") or {}
            lines.append("- %s %s r%s：free %s → %s　maxfree %s → %s" % (
                r["label"], g, rd["round"], ms.get("free"), me.get("free"),
                ms.get("maxfree"), me.get("maxfree")))
    lines += ["", "## 异常 / 现场", ""]
    for r in runs:
        lines.append("- **%s**：warn %d，现场 %d" % (r["label"], len(r["anomalies"]), len(r["sites"])))
    text = "\n".join(lines) + "\n"
    if a.md:
        p = Path(a.md)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
        print("写出", p)
    else:
        sys.stdout.write(text)


if __name__ == "__main__":
    main()
