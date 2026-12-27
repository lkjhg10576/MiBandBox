# BandBox 仓库约定

面向所有在本仓库干活的助手（AI 或人）。这里只写**必须照做**的规则、约束与操作口径，
不写项目介绍，也不展开历史决策与事故经过——那些统一存 PowerContext（见「记忆存储」节）。

## 打包与发行

| 通道 | 什么时候打 | 打包模式 | 版本号 `versionName` | `versionCode` | 产物目录 |
|---|---|---|---|---|---|
| **Beta** | 用户**没有特殊要求**时的默认动作 | development（`aiot build`） | **默认不变**（仅用户明确要求时升） | **+1** | `beta/BandBox-<版本>-<versionCode>/` |
| **发行版** | 用户**明确要求**「打包一个新发行版」 | production（`aiot release`） | **升** | **严格递增取号** | `release/BandBox-<版本>/` |

- **Beta = 下个版本的测试包**：`versionName` 可以比当前发行版更高（正常，不是版本错乱）。**没明确说升版本号就只升 versionCode**（+1）；升版本号时 versionCode 照旧 +1，两件事别混着改。
- **分支 × 机型组（2026-12-06 用户定）**：`main` 只出非圆屏包（band10 / pro336 / band9 / rw432），`circle` 只出圆屏包（watch466 / watch466_41 / watch480）。`--all-profiles` 按当前分支过滤 `profiles/*.json`；`--profile <id>` 选跨组机型直接报错；`circle` 不带选择参数时默认出全套圆屏包（该分支没有基线包可出）。圆屏与非圆屏共用一棵源码树（运行期 `SHAPE` 分支隔离），但出包必须按分支分工：`main` 的圆屏替换表可能还没同步圆屏轮修复，`circle` 的非圆屏替换表也还没做该分支回归。
- 产物内容两通道一致：**本分支机型组每设备一个 rpk**（jsc 字节码）+ `BandBox辅助.abp`（插件源码现编，全 profile 共用一份）+ `SHA256SUMS.txt`（覆盖全部 rpk）+ `说明.md`（注明各 rpk 适用机型）。完整发布 = 两分支各自出包后合并同一版本的上架清单。
- 打包模式差异：发行版 production = JS 压缩混淆、剔 `.map`、发行证书签名；Beta development = 不压缩不混淆。
- **rpk 文件名里的 `.debug.` / `.release.` 段只表示打包模式，不是包名**。包名恒 `com.lkjhg.bandbox`，`manifest.json` 的 `config.debug` 为 `false`。
- **发行证书**：production 按 `sign/release/{certificate.pem,private.pem}` → `sign/{certificate.pem,private.pem}` 顺序找证书（`sign/` 被 .gitignore 忽略，私钥绝不入库）。**发行版必须自签发行证书，且 CN 必须等于包名**；工具链自带默认证书（CN=localhost）是 debug 证书，缺证书**绝不允许兜底复制它**。生成：`bash tools/gen-release-cert.sh`（CN 自动取 `src/manifest.json` 包名，镜像到 `sign/debug/` 供 development 共用）。
- **证书 subject 必须带齐 7 项**（C/ST/L/O/OU/CN/emailAddress，缺一项不构成合格签名文件）：`C=CN`、`ST=Tianjin`、`L=Tianjin`、`O=BandBox`、`OU=lkjhg10576`、`emailAddress=17726063360@163.com`、`CN=com.lkjhg.bandbox`（CN == 包名）。省/市用拼音（平台按 ASCII 解析最稳）。改值：`CERT_ST=… CERT_L=… CERT_OU=… CERT_EMAIL=… bash tools/gen-release-cert.sh --force`。**`--force` 默认沿用现有私钥只重签 subject**（签名身份不变，老用户可覆盖升级）；明确要换签名身份才加 `--new-key`（老用户须卸载重装、本地数据丢）。门禁 R12 与 `tools/verify-rpk.mjs` 都核对 7 项齐全。
- **不再产出 zip 压缩包**。

### 包名与 versionCode 规则

- 包名真源只有 `src/manifest.json` 的 `package` 字段；**包名必须六处同步**（见「其它硬约束」）。换包名 = 平台上是**另一个应用**（控制台包名一旦确认不可更改，须按新包名重建应用条目）；手环上新旧包可共存互不覆盖，老包数据留在旧应用里。
- 发行版 `versionCode` 取「所有已构建产物用过的最大号 + 1」（脚本扫**全部 git worktree** 的 `beta/*/说明.md` 与 `release/*/说明.md`，两分支共用一条版本线；发行版重建时排除自己目录，重打同号）。**同号会被平台与手环覆盖安装判旧包拒收**。`--code <n>` 显式指定；跨分支组装同一次发布时，后出包的一侧用 `--code` 显式对齐同号。改取号规则时 AGENTS.md / README 的通道表同步改。

### 上架分发平台

- 平台只认**包内 `manifest.json` 的 `versionName`/`versionCode`**，控制台不改已签名包的版本（改任一字节验签失败装不上）。上架前确认**控制台版本 == 包内版本**（`node tools/verify-rpk.mjs <rpk>`）；平台已登记版本号必须小于新包 versionCode，被拒先查撞号。
- **`downloads/` 包体必须本地先入库**：控制台「更新仓库 manifest 与资产」只写 `manifest_v2.json` 与 `media/`，**不上传 `downloads/*.rpk`**，只在清单写 `downloads.<机型>.file_name`；审核按 `resource.csv` 钉住的 `repo_commit_hash` 去提交里找文件，缺文件直接打回。**顺序**：出包 → 包按原文件名复制进 `downloads/`（`.gitignore` 已 `!downloads/*.rpk` 放行入库）→ 提交推送 → 控制台编辑提交 → `node tools/astrobox-sync.mjs` 拉回清单（`--check` 校验引用完整性）+ 门禁 R13 复查。详见 `notes/astrobox-submit.md`。

### 打包命令

  ```bash
  # Beta（默认，development 模式；版本号不动，只升 versionCode）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta
  # Beta（多包：本分支机型组一次出齐，同一产物目录；main = 非圆屏四包，circle = 圆屏三包）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --all-profiles
  # 只查看当前分支的机型组与将构建的 profile（不出包）
  bash tools/make-release.sh --list-profiles --all-profiles
  # Beta（用户明确要求升版本号时：--ver 升版本号，versionCode 照旧 +1）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --ver 0.1.3 --all-profiles
  # 发行版（production 模式，产物文件名带 .release. 段）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --release <版本> --notes notes/<版本>.md --all-profiles
  # 发行版临时退回 development 打包（排查用，默认不启用）
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --release <版本> --dev-build
  ```

  本机必须带 `copyfile-shim.cjs` 垫片，否则 `build:jsc` 被沙箱 `copy_file_range` 拦成 `EPERM`。
- **`--ver <版本>`** 只在用户**明确要求**升版本号时传（同步升 versionName：快应用 5 处 + 插件 4 处）。发行版提要写 `notes/<版本>.md`，脚本自动插进产物 `说明.md`。`--prune` 只清 `release/` 旧发行版目录，不动历史 zip，也不影响 `beta/`。

## 插件上架 AstroBox 官方插件源

手机端插件（`plugin/bandbox-helper/`）走另一套流程（细节 `notes/astrobox-plugin.md`）：

- 上架 = 往官方插件源仓 `AstralSightStudios/AstroBox-NG-Plugin-Repo` 的 `index.txt` **末尾追加一行**作者仓 raw 基地址（末尾斜杠必须留），提 PR 即可，不用控制台。
- 真源在 AtomGit `atomgit.com/gcw_MchqrexB/bandbox_helper`，用平台仓库镜像单向 push 到 `github.com/lkjhg10576/bandbox_helper`（市场只认 GitHub raw）。**镜像仓必须公开、分支必须 `main`**（否则 404，插件在市场静默消失）。
- 发布目录三件套必须同目录：`manifest.json` + entry(wasm) + icon（`scripts/build.mjs` 已把 manifest 与 icon 拷进 `dist/`，dist 即发布目录），缺一个客户端下载就失败。
- 发布命令：`cd plugin/bandbox-helper && node scripts/publish.mjs`（构建 → 同步 → 推 AtomGit → 轮询校验镜像）。改插件后重跑同一条；`manifest.json` 的 `version` 要升，市场才认新版本。
- 国内 `gh` 走 git 协议克隆极慢，**用 `gh api` 的 `/contents` 与 `/pulls` 提交**。

## 产物不许手改

- **签名后的 rpk 一律不许手工改**（不 unzip 重打包、不塞文件、不改任何字节）——rpk 签名块夹在文件区与中央目录之间，任何二次写入即失效 = 手环拒装。要改内容**重新出包**；包装不上先跑 `node tools/verify-rpk.mjs`（签名没了 ≠ 没走 jsc，别误判）。
- 三道防线：① `tools/verify-rpk.mjs` 判包内混装（出现 `.rpk`/`.abp`、包根非 `app.jsc`/`manifest*.json` 文件即失败）；② `make-release.sh` 产物落盘后再跑一遍验签 + `sha256sum -c`；③ 门禁 R14 构建前扫 `release/`、`beta/` 全部产物（签名块缺失 / 包内混装 / `SHA256SUMS.txt` 与磁盘不符，拦下构建）。
- **校验和就是防篡改凭据**：`SHA256SUMS.txt` 与产物成对生成、成对使用；动过产物必须重新生成摘要与 `说明.md`（`node tools/make-notes.mjs <目录> …`）。
- 手机插件 `.abp` 是独立产物，只放产物目录里，**绝不塞进 rpk 内部**。

## 首页工具分类模式

「设置」页「工具分类」开关卡：开 = 首页单栏显示 11 个工具类别，点进类别再单栏显示该类工具（两次点击直达）；关 = 回到上次记住的网格/列表样式。

- **分类成员关系唯一真源 `src/data/cats.js`**（11 类/50 工具）；`src/data/apps.js` **一律不加 `cat` 字段**（数组顺序是模拟器脚本 `shoot-routes.py`/`motion-sim.py`/`cube-sim.py` 与 `perf-audit.mjs` 的 index 依据）。分类详情页路由 `pages/toolcat`，用 `protected: { cat }` 收类别 id。
- **布局状态机四态** `'grid' | 'grid2' | 'list' | 'cat'`：`app.ux` normalizeLayout / `layoutFlag.js` read+write / `home.ux` applyLayout；复用既有状态机（KV `'home'` 键 + `layout.txt` 启动快标志 + watcher），**不另建一套**。KV 键 `'homeStyle'` 记上次非分类样式（关分类还原用，grid2 也参与）。
- **三写范式**：任何布局变更 `app.setHomeLayout(mode)` → `layoutFlag.write(mode)` → `g.kv.set('home', mode)` + `g.kv.flush()` 三处同写。`set.ux` 的「恢复默认设置」必须补 `layoutFlag.write('grid')`。
- 设置页开关卡**不能换 `<switch>`**（内联 style 三元 + 文字「开/关」，照 `calculator.ux` 的 `.swRow`）。设置页六张卡内容超两机型 body，`.body` 是 `<scroll>` + `.inner`（照 `about.ux` 结构）且 `.inner` 必须显式高度 —— **别改回普通 `<div>`**。
- `set.ux` 的 `'双栏网格'` 字面量带单引号（pro336 替换对靠它命中），只许出现在 `layoutName()` 与 data 默认值两处；**全文件严禁 `'三栏网格'`**（注释也算，test-profile 按整文件子串匹配）。
- **工具数唯一口径 = `apps.js` 条目数**（当前 52）：头图、README / README_EN、发布说明写「N 个工具」都以它为准。「进制转换」是「单位换算」第 13 类（radix 卡），不进首页网格不占名额；「体感手枪/空气投篮」是同一工具「体感游戏」。
- **门禁 R16**：构建前核对 cats 成员并集 == apps 全部工具 id，无重复/未知 id/图标文件存在。新增工具漏挂分类会在分类模式静默消失（分类模式默认关，运行期无症状），构建期硬约束。

## 滚动内容高约定

Vela 的 `<scroll>` **必须显式给内容高**（子容器给 height），不给就按视口高裁内容。

