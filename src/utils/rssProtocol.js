/**
 * RSS 协议编解码与校验（独立模块，避免污染 stock/fx 与 hot 包体）。
 */
import {
  APP_ID, VERSION, MAX_MSG_CHARS, WAITING_TEXT, TYPES, REASONS, PARSE_ERRORS,
  trimText, asText, truncateText, makeId, isValidId, encode, parse,
  normalizeForce, normalizeReason, reasonText, isShortTime
} from './feedBase.js'
import { codePointLength, truncateCodePoints, asNonNegInt, asPosInt } from './feedText.js'

export const RSS_DICT_VERSION = 1
export const RSS_PHONE_MAX_CHARS = 50000
export const RSS_WATCH_MAX_CHARS = 2000
export const RSS_PAGE_MAX_BYTES = 400
export const RSS_PAGE_MAX_CHARS = 240
export const RSS_BATCH_SIZE = 5
export const RSS_BATCH_MAX_PAGES = 10
export const RSS_OFFLINE_ARTICLES = 3
export const RSS_OFFLINE_PAGES_PER_ARTICLE = 3
export const RSS_OFFLINE_MAX_BYTES = 3600
export const MAX_RSS_FEEDS = 32
export const MAX_RSS_LIST_ITEMS = 10
export const MAX_RSS_TITLE_CHARS = 80
export const MAX_RSS_FEED_NAME_CHARS = 24
export const MAX_RSS_ID_CHARS = 64
export const RSS_ENC_RAW = 'raw'
export const RSS_ENC_DICT = 'dict-v1'
export const RSS_FILTERS = ['unread', 'recent', 'feed']
export const RSS_READ_STATES = ['unread', 'excerpt', 'read']
export const RSS_READ_ACTIONS = ['progress', 'excerpt', 'read']

/** 字符串作为 JSON 字符串内容（不含外层双引号）时的 UTF-8 字节数（与 JSON.stringify / Gson 一致）。 */
export function jsonContentBytes(str) {
  const s = String(str == null ? '' : str)
  let len = 0
  let i = 0
  while (i < s.length) {
    const c = s.charCodeAt(i)
    if (c === 0x22 || c === 0x5c || c === 0x08 || c === 0x0c || c === 0x0a || c === 0x0d || c === 0x09) {
      len += 2
      i++
    } else if (c < 0x20) {
      len += 6
      i++
    } else if (c < 0x80) {
      len += 1
      i++
    } else if (c < 0x800) {
      len += 2
      i++
    } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
      const c2 = s.charCodeAt(i + 1)
      if (c2 >= 0xdc00 && c2 <= 0xdfff) {
        len += 4
        i += 2
      } else {
        len += 3
        i++
      }
    } else {
      len += 3
      i++
    }
  }
  return len
}

/** 归一化 RSS 标识（fid / aid）：[A-Za-z0-9._:-]{1,64}；非法返回空串。 */
export function normalizeRssId(value) {
  if (typeof value !== 'string') return ''
  const s = trimText(value)
  if (!s || s.length > MAX_RSS_ID_CHARS) return ''
  for (let i = 0; i < s.length; i++) {
    const c = s.charAt(i)
    const ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
      (c >= '0' && c <= '9') || c === '.' || c === '_' || c === ':' || c === '-'
    if (!ok) return ''
  }
  return s
}

export function normalizeRssFilter(value) {
  if (typeof value !== 'string') return ''
  const s = trimText(value).toLowerCase()
  return RSS_FILTERS.indexOf(s) >= 0 ? s : ''
}

export function normalizeRssReadState(value) {
  if (typeof value !== 'string') return ''
  const s = trimText(value).toLowerCase()
  return RSS_READ_STATES.indexOf(s) >= 0 ? s : ''
}

export function normalizeRssReadAction(value) {
  if (typeof value !== 'string') return ''
  const s = trimText(value).toLowerCase()
  return RSS_READ_ACTIONS.indexOf(s) >= 0 ? s : ''
}

