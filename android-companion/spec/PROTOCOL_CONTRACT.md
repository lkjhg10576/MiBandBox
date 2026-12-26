# BandBox 双端通信协议契约（第一阶段冻结版）

> 适用对象：`android-companion/`（Android 伴侣 App，Kotlin）实现者。
> 目标：不改动手环端一行源码，仅凭本文档即可实现 100% 协议兼容。
> 真源：本仓 `src/utils/*`、`plugin/bandbox-helper/src/*`、`tools/test-*.mjs`、`plugin/bandbox-helper/test/*.test.mjs`。
> 文档中所有字段、常量、边界、文案均直接取自上述真源，标注 `文件:行号`。任何与本文档冲突的实现都以真源为准。

---

## 0. 铁律（本阶段不可违背）

1. **手环端增量规则**：本阶段其余协议维持既有字段；仅新增 `bandbox-hb` 心跳应答（见 I 节）与歌词时间轴侧车消息 `times`（`app = "bandbox-lyrics", v = 1`，见 B.2 / B.5；旧手环包对未识别 `type` 静默忽略，手环端对 `times` 永不回 `err`）。
   > 2026-12-11 增量：为让伴侣 App 能在任意页面验证链路，手环端**仅新增**了应用级 `bandbox-hb` 心跳应答（`src/utils/pushInbox.js`，四套业务协议字段零改动），详见文末「I. 双向心跳增量」。
2. **公共信封只有 `app` / `v` / `type`**，部分消息额外带 `id`、`ts`。**不得强制要求 `crc` 字段**，**不得强制要求 `ts` 字段**。`Phase-0.md` 里提出的 chunk 带 `crc` 方案（`docs/new-plan-extracted/Phase-0.md:40-52`）**未落地、禁止实现**；手环端 chunk 消息只有 `{app,v,type,id,seq,total,...}`，没有 `crc`（`src/utils/lyricsTransfer.js:36-46`、`src/utils/otpProtocol.js:232-234`）。
3. **所有消息都是 UTF-8 JSON 字符串**，通过小米穿戴 interconnect 通道传输；Android 侧 `applicationId` 必须是 `com.lkjhg.bandbox`（`src/manifest.json` 的 `package`），否则手环收不到（`src/utils/*Protocol.js` 的 `TARGET_PKG`）。
4. **消息文本必须唯一**：手环端 interconnect 有 **80ms 同文本去重**（`src/utils/interconnectCore.js:75`：`text === lastDispatchText && now - lastDispatchAt < 80` 直接丢弃）。因此每条消息必须带唯一 `id`（或递增/随机内容），否则会被静默吞掉。
5. **单帧上限 12 KB**：`CHUNK_LIMIT = 12 * 1024 = 12288`（UTF-8 字节）；分片外层预留 `ENVELOPE_RESERVE = 256`（`src/utils/lyricsTransfer.js:17-20`、`src/utils/otpProtocol.js:36-39`）。
6. 四套协议共用同一条 interconnect 通道，靠顶层 `app` 字段分流；任何一套的 `parse` 对别套消息返回 `bad-app` 并静默忽略（`src/utils/lyricsTransfer.js:69-71`、`src/utils/otpProtocol.js:115-117`、`src/utils/qrProtocol.js:97-99`、`src/utils/noteProtocol.js:194-196`）。
7. 版本号恒 `v = 1`（各 `*Protocol.js` 的 `VERSION`）。

---

## A. 四套路由总表

| app 字段 | v | 方向 | 页面直连 | 走 pushInbox | 用途 |
|---|---|---|---|---|---|
| `bandbox-lyrics` | 1 | 手机→手环（含手环→手机回执） | **是**（歌词页自己订阅 interconnect，不经缓冲） | **否** | LRC 歌词推送 |
| `bandbox-otp` | 1 | 双向 | 否 | **是**（`otp` 桶） | TOTP/HOTP 账户双向同步 |
| `bandbox-qr` | 1 | 手机→手环（含手环→手机回执） | 否 | **是**（`qr` 桶） | 二维码文本导入 |
| `bandbox-note` | 1 | 手机→手环（含手环→手机回执） | 否 | **是**（`note` 桶） | 手机闪传便签 |
| `bandbox-hb` | 1 | 双向 | 否 | 应用级直接应答（不进业务桶） | 双向心跳 / 同步前探活（见 I 节） |

依据：

- `Phase-0.md:55-59` 的全量 app 路由表（lyrics = 页面自订；otp/qr/note = 进 pushInbox）。
- `src/utils/pushInbox.js:46`：`buckets: { otp, qr, note }`；`pushInbox.js:58-74` 的 `classify()` 只缓冲 `bandbox-otp` / `bandbox-qr` / `bandbox-note`，**明确不缓冲 `bandbox-lyrics`**（`pushInbox.js:60`）。
- 歌词页 `src/pages/lyrics/transfer/transfer.ux:164-192`：`arm()` 直接 `interconnectUtil.onMessage(...)`，不认领 pushInbox；`disarm()` 退订并 `clearLastMessage()`。
- OTP 认领点：`otpBridge.js:269-291`（进 OTP 页 `init()` → `pushInbox.claim('otp', handle)`）；二维码：`qrBridge.js:78-84`（`claim('qr', ...)`）；便签：`noteBridge.js:167-171`（`claim('note', ...)`）。

> Android 端建议等价实现：lyrics 消息只在歌词功能页存活期间处理；OTP/QR/note 消息进入各自的待认领缓冲，进入对应功能时回放（与手环端 pushInbox 行为对齐）。**缓冲容量**：普通消息 32 条、分片 96 条（`pushInbox.js:28-29`），仅作诊断参考，Android 侧不要求逐字一致。

---

## B. 歌词协议（`bandbox-lyrics`）

真源：`src/utils/lyricsTransfer.js`（手环端运行态）、`plugin/bandbox-helper/src/protocol.js`（手机端规格副本）、`plugin/bandbox-helper/src/lrc.js`（LRC 解析与标题来源）。

### B.1 常量与错误码

| 常量 | 值 | 出处 |
|---|---|---|
| `APP_ID` | `bandbox-lyrics` | `lyricsTransfer.js:13` |
| `VERSION` | `1` | `lyricsTransfer.js:14` |
| `CHUNK_LIMIT` | `12288` | `lyricsTransfer.js:17` |
| `ENVELOPE_RESERVE` | `256` | `lyricsTransfer.js:20` |

| reason | 中文文案 | 出处 |
|---|---|---|
| `bad-json` | 消息格式错误 | `protocol.js:34` |
| `not-armed` | 请在手环上打开「从手机传输」页面 | `protocol.js:35` |
| `write-failed` | 手环保存歌词失败 | `protocol.js:36` |
| `bad-seq` | 传输中断，请重新发送 | `protocol.js:37` |
| `version` | 协议版本不匹配，请更新插件 | `protocol.js:38` |
| `bad-app` | 消息来源不匹配 | `protocol.js:39` |
| `bad-type` | 消息类型不匹配 | `protocol.js:40` |
| `empty` | 歌词内容为空 | `protocol.js:41` |

### B.2 消息全表

公共字段顺序（JSON 键序）：`app` → `v` → `type` → 其余字段（`message()` 先写三个公共字段，再按 payload 的键序展开，`lyricsTransfer.js:36-46`）。

**手机 → 手环**

| type | 字段 | 类型 | 必填 | 上限/说明 | 出处 |
|---|---|---|---|---|---|
| `hello` | `id` | string | 是 | 唯一 id | `protocol.js:328-330` |
| `times` | `id` | string | 是 | 与同事务 `lyrics`/`chunk` 共用 id（紧接正文之前下发） | `protocol.js` |
| | `title` | string | 是 | 歌名 | 同上 |
| | `fmt` | string | 是 | `'plain' | 'line' | 'word' | 'enhanced'` | 同上 |
| | `lt` | number[] | 是 | 与 `lines` 等长；行级毫秒时间戳（无时间戳行 `-1`） | 同上 |
| | `ct` | number[][] | 否 | 仅 `word`/`enhanced` 且不超 `12032` 字节预算时携带；每行长度等于 Unicode 码点数 | 同上 |
| | `pair` | number[][] | 否 | 双语翻译配对 `[[mainIdx, subIdx], ...]`，`main` 恒为非中文行 | 同上 |
| `lyrics` | `id` | string | 是 | 唯一 id | `protocol.js:304-310` |
| | `title` | string | 是 | 非空；超 12032 字节由发送端拒绝 | 同上 |
| | `lines` | string[] | 是 | 非空数组 | 同上 |
| | `count` | number | 是 | = `lines.length` | 同上 |
| | `ts` | number | 否（实现会带） | Unix **毫秒** | 同上 |
| `chunk` | `id` | string | 是 | 同一事务所有片同 id | `protocol.js:321-323` |
| | `seq` | number | 是 | 从 0 开始，严格递增 | 同上 |
| | `total` | number | 是 | ≥1 | 同上 |
| | `title` | string | 是 | 标题随分片元数据单独传 | 同上 |
| | `data` | string | 是 | 文本片段（**非** JSON 数组） | 同上 |

**手环 → 手机**

| type | 字段 | 类型 | 必填 | 说明 | 出处 |
|---|---|---|---|---|---|
| `pong` | `id` | string | 是 | 原样回 `hello`/`ping` 的 id | `lyricsTransfer.js:264-266`、`transfer.ux:338-355` |
| `ack` | `id` | string | 是 | 请求 id | `lyricsTransfer.js:228-230` |
| | `ok` | boolean | 是 | 恒 `true` | 同上 |
| | `name` | string | 是 | 手环保存后的文件名（`docs.save` 返回） | `transfer.ux:407` |
| `err` | `id` | string | 是 | 请求 id | `lyricsTransfer.js:235-237` |
| | `reason` | string | 是 | 见 B.1 | 同上 |
| `ready` | `id` | string | 否 | 手环进入「从手机传输」页时上报；手机原样回 `pong` | `lyricsTransfer.js:250-252`、`transfer.ux:213-217` |
| `progress` | `id` | string | 是 | 请求 id | `lyricsTransfer.js:242-244` |
| | `received` | number | 是 | 已收片数 | 同上 |
| | `total` | number | 是 | 总片数 | 同上 |

> 手环端**没有** `not-armed` 的发送点（`ERRORS` 里保留该码，`lyricsTransfer.js:24`，但 `transfer.ux` 未使用）；Android 侧收到时按文案映射即可，不要主动发送。
>
> **`times` 降级与静默约定**：发送端构建 `times` 时受单帧上限 `CHUNK_LIMIT - ENVELOPE_RESERVE`（12032 UTF-8 字节）约束：若带 `ct` 超预算，先丢弃 `ct` 只保留 `lt` + `pair`；仍超预算则返回 `null` 不发送 `times`（手环端按默认节奏播放）。**手环端处理 `times` 失败一律静默丢弃、永不回 `err`**（也不影响正文 `ack` 回执）；旧手环包 `handle()` 对未识别 `type` 本就静默忽略，零破坏兼容。发送端下发 `times` 本身若失败只作弱提示，不得阻断后续 `lyrics`/`chunk` 正文推送。

### B.3 歌词单包与分片

**单包 `lyrics`**（`protocol.js:301-316`）：

```
body = lines.join('\n')
single = JSON.stringify({app, v, type:'lyrics', id, title, lines, count: lines.length, ts: Date.now()})
if byteLength(single) <= CHUNK_LIMIT → mode='single'
```

**分片**：`chunkBudget = CHUNK_LIMIT - ENVELOPE_RESERVE - byteLength(title)`（`protocol.js:201-203`，注意 title 按**原始 UTF-8 字节**计，不是 JSON 转义后成本）。

`splitChunks(text, limit)`（`protocol.js:209-229`、`lyricsTransfer.js:115-135`）：

