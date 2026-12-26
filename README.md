<div align="center">
  <img src="src/common/icon.png" width="112" alt="BandBox 应用图标" />

  <h1>BandBox · 小米手环百宝箱</h1>

  <p><b>52 个本地小工具，装进你手腕上那块 212 × 520 的窄长屏。</b></p>
  <p>离线运行 · 零收费 · 零授权 · 无第三方闭源依赖 · MIT 开源</p>

  <p>
    <a href="README_EN.md"><b>English</b></a> ·
    <a href="#功能预览">预览</a> ·
    <a href="#真实界面实拍">实拍</a> ·
    <a href="#功能一览">功能</a> ·
    <a href="#安装">安装</a> ·
    <a href="#构建与打包">构建</a> ·
    <a href="https://atomgit.com/gcw_MchqrexB/MiBandBox">AtomGit</a> ·
    <a href="https://github.com/lkjhg10576/MiBandBox">GitHub</a>
  </p>

  <p>包名 <code>com.lkjhg.bandbox</code> · 版本 <code>0.2.4</code>（versionCode 441）· 平台 Vela JS 快应用</p>
</div>

<img src="assets/promo/BandBox 头图 1200x800.png" alt="BandBox：小米手环上的 52 个本地工具" />

---

## 这是什么

BandBox 是给**小米手环 10 / 10 NFC / 11 / 11 NFC**（212 × 520 窄长跑道屏）、**小米手环 9 Pro / 10 Pro**（336 × 480 矩形屏）、**小米手环 9**（192 × 490 胶囊屏）和 **REDMI Watch 5 / 5 eSIM / 6**（432 × 514 方屏），以及 **Xiaomi Watch S3 / S4 / S4 Sport**（466 × 466 圆屏）、**S4 41mm / S5 41mm**（466 × 466 圆屏 352ppi 独立包）与 **S5 46mm**（480 × 480 圆屏）做的**纯本地**小工具箱，各机型一个安装包（包名相同，按机型选用）。Band 9 包自 `0.1.2-269` 起随 Beta 提供（Vela 4 引擎，真机校准项见发布说明）；**小米手环 11 自 `0.1.2-271` 起支持**（与手环 10 同为 212×520，沿用同一个标准包）；**REDMI Watch 5 / 5 eSIM / 6（`rw432`）已完成模拟器全量与传感器 E2E 验证，随后续 Beta 提供测试包**；**三套圆屏包（`watch466` / `watch466_41` / `watch480`）自本轮起随 Beta 提供**，安全区按圆方程逐盒收紧，模拟器与 41mm 物理可读性仍待真机复核。

手环的屏幕窄、可用空间小，通常只能看时间和步数。BandBox 把 52 个小工具塞进这块屏：计算、记录、倒数日、查农历、生成二维码、转摩斯电码、敲木鱼、跑马灯、播放本地歌词、生成动态口令……

手环端离线运行，**不收费、不注册**。可选的 Android 伴侣支持联网搜索歌词；新增的「信息流」分类里，股指行情、汇率换算、热搜榜与 RSS 阅读由手机伴侣取数后推送到手环，手环本身不直接联网，汇率换算可用本地缓存离线完成，RSS 支持最近 3 篇 × 3 页离线续读。

| 关键点 | 说明 |
| --- | --- |
| 工具数量 | **52** 个，覆盖实用、记录、趣味与系统信息四类场景 |
| 手环端联网请求 | **0**（没有第三方接口，没有埋点，没有广告） |
| 账号 / 付费 | **0**（无登录、无订阅、无激活） |
| 第三方闭源依赖 | **0**（除可选的官方 AstroBox 插件外无任何依赖） |
| 内置字体 | **0**（直接用 Band 10/11 系统字体 MiSans / MiLan Pro） |
| 许可证 | **MIT** |

> 手机端可选 [Android 伴侣](android-companion/README.md) 或 AstroBox 插件「BandBox辅助」，用于传输歌词、同步动态口令账户、导入二维码及闪传便签。

---

## 功能预览

资源页的 8 张 Preview 就是设备里的原始截图，没有排版拼贴。

**跑道屏 · 小米手环 10 / 10 NFC（212 × 520）**

| 主页 | 计算器 | 每日一言 | 日历 |
| :---: | :---: | :---: | :---: |
| <img src="assets/promo/preview-1.png" width="150" alt="主页" /> | <img src="assets/promo/preview-2.png" width="150" alt="计算器" /> | <img src="assets/promo/preview-3.png" width="150" alt="每日一言" /> | <img src="assets/promo/preview-4.png" width="150" alt="日历" /> |

