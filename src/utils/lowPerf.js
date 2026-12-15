/**
 * 全局「低性能模式」开关（流畅模式）：
 *   - true  = 隐藏氛围光 PNG 底图，并将玻璃卡片底色切换为不透明深蓝实色（#141C2E / #162442），
 *             彻底消除透明合成与渐变开销；
 *   - false = 完整保留伪毛玻璃卡片样式与氛围光背景。
 *
 * 默认值按设备档位判定：低配机型（band9，Vela 4）默认开启，其余机型默认关闭。
 * 存 KV 键 'lowPerf'（true/false）；未设置时退回设备默认。
 * 挂在 global.__bb.lowPerf（src/global.js），供首页、GlowBg 与子页零副本共享。
 */
import kv from './kv'
import { PROFILE } from '../common/layout.js'

const KEY = 'lowPerf'
const subs = []

function isDefaultOn() {
  return PROFILE === 'band9'
}

function peek() {
  const raw = kv.get(KEY)
  return raw === undefined ? isDefaultOn() : raw === true
}

function notify() {
  const val = peek()
  subs.slice().forEach((fn) => {
    try {
      fn(val)
    } catch (e) {}
  })
}

function read(cb) {
  if (typeof cb !== 'function') return
  kv.init(() => {
    cb(peek())
  })
}

function set(on, cb) {
  kv.init(() => {
    const val = on === true
    kv.set(KEY, val)
    kv.flush()
    notify()
    if (typeof cb === 'function') cb(val)
  })
}

function toggle(cb) {
  kv.init(() => {
    const next = !peek()
    kv.set(KEY, next)
    kv.flush()
    notify()
    if (typeof cb === 'function') cb(next)
  })
}

function sub(fn) {
  if (typeof fn !== 'function') return
  if (subs.indexOf(fn) < 0) subs.push(fn)
  try {
    fn(peek())
  } catch (e) {}
}

function unsub(fn) {
  const i = subs.indexOf(fn)
  if (i >= 0) subs.splice(i, 1)
}

function dispose() {
  subs.length = 0
}

export { KEY, isDefaultOn, peek, read, set, toggle, sub, unsub, notify, dispose }
export default { KEY, isDefaultOn, peek, read, set, toggle, sub, unsub, notify, dispose }