1. `lines = text.split('\n')`；
2. 逐行累计 `jsonTextCost(line)`；
3. 若当前片已有行且 `cost + 2 + lc > max` → 封片（`2` 是行间 `\n` 的 JSON 转义开销）；
4. 否则 `cost += (buf.length ? 2 : 0) + lc`，把该行加入；
5. 循环结束封最后一片；**空文本也产出 1 片**（`chunks=['']`）。

**`jsonTextCost(text)` 精确公式**（`lyricsTransfer.js:106-108`、`protocol.js:193-195`）：

```
jsonTextCost(text) = utf8ByteLength(JSON.stringify(String(text ?? ''))) - 2
```

即：把该字符串单独 JSON 序列化（含两端引号）后的 UTF-8 字节数，减去两个引号的 2 字节。转义开销（`"` → `\"`、`\` → `\\`、`\n` → `\n`（2 字节）、`\r`、`\t` 等）全部计入；中文/Emoji 原样输出，按 UTF-8 字节计。

**发送前校验** `checkTransferable(title, lines)`（`protocol.js:237-253`）：

- `titleLimit = CHUNK_LIMIT - ENVELOPE_RESERVE = 12032`；标题 UTF-8 字节 > 12032 → `{ok:false, reason:'title-too-long', bytes, limit}`；
- 任一行 `jsonTextCost(line) > chunkBudget(title)` → `{ok:false, reason:'line-too-long', lineIndex, bytes, limit}`（保证「不切断一行」）；
- 否则 `{ok:true}`。

**接收会话** `acceptChunk(session, msg)`（`lyricsTransfer.js:186-223`）：

- `seq`/`total` 必须是 number，`total>0`，`0 ≤ seq < total`，否则 `bad-seq`；
- `id` 变化 → 开新会话（重置 `seq=-1`、`title`、`parts`）；
- 同一 id 的 `total` 变化 → `bad-seq`；
- `seq !== 上一片+1` → `bad-seq`（乱序/缺片）；
- 未收齐 → `{ok:true, done:false, received, total}`，由接收端回 `progress`；
- 收齐 → `{ok:true, done:true, title, text: parts.join('\n')}`，接收端落盘 `buildText(title, text)`。

**落盘格式**：`buildText(title, body)` = `body === '' ? title : title + '\n' + body`（`lyricsTransfer.js:141-145`）。分片路径也必须首行是标题（`transfer.ux:378-383`）。

### B.4 标题来源

`parseLrc(text, fileName)`（`lrc.js:269-303`）：

1. 逐行解析，元数据标签 `[ti:xxx]` 记入 `title`（**只取第一个非空 `ti`**，`lrc.js:284`）；
2. 解析完若 `title` 仍为空 → `titleFromFileName(fileName)`（`lrc.js:195-201`：`lastIndexOf('.')`，`dot>0` 时截断，再 `trim`）；
3. 所以：**`[ti:]` 优先，其次文件名去扩展名**。

手机端 `pickTitle(parsed, fileName)`（`plugin.js:264-272`）在 `parseLrc` 之上加了两条 UI 规则，Android 侧建议照抄：

- 若 `parsed.title` 非空且 `!== titleFromFileName(fileName)` → 用 `parsed.title`；
- 否则若文件名像 URI（`isUriLikeName`：含 `%3A` / `%2F`，或以 `content:` / `document%3A` / `primary%3A` 开头，`plugin.js:250-258`）→ 取正文第一行前 30 字，空则 `'未命名'`；
- 否则 `parsed.title || titleFromFileName(fileName) || '未命名'`。

### B.5 LRC 解析要点（Android 需复刻）

- 元数据标签正则：`^\[(ti|ar|al|by|offset|length|re|ve|au|by|tool|encoding):(.*)\]$`（大小写不敏感，`lrc.js:11`；注意源码中 `by` 出现两次，字符集合等价，照抄即可）。
- 时间标签：`[mm:ss.xx]` / `[mm:ss.xxx]` / `[mm:ss]`（`lrc.js:14`）；增强逐字 `<mm:ss.xx>`（`lrc.js:23`）。
- 行首连续时间标签是行时间；其余 `[time]` / `<time>` 剥离。
- 行首多个标签且行内还有逐字标签时 `repeat=1`（`lrc.js:245-248`）。
- 换行按 `\r\n|\r|\n` 切分（`lrc.js:271`）。
- 编码：UTF-8 BOM → 严格 UTF-8 → GBK/GB18030 → 非严格 UTF-8 兜底（`lrc.js:155-190`）。
- **时间轴保留（`timing` / `buildCharTiming`）**：
  - 行首标签转毫秒记入 `lt[i]`（无行首标签时取首个行内标签，仍无则 `-1`）；多行首标签展开时 `timing` 同步按行复制。
  - 行内 `[time]` / `<time>` 按出现顺序切为 `words: [{t, text}]`（与 trim 后正文逐字符拼接一致；保留末尾空 text 时间戳作为结束哨兵）。
  - `buildCharTiming(lines, timing)` 输出每行按 Unicode 码点计长的毫秒时间戳：`word`/`enhanced` 词内按码点数整除均分（`wStart + floor(k * span / m)`）到下一词起点；`line` 按 `[lt[i], nextNonPartnerT)` 均分；末行给 `max(2000, 字数 * 400)`；无时间戳行每码点 `-1`。
- **双语翻译配对（`buildPairs` / `isChinese`）**：
  - 语种判定 `isChinese(text)`：含日文假名（`U+3040–U+30FF`）或韩文谚文（`U+AC00–U+D7AF`）直接判非中文；否则统计 CJK 表意文字（`U+4E00–U+9FFF` / `U+3400–U+4DBF`）占「字母数字 + CJK」≥ 50% 为中文（`cjk * 2 >= total` 且 `total > 0`）。
  - 相邻两行均有有效时间戳（`>= 0`）、时间差 `|lt[i+1] - lt[i]| <= 300ms` 且一行非中文、一行中文 → 记 `[mainIdx, subIdx]`（`main` 恒为非中文行，原文与翻译谁在前都认），配对后跳过下一行不重复配对。
  - **不做机器翻译**：没有同时间轴中文行则无配对；主文档正文仍保留全部行。

---

## C. OTP 协议（`bandbox-otp`）

真源：`src/utils/otpProtocol.js`、`src/utils/otpAccounts.js`、`src/utils/otp.js`、`src/utils/otpStore.js`、`src/utils/otpBridge.js`（以上手环端），以及 **`plugin/bandbox-helper/src/otpSync.js`**（三态同步模型，仅插件侧有，`src/utils/` 下**没有** `otpSync.js`）；插件侧同名协议文件行为与手环端一致（`tools/test-otp-cross.mjs` 校验）。

### C.1 常量与错误码

| 常量 | 值 | 出处 |
|---|---|---|
| `APP_ID` | `bandbox-otp` | `otpProtocol.js:29` |
| `VERSION` | `1` | `otpProtocol.js:30` |
| `TARGET_PKG` | `com.lkjhg.bandbox` | `otpProtocol.js:33` |
| `CHUNK_LIMIT` | `12288` | `otpProtocol.js:36` |
| `ENVELOPE_RESERVE` | `256` | `otpProtocol.js:39` |
| `chunkBudget()` | `12032` | `otpProtocol.js:162-164` |
| 时间偏移范围 | `[-300, 300]` 秒 | `otpStore.js:15-16` |

| reason | 中文文案 | 出处 |
|---|---|---|
| `bad-json` | 消息格式错误 | `otpProtocol.js:58` |
| `bad-app` | 消息来源不匹配 | `otpProtocol.js:59` |
| `version` | 协议版本不匹配，请更新插件或手环应用 | `otpProtocol.js:60` |
| `bad-type` | 消息类型不匹配 | `otpProtocol.js:61` |
| `bad-secret` | 密钥无效（需 Base32） | `otpProtocol.js:62` |
| `bad-account` | 账户数据无效 | `otpProtocol.js:63` |
| `bad-seq` | 传输中断，请重新发送 | `otpProtocol.js:64` |
| `write-failed` | 手环保存账户失败 | `otpProtocol.js:65` |
| `not-ready` | 手环未就绪 | `otpProtocol.js:66` |
| `too-large` | 单条账户数据过大 | `otpProtocol.js:67` |
| `unsupported-algorithm` | 手环暂不支持该算法 | `otpProtocol.js:68` |
| `unknown-id` | 账户不存在 | `otpProtocol.js:69` |

### C.2 消息全表

**手机 → 手环**

| type | 字段 | 类型 | 必填 | 说明 | 出处 |
|---|---|---|---|---|---|
| `hello` | `id` | string | 是 | 唯一 id | `otpProtocol.js:375-377` |
| | `time` | number | 是 | **手机 Unix 秒**（`Math.floor`） | 同上 |
| `ping` | `id` | string | 是 | 探测心跳 | `otpProtocol.js:399-401` |
| `list_accounts` | `id` | string | 是 | 拉取全量 | `otpProtocol.js:404-406` |
| `upsert_accounts` | `id` | string | 是 | 全量覆盖式 upsert | `otpProtocol.js:281`（`planSync`） |
| | `accounts` | object[] | 是 | 账户数组 | 同上 |
| | `ts` | number | 否（实现会带） | 毫秒 | 同上 |
| `remove_account` | `id` | string | 是 | | `otpBridge.js:172-180` |
| | `ids` | string[] | 是 | 待删 id | 同上 |
| `sync_delta` | `id` | string | 是 | | `otpProtocol.js:255` |
| | `upsert` | object[] | 是 | 增量新增/修改 | 同上 |
| | `remove` | string[] | 是 | 增量删除 id | 同上 |
| | `ts` | number | 否（实现会带） | 毫秒 | 同上 |
| `set_offset` | `id` | string | 是 | | `otpProtocol.js:409-414` |
| | `offset` | number | 是 | **秒**；手机把偏移下发给手环，**手环钟快了传负数** | 同上、`otpBridge.js:196-203` |
| `chunk` | `id` / `seq` / `total` / `kind` / `field` / `data` | 见 C.4 | 是 | 分片 | `otpProtocol.js:232-234` |

**手环 → 手机**

| type | 字段 | 类型 | 必填 | 说明 | 出处 |
|---|---|---|---|---|---|
| `ready` | `accountsCount` | number | 是 | 账户数 | `otpProtocol.js:380-386` |
| | `timeOffsetSec` | number | 是 | 当前偏移（秒） | 同上 |
| | `time` | number | 是 | 手环 Unix 秒 | 同上 |
| `pong` | `id` | string | 是 | 回 `hello`/`ping` 的 id | `otpProtocol.js:389-396` |
| | `accountsCount` / `timeOffsetSec` / `time` | number | 是 | 同上 | 同上 |
| `accounts` | `id` | string | 是 | 回 `list_accounts` 的 id | `otpProtocol.js:281`、`otpBridge.js:107-120` |
| | `accounts` | object[] | 是 | 全量账户 | 同上 |
| | `ts` | number | 否 | 毫秒 | 同上 |
| `ack` | `id` | string | 是 | | `otpProtocol.js:417-421` |
| | `ok` | boolean | 是 | 恒 `true` | 同上 |
| | `received` | number | 否 | 落盘条数 | 同上 |
| `err` | `id` / `reason` | string | 是 | | `otpProtocol.js:424-426` |
| `progress` | `id` / `received` / `total` | number | 是 | | `otpProtocol.js:429-431` |
| `chunk` | `id` / `seq` / `total` / `kind` / `field` / `data` | 见 C.4 | 是 | 分片 | `otpProtocol.js:232-234` |

> `ready` **不带 `id`**；`pong` 带 `id`。手环在连接建立（status=1）与收到 `hello`/`ping` 时回执（`otpBridge.js:141-154`、`282-290`）。

### C.3 账户字段全表与规范化

账户对象**键序固定**（`normalizeAccount` 返回顺序，`otpAccounts.js:108-121`）：

| 字段 | 类型 | 必填 | 规范化规则 | 出处 |
|---|---|---|---|---|
| `id` | string | 是 | 非空字符串；空 → 整个账户返回 `null` | `otpAccounts.js:83-84` |
| `name` | string | 否 | `clampText(raw.name, 40)`（**UTF-16 代码单元**计长） | `otpAccounts.js:110` |
| `issuer` | string | 否 | `clampText(raw.issuer, 24)` | `otpAccounts.js:111` |
| `secret` | string | 是 | `normalizeBase32` 后非空；空 → `null` | `otpAccounts.js:85-86` |
| `type` | string | 否 | `'hotp'` 否则 `'totp'` | `otpAccounts.js:87` |
| `algorithm` | string | 否 | 大写 + 去非 `[A-Z0-9]`；白名单 `SHA1|SHA256|SHA512`，否则 `SHA1` | `otpAccounts.js:88-91` |
| `digits` | number | 否 | `floor` 后 `===8 ? 8 : 6` | `otpAccounts.js:92` |
| `period` | number | 否 | `floor` 后 `15..120` 保留，否则 `30` | `otpAccounts.js:93-94` |
| `counter` | number | 否 | `floor` 后 `<0 → 0` | `otpAccounts.js:95-96` |
| `createdAt` | number | 否 | `floor`；`<=0 → floor(Date.now()/1000)` | `otpAccounts.js:97-98` |
| `counterModifiedAt` | number | 否 | `floor`，默认 0 | `otpAccounts.js:99` |
| `extraParams` | object | 否 | 复制 `raw.extraParams` 的自有可枚举键（非数组对象） | `otpAccounts.js:100-107` |

**`normalizeBase32(secret)`**（`otpAccounts.js:24-32`）：`String(secret).toUpperCase()`，仅保留 `ABCDEFGHIJKLMNOPQRSTUVWXYZ234567`（剔除空格、连字符、`=` padding、以及一切非字母表字符如 `1`）。

**`decodeBase32(secret)` 合法性**（`otpAccounts.js:35-54`）：清洗后空 → 非法；`length % 8 ∈ {1,3,6}` → 非法；`{0,2,4,5,7}` 合法（尾部位按标准丢弃）。

> 注意：`normalizeAccount` 只要求 secret 非空；`validateAccount` 才做 Base32 长度校验（`otpAccounts.js:128-134`，失败 reason `bad-secret`）。

### C.4 分片（`planSync` / `acceptChunk`）

**`splitAccountChunks(accounts, limit)`**（`otpProtocol.js:171-197`）：

- `max = limit>0 ? limit : 12032`；
- 每条 `c = jsonTextCost(JSON.stringify(item))`；
- `c + 1 > max` → 进 `tooLarge`（`+1` 是条目后逗号），**不发**；
- 否则若当前组非空且 `cost + 1 + c > max` → 封组；
- `cost += (buf.length ? 1 : 0) + c`；
- 返回 `{groups, tooLarge, total: groups.length}`。

**`splitIdChunks(ids, limit)`**（`otpProtocol.js:202-227`）：同上，但条目是 `String(id)`，`c = jsonTextCost(id字符串)`。

**`planSync(kind, payload, id)`**（`otpProtocol.js:249-296`）三态：

- `kind === 'sync_delta'`：
  1. `single = encode('sync_delta', {id, upsert, remove, ts:Date.now()})`；`byteLength(single) ≤ CHUNK_LIMIT` → `{mode:'single', id, json}`；
  2. 否则 `splitAccountChunks(upsert)`；有 `tooLarge` → `{mode:'invalid', reason:'too-large', index:tooLarge[0], id}`；
  3. `splitIdChunks(remove)`；`total = upsert组数 + remove组数`；**upsert 组在前、remove 组在后**，`seq` 从 0 严格递增；每片 `chunkMessage(id, seq, total, 'sync_delta', 'upsert'|'remove', JSON.stringify(group))`；
  4. 返回 `{mode:'chunk', id, jsons, total}`。
- 其它 kind（`accounts` / `upsert_accounts`）：
  1. `single = encode(kind, {id, accounts, ts})`；`≤ CHUNK_LIMIT` → single；
  2. 否则 `splitAccountChunks(accounts)`；有 tooLarge → invalid；
  3. 每片 `chunkMessage(id, i, groups.length, kind, 'accounts', JSON.stringify(group))`；
  4. 返回 chunk。

**chunk 字段**：`{app:'bandbox-otp', v:1, type:'chunk', id, seq, total, kind, field, data}`，其中 `data` 是**JSON 数组字符串**（不是对象）。`kind ∈ {accounts, upsert_accounts, sync_delta}`；`field ∈ {accounts, upsert, remove}`（`otpProtocol.js:232-234`、`356-366`）。

**`acceptChunk(session, msg)`**（`otpProtocol.js:311-368`）：

- `seq`/`total` 必须 number，`total>0`，`0≤seq<total`，否则 `bad-seq`；
- `kind`、`field` 必须是非空字符串，否则 `bad-type`；
- `session.id !== msg.id || session.kind !== kind` → 开新会话；
- 同 id/kind 但 `total` 变化 → `bad-seq`；
- `seq !== 上一片+1` → `bad-seq`；
- 收齐后逐片 `JSON.parse(data)`，必须为数组，否则 `bad-account`；
  - `field==='accounts'` → 并入 `accounts`；`field==='upsert'` → 并入 `upsert`；`field==='remove'` → `String(x)` 并入 `remove`；其它 field → `bad-type`；
- 返回 `{ok:true, done:true, kind, payload}`，`payload` 为 `{accounts}` 或 `{upsert, remove}`。

### C.5 三态同步模型（`plugin/bandbox-helper/src/otpSync.js`，仅插件侧）

> 本节所有 `otpSync.js:行号` 均指 **`plugin/bandbox-helper/src/otpSync.js`**（`src/utils/` 下无此文件）。

容器：`{baseline:[], local:[], deletedIds:[], loaded:false}`（`otpSync.js:23-25`）。

| 操作 | 行为 | 出处 |
|---|---|---|
| `replaceAll(sync, accounts)` | `baseline = local = normalize(accounts)`（深拷贝），`deletedIds=[]`，`loaded=true` | `otpSync.js:30-38` |
| `applyLocalUpsert(sync, accounts)` | 逐个 `normalizeAccount`；若 `sameCore`（`secret+issuer+name+type` 全等）命中已有 local 项 → **复用其 id**；再按 id 覆盖/追加；返回写入条数 | `otpSync.js:45-61`、`138-145`、`147-158` |
| `applyLocalRemove(sync, id)` | 从 local 移除；`deletedIds` 去重追加 | `otpSync.js:66-70` |
| `getSyncDelta(sync)` | `upsert` = local 中新增或**稳定序列化**与 baseline 不同的项；`remove` = baseline 中有、local 无（或在 deletedIds）的 id；**已删除 id 从 upsert 过滤掉** | `otpSync.js:77-108` |
| `hasPending(sync)` | delta 非空 | `otpSync.js:113-116` |
| `commitSuccess(sync)` | `baseline = local`（深拷贝），`deletedIds=[]` | `otpSync.js:121-124` |
| `discardLocal(sync)` | `local = baseline`（深拷贝），`deletedIds=[]` | `otpSync.js:129-132` |

**稳定序列化**：`JSON.stringify(normalizeAccount(a))`，依赖规范化键序固定（`otpSync.js:15-18`）。

### C.6 OTP 算法（Android 需实现）

- Base32 规范化/解码：`otp.js:33-67`。
- 计数器 8 字节大端：`otp.js:73-88`。
- SHA-1：`otp.js:93-180`；HMAC-SHA1：`otp.js:185-200`；动态截断：`otp.js:205-213`。
- `clampDigits`：只认 `8`/`7`/`6`（`otp.js:225-230`）——注意**协议层 `normalizeAccount` 只留 6/8**（`otpAccounts.js:92`），算法层多一个 7。
- `clampPeriod`：`15..120`，否则 30（`otp.js:233-237`）。
- `totpCounter(nowSec, period, offsetSec)`：`t = floor(nowSec)+offsetSec`；`counter = floor(t/period)`；`remaining = period - (t - counter*period)`，`<=0` 时取 `period`（`otp.js:253-260`）。
- **M1 只实现 SHA1**：`createCodeFromCounter` 对 `SHA256/SHA512` 返回 `unsupported-algorithm`（`otp.js:266-276`）。但账户字段允许 `SHA256/SHA512` 存在（`otpAccounts.js:14`），同步不会因算法被拒。
- `otpauth://` 解析/生成：`otpAccounts.js:160-289`。