**矩形屏 · 小米手环 9 Pro / 10 Pro（336 × 480）**

| 主页 | 体感游戏 | 投骰子 | 荧光棒 |
| :---: | :---: | :---: | :---: |
| <img src="assets/promo/preview-5.png" width="220" alt="主页" /> | <img src="assets/promo/preview-6.png" width="220" alt="体感游戏" /> | <img src="assets/promo/preview-7.png" width="220" alt="投骰子" /> | <img src="assets/promo/preview-8.png" width="220" alt="荧光棒" /> |

---

## 真实界面实拍

下面每一张都是 **Vela 模拟器（小米手环 10 skin，212 × 520）里跑起来的真实界面**，不是设计稿。

|  |  |  |
| :---: | :---: | :---: |
| <img src="assets/screenshots/page_home_grid.png" width="180" alt="首页双栏网格" /> | <img src="assets/screenshots/page_00_calculator.png" width="180" alt="计算器" /> | <img src="assets/screenshots/page_04_calendar.png" width="180" alt="日历" /> |
| **首页**（双栏网格） | **计算器** | **日历**（农历 / ISO 周数） |
| <img src="assets/screenshots/page_05_sentence.png" width="180" alt="每日一言" /> | <img src="assets/screenshots/page_06_password.png" width="180" alt="密码生成" /> | <img src="assets/screenshots/page_09_time.png" width="180" alt="剩余时间" /> |
| **每日一言**（1000 条） | **密码生成** | **剩余时间**（本分 / 本时 / 今天） |
| <img src="assets/screenshots/page_10_storage.png" width="180" alt="存储空间" /> | <img src="assets/screenshots/page_11_fish.png" width="180" alt="木鱼" /> | <img src="assets/screenshots/page_23_morse.png" width="180" alt="摩斯密码" /> |
| **存储空间** | **木鱼**（今日 / 累计功德） | **摩斯密码**（自动播放 / 手动点划） |
| <img src="assets/screenshots/page_24_waste.png" width="180" alt="垃圾分类" /> | <img src="assets/screenshots/page_26_marquee.png" width="180" alt="跑马灯" /> | <img src="assets/screenshots/page_27_lyrics.png" width="180" alt="歌词本" /> |
| **垃圾分类**（200+ 词表） | **跑马灯**（横竖屏滚动） | **歌词本**（本地歌词 / 手机推送） |
| <img src="assets/screenshots/page_29_otp.png" width="180" alt="动态口令" /> | <img src="assets/screenshots/page_14_cps.png" width="180" alt="手速测试" /> | <img src="assets/screenshots/page_28_level.png" width="180" alt="水平仪" /> |
| **动态口令**（TOTP 本地生成） | **手速测试**（5 秒 CPS） | **水平仪**（双轴倾角） |
| <img src="assets/screenshots/page_31_about.png" width="180" alt="关于页" /> | <img src="assets/screenshots/page_30_settings.png" width="180" alt="设置页" /> | <img src="assets/screenshots/page_18_system.png" width="180" alt="系统信息" /> |
| **关于页**（应用图标 / 版本） | **设置页**（首页样式 / 工具分类 / 目标日卡片） | **系统信息**（型号 / 屏幕 / 存储） |

首页支持**双栏网格 / 单栏列表 / 分类单栏**三种样式切换（网格与列表的入口：应用列表最后的「设置」→「首页样式」；分类模式的入口：「设置」→「工具分类」开关，打开后首页直接列出 11 个工具类别，点进类别再单栏显示该类工具），顶部默认常驻最近的目标日倒计时（「设置」→「目标日不常驻」打开后，未设定目标日时顶部卡片收起，空出的空间全部留给工具列表）。单栏与双栏模式下支持**左右滑动翻页**（左滑下一页、右滑上一页；翻页键以下的右滑由应用接管翻上一页并拦截系统返回，翻页键以上的右滑仍触发系统返回、可正常退出应用），三栏与分类模式不启用。**支持长按管理工具**：在首页、分类详情或收藏页长按任意工具，即可快速**置顶**（最多 4 个，置于首页最前）、**收藏**（无上限，首页置顶区后生成快捷入口格）或**隐藏**（在首页及分类中隐藏，可在「设置」→「隐藏功能」中随时恢复）。

---

## 功能一览

### 🧰 实用工具

