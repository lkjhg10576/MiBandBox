/**
 * 跨页面传递「来源选择」会话（热搜榜 / RSS 阅读 → 来源选择页）。
 * 基于 globalThis 会话态，零延迟、零异步等待：工具链把每页打成独立 bundle，
 * 模块级变量不跨页共享，只能挂全局（照 numInputSession.js 先例）。
 *
 * 流程：
 *   1. 主页面 push('/pages/feedsrc') 前 set({ owner, title, options, current, emptyHint })；
 *   2. 选择页 onShow get() 读会话并渲染列表；
 *   3. 选择页选中后把 picked 写回会话（set）再 g.router.back()；
 *   4. 主页面 onShow take(owner) 取出 picked 并清空（一次性，防重复消费）。
 *
 * 会话对象契约（主页面与选择页共用，勿改形状）：
 *   { owner?, title, options, current, emptyHint, picked? }
 *     owner     发起方标识（可选；传给 take(owner) 时仅匹配才取走清空，防串页）；
 *     title     选择页页头标题；
 *     options   [{ key, name, meta, ...可带额外字段 }]，key 是字符串唯一键，
 *               meta 是行右侧/下方副文本（可为空串）；
 *     current   当前项的 key（无当前项时给空串）；
 *     emptyHint options 为空时选择页的空态副文案；
 *     picked    选中后写回的 options 里的原对象（主页面据此回填）。
 */
const g =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

const KEY = '__bbFeedSourcePick'

export default {
  /** 整体写入会话（payload 不是对象则置空）；返回传入的 payload */
  set(payload) {
    g[KEY] = payload && typeof payload === 'object' ? payload : null
    return payload
  },
  /** 当前会话对象；没有则 null */
  get() {
    const v = g[KEY]
    return v && typeof v === 'object' ? v : null
  },
  /** 取走并清空（一次性消费）；传 owner 时仅匹配才消费 */
  take(owner) {
    const v = g[KEY]
    if (!v || typeof v !== 'object') {
      g[KEY] = null
      return null
    }
    if (owner && v.owner !== owner) return null
    g[KEY] = null
    return v
  },
  /** 清空会话 */
  clear() {
    g[KEY] = null
  }
}