- **卡片列表页**（`set.ux` / `toolact.ux`）：`INNER_H = 信息卡 + CARD_COUNT ×(CARD_H+CARD_GAP) + PAD_H`，绑到 `<div class="inner" style="height: {{ innerH }}px;">`。常量对应：`CARD_H`=.card 高、`CARD_GAP`=.card 下外边距、`PAD_H`=.pad 高、`CARD_COUNT`=模板 `.card` 个数。**新增设置项要改 `CARD_COUNT`**；`.card`/`.pad` 一律 `flex-shrink:0`（宁裁尾巴不压文字）。`PAD_H=48` 保证滚到底最后一张卡完整落在可绘制区。
- **长文本页**：`src/utils/textMetrics.js` 估算折行高（字宽分档 + 1.08 安全系数 + 多给一行，**宁可高估留空白，不要低估裁字**），绑到内容容器 height。文本框宽度令牌在 `profiles/*.json` 的 `layout.text`（apply-profile 生成进 `src/common/layout.js` 的 `TEXT`）：`inputW`/`inputMultiW`/`morseW`。
- **门禁 R17**：① 纵向 scroll 直接子容器显式高度；② 卡片页常量与 CSS 一致、`CARD_COUNT`==模板 .card 个数、`.inner` 显式高、`INNER_H` 算式用上常量、`.card` flex-shrink:0；③ text 令牌与 CSS 宽一致。已知未修页记 R17 的 `R17_EXEMPT` 表（修好一页删一行）。`parseUxTemplate` 解析前剥 HTML 注释——注释里别出现 `<text>` 字面量（打乱标签配对）。

## 长列表分页

长列表页统一**每页固定 5 项 + 上下翻页条**，只渲染当前页（收藏列表 / 选城列表先例）。

- **页码口径唯一真源 `src/utils/pager.js`**（`SIZE=5`/`count`/`clamp`/`start`）；页面不得写死 5 或另写算式，新增长列表页沿用同一套。
- **翻页条**：正文上下各一条 `.pager`（左 `‹` / 中 `x/y` / 右 `›`，按钮 44×36 圆钮；**按钮 44 宽**是为了模拟器 x<40 触摸假象下自动化点 `x = pagerL + 40` 仍落在钮里），位置类 `.pagerTop`（y88）/ `.pagerBot`。到头一侧文字色 `rgba(255,255,255,0.3)`、可翻侧 `#4E87FF`；成功翻页 `g.haptic.short()`。`.pgNum` 固定宽 90、space-between 居中。
- **几何随 profile**：`.pagerBot` top band10/band9 `422`、pro336 `400`、rw432 `456`；收藏正文高 290/290/268/324、选城列表高 246/246/224/280。改高度同步 profile 替换对（test-profile 校验漂移）。
- 收藏页 `.inner` 高度只按**当前页 5 条**估算，`all` 只存文本、`items` 才是当页卡片；条目超长仍可页内滚。选城页搜索行 128..168、列表 172 起、行高 42+间距 2。**不要再加「显示更多」或整批渲染**（等于把一次性物化带回来）。
- E2E：`.venv-emu/bin/python tools/test-pager-sim.py --profile <id> --rpk <包>`（种子 12 条收藏、像素判据）。band9 布局验收用 `Vela_Band9V5`（192×490 1:1）；`Vela_Band9V4` 是 466 画布、`designWidth=device-width` 会放大 2.4×，只用于引擎/API 验证。

## 首页双栏网格 grid2（Pro 专属）

「首页样式」页在**网格非两列**的机型多出「双栏」选项（`'grid2'`）：Pro 可选三栏/双栏/单栏；band10/band9 网格本就两列，选项自动隐藏，页面与改前逐像素一致。

- **`HOME.rowH` 是行距不是卡片高**：必须等于 `.cell` 的 `height + 上下 margin`（80 + 3 + 3 = **86**）。改 `.cell` 高或 margin 要同步 `profiles/*.json` 的 `home.rowH`；对账口径是模拟器实测（`tools/watch-sweep.py` / `tools/watch-perf.py` 用图标连通域量出的 pitch）。
- **显隐判据只有一处**：`hset.ux` 的 `hasDual: HOME.cols !== 2`；选项行 `.optC` 带 `if="{{ hasDual }}"`；预览格用独立 `.miniCell2`（避开 Pro 的 16→10 替换对）。
- Pro 上样式页三行 top 92/216/340：`.optC` 基线 top 与 `.optB` 同写 216（band10 不渲染互不影响），Pro 靠替换对 `[".optB { top: 216px; }", ".optB { top: 340px; }"]`（整行精确对）移位；`.hint` Pro 上 `if="{{ !hasDual }}"` 隐藏。改任一行 top 时三行间距（卡高 116+8）一起对齐。
- 渲染与 grid 分支同构（`if` 门控 + scroll + flex-wrap，**不用 show**）；卡片 `.cell2` 基线宽 96 是占位，Pro 替换对 `["width: 96px", "width: 159px"]`（=(336−18)/2）；高度沿用 `.cell` 的 70→76 对；内容高走 `dualGridHeight()` = 固定两列 × `HOME.rowH` + `HOME.padBottom`。home.ux **禁出现 `function gridHeight` 前缀的本地定义**（test-profile 硬约束）。
- **文案防误伤**：pro336 对 hset.ux 有**不带引号**的全量替换对（双栏→三栏叫法），grid2 选项标题必须写 `g2Name: '双栏' + '网格'` 拼接；`set.ux` layoutName 的 grid2 分支同理（带引号替换对）。
- grid2 **全链路参与状态机**：四处归一化、`'homeStyle'` 记忆与还原、`layout.txt` 快标志都认 grid2。band10/band9 上该值永远不会被写入（选项隐藏），但状态机放行（渲染与 grid 一致），不按机型分流。

## 首页目标日不常驻模式

KV 键 `'todayAuto'`（默认关 = 常驻）。

- **关（常驻）**：首页顶部始终显示目标日卡；无目标日显示「记录一个目标日」占位。**开（不常驻）**：只有设定了目标日才显示卡；无目标日卡不渲染，空出的空间全给下方工具列表（三种布局顶到 y92 并加高）。
- 读写统一走 `src/utils/homeToday.js`（`read(cb)`/`toggle(cb)`）：首页 onShow 读、设置页开关写，**页面里别另写 `'todayAuto'` 字面量**；「恢复默认设置」要一起复位（`applyTodayMode(false)`）。
- 「没有目标日」= `homeEvents.load` 返回 `best` 为空（空列表、日期全非法都算）。
- 卡片隐藏用 `if="{{ showToday }}"`（容器型 show 动态翻转不可靠）；列表换 `.appsUp` 类：band10 `top 92 / height 394`，Pro 由 profile 替换对 394→348。394 = 常驻态 304 + 卡 88 + 2 间距；两态底部对齐（band10 486 / Pro 440）。改目标日卡高度同步这两个数。

## 全局触感开关

设置页「全局触感」卡片：KV 键 `hapticOn`（默认开，只有显式 false 才关闭；恢复默认设置复位为开）。

- 操作反馈一律走 `g.haptic.short()` / `long()` / `pattern()`，受开关控制（关 = 静默）；新增点按操作必须显式调用 `short()`（页头返回、返回钮、列表项、导航卡、输入法按键同样适用），不要把操作反馈写成 `raw*`。
- 振动为主的功能输出走 `g.haptic.rawShort()` / `rawLong()` / `rawPattern()`，不受开关影响：振动器输出、摩斯电码播放与点划、体感游戏事件（开枪/进球/空仓）、反应力触觉触发、魔方计时起表/收表、节拍测定结束提示。`beat()` / `ready()` / `stop()` 本身就是功能输出，天然不受开关影响。
- `InputMethod.ux` 不再直接调 `vibrator.vibrate`，按键反馈统一走 `g.haptic` 闸门；calculator 的本地 `calcVib` 在全局开时独立生效，全局关时与所有操作反馈一起静默。
- 开关读写统一走 `haptic.js` 的 `readFeedback()` / `toggleFeedback()` / `setFeedback()`；`app.ux` 在 `kv.init` 回调里同步一次（防冷启动首按按默认开振一下）。设置页卡片新增/删除要同步 `CARD_COUNT` 与 `test-home-paging.mjs` 断言。

## 首页工具分页（grid / grid2 / list）

首页工具列表改成「整页切换」：不渐进补挂，单栏/双栏每页 8 项、三栏（Pro 等大屏）9 项；翻页时只替换当前页数据源，上一页节点整页丢弃。

- 页码真源 `src/utils/pager.js`：`HOME_SIZE=8`、`homeSize(cols)`（cols===3 时 9）；页面不写死 8/9。
- `home.ux renderPage()` 是唯一挂载点：翻页/布局切换/工具增删都调它；`.appsPg/.appsPgUp` 是翻页视口（band10 top 222/132、高 278/368），`.apps/.appsUp` 保留给分类模式全区域，勿混用。
- **非圆屏只在工具列表上方保留一条翻页条 `.pagerTop`**（today 显示 182 / 收起 92）；2026-12-08 起下方翻页条 `.pagerBot` 已移除，`.appsPg/.appsPgUp` 视口下探到原下翻页条所在的底部窄带（band10 500 / Pro 440 / band9 466 / rw432 500）。左 ‹ 中 x/y 右 ›；翻页键 64×40（旧 44×36 手环上不好点），x/y 字 21px 且相对下移 3px。到头一侧灰 `rgba(255,255,255,0.3)`、可翻侧 `#4E87FF`，成功翻页 `g.haptic.short()`。
- **圆屏例外：只保留底部一条 `.pagerC` + `.pgNumC`**（`.pagerTop` 在圆屏 `!isCircle` 不渲染）：两键各 `(pagerW−4)/2` 铺满整行，页码 120×28 沉到键行下方 `contentBottom+16`（不再夹在两键中间，2026-12-12 用户定）。
- 分类模式（cat）不是工具列表：整页一次性挂载、无翻页条（`showPager=false`）。
- **左右滑动翻页与系统返回拦截**（仅单栏 `list` 与双栏 `grid`/`grid2`；三栏与 `cat` 不启用，判据真源 `homePaging.swipePagingEnabled(layout, HOME.cols)`）：左滑下一页、右滑上一页，复用手势位移纯函数 `horizontalSwipeStep`（横向 ≥60px 且横向 ≥纵向×1.5），坐标经 `homePaging.touchPoint` 优先取 `clientX`/`clientY`（避开 Vela `pageX`/`pageY` 祖先偏移叠加）。`home.ux` 根节点及单栏/双栏三个 `<list>` 均直接挂 `@touchstart/@touchend/@touchcancel`（Vela `<list>` 不向父级冒泡触摸事件），滑后 400ms 点击守卫（`_swipeGuardAt` + `swipeGuarded()`，防抬手补发 click 误进工具）并短振。**右滑（上一页）只在翻页键（`.pagerTop`）以下生效**：区域真源 `homePaging.inSwipeRegion(y, SAFE.contentTop, showToday)`（翻页键底边 = `contentTop + (showToday ? 90 : 0) + 40`，即列表视口顶）；翻页键以上右滑不翻页。**`home.ux` 显式重写 `onBackPress()`（方案 C）**：仅当刚完成翻页键以下右滑（500ms `_lastRightSwipeAt` 去重窗内）或 `touchstart`/`touchcancel` 带起手坐标且落在翻页键以下（800ms `SWIPE_BACK_REGION_MS` 内）时返回 `true` 拦截并翻上一页；正常 `touchend` 完成后清空 `_swipeStartY` 防污染后续无坐标调用；无坐标的左边缘右滑（Vela `x<40` 系统手势不向 JS 派发触摸事件）与实体返回键、翻页键以上右滑及其它布局一律返回 `false` 放行系统退出。**首页双击顶部时间区域退出**：`PageHead.ux` 在 `noback` 时抛出 `@headtap`，`home.ux` 在 `HEAD_EXIT_DOUBLE_TAP_MS`（450ms）内连点两次（且非滑后守卫期间）调用 `sysApp.terminate()` 退出应用。左滑下一页不涉及系统返回手势，整页可用。
- 改 `.appsPg`/翻页条几何要同步 pro336/band9/rw432 替换对，并重跑 `tools/gen-watch-profile.mjs` 生成圆屏三包。

