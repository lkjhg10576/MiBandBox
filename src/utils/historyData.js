/**
 * 史载今日数据：按月拆分的包内 .txt 资源 + 小知识池。
 *
 * 外置原因（计划 L4-5）：原来 366 天的史实整份内联在 JS 里，
 * 页面首开会把整份数据物化进内存，bundle 也因此很大。
 * 现在按月读取（一次只读当月，约 8 KB），进程内以容量 3 的 LRU 缓存最近访问月份。
 *
 * 注意：包内资源必须用 .txt（老版本 Vela file API 会拒绝打包的 .json）。
 */
import g from './g'
import { tags, keyOf, normalizeItem, pickFrom, hashOf } from './historyPure'

const DIR = '/common/data/history/'
const TIPS_PATH = DIR + 'tips.txt'
const MAX_MONTHS = 1

// 已加载的月份缓存：{ '01.txt': { '01-01': [...] } }，按最近使用顺序记键
const months = {}
const monthOrder = []
// 读盘在途：同一月份/小知识池的并发调用共享同一次读取，回调派发完即释放
const monthInflight = new Map()
let tips = null
let tipsInflight = null
// 非 band9 的 g.fs.readText 无超时：在途 entry 自带有限超时，丢失回调后派发空表并释放，后续调用可重试
let inflightTimeoutMs = 8000

function touchMonth(name) {
  const idx = monthOrder.indexOf(name)
  if (idx >= 0) monthOrder.splice(idx, 1)
  monthOrder.push(name)
}

function putMonth(name, obj) {
  months[name] = obj
  touchMonth(name)
  while (monthOrder.length > MAX_MONTHS) {
    const oldest = monthOrder.shift()
    if (oldest !== undefined) delete months[oldest]
  }
}

function parseMonth(text) {
  if (!text) return {}
  try {
    const obj = JSON.parse(text)
    return obj && typeof obj === 'object' ? obj : {}
  } catch (e) {
    return {}
  }
}

function loadTips(cb) {
  if (tips) {
    cb(tips)
    return
  }
  if (tipsInflight) {
    tipsInflight.cbs.push(cb)
    return
  }
  const mine = { cbs: [cb], timer: null }
  mine.timer = setTimeout(() => {
    mine.timer = null
    if (tipsInflight !== mine) return
    tipsInflight = null
    const cbs = mine.cbs
    mine.cbs = []
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i]([])
      } catch (e) {}
    }
  }, inflightTimeoutMs)
  tipsInflight = mine
  g.fs.readText(TIPS_PATH, (text) => {
    if (mine.timer != null) {
      clearTimeout(mine.timer)
      mine.timer = null
    }
    if (tipsInflight === mine) tipsInflight = null
    const cbs = mine.cbs
    mine.cbs = []
    let arr = []
    try {
      const parsed = JSON.parse(text || '[]')
      arr = Array.isArray(parsed) ? parsed : []
    } catch (e) {
      arr = []
    }
    // 小知识池按需读取、不持久缓存全量数组，减少常驻内存占用
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i](arr)
      } catch (e) {}
    }
  })
}

/**
 * 取某天的史实条目（异步：按月读盘，LRU 缓存最多 3 个月）
 * @param {Number} month 1..12
 * @param {Number} day 1..31
 * @param {Function} cb 回调参数为条目数组
 */
export function getByDate(month, day, cb) {
  const m = Number(month)
  const name = (m < 10 ? '0' + m : '' + m) + '.txt'
  if (months[name]) {
    touchMonth(name)
    cb(pickFrom(months[name], m, day))
    return
  }
  if (monthInflight.has(name)) {
    monthInflight.get(name).cbs.push({ cb, m, day })
    return
  }
  const mine = { cbs: [{ cb, m, day }], timer: null }
  mine.timer = setTimeout(() => {
    mine.timer = null
    if (monthInflight.get(name) !== mine) return
    monthInflight.delete(name)
    const cbs = mine.cbs
    mine.cbs = []
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i].cb([])
      } catch (e) {}
    }
  }, inflightTimeoutMs)
  monthInflight.set(name, mine)
  g.fs.readText(DIR + name, (text) => {
    if (mine.timer != null) {
      clearTimeout(mine.timer)
      mine.timer = null
    }
    if (monthInflight.get(name) === mine) monthInflight.delete(name)
    const cbs = mine.cbs
    mine.cbs = []
    const parsed = parseMonth(text)
    putMonth(name, parsed)
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i].cb(pickFrom(parsed, cbs[i].m, cbs[i].day))
      } catch (e) {}
    }
  })
}

/**
 * 当天的两条小知识（互不相同）
 * @param {Number} month
 * @param {Number} day
 * @param {Function} cb 回调参数为字符串数组
 */
export function tipOfDay(month, day, cb) {
  loadTips((pool) => {
    const n = pool.length
    if (!n) {
      cb([])
      return
    }
    const h = hashOf(month, day)
    const i1 = h % n
    let i2 = Math.floor(h / n) % n
    if (i2 === i1) i2 = (i2 + 1) % n
    cb([pool[i1], pool[i2]])
  })
}

/**
 * 全量小知识池（「每日新知」页用）
 * @param {Function} cb 回调参数为字符串数组
 */
export function allTips(cb) {
  loadTips((pool) => cb(pool))
}

export { tags, keyOf, normalizeItem, pickFrom, hashOf }

/** 测试专用：收紧/放宽 in-flight 合并的超时 */
function _tuneInflight(opts) {
  if (opts && typeof opts.timeoutMs === 'number' && opts.timeoutMs >= 0) inflightTimeoutMs = opts.timeoutMs
}

export default { getByDate, tipOfDay, allTips, keyOf, tags, normalizeItem, pickFrom, hashOf, _tuneInflight }
