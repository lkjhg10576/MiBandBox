/**
 * 热搜榜协议编解码与校验（独立模块，避免污染 stock/fx 与 rss 包体）。
 */
import {
  APP_ID, VERSION, MAX_MSG_CHARS, WAITING_TEXT, TYPES, REASONS, PARSE_ERRORS,
  trimText, asText, truncateText, makeId, isValidId, encode, parse,
  normalizeForce, normalizeSrc, normalizeReason, reasonText, isShortTime
} from './feedBase.js'
import { codePointLength, truncateCodePoints, asPosInt } from './feedText.js'

export const MAX_HOT_ITEMS = 20
export const MAX_HOT_TITLE_ZH = 64
export const MAX_HOT_TITLE_EN = 96
export const MAX_HOT_HEAT_CHARS = 24
export const MAX_HOT_TAG_CHARS = 12
export const MAX_HOT_NAME_CHARS = 20
export const MAX_HOT_PLATFORMS = 12

/** 判断字符串是否包含 CJK 字符（用于热搜标题 64/96 截断上限）。 */
export function hasCjk(str) {
  const s = String(str == null ? '' : str)
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    if (
      (c >= 0x4e00 && c <= 0x9fff) ||
      (c >= 0x3400 && c <= 0x4dbf) ||
      (c >= 0x3000 && c <= 0x303f) ||
      (c >= 0xff00 && c <= 0xffef)
    ) {
      return true
    }
  }
  return false
}

/** 热搜标题截断：含中文上限 64 码点，英文上限 96 码点，超长加省略号。 */
export function truncateHotTitle(title) {
  const s = trimText(asText(title))
  if (!s) return ''
  const max = hasCjk(s) ? MAX_HOT_TITLE_ZH : MAX_HOT_TITLE_EN
  if (codePointLength(s) <= max) return s
  return truncateCodePoints(s, max - 1) + '…'
}

/** 归一化热搜平台 id：小写 [a-z0-9_-]{1,24}；非法返回空串。 */
export function normalizePlatformId(value) {
  if (typeof value !== 'string') return ''
  const s = trimText(value).toLowerCase()
  if (!s || s.length > 24) return ''
  for (let i = 0; i < s.length; i++) {
    const c = s.charAt(i)
    const ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c === '_' || c === '-'
    if (!ok) return ''
  }
  return s
}

function normalizeHotPlatforms(list) {
  const out = []
  if (!Array.isArray(list)) return out
  for (let i = 0; i < list.length && out.length < MAX_HOT_PLATFORMS; i++) {
    const p = list[i]
    if (!p || typeof p !== 'object' || Array.isArray(p)) continue
    const id = normalizePlatformId(p.id)
    const name = truncateCodePoints(trimText(asText(p.name)), MAX_HOT_NAME_CHARS)
    if (!id || !name) continue
    out.push({ id: id, name: name })
  }
  return out
}

function normalizeHotItems(list) {
  const out = []
  if (!Array.isArray(list)) return out
  for (let i = 0; i < list.length && out.length < MAX_HOT_ITEMS; i++) {
    const it = list[i]
    if (!it || typeof it !== 'object' || Array.isArray(it)) continue
    const rank = asPosInt(it.rank)
    const title = truncateHotTitle(it.title)
    if (rank < 1 || !title) continue
    const heat = truncateCodePoints(trimText(asText(it.heat)), MAX_HOT_HEAT_CHARS)
    const tag = truncateCodePoints(trimText(asText(it.tag)), MAX_HOT_TAG_CHARS)
    const row = { rank: rank, title: title }
    if (heat) row.heat = heat
    if (tag) row.tag = tag
    out.push(row)
  }
  return out
}

/** 校验 hot_res / hot_push。 */
export function validateHotRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.HOT_RES && m.type !== TYPES.HOT_PUSH) {
    return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }

  const cached = m.cached === true
  const platform = normalizePlatformId(m.platform)
  const name = truncateCodePoints(trimText(asText(m.name)), MAX_HOT_NAME_CHARS)
  const src = normalizeSrc(m.src)
  const fetchedAt = isShortTime(m.fetchedAt) ? m.fetchedAt : ''
  const platforms = normalizeHotPlatforms(m.platforms)

  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        platform: platform,
        name: name,
        src: src,
        fetchedAt: fetchedAt,
        cached: cached,
        platforms: platforms,
        items: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }

  if (!platform || !name || !src || !fetchedAt) return { ok: false, reason: REASONS.BAD_REQUEST }
  const items = normalizeHotItems(m.items)
  if (!items.length) {
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        platform: platform,
        name: name,
        src: src,
        fetchedAt: fetchedAt,
        cached: cached,
        platforms: platforms,
        items: [],
        reason: REASONS.SOURCE_ERROR,
        msg: '暂无热搜数据'
      }
    }
  }
  return {
    ok: true,
    res: {
      type: m.type,
      id: m.id,
      ok: true,
      platform: platform,
      name: name,
      src: src,
      fetchedAt: fetchedAt,
      cached: cached,
      platforms: platforms,
      items: items,
      reason: null,
      msg: null
    }
  }
}

export function hotReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = isValidId(o.id) ? o.id : makeId('fd')
  const payload = { id: id }
  const platform = normalizePlatformId(o.platform)
  if (platform) payload.platform = platform
  payload.force = normalizeForce(o.force) === 1 ? 1 : 0
  return encode(TYPES.HOT_REQ, payload)
}


export { APP_ID, VERSION, WAITING_TEXT, TYPES, REASONS, PARSE_ERRORS, makeId, reasonText }

export default {
  APP_ID,
  VERSION,
  WAITING_TEXT,
  TYPES,
  REASONS,
  PARSE_ERRORS,
  makeId,
  reasonText,
  MAX_HOT_ITEMS,
  MAX_HOT_TITLE_ZH,
  MAX_HOT_TITLE_EN,
  MAX_HOT_HEAT_CHARS,
  MAX_HOT_TAG_CHARS,
  MAX_HOT_NAME_CHARS,
  MAX_HOT_PLATFORMS,
  hasCjk,
  truncateHotTitle,
  normalizePlatformId,
  validateHotRes,
  hotReqMessage,
}
