# 阶段 D：矩形四机型回归（band10 / pro336 / band9 / rw432）

## 运行目录
先在独立副本里做，避免和重拍/终审抢同一棵树：
  cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21
  rsync -a --exclude .git --exclude node_modules --exclude .venv-emu --exclude .shots --exclude beta --exclude release /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/ /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect/
  ln -sfn /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/node_modules /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect/node_modules
  ln -sfn /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/.venv-emu /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect/.venv-emu
  ln -sfn /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/beta /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect/beta
  ln -sfn /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/release /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect/release
  cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-rect

## 前置
- 阶段 A 已完成且通过：MiBandBox-circle 是整合后的源码。
- 之后所有命令都在 MiBandBox-rect 里跑；node_modules / .venv-emu / beta / release 已指回 circle。

## 1. 出四套矩形包（qa-build 逐 profile 物化 → 构建 → 自动还原 band10）
  bash tools/qa-build.sh band10 pro336 band9 rw432
产物：.shots/kbq/packages/band10.rpk、pro336.rpk、band9.rpk、rw432.rpk
出包后确认源码已回基线：node tools/apply-profile.mjs --check band10

## 2. 门禁
  node tools/test-profile.mjs
  node tools/release-gate.mjs
任一非 0 即停，贴命令、exit code、最后 60 行输出。

## 3. 与 Beta 338 逐成员对账（B 侧是已发布的 Beta 338 包）
  bash tools/circle-rpkdiff.sh .shots/kbq/packages/band10.rpk /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/beta/BandBox-0.2.0-338/com.lkjhg.bandbox.debug.0.2.0.rpk
  bash tools/circle-rpkdiff.sh .shots/kbq/packages/pro336.rpk /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/beta/BandBox-0.2.0-338/com.lkjhg.bandbox.pro.debug.0.2.0.rpk
  bash tools/circle-rpkdiff.sh .shots/kbq/packages/band9.rpk /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/beta/BandBox-0.2.0-338/com.lkjhg.bandbox.band9.debug.0.2.0.rpk
  bash tools/circle-rpkdiff.sh .shots/kbq/packages/rw432.rpk /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle/beta/BandBox-0.2.0-338/com.lkjhg.bandbox.rw.debug.0.2.0.rpk

判据：工具会对每个成员打「允许 / 豁免 / 越界」。本轮的预期是：
- 允许 / 可接受：pages/ 下任意 *.jsc、app.jsc（圆屏分支与 QA 钩子会让这些成员内容变化）、home.jsc（工具默认）、META-INF/CERT、META-INF/build.txt、manifest.json（仅构建时间戳不同，工具会豁免）。
- 越界：除上述之外的任何成员（图片、字体、其他目录的 js、manifest 的非时间字段、成员增减）→ 回归失败，必须逐条列出。
说明：工具退出码 1 只代表「有越界」；以打印出的成员清单逐条归类为准，不要只看退出码。

## 最终只回 JSON
{
  "profiles": [
    {"profile":"band10","rpk":".shots/kbq/packages/band10.rpk","bytes":0,"diffOk":true,"badMembers":[],"allowedMembers":["pages/...jsc"]}
  ],
  "gates": {"applyCheck":0,"testProfile":0,"releaseGate":0},
  "ok": true
}
预算：最多 60 次工具调用 / 60 分钟。