function normalizeRssFeeds(list) {
  const out = []
  if (!Array.isArray(list)) return out
  for (let i = 0; i < list.length && out.length < MAX_RSS_FEEDS; i++) {
    const f = list[i]
    if (!f || typeof f !== 'object' || Array.isArray(f)) continue
    const id = normalizeRssId(f.id)
    const name = truncateCodePoints(trimText(asText(f.name)), MAX_RSS_FEED_NAME_CHARS)
    if (!id || !name) continue
    const unread = asNonNegInt(f.unread)
    const row = { id: id, name: name, unread: unread >= 0 ? unread : 0 }
    if (f.summaryOnly === true) row.summaryOnly = true
    if (isShortTime(f.lastAt)) row.lastAt = f.lastAt
    out.push(row)
  }
  return out
}

function normalizeRssSummaryItems(list, limit) {
  const cap = limit > 0 ? limit : MAX_RSS_LIST_ITEMS
  const out = []
  if (!Array.isArray(list)) return out
  for (let i = 0; i < list.length && out.length < cap; i++) {
    const it = list[i]
    if (!it || typeof it !== 'object' || Array.isArray(it)) continue
    const aid = normalizeRssId(it.aid)
    const fid = normalizeRssId(it.fid)
    const src = truncateCodePoints(trimText(asText(it.src)), MAX_RSS_FEED_NAME_CHARS)
    const title = truncateCodePoints(trimText(asText(it.title)), MAX_RSS_TITLE_CHARS)
    if (!aid || !fid || !title) continue
    const rev = asPosInt(it.rev)
    const read = normalizeRssReadState(it.read) || 'unread'
    const row = {
      aid: aid,
      fid: fid,
      src: src || fid,
      title: title,
      read: read,
      rev: rev >= 1 ? rev : 1
    }
    if (isShortTime(it.pubAt)) row.pubAt = it.pubAt
    if (it.timeUnknown === true) row.timeUnknown = true
    if (it.truncated === true) row.truncated = true
    out.push(row)
  }
  return out
}

export function rssFeedsReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = isValidId(o.id) ? o.id : makeId('fd')
  const force = normalizeForce(o.force) === 1 ? 1 : 0
  return encode(TYPES.RSS_FEEDS_REQ, { id: id, force: force })
}


export function validateRssFeedsRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.RSS_FEEDS_RES && m.type !== TYPES.RSS_FEEDS_PUSH) {
    return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }
  const cached = m.cached === true
  const fetchedAt = isShortTime(m.fetchedAt) ? m.fetchedAt : ''
  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type, id: m.id, ok: false, fetchedAt: fetchedAt, cached: cached,
        totalUnread: 0, feeds: [], items: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }
  if (!fetchedAt) return { ok: false, reason: REASONS.BAD_REQUEST }
  const totalUnread = asNonNegInt(m.totalUnread)
  const feeds = normalizeRssFeeds(m.feeds)
  const items = normalizeRssSummaryItems(m.items, RSS_BATCH_SIZE)
  return {
    ok: true,
    res: {
      type: m.type,
      id: m.id,
      ok: true,
      fetchedAt: fetchedAt,
      cached: cached,
      totalUnread: totalUnread >= 0 ? totalUnread : 0,
      feeds: feeds,
      items: items,
      reason: null,
      msg: null
    }
  }
}




export function rssListReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = isValidId(o.id) ? o.id : makeId('fd')
  const filter = normalizeRssFilter(o.filter) || 'unread'
  const page = asPosInt(o.page)
  const size = asPosInt(o.pageSize)
  const payload = {
    id: id,
    filter: filter,
    page: page >= 1 ? page : 1,
    pageSize: size >= 1 && size <= MAX_RSS_LIST_ITEMS ? size : RSS_BATCH_SIZE
  }
  const fid = normalizeRssId(o.fid)
  if (filter === 'feed' && fid) payload.fid = fid
  return encode(TYPES.RSS_LIST_REQ, payload)
}