## 首页长按工具管理（置顶/收藏/隐藏）

长按任意工具条目弹出操作页 `pages/toolact`（参数 `{ id }`）：置顶（≤4）/ 收藏（无上限）/ 隐藏。

- **KV 三键单一真源**：`pinApps`/`favApps`/`hideApps`，读写统一 `src/utils/homeTools.js`（read/togglePin/toggleFav/toggleHide），页面不各写 key 字面量。**隐藏自动移出置顶与收藏**（toggleHide 数据层收口，防残留）。
- 置顶/收藏是开关卡（整卡可点，开 = 卡底 `rgba(13,110,255,0.24)` + 右侧蓝「开」，关 = `#262626` + 灰「关」；状态字 `.swState` 宽 40/字号 16，不用 `<switch>`）。副标题由 `syncSubText()` 一处生成，别在回调各写一份。隐藏卡保持橙/红文字与「已隐藏/未隐藏」，不改开关。
- **显示规则**：`grid`/`grid2`/`list` 下置顶移首页最上方（按置顶先后），原位不再显示、后序补位；有收藏时「收藏功能」入口格（`__favtools__`）在置顶区后第一格 → `pages/toolfav`。`cat` 模式置顶以单栏条目在首页顶部显示，同时分类详情页照常显示（**双显示口径**，cats.js 零改动）；全隐藏分类保留显示「0 个工具」。收藏工具原位置照常显示（收藏只加快捷入口）。隐藏工具首页与分类页都不显示，管理入口 = 设置 → 隐藏功能（`pages/toolhide`）。
- **长按守卫**：主页/分类页/收藏页三处支持长按；分类行与 `__` 前缀占位行不响应。模块级 `lastLongAt` 守卫（800ms）：长按记录 `Date.now()`，`open(item)` 首行校验互斥，防长按抬手后系统补发 click 误进工具页。
- 三个页面（toolact/toolfav/toolhide）规范：不用 `data`（只用 protected+private）；可点元素 y≥92（R15）；并在 `src/manifest.json` 与 `profiles/pro336.json`、`profiles/band9.json` 完整登记。

## 设备 profile

源码基线 **band10**（212×520 跑道屏）；`pro336`（小米手环 9/10 Pro，336×480）、`band9`（小米手环 9，192×490，Vela 4）、`rw432`（REDMI Watch 5 / 5 eSIM / 6，432×514）是构建期物化的三个包体，同包名，rpk 文件名分别带 `.pro.` / `.band9.` / `.rw.` 段。

- `profiles/band10.json`（恒等基线）+ `pro336/band9/rw432.json`（逐文件替换表）是唯一真源；布局改动先改基线，再加非基线替换对，`tools/test-profile.mjs` 校验漂移。
- **令牌**：band9 `layout.companion.drawableH=436`（桌面伴侣画布高，非快应用画布）、`assets.shadow=[192,84]`；rw432 `home.cols=3`（rowH 86、padBottom 20）、`ime.kbW=432`（全宽非滚动 10 列键盘）、`assets.shadow=[432,84]`。键盘根底贴满屏底（根顶见「键盘态「完成」栏」节），**禁往页面模板加 kbBar**。
- **rw432 真机可绘制高 = 全屏 514，底部几何按设计底 500**（模拟器底部 48px「系统底栏」是 `vela-watch-5.0` 镜像运行时自画的 UI，真机固件没有；band10 同款先例）：首页 `.apps` 182..500 / `.appsUp` 92..500、卡片/列表页滚动视口一律 `top + 418`、`.actRow` top 436（otp/edit 与 otp/detail 页面级底部行 380/448）。给 rw432 新增页面按 500 设计，**别回抄 band10 的 460/466 口径**；横屏旋转容器（466 宽）暂未放宽，键盘自 2026-12-03 起贴满屏底（真机确认）。
  **模拟器侧**：`Vela_RedmiWatch` 里快应用纯色页只画到 y465（466..514 是运行时自画的底栏区，应用既画不进去也点不动），「底部 48px 只是覆盖、应用照画」只在真机成立。别拿模拟器截图给 rw432 的底部几何验收；键盘按 `ime.canvasH=514`（满屏高）贴画布底，模拟器 466 视口会裁掉底部，属预期。
- **手工改过 `src/` 后，先跑一次 `node tools/apply-profile.mjs band10` 把 `.profile-baseline/` 刷新**：还原基线只在「树本来就在基线态」时才刷新备份；从物化态直接回基线用的是上一次快照，会把之后对源码的手工改动静默回滚。门禁 R8c 硬查 InputMethod 的 circle 分支是否还在。
- **仓库提交的源码永远 band10 基线态**：物化只在构建瞬间发生（make-release.sh 退出 trap 自动还原）；手动物化后 `node tools/apply-profile.mjs band10` 还原，提交前 `node tools/apply-profile.mjs --check band10`。
- 门禁 **R8**（树物化态 == `BANDBOX_PROFILE`）、**R9**（shadow.png 尺寸匹配 profile）、**R10**（计算器几何常量与 CSS 自洽；**页面内容高不在 profile 按机型估**——覆盖对会随排版陈旧，排版一致就共用一套常量）。`src/common/layout.js` 是生成文件勿手改（JS 侧布局常量由 apply-profile 生成）。
- 模拟器：Pro `Vela_BandPro`；band9 `Vela_Band9V4`（配方 `docs/band9-vela4-spike.md`，docs/ 不入库）；REDMI Watch `Vela_RedmiWatch`（432×514 `redmi_watch` 皮肤）。**V4 AVD 两个假象**：① 触摸 x<40 不注册（自动化点 x≥40）；② 布局视口高 466（y≥466 不绘制）。

## 圆屏设备 profile（watch466 / watch466_41 / watch480）

小米手表 S3 / S4 / S4 Sport（466×466 326ppi）、S4 41mm / S5 41mm（466×466 **352ppi，独立 profile 不得与 46mm 合并**）、S5 46mm（480×480 323ppi）沿用同一套「band10 基线 + 构建期物化」机制，rpk 文件名分别带 `.S3_4_4S.` / `.S4_5-41.` / `.S5.` 段，包名不变。

