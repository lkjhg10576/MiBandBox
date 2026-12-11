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