---

## D. 二维码协议（`bandbox-qr`）

真源：`src/utils/qrProtocol.js`、`plugin/bandbox-helper/src/qrImport.js`。

### D.1 常量与错误码

| 常量 | 值 | 出处 |
|---|---|---|
| `APP_ID` | `bandbox-qr` | `qrProtocol.js:23` |
| `VERSION` | `1` | `qrProtocol.js:24` |
| `MAX_TEXT_BYTES` | `512` | `qrProtocol.js:30` |

| reason | 中文文案 | 出处 |
|---|---|---|
| `bad-json` | 消息格式错误 | `qrProtocol.js:44` |
| `bad-app` | 消息来源不匹配 | `qrProtocol.js:45` |
| `version` | 协议版本不匹配，请更新插件或手环应用 | `qrProtocol.js:46` |
| `bad-type` | 消息类型不匹配 | `qrProtocol.js:47` |
| `empty` | 内容为空 | `qrProtocol.js:48` |
| `too-large` | 内容过长（上限 512 字节） | `qrProtocol.js:49` |
| `write-failed` | 手环保存收藏失败 | `qrProtocol.js:50` |

### D.2 消息表（单包直发，无分片）

| 方向 | type | 字段 | 类型 | 必填 | 说明 | 出处 |
|---|---|---|---|---|---|---|
| 手机→手环 | `qr_import` | `id` | string | 是 | 唯一 id | `qrProtocol.js:137-143` |
| | | `text` | string | 是 | 清洗后文本 | 同上 |
| | | `ts` | number | 否（实现会带） | 毫秒 | 同上 |
| 手环→手机 | `qr_ack` | `id` | string | 是 | 回请求 id | `qrProtocol.js:146-148` |
| | | `ok` | boolean | 是 | 恒 `true` | 同上 |
| | | `duplicate` | boolean | 是 | 该文本已在收藏中 | 同上 |
| 手环→手机 | `qr_err` | `id` | string | 是 | | `qrProtocol.js:151-153` |
| | | `reason` | string | 是 | | 同上 |

### D.3 `clean(text)` 规则（`qrImport.js:22-30`）

```
raw = String(text ?? '')
normalized = raw.replace(/[\r\n]/g, '').trim()
if normalized == ''            → {ok:false, reason:'empty'}
if utf8ByteLength(normalized) > 512 → {ok:false, reason:'too-large'}
else                           → {ok:true, text:normalized}
```

即：**去掉所有 `\r` 与 `\n`**（拼接，不保留换行）→ `trim` → 空串 `empty` → 超 512 **UTF-8 字节** `too-large`。

---

## E. 便签协议（`bandbox-note`）

真源：`src/utils/noteProtocol.js`、`src/utils/noteBridge.js`、`src/utils/docs.js`（`safeName`）。

### E.1 常量与错误码

| 常量 | 值 | 出处 |
|---|---|---|
| `APP_ID` | `bandbox-note` | `noteProtocol.js:24` |
| `VERSION` | `1` | `noteProtocol.js:25` |
| `MAX_TITLE_LEN` | `24` | `noteProtocol.js:30` |
| `MAX_BODY_CHARS` | `1000` | `noteProtocol.js:31` |
| `MAX_BODY_BYTES` | `3072` | `noteProtocol.js:32` |
| `CONFLICT_MODES` | `rename` / `overwrite` | `noteProtocol.js:34-37` |

