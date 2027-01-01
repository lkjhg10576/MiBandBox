// node tests/perf-guards.mjs
//
// 全面优化轮（P1–P6）的防回退护栏：只做静态/轻量行为断言，不依赖模拟器。
// 覆盖：公共模块去重、主题按需拆分、时钟收口、导航快照结构拷贝、
// 高频页非响应式化、信息流 stock/fx 拆分与轻量键面接线。
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const read = (rel) => fs.readFileSync(path.join(ROOT, rel), 'utf8')
const walk = (dir, out = []) => {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name)
    if (e.isDirectory()) walk(p, out)
    else out.push(path.relative(ROOT, p))
  }
  return out
}
const PAGE_FILES = walk(path.join(ROOT, 'src/pages')).filter((f) => f.endsWith('.ux'))

test('互联/收件箱/传输完整实现只在入口求值，页面与桥接层走轻量垫片', () => {
  const heavy = /from\s+['"][^'"]*utils\/(interconnect|pushInbox|feedTransport)(\.js)?['"]/
  for (const rel of PAGE_FILES) {
    const src = read(rel)
    assert.ok(!heavy.test(src), `${rel} 不得直接 import 完整 interconnect/pushInbox/feedTransport`)
  }
  for (const rel of ['src/utils/otpBridge.js', 'src/utils/qrBridge.js', 'src/utils/noteBridge.js', 'src/utils/clipBridge.js']) {
    const src = read(rel)
    assert.ok(/from '\.\/ic'/.test(src), `${rel} 应使用 ic 垫片`)
    assert.ok(/from '\.\/pushInboxApi'/.test(src), `${rel} 应使用 pushInboxApi 垫片`)
  }
  assert.ok(/root\.__bbICApi\s*=/.test(read('src/utils/interconnect.js')), 'interconnect.js 应把完整 API 挂全局')
  assert.ok(/__bbPushInboxApi\s*=/.test(read('src/utils/pushInbox.js')), 'pushInbox.js 应把完整 API 挂全局')
  assert.ok(/__bbFeedApi\s*=/.test(read('src/utils/feedTransport.js')), 'feedTransport.js 应把完整 API 挂全局')
  for (const rel of ['src/utils/feedStockBridge.js', 'src/utils/feedFxBridge.js', 'src/utils/feedBridge.js', 'src/utils/hotBridge.js', 'src/utils/rssBridge.js']) {
    assert.ok(/feedTransportShim/.test(read(rel)), `${rel} 应使用 feedTransportShim`)
  }
})

test('完整 InputMethod 只留在文本输入页；色卡/取色/进制用轻量 hex-keypad', () => {
  const users = PAGE_FILES.filter((f) => /components\/InputMethod\/InputMethod\.ux/.test(read(f)))
  assert.ok(users.length > 0, '应仍有文本输入页使用完整 InputMethod')
  for (const f of users) {
    assert.ok(!/colorcard|colorpick|unitconvert\/radix/.test(f), `${f} 不应使用完整 InputMethod`)
  }
  for (const rel of ['src/pages/colorcard/colorcard.ux', 'src/pages/colorpick/colorpick.ux', 'src/pages/unitconvert/radix/radix.ux']) {
    assert.ok(/<hex-keypad\b/.test(read(rel)), `${rel} 应使用 hex-keypad`)
  }
  assert.ok(fs.existsSync(path.join(ROOT, 'src/components/InputMethod/keypadGeo.js')), 'keypadGeo.js 应存在')
})

test('公共主题拆分后 theme.css 不含玻璃/实色规则，使用页按需 @import', () => {
  const base = read('src/common/styles/theme.css')
  for (const cls of ['glassHero', 'glassCard', 'glassRow', 'glassPill', 'obsidianCard', 'obsidianRow', 'solidHero', 'solidCard', 'solidRow', 'solidPill']) {
    assert.ok(!new RegExp('\\.' + cls + '\\s*\\{').test(base), `theme.css 不应再含 .${cls}`)
  }
  for (const part of ['themeGlass.css', 'themeSolid.css', 'themeObsidian.css']) {
    assert.ok(fs.existsSync(path.join(ROOT, 'src/common/styles', part)), `${part} 应存在`)
  }
  for (const rel of PAGE_FILES) {
    const src = read(rel)
    if (!src.includes('common/styles/theme.css')) continue
    if (/\bglass[A-Z]/.test(src)) assert.ok(src.includes('themeGlass.css'), `${rel} 用到 glass 类应引入 themeGlass.css`)
    if (/\bsolid[A-Z]/.test(src)) assert.ok(src.includes('themeSolid.css'), `${rel} 用到 solid 类应引入 themeSolid.css`)
    if (/\bobsidian[A-Z]/.test(src)) assert.ok(src.includes('themeObsidian.css'), `${rel} 用到 obsidian 类应引入 themeObsidian.css`)
  }
})