| 工具 | 说明 |
| --- | --- |
| 计算器 | 四则运算、括号、百分号、开方、幂 |
| 单位换算 | 12 类物理量、98 个单位，纯本地实时换算（长度 / 质量 / 温度…） |
| 日历 | 月视图，点选日期看农历、周几与 ISO 周数，左右切月 |
| 每日一言 | 1000 条积极短句（原创 + 开源语料筛选），可收藏，随机不重样 |
| 每日新知 | 每天固定一条科技小知识，跨天自动更换，「换一条」随手读 |
| 史载今日 | 全年 366 天史实条目，可上下滚动看全；当天没有史实时才显示一条小知识兜底 |
| 剩余时间 | 本分钟 / 本小时 / 今天 / 本周 / 今年倒计时 + 进度条 |
| 密码生成 | 长度 8–32，字符集可勾选，收藏夹 |
| 摩斯密码 | 文本转电码、自动播放、手动点划 |
| 快捷生码 | 文本 / 网址 / WiFi 二维码，支持收藏备注、≤20B ASCII 横屏条形码（Code128）与手机导入 |
| 垃圾分类 | 200+ 物品词表，五分类 |
| 亲戚称呼 | 三姑六婆关系链计算（6 层内），支持正查 / 反查、男女视角切换；同性关系与超长链出彩蛋 |
| 日期计算 | 两日期间隔天数；生日算年龄：周岁 + 剩余天数、四位小数近似 |
| 时区换算 | 全球 230+ 城市（覆盖各国首都与跨多时区国家），支持 24 小时时间输入、中文/拼音/UTC 搜索与自动夏令时 |
| 计数器 | 中心大数字，上「+」下「−」，每点一次长振一下并 ±1，可计负数 |

### 📝 记录与互联

| 工具 | 说明 |
| --- | --- |
| 笔记本 | 新建 / 编辑 / 重命名 / 二维码分享 / 删除，支持经「设置 → 从手机传输」接收手机便签 |
| 记账 | 选分类输入收支，确认前预览今日可用金额，支持月预算、明细编辑和支出排行 |
| 日常打卡 | 自定义习惯与每日目标，点卡片 +1、长按编辑，跨天自动结转连续与累计达标天数（上限 12 项） |
| 目标日 | 倒数 / 纪念日，两步式日期选择，本地保存 |
| 记分牌 | 红蓝计分 + 计时器 |
| 动态口令 | TOTP 本地生成 + 倒计时环，手机插件批量导入 / 编辑 / 删除并同步（详见下文） |

### 🎲 趣味玩法

| 工具 | 说明 |
| --- | --- |
| 荧光棒 | 整屏单色循环，可暂停，最亮常亮 |
| 红光手电 | 红光 / 暖橙 / 白光 / 冷光，亮度拉满，进入即亮屏 |
| 快捷色卡 | HEX / RGB 输入色值实时预览（两种格式互转），点「查看」全屏看色，轻触或右滑退出；查看期间可高亮屏幕、保持亮屏（选择会记住） |
| 桌面伴侣 | 横放当桌面钟，支持十档亮度、跟随系统亮度和保持常亮。普通模式可显示秒钟，或切换到带日期、目标日倒计时和电量的精美样式。番茄钟默认专注 25 分钟、休息 5 分钟，共 4 轮，三项均可设为 1–99。左上橙色表示专注、蓝色表示休息，左下显示当前时间，右侧显示状态和当前/总轮次（如「专注中 1/4轮」）。每轮包含专注和休息，全部结束后时钟继续走时。长按 1 秒短振提示后退出（系统返回手势与返回键均已屏蔽，仅支持长按退出），再次开始从第 1 轮计时。圆屏机型上精美样式与番茄钟改为纵向堆叠版式，并保留双击把界面旋转 90°。激活期间屏幕保持高亮 |
| 跑马灯 | 文字、字号、速度、颜色；竖屏横向滚动，横屏把内容旋转 90° 后滚动。圆屏机型只给「播放」一个入口（统一竖屏起播），进播放页后双击转屏决定方向 |
| 歌词本 | 本地歌词、自动滚动、横竖屏，支持经「设置 → 从手机传输」接收手机推送的歌词 |
| 水平仪 | 双轴倾角小圆点 + 十字准星，可校准归零；绿 / 蓝 / 橙 / 红 四档随倾斜程度切换 |
| 体感游戏 | 加速度计体感小游戏：体感手枪（屏幕朝侧举枪稳住瞄准 · 抖腕射击 · 5 发弹匣可换弹）与空气投篮（翻腕手心朝上稳住准备 · 向上投出 · 自动计分），就绪与得分都有振动提示，运行期间屏幕常亮；灵敏度分 低/中/高 三档，在游戏选择页底部设置并记住，决定准备姿势的标准程度与触发所需的动作幅度 |
| 魔方计时 | 体感计时带：点「准备」后手平放待命，翻腕起表、再平放收表，毫秒精度；起表与收表各长振一次，准备时短振一次；上滑查看最近 5 次成绩与最近 30 次平均 |
| 答案之书 | 随机答案，淡入展示 |
| 木鱼 | 自绘木鱼，今日 / 累计功德，自动敲击，本地保存 |
| 振动器 | 短振 / 长振 / 节奏，间隔可调 |
| 节拍器 | 输入 BPM 与拍号（无 / 2/4 / 3/4 / 4/4 / 6/8），首拍强振橙灯、次拍弱振蓝灯，运行期间常亮 |
| 显示测试 | 12 种纯色，检查坏点与色偏 |
| 手速测试 | 独立「开始」按钮，5 秒倒计时 + CPS，结算后点屏幕不会误触重开 |
| 反应测验 | 5 轮随机延时反应测速，支持「视觉变色」与「触觉盲测」双模式，保存分模式最佳均值 |
| 节拍测定 | 不限时，跟着节拍点屏幕，按最近 8 拍实时算 BPM，点「结束」定格结果；打点反馈固定弱档（短振），不可调 |
| 今日饮食 | 吃什么 / 喝什么随机 |
| 随机数 | 区间调整 + 滚动抽取 |
| 轻量随机 | 骰子（单/双）、抛硬币、随机字母，滚动动画出结果 |
| 数字滚动 | 自动递增计数器，间隔可调 |