export function validateRssListRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.RSS_LIST_RES) return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }
  const cached = m.cached === true
  const filter = normalizeRssFilter(m.filter) || 'unread'
  const fid = normalizeRssId(m.fid)
  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type, id: m.id, ok: false, filter: filter, fid: fid,
        page: 1, pageCount: 1, total: 0, fetchedAt: '', cached: cached, items: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }
  const page = asPosInt(m.page)
  const pageCount = asPosInt(m.pageCount)
  const total = asNonNegInt(m.total)
  const fetchedAt = isShortTime(m.fetchedAt) ? m.fetchedAt : ''
  if (page < 1 || pageCount < 1 || total < 0 || !fetchedAt) return { ok: false, reason: REASONS.BAD_REQUEST }
  const items = normalizeRssSummaryItems(m.items, MAX_RSS_LIST_ITEMS)
  return {
    ok: true,
    res: {
      type: m.type, id: m.id, ok: true, filter: filter, fid: fid,
      page: page, pageCount: pageCount, total: total, fetchedAt: fetchedAt, cached: cached,
      items: items, reason: null, msg: null
    }
  }
}


export function rssBodyReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const aid = normalizeRssId(o.aid)
  if (!aid) return null
  const id = isValidId(o.id) ? o.id : makeId('fd')
  const page = asPosInt(o.page)
  const count = asPosInt(o.count)
  const dictVersion = asNonNegInt(o.dictVersion)
  const pageBytes = asPosInt(o.pageBytes)
  const payload = {
    id: id,
    aid: aid,
    page: page >= 1 ? page : 1,
    count: count >= 1 && count <= RSS_BATCH_SIZE ? count : RSS_BATCH_SIZE,
    dictVersion: dictVersion >= 0 ? dictVersion : RSS_DICT_VERSION,
    pageBytes: pageBytes >= 120 && pageBytes <= RSS_PAGE_MAX_BYTES ? pageBytes : RSS_PAGE_MAX_BYTES
  }
  const rev = asPosInt(o.rev)
  if (rev >= 1) payload.rev = rev
  return encode(TYPES.RSS_BODY_REQ, payload)
}


function normalizeRssPages(list) {
  const out = []
  if (!Array.isArray(list)) return null
  for (let i = 0; i < list.length && out.length < RSS_BATCH_SIZE; i++) {
    const pg = list[i]
    if (!pg || typeof pg !== 'object' || Array.isArray(pg)) return null
    const page = asPosInt(pg.page)
    const enc = typeof pg.enc === 'string' ? trimText(pg.enc) : ''
    if (page < 1 || (enc !== RSS_ENC_RAW && enc !== RSS_ENC_DICT)) return null
    if (typeof pg.text !== 'string') return null
    if (jsonContentBytes(pg.text) > RSS_PAGE_MAX_BYTES) return null
    if (enc === RSS_ENC_RAW && codePointLength(pg.text) > RSS_PAGE_MAX_CHARS) return null
    const start = asNonNegInt(pg.start)
    const end = asNonNegInt(pg.end)
    if (start < 0 || end < start) return null
    out.push({ page: page, enc: enc, text: pg.text, start: start, end: end })
  }
  return out
}