- **几何契约真源 `src/utils/circleGeo.js`**（纯函数、无状态）：`halfWidthAtY` / `visibleWidthAtY` / `safeWidthAtY` / `bandWidth` / `fitBox` / `safeViewport` / `keyboardRows` 一律**显式传 shape**（`circle` / `rect` / `pill-shaped`），禁止再用「屏宽 ≥ N」猜形状——466 圆屏比 432 方屏更宽但更矮，猜形状必越界。胶囊屏的圆帽半径可写在 `screen.cap`（band10 54 / band9 48）。单测 `node tools/test-circle-geo.mjs`。
- **`src/common/layout.js` 新增 `SHAPE` 与 `SAFE`**（`SCREEN` 现在带 `shape` / `ppi` / `cap`）：非圆 profile 的 SAFE 由 `defaultSafe` 给「屏宽−6 / contentTop 92 / contentBottom 466」，与现状字面量逐字相等 → 旧四机型零像素回归；**圆屏必须显式声明 `layout.safe`**，`defaultSafe('circle')` 直接抛错（不许默认值掩盖未校准）。
- **圆屏 profile 的 `files` 替换表不许手改，真源是 `tools/gen-watch-profile.mjs`**：改屏参/令牌后重跑该脚本（`--check` 校验是否漂移）。它对全部 `.ux` + `theme.css`/`actrow.css` 逐盒跑 `tools/circleAuditLib.mjs`，并**物化后迭代重扫到收敛**（父容器被搬动后子元素的局部坐标还得再修一轮），最终每条 `find` 仍是 band10 基线原文（否则 R8 基线自校验挂）。
- **审计口径**（`node tools/circle-audit.mjs <profile> --md docs/audit-<profile>.md`）：整页容器给满宽（**只有自身 `flex-direction: column` 的容器才补 `align-items:center`**，见下方滚动壳那条）；通栏卡片裁到该竖带可用宽并居中；窄元素整体平移 `(w−212)/2`（band10 内容绕 x=106 排版）；底栏上移到 `contentBottom`；页头带（contentTop 以上）不裁宽只平移窄元素；带 `transform: rotate(90deg)` 的旋转容器及其子树**一律不改写**（改由 `LAND_PAIR()` 给 `left=屏宽 / width=可绘制高 / height=屏宽`）。透明命中区越圆不丢像素 → 只生成修正、不进违规报告。算出非法盒（负宽、越过屏边）就放弃修正并在报告里留痕，绝不写破坏性替换对（`test-profile` 第 5 节硬拦负值与横向越界）。
- **流式居中必须改写 `margin` 简写**：Vela 里「`margin` 简写在前的规则」后面追加 `margin-left` **不生效**。`flowWidthPairs` 现在把四值简写的左值直接改成 `(屏宽−卡宽)/2`；规则里没有简写时才追加 `margin-left`。
- **页根容器 `.page` 走满屏宽，不按卡片宽处理**：`.page` 就是画布本身，当成卡片拉成 291 会让整页内容相对一个窄根排版、整体右移。
- **流式包装层单独一趟（`flowWidthPairs`）**：`.body` 被拉满宽后，里面的 `.inner`/`.pad` 仍写着 212/192 就会整块贴左；**`<scroll>` 的内容不按交叉轴对齐**，居中只能靠显式左偏移 `(屏宽 − 卡宽)/2`（写法见上一条：有 `margin` 简写就改简写的左值）。
- **居中偏移只给最外层流式包装层**：`flowWidthPairs` 先收集候选类名，再按模板树把「祖先已经是候选」的降级为**只加宽、不加 `margin-left`**。祖先已居中时子元素不得再拿偏移：`.inner` 拿到 `margin-left: 88` 后它里面的 `.card`/`.infoCard` 又各拿一次 → 整列卡片右移 88px，像素越圆检测抓不到（卡片仍在圆内，只是不居中）。这类「偏心」由 `circle-overlap.mjs` 的偏心段落兜（整宽卡 ≥0.75 卡宽、中心偏离屏中轴 >12px 即报），改完要两边都跑：偏心 0 处 + 压盖不增加。
- **`align-items: center` 只补给显式 `flex-direction: column` 的容器**：滚动壳 `.body` 是默认行向 flex，注入 align-items 会**竖直**居中超出视口的内容。横向居中由 `.inner` 的 `margin-left`（flowWidthPairs）负责。生成器同时丢弃 `find == replace` 的空对：改写没变化时留着会把 R8 基线自校验顶出假阳性。
- **双重水平位移必须回收**：迭代收敛只会把新一轮修正**叠加**到旧对上，从不撤销已经没必要的旧修正。父容器（`.card`）被重新居中后，子元素在轮 1 拿到的 `(屏宽−212)/2` 平移就成了第二次位移。`gen-watch-profile.mjs` 的 `pruneOverCorrections()` 负责回收：只撤「find/replace 之间仅 `left` 一个值变化」的审计对，且要求撤掉后该文件的**越界面积和 + 兄弟压盖计数**不变差（计数会被别处盒的增减抵消，面积才是单调量；手写对一律不撤）。
- **压盖要单独扫**：像素级越圆检测看不见「两个盒都在圆内但互相盖住」。检测台 `node tools/circle-overlap.mjs <profile> [--md docs/overlap-<profile>.md]`（同页兄弟盒互不包含的部分相交；两行文字只算「同一行左右压字」；`<swiper>` 子页与小睡占位层跳过；页面 `@import` 的 theme.css/actrow.css 会并入规则表，否则 `.actRow` 这类公共几何整个漏扫）。当前口径：**band10 基线 11 处、三套圆屏 4 处**，剩余 4 处是 `motion.ux` 里 band10 就存在的 `text-align` 左右同盒样式，不是适配引入的。
- **模拟器只可靠投递点击，别指望滚动**：`sendTouch` 不生效；`injectWheel` / `streamInputEvent` 未实现（UNIMPLEMENTED）；`sendMouse` 的位移几乎全被吞（200~400px 慢拖只挪 15~30px，慢拖还会被当长按，快滑 0~60px 且不可复现）。band10 控制组同样复现 → 不是圆屏适配缺陷。**首页只有前 3 行可点**，深层 tile 一律靠 `tools/watch-tool-pages.py`：把 4 个工具写进 KV `pinApps`（`/data/files/<pkg>/bandbox/store.json`，同时清 `hideApps`）→ 首屏前 4 格，重启后逐个点，13 批覆盖 50 个工具。**隐藏工具会让 tile→工具映射整体错位**（判据只看越圆/空白，错位不报警），做任何逐格扫描前先清 `hideApps`。
- **逐路由截图台必须自标定**：`tools/watch-sweep.py` 用首页图标主色 `#5AC8FA` 做连通域量出列心/首行/行距，再把落点**吸附**到实测图标。写死坐标曾误触桌面拉起「活力指标」，其系统授权页通栏白字被误判成本 App 越圆；这批圆屏 VVD 冷启动实测 >9s，要轮询到首页图标出现才算就绪。系统授权页（黑底通栏白字 + 底部「同意」胶囊）单独识别并处理后重测，不计入本 App 异常；全屏纯色页（显示测试/红光手电）按颜色集中度判为「通栏纯色(设计)」单独审。
- **叠放关系不许交给通用裁剪**：首页目标日卡（`.today` y92..180）与工具网格（`.apps`）上下叠放，通用「底超出就整体上移」会把网格搬到 y96 盖住卡片 → `.today`/`.apps`/`.appsUp` 由 `homeGridPairs()` 显式钉死。
- **圆屏键盘**：`InputMethod.ux` 的 `circle` 分支几何全由 `IME` 令牌（`mode/rootH/top/ctlH/keyH/keyW/candidateW/controlW/expandedW/inset/canvasH/spaceY/spaceH`）经 circleGeo 运行期算，`ime.rowInsets`/`rowYs` 是生成产物（供门禁复核）。调用方**不再硬传 `screentype="pill-shaped"`**，该 prop 缺省取 `SCREEN.shape`。`rootTop` 不再手工校准，由生成器按 `canvasH − rootH` 产出（root 底贴满屏底：watch466 138 / 41mm 132 / watch480 146）；三行主键之后**底部独立一条宽空格键**（`IME.spaceY/spaceH`，贴底后圆屏底部窄带只剩 ~110px 宽，watch466 旧口径约 167px），键面延伸到 y≈458（watch480 472）。**不要把空格塞回第三行末尾**（那会让整块键面抬高、第三行键宽变窄）。
- **圆屏键盘控制行必须逐元素 `position:absolute`**：Vela 的 flex 子元素**不认 `left`**，`.kbCCtl` 里 6 个 `<img>` 与候选 `<scroll>` 不写 absolute 时会被 flex 均分，候选区（`cand.x` 起）直接盖在「123」钮上，实测键面切换点不动（中文面之外全打不中）。absolute 后按 `ctl.b2/b3 = (btnW+4)×n` 排，候选区从 `btnW*3+12` 起，与三个按钮不重叠。
- **`refreshCircleKeys()` 是圆屏键面的唯一重算入口，任何改键面内容的路径都必须调**：`syncKb()` 在 `downFlag === 'down'` 时把 `kbRows` 清空（下展候选面板要压住键行），选词后 `downFlag` 收回 `''` 必须重算才回填 —— 漏掉就只剩控制行与空格，字母区整块变黑、点哪都没反应（用户报的「输入了字之后按键全失灵」）。`onBtnClick` 末尾原本就有这一步，`onRsSelect` 的三个出口一个都没有（2026-12-06 修）。
- **`.kbC` 必须排在「完成」栏的文档序之前**：`.kbC` 是 `position:absolute` + 高 `rootH` 的通栏块，Vela 丢弃 z-index、层序只按文档顺序 —— 排在 `.kbdone` 之后就把它整条盖住，圆屏上完成栏任何位置都点不到（在「完成」字形上密集扫描零命中），键盘失去收起入口。键面自身子节点都在 y≥38（`ctl.y` = 完成栏 32 + 6），挪到前面不会反向压住完成栏，`R15b` 不受影响（2026-12-06 修）。
- **main 新页面的圆屏几何**（2026-12-13 同步轮）：记账 `ledger.ux`、翻页器 `remote.ux` 在 `gen-watch-profile.mjs` 的 shell 里整页重排（`ledgerPairs` / `remoteCirclePairs`，按 contentTop..contentBottom 分配行高）—— 只靠审计各自平移会把下翻页条与第五行、常亮键/两枚开关与状态行叠在一起；翻页器自 2026-12-13 起多一枚体感开关（常亮 + 体感同一行 44 高，整行底 = contentTop+302）；手机联动 `backup.ux` / `clipboard.ux` / `clipboard/show.ux` 的滚动视口必须让出底部动作行/下翻页条（`phonePair`：视口底收到行顶 −6px），审计只搬行不缩视口，正文会被按钮盖住。歌词两页已改**运行期排版**（`lyricsLayout` / `lyricMetrics`，按 `SHAPE` 取 SAFE 几何）：正文/舞台/按键行全部内联绑定，类级只剩基线占位；菜单弹层在 `if="{{ showMenu }}"` 条件子树里审计看不见，仍由 `wordPairs`（word）与 show.ux 的 shell 对（`.mRow/.mRow2/.mRow3/.mTip/.mCancel` + `LAND_PAIR`）钉在圆内过 R15b；改这两页必须同步改这两组 find 串（旧 `BAR_TOP` 常量已随运行期化移除）。新增/改这些页后按「圆屏 profile」流程重跑生成器 + `circle-overlap` + 出包门禁 R15b/R14b。2026-12-15 同步轮：统一接收页 `set/transfer` 改原生 `<list>` 视口（left/width 收到 cardW + `padding: 0` 过 R23，卡片列与 `.cMain/.cTitle/.cSub` 随 `cardW−56` 放宽）；桌面伴侣设置页改流式卡片（`.body/.inner/.bright/.card/.pad`），圆屏 profile 将 `.inner` 置 `cardW` 并居中、卡片去左右外边距（宽 `cardW`），`.body` 收到 `contentTop..动作行上方`、`.actRow` = `contentBottom−62`；歌词逐字页 `.mTip` 基线 top 改为 386（词条菜单随运行期几何），`wordPairs` 的 find 串同步更新。
- **2026-12-18 同步轮**：股指行情改每页 2 张大卡（`stockCirclePairs` 全页按 `contentTop..contentBottom` 重排 status/seg/list/pager/foot/actRow），新增股票详情页 `stock/detail/detail.ux`（profile 宽 178 列改 `cardW−28`，`.inner`/`.heroCard`/`.card`/`.pad` 由流式对拉满 `cardW` 并居中）；摩斯电码页改版为 原文/电码合并卡 + 播放键 + 译码卡（`morseCirclePairs` 按 302 高在正文带居中，列宽走 `layout.text.morseW`）；桌面伴侣新增番茄钟：非圆屏走 `pomodoroFor` 左右分屏，圆屏走 `pomodoroCircleFor` **纵向堆叠**（阶段行 → 倒计时 → 分隔线 → 当前时间 → 电量，底部「长按 1 秒退出 · 双击转屏」提示，复用 `.fcRot` 旋转帧与 8 张遮罩，倒计时按专注/休息着色）；2026-12-19 再同步 main：长按 1 秒退出（轻触不退出）+ 圆屏双击转屏、番茄钟横向拓宽（`stretchPomodoroMetrics` + `.fs*` 静态 scaleX 类）、`x/y轮` 状态行、信息流页签化（Android 伴侣）；设置页新增全局触感卡（`CARD_COUNT=9`），输入法/各页操作反馈走 `g.haptic.short()` 闸门。
- **校准门禁**：`calibration` 只能是 `pending` / `verified`。pending 允许 development/beta 出包做模拟器验证（门禁出提醒），**production 直接 fail**（R8b）。新增规则：R8b 圆屏令牌（整数、卡宽不超圆方程竖带、ime 齐备、必须有 ppi）、R9b 解码 shadow.png 核对圆屏遮罩四角透明、R13b manifest_v2 别名 ↔ profile tag 映射、R14b 终审要求本次机型组全集都有 rpk（**不再「目录无包就跳过」**）、R15b 可点盒四角必须在圆内（`R15B_EXEMPT` 列已知待办）。
- **机型组与包体**：`--all-profiles` 按当前分支过滤 `profiles/*.json`（见「打包与发行」的「分支 × 机型组」），加 profile = 落一个 json；六个圆屏机型别名指向三个圆屏包体，**平台设备 ID 必须从 AstroBox 控制台取**，`aliases` 只是候选名，未经控制台确认不得写进 `manifest_v2.json`。
- **选包警示**：「ndBox + 内容贴左 + 右半圆黑」= 装了无机型段的 band10 基线 rpk；圆屏必须核对 rpk 机型段（`.S3_4_4S.`/`.S4_5-41.`/`.S5.`），无这些段的包仅限手环 10/11。正确包内容宽 = safe.cardW（291/284/315）、质心 dx≈0。平台 `manifest_v2.json` 目前无圆屏/`rw` 下载条目，需线下提供正确包。
- **圆屏版式目标（用户 2026-12-05 拍板，效果图 `assets/circle-home-reference.png`，逐项尺寸见 `notes/circle-design-brief.md`；圆屏适配轮落地前是待办）**：不做「居中一根窄柱」。页面内容**沿圆的弦宽逐行铺开**——越靠近圆心的行越宽、越靠上下越窄，每行的列数与宽度按该行高度上的弦宽定（`circleGeo` 的 `safeWidthAtY` / `visibleWidthAtY`，显式传 `'circle'`）。首页照效果图走：时钟与字标 BandBox 在顶部，下面一张通栏目标日卡，工具卡按行居中排成 **3-4-3**（466 画布一页 10 个），**中间 4 列行按该行弦宽铺满最宽直径带**（格宽设计值 104/105/109，上下 3 列行同宽）；底部一条翻页键行，**两个翻页键各占半行铺满**，页码 `x/y` 沉到键行下方（`.pgNumC` = contentBottom+16，2026-12-12 用户定）。其它页面同理：列表行、卡片、按钮沿弦宽取宽，关键操作落在圆中部易点区，触控目标四角留在圆内。`docs/circle-design-guideline.md` 与后续修复都以这条为准。
- **圆屏桌面伴侣两种样式都走四行堆叠 + 双击转屏**：精美样式（日期上 / 时间压圆心直径线 / 电量下，几何 `companionGeo.fancyCircleFor`）与简洁样式（日期 / 目标日倒计时 / 时间压直径 / 电量，普通 text 数字，几何 `companionGeo.simpleCircleFor`）共用 `.fcRot` 旋转帧；实现细节与 `.fcRot0` 的 Vela 坑见「桌面伴侣『精美样式』」节。
- **圆屏跑马灯不分横竖屏，只有一个播放入口**（2026-12-13 用户定）：圆盘上横屏条带只能铺一条 200 宽窄带、两侧必然留黑，所以 `marquee.ux` 的「横屏播放」卡写 `if="{{ !isCircle }}"`（圆屏不渲染），唯一的播放卡文案走 `playLabel`（圆屏「播放」/ 非圆屏「竖屏播放」），统一 `play('v')`；`textShow.ux` 的 `applyCfg` 在圆屏忽略 `mode`（一律竖屏 0° 起播），进播放页后仍靠双击在 0/90/180/270 转屏（`nextDeg` 不变，方向交给用户）。圆屏入口三块卡（预览 / 编辑 / 播放）的居中几何由 `gen-watch-profile.mjs` 的 `marqueePairs()` 钉死（`contentTop..contentBottom` 竖直居中，2 张卡 + 预览共 244 高），**别只靠通用审计** —— 审计按静态 top 看，第 4 张卡隐藏后下方空档它不会自己居中。

## 首页伪毛玻璃与氛围光（Vela 渐变坑）

