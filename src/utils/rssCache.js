/**
 * RSS 缓存：KV 存轻量偏好与待同步队列；g.fs 存目录/列表/离线正文（3篇×3页≤3600B）。
 */
import g from './g'
import feed from './rssProtocol.js'
import { FEED_DIR, safeFileKey, readJsonFile, writeJsonFile, removeFileQuiet } from './feedFs.js'

const RSS_PREFS_KEY = 'feedRssPrefs'
const PENDING_READ_MAX = 16
const RSS_LIST_CACHE_MAX = 3
const CACHE_ID = 'fd-cache'

function kv() {
  return g.kv
}

function defaultRssPrefs() {
  return {
    fontSize: 16,
    lastFilter: 'unread',
    lastFid: '',
    lastPage: 1,
    lastAid: '',
    lastOffset: 0,
    pendingReads: [],
    rssListKeys: []
  }
}

function normalizeRssPrefs(raw) {
  const out = defaultRssPrefs()
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return out
  out.fontSize = raw.fontSize === 20 ? 20 : 16
  out.lastFilter = feed.normalizeRssFilter(raw.lastFilter) || 'unread'
  out.lastFid = feed.normalizeRssId(raw.lastFid)
  out.lastPage = typeof raw.lastPage === 'number' && raw.lastPage >= 1 ? Math.floor(raw.lastPage) : 1
  out.lastAid = feed.normalizeRssId(raw.lastAid)
  out.lastOffset = typeof raw.lastOffset === 'number' && raw.lastOffset >= 0 ? Math.floor(raw.lastOffset) : 0
  if (Array.isArray(raw.rssListKeys)) {
    for (let i = 0; i < raw.rssListKeys.length && out.rssListKeys.length < RSS_LIST_CACHE_MAX; i++) {
      const k = raw.rssListKeys[i]
      if (typeof k === 'string' && k && out.rssListKeys.indexOf(k) < 0) out.rssListKeys.push(k)
    }
  }
  if (Array.isArray(raw.pendingReads)) {
    for (let i = 0; i < raw.pendingReads.length && out.pendingReads.length < PENDING_READ_MAX; i++) {
      const p = raw.pendingReads[i]
      if (!p || typeof p !== 'object') continue
      const aid = feed.normalizeRssId(p.aid)
      const status = feed.normalizeRssReadAction(p.status)
      const rev = typeof p.rev === 'number' && p.rev >= 1 ? Math.floor(p.rev) : 1
      const offset = typeof p.offset === 'number' && p.offset >= 0 ? Math.floor(p.offset) : 0
      if (!aid || !status) continue
      out.pendingReads.push({
        id: typeof p.id === 'string' ? p.id : '',
        aid: aid,
        rev: rev,
        offset: offset,
        status: status,
        at: typeof p.at === 'number' ? p.at : 0
      })
    }
  }
  return out
}

function readRssPrefs(cb) {
  const store = kv()
  if (!store) {
    if (cb) cb(defaultRssPrefs())
    return
  }
  store.init(() => {
    let prefs = defaultRssPrefs()
    try {
      prefs = normalizeRssPrefs(store.get(RSS_PREFS_KEY, null))
    } catch (e) {
      prefs = defaultRssPrefs()
    }
    if (cb) cb(prefs)
  })
}

function saveRssPrefs(patch, cb) {
  const store = kv()
  if (!store) {
    if (cb) cb(false)
    return
  }
  store.init(() => {
    const cur = normalizeRssPrefs(store.get(RSS_PREFS_KEY, null))
    const p = patch && typeof patch === 'object' ? patch : {}
    if (p.fontSize !== undefined) cur.fontSize = p.fontSize === 20 ? 20 : 16
    if (p.lastFilter !== undefined) cur.lastFilter = feed.normalizeRssFilter(p.lastFilter) || 'unread'
    if (p.lastFid !== undefined) cur.lastFid = feed.normalizeRssId(p.lastFid)
    if (p.lastPage !== undefined) cur.lastPage = typeof p.lastPage === 'number' && p.lastPage >= 1 ? Math.floor(p.lastPage) : 1
    if (p.lastAid !== undefined) cur.lastAid = feed.normalizeRssId(p.lastAid)
    if (p.lastOffset !== undefined) cur.lastOffset = typeof p.lastOffset === 'number' && p.lastOffset >= 0 ? Math.floor(p.lastOffset) : 0
    store.set(RSS_PREFS_KEY, cur)
    store.flush()
    if (cb) cb(true)
  })
}

