/**
 * QA 直达钩子 —— 让测试台用「写一个 JSON 文件」直接打开任意已登记路由。
 *
 * 为什么需要它：Vela 模拟器没有深链（无法用 am start 的 intent extra 指定快应用路由），
 * 滚动通道基本失效（sendMouse 位移被吞），首页深层工具只能靠改 KV pinApps 分批点。
 * 有了这个钩子，测试台逐路由只需：写 internal://files/bandbox/qa/route.json →
 * 回到首页触发 onShow → 钩子读到并跳过去，全程不依赖滚动与坐标。
 *
 * 契约（tools/circle-shoot.py / tools/circle-routes.mjs 依赖，勿改）：
 *   - 文件内容 { uri, params }；uri 必须是 src/manifest.json 里登记的路由；
 *   - 读到且合法：**先删文件（一次性），再 router.push(uri, params)**；
 *   - 读不到 / 解析失败 / 路由未登记：什么都不做。
 *
 * 对真实用户零影响：没有这个文件就是一次几十字节的失败读取。
 * 文件白名单与 manifest 的 router.pages 同步由 `node tools/circle-routes.mjs --check`
 * 负责（manifest ↔ circle-routes.json ↔ 本文件的 ROUTES 三向对齐）。
 */
import g from './g'

const PATH = 'internal://files/bandbox/qa/route.json'
// 回执：钩子确实消费了标记并 push 了哪个 uri。测试台据此核对「钩子没有推错/残留」，
// 避免把别的页面当目标页记 OK。仅 QA 标记存在时才会写。
const LAST = 'internal://files/bandbox/qa/last.txt'

/** 与 src/manifest.json 的 router.pages 一一对应（顺序同 manifest）。 */
const ROUTES = [
  'pages/home',
  'pages/set',
  'pages/set/transfer',
  'pages/hset',
  'pages/toolcat',
  'pages/toolact',
  'pages/toolfav',
  'pages/toolhide',
  'pages/about',
  'pages/calculator',
  'pages/notebook/list',
  'pages/notebook/show',
  'pages/notebook/edit',
  'pages/notebook/rename',
  'pages/fluorescence',
  'pages/fluorescence/play',
  'pages/daysmatter/list',
  'pages/daysmatter/edit',
  'pages/daysmatter/inputdate',
  'pages/calendar',
  'pages/sentence',
  'pages/sentence/fav',
  'pages/password',
  'pages/passwordDetail',
  'pages/answer',
  'pages/answer/a1',
  'pages/vibrate',
  'pages/time',
  'pages/storage',
  'pages/fish',
  'pages/display',
  'pages/flashlight',
  'pages/cpsTest',
  'pages/diet',
  'pages/random',
  'pages/lightRandom',
  'pages/system',
  'pages/performance',
  'pages/PFinfo',
  'pages/history',
  'pages/dailytip',
  'pages/scoreboard',
  'pages/morseCode',
  'pages/wasteSorting',
  'pages/qrcode',
  'pages/qrcode/show',
  'pages/qrcode/wifi',
  'pages/qrcode/fav',
  'pages/marquee',
  'pages/marqueeSet',
  'pages/textShow',
  'pages/num',
  'pages/lylist',
  'pages/lyrics/edit',
  'pages/lyrics/show',
  'pages/lyrics/showmode',
  'pages/lyrics/word',
  'pages/input',
  'pages/numinput',
  'pages/otp/list',
  'pages/otp/detail',
  'pages/otp/edit',
  'pages/otp/settings',
  'pages/level',
  'pages/unitconvert',
  'pages/unitconvert/convert',
  'pages/unitconvert/radix',
  'pages/metronome',
  'pages/tapTempo',
  'pages/datecalc',
  'pages/counter',
  'pages/motion',
  'pages/motion/gun',
  'pages/motion/hoop',
  'pages/cubeTimer',
  'pages/colorcard',
  'pages/colorcard/view',
  'pages/colorpick',
  'pages/colorpick/preset',
  'pages/companion',
  'pages/companion/clock',
  'pages/timezone',
  'pages/habit/list',
  'pages/habit/edit',
  'pages/reaction',
  'pages/kinship',
  'pages/remote',
  'pages/quickctl',
  'pages/clipboard',
  'pages/clipboard/show',
  'pages/backup',
  'pages/ledger',
  'pages/stock',
  'pages/stock/detail',
  'pages/exchange',
  'pages/hot',
  'pages/rss/list',
  'pages/rss/read',
  'pages/feedsrc'
]

function parse(text) {
  try {
    return JSON.parse(String(text))
  } catch (e) {
    return null
  }
}

function writeLast(fs, uri) {
  try {
    fs.writeText(LAST, uri, function () {})
  } catch (e) {}
}

function go(uri, params, fs, session) {
  const router = g.router
  if (!router || typeof router.push !== 'function') return
  // 会话态详情页（otp/detail、otp/edit）只读 globalThis 上的跨页会话，
  // {uri, params} 注入不进去；测试台可带可选 session 字段借这里注入（真实用户不会写这个文件）。
  const root = typeof globalThis !== 'undefined' ? globalThis : (typeof global !== 'undefined' ? global : null)
  if (session && root) {
    const s = {}
    if (session.otpCurrentId != null) s.currentId = String(session.otpCurrentId)
    if (session.otpEditId != null) s.editId = String(session.otpEditId)
    if (Object.keys(s).length) root.__bandboxOtpSession = s
  }
  // 回执先写：即便这次 push 在转场里被丢弃，测试台也能知道「钩子消费过标记」，
  // 配合 moved≈0 的到达判据区分「钩子没跑」与「钩子跑了但没推成功」。
  writeLast(fs, uri)
  try {
    router.push(uri, params)
  } catch (e) {}
}

/**
 * 跳转要错开 onShow 的渲染节拍：onShow 里立即 push 在「返回首页」的过渡期会被
 * 运行时静默丢弃（标记已删、画面没动，实测还会同步抛错），所以延后到转场结束再推。
 */
function goLater(uri, params, fs, session) {
  setTimeout(() => {
    go(uri, params, fs, session)
  }, 350)
}

/**
 * 读一次 QA 路由标记。由 home.ux 的 onShow 调用。
 * 读到并合法就删标记再跳转；其余情况静默返回。
 */
export function apply() {
  const fs = g.fs
  if (!fs || typeof fs.readText !== 'function') return
  fs.readText(PATH, (text, code) => {
    if (code || !text) return
    const obj = parse(text)
    if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return
    let uri = typeof obj.uri === 'string' ? obj.uri : ''
    // manifest 的键没有前导斜杠（pages/home），仓库惯用写法带斜杠（/pages/home）——两者都收。
    if (uri.charAt(0) === '/') uri = uri.slice(1)
    if (!uri || ROUTES.indexOf(uri) < 0) return
    let params = obj.params
    if (!params || typeof params !== 'object' || Array.isArray(params)) params = {}
    const session = obj.session && typeof obj.session === 'object' && !Array.isArray(obj.session) ? obj.session : null
    // 一次性语义：删除成功与否都只跳一次（删除失败也不该让下轮重复跳）。
    if (typeof fs.remove === 'function') {
      fs.remove(PATH, () => goLater(uri, params, fs, session))
    } else {
      goLater(uri, params, fs, session)
    }
  })
}

export { PATH, LAST, ROUTES }
export default { apply, PATH, LAST, ROUTES }