- **Vela 渲染器不画 CSS 渐变**：`background-image: radial-gradient(...)` 在构建期解析器校验通过、无警告，但模拟器实测整层纯黑；卡片上的 `linear-gradient` 也基本不参与像素。**关键视觉光源一律用预渲染 PNG 图层**（`common/images/homeGlow.png` 方/胶囊屏、`homeGlowCircle.png` 圆屏透明裁切版），CSS 渐变只能当「真机若支持则增强」的装饰，不能当唯一实现。
- 伪毛玻璃 = **氛围光 PNG + 半透明卡片底 + 1px 高光边 + 卡片内浅色渐变（可选）**。Vela 无 `backdrop-filter`，不要试图找替代滤镜。圆屏版 PNG 的圆外像素 **alpha=0**，否则像素级越圆检测会把氛围光当越界。
- 首页 `.homeBg` 尺寸由 `SCREEN.w/h` 运行期绑定，圆屏 `isCircle` 用圆形版 PNG；**不要给 `.homeBg` 写死 212×520**（圆屏会只亮左上角）。
- 列表行玻璃层用独立 `.rowGlass` 类，**不要改 `.rowCell` 块内的 `background-color`**：圆屏 profile 的替换对命中整个 `.rowCell` 块，改一个字节 apply-profile 即报找不到基线串。
- **整页纯色底不要指望 `background-color` 的类规则/页根**：歌词逐字页 `.sky`（212×520 空 div + 类背景）在 band10 与圆屏模拟器上都不落层（整页纯黑，与 main 基线一致）；跑马灯播放页用的是**内联** `background-color` 的独立 `.fill` 层（`textShow.ux`），只有这条路径实测稳定。要整页底色照 `.fill` 写。

## 桌面伴侣「精美样式」

设置页「精美样式」开关（KV `companionCfg.fancy`）：时钟页换表盘风版式，固定 HH:MM（秒钟开关不作用）。非圆屏仍是「左侧自绘数字时间 + 右侧信息列（周几+几号 / 目标日倒计时 / 分隔线 / 电量徽标）」，同一套公式；**圆屏改为纵向堆叠：日期在上、时间压在圆心直径线上、电量在下，并支持双击把界面旋转 90°**（2026-12-12 用户定，几何在 `companionGeo.fancyCircleFor`，页面分支 `SHAPE === 'circle'` 运行期隔离）。

- **强制长按 1 秒退出**：时钟页 `companion/clock/clock.ux` 显式写 `onBackPress() { return true }`，屏蔽系统返回（右滑返回手势与返回实体的返回键），只有整页长按 1 秒（短振提示后 `g.router.back()`）能退出；提示文案 `双击转屏 · 长按 1 秒退出`，`tests/companion.mjs` 断言长按退出路径与 `onBackPress()` 恒为 true。

- **充电态（`@system.battery.getStatus().charging`）**：充电期间电量百分比文字与闪电图标显示绿色 `#00C853`（`boltGreen.png` = bolt.png 同 alpha 形状、RGB 改绿；`batTxt` 内联色 `batColor`、`batBolt` 动态 src），并在百分比右侧显示按 **0.5W 匀速充电**估算的预计充满时间（分钟数，文案「N分」，100% 显示「已满」）。容量表唯一真源 `src/utils/chargeEstimate.js`（按官方规格 mAh 整理、别名最长匹配 `model`/`product`；锂聚合物标称 3.8V → 满电全程 = capacity×0.456 分钟，剩余分钟 ≈ capacity×0.456×(100−level)/100 四舍五入，最少 1 分）。型号容量在时钟页 `loadModelCap()` 只查一次并缓存（模块级 `modelCap`）；匹配不到（含模拟器 Emulator-Vela）仍变绿但不显示预计时间。充电时间只在显示时（`chgShow`）才启用加宽几何：`batteryGeo` 增加 `chgFont=round(batFont×0.6)`/`chgGap`/`chgW`（宽度样张「888分」）/`batChargeW`，简洁与精美右栏宽按它预留；`fancyFor(screen, drawableH, true)`（`buildFancy(true)` → `GFC`）在**不改 base pad/rowW（`.fbody` 类级盒）** 的前提下重试数字字高（band10 165→154、band9 149→141、pro336/rw432 190→175、watch466 185→169、watch480 190→175），非充电态逐字段不变（`test-companion-geo` 第 10 节锁表）；番茄钟 `pomodoroFor(..., true)` 只扩 `infoW`（各机型 `batChargeW ≤ infoW` 不触发几何变化）。

- **字形 = 反相遮罩位图 + 彩色底容器（唯一方案，禁 div 拼字形）**。每位数字 3 节点：`position:absolute` 的 `.fDigit` 容器（**恒黑底 #000000**）+ 内层彩色底 `.fInk`（运行时取色）+ `<img class="fMask" src="/common/images/fdm_N.png">`（fancy 模式正好铺满容器，番茄钟拓宽见下）。冒号是两个圆点 div。遮罩 PNG **RGB 恒纯黑、alpha = 255 − 墨迹 alpha**（合成 = 彩底 × 字形 alpha，任意 #RRGGBB 取色生效且保平滑边缘）。
- **页面底色必须保持纯黑 #000000**（遮罩黑底靠无缝）；将来改底色必须同步遮罩底色或换方案，否则露黑矩形。
- **上色时序**：4 张遮罩 `oncomplete` 全到（或 400ms 兜底定时器）才把 `digBg` 切成取色，否则闪彩色方块。
- **字形真源 `tools/gen-assets/gen.py`**（tools/ 不入库）：`--fancy-masks` 出 `fdm_0..9.png`（**图必须正好等于墨迹盒，禁黑边/留白**），实测宽抄进 `companionGeo.js` 的 `FD_SRC_W`；`--fancy-preview` 出三档预览对照图。**源图字高 `FD_OUT_CAP = 380`（2026-12-12 由 190 翻倍）**：圆屏堆叠版式的字高会到 232~243，190 源图放大 1.2× 会糊；380 对旧机型是 0.43~0.5× 缩小，`fancyWidths()` 在 190/165/149 下的结果与旧源逐位一致（`FD_SRC_H = 380` 是唯一缩放分母）。
- 非圆屏 `FD_CAP=190` 是**版式字高上限**（与源图高度脱钩，勿改回当缩放分母）；`layoutFancy.maxH = min(floor(stripH×0.78), FD_CAP)`；显示宽 = **ceil**(FD_SRC_W×显示字高/FD_SRC_H)（盒子小于缩放宽会在左缘露 1px 缝）。圆屏字高上限不取 190，由弦宽试算：时间行两端必须落在圆周内（`timeRowW/2 + 10 ≤ sqrt(R²−(h/2)²)`），当前 466 取 233、480 取 240（时间行宽约 82% 屏宽，字高仍 ≤ FD_SRC_H）。
- **彩色底内缩 FD_INSET=1px（勿回退）**：`.fInk` 比容器左/右/下各内缩 1px（宽 fw−2、高 digitH−1），遮罩图元素按 `nw*` 宽摆放（fancy 模式 `nw*=fw*` 正好铺满容器；番茄钟 `nw*<fw*` 再经 `.fs*` 静态 scaleX 拉到 `fw*`）——兜住真机远边半纹素采样污染（右/下 L 形彩线，模拟器复现不出）与 band9 149px 缩放左缘半透细线。`tools/test-companion-geo.mjs` 已锁几何契约。
- **禁遮罩加黑边 / 图放大到容器外（负偏移）**——真机触发旋转容器里绝对定位子图的裁剪，数字被削块。
- **数字按各自墨迹宽紧排**（fw1..4 + l1..4），禁固定格宽（「1」两侧出空洞）。比例参数（归一化到字高，来自参考图实测）：墨迹宽 0.322 / 笔画粗 0.106 / 字距 0.0625 / 冒号点径 0.098 / 心距 0.32 / 白字墨迹高 0.144；`FD_R=26` 由 IoU 比对定（0.89~0.97），改形状先复核。
- 非圆屏右栏宽 `infoW` = 三组最大宽，分隔线铺满、列内左对齐；`dateRatio=0.17` 按「中文字形墨迹只有字号 ~0.85」反推。时间行/右栏**绝对定位**（`.fTime`/`.fInfo` 用 left/top + timeTop/infoTop），非 flex space-between。`onInit()` 直接算好首帧（颜色/时间/日期），别只靠 onShow。
- **番茄钟版式（`pomodoroFor`）**：左列上下两行等宽数字（倒计时 + 当前时间），右栏在精美样式信息列基础上加阶段/轮次行（`专注中/休息中/已完成 x/y轮`）。右栏贴右、时间行贴左（各自取满足药丸/圆屏可见宽的最小内缩，不再整组居中）；字高上限按「两行 + 分隔间隙落在行高内」从大往小试，字高定死后横向剩余空间经 `stretchPomodoroMetrics` 等比拉宽数字盒/字距/冒号点径（**横向拓宽、字高不变**；宽数字与「1」保持奇数宽；冒号点心距锁 0.32×字高），时间行右侧只留 `gapMin` 级别的缝——跑道屏（band10/band9）字高受限时不再在中间空出一大块。状态行按最坏文案「休息中 99/99轮」定宽，`statusFont = floor(batFont × 0.85)`（文案变长，收一档把空间让给时间）。
- **Vela `<image>` 没有 `object-fit: fill`**（官方只有 contain/cover/none/scale-down，默认 cover）：盒子与源图宽高比不一致时会被 cover 居中裁掉（番茄钟横向拓宽曾因此把数字上下削掉）。横向拉伸只能靠静态 `scaleX` 类（动态 transform 被 Vela 丢弃）：遮罩图元素宽度用自然宽 `nw*`（`natWidths`，round 让宽高比误差最小）并把 `.fDigit` 框撑到 `fw*`，图片挂 `.fs<round(fw/nat×1000)>` 类（`transform-origin: 0 0; transform: scaleX(k)`）；普通精美样式 `nw* == fw*`、类为空串。`.fs*` 类表在 `clock.ux` 按 ratio 命名，`test-companion-geo` 对全部 profile 反查缺类/数值漂移。
- **圆屏完整退出/旋转交互（2026-12-19 同步 main）**：整页**长按 1 秒**短振提示后退出（`EXIT_HOLD_MS`，轻触与提前松手不退出，`onTouchStart/onTouchEnd`），与 main 一致；圆屏（精美 / 简洁两种堆叠版式）另保留**双击转屏**（`DOUBLE_TAP_MS=300` + `nextDeg`，双击抬手不退出、长按计时被取消），提示行文案「长按 1 秒退出 · 双击转屏」，非圆屏提示行「长按 1 秒退出」（`if="{{ oldHintShow }}"`）。圆屏番茄钟续用 `pomodoroCircleFor` 纵向堆叠，状态行同步 main 的 `x/y轮` 文案。
- **圆屏堆叠版式**（`fancyCircleFor`）：日期行（周几+几号）在时间上方；目标日倒计时存在时夹在日期与时间之间，无倒计时日期下移到 `dateTopNoMid`（倒计时槽始终预留，避免异步数据到达时跳动）。时间行**按当前实际数字宽水平居中**（不能用上界宽，否则 11:11 偏左）；电量行在时间下方，提示行压底。所有行都用 `circleHalfAt` 复核不越圆。
- **圆屏双击旋转（跑马灯同款）**：`nextDeg` 90→180→270→0，相位判定 300ms（`DOUBLE_TAP_MS`）；旋转 `g.haptic.short()`。内容帧 `.fcRot` 的 left/top/width/height **内联绑定**，四个静态类只写 transform（动态 transform 会被 Vela 丢弃）：`.fcRot90/180/270` 各写 rotate，**`.fcRot0` 必须显式写 `transform: rotate(0deg)`**——只写 transform-origin 时 Vela 不会清掉上一位态的 rotate，0° 会按 270° 映射到屏外（实测整屏黑）。初始 `deg=90` 与旧版画面对齐（双击一次后内容相对当前视角再转 90°）。
- **圆屏简洁样式（fancy 关闭）也是四行堆叠 + 双击转屏**（2026-12-12 用户定，`simpleCircleFor/buildSimpleCircle`）：日期（周几红 + 几号）→ 目标日倒计时 → 时间（盒中心 = 圆心，压在直径线上）→ 电量，提示行「长按 1 秒退出 · 双击转屏」压底。时间仍是普通 `<text>` 定宽格（含秒按 8 格弦宽定字号，watch466=98 / watch480=101；关秒时 `.scTime` 用 `justify-content: center` 居中可见的 5 格）；倒计时槽同精美版式预留（`scDateTop` 在 dateTop/dateTopNoMid 间切换）。旋转帧直接复用 `.fcRot`/`rotCls`（两条分支 `fancy === '1'` / `fancy !== '1'` 互斥）；非圆屏矮/高横条分支加 `!isCircle` 门控，零像素改动。`.scMid` 是带 `if` 的包装层，类级全几何照 `.fcMid` 写。
- 10 张遮罩共 42,612 B（380 源图）；**禁转调色板 PNG**（PNG8 发毛红线）。
## 键盘态「完成」栏在 InputMethod 组件内