| reason | 中文文案 | 出处 |
|---|---|---|
| `bad-json` | 消息格式错误 | `noteProtocol.js:52` |
| `bad-app` | 消息来源不匹配 | `noteProtocol.js:53` |
| `version` | 协议版本不匹配，请更新插件或手环应用 | `noteProtocol.js:54` |
| `bad-type` | 消息类型不匹配 | `noteProtocol.js:55` |
| `empty` | 便签正文不能为空 | `noteProtocol.js:56` |
| `title-too-long` | 标题过长（上限 24 字） | `noteProtocol.js:57` |
| `body-too-long` | 正文过长（上限 1000 字） | `noteProtocol.js:58` |
| `body-too-large` | 正文体积过大（上限 3072 字节） | `noteProtocol.js:59` |
| `write-failed` | 手环保存笔记失败 | `noteProtocol.js:60` |

### E.2 消息表（单包直发，无分片）

| 方向 | type | 字段 | 类型 | 必填 | 说明 | 出处 |
|---|---|---|---|---|---|---|
| 手机→手环 | `note_push` | `id` | string | 是 | 唯一 id | `noteProtocol.js:201-218` |
| | | `title` | string | 是 | 已 `normalizeTitle`（可能为空串） | 同上 |
| | | `body` | string | 是 | 已 `normalizeBody` | 同上 |
| | | `conflict` | string | 是 | `rename`（默认）/ `overwrite` | 同上 |
| | | `ts` | number | 否（实现会带） | 毫秒 | 同上 |
| 手环→手机 | `note_ack` | `id` | string | 是 | 回请求 id | `noteProtocol.js:221-228` |
| | | `ok` | boolean | 是 | 恒 `true` | 同上 |
| | | `name` | string | 是 | 手环保存后的文件名 | 同上 |
| | | `overwritten` | boolean | 是 | 是否覆盖了同名笔记 | 同上 |
| 手环→手机 | `note_err` | `id` | string | 是 | | `noteProtocol.js:231-236` |
| | | `reason` | string | 是 | | 同上 |

### E.3 清洗与校验（发送前）

- `cleanTitleText(s)`（`noteProtocol.js:84-89`）：
  1. `String(s || '')`；
  2. `.replace(/[\\/:*?"<>|]/g, ' ')`（反斜杠、斜杠、冒号、星号、问号、双引号、尖括号、竖线 → 空格）；
  3. `.replace(/\s+/g, ' ')`（折叠所有空白）；
  4. `.trim()`。
- `normalizeTitle(s)` = `cleanTitleText(s).slice(0, 24)`（UTF-16 代码单元，`noteProtocol.js:91-93`）。
- `normalizeBody(s)` = `String(s ?? '').replace(/\r\n?/g, '\n')`（`noteProtocol.js:95-97`）。
- `normalizeConflict(c)` = `c === 'overwrite' ? 'overwrite' : 'rename'`（`noteProtocol.js:99-101`）。
- `deriveTitle(title, body)`（`noteProtocol.js:104-113`）：
  1. `t = normalizeTitle(title)`；非空 → 返回；
  2. 否则按 `\n` 切 `normalizeBody(body)`，返回**首个** `normalizeTitle(line)` 非空的行；
  3. 仍空 → `'手机便签'`。
- `validateNoteInput(title, body)`（`noteProtocol.js:116-153`）：
  1. `rawTitle = cleanTitleText(title)`；`rawTitle.length > 24` → `{ok:false, reason:'title-too-long', titleLen}`；
  2. `b = normalizeBody(body)`；`!b.trim()` → `{ok:false, reason:'empty'}`；
  3. `b.length > 1000` → `{ok:false, reason:'body-too-long', chars, bytes}`；
  4. `utf8ByteLength(b) > 3072` → `{ok:false, reason:'body-too-large', chars, bytes}`；
  5. 否则 `{ok:true, title: rawTitle || deriveTitle('', b), body: b, chars: b.length, bytes}`。

### E.4 手环侧重名规则（`conflict`）

`resolveUniqueTitle(baseTitle, conflictMode, cb)`（`noteBridge.js:67-100`），`baseTitle = docs.safeName(title) || '手机便签'`，而 `docs.safeName = normalizeTitle`（`docs.js:59-61`）：

- `conflict === 'overwrite'`：最终名 = `baseTitle`；`overwritten = 该名已存在`。
- `conflict === 'rename'`：
  1. `baseTitle` 不存在 → 用 `baseTitle`，`overwritten=false`；
  2. 存在 → 从 `n=2` 起候选 `head + " (" + n + ")"`：
     - `suffix = " (" + n + ")"`；
     - `headMax = max(1, 24 - suffix.length)`；
     - `head = docs.safeName(baseTitle.slice(0, headMax)) || '便签'`；
     - 候选未占用 → 采用；否则 `n+1`；
  3. 当 `n > 99` → 改用时间后缀：`tail = '-' + Date.now().toString(36).slice(-4)`；`headMax = max(1, 24 - tail.length)`；`head = safeName(baseTitle.slice(0, headMax)) || '便签'`；最终名 = `head + tail`。
- 落盘内容：`finalName + '\n' + body`（`noteBridge.js:122`）。
- 手环对同一 `id` 的重复推送会命中 `seen` 缓存（最多 32 条，`noteBridge.js:23-56`），直接重放上次 `note_ack`，不重复落盘。

---

## F. Kotlin 实现对齐要求

### F.1 JSON 序列化

- 使用 **Gson**，且必须 `GsonBuilder().disableHtmlEscaping().create()`。否则 `<`、`>`、`&`、`=`、`'` 会被转成 `\u003c` 等，导致 `jsonTextCost` 与字节预算全部错位（`JSON.stringify` 不转义这些字符）。
- **不要输出 null 字段**：只写非 null 字段（JS 的 `message()` 只展开 payload 里实际存在的键）。
- **数字保持整数**：`seq`/`total`/`count`/`received`/`digits`/`period`/`counter`/`accountsCount`/`timeOffsetSec`/`offset` 用 `Int`；`ts`（毫秒）与 `createdAt` 之外的毫秒时间用 `Long`。**禁止用 `Double`**（会输出 `1.0`）。
- **键序必须与 JS 一致**：用 `LinkedHashMap`/`data class` 声明顺序，或手写 `JsonObject` 按序 `addProperty`。JS 的 `JSON.stringify` 按插入顺序输出，`jsonTextCost` 与稳定序列化 diff 都依赖它。
- **字符串转义与 `JSON.stringify` 对齐**：`"` → `\"`、`\` → `\\`、`\n` → `\n`（2 字节）、`\r`、`\t`、`\b`、`\f`，其余 `< 0x20` → `\u00xx`；非 ASCII（中文、Emoji）**原样**输出。Gson 默认行为与 `disableHtmlEscaping` 后一致；**注意 U+2028/U+2029**：`JSON.stringify` 不转义，Gson 某些版本会转义，需在 `jsonTextCost` 测试中覆盖。

### F.2 字节与成本

- UTF-8 字节长度：`String.toByteArray(Charsets.UTF_8).size`。
- `jsonTextCost(text)` = 「用 Gson 序列化该字符串所得 JSON 文本的 UTF-8 字节数」`- 2`。建议实现为 `gson.toJson(text).toByteArray(UTF_8).size - 2`（`gson.toJson(String)` 产出带引号的 JSON 字符串），与 `JSON.stringify` 对齐。
- `byteLength` 用于标题预算时是**原始 UTF-8 字节**，不是 `jsonTextCost`（`protocol.js:202`）。

### F.3 时间单位

| 字段 | 单位 | 说明 |
|---|---|---|
| `ts`（lyrics/qr/note 消息、otp 的 `upsert_accounts`/`sync_delta`/`accounts`） | **毫秒** | `System.currentTimeMillis()` |
| OTP `hello.time` | **秒** | `System.currentTimeMillis() / 1000` 向下取整 |
| OTP `ready.time` / `pong.time` | **秒** | 手环时钟 |
| OTP `timeOffsetSec` / `set_offset.offset` | **秒** | 手环钟快了为负；范围 `[-300,300]` |
| `createdAt` / `counterModifiedAt` | **秒** | `createdAt` 默认 `floor(now/1000)` |

### F.4 长度计数口径

- JS 的 `String.length` / `slice` 按 **UTF-16 代码单元**计。Kotlin `String.length` 与 `take(n)` 同样是 UTF-16 代码单元，**一致**。例如 `'😀'.length == 2`，`name` 上限 40 指 40 个 UTF-16 单元（不是 40 个 Unicode 码点）。
- 字节上限（512 / 3072 / 12288 / 12032）一律按 **UTF-8 字节**。

### F.5 解析容错

- 所有 `parse` 先 `JSON.parse`，失败 → `bad-json`；非对象/数组 → `bad-json`；`app` 不等 → `bad-app`；`v != 1` → `version`；`type` 非 string → `bad-type`（各 `*Protocol.js` 的 `parse`）。
- Android 侧收到未知 `app` 或未知 `type`：记录诊断日志，**不抛异常、不崩溃**（Phase-1.1 要求）。
- 手环端对未知 OTP 类型**静默忽略**（`otpBridge.js:246-247`），不回 `err`。

---

## G. 测试向量清单（Kotlin 单测必须照抄）

以下向量全部来自本仓已跑通的测试（见文末「校验记录」），Kotlin 侧应逐条断言。

### G.1 RFC 6238 / RFC 4226 / SHA-1

密钥 `GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ`（ASCII `"12345678901234567890"`）（`tools/test-otp.mjs:34`）：

- HOTP-SHA1 6 位，counter 0..9：
  `755224, 287082, 359152, 969429, 338314, 254676, 287922, 162583, 399871, 520489`
  （`tools/test-otp.mjs:35-46`）
- TOTP-SHA1 **8 位**，period=30：
  | t（秒） | code |
  |---|---|
  | 59 | `94287082` |
  | 1111111109 | `07081804` |
  | 1111111111 | `14050471` |
  | 1234567890 | `89005924` |
  | 2000000000 | `69279037` |
  | 20000000000 | `65353130` |

  （`tools/test-otp.mjs:49-64`）
- 6 位与 8 位同源：`r8.code.slice(2) == r6.code`（`tools/test-otp.mjs:66-72`）。
- SHA-1：`"abc"` → `a9993e364706816aba3e25717850c26c9cd0d89d`；空串 → `da39a3ee5e6b4b0d3255bfef95601890afd80709`（`tools/test-otp.mjs:74-79`）。
- `counterToBytes`：`0 → [0×8]`；`1 → [0,0,0,0,0,0,0,1]`；`4886718345 → [0,0,0,0x01,0x23,0x45,0x67,0x89]`（`tools/test-otp.mjs:105-119`）。
- `dynamicTruncate`：`mac=[0..19]` 且 `mac[19]=0x1f` → `((0x0f&0x7f)<<24)|(0x10<<16)|(0x11<<8)|0x12`（`tools/test-otp.mjs:121-129`）。
- `padCode`：`(42,6)→"000042"`；`(1234567,6)→"234567"`；`(0,8)→"00000000"`（`tools/test-otp.mjs:131-135`）。
- `totpCounter`：`(59,30,0)→{counter:1,remaining:1}`；`(60,30,0)→{counter:2,remaining:30}`（`tools/test-otp.mjs:142-151`）。
- `formatCode("123456") → "123 456"`（`tools/test-otp.mjs:137-140`）。
- `resolveOtpState`：`{secret:"A"}` → `invalid-secret`；`algorithm:"SHA256"` → `unsupported-algorithm`；空账户 → `invalid-account`；正常 `t=1111111109` → `07081804`、`remaining=1`（`tools/test-otp.mjs:153-182`）。
- 偏移等价：`resolve(acc, t, 0) == resolve(acc, t+30, -30)`（`tools/test-otp.mjs:184-192`）。
- HOTP 账户：`{type:'hotp',counter:0}` → `755224`（`tools/test-otp.mjs:199-204`）。

### G.2 Base32

- 非法（`len%8 ∈ {1,3,6}`）：`"A"`、`"ABC"`、`"ABCDEF"` → `invalid-secret`（`tools/test-otp.mjs:81-86`）。
- 合法（`{2,4,5,7,0}`）：`"AB"`、`"ABCD"`、`"ABCDE"`、`"ABCDEFG"`、`"JBSWY3DPEHPK3PXP"` → `ok`（`tools/test-otp.mjs:88-92`）。
- 规范化：`"jbsw y3dp-ehp k3pxp=="` → `"JBSWY3DPEHPK3PXP"`；`"jbsw1y3dp"` → `"JBSWY3DP"`（剔除 `1`）（`tools/test-otp.mjs:94-97`）。
- 解码：`"JBSWY3DP"` → `"Hello"`（`tools/test-otp.mjs:99-103`）。

### G.3 `otpauth://` 解析

