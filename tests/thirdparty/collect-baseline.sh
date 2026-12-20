#!/usr/bin/env bash
# 采集 424 / 429（以及可选 430）的 A~F 基线对照，产出 docs/freeze-430-baseline.md。
#
# 用同一台隔离模拟器逐版本跑（每次全新安装 + 种子），不重启模拟器、不清理后台。
# 运行耗时较长（A~F 组 + C~F 各 3 轮），按需加 --observe-min 35 做长时观察。
#
# 用法：
#   bash tests/thirdparty/collect-baseline.sh
#   RPK_430=beta/BandBox-0.2.3-430/com.lkjhg.bandbox.debug.0.2.3.rpk \
#     bash tests/thirdparty/collect-baseline.sh
#   PROFILE=band9 EXTRA="--observe-min 35" bash tests/thirdparty/collect-baseline.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

PROFILE="${PROFILE:-band10}"
PY="${PY:-.venv-emu/bin/python}"
OUT="${OUT:-.shots/freeze}"
RPK_424="${RPK_424:-release/BandBox-0.2.2/com.lkjhg.bandbox.release.0.2.2.rpk}"
RPK_429="${RPK_429:-beta/BandBox-0.2.3-429/com.lkjhg.bandbox.debug.0.2.3.rpk}"
RPK_430="${RPK_430:-}"
PORT="${PORT:-5564}"
GRPC="${GRPC:-8564}"
EXTRA="${EXTRA:-}"

run_one() {  # label rpk
  echo "===== 采集 $1 ($2) ====="
  "$PY" tests/freeze-stress.py --profile "$PROFILE" --rpk "$2" \
      --thirdparty-dir .shots/thirdparty --label "$1" --out "$OUT" \
      --port "$PORT" --grpc "$GRPC" --seed $EXTRA
}

rm -rf "$OUT"
run_one 424 "$RPK_424"
run_one 429 "$RPK_429"

RUNS=(--run "424=$OUT/424_$PROFILE/result.json" --run "429=$OUT/429_$PROFILE/result.json")
if [ -n "$RPK_430" ]; then
  run_one 430 "$RPK_430"
  RUNS+=(--run "430=$OUT/430_$PROFILE/result.json")
fi

"$PY" tests/thirdparty/compare-baseline.py --title "BandBox 冻结压力对照（$PROFILE）" \
    "${RUNS[@]}" --md docs/freeze-430-baseline.md
echo "基线对照：docs/freeze-430-baseline.md"