Vela 4 渲染坑（V5 无）：① 同一父容器动态插入/show 翻转的节点**沉到静态兄弟之下**（组件边界是合成边界，组件子树整体盖在页面内容之上）；② `justify-content: flex-end` 分支自适应宽 `<text>` 测宽 0 不渲染。

- 「完成」栏 `.kbdone` 在 `InputMethod.ux` **组件内部**（根内容 = bar 32 + 拼音行 28 + 键盘 305 = **365px**，bar 顶 = 满屏底 − 365 = band10 **y155** / band9 125 / Pro 115 / rw 149）；文本显式宽度 + `text-align: right`；点击经 **`close` 事件**交回页面（`@close="closeKb"` / `doneEdit` 接线）。
- **键盘根底贴满屏底（2026-12-03 真机确认，现行契约）**：`layout.ime.canvasH` 取各机型满屏高（band10 520 / band9 490 / pro336 480 / rw432 514 / 圆屏 466·480），根顶 = 屏高 − 365 = **155 / 125 / 115 / 149**；圆屏 `rootH` 328/334、`top` 由生成器按 `canvasH − rootH` 产出（138 / 132 / 146）。**模拟器只绘制到 y466，band 系在模拟器上会裁掉键盘底部（y≥466 不绘制也不投递触摸），不能再用模拟器底部截图/底区点按当判据**；模拟器只用于非底部区域的布局检查。
  历史依据：333 轮按 466 锚定时 `tools/kb-bottom-qa.py` 四台模拟器纯色页只画到 y465；用户真机反馈键盘下方仍留 54/24/14/48px 黑边，改贴满屏底后真机确认显示正常，不再回退 466 口径。
- **根节点锚定：只绑 `top`，绝不绑 `bottom`，组件 CSS 也不留 `bottom:0`**。Vela 里绝对定位节点的 `bottom` 压过 `top`，而输入法根节点的包含块是页面（= 屏高），绑 `bottom:0` 会把锚定权交给页面、绕过这里的显式常量。`keyboardRootGeometry` 仍返回 `bottom` 只作对账（贴底轮恒 0），**模板不许再绑它**。
- **键面分支门禁只认「非圆屏」**：`InputMethod.ux` 的 `.kbBody` / `.cvalrow-wrap` 一律写 `if="{{shape !== 'circle'}}"`。**写成 `shape === 'pill-shaped'` 等值门禁会把 rect 机型（Pro / REDMI Watch）整块键面判没**——两个分支都不渲染，屏幕上只剩一条「完成」栏，看起来像「输入法过于靠上、下方一大片空白」。`shape` 缺省取构建期 `SCREEN.shape`，调用方不传 `screentype`。
- **键盘态页面内容**：可见缝 = 页头命中区底 74 到键盘根顶（band10 155 / band9 125 / Pro 115 / rw 149 / 圆屏 132~146）；既有页面仍按 y76..100 的保守缝排版，贴底后只会多出可见空间，不改页面几何。弹键盘后根顶以下全被组件盖住（z-index 不可靠），「弹键盘时要看的值」挪进 74..根顶 之间。
- **模拟器质检纪律（`tools/kb-bottom-qa.py`）**：① Vela 镜像十几秒不操作就熄屏，熄屏会把快应用**直接关掉**（logcat 里 App Closed），截图全黑但 adb 照常回 ok——判据只能是「画面点亮 + 首页格子点得动」，唤醒一律点 `(w/2, 8)`（页头时钟带，非命中区），亮着时盲点会落到桌面拉起别的快应用。② `pm install` 覆盖同名包后**运行期仍可能跑旧 bundle**→ 复检必须 `--fresh`（先杀该 AVD 的模拟器再冷起），并核对机上 `pages/input/input.jsc` 字节数 == 本地包。③ 四台模拟器并发会压死（黑屏 + adb logcat 挂起），一次一台（`tools/kbq-sequential.sh`）。④ NuttX 的 `md5` 对四个不同 profile 返回同一个值，**不可用作校验**，用 `ls -l` 的字节数。
- **页面模板禁再加 kbBar**（theme.css `.kbBar` 保留但无使用者）；键盘态草稿卡翻转显示稳妥写 `if`。

## 统一数字小键盘 pages/numinput

全 App 共用的**整页**自绘数字键盘（随机数上下限/单位换算/密码长度等），取代页内挂 `<input-method>`（页内输入法贴满屏底、键盘根顶随屏高：band10 155 / band9 125 / Pro 115 / rw 149，弹出就盖住正文只剩页头下沿 74 到根顶的缝）。

- **调用**：`g.router.push('/pages/numinput', { field, title, value, type, allowNegative, allowDecimal, min, max, maxLen, hint })`。`type` 取 `'int'`/`'decimal'`；`allowNegative`/`allowDecimal` 传 `'0'` 关键（键面变灰）；`min`/`max`/`maxLen` 键盘页内校验（越界 toast），`maxLen` 是字符数上限。
- **回传双通道都要走**：键盘页点「确定」先写 `numInputSession`（globalThis 会话态快通道）**和** `inputResult`（一次性文件异步兜底），写成功才 `router.back()`；调用方 onShow 先 `numInputSession.take(field)`（同步；命中后 `inputResult.clear()`），没命中再 `inputResult.take(cb)`（异步读文件）。只靠内存会跨 bundle 丢结果，只靠文件有可见延迟。
- **定长字段传 `value: ''`**（预填当前值会在 maxLen 处把用户卡死），当前值放 `hint` 提示行；不限长字段随意。

## if/show 包装 div 必须带完整几何 CSS 类

带 `if` 的 div 必须有 CSS 规则（`position` + `left/top` + `width/height`），否则里面的绝对定位子元素不会被布局。band10/Pro/band9 引擎与 SDK 模拟器**宽容**，**小米手环 11 固件严格执行**（手环 11 输入框只出完成栏、按键区全空的根因）。

- 凡带 `if`/`show` 的包装 div 一律给带完整几何的 CSS 类（内联 style 不算数），不留「无 class 无 style」裸 div。
- 给包装层加 `position` 必须保持布局原点不变：Vela 绝对定位子节点挂**直接父节点布局原点**。InputMethod 的 `kbBody` 定位 `top:60px`（= 完成栏 32 + 拼音行 28）；**改成 top:0 会把整棵按键子树上移 60px**。
- 键盘组件根容器高写死 **365px**（不用 `auto`），overflow 恒 hidden。
- 新增包装层后跑三机型键盘态**像素对比**（band10/band9/pro336 各 7 张截图，`tools/cmp-shots.py`）。

## 页头与底部动作键

页头（`PageHead.ux`）整条是**返回命中区**（`.phHit` y0..74，点了 `router.back()`），**页头里不许放任何别的可点元素**：

- **动作键一律放页面底部**，通用样式 `common/styles/actrow.css` 的 `.actRow`（使用页显式 @import；band10 top 400 / Pro top 360，Pro 由 profile 替换对改）。底部多键时**主操作在上、次要/危险在最底**。
- 页头右上角「完成」多余：键盘态完成在输入法组件 `.kbdone`（随根顶：band10 y155..187 / band9 125..157 / Pro 115..147 / rw 149..181）。
- **不能靠 z-index 摆平**（Vela 渲染器丢弃 zIndex，层序按文档顺序）；唯一稳的办法是**命中区与可点元素不重叠**。
- 门禁 **R15**（`scanHeaderOverlaps()` 扫全部页面 @click 绝对盒与 `.phHit` 求交，重叠拦下构建）；改页头命中区或动作键后跑 `node tools/release-gate.mjs --only-r15`。
- 键盘态（kbShow）输入法占屏幕底部 305px，底部动作键被盖：**带输入法的页面动作键要 `show="{{ !kbShow }}"`**（照 notebook/rename 既有做法）。

## 版本号同步

快应用版本号 **5 处一致**（脚本自动改，手改也要改齐）：`src/manifest.json` / `package.json` / `src/pages/about/about.ux`（`v<版本>`）/ `src/pages/set/set.ux`（`版本 <版本>`）/ `README.md` 顶部「版本：」行。R6 校验前三者与 README。

设置页「关于 BandBox」卡另有 **`versionCode <N>` 展示行**（真机没有 adb，辨包唯一设备端判据）：由 make-release.sh 按包内 versionCode 一并同步（源码里写当前号，构建时改成新号）；该卡用复合类名 `card cardAbout` 加高 22px，R17 的 CARD_COUNT 计数兼容 `class="card xxx"` 复合类名。

插件版本号（`plugin/bandbox-helper/{manifest.json,package.json,package-lock.json}`）只在**插件源码真改**时升。自 0.1.1 起插件与快应用**共用同一条版本线**：改快应用版本号时插件 4 处一起改（manifest / package / package-lock / `src/plugin.js` 的 `PLUGIN_VERSION`，build.mjs 构建期校验一致）。插件文档/注释**禁用版本阈值表述行为**（编号归一后 `0.1.1` 会被误读成旧包，改写成不依赖版本号的表述）。

## 冷启动减负：协议栈不进启动路径

- **`app.ux` 不得 import** `otpBridge`/`qrBridge`/`otpProtocol`/`otp`/`otpAccounts`/`otpStore`/`qrProtocol`/`qrFavStore`；启动路径只留 `src/utils/pushInbox.js` 薄缓冲层。
- **推送链路**：app onCreate 调 `pushInbox.init()` 订阅 interconnect，消息按 `app` 字段分 `otp`/`qr`/`note`/`clip` 桶（歌词协议 `bandbox-lyrics` 不进缓冲，由统一接收页自订阅）。用户进页时桥接层 `init()` 调 `pushInbox.claim(...)` 认领并原样回放，落库与回执照旧，数据不丢。**认领触发点（onShow）**：`set/transfer`（统一接收页，claim 全部桶）、`otp/list`、`qrcode/fav`、`notebook/list`、`clipboard`；**新增 OTP/二维码/便签/剪贴板相关页要在 onShow 补对应 init**。手机端通过协议 `app` 字段决定数据存入哪项功能，手环统一接收页按功能分发，不再保留各功能页的独立「从手机传输」入口。
- **状态挂 global**：页面独立 bundle、模块级变量不跨 bundle——`__bbPushInbox`/`__bbOtpBridge`/`__bbQrBridge`；otp 分片 `session` 必须全 app 只一份（挂法照 `global.js`/`perf.js` 先例）。
- 已知可接受行为变化：插件侧「手环在线 · N 个账户」显示推迟到首次进 OTP/二维码页。
- **别把 `announceReady` 节流单位改回毫秒**：`lastAnnounceAt` 统一用 `otp.epochSeconds()`（秒）；毫秒/秒混用会让自己的节流把就绪广播挡掉，插件侧永远等不到 ready。
- 模拟器无 logcat 服务：测冷启动走「埋点写 `internal://files/bandbox/perf.txt` → `adb shell cat /data/files/<pkg>/bandbox/perf.txt`」。

## 记忆存储

本项目所有需要「记住」的约定、决策、约束与进度统一写入 **PowerContext**（`powercontext-project-context` 技能的 `remember_memory`，scope 用 `resolve_scope_binding` 解析出的绑定），保证跨会话、跨助手共享；不要只写在本地文件或聊天里就当作已记住。本文件只写规则、约束与操作口径；历史决策、事故经过、失败试验记录不在这里展开。