function enqueuePendingRead(entry, cb) {
  const aid = feed.normalizeRssId(entry && entry.aid)
  const status = feed.normalizeRssReadAction(entry && entry.status)
  if (!aid || !status) {
    if (cb) cb(false)
    return
  }
  const rev = typeof entry.rev === 'number' && entry.rev >= 1 ? Math.floor(entry.rev) : 1
  const offset = typeof entry.offset === 'number' && entry.offset >= 0 ? Math.floor(entry.offset) : 0
  const id = typeof entry.id === 'string' && entry.id ? entry.id : feed.makeId('fd')
  const store = kv()
  if (!store) {
    if (cb) cb(false)
    return
  }
  store.init(() => {
    const cur = normalizeRssPrefs(store.get(RSS_PREFS_KEY, null))
    // 同一篇文章仅保留最新一条待同步记录；read 不被 progress/excerpt 降级。
    const next = []
    let prevStatus = ''
    for (let i = 0; i < cur.pendingReads.length; i++) {
      const old = cur.pendingReads[i]
      if (old.aid === aid) {
        prevStatus = old.status
        continue
      }
      next.push(old)
    }
    const finalStatus = prevStatus === 'read' ? 'read' : (prevStatus === 'excerpt' && status === 'progress' ? 'excerpt' : status)
    next.push({ id: id, aid: aid, rev: rev, offset: offset, status: finalStatus, at: Date.now() })
    while (next.length > PENDING_READ_MAX) next.shift()
    cur.pendingReads = next
    store.set(RSS_PREFS_KEY, cur)
    store.flush()
    if (cb) cb(true)
  })
}

function ackPendingRead(ack, cb) {
  const store = kv()
  if (!store || !ack) {
    if (cb) cb(false)
    return
  }
  const aid = feed.normalizeRssId(ack.aid)
  const id = typeof ack.id === 'string' ? ack.id : ''
  store.init(() => {
    const cur = normalizeRssPrefs(store.get(RSS_PREFS_KEY, null))
    const next = []
    let removed = false
    for (let i = 0; i < cur.pendingReads.length; i++) {
      const item = cur.pendingReads[i]
      const matchId = id && item.id === id
      // 同文章的旧 ACK 不能清掉后来入队的新进度，只兼容旧存档中无 ID 的记录。
      const matchAid = !item.id && aid && item.aid === aid && item.rev <= (ack.rev || item.rev)
      if (matchId || matchAid) {
        removed = true
        continue
      }
      next.push(item)
    }
    if (removed) {
      cur.pendingReads = next
      store.set(RSS_PREFS_KEY, cur)
      store.flush()
    }
    if (cb) cb(removed)
  })
}

const RSS_META_URI = FEED_DIR + '/rss_meta.json'
const RSS_OFFLINE_INDEX_URI = FEED_DIR + '/rss_offline_idx.json'

function readRssMeta(cb) {
  readJsonFile(RSS_META_URI, (raw) => {
    if (!raw || raw.ok !== true) {
      if (cb) cb(null)
      return
    }
    const synthetic = {
      app: feed.APP_ID,
      v: feed.VERSION,
      type: feed.TYPES.RSS_FEEDS_RES,
      id: CACHE_ID,
      ok: true,
      fetchedAt: raw.fetchedAt,
      cached: raw.cached === true,
      totalUnread: raw.totalUnread,
      feeds: raw.feeds,
      items: raw.items
    }
    const checked = feed.validateRssFeedsRes(synthetic)
    if (!checked.ok || !checked.res.ok) {
      if (cb) cb(null)
      return
    }
    const res = checked.res
    res.savedAt = typeof raw.savedAt === 'number' ? raw.savedAt : 0
    if (cb) cb(res)
  })
}

function saveRssMeta(res, cb) {
  if (!res || res.ok !== true) {
    if (cb) cb(false)
    return false
  }
  const rec = {
    ok: true,
    fetchedAt: res.fetchedAt,
    cached: res.cached === true,
    totalUnread: res.totalUnread || 0,
    feeds: Array.isArray(res.feeds) ? res.feeds.slice(0, feed.MAX_RSS_FEEDS) : [],
    items: Array.isArray(res.items) ? res.items.slice(0, feed.RSS_BATCH_SIZE) : [],
    savedAt: Date.now()
  }
  writeJsonFile(RSS_META_URI, rec, cb)
  return true
}

