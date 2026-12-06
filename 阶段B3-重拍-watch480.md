# 阶段 B3：圆屏全量重拍 · watch480（Vela_S5V5，console 5576 / grpc 8576）

## 运行目录
cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle

## 前置
- 阶段 A 已完成：.shots/kbq/packages/watch480.rpk 存在，且是刚整合后新出的包（mtime 晚于本轮整合开始时间；不确定就核对同目录另外两套圆屏包的 mtime）。
- 本代理独占 Vela_S5V5。Vela_WatchV5（5566/8566）与 Vela_S4_41V5（5574/8574）可能被 B1/B2 占用，禁止碰、禁止 adb -s 操作它们。

## 任务
一条命令跑完：
  bash tools/circle-shoot.sh --profile watch480 --rpk .shots/kbq/packages/watch480.rpk --routes all --out .shots/circle/r2/watch480

- --routes all = 88 条主路由（不含 home@grid/list/cat 与 calc-pin）。
- 不要加 --explore（本轮不点按，只看主图）。
- harness 会自己启动/关闭这台 AVD、安装包、逐路由截图；中途不要手工 adb/gRPC 干预。

## 成功判据
- 末行：CIRCLE_SHOOT_OK watch480 <n>
- .shots/circle/r2/watch480/metrics-watch480.json 里 kind=main 的 88/88、缺主图 0
- 主图 88 张：.shots/circle/r2/watch480/main/watch480/<key>.png

失败处理：贴 CIRCLE_SHOOT_FAIL 行 + .shots/circle/r2/watch480/run-watch480.log 最后 80 行；允许原样重跑一次；不要改 harness、不要改源码、不要手工导航。

## 硬约束
- 不跑 qa-build / make-release / apply-profile 非 band10；不做 git 写操作；不碰主仓库。
- 只在 Vela_S5V5 上操作。

预算：<= 90 分钟（长任务，一条命令跑到底）；工具调用 <= 20 次。
最终只回：{"profile":"watch480","ok":true,"shotCount":0,"metricsMain":"88/88","logTail":"..."}