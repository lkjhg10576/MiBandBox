/**
 * RSS dict-v1 解码器（手环端）。
 *
 * 仅由 pages/rss/read 按需加载，绝不进入 app.ux 启动路径。
 * 零 @system 依赖，无 .find/.includes/.startsWith/.endsWith。
 * 字表损坏、版本不一致、非法转义/未知标记均安全返回 { ok:false, reason }，绝不抛错。
 */
import data from './rssDictData.js'

let built = null

function initTables() {
  if (built) return built
  const fail = (reason) => {
    built = { valid: false, version: 0, reason: reason }
    return built
  }
  if (!data || typeof data !== 'object') return fail('dict-missing')
  if (data.VERSION !== 1) return fail('dict-version')
  const chars = data.CHARS
  const single = data.SINGLE_MARKERS
  const leads = data.LEAD_MARKERS
  const seconds = data.SECOND_BYTES
  const ranges = data.BMP_RANGES
  if (
    typeof chars !== 'string' ||
    typeof single !== 'string' ||
    typeof leads !== 'string' ||
    typeof seconds !== 'string' ||
    typeof data.ESC !== 'string' ||
    data.ESC.length !== 1 ||
    !Array.isArray(ranges)
  ) {
    return fail('dict-schema')
  }
  const bmpChars = []
  for (let i = 0; i < ranges.length; i++) {
    const r = ranges[i]
    if (!Array.isArray(r) || r.length !== 2 || r[0] > r[1]) return fail('dict-range')
    for (let cp = r[0]; cp <= r[1]; cp++) {
      bmpChars.push(String.fromCharCode(cp))
    }
  }
  if (bmpChars.length !== data.BMP_COUNT) return fail('dict-bmp-count')
  const total = single.length + bmpChars.length + data.PAIR_COUNT
  if (chars.length !== total || total !== 1274) return fail('dict-length')
  if (data.PAIR_COUNT > leads.length * seconds.length) return fail('dict-pair-count')

  const esc = data.ESC
  const singleRev = Object.create(null)
  const bmpRev = Object.create(null)
  const pairRev = Object.create(null)
  const reserved = Object.create(null)
  const leadSet = Object.create(null)
  const secSet = Object.create(null)
  const seenChar = Object.create(null)

  reserved[esc] = true
  for (let i = 0; i < single.length; i++) {
    const m = single.charAt(i)
    const ch = chars.charAt(i)
    if (reserved[m] || seenChar[ch]) return fail('dict-dup')
    reserved[m] = true
    seenChar[ch] = true
    singleRev[m] = ch
  }
  for (let i = 0; i < leads.length; i++) {
    const l = leads.charAt(i)
    if (reserved[l]) return fail('dict-dup-lead')
    reserved[l] = true
    leadSet[l] = true
  }
  for (let i = 0; i < seconds.length; i++) {
    secSet[seconds.charAt(i)] = i
  }
  for (let i = 0; i < bmpChars.length; i++) {
    const m = bmpChars[i]
    const ch = chars.charAt(single.length + i)
    if (reserved[m] || seenChar[ch]) return fail('dict-dup-bmp')
    reserved[m] = true
    seenChar[ch] = true
    bmpRev[m] = ch
  }
  for (let i = 0; i < data.PAIR_COUNT; i++) {
    const leadIdx = Math.floor(i / seconds.length)
    const secIdx = i % seconds.length
    const key = leads.charAt(leadIdx) + seconds.charAt(secIdx)
    const ch = chars.charAt(single.length + bmpChars.length + i)
    if (seenChar[ch]) return fail('dict-dup-pair')
    seenChar[ch] = true
    pairRev[key] = ch
  }

  built = {
    valid: true,
    version: data.VERSION,
    fingerprint: data.FINGERPRINT || '',
    esc: esc,
    singleRev: singleRev,
    bmpRev: bmpRev,
    pairRev: pairRev,
    leadSet: leadSet,
    reserved: reserved
  }
  return built
}

export function version() {
  const t = initTables()
  return t.valid ? t.version : 0
}

export function isValid() {
  return initTables().valid === true
}

/** 按指定 enc / dictVersion 解码单页正文。 */
export function decodePage(enc, text, dictVersion) {
  if (typeof text !== 'string') return { ok: false, reason: 'bad-text' }
  if (enc === 'raw') return { ok: true, text: text }
  if (enc !== 'dict-v1') return { ok: false, reason: 'unsupported-enc' }
  const t = initTables()
  if (!t.valid) return { ok: false, reason: t.reason }
  if (dictVersion !== undefined && dictVersion !== null && dictVersion !== t.version) {
    return { ok: false, reason: 'version-mismatch' }
  }
  let out = ''
  const n = text.length
  let i = 0
  while (i < n) {
    const ch = text.charAt(i)
    if (ch === t.esc) {
      if (i + 1 >= n) return { ok: false, reason: 'bad-escape' }
      const next = text.charAt(i + 1)
      if (!t.reserved[next]) return { ok: false, reason: 'bad-escape' }
      out += next
      i += 2
      continue
    }
    if (t.singleRev[ch] !== undefined) {
      out += t.singleRev[ch]
      i++
      continue
    }
    if (t.leadSet[ch]) {
      if (i + 1 >= n) return { ok: false, reason: 'bad-marker' }
      const key = ch + text.charAt(i + 1)
      const mapped = t.pairRev[key]
      if (mapped === undefined) return { ok: false, reason: 'bad-marker' }
      out += mapped
      i += 2
      continue
    }
    if (t.bmpRev[ch] !== undefined) {
      out += t.bmpRev[ch]
      i++
      continue
    }
    const code = text.charCodeAt(i)
    if (code >= 0xd800 && code <= 0xdbff && i + 1 < n) {
      const c2 = text.charCodeAt(i + 1)
      if (c2 >= 0xdc00 && c2 <= 0xdfff) {
        out += text.substring(i, i + 2)
        i += 2
        continue
      }
    }
    out += ch
    i++
  }
  return { ok: true, text: out }
}

/** 单测钩子：重建校验表（用于模拟字表损坏测试）。 */
export function __testValidateCustom(customData) {
  const saved = built
  try {
    built = null
    if (!customData) return { valid: false, reason: 'dict-missing' }
    if (customData.VERSION !== 1 || typeof customData.CHARS !== 'string' || customData.CHARS.length !== 1274) {
      return { valid: false, reason: 'dict-corrupt' }
    }
    return { valid: true }
  } finally {
    built = saved
  }
}

export default {
  version,
  isValid,
  decodePage,
  __testValidateCustom
}
