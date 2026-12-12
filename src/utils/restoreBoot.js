/** 冷启动原子恢复：app.ux onCreate 首调，≤3072B。只用 __bb.fs 与 restoreSnapshot。 */
import { SCHEMA, SCHEMA_VERSION, PENDING_FILE, READY_FLAG_FILE, crcHex } from './restoreSnapshot.js'
import layoutFlag from './layoutFlag.js'
const R = 'internal://files/bandbox/', STORE = R + 'store.json', BAK = STORE + '.bak', PEND = R + PENDING_FILE, FLAG = R + READY_FLAG_FILE
const enc = (n) => String(n || '').replace(/[%#]/g, (c) => encodeURIComponent(c))
const rm = (fs, u, cb) => { try { fs.remove(u, () => cb()) } catch (e) { cb() } }
const clr = (fs, cb) => rm(fs, FLAG, () => rm(fs, PEND, cb))

/** 目录重写：先删旧 .txt 再逐条写；任一写失败 cb(false)，不静默推进。 */
function dir(fs, p, es, cb) {
  const uri = R + p + '/'
  try {
    fs.ensureDir(uri, () => fs.list(uri, (a) => {
      const fl = a || []
      const wr = (i) => {
        if (i >= es.length) return cb(true)
        const e = es[i]
        if (!e || !e.name) return wr(i + 1)
        fs.writeText(uri + enc(e.name) + '.txt', String(e.text || ''), (ok) => { if (!ok) return cb(false); wr(i + 1) })
      }
      const dl = (i) => {
        if (i >= fl.length) return wr(0)
        const u = fl[i] && fl[i].uri ? String(fl[i].uri) : ''
        if (u.slice(-4) !== '.txt') return dl(i + 1)
        rm(fs, u, () => dl(i + 1))
      }
      dl(0)
    }))
  } catch (e) { cb(false) }
}

function put(fs, s, d) {
  fs.readText(STORE, (old) => {
    // 失败：store 回滚、保留 flag/pending 供下次启动重试（目录整清重写，幂等），不置恢复成功
    const bad = () => { if (old == null) rm(fs, STORE, d); else fs.writeText(STORE, old, () => d()) }
    const bk = (n) => { if (old == null) return n(); fs.writeText(BAK, old, () => n()) }
    bk(() => fs.writeText(STORE, JSON.stringify(s.kv), (ok) => {
      if (!ok) return bad()
      layoutFlag.write(s.kv && s.kv.home)
      dir(fs, 'notes', s.notes, (on) => dir(fs, 'lyrics', s.lyrics, (ol) => {
        if (!on || !ol) return bad()
        clr(fs, () => rm(fs, BAK, () => { globalThis.__bbJustRestored = true; d() }))
      }))
    }))
  })
}

/** 冷启动入口：cb 必被调用且只调用一次。 */
export function begin(cb) {
  const fs = (globalThis.__bb || {}).fs
  if (!fs) { if (cb) cb(); return }
  let c = 0
  const d = () => { if (!c) { c = 1; cb() } }
  try {
    fs.exists(FLAG, (has) => {
      if (!has) return d()
      fs.readText(FLAG, (ft) => fs.readText(PEND, (t) => {
        if (t == null) return clr(fs, d)
        let s, f
        try { s = JSON.parse(t) } catch (e) {}
        try { f = JSON.parse(ft) } catch (e) {}
        if (!f || !f.crc || typeof f.crc !== 'string' || !s || typeof s !== 'object' || s.schema !== SCHEMA ||
            s.schemaVersion !== SCHEMA_VERSION || !s.kv || typeof s.kv !== 'object' || Array.isArray(s.kv) ||
            !Array.isArray(s.notes) || !Array.isArray(s.lyrics) || crcHex(t) !== f.crc.toLowerCase()) return clr(fs, d)
        put(fs, s, d)
      }))
    })
  } catch (e) { d() }
}

export default { begin }
