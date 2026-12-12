/**
 * LRC 歌词解析：纯函数，无平台依赖，可在 Node 下直接单测。
 *
 * 注意：AstroBox 的 JS 插件跑在 QuickJS 上，**没有 TextDecoder**，
 * 所以这里用纯 JS 解码 UTF-8，并用生成的映射表兜底 GBK/GB18030。
 */

import { GBK_TABLE } from './gbk-table.js'

/** 元数据标签（整行形如 [ti:xxx]），解析后丢弃。 */
const META_RE = /^\[(ti|ar|al|by|offset|length|re|ve|au|by|tool|encoding):(.*)\]$/i

/** 时间标签本体：[mm:ss.xx] / [mm:ss.xxx] / [mm:ss] */
const TIME_TAG_SRC = '\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?\\]'

/** 行首连续的行时间标签（允许多个标签之间有空白） */
const LEAD_TIME_RE = new RegExp('^(?:' + TIME_TAG_SRC + '[ \\t]*)+')

/** 行内时间标签：常规逐字歌词的 [mm:ss.xx] */
const INLINE_TIME_RE = new RegExp(TIME_TAG_SRC, 'g')

/** 增强 LRC 的逐字标签 <mm:ss.xx> */
const WORD_RE = /<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>/g

/** 任意行内时间标签（[time] 或 <time>） */
const ANY_INLINE_RE = /\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\]|<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>/g

/** 歌词格式的判定优先级：增强逐字 > 逐字 > 逐行 > 纯文本。 */
const FORMAT_RANK = { plain: 0, line: 1, word: 2, enhanced: 3 }

/** 相邻双语行的最大时间差（毫秒） */
const PAIR_TOLERANCE_MS = 300

/**
 * 解析单个时间标签为毫秒：[mm:ss] / [mm:ss.xx] / [mm:ss.xxx] / <...>。
 * 非法格式返回 -1。
 */