### 🖥 系统信息

| 工具 | 说明 |
| --- | --- |
| 系统信息 | 型号、系统、屏幕、设备标识、存储 |
| 性能测试 | 对象 / 数组 / 数学 / 排序四项参考分 |
| 存储空间 | 已用 / 可用 / 总量环图 |

---

## 特色功能

### 记账

| 预算与分类 | 记账前预览 | 收支明细 | 月统计 |
| :---: | :---: | :---: | :---: |
| <img src="assets/screenshots/ledger-band10.png" width="150" alt="预算与分类" /> | <img src="assets/screenshots/ledger-band10-entry.png" width="150" alt="记账前预览" /> | <img src="assets/screenshots/ledger-band10-list.png" width="150" alt="收支明细" /> | <img src="assets/screenshots/ledger-band10-stats.png" width="150" alt="月统计" /> |

在「记录查询」里打开「记账」，点分类、输金额、点「确定」即可记一笔。点「全部」在 19 个支出分类和 5 个收入分类间选择。长按首页的任一常用分类可替换或交换位置。「明细」可改金额、日期、分类和备注，删除需要再点一次确认。「统计」可按月查看收入、支出、日均支出、上月支出和分类占比。

点顶部卡片设置每月支出预算，输入 0 即可关闭。每天把扣除前几天支出后的余额均分给包括今天在内的剩余天数，再减去今天的支出。收入单独统计。未设预算时显示今日支出，首笔支出满 14 天后可与此前 14 个自然日的日均支出比较，设置预算时可看到按本月天数折算的参考值。

账本保存在设备本地，最多 1,000 笔，满额时保留旧记录并提示清理。手动使用「数据备份」时，收支和备注会随全量备份传到手机。

### 📌 首页长按工具管理（置顶 / 收藏 / 隐藏）

无论使用网格、列表还是分类单栏样式，长按任意工具均可弹出管理菜单：
- **功能置顶**：最多可置顶 4 个高频工具，置顶后自动排在首页最前端（分类单栏模式下亦会在顶部单栏展示，所属分类保留双显示）；
- **功能收藏**：收藏工具数量不设限制，收藏后将在首页置顶区后生成「收藏功能」入口格，点击直达个人收藏夹；
- **隐藏功能**：临时或长期不用的工具可一键隐藏，不在首页及分类列表显示；随时可在「设置」→「隐藏功能」中查看并取消隐藏（隐藏时会自动从置顶和收藏中移除）。

### 📱 从手机传输

所有手机到内容的接收都统一在手环「设置 → 从手机传输」页面完成：手机端决定本次要传入哪项功能，手环按协议自动存入对应功能（歌词本、动态口令、二维码收藏、笔记本、剪贴板）。手机伴侣打开时可自动唤醒手环并直接打开该页面。

