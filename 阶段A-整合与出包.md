# 阶段 A：整合 11 组改动 + 门禁 + 出三套圆屏包

## 运行目录
cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle

## 前置（不满足就停，不要绕过）
- 基线副本：/media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-par-base
- 11 个组副本（每个组的最终改动都在里面）：
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-home
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-system
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-input
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-notes
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-otp
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-time
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-calc
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-fun
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-full
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-motion
  /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-read
- 当前树必须先过基线自检；退出码非 0 就停工上报：
  node tools/apply-profile.mjs --check band10

## 1. 收集每组改动（只读 diff）
对 11 个组目录逐个执行：
  diff -rq /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-par-base/src /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-<组>/src
规则：
- "Files ... differ" → 该文件是本组改动（取 src/... 相对路径）。
- "Only in .../MiBandBox-g-<组>/src/..." → 新增文件：记录到 doubts，不要复制（构建清单未登记，可能是误建）。
- 任何组出现 src/common/layout.js 改动 → 不合并，直接停工上报（生成物，可能破坏基线）。
- 同一个相对路径出现在两个组 → 冲突：停工上报，不要猜哪边的改动该留。

## 2. 合并
把每个组的改动文件复制回本工作树，保持相对路径。逐组执行（以下示例是 home 组，11 组全都做）：
  cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-g-home
  rsync -aR <本组改动文件...> /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/
注意：不复制 profiles/ 下任何文件；不复制 src/common/layout.js；不动 .git（副本里本来就没有）。

## 3. 重新生成 + 门禁（顺序执行，任一失败即停）
  node tools/gen-watch-profile.mjs
  node tools/apply-profile.mjs --check band10
  node tools/gen-watch-profile.mjs --check
  node tools/test-profile.mjs
  node tools/release-gate.mjs
失败时贴：命令、exit code、最后 60 行输出；不要手改生成物，不要删/放宽门禁豁免。

## 4. 出包
  bash tools/qa-build.sh watch466 watch466_41 watch480
产物：.shots/kbq/packages/watch466.rpk、watch466_41.rpk、watch480.rpk（qa-build 会自动还原 band10）
出包后复查并记录：node tools/apply-profile.mjs --check band10；三个包的字节数与 mtime。

## 硬约束
- 不碰主仓库；不跑 git 写命令；不跑 make-release.sh。
- 不启动/停止模拟器、不调 adb/gRPC（本阶段不需要模拟器）。
- 不手改 profiles/watch*.json 与 src/common/layout.js。

## 最终只回 JSON
{
  "merged": [{"group":"home","files":["src/..."]}],
  "conflicts": [],
  "doubts": [],
  "gates": {"gen":0,"applyCheck":0,"genCheck":0,"testProfile":0,"releaseGate":0},
  "packages": [{"profile":"watch466","path":".shots/kbq/packages/watch466.rpk","bytes":0,"mtime":""}],
  "ok": true
}
预算：最多 60 次工具调用 / 45 分钟。