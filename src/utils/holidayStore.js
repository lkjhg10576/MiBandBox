// 只在应用级收件箱加载。首次收到推送或打开日历才读盘，独立缓存不进入用户备份。
// 线上和磁盘都按 YYYY-MM 存 [带符号的日号, 节名]；负数为补班，空数组是确认无节假日。
import g from './g'

const DIR = 'internal://files/bandbox'
const FILE = DIR + '/holidays.json'

function monthNumber(key) {
  return Number(key.slice(0, 4)) * 12 + Number(key.slice(5))
}

function valid(months) {
  if (!months || typeof months !== 'object' || Array.isArray(months)) return false
  const keys = Object.keys(months)
  if (!keys.length || keys.length > 3) return false
  for (let i = 0; i < keys.length; i++) {
    const key = keys[i]
    if (!/^20[0-9]{2}-(0[1-9]|1[0-2])$/.test(key)) return false
    const rows = months[key]
    if (!Array.isArray(rows) || rows.length > 31) return false
    const last = new Date(Number(key.slice(0, 4)), Number(key.slice(5)), 0).getDate()
    const seen = {}
    for (let j = 0; j < rows.length; j++) {
      const row = rows[j]
      if (!Array.isArray(row) || row.length !== 2 || typeof row[0] !== 'number') return false
      const day = Math.abs(row[0])
      if (day < 1 || day > last || day % 1 || seen[day]) return false
      if (typeof row[1] !== 'string' || !/^[一-龥、]{1,10}$/.test(row[1])) return false
      seen[day] = true
    }
  }
  keys.sort()
  return monthNumber(keys[keys.length - 1]) - monthNumber(keys[0]) <= 2
}

let saved = null
let listener = null
let pending = null
let active = null

function notify() {
  try { if (listener) listener() } catch (e) {}
}

// 读旧缓存和新推送串行，避免慢读回调把日历刷回旧内容。只留最新一份待写快照。
function run() {
  if (active || !g.fs) return
  const job = {}
  function finish() {
    clearTimeout(job.timer)
    active = null
    if (pending) run()
  }
  if (saved && !pending) return
  active = job
  job.timer = setTimeout(() => {
    if (active !== job) return
    if (!saved) saved = {}
    finish()
  }, 8500)
  if (!saved) {
    g.fs.readText(FILE, (text) => {
      if (active !== job) return
      let old
      try { if (text && text.length <= 2048) old = JSON.parse(text) } catch (e) {}
      saved = valid(old) ? old : {}
      if (old === saved) notify()
      finish()
    })
    return
  }
  const frame = pending
  pending = null
  const next = frame.months
  // 跨年只拉到一侧时保留窗口内另一侧的旧值，整月同步可以显式清空。
  const incoming = Object.keys(next)
  const oldKeys = Object.keys(saved)
  for (let i = 0; i < oldKeys.length; i++) {
    const key = oldKeys[i]
    if (!next[key] && incoming.every(k => Math.abs(monthNumber(key) - monthNumber(k)) <= 2)) {
      next[key] = saved[key]
      incoming.push(key)
    }
  }
  const value = JSON.stringify(next)
  if (value === JSON.stringify(saved)) {
    frame.ack()
    finish()
    return
  }
  g.fs.ensureDir(DIR, () => {
    if (active !== job) return
    g.fs.writeText(FILE, value, (ok) => {
      if (active !== job) return
      if (ok) {
        saved = next
        frame.ack()
        notify()
      }
      finish()
    })
  })
}

function accept(obj, ack) {
  if (obj.v !== 1 || obj.type !== 'sync' || typeof obj.id !== 'string' ||
      !/^[A-Za-z0-9_.:-]{1,48}$/.test(obj.id) || !valid(obj.months)) return
  pending = { months: obj.months, ack }
  run()
}

function subscribe(fn) {
  listener = fn
  run()
  return () => { if (listener === fn) listener = null }
}

function month(year, index) {
  const rows = saved && saved[year + '-' + (index < 9 ? '0' : '') + (index + 1)]
  const result = {}
  if (rows) {
    for (let i = 0; i < rows.length; i++) {
      const row = rows[i]
      result[Math.abs(row[0])] = { name: row[1], work: row[0] < 0 }
    }
  }
  return result
}

function dispose() {
  if (active) clearTimeout(active.timer)
  listener = pending = active = saved = null
}

export default { accept, subscribe, month, dispose }
