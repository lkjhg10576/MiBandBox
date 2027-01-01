// 日历页只读应用级收件箱持有的缓存，页面 bundle 不重复打包文件与互联逻辑。
import g from './g'

export default {
  month(year, index) {
    const store = g.pushInbox && g.pushInbox.holidays
    return store ? store.month(year, index) : {}
  },
  subscribe(fn) {
    const store = g.pushInbox && g.pushInbox.holidays
    return store ? store.subscribe(fn) : () => {}
  }
}