## 加速度计订阅必须走 accelHub

`@system.sensor` 实测语义：**全局单订阅槽**（被占时后续 subscribe 被静默忽略，不 fail 不抛错）；`unsubscribeAccelerometer()` 是**全局退订且异步落定**（紧跟的新订阅会被一起杀）；已注册回调**持续收帧、与页面可见性无关**。

- **任何页面不得直接调 subscribe/unsubscribe**；跨页面共享传感器一律 `src/utils/accelHub.js`：订阅只做一次、由栈底传感器页持有（封面 `ensureSubscribed()`），帧经消费者槽转发。页面 onShow `setConsumer` 挂处理器（引用存模块级变量）、onHide `clearConsumer` 摘（引用比较防误摘），onHide/onDestroy **不退订**（只有持有页 onDestroy 才 unsubscribe）。
- 独立叶子页（邻居页不订阅）可维持 onShow 订阅/onHide 退订；一旦与其它传感器页共存于同一路由栈必须迁 accelHub。
- 摇一摇内核 `src/utils/motionShake.js`（迟滞边沿 + 双甩配对 + 冷却 + 静默窗 + 上膛窗）；单测 `node tools/test-motion-shake.mjs`；E2E `tools/shake-sim.py`（gRPC 注入 z 轴甩动，不转屏）。

## 字号与图标清晰度

对标 Hyper Box（图标简洁、文字又大又清晰）；手环 1.6" 屏 1 CSS px = 1 物理像素，**R18/R19 会拦回退**。

### 字号

- **硬底线 14px（R18）**：`src/**/*.ux` 的 `font-size` 字面量 <14px 直接 fail；唯一白名单 `input.ux` 的 `.nlT`（30×24 按钮里的换行符字形）。
- **目标线 15px**：提示/说明/副标题优先 15px；放不下**先删字**，仍放不下才落 14px。
- **高频面**（已抬过别压回）：首页网格标签 19px/行高 24、图标 36×36（rw 48）；列表/分类/收藏/隐藏行名称 22px、副题 15px（首页工具列表不渲染副题）；首页字标 35px、其他页标题 18px、时钟 16px（首页大标题时钟 15px）；设置页与工具管理卡标题 19px、副题 15px；卡片底色 #262626、206 宽卡圆角 30（网格卡圆角 26）；actrow.css actRowT 16（theme.css 的 clock/title/cardTitle/btnText/hint 零模板引用已删、`.actRow/.actRowT` 拆到 actrow.css，见 2026-11-28 体积轮）。
- **文字色三档**：主 `#FFFFFF`、次 `rgba(255,255,255,0.72)`、提示 `rgba(255,255,255,0.55)`；正文/提示**不得低于 0.55**；0.45 只给占位符，0.3 左右只给禁用态/纯装饰（R19 对独立 `color:` 白透明度 <0.4 提醒不阻断）。
- **行高**：单行 `line-height ≥ font-size+4`；盒子高 ≥ 行高；字号/几何一律整数。
- 改字前先看盒子：20px 行能放 14px；16px 紧凑行放 14px 要目检裁字；改盒子高度同步 `INNER_H`/`CARD_COUNT`（R17 会拦）。

### 图标规格

