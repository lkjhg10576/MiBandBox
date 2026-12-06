# 阶段 B1：圆屏全量重拍 · watch466（Vela_WatchV5，console 5566 / grpc 8566）

## 运行目录
cd /media/ljj/85e39875-a27e-409a-a4cc-8561dc1774d21/MiBandBox-circle

## 前置
- 阶段 A 已完成：.shots/kbq/packages/watch466.rpk 存在，且是刚整合后新出的包（mtime 晚于本轮整合开始时间；不确定就核对同目录另外两套圆屏包的 mtime）。
- 本代理独占 Vela_WatchV5。Vela_S4_41V5（5574/8574）与 Vela_S5V5（5576/8576）可能被 B2/B3 占用，禁止碰、禁止 adb -s 操作它们。

## 任务
一条命令跑完：
  bash tools/circle-shoot.sh --profile watch466 --rpk .shots/kbq/packages/watch466.rpk --routes all --out .shots/circle/r2/watch466

- --routes all = 88 条主路由（不含 home@grid/list/cat 与 calc-pin）。
- 不要加 --explore（本轮不点按，只看主图）。
- harness 会自己启动/关闭这台 AVD、安装包、逐路由截图；中途不要手工 adb/gRPC 干预。

## 成功判据
- 末行：CIRCLE_SHOOT_OK watch466 <n>
- .shots/circle/r2/watch466/metrics-watch466.json 里 kind=main 的 88/88、缺主图 0
- 主图 88 张：.shots/circle/r2/watch466/main/watch466/<key>.png

失败处理：贴 CIRCLE_SHOOT_FAIL 行 + .shots/circle/r2/watch466/run-watch466.log 最后 80 行；允许原样重跑一次；不要改 harness、不要改源码、不要手工导航。

## 硬约束
- 不跑 qa-build / make-release / apply-profile 非 band10；不做 git 写操作；不碰主仓库。
- 只在 Vela_WatchV5 上操作。

预算：<= 90 分钟（长任务，一条命令跑到底）；工具调用 <= 20 次。
最终只回：{"profile":"watch466","ok":true,"shotCount":0,"metricsMain":"88/88","logTail":"..."}