- `otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub` → `issuer=GitHub, name=alice, type=totp`（`tools/test-otp-accounts.mjs:86-93`）。
- 转义形态 `otpauth:\/\/totp\/GitHub:alice?secret=JBSWY3DPEHPK3PXP&amp;issuer=GitHub&amp;digits=8` → `ok`，`digits=8`（`tools/test-otp-accounts.mjs:95-102`）。
- 参数大小写不敏感 + label 前缀兜底：`otpauth://totp/My%20Issuer%3Abob?SECRET=JBSWY3DPEHPK3PXP&Digits=6` → `issuer="My Issuer", name="bob"`（`tools/test-otp-accounts.mjs:104-109`）。
- issuer 参数优先于 label 前缀：`otpauth://totp/A:alice?secret=JBSWY3DPEHPK3PXP&issuer=B` → `issuer=B, name=alice`（`tools/test-otp-accounts.mjs:111-115`）。
- 非法：`digits=7` → 失败；`https://...` → 失败；`secret=A`（长度非法）→ 失败；`hotp?counter=-1` → 失败（`tools/test-otp-accounts.mjs:117-122`）。
- `hotp + counter + SHA256`：`otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP&counter=5&algorithm=SHA256` → `type=hotp, counter=5, algorithm=SHA256`（`tools/test-otp-accounts.mjs:124-132`）。
- `parseOtpauthText`：多行 + 非法 token，按空白逐个报告（`tools/test-otp-accounts.mjs:134-146`）。
- `buildOtpauthUri` roundtrip；非默认字段进 URI（`algorithm=SHA256`/`digits=8`/`period=60`）（`tools/test-otp-accounts.mjs:148-166`）。

### G.4 歌词 `splitChunks` / 成本

- `jsonTextCost('a"b') = 4`（`a\"b`）、`jsonTextCost('中文') = 6` —— 出自 `tools/test-otp-protocol.mjs:81-84`。
- `jsonTextCost('') = 0`；`jsonTextCost('"') = 2`；`jsonTextCost('\n') = 2`；`jsonTextCost('\\') = 2`；`jsonTextCost('😀') = 4`；`jsonTextCost('abc') = 3`；`jsonTextCost('中') = 3` —— 出自 `plugin/bandbox-helper/test/protocol.test.mjs:89-100`。
- `chunkBudget('') = 12032`；`chunkBudget('abc') = 12029`；`chunkBudget('标题') = 12026`（同上）。
- 短文本单片：`splitChunks('a\nb\nc') → total=1, chunks[0]='a\nb\nc'`（`tools/test-protocol.mjs:102-106`）。
- 中文按字节切：60 行 × 10 个「好」，`byteLength > 1024` 但 `length < 1024`，`splitChunks(text,1024)` 至少 2 片，每片 `jsonTextCost ≤ 1024`，`chunks.join('\n') == text`（`tools/test-protocol.mjs:118-128`）。
- 保留前导空行：`splitChunks('\nabc\ndef')` 重组后 == `'\nabc\ndef'`（`tools/test-protocol.mjs:130-133`）。
- 单行超长独占一片：`'y'.repeat(5000)`，limit=1024 → `total=1`，`chunks[0]==long`（`tools/test-protocol.mjs:135-140`）。
- 空文本仍一片：`splitChunks('') → total=1, chunks[0]==''`（`tools/test-protocol.mjs:142-146`）。
- 重组一致 + 落盘首行标题（`tools/test-protocol.mjs:240-290`）。
- `checkTransferable`：超长单行 → `line-too-long`（`lineIndex=1`）；超长标题 → `title-too-long`；普通中文长歌词 → `{ok:true}`（`plugin/bandbox-helper/test/protocol.test.mjs:158-179`）。
- `planSend` 长歌词每片 `chunkMessage` 上线消息 `byteLength ≤ 12288`（`plugin/bandbox-helper/test/protocol.test.mjs:142-156`）。

### G.5 OTP 分片 / 会话

- 60 个中文名账户 `planSync('accounts', ...)` → `mode='chunk'`，每片 `byteLength ≤ 12288`，重组后 60 条且末条 id 正确（`tools/test-otp-protocol.mjs:86-109`）。
- 单账户超预算：`name='巨'.repeat(7000)` → `tooLarge=[0]`，`groups[0].length==1`（`tools/test-otp-protocol.mjs:111-118`）。
- 乱序拒绝：收 `seq=0` 后收 `seq=2` → `bad-seq`；缺片跳号 `seq=3` → `bad-seq`（`tools/test-otp-protocol.mjs:120-137`）。
- 跨 id 自动开新会话（`tools/test-otp-protocol.mjs:139-147`）。
- `total` 变化 → `bad-seq`；未知 `field` → `bad-type`（`tools/test-otp-protocol.mjs:149-161`）。
- `sync_delta` 分片：**upsert 组在前、remove 组在后**，重组后 `upsert.length==60`、`remove==['a','b','c']`（`tools/test-otp-protocol.mjs:163-177`）。
- 小数据走 single（`tools/test-otp-protocol.mjs:179-186`）。
- 消息构造器字段：`hello.time`、`ready.accountsCount/timeOffsetSec`、`pong.id`、`ack.ok/received`、`err.reason`、`progress.received`、`set_offset.offset`（`tools/test-otp-protocol.mjs:188-212`）。

### G.6 三态同步

- `replaceAll` 后 `hasPending=false`，delta 空（`plugin/bandbox-helper/test/otp-sync.test.mjs:8-18`）。
- 编辑 + 新增 → delta 只含变更项（`otp-sync.test.mjs:20-35`）。
- 删除 → `remove=[id]`、`upsert` 空、删除不进 upsert（`otp-sync.test.mjs:37-45`）。
- 同凭据重复导入复用已有 id（`otp-sync.test.mjs:47-54`）。
- `commitSuccess` 推进 baseline；`discardLocal` 回滚（`otp-sync.test.mjs:56-68`）。

### G.7 便签边界

- `validateNoteInput('', '第一行标题/非法\n第二行正文')` → `ok`，`title='第一行标题 非法'`（`/` → 空格）（`tools/test-note-protocol.mjs:43-46`）。
- 空正文（`'   \n\t '`）→ `empty`（`test-note-protocol.mjs:48-50`）。
- 标题 25 个「一」→ `title-too-long`（`test-note-protocol.mjs:52-54`）。
- 正文 1000 个「字」→ `ok`，`chars=1000`，`bytes=3000`（`test-note-protocol.mjs:56-59`）。
- 正文 1001 个 `a` → `body-too-long`（`test-note-protocol.mjs:61-63`）。
- `byteLength('😀')=4`；`byteLength('字'.repeat(1025)) = 3075 > 3072`（`test-note-protocol.mjs:65-66` **只断言字节数超上限，未调用 `validateNoteInput`**）。
- ⚠️ **`body-too-large` 分支当前不可达**：`validateNoteInput` 先查字符数（`b.length > 1000` → `body-too-long`），再查字节数（`noteProtocol.js:129-145`）。由于 JS `String.length` 按 UTF-16 代码单元计，1000 个单元最多 3000 个 UTF-8 字节（每单元 ≤3 字节），永远到不了 3072。实测 `validateNoteInput('t','字'.repeat(1025))` → `{"ok":false,"reason":"body-too-long","chars":1025,"bytes":3075}`（命令见文末校验记录）。Kotlin 侧应照抄该顺序，不要把 `body-too-large` 当成可触发分支；`MAX_BODY_BYTES=3072` 仍作为常量保留。
- `deriveTitle` 回落：空标题 + 正文全空/空白 → `'手机便签'`（`noteProtocol.js:104-113`）。
- `note_ack` 文案：`overwritten=false` → `已保存到手表笔记本「备忘」`；`true` → `已覆盖手表笔记「备忘」`（`test-note-protocol.mjs:69-82`）。
- 重名 `rename`：`base` → `base (2)` → `base (3)` → …（最多到 99）；`n>99` 时改用 `-<4 位 base36 时间后缀>`（`noteBridge.js:67-100`）。

### G.8 二维码 512 字节边界

- `'a'.repeat(512)` → `ok`；`'a'.repeat(513)` → `too-large`（`plugin/bandbox-helper/test/qr-import.test.mjs:27-36`）。
- 中文：170 个「中」= 510 字节 → `ok`；171 个 = 513 字节 → `too-large`（`qr-import.test.mjs:38-47`）。
- Emoji：128 个 😀 = 512 字节 → `ok`；129 个 → `too-large`（`qr-import.test.mjs:49-52`）。
- 换行拼接：`'  https://example.com\n/abc\r\n  '` → `'https://example.com/abc'`；空内容（含纯空白）→ `empty`（`qr-import.test.mjs:5-25`）。

### G.9 时间轴与双语配对共享向量

真源：`android-companion/app/src/test/resources/lyrics-timing-vectors.json`（插件 `test/lrc.test.mjs` 与伴侣 `LrcParserTest` 共读同一份 JSON 向量，防规则漂移）：

- 覆盖行级、常规逐字 `[time]`、增强逐字 `<time>`、多标签展开 `repeat`、行首多标签+行内标签、双语英文前/中文后、双语中文前/英文后、日文汉字含假名（非中文）+中文翻译、双行日文不配对、韩文+中文配对、纯文本无时间戳不配对、时间差 `> 300ms` 不配对、Emoji 码点对齐。
- `times` 预算降级：`ct` 仅在 `word`/`enhanced` 带且整体 `<= 12032` 字节；超 12032 先丢 `ct`，仍超返回 `null`。

---

## H. 给实现者的 10 条要点（最容易踩的坑）

1. **不要加 `crc`、不要要求 `ts`**。既有 chunk 消息没有 `crc`；`ts` 只是可选项。强制校验会把手环端的正常消息全部拒收（`Phase-0.md:40-52` 的方案未落地）。
2. **每条消息必须有唯一 `id`**，否则被手环 80ms 同文本去重吞掉（`interconnectCore.js:75`）。批量发送时不要复用同一 id 文本。
3. **`jsonTextCost` 用「JSON 序列化后的 UTF-8 字节 − 2」**，不是字符串长度、也不是字符数。中文按 3 字节、Emoji 按 4 字节、`"`/`\`/`\n` 按转义后 2 字节计（`lyricsTransfer.js:106-108`）。
4. **歌词标题预算用原始 UTF-8 字节**（`byteLength(title)`），不是 `jsonTextCost(title)`；`chunkBudget = 12288 - 256 - byteLength(title)`（`protocol.js:201-203`）。别把两者混用。
5. **`splitChunks` 绝不切断一行**：行间 `\n` 的 2 字节转义开销要算进去；空文本产出 1 片；前导空行必须保留（`protocol.js:209-229`）。
6. **OTP `sync_delta` 分片顺序固定**：upsert 组在前、remove 组在后，`seq` 从 0 连续递增；接收端严格按 `seq == 上一片+1` 校验，乱序即 `bad-seq`（`otpProtocol.js:267-277`、`333-336`）。
7. **OTP 单账户超预算是 `invalid`，不是硬切**：`jsonTextCost(JSON.stringify(item)) + 1 > 12032` 的条目进 `tooLarge`，整笔返回 `mode:'invalid'`（`otpProtocol.js:181-184`、`260-262`）。
8. **时间单位别混**：`ts` 是毫秒，OTP 的 `hello.time` / `ready.time` / `pong.time` / `timeOffsetSec` / `set_offset.offset` 是**秒**；`offset` 手环钟快了为负，范围 `[-300,300]`（`otpProtocol.js:375-377`、`409-414`、`otpStore.js:15-16`）。
9. **Gson 必须 `disableHtmlEscaping()`，且不要输出 null**；否则 `<`/`>`/`&` 被转义成 `\u003c` 等，字节预算与 `JSON.stringify` 全错位。数字用 `Int`/`Long`，别用 `Double`。
10. **便签/OTP 的字数上限按 UTF-16 代码单元**（JS `String.length`），字节上限按 UTF-8。`'😀'` 算 2 个「字」、4 个字节；标题 24 是 24 个 UTF-16 单元。`cleanTitleText` 先把 `\/:*?"<>|` 替换为空格再折叠空白（`noteProtocol.js:84-89`），别漏掉反斜杠。