**Android 伴侣**中打开「传输 → 歌词」，选择网易云音乐或 QQ 音乐，按歌名或歌手搜索，点选歌曲预览。也可选择本地 `.lrc` 或 `.txt` 文件。有词时间的歌词可选逐行、逐字或增强型逐字，只有行时间时直接逐行导入。在手环打开「设置 → 从手机传输」，再点手机上的「导入手环」。

**专辑图片**可为手环上已有的歌词设置三色渐变背景。在手机歌词页顶部切到「专辑图片」，搜索并点选网易云音乐或 QQ 音乐的封面。让手环停留在「设置 → 从手机传输」，在手机上选中歌词，确认预览后点「应用渐变背景」。手机只发送歌词名和三个色值，竖屏、横屏与逐字模式共用这份配色。

在手环播放页点「更多 → 显示方式 → 逐字」。有逐字时间的歌词会随节奏从左向右扫亮，亮白和灰色在笔画内柔和过渡。只有行时间的句子到点整行亮起，纯文本按默认节奏逐行播放。点「暂停」后可上下滑动翻看，点「继续」回到暂停时的进度。

**AstroBox 插件**支持推送本地文件。

1. 手机装 AstroBox 插件 **BandBox辅助**（源码在 `plugin/bandbox-helper/`）
2. 手环停在「从手机传输」页面（保持长亮）
3. 手机插件里点「选择 LRC 文件」→ 选一个 `.lrc`
4. 插件自动识别逐行 LRC、常规逐字 LRC、增强逐字 LRC（ESLyric），并自动剥离时间轴与元数据标签、还原成逐行纯文本，点「发送到手环」
5. 手环弹出「已接收：<歌名>」，歌词本里随即出现该条目

连接状态不再依赖 Vela 的 `getReadyState`（AstroBox 不是官方配套 App，该状态不可靠）：
手机插件每 5 秒主动向手环发一次 `hello` 心跳，手环收到即显示「已连接手机」；
手环也会发 `ping` 探活，插件回 `pong`（部分固件下手环→手机方向不可用，因此以手机心跳为准）。
插件在 `onUiRender` / `device-action` 时会注册手环消息接收，所以手环进页面时发出的 `ready`
也能被收到并回复。协议是本仓库自定义的 `bandbox-lyrics`（JSON 字符串，`app`/`v`/`type` 三个公共字段），
手环端实现见 `src/utils/lyricsTransfer.js`，插件端实现见 `plugin/bandbox-helper/src/protocol.js`，
两端各有一套单测。手机端宿主会把 `interconnect-message` 包在
`{addr, pkgName, payloadText, payloadHex}` 信封里，插件会先解包再解析。
传输通道只有 BLE `interconnect` 一条（`system.interconnect`），
没有局域网 HTTP 兜底。长歌词分片按 UTF-8 字节计量（中文 3 字节/字），
单片正文预算 = 12 KB − 256 B 外层预留 − 标题字节；含超长单行的文件会在插件端被拒绝导入。

### 🔐 动态口令（TOTP）

「动态口令」是内置第 30 个工具：手表本地生成 TOTP 验证码（M1 支持 TOTP / SHA1 / 6 位 / 30 秒，
字段模型与 otpauth 协议已为 HOTP、SHA256/512、8 位、自定义周期预留），与手机插件共享同一条
`bandbox-lyrics` BLE 通道（协议 `bandbox-otp`，靠 `app` 字段分流，互不干扰）。

**手表端**：列表页实时验证码 + 剩余秒；详情页大字验证码 + 倒计时环；编辑页手输 Base32
（走内置输入法）；设置页可调时间偏移（±300s）并说明明文存储风险；支持 otpauth URI 二维码导出
（可被标准 Authenticator 扫码）。密钥保存在手环本地 KV，写后立即落盘。

**手机插件**：插件顶部有「动态口令」Tab（与歌词同步同插件、同连接，无双插件注册冲突）：

1. 「拉取数据」从手环读取全部账户
2. 「批量粘贴」粘贴多行 `otpauth://` 文本导入（兼容 `\/`、`&amp;` 转义与 issuer 前缀），或逐条添加/编辑
3. 编辑/删除先写本地三态（baseline / local / deletedIds），点「保存修改」二次确认后按增量下发
4. 增量按单账户条目分片（每片 ≤ 12 KB），手环逐片确认；回执丢失时本地修改保留可重试
5. 检测到手表时间偏差 ≥ 5 秒会提示一键校时（`set_offset`，不改系统时间）

