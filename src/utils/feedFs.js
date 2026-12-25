/**
 * 信息流文件缓存工具（g.fs JSON 读写，仅 hotCache / rssCache 共用）。
 */
import g from './g'

export const FEED_DIR = 'internal://files/bandbox/feed'

function fsApi() {
  return g && g.fs ? g.fs : null
}

function safeFileKey(raw) {
  const s = String(raw == null ? '' : raw)
  let out = ''
  for (let i = 0; i < s.length && out.length < 48; i++) {
    const c = s.charAt(i)
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c === '_' || c === '-') {
      out += c
    } else {
      out += '_'
    }
  }
  return out || 'default'
}

function readJsonFile(uri, cb) {
  const fs = fsApi()
  if (!fs || typeof fs.readText !== 'function') {
    if (cb) cb(null)
    return
  }
  fs.readText(uri, (text, code) => {
    if (code || !text) {
      if (cb) cb(null)
      return
    }
    let parsed = null
    try {
      parsed = JSON.parse(String(text))
    } catch (e) {
      parsed = null
    }
    if (cb) cb(parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null)
  })
}

function writeJsonFile(uri, obj, cb) {
  const fs = fsApi()
  if (!fs || typeof fs.writeText !== 'function') {
    if (cb) cb(false)
    return
  }
  let text = ''
  try {
    text = JSON.stringify(obj)
  } catch (e) {
    if (cb) cb(false)
    return
  }
  const doWrite = () => {
    fs.writeText(uri, text, (ok) => {
      if (cb) cb(!!ok)
    })
  }
  if (typeof fs.ensureDir === 'function') {
    fs.ensureDir(FEED_DIR, () => doWrite())
  } else {
    doWrite()
  }
}

function removeFileQuiet(uri) {
  const fs = fsApi()
  if (fs && typeof fs.remove === 'function') {
    try {
      fs.remove(uri, () => {})
    } catch (e) {}
  }
}

export { fsApi, safeFileKey, readJsonFile, writeJsonFile, removeFileQuiet }
export default { FEED_DIR, fsApi, safeFileKey, readJsonFile, writeJsonFile, removeFileQuiet }