---

## 校验记录（本次会话实际执行）

- `node tools/test-protocol.mjs` → 通过 30 项，失败 0 项。
- `node tools/test-otp.mjs` → 20 passed, 0 failed。
- `node tools/test-otp-accounts.mjs` → 20 passed, 0 failed。
- `node tools/test-otp-protocol.mjs` → 18 passed, 0 failed。
- `node tools/test-note-protocol.mjs` → 3 通过，0 失败。
- `node tools/test-otp-cross.mjs` → 7 passed, 0 failed。
- `node tools/test-note-cross.mjs` → 3 通过，0 失败。
- `cd plugin/bandbox-helper && node --test "test/*.test.mjs"` → tests 135 / pass 135 / fail 0。
- 复核修订追加：`node --input-type=module -e "import n from './src/utils/noteProtocol.js'; console.log(JSON.stringify(n.validateNoteInput('t','字'.repeat(1025))))"` → `{"ok":false,"reason":"body-too-long","chars":1025,"bytes":3075}`。
- 复核修订追加：`ls src/utils/otpSync.js` → 无该文件；`plugin/bandbox-helper/src/otpSync.js` 存在。
- 复核修订追加：`grep -rn "jsonTextCost" tools/test-otp-protocol.mjs plugin/bandbox-helper/test/protocol.test.mjs` → `'a"b'`/`'中文'` 断言仅在 `tools/test-otp-protocol.mjs:82-83`。

> 未在真机验证：Android 与手环的 interconnect 端到端连通性（属 Phase 0/1.1 真机验证范围，本契约只冻结协议字段与逻辑）。

---

## I. 双向心跳增量（`bandbox-hb`，2026-12-11）

> 目的：把「SDK send 成功」升级为「手环应用真的回了包」，并让四项同步能确定完成情况。
> 手环端只新增应用级应答器（`src/utils/pushInbox.js`），不引入任何协议栈进启动路径；四套业务协议字段零改动。

### I.1 路由与消息

| app 字段 | v | 方向 | 处理位置 | 用途 |
|---|---|---|---|---|
| `bandbox-hb` | 1 | 双向 | 手环 `pushInbox` 应用级直接应答（不进 otp/qr/note 桶） | 双向心跳 / 同步前探活 |

| type | 方向 | 字段 | 说明 |
|---|---|---|---|
| `ping` / `hello` | 手机→手环 | `id` | 伴侣每 5 秒一轮；`id` 每轮唯一 |
| `pong` | 手环→手机 | `id`、`ts` | `id` 原样回传；`ts` = 手环本机毫秒 |

手环侧（`src/utils/pushInbox.js` 的 `handleHeartbeat()`）：`onRaw()` 最前按 `"bandbox-hb"` 字面量预筛，命中 `ping`/`hello` 立即 `interconnectUtil.send()` 回 `pong`；消息不进入 OTP/QR/便签缓冲桶。因为挂在 `app.onCreate` 的收件箱上，**任意页面（含首页）打开都能应答**；手环 App 未运行/被挂起时不应答——这正是伴侣判定「手环应用不可达」的依据。

### I.2 伴侣侧实现（`WearCompanionClient`）

- 每轮心跳用**同一个 `id`** 同时发 `bandbox-hb ping` + `bandbox-lyrics hello` + `bandbox-otp hello`；任意一方回同 id 的 `pong` 都算链路双向可用（后两条是旧手环包的页面级兼容；旧包只有歌词传输页/OTP 页会回 pong）。
- 收到 pong 记 RTT 与 `lastPongAt`；连续 `HEARTBEAT_SILENT_THRESHOLD = 3` 轮无 pong 降级 `HeartbeatState.SILENT`，**不触发重连**（手环应用没运行 ≠ 蓝牙断开）；只有发送侧连续失败才按原阈值重连。
- 手环页面发来的 `bandbox-lyrics` / `bandbox-otp` `ping` 由客户端统一回 `pong`，不依赖伴侣停在哪个功能页。
- `probeLink(timeoutMillis)`：同步前/超时后的即时探活，发一次 `bandbox-hb ping` 并同步等 pong，返回布尔值。

### I.3 同步完成判定（四项业务统一语义）

| 观察 | 结论 | UI 语义 |
|---|---|---|
| 收到对应协议的 `ack` / `qr_ack` / `note_ack` / `accounts` | **已确认** | 手环已保存 / 已同步 |
| 等待窗口内连接断开 | **失败** | 连接中断，数据未确认送达 |
| 窗口到期，`probeLink` 成功 | **未确认** | 手环应用在线，但未收到保存回执（页面可能未打开；可重试） |
| 窗口到期，`probeLink` 失败 | **失败** | 手环应用未响应，无法确认是否已保存 |
| 发送前 `probeLink` 失败 | **失败（不发）** | 手环应用未响应，打开手表 BandBox 后重试 |

- 等待窗口 `ACK_TIMEOUT_MS = 5000`，探活超时 `LINK_PROBE_TIMEOUT_MS = 2000`；分片 `progress` 会重置歌词的等待窗口。
- OTP `sync_delta` **只在收到 ack 时** `commitSuccess` 推进 baseline；未确认时保留 pending，下次同步重发（幂等）。`set_offset` 无 ack 不乐观改本地偏移。
- 手环端 `bandbox-hb` 应答器与伴侣同版本发布；旧手环包仍可被歌词/OTP 页面级 pong 兼容，二维码/便签的页面本身不回 pong，需升级手环包后才有应用级应答。

---

## J. 信息流协议（`bandbox-feed`：stock / fx，2026-12-15 冻结）

> 范围：本期只冻结**股指（stock）**与**汇率（fx）**双端协议；热搜 / 快递 / RSS 的 `type` 常量已预留（`TYPES.HOT_*` / `EXP_*` / `RSS_*`），本期不定义业务字段、不实现校验。
> 真源：`src/utils/feedProtocol.js`（纯函数，零 `@system.*`）；伴侣对齐：`android-companion/app/src/main/java/com/lkjhg/bandbox/feature/feeds/FeedProtocol.kt`；共享向量：`android-companion/app/src/test/resources/feeds/*.json`（Node 与 Kotlin 读同一批文件）。
> 与既有四套业务协议的关系：`bandbox-feed` 是**独立 app 通道**，不改变 `bandbox-lyrics/otp/qr/note/clip` 的字段；仍受第 0 节铁律 3/4/6/7 约束（UTF-8 JSON、唯一消息文本、`v=1`、按 `app` 分流）。
> 本工作包只落协议模块与单测：`src/app.ux` 启动路径零改动，`pushInbox` 的 feed 字面量/桶、`FeedHub`、页面接线属于后续 WP2/WP3，不在本次改动内。

### J.1 常量（两端逐字一致）

| 常量 | 值 | 说明 |
|---|---|---|
| `APP_ID` | `bandbox-feed` | 通道 app 字段 |
| `VERSION` | `1` | 恒为 1 |
| `TARGET_PKG` | `com.lkjhg.bandbox` | 手环快应用包名 |
| `MAX_FRAME_BYTES` | `8192` | 单帧 UTF-8 上限（严于第 0 节 12KB；**不分片、无 crc**） |
| `REQUEST_TIMEOUT_MS` | `8000` | 手环等待 `*_res` 的上限 |
| `MAX_MSG_CHARS` | `40` | 失败 `msg` 上限（UTF-16 代码单元） |
| `MAX_ID_CHARS` | `64` | id 上限 |
| `MAX_STOCK_ITEMS` | `12` | 股指最多 12 条 |
| `MAX_FX_ITEMS` | `12` | 汇率最多 12 条 |
| `MAX_STOCK_NAME` | `12` | 股指名称截断（UTF-16 单元） |
| `MAX_FX_NAME` | `12` | 币种中文名截断 |
| `MAX_STOCK_CODE_CHARS` | `32` | 股指代码上限 |
| `MAX_SRC_CHARS` | `24` | `src` 上限 |
| `MAX_NUMBER_CHARS` | `24` | `price/rate/inv` 数字字符串上限 |
| `DEFAULT_STOCK_GROUP` | `cn` | 分组缺省 |
| `DEFAULT_FX_BASE` | `CNY` | 基准币缺省 |
| `WAITING_TEXT` | `刷新中，请确保手机端在线...` | 等待态固定文案（股指屏最上方 / 汇率屏最下方） |
| `STOCK_GROUPS` | `["cn","hk","us","custom"]` | 股指分组枚举 |
| `TZ_LIST` | `["CN","HK","US"]` | 行情时区枚举 |
| `FX_UNITS` | `[1,100,1000]` | 汇率显示单位枚举 |

> `Phase-3.1.md` 早期的 `group = global` 已按详细计划 §3.2 拆为 `hk` / `us`；`global` 是非法值（`bad-request`）。

### J.2 信封、id 与单帧上限

公共信封（键序固定，便于对账）：

```json
{ "app": "bandbox-feed", "v": 1, "type": "<type>", "id": "<唯一 id>", ...业务字段 }
```

- `app` 恒 `bandbox-feed`，`v` 恒 `1`。非本 app → `bad-app`；`v != 1` → `version`；`type` 非 string → `bad-type`。
- `id`：非空字符串，≤ 64 单元；每条消息都必须有。手环请求用 `fd-<base36 时间戳>-<4 位随机>`；手机推送用 `fd-push-<base36 时间戳>-<4 位随机>`；应答回填请求的同一个 `id`（不得另造）。**每次新请求/新推送都必须换新 id**；同一逻辑应答重发保持原 id（接收端幂等）。
- **消息文本必须唯一**：手环 interconnect 有 80ms 同文本去重（第 0 节铁律 4）。连续两次刷新、连续两次推送都必须换新 id。
- **单帧上限 8192 UTF-8 字节**。手机发送前必须裁剪（J.9）；手环收到超限帧直接丢弃并记日志，不回错误。
- **未知 `type` 静默**：`parse` 仍返回成功（`isKnownType=false`、`typeKind=''`），两端忽略并记诊断日志，不回任何错误帧。
- 未知业务 `reason` 一律归一化为 `internal`（前向兼容），保留可选 `msg`。

### J.3 消息全表（本期实现 stock / fx）

| type | 方向 | 业务字段 | 参考体积 |
|---|---|---|---|
| `stock_req` | 手环→手机 | `group`、`force` | 120 B |
| `stock_res` | 手机→手环 | `ok, group, src, tz, quoteAt, fetchedAt, cached, items[{code,name,price,pct,buy?,shares?,change?}]` | 1.6 KB |
| `stock_push` | 手机→手环 | 同 `stock_res`（`type` 不同） | 1.6 KB |
| `fx_req` | 手环→手机 | `base`、`force` | 100 B |
| `fx_res` | 手机→手环 | `ok, base, src, date, fetchedAt, cached, items[{code,name,rate,inv,u}]` | 1 KB |
| `fx_push` | 手机→手环 | 同 `fx_res`（`type` 不同） | 1 KB |

