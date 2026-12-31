# BandBox 伴侣（android-companion）

BandBox 伴侣是手环端 BandBox 快应用（包名 `com.lkjhg.bandbox`）的手机配套 App，支持 Android 8.0（API 26）及以上，使用 Kotlin + Jetpack Compose + **Miuix**（HyperOS 风格组件库）。

- 应用名：`BandBox 伴侣`（`app/src/main/res/values/strings.xml:5`）
- `applicationId` / `namespace`：`com.lkjhg.bandbox`（`app/build.gradle.kts`）
- `minSdk = 26`，`targetSdk = 35`，`compileSdk = 37.2`（`compileSdk { version = release(37) { minorApiLevel = 2 } }`），`buildToolsVersion = 37.0.0`
- 构建插件：AGP 9.5.3（内置 Kotlin）/ `org.jetbrains.kotlin.android` 2.5.0（只用于选择内置 Kotlin 的 KGP 版本，**不在 app 模块 apply**）/ Compose Compiler Plugin 2.5.0
- Gradle Wrapper：9.9.4；Compose UI / Foundation 1.13.0；Miuix `top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc06`（以及 `miuix-preference-android`、`miuix-icons-symbol-android`）

### 视觉主题（Miuix）

- `ui/theme/BandBoxTheme.kt` 用 `MiuixTheme(ThemeController(ColorSchemeMode.System))` 驱动浅色 / 深色 HyperOS 配色；`BandBoxPalette` 的页面底色、卡片、文字、分割线、主色全部从 Miuix `Colors` 推导（`bandBoxPaletteOf`），状态色 / 功能色只做少量补充。
- 共享组件：`BandBoxCard` → Miuix `Card`（squircle 圆角 + 按压回弹）；`BandBoxTopBar` / `PageScaffold` → `SmallTopAppBar`；底栏 → `NavigationBar` + `NavigationBarItem`；按钮 → Miuix `Button`；`SectionTitle` → `SmallTitle`；`SettingRow` → `BasicComponent`；设置页直接使用 `ArrowPreference` / `SwitchPreference` / `RadioButtonPreference`；弹窗 → `OverlayDialog`（`BandBoxDialog` 封装）；输入框 → `TextField`（`BandBoxTextField` 封装）；进度条、滑杆、开关、分段页签（`TabRow`）全部换成 Miuix 原生组件。
- 图标：功能 / 导航 / 工具栏图标统一换成 `miuix-icons-symbol` 可变字重 Symbol（`BandBoxIcons`），品牌标（GitHub / Google）保留矢量 drawable。
- 根容器是 Miuix `Scaffold`，为 `OverlayDialog` 等弹层提供 Host；导航过渡仍是自研的 `Navigator` + `PageMotion` 几何。

更多 Miuix 用法见 <https://compose-miuix-ui.github.io/miuix/zh_CN/guide/getting-started>。

## 已实现（可用）

手机与手环的通信协议见 `spec/PROTOCOL_CONTRACT.md`。

