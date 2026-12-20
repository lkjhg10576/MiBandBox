/**
 * 热搜榜缓存：KV 存轻量元数据 + 选中平台；g.fs 存最近 3 个平台榜单正文。
 */
import g from './g'
import feed from './hotProtocol.js'
import { FEED_DIR, safeFileKey, readJsonFile, writeJsonFile, removeFileQuiet } from './feedFs.js'

const HOT_META_KEY = 'feedHotMeta'
const HOT_CACHE_MAX = 3
const CACHE_ID = 'fd-cache'

function kv() {
  return g.kv
}

function defaultHotMeta() {
  return { selected: '', platforms: [], cachedIds: [], savedAt: 0 }
}

function normalizeHotMeta(raw) {
  const out = defaultHotMeta()
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return out
  const sel = feed.normalizePlatformId(raw.selected)
  if (sel) out.selected = sel
  if (Array.isArray(raw.platforms)) {
    for (let i = 0; i < raw.platforms.length && out.platforms.length < feed.MAX_HOT_PLATFORMS; i++) {
      const p = raw.platforms[i]
      if (!p || typeof p !== 'object') continue
      const id = feed.normalizePlatformId(p.id)
      const name = typeof p.name === 'string' ? p.name : ''
      if (id && name) out.platforms.push({ id: id, name: name })
    }
  }
  if (Array.isArray(raw.cachedIds)) {
    for (let i = 0; i < raw.cachedIds.length; i++) {
      const id = feed.normalizePlatformId(raw.cachedIds[i])
      if (id && out.cachedIds.indexOf(id) < 0) out.cachedIds.push(id)
    }
  }
  if (typeof raw.savedAt === 'number' && raw.savedAt > 0) out.savedAt = raw.savedAt
  return out
}

function readHotMeta(cb) {
  const store = kv()
  if (!store) {
    if (cb) cb(defaultHotMeta())
    return
  }
  store.init(() => {
    let meta = defaultHotMeta()
    try {
      meta = normalizeHotMeta(store.get(HOT_META_KEY, null))
    } catch (e) {
      meta = defaultHotMeta()
    }
    if (cb) cb(meta)
  })
}

function saveHotSelected(platform, cb) {
  const pid = feed.normalizePlatformId(platform)
  const store = kv()
  if (!store || !pid) {
    if (cb) cb(false)
    return
  }
  store.init(() => {
    const meta = normalizeHotMeta(store.get(HOT_META_KEY, null))
    meta.selected = pid
    meta.savedAt = Date.now()
    store.set(HOT_META_KEY, meta)
    store.flush()
    if (cb) cb(true)
  })
}

function updateHotPlatforms(platforms, cb) {
  const store = kv()
  if (!store || !Array.isArray(platforms) || !platforms.length) {
    if (cb) cb(false)
    return
  }
  store.init(() => {
    const meta = normalizeHotMeta(store.get(HOT_META_KEY, null))
    const clean = []
    for (let i = 0; i < platforms.length && clean.length < feed.MAX_HOT_PLATFORMS; i++) {
      const p = platforms[i]
      if (!p || typeof p !== 'object') continue
      const id = feed.normalizePlatformId(p.id)
      const name = typeof p.name === 'string' ? p.name : ''
      if (id && name) clean.push({ id: id, name: name })
    }
    if (!clean.length) {
      if (cb) cb(false)
      return
    }
    meta.platforms = clean
    meta.savedAt = Date.now()
    // 如果当前选中的平台已被手机关闭，自动切到第一个启用平台
    let found = false
    for (let i = 0; i < clean.length; i++) {
      if (clean[i].id === meta.selected) { found = true; break }
    }
    if (!found) meta.selected = clean[0].id
    store.set(HOT_META_KEY, meta)
    store.flush()
    if (cb) cb(true)
  })
}

function hotFileUri(platform) {
  return FEED_DIR + '/hot_' + safeFileKey(platform) + '.json'
}

function readHot(platform, cb) {
  const pid = feed.normalizePlatformId(platform)
  if (!pid) {
    if (cb) cb(null)
    return
  }
  readJsonFile(hotFileUri(pid), (raw) => {
    if (!raw || raw.ok !== true) {
      if (cb) cb(null)
      return
    }
    const synthetic = {
      app: feed.APP_ID,
      v: feed.VERSION,
      type: feed.TYPES.HOT_RES,
      id: CACHE_ID,
      ok: true,
      platform: raw.platform,
      name: raw.name,
      src: raw.src,
      fetchedAt: raw.fetchedAt,
      cached: raw.cached === true,
      platforms: raw.platforms,
      items: raw.items
    }
    const checked = feed.validateHotRes(synthetic)
    if (!checked.ok || !checked.res.ok) {
      if (cb) cb(null)
      return
    }
    const res = checked.res
    res.savedAt = typeof raw.savedAt === 'number' && raw.savedAt > 0 ? raw.savedAt : 0
    if (cb) cb(res)
  })
}

function saveHot(res, cb) {
  if (!res) {
    if (cb) cb(false)
    return false
  }
  const hasPlatforms = Array.isArray(res.platforms) && res.platforms.length > 0
  if (res.ok !== true || !Array.isArray(res.items) || !res.items.length) {
    if (hasPlatforms) updateHotPlatforms(res.platforms, cb)
    else if (cb) cb(false)
    return false
  }
  const pid = feed.normalizePlatformId(res.platform)
  if (!pid) {
    if (cb) cb(false)
    return false
  }
  const now = Date.now()
  const rec = {
    ok: true,
    platform: pid,
    name: res.name,
    src: res.src,
    fetchedAt: res.fetchedAt,
    cached: res.cached === true,
    platforms: hasPlatforms ? res.platforms : [],
    items: res.items.slice(0, feed.MAX_HOT_ITEMS),
    savedAt: now
  }
  writeJsonFile(hotFileUri(pid), rec, (written) => {
    const store = kv()
    if (!store) {
      if (cb) cb(written)
      return
    }
    store.init(() => {
      const meta = normalizeHotMeta(store.get(HOT_META_KEY, null))
      if (hasPlatforms) {
        meta.platforms = rec.platforms
        let found = false
        for (let i = 0; i < rec.platforms.length; i++) {
          if (rec.platforms[i].id === meta.selected) { found = true; break }
        }
        if (!found && rec.platforms.length) meta.selected = rec.platforms[0].id
      }
      if (!meta.selected) meta.selected = pid
      const nextIds = [pid]
      for (let i = 0; i < meta.cachedIds.length; i++) {
        if (meta.cachedIds[i] !== pid) nextIds.push(meta.cachedIds[i])
      }
      while (nextIds.length > HOT_CACHE_MAX) {
        const evicted = nextIds.pop()
        if (evicted && evicted !== pid) removeFileQuiet(hotFileUri(evicted))
      }
      meta.cachedIds = nextIds
      meta.savedAt = now
      store.set(HOT_META_KEY, meta)
      store.flush()
      if (cb) cb(written)
    })
  })
  return true
}

export default {
  HOT_META_KEY,
  readHotMeta,
  saveHotSelected,
  updateHotPlatforms,
  readHot,
  saveHot
}