协议消息：`hello / ready / pong / list_accounts / accounts / sync_delta / set_offset /
chunk / ack / err / progress`，两端实现见 `src/utils/otpProtocol.js` 与
`plugin/bandbox-helper/src/otpProtocol.js`（常量与行为一致），算法内核
`otp.js` 双端逐字一致（SHA-256 校验），RFC 4226/6238 向量全量通过。

**安全须知**：密钥以明文存于手环本地文件（Vela 无加密存储 API），请勿把手环当作唯一 2FA
设备；建议在插件「批量导出」中离线备份 otpauth 文本。时间校准只有手动偏移与手机辅助提示，
不做联网校时。与 WhistleO 官方插件/应用互不相通（包名与协议封装不同，仅数据格式兼容）。

---

## 安装

### 方式一：AstroBox（推荐）

在 **AstroBox** 应用里搜索 **BandBox**，直接安装；更新同理。手机侧的「BandBox辅助」插件是**可选**的，
只有需要手机推歌词 / 同步动态口令时才装。

### 方式二：手动安装 `.rpk`

从 `release/` 或 `beta/` 目录取 `.rpk`，覆盖安装：

```bash
adb push BandBox.rpk /data/app/com.lkjhg.bandbox.rpk
adb shell pm install /data/app/com.lkjhg.bandbox.rpk
adb shell am start com.lkjhg.bandbox
```

> 不要用 `rm -rf /data/app/<pkg>` + `unzip` 的方式安装：那样 AMS 里会残留
> 「文件已删、状态还在」的坏应用，之后 `am start` 只出黑屏。用 `pm install` 覆盖即可。

### 方式三：从源码构建

```bash
npm install
npm run gate           # 发行门禁：只读静态检查，失败即阻断
npm run build          # 开发包：dist/*.debug.*.rpk
npm run build:jsc      # 生成 jsc 字节码，更接近发布包
```

`aiot-toolkit` 已写入 `devDependencies`。如果使用 AIoT-IDE 的内置工具链，也可在 IDE 中直接构建。
`build` / `build:jsc` 的 `pre*` 钩子会先跑门禁，规则见 `tools/release-gate.mjs` 文件头。
发布包需要自己的签名证书（`aiot release`），开发/模拟器验证用 `npm run build` 即可。

---

## 构建与打包

本项目有两条构建通道，版本号策略与产物目录不同，**打包模式也不同**：

| 通道 | 什么时候打 | 打包模式 | 版本号 `versionName` | `versionCode` | 产物目录 |
| --- | --- | --- | --- | --- | --- |
| **Beta** | 没有特殊要求时的默认动作 | development（`aiot build`） | **默认不变**（仅明确要求时升） | **+1** | `beta/BandBox-<版本>-<versionCode>/` |
| **发行版** | 明确要求「打包一个新发行版」 | production（`aiot release`） | **升** | **严格递增取号** | `release/BandBox-<版本>/` |

- **Beta 是「下个版本的测试」**：Beta 打的不是已发布版本的复刻，而是**下一个版本号的测试包** —— 所以 Beta 的版本号可以比当前发行版更高（发行版 0.1.1、Beta 0.1.2 之类），这是正常的，不是版本错乱。
- **但版本号不是每次 Beta 都升**：默认只升 `versionCode`（+1）、版本号保持不变；**只有明确要求升版本号时**才动 `versionName`（`--ver <版本>`）。升版本号时 `versionCode` 照旧 +1。

- 两种模式的产物内容一致：`.rpk`（jsc 字节码）+ `BandBox辅助.abp`（插件源码现编）+ `SHA256SUMS.txt` + `说明.md`。
- 发行版走 production 模式：JS 压缩混淆、剔除 `.map`、用发行证书签名；Beta 不压缩不混淆。
- **rpk 文件名里的 `.debug.` / `.release.` 段只表示打包模式，不是包名** —— 包名始终是 `com.lkjhg.bandbox`。
- **不再产出 zip 压缩包**，直接用目录里的 `.rpk` 覆盖安装。
- **分支 × 机型组**：`main` 分支只出非圆屏包（band10 / pro336 / band9 / rw432），`circle` 分支只出圆屏包（watch466 / watch466_41 / watch480）。`--all-profiles` 按当前分支过滤，`circle` 不带参数默认出全套圆屏包；跨组选 profile 会直接报错。
- **`versionCode` 必须严格递增**：发行版取「所有已构建产物用过的最大号 + 1」（脚本扫全部 git worktree），`--code <n>` 可显式指定；跨分支组装同一次发布时用 `--code` 对齐同号。分发平台按「包名 + versionCode」判新旧，撞号会被当成旧包拒收；手环覆盖安装同理。
- **上架分发平台**：平台只认包内 `manifest.json` 的版本号，控制台不改已签名包的版本。上架前用 `node tools/verify-rpk.mjs <rpk>` 确认包内版本与验签结果；打包脚本出包后会自动逐个校验，不过即中断。
- 打包命令：

  ```bash
  # Beta（默认：main 出 band10；circle 出全套圆屏三包）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta
  # Beta（当前分支机型组一次出齐：--all-profiles 按 main / circle 过滤）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --all-profiles
  # Beta（明确要求升版本号时：--ver 升版本号，versionCode 照旧 +1）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --ver 0.1.3
  # 发行版（版本提要写 notes/<版本>.md，会自动插进说明.md）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --release <版本> --notes notes/<版本>.md --all-profiles
  ```

  本机必须带 `copyfile-shim.cjs` 垫片，否则 `build:jsc` 会被沙箱的 `copy_file_range` 拦成 `EPERM`。