1. **歌词本同步**（`bandbox-lyrics`）
   - 在「传输 → 歌词」按歌名或歌手搜索，选择歌曲预览。手环打开「设置 → 从手机传输」后，点「导入手环」。只有收到保存回执才显示已确认。
   - 在顶部切换到「专辑图片」，选网易云音乐或 QQ 音乐搜索封面。点选后，手机从封面的上、中、下区域提取三种代表色并调暗，预览白字和渐变效果。手环停留在「设置 → 从手机传输」时，手机可读取已保存的歌词名。选中目标并点「应用渐变背景」，收到对应回执后生效。未读到列表时，请确认手环端已更新并点「刷新」。
   - 封面获取参考 Lyrico 的[网易云](https://github.com/Replica0110/Lyrico-Plugins/blob/main/netease/source.js)和 [QQ 音乐](https://github.com/Replica0110/Lyrico-Plugins/blob/main/qq/source.js)实现。前者使用专辑的 `picUrl`，后者按专辑 MID 获取封面。图片通过 HTTPS 从所选平台加载，在手机内存中采样。手环按页返回标题（`list` / `list_result`），保存时只接收文件名和三个 `#RRGGBB` 色值（`set_bg`）。配色独立保存在手环的 `lyricsbg` 目录，随歌词改名或删除，目前不随全量备份迁移。
   - 在线请求通过 HTTPS 直连所选平台。搜索时发送关键词，点选歌曲后发送歌曲编号及平台所需的曲目信息。无需登录，搜索结果和在线歌词只保留在当前应用内存中。本地文件无需联网。
   - 取词流程参考 [Lyrico-Plugins](https://github.com/Replica0110/Lyrico-Plugins/tree/8a8f2fd3ec0713221ef9b4b1e4b7bbc4b7f15493)。网易云使用 `/api/cloudsearch/pc` 搜歌、`/api/song/lyric/v1` 取词，优先解析 YRC（并自动匹配 `ytlrc` / `tlyric` 翻译），缺失时读 LRC 与 `tlyric`。QQ 音乐优先用网页搜索，失败或无结果时依次尝试 MusicU Lite 和 Desktop，再按歌曲 ID 调用 `GetPlayLyricInfo`（`trans=1`），解码 QRC、Base64 或明文 LRC 及翻译。外语歌词匹配到翻译时默认「含翻译」预览，用户可在导入前自由切换「含翻译」或「仅原文」；若当前平台未附带翻译，也可手动从另一平台补充搜索匹配。QRC 解码器的来源与许可证见 [assets/licenses](app/src/main/assets/licenses/)。
   - 逐行只发送行起点。逐字根据相邻词起点分配字符时间。增强型逐字还会使用源提供的词长，避免将停顿算进前一个词。只有行时间时直接逐行导入。混合歌词中缺少词时间的句子也整行亮起。时间轴超过 12032 字节时按协议先省略字符时间，仍超限则省略时间轴并提示。
   - 解析 `.lrc` / `.txt`：编码探测（UTF-8 BOM → 严格 UTF-8 → GBK/GB18030 → 非严格 UTF-8）、
     行时间 / 逐字 / 增强逐字时间轴、`[ti:]` 标题优先（`feature/lyrics/LrcParser.kt:1-18`）。
   - 分片推送：单条 JSON 超 `CHUNK_LIMIT = 12 KiB` 时按 `seq/total` 分片，手环回 `progress`/`ack`
     （`feature/lyrics/LyricsProtocol.kt:20-26`，模拟回执见 `core/transport/MockWearTransport.kt` 的 `handleLyricsChunk`）。
   - 界面：`feature/lyrics/LyricsScreen.kt`。

2. **TOTP 动态口令双向同步**（`bandbox-otp`）
   - 拉取：`list_accounts` 全量拉回并重建三态（`feature/otp/OtpViewModel.kt:47,267`）。
   - 下发：本地编辑后经 `getSyncDelta` 计算增量，`sync_delta` 下发（`feature/otp/OtpViewModel.kt:92-101,319-325`）。
   - 三态同步模型（baseline / local / deletedIds）对齐插件 `otpSync.js`（`feature/otp/OtpSync.kt:1-12`）。
   - 账户规范化 / `otpauth://` 解析与生成 / Base32 / RFC 6238 计算（`feature/otp/OtpAccounts.kt`、`feature/otp/Totp.kt`）。
   - 附加：`set_offset` 时钟偏移下发（`OtpScreen.kt:519-539`）、粘贴导入 `otpauth://` 文本。
   - 注：**扫码导入**（摄像头）在界面中标注为「第二阶段能力」，当前只提供粘贴导入（`feature/otp/OtpScreen.kt:229-232`）。

3. **二维码文本导入**（`bandbox-qr`）
   - 单包直发：`qr_import { id, text, ts }` → `qr_ack { ok, duplicate }` / `qr_err`；
     上限 512 UTF-8 字节，`clean` 去 `\r\n` 后 trim（`feature/qr/QrProtocol.kt:12-27`）。
   - 界面：`feature/qr/QrScreen.kt`。

4. **手机闪传便签**（`bandbox-note`）
   - 单包直发：`note_push { id, title, body, conflict, ts }` → `note_ack { ok, name, overwritten }`；
     标题 24 代码单元、正文 1000 代码单元 / 3072 UTF-8 字节（`feature/note/NoteProtocol.kt:12-27`）。
   - 重名策略 `rename` / `overwrite`，手环侧重名规则对齐 `src/utils/noteBridge.js`（`core/transport/MockWearTransport.kt` 的 `MockNoteStore`）。
   - 界面：`feature/note/NoteScreen.kt`。

5. **连接诊断**
   - 诊断页 `ui/diagnostics/DiagnosticsScreen.kt`：`hello`/`pong` Ping（超时 3s，`DiagnosticsScreen.kt:65-68`）、
     RTT、实时收发日志（`LogBus`）、当前签名 SHA-256 指纹与调试构建标记（`ui/diagnostics/SignatureInfo.kt`）。
     入口在底栏最后一项「设置」→「连接与后台」→「连接诊断」，作为带返回箭头的详情页打开（底栏四项为「首页 / 传输 / 信息流 / 设置」，首页右上角不再放设置按钮）。

6. **后台保活开关**
   - 设置页 / 首页开关 → `core/service/AndroidKeepAliveController.kt` → `CompanionKeepAliveService` 前台服务
     （`foregroundServiceType="specialUse"`，`app/src/main/AndroidManifest.xml`）。
   - 开启时弹保活指引：① 最近任务中给 BandBox 上锁；② 应用设置里允许「后台高耗电 / 无限制」；
     ③ 未授权悬浮窗时自动跳转系统「显示在其他应用上层」设置页（`core/service/KeepAlivePermissions.kt`）。
   - 悬浮窗授权后，服务挂 1×1 像素、不可点不可聚焦的透明 View（`SYSTEM_ALERT_WINDOW`）辅助保活；
     `MainActivity.onResume` 与开关组件 `ON_RESUME` 都会调 `KeepAliveController.sync()`，
     从系统设置返回立即校准服务与悬浮窗。
   - Android 13+ 先申请 `POST_NOTIFICATIONS` 再拉起（`ui/components/KeepAliveSwitch.kt` 的 `rememberKeepAliveHandler`）。
   - 常驻通知正文随后台连接状态实时刷新（`core/service/KeepAliveNotificationText.kt`）：服务内订阅
     `client.connection` / `client.device`，冷启动时先显示「正在连接…」/「未连接设备」，手环连上后
     立即变成「已连接：<设备名>」，断线再回到「未连接设备」——不会把启动瞬间的状态写死一路。
     服务启动失败的 `KEY_RUNNING=false` 是同值写入、不触发 prefs 监听，控制器在 `KEY_LAST_ERROR`
     回调里一并把运行态回滚为关。

## 第二阶段能力（已实现）

- **剪贴板传入**（`bandbox-clip`）：`feature/clipboard/`。页面进入后（已获焦）读一次剪贴板填入文本框，可编辑后发送；
  双限 1000 字 / 3072 UTF-8 字节，超限拦截。手机侧入口另有控制中心磁贴（`ClipTileService`，校验连接后拉起透明页
  `ClipSendActivity`，获焦才读剪贴板）与系统分享（`ClipShareActivity`，`ACTION_SEND text/plain`）。
- **五键翻页器**：`feature/remote/`。无障碍服务 `RemoteAccessibilityService` 只声明 `canPerformGestures` +
  `typeWindowStateChanged`，`canRetrieveWindowContent=false`（不读窗口内容，只注入手势）；手势内核
  `GestureEngine`，按键下发经 `bandbox-remote` 协议。
- **全量备份**：`feature/backup/`。快照采集 / 校验 / 恢复（`BackupStore`、`BackupProtocol`），恢复方向按
  `seq` 乱序聚合、每片回 `chunk_ack`；手环端冷启动由 `src/utils/restoreBoot.js` 原子落盘。
  历史快照显示来源机型：接收时记录小米穿戴上报的设备名，导入时回退快照里的手环 profile id
  （`BackupDeviceCatalog`），已知机型在条目左侧显示对应 `device_art` 外观图。

传输枢纽四项插件能力 + 剪贴板传入全部为可点击的真实功能入口（`ui/transfer/TransferHubScreen.kt`）。

手动传输歌词、动态口令、二维码、便签和剪贴板内容时，在手环「设置 → 从手机传输」统一接收。伴侣 App「打开时唤醒手环」默认唤醒并打开手环端该页面（`/pages/set/transfer`）。

## 日历节假日自动同步
设备连接时，伴侣按北京时间拉取上月、本月和下月的全国放假调休安排。手环快应用在任意页面回应心跳后即可接收，无需打开传输页。正常心跳不会重复推送。手环应用从离线恢复、在线跨月或设备重新连接时会刷新。

数据优先取自国务院办公厅的 [2026 年通知](https://www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm) 和 [2027 年通知](https://www.gov.cn/zhengce/zhengceku/202611/content_7085102.htm)。当年通知和已验证的官方缓存都不可用时，按年查询 [APIsBO 免费接口](https://apisbo.com/docs/holidays/year/)。新一年的官文发布后，在 `HolidayRepository` 增加原文地址。公网请求只涉及年份或公开文件，不上传日历、设备标识或个人信息。

`bandbox-holiday` v1 用一帧 `sync` 携带 `months`，例如 `{"2027-01":[[1,"元旦"],[2,"元旦"],[3,"元旦"],[-31,"春节"]]}`。正日号表示放假，负日号表示补班。空数组表示该月没有特殊安排，来源失败的月份省略。手环在保存成功或内容完全一致后回同一 `id` 的 `ack`。离线时沿用有效缓存，不根据普通双休日推算休班。

## 预留（界面已就位、功能未实现）

- **信息流**（股指 / 汇率 / 热搜 / 快递 / RSS）：`ui/feeds/FeedsScreen.kt` —— 分类胶囊 + 五张占位卡，
  标注「第三阶段接入」，不渲染任何真实行情 / 快递单号 / 热搜数据。

## 首页设备样式图（按机型匹配）

首页 Hero 卡左上角不再是一张固定的矢量手环插画，而是按当前连接设备显示对应机型的外观图：

- 资源：`app/src/main/assets/device_art/<asset>.webp`，一台机型一张（当前 52 台：
  小米 / Redmi 手表 + 手环）。取「小米运动健康」3.62.0 机型图包的 `big_preview`
  （设备详情预览图，带表盘），按 alpha 裁剪、加 12px 透明边后缩到 450px 高
  （首页 96×150dp 在 xxhdpi 下的显示尺寸）转 WebP（quality=80 / alpha-quality=75，
  52 张合计约 0.59 MB，原 600px/quality=92 约 1.47 MB）。
- 匹配：`core/device/DeviceArtCatalog.kt`。设备名先做规范化（全角转半角、小写、
  去空白 / 标点、去「模拟」），再按「整名相等优先、否则最长别名包含」匹配；
  中文名、英文蓝牙名、型号代码（`o66cn` 等）都在别名里，变体（Pro / 陶瓷 /
  NFC / 42mm / 原神）天然压过基础名。图包里没有独立基础图的老机型（如只有
  NFC 版的 5/6/7/8），基础名挂在唯一代表图上。
- 回退：未连接 / 设备名未识别（用户自定义蓝牙名）时回退到原有
  `BandIllustration` 矢量插画，不会显示错误机型。
- 生成：机型表唯一真源是 `scripts/prepare-device-art.py` 的 `DEVICES`。
  新增机型时把图放进图包、在 `DEVICES` 增一条并重跑：

  ```bash
  cd android-companion
  python3 scripts/prepare-device-art.py --source /path/to/online_icons
  ```

  脚本会同时生成 assets 与 `core/device/DeviceArtData.kt`（生成文件，勿手改）。
  `DeviceArtCatalogTest` 会校验别名全局唯一、每个展示名能匹配到自己的图、
  目录里每张图都存在。

## 动效与预见式返回

导航外壳在 `ui/BandBoxApp.kt` + `ui/Navigator.kt`（route 栈 + 一次只进行一个的过渡）；
几何真源是 `ui/motion/PageMotion.kt`（纯函数，单测在 `app/src/test/java/com/lkjhg/bandbox/ui/motion/PageMotionTest.kt`），
时长 / 缓动集中在 `ui/theme/BandBoxMotion.kt`。页面几何是「进度的线性函数」，缓动只作用在时间上。

- **PUSH**：新页从右侧滑入盖住旧页；旧页向左退 28% 并被遮罩压暗，上层页边缘带阴影。
- **POP**：当前页向右滑出，下层页从左侧归位并变亮 —— 与 PUSH 严格镜像。
- **TAB**：整屏横向平移 —— 目标 Tab 在底栏上更靠右 → 界面往左平移（新页从右侧滑入），更靠左 → 往右平移；
  旧页与新页同速并排滑动、首尾相接，底栏保持不动。**刻意不做整页交叉淡化**：华为 / 鸿蒙（EMUI）上两层整页 alpha 合层会闪屏；
  现在任意一帧都不会透出窗口底色，两页全程不透明。
- **底栏**作为浮层固定在 Tab 上方，切换 Tab 时保持不动。进入详情页的第一帧就移除底栏和渐隐带，保留原页面的底部留白，避免内容跳动。
  返回时，底栏只在详情页滑开后露出的 Tab 区域内显示，取消手势时随页面一同收回。
- **预见式返回**（Android 14+ 边缘手势；`AndroidManifest.xml` 已开 `android:enableOnBackInvokedCallback`）：
  手势进行中当前页跟手滑出、下层页同步露出；提交后补完剩余路程，取消后从停下的位置回弹。
  左右两条边缘都支持，方向镜像。不支持预见式返回的系统 / 三键导航下走普通 POP 动画。
  栈底（Tab 页）时返回交给系统，播放系统自带的回桌面预见式动画。
  - 进度有两条来源，画的是同一套几何（`Navigator.onBackEvent` / `onAppBackEvent`）：
    系统返回手势交付的进度；以及**应用自己识别的边缘滑动**（`BandBoxApp.kt` 的 `edgeBackGesture`，
    只在屏幕左右 24dp 内起手、拖过 16dp 才接管）。后者兜住「系统不交付进度」的机型——
    Android 16+ 的窗口侧改用应用自己收到的触摸事件算进度，而部分 ROM 只在松手时补发一次返回、
    或把起点事件传成空（androidx 的回调非空声明会直接抛，整段手势的进度被丢弃），
    这类机型上平台路径没有进度，应用路径照常跟手。
  - 谁先开始谁驱动，另一条路径让位；应用手势提交后 400ms 内系统补发的返回不再出栈。
- **系统关闭动画**（Animator duration scale = 0）时全部退化为瞬切，手势预览也一并关闭。
- 任何新的导航请求都会先让进行中的过渡直接落到终点，不会叠出半截过渡，也不丢点击。

## 构建与测试

在本机 `android-companion/` 目录下：

```bash
cd android-companion
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
# 首次需要：sdkmanager "platforms;android-37.2" "build-tools;37.0.0"
# 本机 /opt 已装 Gradle 9.9.4，直接用（无需 wrapper 联网下载）：
/opt/gradle-9.9.4/bin/gradle :app:testDebugUnitTest :app:assembleDebug
# 其他机器可改用 wrapper（9.9.4）：./gradlew :app:testDebugUnitTest :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

- 本机 SDK 路径写在被 `.gitignore` 忽略的 `local.properties`（`sdk.dir=...`），不入库。
- 本机 `/opt` 下的 Gradle 9.9.4 / Kotlin 2.5.0 可直接用 `/opt/gradle-9.9.4/bin/gradle` 代替 `./gradlew`（wrapper 已同步到 9.9.4）。
- 依赖版本以 `app/build.gradle.kts` 为准：AGP 9.5.3 内置 Kotlin 2.5.0（用 `org.jetbrains.kotlin.android:2.5.0` `apply false` 指定 KGP 版本），Jetpack Compose 1.13.0，Miuix 0.9.5-rc06；更新 Miuix / Compose 时同步检查 SDK 平台要求（当前 Miuix 要求 compileSdk 37.2）。
- **release 体积优化**：`isMinifyEnabled = true` + `isShrinkResources = true`，并在
  `gradle.properties` 显式固定 `android.enableR8.fullMode=true`（R8 完全模式：压缩 +
  混淆 + 优化）；资源只保留 `zh` / `zh-rCN` 语言配置，`packaging` 剔除无用元数据。
  Gson 反射模型类与小穿戴 SDK 的 keep 规则见 `app/proguard-rules.pro`（别再把整个
  `core.**` 包 keep 掉，那会让 mock 通道等 release 用不到的代码留在包里）。
- 发行包参考体积：R8 开启前 9.4 MB（dex 24.5 MB 未压缩），开启后约 2.1 MB
  （dex 2.9 MB 未压缩；模拟器安装后 `/data/app` 约 5.2 MB，含 ART vdex/odex）。
- 没有 `app/libs/*.aar` 时，开源构建仍可正常 `assembleDebug`（全部 SDK 访问走反射）；
  `assembleRelease` 会明确报错要求 AAR + 发行签名，不会静默出无 SDK 的正式包。

## 打包工具（mock / AAR 两条通道）

统一入口 `scripts/package.sh`，产物分通道落在 `android-companion/builds/debug/` 与
`builds/release/`（各自含 `SHA256SUMS.txt` 与 `说明.md`）：

```bash
cd android-companion

# 1) Debug / mock：模拟设备通道，不需要 AAR，用于模拟器、演示、联调
./scripts/package.sh --debug

# 2) Release / AAR：真实小米穿戴通道，必须本地有 AAR + 发行 JKS
./scripts/fetch-wear-sdk.sh     # 首次：从 Vela 官方 demo 下载并校验 AAR 到 app/libs/
./scripts/make-keystore.sh      # 首次：sign/release PEM -> 本地 JKS + keystore.properties
./scripts/package.sh --release
```

- `--debug` 的 `BuildConfig.BANDBOX_TRANSPORT = mock`，**不把 AAR 打进包**（`releaseImplementation` 只作用于 release）。
- `--release` 的 `BuildConfig.BANDBOX_TRANSPORT = xiaomi`，打包 AAR，强制校验：
  包名 `com.lkjhg.bandbox`、versionName 与手环端一致、签名 `CN=com.lkjhg.bandbox`、
  AAR 类确实进入 dex；未安装小米运动健康时首页显示可操作引导而不是崩溃。
- `fetch-wear-sdk.sh` 从 `quickapp-vela/interconnect_dev_test_demo.zip` 取
  `xms-wearable-lib_1.4_release.aar`，校验固定 SHA-256；AAR 是闭源厂商 SDK，
  `app/libs/*.aar` 已被 `.gitignore` 忽略，**绝不入库**。
- `make-keystore.sh` 只接受 CN 为 `com.lkjhg.bandbox` 的既有证书，随机生成口令，
  JKS 与 `keystore.properties` 均被忽略且权限 600。

## 通信通道

- 传输层是 `WearTransport` 抽象（`core/transport/WearCompanionClient.kt`）；
  `WearCompanionClient` 在其上统一维护连接状态、收发计数、RTT、5s 心跳与日志脱敏。
- **debug = mock**：默认 `BuildConfig.BANDBOX_TRANSPORT = mock`，使用 `MockWearTransport`
  （模拟「小米手环 10（模拟）」，RTT 42ms，四协议回执）。只用于演示与自动化，不触碰真实设备。
- **release = Xiaomi**：默认 `xiaomi`，经 `AndroidXiaomiWearBridge` 使用可选 AAR：
  `getNodeApi().getConnectedNodes()` → 申请 `DEVICE_MANAGER` 权限 → `MessageApi.addListener`
  收消息、`sendMessage` 发消息。生产签名包必须与手环端同包名、同证书，否则小米穿戴拒绝互通。
- **无 AAR / 无小米运动健康时**：状态分别落到 `SDK_UNAVAILABLE` / `APP_NOT_INSTALLED`；
  首页给「安装 / 打开小米运动健康」引导，四项功能的本地部分仍可打开，发送按钮会明确报未连接。
- **通道切换只在 debug 设置页出现**：正式包启动时强制 `xiaomi`，设置界面不保留通道切换栏。
- **真实互通尚未验证**：本环境没有真机与小米运动健康，release 包只验证了打包、签名、SDK 类进入 APK
  与无宿主时的引导路径；真机四项功能需在装有小米运动健康的手环环境签收。

## 安全

- **OTP 账户仅内存、不落盘**：账户对象只存内存，密钥不写日志、不持久化
  （`feature/otp/OtpAccounts.kt`、`feature/otp/OtpSync.kt`）。
- **日志脱敏**：通信层每条日志经 `TransportSanitizer`，掩码 `secret` / `secretKey` / `otpSecret` 字段与
  `otpauth://` 的 `secret=` 参数，只留 app/type/字节数/截断摘要
  （`core/transport/TransportSanitizer.kt`）。
- **仓库不含私钥 / JKS / AAR**：`.gitignore` 忽略 `*.jks` / `*.keystore` / `keystore.properties` /
  `local.properties` / `app/libs/*.aar` / `builds/`。本地 `app/libs/xms-wearable-*.aar` 是可选真机 SDK，
  不能提交；正式包由维护者本地打包。

## 截图

截图位于 `android-companion/screenshots/`（`01-home.png` … `13-release-home.png`、`06-lyrics-selected.png`、
`contact-sheet.png`）：

- `01`–`12` 来自模拟器上的 **debug/mock** 通道，用于界面走查；
- `13-release-home.png` 来自 **release/AAR** 包在未安装小米运动健康时的引导态；
- `06-lyrics-selected.png` 为歌词预览态（线上歌曲；SAF 本地 `.lrc` 同版式）+ 贴底发送钮。
- 以上截图已按 Miuix 主题重新采集（浅色 / 深色跟随系统，2026-12-25）。
- 截图不代表真实手环互通效果，真机效果需另做签收。

## 版本

- `versionName` 默认跟随手环端 `src/manifest.json`（当前 0.2.1）；
  `scripts/package.sh --version-name <版本>` 可显式覆盖（打伴侣单发的老主版本时用）。
- `versionCode` 默认**自动取号**：`scripts/package.sh` 扫全部 git worktree 的
  `android-companion/builds/*/说明.md` 与 APK 文件名，并上 `app/build.gradle.kts` 的默认值，
  取已用过的最大号 + 1（与手环端 `make-release.sh` 同一策略）；`--version-code N` 可显式覆盖
  （低于已用过的最大号会告警）。打包成功后脚本把最大号回写进 `build.gradle.kts` 默认值（只升不降），
  不带 `-P` 的 Android Studio 构建也不会拿到旧号。
- `scripts/package.sh --dry-run` 只打印即将使用的 `versionName` / `versionCode`，不构建、不跑测试。
- 伴侣取号线独立于手环端：手环产物在 `beta/` / `release/`（入库），伴侣产物在 `builds/`（不入库），两条线互不干扰。