function rssListKey(filter, fid) {
  const f = feed.normalizeRssFilter(filter) || 'unread'
  return f === 'feed' ? 'feed_' + safeFileKey(fid) : f
}

function rssListUri(key) {
  return FEED_DIR + '/rss_list_' + safeFileKey(key) + '.json'
}

function readRssList(filter, fid, cb) {
  const key = rssListKey(filter, fid)
  readJsonFile(rssListUri(key), (raw) => {
    if (!raw || raw.ok !== true) {
      if (cb) cb(null)
      return
    }
    if (cb) cb(raw)
  })
}

function saveRssList(filter, fid, res, cb) {
  if (!res || res.ok !== true) {
    if (cb) cb(false)
    return false
  }
  const key = rssListKey(filter, fid)
  const rec = {
    ok: true,
    filter: res.filter,
    fid: res.fid || '',
    page: res.page || 1,
    pageCount: res.pageCount || 1,
    total: res.total || 0,
    fetchedAt: res.fetchedAt,
    cached: res.cached === true,
    items: Array.isArray(res.items) ? res.items.slice(0, feed.MAX_RSS_LIST_ITEMS) : [],
    savedAt: Date.now()
  }
  writeJsonFile(rssListUri(key), rec, (written) => {
    if (!written) {
      if (cb) cb(false)
      return
    }
    // 列表缓存按最近使用淘汰，防止按 fid 维度的文件无限累积
    const store = kv()
    if (!store) {
      if (cb) cb(true)
      return
    }
    store.init(() => {
      const meta = normalizeRssPrefs(store.get(RSS_PREFS_KEY, null))
      const keys = [key]
      for (let i = 0; i < meta.rssListKeys.length; i++) {
        if (meta.rssListKeys[i] !== key) keys.push(meta.rssListKeys[i])
      }
      while (keys.length > RSS_LIST_CACHE_MAX) {
        const evicted = keys.pop()
        if (evicted && evicted !== key) removeFileQuiet(rssListUri(evicted))
      }
      meta.rssListKeys = keys
      store.set(RSS_PREFS_KEY, meta)
      store.flush()
      if (cb) cb(true)
    })
  })
  return true
}

function rssBodyUri(aid) {
  return FEED_DIR + '/rss_body_' + safeFileKey(aid) + '.json'
}

function totalPagesBytes(pages) {
  let sum = 0
  if (!Array.isArray(pages)) return 0
  for (let i = 0; i < pages.length; i++) {
    sum += feed.jsonContentBytes(pages[i] && pages[i].text ? pages[i].text : '')
  }
  return sum
}

/** 选出围绕 activePage 的最多 3 个连续页（按 page 升序）。 */
export function selectThreeConsecutivePages(pages, activePage) {
  if (!Array.isArray(pages) || !pages.length) return []
  const sorted = pages.slice().sort((a, b) => a.page - b.page)
  const dedup = []
  for (let i = 0; i < sorted.length; i++) {
    const p = sorted[i]
    if (!p || typeof p.page !== 'number' || typeof p.text !== 'string') continue
    if (dedup.length && dedup[dedup.length - 1].page === p.page) {
      dedup[dedup.length - 1] = p
    } else {
      dedup.push(p)
    }
  }
  if (dedup.length <= feed.RSS_OFFLINE_PAGES_PER_ARTICLE) return dedup
  let idx = 0
  let bestDist = Infinity
  for (let i = 0; i < dedup.length; i++) {
    const d = Math.abs(dedup[i].page - activePage)
    if (d < bestDist) {
      bestDist = d
      idx = i
    }
  }
  // 以 idx 为窗口中心，取最多 3 页；优先保留当前页及后续页
  let from = idx - 1
  if (from < 0) from = 0
  if (from + feed.RSS_OFFLINE_PAGES_PER_ARTICLE > dedup.length) {
    from = dedup.length - feed.RSS_OFFLINE_PAGES_PER_ARTICLE
  }
  return dedup.slice(from, from + feed.RSS_OFFLINE_PAGES_PER_ARTICLE)
}

