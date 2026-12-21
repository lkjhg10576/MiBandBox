# 第三方快应用（冻结复现压力源）

PLAN.md 第二、四、五节要求：准备四个**独立包名**、有实际交互且资源特征不同的第三方快应用，
仅在隔离模拟器里运行，**不打入 BandBox**。本目录只放脚本与登记表，rpk 二进制一律落在
产物落仓库忽略目录 `.shots/thirdparty/`（`.shots/` 已被 `.gitignore` 忽略）；
克隆源码放仓库外的 `../MiBandBox-thirdparty/src`（可用 `THIRDPARTY_SRC` 覆盖）——
aiot build 会扫描仓库内所有 `.ux`，第三方源码留在仓库内会让主仓构建报 missing feature。

## 四个应用

| id | 名称 | 包名 | 资源特征 | 来源 |
|---|---|---|---|---|
| phonetycoon | 手机大亨 | `com.lkjhg.phonetycoon` | 重度：持续点击/经营循环、图片与列表 | 本地已有 rpk |
| daymatter | 倒数日 | `com.yzf.daymatter` | 中等：列表 + 日期选择器 + 图片 | `sf-yuzifu/daymatter` @ `quickapp` |
| miban9p_tic | 五子棋-lin945 | `asia.bilibili.watch.mi9p` | 轻量：棋局绘制 + 触摸落子 | `lin945/miban9p_tic` @ `main` |
| bandpet | BandPet | `com.lladlam.bandpet` | 重度：多页面 + 网络/存储 + 动画 | `lladlam/bandpet` @ `main` |

包名互不相同，且都不是 `com.lkjhg.bandbox`，因此不会覆盖 BandBox，也不会被 BandBox 打包引用。

## 构建

```bash
bash tests/thirdparty/build.sh            # 克隆 + 构建，产物落 .shots/thirdparty/
bash tests/thirdparty/build.sh --skip-clone
```

- 构建用仓库自带 `node_modules/.bin/aiot`（AIoT-IDE 工具链），`--enable-jsc`。
- `aiot-toolkit` 的 jsc 步骤按 `<项目>/node_modules/@aiot-toolkit/jsc` 解析，第三方仓自身不带依赖，
  `build.sh` 会把主仓那份软链过去；不改第三方源码。
- 手机大亨直接复制本地 rpk，不联网。

## 网络不可用时的替代

若 GitHub 不可达，`build.sh` 会失败并保留本地已有的手机大亨 rpk。此时 `freeze-stress.py`
用 `--thirdparty-dir` 指向任意已有 rpk 目录即可，并在报告里记为「网络不可用，使用现有第三方包替代」；
登记表 `apps.json` 是唯一真源，缺包时脚本跳过对应应用并明确报告，不会把「未运行」当成「通过」。

## 使用

`tests/freeze-stress.py` 读取 `apps.json`，按 `package`/`rpk` 安装、启动、操作 15–30 秒、
经正常返回/切回表盘退出，然后驱动 BandBox 做 A~F 组压力。详见 `tests/freeze-stress.py --help`。