export function validateRssBodyRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.RSS_BODY_RES) return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }
  const aid = normalizeRssId(m.aid)
  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type, id: m.id, ok: false, aid: aid,
        title: '', src: '', pubAt: '', rev: 0, pageCount: 0, totalChars: 0,
        truncated: false, dictVersion: 0, read: 'unread', resumeOffset: 0, pages: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }
  if (!aid) return { ok: false, reason: REASONS.BAD_REQUEST }
  const title = truncateCodePoints(trimText(asText(m.title)), MAX_RSS_TITLE_CHARS)
  const src = truncateCodePoints(trimText(asText(m.src)), MAX_RSS_FEED_NAME_CHARS)
  const rev = asPosInt(m.rev)
  const pageCount = asPosInt(m.pageCount)
  const totalChars = asNonNegInt(m.totalChars)
  const dictVersion = asNonNegInt(m.dictVersion)
  if (!title || !src || rev < 1 || pageCount < 1 || totalChars < 0 || dictVersion < 0) {
    return { ok: false, reason: REASONS.BAD_REQUEST }
  }
  const pages = normalizeRssPages(m.pages)
  if (!pages || !pages.length) return { ok: false, reason: REASONS.BAD_REQUEST }
  const resumeOffset = m.resumeOffset !== undefined && m.resumeOffset !== null ? asNonNegInt(m.resumeOffset) : 0
  return {
    ok: true,
    res: {
      type: m.type, id: m.id, ok: true, aid: aid, title: title, src: src,
      pubAt: isShortTime(m.pubAt) ? m.pubAt : '',
      rev: rev, pageCount: pageCount, totalChars: totalChars,
      truncated: m.truncated === true,
      dictVersion: dictVersion,
      read: normalizeRssReadState(m.read) || 'unread',
      resumeOffset: resumeOffset >= 0 ? resumeOffset : 0,
      pages: pages,
      reason: null,
      msg: null
    }
  }
}


export function rssReadMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const aid = normalizeRssId(o.aid)
  const rev = asPosInt(o.rev)
  const offset = asNonNegInt(o.offset)
  const status = normalizeRssReadAction(o.status)
  if (!aid || rev < 1 || offset < 0 || !status) return null
  const id = isValidId(o.id) ? o.id : makeId('fd')
  return encode(TYPES.RSS_READ, { id: id, aid: aid, rev: rev, offset: offset, status: status })
}



export function validateRssReadAck(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.RSS_READ_ACK) return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }
  const aid = normalizeRssId(m.aid)
  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type, id: m.id, ok: false, aid: aid, rev: 0, offset: 0, status: '',
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }
  const rev = asPosInt(m.rev)
  const offset = asNonNegInt(m.offset)
  const status = normalizeRssReadAction(m.status)
  if (!aid || rev < 1 || offset < 0 || !status) return { ok: false, reason: REASONS.BAD_REQUEST }
  return {
    ok: true,
    res: { type: m.type, id: m.id, ok: true, aid: aid, rev: rev, offset: offset, status: status, reason: null, msg: null }
  }
}

export { APP_ID, VERSION, WAITING_TEXT, TYPES, REASONS, PARSE_ERRORS, makeId, reasonText, codePointLength, truncateCodePoints }

export default {
  APP_ID,
  VERSION,
  WAITING_TEXT,
  TYPES,
  REASONS,
  PARSE_ERRORS,
  makeId,
  reasonText,
  RSS_DICT_VERSION,
  RSS_PHONE_MAX_CHARS,
  RSS_WATCH_MAX_CHARS,
  RSS_PAGE_MAX_BYTES,
  RSS_PAGE_MAX_CHARS,
  RSS_BATCH_SIZE,
  RSS_BATCH_MAX_PAGES,
  RSS_OFFLINE_ARTICLES,
  RSS_OFFLINE_PAGES_PER_ARTICLE,
  RSS_OFFLINE_MAX_BYTES,
  MAX_RSS_FEEDS,
  MAX_RSS_LIST_ITEMS,
  MAX_RSS_TITLE_CHARS,
  MAX_RSS_FEED_NAME_CHARS,
  MAX_RSS_ID_CHARS,
  RSS_ENC_RAW,
  RSS_ENC_DICT,
  RSS_FILTERS,
  RSS_READ_STATES,
  RSS_READ_ACTIONS,
  codePointLength,
  truncateCodePoints,
  jsonContentBytes,
  normalizeRssId,
  normalizeRssFilter,
  normalizeRssReadState,
  normalizeRssReadAction,
  rssFeedsReqMessage,
  validateRssFeedsRes,
  rssListReqMessage,
  validateRssListRes,
  rssBodyReqMessage,
  validateRssBodyRes,
  rssReadMessage,
  validateRssReadAck
}