test('页面时钟标准订阅已收口到 pageLifeHost 自动时钟', () => {
  const manual = PAGE_FILES.filter((f) => /g\.clock\.sub\(/.test(read(f)))
  for (const f of manual) {
    assert.ok(/clockAuto:\s*false/.test(read(f)), `${f} 仍手工订阅时钟，应声明 clockAuto:false 或改用自动时钟`)
  }
  const host = read('src/utils/pageLifeHost.js')
  assert.ok(/startClock/.test(host) && /releaseAutoClock/.test(host), 'pageLifeHost 应实现自动时钟订阅/释放')
})

test('导航事务快照不再做整份 JSON 序列化/反序列化', () => {
  const src = read('src/utils/navStore.js')
  const code = src.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '')
  // freezeCurrent 的胶囊隔离仍可序列化一次状态；导航事务 backup/restore 必须是结构拷贝。
  const tx = code.slice(code.indexOf('function backup'))
  assert.ok(tx.length > 0, 'navStore.js 应有 backup 事务函数')
  assert.ok(!/JSON\.(stringify|parse)/.test(tx), 'navStore backup/restore 不应再做 JSON 序列化')
  assert.ok(/cloneFrame/.test(code) && /cloneState/.test(code), 'navStore.js 应使用有界结构拷贝')
})

test('高频页把原始列表/记录移出响应式字段', () => {
  for (const rel of ['src/pages/hot/hot.ux', 'src/pages/stock/stock.ux', 'src/pages/exchange/exchange.ux']) {
    const src = read(rel)
    assert.ok(!/^\s{4}record:\s*null,\s*$/m.test(src), `${rel} 不应把 record 放在响应式初值里`)
    assert.ok(/^\s{4}_record:\s*null,\s*$/m.test(src), `${rel} 应使用非响应式 _record`)
  }
  for (const rel of ['src/pages/hot/hot.ux', 'src/pages/stock/stock.ux']) {
    const src = read(rel)
    assert.ok(!/^\s{4}all:\s*\[\],\s*$/m.test(src), `${rel} 不应把 all 放在响应式初值里`)
    assert.ok(/^\s{4}_all:\s*\[\],\s*$/m.test(src), `${rel} 应使用非响应式 _all`)
  }
  for (const rel of ['src/pages/notebook/list/list.ux', 'src/pages/lylist/lylist.ux']) {
    const src = read(rel)
    assert.ok(/pager\.count/.test(src) && /pager\.SIZE/.test(src), `${rel} 应走统一分页工具`)
    assert.ok(/this\._all\s*=\s*list/.test(src), `${rel} 原始列表应挂非响应式 _all`)
  }
})

test('RSS 阅读正文增量重排字段保留，不在响应式 data 中', () => {
  const src = read('src/pages/rss/read/read.ux')
  assert.ok(/_tailUtf16/.test(src) && /_rawText/.test(src), 'read.ux 应保留增量重排状态字段')
  assert.ok(/countCodePoints/.test(src) && /codePointToUtf16/.test(src), 'read.ux 应保留码点换算辅助')
})

test('信息流 stock/fx 拆分后页面各取所需，不交叉携带', () => {
  const stock = read('src/pages/stock/stock.ux')
  const detail = read('src/pages/stock/detail/detail.ux')
  const fx = read('src/pages/exchange/exchange.ux')
  assert.ok(/feedStockProtocol/.test(stock) && !/feedFx/.test(stock), 'stock.ux 只应引用 stock 模块')
  assert.ok(/feedStockProtocol/.test(detail) && !/feedFx/.test(detail), 'stock detail 只应引用 stock 模块')
  assert.ok(/feedFxProtocol/.test(fx) && !/feedStock/.test(fx) && !/holdings|pnl/i.test(fx), 'exchange.ux 只应引用 fx 模块与换算内核')
})

test('无损 PNG 重编码脚本保留像素逐字节校验（工具脚本存在时）', () => {
  const p = path.join(ROOT, 'tools/optimize-png.mjs')
  if (!fs.existsSync(p)) return // tools/ 不入库，开源检出允许缺失
  const src = fs.readFileSync(p, 'utf8')
  assert.ok(/pixels\.every/.test(src) || /pxOk/.test(src), 'optimize-png 必须做解码像素一致性校验')
  assert.ok(!/encodePNG8|quantize/.test(src), 'optimize-png 不得转调色板/PNG8')
})