export function parseTimeTagMs(tag) {
  const m = /^[\[<](\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?[\]>]$/.exec(String(tag || ''))
  if (!m) return -1
  const min = parseInt(m[1], 10)
  const sec = parseInt(m[2], 10)
  const frac = m[3] || ''
  let ms = 0
  if (frac.length === 1) ms = parseInt(frac, 10) * 100
  else if (frac.length === 2) ms = parseInt(frac, 10) * 10
  else if (frac.length === 3) ms = parseInt(frac, 10)
  return min * 60000 + sec * 1000 + ms
}

/** 按 Unicode 码点拆分成字符数组（与 Kotlin 码点口径一致）。 */
function splitCodePoints(str) {
  return Array.from(String(str == null ? '' : str))
}

/**
 * 从行内余串提取逐词切片 `[{ t, text }]`，保证所有 text 拼接后与 `content`（已 trim）逐字符一致。
 * 保留末尾空 text 的时间戳作为上一词的结束时刻哨兵。
 */
function extractInlineWords(rest, defaultStart) {
  ANY_INLINE_RE.lastIndex = 0
  const matches = []
  let m
  while ((m = ANY_INLINE_RE.exec(rest)) !== null) {
    matches.push({ index: m.index, end: m.index + m[0].length, t: parseTimeTagMs(m[0]) })
  }
  if (!matches.length) return []

  const tokens = []
  const prefix = rest.slice(0, matches[0].index)
  const trimmedPrefix = prefix.replace(/^\s+/, '')
  let leadingDone = false
  if (trimmedPrefix.length > 0) {
    const t0 = defaultStart >= 0 ? defaultStart : matches[0].t
    tokens.push({ t: t0, text: trimmedPrefix })
    leadingDone = true
  }

  for (let i = 0; i < matches.length; i++) {
    const segEnd = i + 1 < matches.length ? matches[i + 1].index : rest.length
    let segText = rest.slice(matches[i].end, segEnd)
    if (!leadingDone) {
      segText = segText.replace(/^\s+/, '')
      if (segText.length > 0) leadingDone = true
    }
    tokens.push({ t: matches[i].t, text: segText })
  }

  for (let j = tokens.length - 1; j >= 0; j--) {
    if (tokens[j].text === '') continue
    tokens[j].text = tokens[j].text.replace(/\s+$/, '')
    if (tokens[j].text.length > 0) break
  }

  return tokens
}

/**
 * 语种判定：文本是否以中文为主。
 * - 含日文假名（U+3040–U+30FF）或韩文谚文（U+AC00–U+D7AF）→ 非中文（避免日文汉字误判）
 * - 否则统计 CJK 表意文字占「字母数字 + CJK」≥ 50% → 中文；全标点无字母数字/CJK → false
 */
export function isChinese(text) {
  const s = String(text == null ? '' : text)
  let cjk = 0
  let nonCjkAlnum = 0
  for (let i = 0; i < s.length; ) {
    const cp = s.codePointAt(i)
    i += cp > 0xffff ? 2 : 1
    if (cp >= 0x3040 && cp <= 0x30ff) return false
    if (cp >= 0xac00 && cp <= 0xd7af) return false
    if ((cp >= 0x4e00 && cp <= 0x9fff) || (cp >= 0x3400 && cp <= 0x4dbf)) {
      cjk++
    } else if (
      (cp >= 0x30 && cp <= 0x39) ||
      (cp >= 0x41 && cp <= 0x5a) ||
      (cp >= 0x61 && cp <= 0x7a) ||
      (cp >= 0x00c0 && cp <= 0x024f) ||
      (cp >= 0x0400 && cp <= 0x04ff) ||
      (cp >= 0xff10 && cp <= 0xff19) ||
      (cp >= 0xff21 && cp <= 0xff3a) ||
      (cp >= 0xff41 && cp <= 0xff5a)
    ) {
      nonCjkAlnum++
    }
  }
  const total = cjk + nonCjkAlnum
  if (total === 0) return false
  return cjk * 2 >= total
}

/**
 * 识别双语歌词的原文-翻译配对：`[[mainIdx, subIdx], ...]`。
 * 规则：相邻两行均有有效时间戳（>= 0）、时间差 <= 300ms、且一行非中文、一行中文；
 * main 恒为非中文那行（原文/翻译谁在前都认）。配对后跳过下一行防止重复配对。
 *
 * @param {string[]} lines
 * @param {number[]} lt
 * @returns {Array<[number, number]>}
 */
export function buildPairs(lines, lt) {
  const pairs = []
  if (!Array.isArray(lines) || !Array.isArray(lt) || lines.length !== lt.length) return pairs
  let i = 0
  while (i + 1 < lines.length) {
    const t0 = lt[i]
    const t1 = lt[i + 1]
    if (t0 >= 0 && t1 >= 0 && Math.abs(t1 - t0) <= PAIR_TOLERANCE_MS) {
      const c0 = isChinese(lines[i])
      const c1 = isChinese(lines[i + 1])
      if (c0 !== c1) {
        pairs.push(c0 ? [i + 1, i] : [i, i + 1])
        i += 2
        continue
      }
    }
    i += 1
  }
  return pairs
}

/**
 * 为每行歌词构建逐字毫秒时间戳 `number[][]`（长度与每行 Unicode 码点数一致）。
 * - 无时间戳行（t < 0）：该行每个字给 -1
 * - 有逐词标签：词内按码点数均分到下一词起点
 * - 只有行级：按 `[lt[i], nextNonPartnerT)` 均分；末行给 `max(2000, 字数 * 400)`
 *
 * @param {string[]} lines
 * @param {Array<{t: number, words?: Array<{t: number, text: string}>}>} timing
 * @returns {number[][]}
 */
export function buildCharTiming(lines, timing) {
  if (!Array.isArray(lines) || !Array.isArray(timing) || lines.length !== timing.length) return []
  const lt = timing.map((x) => (x && typeof x.t === 'number' ? x.t : -1))
  const pairs = buildPairs(lines, lt)
  const partnerOf = Object.create(null)
  for (let i = 0; i < pairs.length; i++) {
    const a = pairs[i][0]
    const b = pairs[i][1]
    partnerOf[a] = b
    partnerOf[b] = a
  }

  let isMonotonic = true
  let prevPos = -1
  const sortedTimes = []
  for (let i = 0; i < lt.length; i++) {
    if (lt[i] >= 0) {
      if (lt[i] < prevPos) isMonotonic = false
      prevPos = lt[i]
      sortedTimes.push(lt[i])
    }
  }
  sortedTimes.sort((a, b) => a - b)

  function findLineEnd(idx, startT, charCount) {
    // 优先在文件顺序中往后找第一个非配对搭档且时间严格更大的行
    let candidate = -1
    for (let j = idx + 1; j < lt.length; j++) {
      if (partnerOf[idx] === j) continue
      if (lt[j] > startT) {
        candidate = lt[j]
        break
      }
    }
    // 仅在时间戳非单调（例如多时间戳展开行 [00:01][00:20]）时，按全局排序时刻兜底
    if (!isMonotonic) {
      for (let k = 0; k < sortedTimes.length; k++) {
        if (sortedTimes[k] > startT) {
          if (candidate < 0 || sortedTimes[k] < candidate) {
            const pIdx = partnerOf[idx]
            if (pIdx !== undefined && sortedTimes[k] === lt[pIdx]) continue
            candidate = sortedTimes[k]
          }
          break
        }
      }
    }
    if (candidate > startT) return candidate
    return startT + Math.max(2000, charCount * 400)
  }

  const out = []
  for (let i = 0; i < lines.length; i++) {
    const cps = splitCodePoints(lines[i])
    const n = cps.length
    const tInfo = timing[i] || { t: -1, words: [] }
    const lineT = typeof tInfo.t === 'number' ? tInfo.t : -1

    if (n === 0) {
      out.push([])
      continue
    }
    if (lineT < 0) {
      out.push(new Array(n).fill(-1))
      continue
    }

    const lineEnd = findLineEnd(i, lineT, n)
    const words = Array.isArray(tInfo.words) ? tInfo.words : []

    if (words.length > 0) {
      const chars = []
      for (let w = 0; w < words.length; w++) {
        const wCps = splitCodePoints(words[w].text)
        const m = wCps.length
        if (m === 0) continue
        const wStart = words[w].t >= 0 ? words[w].t : lineT
        let wEnd
        if (w + 1 < words.length && words[w + 1].t >= 0) {
          wEnd = words[w + 1].t
        } else {
          wEnd = lineEnd > wStart ? lineEnd : wStart + Math.max(2000, m * 400)
        }
        const span = Math.max(0, wEnd - wStart)
        for (let k = 0; k < m; k++) {
          chars.push(wStart + Math.floor((k * span) / m))
        }
      }
      if (chars.length === n) {
        out.push(chars)
        continue
      }
    }

    const span = Math.max(0, lineEnd - lineT)
    const chars = []
    for (let k = 0; k < n; k++) {
      chars.push(lineT + Math.floor((k * span) / n))
    }
    out.push(chars)
  }
  return out
}

/**
 * 严格/非严格 UTF-8 解码。
 *
 * @param {Uint8Array} u8
 * @param {boolean} fatal true 时遇到非法序列直接抛错
 * @returns {string}
 */
function decodeUtf8(u8, fatal) {
  let out = ''
  let i = 0
  while (i < u8.length) {
    const b0 = u8[i]
    if (b0 < 0x80) {
      out += String.fromCharCode(b0)
      i++
      continue
    }

    let need
    let cp
    let min
    if (b0 >= 0xc2 && b0 <= 0xdf) {
      need = 1
      cp = b0 & 0x1f
      min = 0x80
    } else if (b0 >= 0xe0 && b0 <= 0xef) {
      need = 2
      cp = b0 & 0x0f
      min = 0x800
    } else if (b0 >= 0xf0 && b0 <= 0xf4) {
      need = 3
      cp = b0 & 0x07
      min = 0x10000
    } else {
      if (fatal) throw new Error('invalid utf-8 lead byte')
      out += '\ufffd'
      i++
      continue
    }

    if (i + need >= u8.length) {
      if (fatal) throw new Error('truncated utf-8 sequence')
      out += '\ufffd'
      i++
      continue
    }

    let ok = true
    for (let k = 1; k <= need; k++) {
      const b = u8[i + k]
      if ((b & 0xc0) !== 0x80) {
        ok = false
        break
      }
      cp = (cp << 6) | (b & 0x3f)
    }

    if (
      !ok ||
      cp < min ||
      cp > 0x10ffff ||
      (cp >= 0xd800 && cp <= 0xdfff)
    ) {
      if (fatal) throw new Error('invalid utf-8 sequence')
      out += '\ufffd'
      i++
      continue
    }

    i += need + 1
    if (cp > 0xffff) {
      const v = cp - 0x10000
      out += String.fromCharCode(0xd800 + (v >> 10), 0xdc00 + (v & 0x3ff))
    } else {
      out += String.fromCharCode(cp)
    }
  }
  return out
}

/**
 * GBK/GB18030 双字节解码。
 *
 * 表由 scripts/gen-gbk-table.mjs 生成：lead 0x81-0xFE，trail 0x40-0xFE（跳过 0x7F），
 * 共 126 × 190 = 23940 项。遇到 4 字节 GB18030 或非法序列返回 null，
 * 让调用方退回非严格 UTF-8。
 *
 * @param {Uint8Array} u8
 * @returns {string|null}
 */
function decodeGbk(u8) {
  let out = ''
  let i = 0
  while (i < u8.length) {
    const lead = u8[i]
    if (lead < 0x80) {
      out += String.fromCharCode(lead)
      i++
      continue
    }
    // CP936 把单字节 0x80 映射为欧元符号
    if (lead === 0x80) {
      out += '\u20ac'
      i++
      continue
    }
    if (lead < 0x81 || lead > 0xfe || i + 1 >= u8.length) return null

    const trail = u8[i + 1]
    if (trail < 0x40 || trail > 0xfe || trail === 0x7f) return null

    const index =
      (lead - 0x81) * 190 + (trail < 0x7f ? trail - 0x40 : trail - 0x41)
    const ch = GBK_TABLE.charCodeAt(index)
    if (ch === 0xfffd) return null
    out += GBK_TABLE.charAt(index)
    i += 2
  }
  return out
}

/**
 * 解码字节为文本。
 * 优先 UTF-8（严格），失败再试 GBK/GB18030（国内 LRC 常见）。
 * @param {Uint8Array|ArrayBuffer} bytes
 * @returns {string}
 */
export function decodeText(bytes) {
  if (!bytes) return ''
  let u8
  if (bytes instanceof Uint8Array) {
    u8 = bytes
  } else if (bytes instanceof ArrayBuffer) {
    u8 = new Uint8Array(bytes)
  } else if (ArrayBuffer.isView(bytes)) {
    u8 = new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  } else if (Array.isArray(bytes)) {
    // 有些宿主把 WIT list<u8> 映射成普通数组
    u8 = new Uint8Array(bytes)
  } else {
    return String(bytes)
  }

  // 去掉 BOM
  if (u8.length >= 3 && u8[0] === 0xef && u8[1] === 0xbb && u8[2] === 0xbf) {
    u8 = u8.subarray(3)
  } else if (u8.length >= 2 && u8[0] === 0xff && u8[1] === 0xfe) {
    u8 = u8.subarray(2)
  }

  // 严格 UTF-8
  try {
    return decodeUtf8(u8, true)
  } catch (e) {
    // 落到 GBK
  }

  const gbk = decodeGbk(u8)
  if (gbk !== null) return gbk

  // 最后兜底：非严格 UTF-8
  return decodeUtf8(u8, false)
}

/**
 * 从文件名猜测标题（去掉扩展名）。
 */
export function titleFromFileName(fileName) {
  if (!fileName) return ''
  let name = String(fileName)
  const dot = name.lastIndexOf('.')
  if (dot > 0) name = name.slice(0, dot)
  return name.trim()
}

/**
 * 解析一行歌词。
 *
 * 三种时间轴形态统一处理：
 *   - 逐行：[00:01.00]歌词
 *   - 逐字：[00:01.00]歌[00:01.20]词[00:02.00]
 *   - 增强逐字：[00:01.00]<00:01.00>歌<00:01.20>词<00:02.00>
 *
 * 行首连续的 [time] 是行时间；其余 [time] / <time> 都是逐字时间，直接剥离。
 *
 * @param {string} rawLine
 * @returns {{type:'empty'}|{type:'meta',key:string,value:string}|{type:'lyric',content:string,format:string,repeat:number,tagged:boolean}}
 */
function parseLyricLine(rawLine) {
  const line = String(rawLine == null ? '' : rawLine).trim()
  if (!line) return { type: 'empty' }

  const meta = line.match(META_RE)
  if (meta) {
    return { type: 'meta', key: meta[1].toLowerCase(), value: meta[2].trim() }
  }

  let stamps = []
  let rest = line
  const lead = line.match(LEAD_TIME_RE)
  if (lead) {
    stamps = lead[0].match(INLINE_TIME_RE) || []
    rest = line.slice(lead[0].length)
  }

  const inlineTimes = rest.match(INLINE_TIME_RE) || []
  const inlineWords = rest.match(WORD_RE) || []
  const content = rest.replace(INLINE_TIME_RE, '').replace(WORD_RE, '').trim()
  if (!content) return { type: 'empty' }

  let format = 'plain'
  if (inlineWords.length > 0) format = 'enhanced'
  else if (inlineTimes.length > 0) format = 'word'
  else if (stamps.length > 0) format = 'line'

  // 行首有多个标签、行内又有逐字标签时，后续标签更可能是首个词的起点，
  // 不要把整行重复多次。
  const repeat =
    stamps.length > 1 && (inlineTimes.length > 0 || inlineWords.length > 0)
      ? 1
      : Math.max(1, stamps.length)

  const stampMs = []
  for (let i = 0; i < stamps.length; i++) {
    stampMs.push(parseTimeTagMs(stamps[i]))
  }
  const hasInline = inlineTimes.length > 0 || inlineWords.length > 0
  const defaultWordStart = stampMs.length ? stampMs[stampMs.length - 1] : -1
  const words = hasInline ? extractInlineWords(rest, defaultWordStart) : []

  return {
    type: 'lyric',
    content,
    format,
    repeat,
    tagged: stamps.length > 0 || inlineTimes.length > 0 || inlineWords.length > 0,
    stamps: stampMs,
    words
  }
}

/**
 * 解析 LRC 文本。
 *
 * 兼容逐行 LRC、常规逐字 LRC（行内 [time]）和增强逐字 LRC（ESLyric 的 <time>）。
 * 除逐行纯文本 lines 外，同时保留每行起始时刻与逐字切片（timing），供逐字点亮与翻译配对使用。
 *
 * @param {string} text
 * @param {string} [fileName] 用于在缺少 [ti:] 时推断标题
 * @returns {{ title: string, lines: string[], timing: Array<{t:number, words:Array<{t:number,text:string}>}>, ok: boolean, hasTimestamp: boolean, format: string, reason?: string }}
 */
export function parseLrc(text, fileName) {
  const src = String(text == null ? '' : text)
  const rawLines = src.split(/\r\n|\r|\n/)

  const lines = []
  const timing = []
  let title = ''
  let hasTimestamp = false
  let format = 'plain'

  for (let i = 0; i < rawLines.length; i++) {
    const parsed = parseLyricLine(rawLines[i])

    if (parsed.type === 'empty') continue

    if (parsed.type === 'meta') {
      if (parsed.key === 'ti' && parsed.value && !title) title = parsed.value
      continue
    }

    if (parsed.tagged) hasTimestamp = true
    if (FORMAT_RANK[parsed.format] > FORMAT_RANK[format]) format = parsed.format

    for (let r = 0; r < parsed.repeat; r++) {
      lines.push(parsed.content)
      let lineT = -1
      if (parsed.stamps.length > 0) {
        lineT = parsed.stamps[Math.min(r, parsed.stamps.length - 1)]
      } else if (parsed.words.length > 0) {
        lineT = parsed.words[0].t
      }
      timing.push({
        t: lineT,
        words: parsed.words
      })
    }
  }

  if (!title) title = titleFromFileName(fileName)

  if (lines.length === 0) {
    return { ok: false, reason: '该文件没有可用的歌词行', title, lines: [], timing: [], hasTimestamp, format }
  }

  return { ok: true, title, lines, timing, hasTimestamp, format }
}

/**
 * 解析选中的文件（字节 -> 结果）。
 */
export function parseLrcBytes(bytes, fileName) {
  return parseLrc(decodeText(bytes), fileName)
}

export default {
  parseLrc,
  parseLrcBytes,
  decodeText,
  titleFromFileName,
  parseTimeTagMs,
  isChinese,
  buildPairs,
  buildCharTiming
}