预留但本期不实现：`hot_req/res/push`、`exp_list_req/res/push`、`exp_detail_req/res`、`rss_feeds_req/res/push`、`rss_list_req/res`、`rss_body_req/res`、`rss_read`、`hot_open`、`rss_open`（常量见 `TYPES`）。

### J.4 股指字段与校验

**`stock_req`**

| 字段 | 类型 | 约束 |
|---|---|---|
| `id` | string | 必填；`fd-...`；≤64 |
| `group` | string | 必填（缺省 `cn`）；`cn`/`hk`/`us`/`custom`（大小写不敏感，归一化小写）；其他值 → `bad-request` |
| `force` | int | `0` 或 `1`；缺省 `0`；`true/false` 解析为 `1/0`；其他 → `bad-request` |

**`stock_res` / `stock_push`**（字段顺序即线格式）

| 字段 | 类型 | 约束 / 语义 |
|---|---|---|
| `id` | string | 必填；`stock_res` 必须等于请求 id；`stock_push` 为独立 `fd-push-...` |
| `ok` | bool | 必填。`true` = 有可用数据；`false` = 无可用数据 |
| `group` | string | `ok=true` 必填且合法；`ok=false` 可缺省（归一化 `cn`） |
| `src` | string | `ok=true` 必填，1–24 单元；已知值 `tencent` / `eastmoney` / `sina`（不做枚举强校验，便于换源） |
| `tz` | string | `ok=true` 必填；`CN` / `HK` / `US`；其他 → `bad-request` |
| `quoteAt` | string | `ok=true` 必填；`MM-DD HH:mm`；取该组**最旧**一条行情时间（保守显示） |
| `fetchedAt` | string | `ok=true` 必填；`MM-DD HH:mm`；手机取数时间（北京时间）；`cached=true` 时保留最后一次成功值 |
| `cached` | bool | 缺省 `false`；只有严格 `true` 才算缓存命中 |
| `items` | array | `ok=true` 时 1–12 条；`ok=false` 时忽略（归一化为空） |
| `reason` | string | `ok=false` 时带；枚举见 J.6；未知值归一化 `internal` |
| `msg` | string | `ok=false` 时可选；UTF-16 ≤40 单元（超长截断，不切开代理对） |

`items[]`（最多 12 条，按数组顺序取前 12 条有效条目）：

| 字段 | 类型 | 约束 |
|---|---|---|
| `code` | string | 非空，≤32 单元；**保留源大小写**（`usDJI` 不可转小写） |
| `name` | string | 非空；超过 12 单元截断 |
| `price` | string | 数字字符串（可选符号 + 至多一个小数点，至少一位数字），≤24 单元；保留源精度（A 股 2 位、港股 3 位、美股 2 位） |
| `pct` | string | 涨跌幅，**带符号、不带 `%`**；归一化为两位小数：正 `+0.82`、负 `-1.03`、平 `0.00`；原值带 `%` 会被去掉后重新格式化 |
| `buy` | string | **可选**（2026-12-17 增量）；买入价，正数数字字符串（同 `price` 规则，≤24 单元，保留源精度）；缺省/非法归一化为空串且**不丢弃条目**；空串不输出该字段（未设置买入价的帧与旧版逐字节一致）。仅自选组由手机端在添加/编辑时设置，内置指数无买入价 |
| `shares` | string | **可选**（2026-12-18 增量）；已买入股数，正数数字字符串（同 `buy` 规则，≤24 单元，保留源精度）；缺省/非法归一化为空串且**不丢弃条目**；空串不输出该字段。仅自选组由手机端在添加/编辑时设置，内置指数无持仓股数 |
| `change` | string | **可选**（2026-12-26 增量）；今日涨跌额，来自行情源（腾讯 `fields[31]` / 东财 `f4`），数字字符串（允许正负与 0，≤24 单元，保留源精度）；缺省/非法归一化为空串且**不丢弃条目**；空串不输出该字段 |

- 涨跌方向由手环按 `pct` 正负推导（`pctSign`：1/-1/0），**不单独传 `up`**。
- `buy` 与 `shares` 用于手环列表右上角「买入价」展示及股票详情页持仓/总额/盈亏计算，`change` 与 `shares` 用于计算详情页「今日盈亏」（未设置或缺失时显示 `--`），不参与行情涨跌方向；旧手环忽略未知 field，旧手机不传时手环按未设置显示。
- 无效条目（缺 code/name/price/pct、数字非法、代码超长）**整条丢弃**；剩余有效条目不足 1 条时，响应归一化为 `ok=false`、`reason='source-error'`、`msg='暂无行情数据'`。
- 名称/代码/数字均为 UTF-16 代码单元计数；字节上限另按 UTF-8 计。

### J.5 汇率字段与校验

**`fx_req`**

| 字段 | 类型 | 约束 |
|---|---|---|
| `id` | string | 必填；`fd-...`；≤64 |
| `base` | string | 缺省 `CNY`；ISO 4217 三字母（大小写不敏感，归一化大写）；非法 → `bad-request` |
| `force` | int | 同 `stock_req` |

**`fx_res` / `fx_push`**（字段顺序即线格式）

| 字段 | 类型 | 约束 / 语义 |
|---|---|---|
| `id` | string | 必填；`fx_res` 等于请求 id；`fx_push` 为独立 `fd-push-...` |
| `ok` | bool | 必填 |
| `base` | string | `ok=true` 必填且合法；`ok=false` 可缺省（归一化 `CNY`） |
| `src` | string | `ok=true` 必填，1–24 单元；已知值 `frankfurter` / `frankfurter-cfets` / `frankfurter-ecb` / `er-api` |
| `date` | string | `ok=true` 必填；`YYYY-MM-DD`，真实日历日（周日取数得到周日的起息日，属正常）；不是观测日，界面按「汇率日」显示；**不参与 stale 判定**（UTC 0 点翻篇，勿与本地日期直接比较） |
| `fetchedAt` | string | `ok=true` 必填；`MM-DD HH:mm`；手机取数时间；`cached=true` 时保留最后一次成功值 |
| `cached` | bool | 缺省 `false`；只有严格 `true` 才算缓存命中 |
| `items` | array | `ok=true` 时 1–12 条；`ok=false` 时忽略（归一化为空） |
| `reason` / `msg` | string | 同股指 |

`items[]`（最多 12 条）：

| 字段 | 类型 | 约束 |
|---|---|---|
| `code` | string | 三字母 ISO 代码（大小写不敏感，归一化大写）；非三字母 → 丢弃 |
| `name` | string | 非空；超过 12 单元截断；未知币种显示代码本身由手机决定，手环不内置币种表 |
| `rate` | string | `1 base = X quote` 的数字字符串，>0，≤24 单元；保留源精度 |
| `inv` | string | `1 quote = Y base` 的数字字符串，>0，≤24 单元；手机用 BigDecimal 算，手环只读 |
| `u` | int | 显示单位，∈ `{1,100,1000}`；**由 `inv` 唯一派生**，手环校验时会重算并覆盖收到的 `u` |

`u` 派生规则（`fxDisplayUnit(inv)`）：

- `inv ≥ 1` → `u = 1`
- `0.01 ≤ inv < 1` → `u = 100`
- `inv < 0.01` → `u = 1000`

显示值 `v = inv × u`（`formatFxValue`）：`v ≥ 100` 保留 2 位小数，否则保留 4 位小数（四舍五入）。例：`JPY inv=0.041370, u=100 → 4.1370`；`USD inv=6.6747, u=1 → 6.6747`；`KRW inv=0.005039, u=1000 → 5.0390`。

- `fx_req.base` 是手环**期望**的基准币；`fx_res.base` 是手机**实际使用**的基准币，可不同于请求值，手环必须以应答的 `base` 更新显示与换算。手机伴侣「信息流」页内配置基准币后如何选择请求/推送口径，属伴侣 `FeedHub`/页面实现（不在本协议字段内）。
- 无效条目（币种非三字母、rate/inv 非正数、name 空）整条丢弃；不足 1 条时归一化为 `ok=false`、`reason='source-error'`、`msg='暂无汇率数据'`。

### J.6 `reason` 枚举与手环文案（与详细计划 §3.2 逐字一致）

| reason | 手环文案 |
|---|---|
| `bad-request` | 请求参数有误 |
| `unknown-platform` | 暂不支持该平台 |
| `source-blocked` | 该数据源暂不可用 |
| `source-timeout` | 数据源响应超时 |
| `source-error` | 数据源返回异常 |
| `rate-limited` | 请求太频繁，请稍后再试 |
| `no-key` | 手机端未配置快递 Key |
| `key-invalid` | 快递 Key 无效 |
| `quota-exhausted` | 快递查询额度已用完 |
| `not-found` | 没有找到对应内容 |
| `phone-offline` | 手机当前无网络 |
| `too-large` | 数据过大，已截断 |
| `internal` | 手机端内部错误 |

- 业务失败必须带 `reason`（JSON string）；未知值归一化为 `internal`（前向兼容），缺失或非 string → 帧级 `bad-request`。可选 `msg` 是补充说明（≤40 字），手环展示时 `msg` 优先、否则用上表文案（`reasonText`）。
- 解析层原因（`bad-json` / `bad-app` / `version` / `bad-type` / `missing-id`）不属于业务 reason，不写入 `res.reason`。

### J.7 `ok` / `cached` / stale / waiting（本轮冻结行为）

#### J.7.1 三种响应语义

| 响应 | 含义 | 手环 stale | 界面 |
|---|---|---|---|
| `ok=true, cached=false` | 本次成功拉取到最新数据 | 否 | 正常显示数据，不显示红色「最后更新」 |
| `ok=true, cached=true` | 可用但非最新（TTL 命中、`force` 冷却命中、上游失败回退上次缓存等）；`src`/`fetchedAt` 保留最后一次成功值 | 是 | 显示数据；股指屏**最上方**、汇率屏**最下方**红字「最后更新 hh:mm」 |
| `ok=false` | 无可用数据（无缓存或缓存不可用）；带 `reason` 与可选 `msg` | 是 | 保留本地缓存（如有）并标 stale；缓存为空显示空态；显示 reason/msg |

- 手环 stale 判据（纯函数，汇率与股指同口径）：
  - `isStockStale(res, requestFailed?)` = `requestFailed || !res || res.ok !== true || res.cached === true`
  - `isFxStale(res, today?, requestFailed?)` = 同式（`requestFailed || !res || res.ok !== true || res.cached === true`）；`today` 仅为兼容既有调用点保留，**不参与判定**
- `requestFailed=true` 覆盖「请求发送失败 / 8 秒超时后改用本地缓存」：即使上一次响应是 fresh，也按 stale 显示。
- 红字时间取最后一次成功帧的 `fetchedAt` 的 `HH:mm`（`updatedHm` 返回 `fetchedAt.substring(6,11)`）；没有合法 `fetchedAt` 时不显示该行。**不用手环本机时钟冒充数据时间**。
- 汇率 `date` **不参与 stale**：Frankfurter 的 `date` 是日历起息日、在 UTC 0 点翻篇；与手环本地日期直接比较会在北京时间 00:00–08:00 把刚拉到的 `cached=false` 新鲜帧误判为 stale 并常驻红字。非最新口径只认 `cached=true`、`ok=false`、请求失败/超时（详细计划 §3.3/§5）。
- `ok=false` 时手环**不得清空**本地缓存；只更新 reason/msg 与 stale 标志。

#### J.7.2 页面打开即请求（`force=1`）