- 发行证书放在 `sign/release/`（优先）或 `sign/`，该目录不入库；**发行版必须有自签发行证书、证书 CN 等于包名、且证书 subject 带齐官网要求的 7 项**（国家名称 `C` / 省份 `ST` / 城市 `L` / 组织名称 `O` / 组织单位名称 `OU` / 名称与姓氏 `CN` / 邮箱地址 `emailAddress`），缺证书、用成工具链自带的 `CN=localhost` debug 证书、或少字段时脚本与门禁 R12 都直接报错中断（生成：`bash tools/gen-release-cert.sh`；只改 subject 不换私钥、不影响老用户覆盖升级：`bash tools/gen-release-cert.sh --force`）。
- 版本号四处同步（`src/manifest.json`、`package.json`、关于页、设置页）由脚本自动完成，门禁 R6 复核。
- 发行前必过 `npm run gate`（`tools/release-gate.mjs`）。

完整约定见仓库根目录 `AGENTS.md` 与 `beta/README.md`。

---

## 目录结构

```
src/
├── manifest.json          57 条路由、权限、features
├── app.ux                 全局 KV / 互联初始化
├── common/                自绘图标、公共图
├── components/
│   ├── BackBtn.ux         统一返回按钮
│   └── Ring.ux            弧形进度环（原生 progress arc）
├── data/                  自建数据集（apps/quotes/answers/food/history/waste/morse/colors/perf）
├── utils/                 kv / fs / docs / time / haptic / router / calc / inputResult / textInput / keyboardText / homeLayout
│                          interconnect（手机互传通道）/ lyricsTransfer（歌词传输协议）
│                          otp / otpAccounts / otpProtocol（动态口令内核与协议，双端一致副本）
│                          otpStore（口令存储）/ otpBridge（常驻接收层）
│                          marqueeState（跑马灯配置的跨页同步传递）
└── pages/                 统一接收页位于 set/transfer（设置 → 从手机传输），含 input 文本输入页与 otp/ 动态口令页

plugin/
└── bandbox-helper/       AstroBox 插件（API Level 4）：手机端选 LRC 并推送 / 动态口令账户同步

assets/                    README 用的宣传图、实拍截图、收款码
```

---

## 性能

工具链把每个页面打成独立 bundle，公共模块原本在每个 bundle 里各有一份副本。
现在公共模块统一挂在全局单例上（`src/global.js` + `src/utils/g.js`），
页面只 import shim；各页的 20s 时钟合并成一个全局时钟（`src/utils/clock.js`）。

| 指标 | 优化前 | 优化后 |
| --- | --- | --- |
| rpk 大小 | 966,411 B | **843,511 B**（−12.7%，production 构建实测） |
| bundle 原始总量 | 8,712,032 B | 6,424,824 B（−26.3%） |
| router / file / kv 模块副本 | 59 / 37 / 23 | **1 / 1 / 1** |
| 20s 时钟定时器 | 49 个 | **1 个**（无订阅时自动停） |
| PNG 资源 | 102 张 / 156,869 B | 62 张 / 100,918 B（RGBA，保留抗锯齿边缘） |

包体大小可自行复现：`npm run build:jsc` 后看 `dist/*.rpk` 的大小；
本表其余指标由内部工具链实测，工具链本身不入库。
桌面伴侣「精美样式」的自绘数字图（10 张，42,612 B；源图字高 380 = 旧版 190 的 2×，
圆屏堆叠版式的大字号仍按源图缩小显示）含在上表 PNG 资源里。
源图翻倍让这 10 张遮罩从 20,398 B 增至 42,612 B（+22,214 B）；圆屏堆叠版式只新增
Clock 页模板与试算几何，不新增其它图片资源。