- **桌面应用图标源图 `src/common/icon.png` 恒 192×192 RGBA 满幅圆形**。手环 9 真机应用列表显示 192×192 图标时出现裁切和花屏，打包时由 `profiles/band9.json` 的 `assets.icon` 单独缩至 96×96 RGBA（参考 [Physium 的手环 9 构建](https://github.com/asahiqin/physium-aiot/blob/main/build.py#L50)）。其他机型沿用源图。改源图从现图 LANCZOS 缩放重出，禁 PNG8。
- **52×52 RGBA8、8× 超采样 + 光学 fit 到 48/52 + LANCZOS 一次缩放；禁 PNG8 / 调色板**。
- 线宽：主描边 ≈6px（两遍绘制按 `6/(INK_W·k)` 归一）、圆头线帽（`line` / 开放 polyline / `arc` 端点补圆）；**禁 2~3px DIM 辅助线**。
- 配色：单色 `#5AC8FA`（浅天蓝，`C=BLUE`），`DIM`/`RED` 不再用于图标。
- 显示尺寸：首页网格 **36×36**（rw 48×48 不变，格子 126 宽等比）；首页列表/分类行 **44×44**（band9 40×40）；toolcat/toolact/toolfav/toolhide 行 **52×52**（band9 48×48）；**只缩不放**（显示尺寸不得大于源图）。首页网格图标缩小时 `.cell`/`.cell2` 的 `padding-top` 同步加大保持卡内上下居中（36 图标 = padding 10）。
- **`profiles/*.json` 的 `assets.icons` 是图标出图尺寸令牌**（`apply-profile` 的 `writeIcons` 从 `assets/icons52` 母版缩放，`release-gate` R9 按它复核）：非圆屏基线 36（rw432 48），**圆屏三套 profile 必须是 52**（列表行 44、工具管理行 52，跟 main 的 36 会反向放大发糊）。圆屏的 `icons` 令牌由 `tools/gen-watch-profile.mjs` 生成，重跑后确认未被冲掉。
- 答案之书封面用专用 `answerBig.png`（88×88 源图按 66 显示，fit 到 80 主体）；**禁把 52 源图拉到 66**。
- 改图标后先跑 `python3 tools/gen-assets/gen.py --icon-preview`（52/48/44 三档铺 #262626），确认再打包。生成器 `gen.py`（38 个 icon_* 含 answerBig）/ `gen_cats.py`（11 分类）/ 12 个单图脚本共享 `@icon_asset` 装饰器与线宽常量。

## 内存与重启缓解

Vela 部分系统接口隐性内存泄漏且无内存/fps 查询 API；必须压低系统接口调用频次、原生回调持有、常驻对象体积与每秒分配抖动：

- **KV 一进程读一次盘（`utils/kv.js`）**：`init()` 只在 `!ready` 时读盘，就绪后走内存；`reload(cb)` 显式逃生口。读盘返回若 `dirty||writing||pending` 只把磁盘值合并进未写过的键（防启动早期页面先写被冲）。`set/remove/reset` 递增 `rev()` 供派生缓存失效。
- **docs 跨 bundle 缓存（`utils/docs.js`）**：全局 `__bbDocsRev` 在 save/remove/rename 成功后递增；`list(dir)` 缓存 `{dir,rev,docs}`（命中返回 slice）、`read` 缓存最后一份 `{uri,rev,text}`。`pages/lyrics/**`、`pages/notebook/**` **禁直接调 g.fs.writeText/remove/rename**，一律走 docs。
- **互联层单例（`interconnectCore.js` + `interconnect.js`）**：状态挂 `globalThis.__bbIC`；同一 connect 实例只绑一次 onmessage/subscribe/onopen/onclose/onerror（`boundConnect === connect` 守卫，1006 断连重建也只绑一次）。`otpBridge.disarm()` 在 otp/list、set/transfer 的 disarm()（onHide/onDestroy）中调用，防全局回调长期持有页面闭包。
- **页面栈上限 5 层 + 溢出状态胶囊（`router.js` + `navStore.js`）**：`MAX_STACK=5`；第 6 页入栈时 `pageLife.currentFrame()` 抓 route/params、页面可选 `snapshot()` 抓状态，`navStore.freezeCurrent()` 写 RAM 热环再 `replace()` 销毁父页；`back()` 发现父帧冻结用 `replace(parent.route, parent.params)` 重建并 `restore()`。正常栈深仍走原生 push/back。
- **页面小睡 Nap / preNap（`pageLife.js` 转发、`pageLifeHost.js` 实现）**：每页必须 `export default life({...})` 包装导出；模板根 `<div class="page">` **内部**必须有 `<div class="napWrap" if="{{ awake }}">`（theme.css 同尺寸几何；4 个不引 theme.css 的全屏叶子页豁免）。**`if="{{ awake }}"` 不能放页面根节点上**（Vela scene root 不能是 DomIfFragment，否则 `scene or root_ or app_ is null` 新页不显示）。Vela 不处理隐藏页的 awake 更新，所以 `router.push` 原生 push 前调 `preNap(len)` 卸当前页 UI 树；返回时 onShow 置 awake 重建（落在转场动画内）。**栈深 <3 不睡**（整树重建比返回转场慢，返回会先黑屏一瞬再亮起；首页与一级页 UI 树常驻、返回秒显），栈深 ≥3 才卸当前页，常驻 UI 上限 3 棵（深层栈越深睡得越多）；`memNap=0` 一键关闭 preNap。**小睡占位层**：napWrap 旁必须有反相门控的 `<div class="napWrap" if="{{ !awake }}"><text class="napLoadT">加载中…</text></div>`（同屏互斥，零新增替换对——`.napLoadT` 的 `width: 212px` 由 theme.css 裸字面量对自动物化成各机型宽），深路径返回重建期间显示「加载中…」而不是整屏空黑（防误以为重启）；R21 强制两者齐备。
- **自动续页已整体移除**：手环正常退出经常不触发 onHide 或进程先于异步落盘被杀，靠「已进后台」标记区分崩溃不可靠 → **重开恒回首页**；navStore 是纯内存虚拟帧栈 + RAM 胶囊（无任何磁盘状态），R22 会拦续页接口复活。**页面不得直接 import navStore**（经 `globalThis.__bbNav` 访问）。
- **返回拦截**：`life()` 给每页加 `onBackPress`，非首页/栈深>1 返回 true 并延后一拍 `g.router.back()`（`$valid`/栈深检测防双弹）；`navBackPress=0` 可关闭。门禁 **R21**（根节点 napWrap/awake、小睡占位层 !awake、life 包装、禁 show 代替 if）与 **R22**（MAX_STACK=5、freeze/thaw、preNap/wakePrevious、navStore 只允许 app/router 引入）随 R1~R20 一起跑，支持 `--only-r21`/`--only-r22` 单独自查。
- **高频计算与长亮**：`otpStore.list()` 按 `g.kv.rev()` 缓存 normalized 列表；`otpState.resolve()` 缓存 TOTP 成功态（键含 id/secret 尾6位/摘要/counter/period/digits/algorithm，上限 64 超限清空）；otp/list 与 otp/detail 每秒只重算 remaining；`pushInbox.classify()` 先 `'"bandbox-otp"'`/`'"bandbox-qr"'` 字面量过滤再 JSON.parse；companion/clock 精美样式或关秒走整分 +20ms 对齐 minuteTimer；historyData 月份缓存 LRU ≤3；performance.ux 测试链用 runTimer+runSeq 并在 onHide/onDestroy `cancelRun()`。
- **门禁 R20**（支持 `--only-r20`）：① `@system.file` 只允许 utils/fs.js、utils/kv.js；② `@system.interconnect` 只允许 utils/interconnect.js；③ 含 `setInterval(` 的文件必须含 `clearInterval(`；④ lyrics/notebook 禁直接 g.fs 写删改；⑤ 禁手动注册 `$watch`（Vela 退出后会残留绑定方法），固定 prop 在初始化时读取，动态显隐用模板绑定。

## 其它硬约束（勿破坏）

- 发行包**不带性能埋点**：`src/utils/perf.js` 的 `ENABLED` 恒 false，`src/app.ux` 不得 import 埋点模块（R2 拦）。
- 页面对象**不得同时出现 `data` 与 `private`**（Vela 运行时抛错、页面黑屏）。
- **禁 `tools/png8.mjs` 转换带抗锯齿边缘的 UI 小图**。
- `src/utils/{otp,otpAccounts}.js` 与 `plugin/bandbox-helper/src/` 下同名文件必须逐字一致（cross 测试按 SHA-256 校验）。
- **包名六处同步**：`src/manifest.json` 的 `package` + `src/utils/{otpProtocol,qrProtocol}.js` + `plugin/bandbox-helper/src/{protocol,otpProtocol,qrProtocol}.js` 的 `TARGET_PKG`（插件靠包名寻址手环应用，漏一处手机侧收不到消息；改后跑 `node tools/test-otp-cross.mjs`）。
- 提交/打包前源码树必须 band10 基线态（`apply-profile.mjs --check band10` 通过），不得把物化态提交进仓库。
- 合规红线：无激活/付费/引流、无第三方闭源依赖、无内置字库、数据全部自建或公共领域改写。

## 手机联动（阶段 2）

手环端三个工具经 AstroBox 插件 / Android 伴侣与手机互通，登记与实现口径如下。

- **app id 清单**：`remote`（翻页器 `/pages/remote`）、`clipboard`（剪贴板同步 `/pages/clipboard` + 详情 `/pages/clipboard/show`）、`backup`（数据备份 `/pages/backup`）。工具数唯一口径仍是 `src/data/apps.js` 条目数（当前 52）；路由必须三处同步：`manifest.json` 的 `router.pages`、`src/utils/qaRoute.js` 的 `ROUTES`、`tools/circle-routes.json`（`node tools/circle-routes.mjs --check` 对账），新增页面文件缺失会被拦下。
- **分类**：第 10 类 `{ id: 'phone', name: '手机联动', icon: '/common/icons/catPhone.png' }`，成员 `['remote','clipboard','backup']`；第 11 类 `{ id: 'feed', name: '信息流', icon: '/common/icons/catFeed.png' }`，成员 `['stock','exchange','hot','rss']`（股指行情 / 汇率换算 / 热搜榜 / RSS 阅读，数据经手机伴侣 `bandbox-feed` 通道取回）；`cats.js` 是唯一真源，`apps.js` 一律不加 `cat` 字段（R16 硬约束）。
- **clip 桶**：`pushInbox` buckets 增加 `clip`，`classify()` 先按 `'"bandbox-clip"'` 字面量过滤再 JSON.parse；只进缓冲层，**不进启动路径**（`app.ux` 禁 import 协议栈）。回执帧只由 `clipProtocol.ackMessage`/`errMessage` 构造并经 `interconnectUtil.send`；重复 id 在正文校验前命中即只回 ack（幂等重发），reason 仅 `empty`/`too-large`。历史 KV `'clipHistory'` 上限 10 条、新条在前。
- **restoreBoot 顺序与 3KB 预算**：`app.ux` onCreate 用 `restoreBoot.begin()` 包裹原有 `layoutFlag.read`/`g.kv.init`；顺序 = 读 pending → CRC/schema 校验 → 旧 store 备份 → 写新 store → `layoutFlag.write(新 kv.home)` → 清空并重写 notes/lyrics → 删 flag/pending/bak → 置 `__bbJustRestored`。**任何一步写盘失败 = store 回滚到备份，flag/pending 故意保留供下次启动重试**（目录是整清重写、幂等）；只有校验不过 / pending 缺失才清 flag/pending 放弃恢复。两条路径都保证回调且不卡启动。`src/utils/restoreBoot.js` 源码 **≤3072B**（实测 3062B，纯协议 `backupProtocol`，不 import `docs.js`）；超限须把 CRC/校验内联或抽极小纯函数。
- **备份包不含 qa/暂存文件**：快照只含用户数据（store/layout/notes/lyrics），不得打包 `internal://files/bandbox/qa/` 标记（route.json / last.txt）与恢复用 pending/bak 暂存文件；恢复方向按 seq 乱序聚合，每片回 `chunk_ack`。

## Android 伴侣 App（android-companion/）

- `android-companion/` 是同仓子目录（Android 伴侣 App，Kotlin + Compose + **Miuix**，HyperOS 风格 UI），与手环端 `src/` 快应用**不共用构建**，改动不参与快应用门禁。配色唯一来源是 `MiuixTheme`（`ui/theme/BandBoxTheme.kt` 从 Miuix `Colors` 推导 `BandBoxPalette`），共享组件/图标/弹窗/输入框统一走 Miuix（`BandBoxDialog`、`BandBoxTextField`、`BandBoxIcons`）。
- `applicationId` 与 `namespace` 必须等于 `src/manifest.json` 的 `package`（`com.lkjhg.bandbox`）；改包名两处一起改。
- 构建/测试：`cd android-companion && ./gradlew assembleDebug` / `./gradlew testDebugUnitTest`（或用 `/opt/gradle-9.9.4/bin/gradle`）；工具链 AGP 9.5.3（内置 Kotlin，KGP 2.5.0）/ Gradle 9.9.4 / Compose 1.13.0 / Miuix 0.9.5-rc06 / compileSdk 37.2（需 `platforms;android-37.2` 与 `build-tools;37.0.0`）；本机 SDK 路径写在被忽略的 `local.properties`（`sdk.dir=…`）。**JDK 必须 ≥21**（本机用默认 `JAVA_HOME=/home/ljj/opt/jdk25/jdk-25.0.5.1+2`）：Miuix 的 class 文件是 Java 21 字节码（major 65），用 JDK 17 跑单测会 `UnsupportedClassVersionError`（加载 `MiuixIcons$Symbol` 时炸），编译能过但测试全红。
- `versionName` 跟随手环端 `src/manifest.json`（当前 `0.2.4`），可用 `scripts/package.sh --version-name` 显式覆盖（打伴侣单发的老主版本时用）。`versionCode` 照手环端 `make-release.sh` 的策略**自动取号**：扫全部 git worktree 的 `android-companion/builds/*/说明.md` 与 APK 文件名、并上 `app/build.gradle.kts` 默认值，取已用过的最大号 + 1；`--version-code` 可显式覆盖（低于最大号会告警），`--dry-run` 只算号不构建。打包成功后脚本把最大号回写 `build.gradle.kts` 默认值（只升不降）。伴侣取号线独立于手环端（`builds/` 不入库，不参与 `beta/`/`release/` 取号）。
- **首页 Hero 设备样式图按设备名匹配**：`app/src/main/assets/device_art/<asset>.webp`（当前 52 台机型，600px 高 WebP）+ `core/device/DeviceArtCatalog` 规范化匹配（中文名 / 英文蓝牙名 / 型号代码 / 变体，别名最长优先）。机型表唯一真源是 `android-companion/scripts/prepare-device-art.py` 的 `DEVICES`，改完重跑脚本生成 assets 与 `DeviceArtData.kt`，**不要手写别名或图片**；未匹配（含用户自定义蓝牙名）回退 `BandIllustration` 矢量插画，禁止拿基础图硬套未知机型。`DeviceArtCatalogTest` 校验别名唯一、展示名自匹配、资源齐全。
- `local.properties`、`keystore.properties`、`*.jks` 一律不入库（`.gitignore` 已忽略）；release 签名只在本地 `keystore.properties` 存在时启用，仓库不含私钥/JKS。
- **打包工具**：统一入口 `android-companion/scripts/package.sh`。`--debug` = mock 通道，不需要 AAR，debug 包**不打包 AAR**，产物 `builds/debug/`；`--release` = 真实小米穿戴通道，必须本地有 AAR + 发行 JKS，产物 `builds/release/BandBox-Companion-<version>-<code>.release.apk`（各目录含 SHA256SUMS/说明.md，`builds/` 不入库）。首次准备：`scripts/fetch-wear-sdk.sh`（从 Vela 官方 demo 下载并校验 AAR 到 `app/libs/`）、`scripts/make-keystore.sh`（`sign/release` PEM → 本地 JKS，随机口令、CN 必须 `com.lkjhg.bandbox`）。
- **通信通道**：debug 默认 `mock`（模拟设备，演示/自动化）；release 默认 `xiaomi`（`AndroidXiaomiWearBridge` 反射接入 AAR：`getNodeApi` / `MessageApi.sendMessage` / `addListener` / `AuthApi` 权限）。无 AAR 或无小米运动健康时分别落 `SDK_UNAVAILABLE` / `APP_NOT_INSTALLED`，首页给安装/打开小米运动健康的引导；**禁用 mock 通道冒充真机结论**，真实互通须真机签收。
- **导航与设置页口径**：底栏四项固定为「首页 / 传输 / 信息流 / 设置」（设置在最后，首页右上角不再放设置按钮）；连接诊断入口在设置页「连接与后台」组的「连接诊断」，点进 `Routes.DIAGNOSTICS` 详情页（带返回箭头，非底栏 Tab）。正式包不显示通信通道切换（release 启动时强制 `xiaomi`，仅 debug 显示 mock / xiaomi 单选）。
- **后台保活增强**：开启保活时弹指引（最近任务上锁 / 应用设置允许后台高耗电），悬浮窗未授权时自动跳系统「显示在其他应用上层」设置页；授权后前台服务挂 **1×1 像素透明悬浮窗**（`SYSTEM_ALERT_WINDOW`，不可点不可聚焦）辅助保活，`MainActivity.onResume` 调 `KeepAliveController.sync()` 校准服务与悬浮窗（从设置页返回立即生效）。别删权限、悬浮窗与 `sync()`——MIUI 概率性误杀靠这两层兜底。**常驻通知文案必须跟随连接状态实时刷新**（`core/service/KeepAliveNotificationText.kt` + 服务内订阅 `client.connection`/`client.device`）：冷启动时服务先于 SDK 连上，不能把启动瞬间的「未连接设备」写死；已连接时显示「已连接：<设备名>」。
- **导航 Tab 切换禁用整页 alpha**：`ui/motion/PageMotion.kt` 的 `TAB` 用「新页在上层不透明落定（`TAB_SETTLE` ≈1.2% 屏高）」而不是交叉淡化——华为 / 鸿蒙（EMUI）上两层整页透明度合层会闪屏；`PageMotionTest` 有「任何过渡都不许动整页 alpha」的回归用例。
- **备份来源机型**：手环端 `src/utils/backupBridge.js` 组装备份时写入构建期 `PROFILE` 作为 `deviceProfile`；伴侣端接收时把小米穿戴上报的设备名记入索引 `deviceName`（`BackupStore`），展示优先级 = 设备名 → profile id（`BackupDeviceCatalog`，profile 组映射展示名与 `device_art` 外观图）；导入的旧包没有设备名时按 profile 回退，两者皆空才显示「未知机型」。
- **双向心跳与同步完成判定（`bandbox-hb`）**：伴侣每 5 秒发一轮 `bandbox-hb` ping（同一 id 同时发 `bandbox-lyrics`/`bandbox-otp` hello，兼容旧手环包），等任意一方回同 id `pong`；收到记 RTT，连续 3 轮无 pong 降级 `SILENT` 但**不触发重连**（手环应用没运行 ≠ 蓝牙断开）。手环端 `src/utils/pushInbox.js` 在 app 层直接回 pong（任意页面都生效，不进 OTP/QR/便签桶，不引协议栈进启动路径）。四项同步发送前必须 `client.probeLink()` 真往返探活，无应答直接失败不发数据；等待 ack 期间监听断连；窗口到期再探活一次——**ack = 已确认保存；在线无 ack = 未确认；探活失败 = 失败**。OTP `sync_delta` 只在 ack 后 `commitSuccess`，无回执保留 pending（重发幂等），不得乐观推进 baseline。手环端应答器与伴侣同版本发布；旧手环包只有歌词/OTP 页面级 pong 兼容，QR/便签需升级手环包。
- **闭源 SDK 例外（2026-12-11 用户明确要求保留 AAR 真机通道）**：小米穿戴 SDK AAR 是闭源厂商库，只允许本地 `app/libs/`（已 gitignore）且只进 release 包；仓库源码与 debug/开源构建保持无 AAR、MIT 可编译。任何情况下不得把 AAR / JKS / 口令提交入库。若未来要求正式包也零闭源，只能删除 release 通道改为 mock-only，不能悄悄入库。
- 本阶段已实现插件四项能力（LRC 歌词 / TOTP 双向同步 / 二维码文本导入 / 闪传便签）+ 连接诊断 + 后台保活开关，以及**阶段 2 三项**：剪贴板传入（`bandbox-clip`，含控制中心磁贴与系统分享入口）、五键翻页器（无障碍服务只声明 `canPerformGestures`，不读窗口内容）、全量备份（含手环端 `restoreBoot` 冷启动原子恢复）。**信息流仍为预留页**（界面可达、功能未实现），禁宣称可用。