- 股指页 `pages/stock` 打开（onShow/首次进页）**立即**发送 `stock_req`，`force=1`；汇率页 `pages/exchange` 打开立即发送 `fx_req`，`force=1`。
- 手动「刷新」同样 `force=1`。本期页面不使用 `force=0`；`force=0` 仅保留给后续可选的低优先级预取。
  > 该行为覆盖详细计划 §3.1 的「进页 `force: 0`」。

#### J.7.3 waiting 状态

- 发出请求后页面进入 waiting，直到**同 id 的 `*_res` 到达**或 `REQUEST_TIMEOUT_MS=8000` 到期；每页同一时刻只有一个在途请求，重复点击不叠加。
- 股指页 waiting 文案显示在**屏幕最上方**；汇率页显示在**屏幕最下方**；文案固定 `WAITING_TEXT = "刷新中，请确保手机端在线..."`。
- waiting 期间仍先渲染本地缓存（缓存优先），不白屏；超时后保留缓存 + stale 红字，并把 reason 归入「手机未响应」提示。
- waiting 是手环本地状态，协议不新增 waiting 消息；`*_push` 不作为在途请求的完成信号（等待仍由同 id `*_res` 或超时结束）。

#### J.7.4 手机端「信息流」页顶部提示

- 手机伴侣「信息流」页**最顶部**固定红字提示（UI 层，非线格式）：
  `使用时，请确保手机App开启后台保活能力，以确保手环可收到最新数据。`
- 契约记录该文案与位置，避免双端文案漂移；协议模块不发送该提示。

### J.8 手机主动推送（`stock_push` / `fx_push`）

- 推送帧与应答帧**同构**，只把 `type` 换成 `stock_push` / `fx_push`；字段、校验、归一化、8192 上限完全同 J.4/J.5。
- 推送**不需要 id 配对**：手环不要求它与任何在途请求同 id，也不把它当应答；但仍**必须带唯一 id**（手机自动生成 `fd-push-<base36>-<4>`），否则 80ms 同文本去重会误丢连续推送。
- 手环收到 push：先做超限检查（>8192 丢弃），再按响应校验；通过后**更新本地缓存**（`feedStock` / `feedFx` 的对应组）并在页面可见时刷新列表与时间标签；页面不可见时只落缓存，下次进页按缓存优先显示。
- 推送可在手环未打开页面的任意时刻到达（后续 WP2 由 `pushInbox` 的 `feed` 桶缓冲，进入股票/汇率页时认领回放）；推送不改变「进页必发 `force=1` 请求」的规则。
- 手机「同步到手环」按钮发送对应 `*_push`；上行（手环→手机）不可用时，推送是兜底数据来源。

### J.9 归一化、校验与裁剪规则

**解码返回约定（两端等价）**

- JS：`validateStockRes(raw)` / `validateFxRes(raw)` 返回 `{ ok:true, res }` 或 `{ ok:false, reason }`；`ok` 只表示**帧可解析**，业务成功看 `res.ok`。
- Kotlin：`StockResCheck(ok, reason, res)` / `FxResCheck(...)`，语义相同（`check.ok` = 帧合法，`check.res.ok` = 业务成功）。
- 帧级失败（丢弃并记日志，不回错误）：`bad-json`（非 JSON）、`bad-app`、`version`、`bad-type`、`missing-id`、`bad-request`（字段非法 / `ok` 非布尔 / `ok=true` 缺必填字段）。
- 业务失败（帧合法）：`res.ok=false`，`reason` 归一化到 J.6 枚举，`msg` 截到 40 单元。
- 文本字段必须是 JSON string（数字型 `price/rate/pct/inv` 一律判无效并丢弃该条目）；时间/日期严格校验：`MM-DD HH:mm` 的月 1–12、日按日历（2 月允许 29）、时 0–23、分 0–59；`YYYY-MM-DD` 按真实年份与闰年。

**裁剪顺序（`trimToLimit(raw, max=8192)`）**

1. 输入必须是 JSON 对象；否则 `bad-json`。
2. 超限时先**从 `items` 尾部逐条删除**，直到 ≤8192（`dropped` 计数）。
3. 仍超限：把 `msg` 先夹到 40 单元，再逐单元缩短（不切开代理对），直到 ≤8192 或为空（空则删字段）。
4. 仍超限：把 `src` 截到 24 单元。
5. 仍超限 → `{ ok:false, reason:'too-large' }`（构造器返回 null，不得发送）。
6. 未超限时原样返回输入字符串（不重排 JSON）。

- 构造器（`stockResMessage` / `stockPushMessage` / `fxResMessage` / `fxPushMessage`）先按 J.4/J.5 归一化并限条数，再自动调用 `trimToLimit`；`stock_res`/`fx_res` 缺 id 返回 `null`，`ok=true` 但无有效条目返回 `null`。
- 手环收帧：`withinLimit(raw)` 为 false 直接丢弃（不解析、不回错误）；再 `parse` → 按 `type` 分流；未知 type 静默。

### J.10 示例（与 `android-companion/app/src/test/resources/feeds/*.json` 逐字一致）

手环 → 手机：

```json
{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-mk-1a2b","group":"cn","force":1}
{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-fx-4d5e","base":"CNY","force":1}
```

手机 → 手环（fresh / cached / ok=false / push）：

```json
{"app":"bandbox-feed","v":1,"type":"stock_res","id":"fd-mk-1a2b","ok":true,"group":"cn","src":"tencent","tz":"CN","quoteAt":"12-11 16:14","fetchedAt":"12-13 20:05","cached":false,"items":[{"code":"sh000001","name":"上证指数","price":"3629.10","pct":"-0.65"},{"code":"sz399001","name":"深证成指","price":"10684.36","pct":"-1.03"},{"code":"sz399006","name":"创业板指","price":"2316.96","pct":"+0.42"}]}
{"app":"bandbox-feed","v":1,"type":"stock_res","id":"fd-mk-2b3c","ok":true,"group":"hk","src":"tencent","tz":"HK","quoteAt":"12-11 18:31","fetchedAt":"12-13 19:35","cached":true,"items":[{"code":"hkHSI","name":"恒生指数","price":"22227.410","pct":"-0.88"},{"code":"hkHSTECH","name":"恒生科技","price":"3560.250","pct":"+0.31"}]}
{"app":"bandbox-feed","v":1,"type":"stock_res","id":"fd-mk-3c4d","ok":false,"group":"us","reason":"source-timeout","msg":"行情源超时，已回退缓存","cached":false}
{"app":"bandbox-feed","v":1,"type":"stock_push","id":"fd-push-m1x2k3-9x2k","ok":true,"group":"us","src":"eastmoney","tz":"US","quoteAt":"12-11 16:40","fetchedAt":"12-13 21:10","cached":false,"items":[{"code":"usDJI","name":"道琼斯","price":"48993.88","pct":"-0.31"},{"code":"usIXIC","name":"纳斯达克","price":"23587.96","pct":"+1.09"}]}
{"app":"bandbox-feed","v":1,"type":"stock_res","id":"fd-mk-4d5e","ok":true,"group":"custom","src":"tencent","tz":"CN","quoteAt":"12-11 16:14","fetchedAt":"12-13 20:05","cached":false,"items":[{"code":"sh600519","name":"贵州茅台","price":"1500.00","pct":"+1.25","buy":"1450.00","shares":"100","change":"18.52"},{"code":"hk00700","name":"腾讯控股","price":"400.000","pct":"-0.50"}]}
{"app":"bandbox-feed","v":1,"type":"fx_res","id":"fd-fx-4d5e","ok":true,"base":"CNY","src":"frankfurter","date":"2026-12-13","fetchedAt":"12-13 20:05","cached":false,"items":[{"code":"USD","name":"美元","rate":"0.14982","inv":"6.6747","u":1},{"code":"JPY","name":"日元","rate":"24.172","inv":"0.041370","u":100},{"code":"KRW","name":"韩元","rate":"198.44","inv":"0.005039","u":1000}]}
{"app":"bandbox-feed","v":1,"type":"fx_res","id":"fd-fx-5e6f","ok":true,"base":"CNY","src":"frankfurter","date":"2026-12-12","fetchedAt":"12-12 20:05","cached":true,"items":[{"code":"USD","name":"美元","rate":"0.14982","inv":"6.6747","u":1}]}
{"app":"bandbox-feed","v":1,"type":"fx_res","id":"fd-fx-6f70","ok":false,"base":"CNY","reason":"phone-offline","msg":"手机当前无网络","cached":false}
{"app":"bandbox-feed","v":1,"type":"fx_push","id":"fd-push-m1x2k9-c3d1","ok":true,"base":"CNY","src":"frankfurter-cfets","date":"2026-12-13","fetchedAt":"12-13 21:10","cached":false,"items":[{"code":"USD","name":"美元","rate":"0.14906","inv":"6.7087","u":1}]}
```

### J.11 代码与测试入口

| 文件 | 职责 |
|---|---|
| `src/utils/feedProtocol.js` | 手环端纯函数：常量、信封、请求/应答/推送构造、校验/归一化、`pct`/时间/日期/`fx` 格式化、`isStockStale`/`isFxStale`、`trimToLimit`、reason 文案 |
| `android-companion/.../feature/feeds/FeedProtocol.kt` | 伴侣端同常量/同字段/同错误语义；Gson `disableHtmlEscaping`、`LinkedHashMap` 键序、请求解析、应答/推送构造、裁剪与基础校验 |
| `android-companion/app/src/test/resources/feeds/*.json` | 双端共享 fixtures（合成/脱敏） |
| `tools/test-feed-protocol.mjs` | Node 单测 + 读 Kotlin 源做常量一致性断言 |
| `android-companion/.../feature/feeds/FeedProtocolTest.kt` | Kotlin 单测（JVM，不依赖 android.*） |

### J.12 校验记录（2026-12-15 本会话实际执行）

- `node tools/test-feed-protocol.mjs` → `25 passed, 0 failed`（含常量对账、正常/cached/ok=false/push、超限裁剪、FX inv/u、stock pct 符号、未知 type 静默、零 `@system`/禁用 ES 方法扫描）。
- `./android-companion/gradlew -p android-companion testDebugUnitTest --tests com.lkjhg.bandbox.feature.feeds.FeedProtocolTest` → `BUILD SUCCESSFUL`；`android-companion/app/build/test-results/testDebugUnitTest/TEST-com.lkjhg.bandbox.feature.feeds.FeedProtocolTest.xml` 记录 `tests="21" failures="0" errors="0" skipped="0"`。
- 2026-12-16 复核修复：移除汇率 `date ≠ 本地当天` 的附加 stale 规则（`date` 仅作「汇率日」展示，Frankfurter 在 UTC 0 点翻篇）；`isFxStale` 与 `isStockStale` 同口径，`today` 参数保留但不参与判定。复跑 `node tools/test-feed-protocol.mjs` → 25 passed, 0 failed；`node tools/test-feed-bridge.mjs` → 14 passed, 0 failed；Kotlin `FeedProtocolTest` → `tests="21" failures="0" errors="0"`。
- 未做真机/蓝牙链路验证（本契约只冻结字段与编解码逻辑；上行可用性、8KB 帧耗时属 WP0/WP2 真机范围）。
- 2026-12-17 增量：`items[]` 新增可选 `buy`（自选股买入价，仅非空时输出）；双端协议/测试/共享 fixture（`stock_res_custom.json`）同步更新，JS 单测 26/17/14 通过，Kotlin feeds 单测 88 项通过。
- 2026-12-18 增量：`items[]` 新增可选 `shares`（自选股已买入股数，仅非空时输出），供手环股票详情页计算买入时总额、当前总额与盈亏状态；双端协议/伴侣端设置与界面/手环详情页与共享 fixture 同步更新。
- 2026-12-26 增量：`items[]` 新增可选 `change`（行情源今日涨跌额，允许正负与 0，仅非空时输出），供手环股票详情页精确计算「今日盈亏」（`change × shares`）；双端协议/缓存/解析/仓库/详情页与共享 fixture 同步更新。