/** 按总字节上限（3600 B）与文章上限（3 篇）裁剪离线索引（LRU 列表，index 0 最新）。 */
export function pruneOfflineIndex(entries, maxArticles, maxBytes) {
  const artCap = maxArticles > 0 ? maxArticles : feed.RSS_OFFLINE_ARTICLES
  const byteCap = maxBytes > 0 ? maxBytes : feed.RSS_OFFLINE_MAX_BYTES
  const kept = []
  const evicted = []
  let sum = 0
  for (let i = 0; i < entries.length; i++) {
    const e = entries[i]
    if (!e || !e.aid) continue
    const b = typeof e.bytes === 'number' && e.bytes >= 0 ? e.bytes : 0
    if (kept.length >= artCap || (sum + b > byteCap && kept.length > 0)) {
      evicted.push(e.aid)
      continue
    }
    if (sum + b > byteCap && kept.length === 0) {
      evicted.push(e.aid)
      continue
    }
    kept.push(e)
    sum += b
  }
  return { kept: kept, evicted: evicted, bytes: sum }
}

function readRssOfflineBody(aid, cb) {
  const id = feed.normalizeRssId(aid)
  if (!id) {
    if (cb) cb(null)
    return
  }
  readJsonFile(rssBodyUri(id), (raw) => {
    if (!raw || raw.aid !== id || !Array.isArray(raw.pages) || !raw.pages.length) {
      if (cb) cb(null)
      return
    }
    if (cb) cb(raw)
  })
}

function saveRssOfflineBody(meta, pages, activePage, cb) {
  const aid = feed.normalizeRssId(meta && meta.aid)
  if (!aid || !Array.isArray(pages) || !pages.length) {
    if (cb) cb(false)
    return
  }
  let sliced = selectThreeConsecutivePages(pages, activePage || 1)
  while (sliced.length > 1 && totalPagesBytes(sliced) > feed.RSS_OFFLINE_MAX_BYTES) {
    sliced.pop()
  }
  const bytes = totalPagesBytes(sliced)
  if (!sliced.length || bytes > feed.RSS_OFFLINE_MAX_BYTES) {
    if (cb) cb(false)
    return
  }
  const record = {
    aid: aid,
    title: meta.title || '',
    src: meta.src || '',
    pubAt: meta.pubAt || '',
    rev: meta.rev || 1,
    pageCount: meta.pageCount || sliced.length,
    totalChars: meta.totalChars || 0,
    truncated: meta.truncated === true,
    dictVersion: meta.dictVersion || 0,
    read: meta.read || 'unread',
    activePage: activePage || sliced[0].page,
    resumeOffset: typeof meta.resumeOffset === 'number' && meta.resumeOffset >= 0 ? Math.floor(meta.resumeOffset) : 0,
    savedAt: Date.now(),
    pages: sliced
  }
  writeJsonFile(rssBodyUri(aid), record, (written) => {
    if (!written) {
      if (cb) cb(false)
      return
    }
    readJsonFile(RSS_OFFLINE_INDEX_URI, (idxRaw) => {
      const oldList = idxRaw && Array.isArray(idxRaw.entries) ? idxRaw.entries : []
      const merged = [{ aid: aid, bytes: bytes, at: record.savedAt }]
      for (let i = 0; i < oldList.length; i++) {
        if (oldList[i] && oldList[i].aid && oldList[i].aid !== aid) merged.push(oldList[i])
      }
      const pruned = pruneOfflineIndex(merged, feed.RSS_OFFLINE_ARTICLES, feed.RSS_OFFLINE_MAX_BYTES)
      for (let i = 0; i < pruned.evicted.length; i++) {
        removeFileQuiet(rssBodyUri(pruned.evicted[i]))
      }
      writeJsonFile(RSS_OFFLINE_INDEX_URI, { entries: pruned.kept, bytes: pruned.bytes }, () => {
        if (cb) cb(true)
      })
    })
  })
}

export default {
  RSS_PREFS_KEY,
  readRssPrefs,
  saveRssPrefs,
  enqueuePendingRead,
  ackPendingRead,
  readRssMeta,
  saveRssMeta,
  readRssList,
  saveRssList,
  readRssOfflineBody,
  saveRssOfflineBody,
  selectThreeConsecutivePages,
  pruneOfflineIndex
}