---

## 已知限制

- 文本输入使用随包内置的 `Vela_input_method` 组件（MIT），支持中文拼音、英文、数字；短字段在页面内直接输入，长文本（笔记正文、歌词正文）在独立编辑页输入。
- 手环歌词本离线播放。在线搜索在 Android 伴侣上进行，歌词和时间轴的可用性取决于所选平台及歌曲版本。
- 「从手机传输」需要手机端安装 Android 伴侣或 AstroBox 插件「BandBox辅助」，传输时手环需停留在「设置 → 从手机传输」接收页。
- 动态口令密钥明文存储（Vela 无加密存储 API），仅适合低敏账户或做备用 2FA；
  时间校准依赖手动偏移 / 手机提示，不联网校时。
- 性能分为相对参考值，受温度、后台任务和模拟器影响。
- 荧光棒与跑马灯用原生 `@keyframes` 驱动（软件渲染的满帧重绘），长亮页面注意发热；
  动画在 `play.ux` / `textShow.ux` 里，真机若帧率不达标可改回 JS 定时器。
- 模拟器里的快应用绘制区域为 212×466（底部 54px 为系统手势栏）；真机照片显示可继续绘制到约 500，但底部是药丸屏收窄区，仅适合居中窄内容。
- 模拟器冷启动约 10 秒，是 Vela 运行时调试器发现超时导致；真机通常更快。
- 模拟器的鼠标/触摸坐标与画面存在约 40 px 偏移，自动化截图时需自行校准；真机触摸正常。
- Vela 模拟器镜像的文本渲染不稳：重装应用后偶发整页中文变豆腐块或错位，
  重启模拟器（清字体缓存）后恢复。这是模拟器侧的问题，手表真机不受影响。
- 仅适配小米手环与 REDMI Watch：212 × 520 跑道屏（Band 10 / 10 NFC / 11 / 11 NFC）、336 × 480 矩形屏（9 Pro / 10 Pro）、192 × 490 胶囊屏（Band 9）与 432 × 514 方屏（REDMI Watch 5 / 5 eSIM / 6，`rw432`）各有一个安装包；圆屏另有三套：466 × 466 @326ppi（Watch S3 / S4 / S4 Sport，`watch466`）、466 × 466 @352ppi（S4 41mm / S5 41mm，`watch466_41`，物理屏更小故单独收紧安全区与字号）、480 × 480（S5 46mm，`watch480`）。不支持手机与平板。圆屏包随 Beta 提供，模拟器与真机项复核完成前不算正式支持。Band 9 自 0.1.2-269 起随 Beta 提供（Vela 4；designWidth 与底部安全区待真机校准，见发布说明）。Band 11 自 0.1.2-271 起支持（与 Band 10 同几何，沿用标准包）。9 Pro 与 REDMI Watch 5/6 暂以模拟器验证，真机项标注于发布说明。

---

## 贡献与致谢

欢迎提 Issue、PR 或直接改代码提交。改动请先跑一遍 `npm run gate`，门禁不过不予合并。

感谢小米 Vela 平台、AstroBox 平台、米坛社区，以及各开源社区提供的文档与示例。没有你们，这个项目将无法诞生。

---

## 赞助

本项目开源免费，若你从任何渠道购买，请立即申请退款，并前往官方渠道下载。若你愿意小小的赞助作者一杯咖啡，作者将感激不尽，并会在赞助者名单中写上你的名字！

| 微信 | 支付宝 |
| :---: | :---: |
| <img src="assets/sponsor/wechat.png" width="220" alt="微信收款码" /> | <img src="assets/sponsor/alipay.png" width="220" alt="支付宝收款码" /> |

---

## 许可

- 本项目源码以 **MIT** 协议开源。
- 字体使用设备系统字体（Band 10/11 的 MiSans / MiLan Pro），不内置字体子集。
- 内置输入法组件来自 [NEORUAA/Vela_input_method](https://github.com/NEORUAA/Vela_input_method)（MIT），许可证见 `src/components/InputMethod/LICENSE`，在此感谢该作者对 Vela 提供输入法的支持。
- 计算器的科学函数与按键语义借鉴 [Open_Modular_Boardgame_Companion](https://github.com/MinimumBubble11/Open_Modular_Boardgame_Companion)（MIT, Copyright (c) 2025 MinimumBubble11）；求值引擎为本项目自研，在此致谢。
