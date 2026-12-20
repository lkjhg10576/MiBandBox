/**
 * 全局单例时钟：把 47 个页面各自的 20s 定时器合并成 1 个。
 *
 * 页面订阅（onShow）时立刻拿到当前时间，之后每分钟变化时回调一次；
 * 无人订阅时定时器自动停止 —— 「页面隐藏后时钟还在跑」从结构上不再可能。
 *
 * 订阅表按「调用方」去重：sub(fn, owner) 对同一 owner 只保留最新一份，
 * 重复 onShow（无 onHide）时旧闭包被替换而不是叠加。pageLife 在 onShow/
 * onHide/onDestroy 统一收口，85 个 g.clock.sub 页面无需各自防重。
 */
const subs = []
let timer = null
let last = ''

function fmt(d) {
  const p = (n) => (n < 10 ? '0' + n : '' + n)
  return p(d.getHours()) + ':' + p(d.getMinutes())
}

function tick() {
  const s = fmt(new Date())
  if (s === last) return
  last = s
  subs.slice().forEach((sub) => {
    try {
      sub.fn(s)
    } catch (e) {}
  })
}

function ensureTimer() {
  if (timer == null) {
    last = fmt(new Date())
    timer = setInterval(tick, 20000)
  }
}

function stopIfIdle() {
  if (!subs.length && timer != null) {
    clearInterval(timer)
    timer = null
  }
}

export default {
  /**
   * 订阅时钟
   * @param {Function} fn 回调参数为 'HH:mm'
   * @param {Object} [owner] 同一 owner 重复订阅只保留最新一份
   */
  sub(fn, owner) {
    if (typeof fn !== 'function') return
    if (owner !== undefined && owner !== null) {
      for (let i = subs.length - 1; i >= 0; i--) {
        if (subs[i].owner === owner) subs.splice(i, 1)
      }
      subs.push({ fn, owner })
    } else {
      for (let i = 0; i < subs.length; i++) {
        if (subs[i].fn === fn) return
      }
      subs.push({ fn, owner: null })
    }
    ensureTimer()
    try {
      fn(last)
    } catch (e) {}
  },
  /**
   * 退订（无人订阅时定时器自动停）
   * @param {Function} fn
   */
  unsub(fn) {
    for (let i = subs.length - 1; i >= 0; i--) {
      if (subs[i].fn === fn) subs.splice(i, 1)
    }
    stopIfIdle()
  },
  /** 退订某 owner 的全部订阅（重复 onShow 收口用） */
  unsubOwner(owner) {
    if (owner === undefined || owner === null) return
    for (let i = subs.length - 1; i >= 0; i--) {
      if (subs[i].owner === owner) subs.splice(i, 1)
    }
    stopIfIdle()
  },
  dispose() {
    subs.length = 0
    if (timer != null) clearInterval(timer)
    timer = null
    last = ''
  },
  /** 当前订阅数（自测用） */
  count() {
    return subs.length
  }
}
