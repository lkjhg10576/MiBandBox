/**
 * 每日一言语料：包内 .txt 资源，异步读取 + 进程内缓存。
 *
 * 外置原因（计划 L4-5）：1000 条一言原本内联在 JS 里，页面首开会物化整份数组，
 * bundle 也因此变大。改为包内 .txt 后，页面按需读、只缓存一次。
 *
 * 注意：包内资源必须用 .txt —— 老版本 Vela file API 会拒绝打包的 .json。
 */
import g from './g'

const PATH = '/common/data/quotes.txt'

let cache = null
// 并发读合并：包内资源只读一次，回调派发完即释放
let inflight = null
// 非 band9 的 g.fs.readText 无超时：在途读取自带有限超时，丢失回调后派发空表并释放，后续调用可重试
let inflightTimeoutMs = 8000

/**
 * 读取全部一言
 * @param {Function} cb 回调参数为字符串数组
 */
export function load(cb) {
  if (typeof cb !== 'function') return
  if (cache) {
    cb(cache)
    return
  }
  if (inflight) {
    inflight.cbs.push(cb)
    return
  }
  const mine = { cbs: [cb], timer: null }
  mine.timer = setTimeout(() => {
    mine.timer = null
    if (inflight === mine) inflight = null
    const cbs = mine.cbs
    mine.cbs = []
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i]([])
      } catch (e) {}
    }
  }, inflightTimeoutMs)
  inflight = mine
  g.fs.readText(PATH, (text) => {
    if (mine.timer != null) {
      clearTimeout(mine.timer)
      mine.timer = null
    }
    if (inflight === mine) inflight = null
    const cbs = mine.cbs
    mine.cbs = []
    let list = []
    if (text) {
      list = String(text)
        .split('\n')
        .map((s) => s.trim())
        .filter((s) => s.length > 0)
      // 全设备统一按需读取、不持久缓存千条语料，避免在各机型常驻锁死约 260KB 内存
    }
    for (let i = 0; i < cbs.length; i++) {
      try {
        cbs[i](list)
      } catch (e) {}
    }
  })
}

/** 测试专用：收紧/放宽 in-flight 合并的超时 */
function _tuneInflight(opts) {
  if (opts && typeof opts.timeoutMs === 'number' && opts.timeoutMs >= 0) inflightTimeoutMs = opts.timeoutMs
}

export default { load, _tuneInflight }
