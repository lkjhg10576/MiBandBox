// node --test tests/companion.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import * as pomodoro from '../src/utils/pomodoro.js'
import companionGeo, { fancyFor, pomodoroFor, visibleHalfAt } from '../src/utils/companionGeo.js'
import time from '../src/utils/time.js'
import color from '../src/utils/color.js'
import numInputSession from '../src/utils/numInputSession.js'
import { SCREEN, SHAPE, COMPANION } from '../src/common/layout.js'
import { nextDeg } from '../src/utils/marqueeState.js'
import chargeEstimate, { capacityForModel, chargeText } from '../src/utils/chargeEstimate.js'
import { textWidth } from '../src/utils/textMetrics.js'

const { phaseAt, settings, FOCUS_COLOR, REST_COLOR } = pomodoro

test('老配置按 25/5/4 初始化，三项各自校验，最大倒计时 99:00', () => {
  const defaults = { focusMin: 25, restMin: 5, rounds: 4 }
  assert.deepEqual(settings(), defaults)
  for (const value of [undefined, null, true, false, '', 0, -1, '0', '100', 1.2, 'xyz', {}, [3]]) {
    assert.deepEqual(settings({ focusMin: value, restMin: value, rounds: value }), defaults)
  }
  const plan = settings({ focusMin: '99', restMin: 0, rounds: '1' })
  assert.deepEqual(plan, { focusMin: 99, restMin: 5, rounds: 1 })
  assert.deepEqual(phaseAt(plan, -1), { phase: 'focus', round: 1, seconds: 5940 })
})

test('按实际起点计时，包含末轮休息，跳过多轮时直接定位', () => {
  const plan = settings({ focusMin: 2, restMin: 1, rounds: 99 })
  for (const round of [1, 2, 98, 99]) {
    const start = (round - 1) * 180000
    for (const [offset, phase, seconds] of [
      [0, 'focus', 120], [999, 'focus', 120], [1000, 'focus', 119],
      [119999, 'focus', 1], [120000, 'rest', 60], [179999, 'rest', 1]
    ]) {
      assert.deepEqual(phaseAt(plan, start + offset), { phase, round, seconds })
    }
  }
  for (const elapsed of [99 * 180000, 999999999]) {
    assert.deepEqual(phaseAt(plan, elapsed), { phase: 'done', round: 99, seconds: 0 })
  }
})

test('分屏数字、状态行及包含目标日和电量的右栏落在各机型安全区内', () => {
  const dir = new URL('../profiles/', import.meta.url)
  for (const file of readdirSync(dir).filter(name => name.endsWith('.json'))) {
    const { screen, layout } = JSON.parse(readFileSync(new URL(file, dir)))
    const f = fancyFor(screen, layout.companion.drawableH)
    const p = pomodoroFor(screen, layout.companion.drawableH)
    assert.equal(p.rowW, f.rowW)
    assert.equal(p.rowH, f.rowH)
    assert.ok(p.digitH <= companionGeo.FD_CAP && p.digitH >= 60)
    assert.equal(p.inkH, p.digitH - companionGeo.FD_INSET)
    const widths = p.widths
    assert.ok(Array.isArray(widths) && widths.length === 10, file + ' 分屏缺少数字宽表')
    assert.ok(widths.every(w => w % 2 === 1), file + ' 分屏数字用奇数宽，避免右侧笔画被削薄')
    assert.equal(p.timeRowW, 4 * (Math.max(...widths) + p.track) + p.dotD)
    assert.ok(p.countTop + p.digitH < p.splitTop && p.splitTop + 2 < p.timeTop)
    assert.equal(p.timeLeft + p.timeRowW + p.gap, p.rowW - p.infoRight - p.infoW)
    assert.ok(p.gap >= 12 && p.gap <= 30, file + ' 时间行未横向拓宽，右侧留白 ' + p.gap + 'px 过大')
    assert.equal(p.infoW, Math.max(f.infoW, Math.ceil(textWidth('休息中 99/99轮', p.statusFont))))
    assert.ok(p.infoW >= p.batGroupW)
    assert.equal(p.infoH, p.dateLineH + p.midGrpH + p.batLineH + p.statusH + 3 * p.rowGap)
    for (const [x, top, bottom] of [
      [p.padL + p.timeLeft, p.countTop, p.timeTop + p.digitH],
      [p.stripW - p.padR - p.infoRight, p.infoTop, p.infoTop + p.infoH]
    ]) {
      const half = visibleHalfAt(x, screen.w, screen.h, screen.shape)
      assert.ok(top >= screen.w / 2 - half && bottom <= screen.w / 2 + half && bottom <= p.rowH, file)
    }
  }
})

// 运行真实页面脚本，用可控时间、路由与系统回调验证联动。
function page(name, deps, params = {}) {
  const script = readFileSync(new URL('../src/pages/companion/' + name + '.ux', import.meta.url), 'utf8')
    .split('<script>')[1].split('</script>')[0]
    .replace(/^import .*$/gm, '').replace('export default life(', 'return (')
  const env = {
    ...pomodoro, COMPANION, companionGeo, color, numInputSession, SCREEN, SHAPE, nextDeg,
    ...chargeEstimate, capacityForModel, chargeText,
    device: { getInfo({ success }) { success({ model: 'Xiaomi Smart Band 10' }) } },
    ...deps
  }
  const def = new Function(...Object.keys(env), script)(...Object.values(env))
  return { ...def, ...def.data, ...def.private, ...def.protected, ...params, $valid: true }
}

const rw = JSON.parse(readFileSync(new URL('../profiles/rw432.json', import.meta.url), 'utf8'))
const rwCfg = rw.layout.companion
const rwGeo = {
  ...companionGeo,
  build: () => companionGeo.layoutFor(rw.screen, rwCfg.drawableH),
  buildFancy: () => fancyFor(rw.screen, rwCfg.drawableH),
  buildPomodoro: () => pomodoroFor(rw.screen, rwCfg.drawableH)
}

function fakeTimers() {
  const pending = new Map()
  return {
    pending,
    setTimeout(fn, delay) { pending.set(fn, delay); return fn },
    clearTimeout(fn) { pending.delete(fn) },
    fire(delay) {
      const callbacks = [...pending.keys()].filter(fn => pending.get(fn) === delay)
      assert.equal(callbacks.length, 1, '应只剩一个 ' + delay + 'ms 定时器')
      pending.delete(callbacks[0])
      callbacks[0]()
    }
  }
}

test('REDMI 开始只导航一次，取消、离页和迟到的 KV 回调不会抢走常亮或重复写盘', () => {
  const timers = fakeTimers()
  const calls = [], routes = []
  // 真实物化的 screen.js，保留机型专属的同档亮度去重逻辑。
  let script = readFileSync(new URL('../src/utils/screen.js', import.meta.url), 'utf8')
  for (const [find, replace] of rw.files['src/utils/screen.js'] || []) {
    script = script.replaceAll(find, replace)
  }
  const brightness = {
    getValue({ success }) { success({ value: 77 }) },
    getMode({ success }) { success({ mode: 0 }) },
    setValue({ value }) { calls.push(value) },
    setKeepScreenOn({ keepScreenOn }) { calls.push(keepScreenOn) }
  }
  const screen = Function('brightness', 'setTimeout', 'clearTimeout', script
    .replace(/^import .*$/gm, '').replaceAll('export function', 'function')
    .replace('export default', 'return'))(brightness, timers.setTimeout, timers.clearTimeout)
  const g = {
    time, screen, clock: { sub() {}, unsub() {} }, haptic: { short() {} },
    router: { push(uri, params) { routes.push({ uri, ...params }) } },
    kv: {
      init(cb) { cb() }, get() { return { level: 7, sec: true, fancy: false, keepOn: true } },
      set() { assert.fail('开始时不应改写设置') }, flush() { assert.fail('不应写盘') }
    }
  }
  // 固定整秒，避免走时对齐任务恰好与 500ms 的亮度释放任务同延时。
  const now = new Date(2026, 11, 19, 12).getTime()
  const env = {
    g, ...timers, COMPANION: rwCfg, companionGeo: rwGeo,
    Date: class extends Date { constructor() { super(now) } static now() { return now } }
  }
  const p = page('companion', env)
  p.onShow()
  timers.fire(400)
  calls.length = 0
  p.start()
  p.onHide()
  timers.fire(500)
  assert.deepEqual(calls, [false, 77])
  assert.equal(timers.pending.size, 0)
  p.onShow()
  timers.fire(400)
  calls.length = 0
  let late
  g.kv.init = cb => { late = cb }
  p.start()
  p.onHide()
  g.kv.init = cb => cb()
  p.onShow()
  late()
  assert.equal(timers.pending.size, 0)
  p.start()
  p.start()
  assert.equal(routes.length, 0)
  timers.fire(rwCfg.startDelayMs)
  p.start()
  assert.equal(routes.length, 1)
  assert.equal(routes[0].uri, '/pages/companion/clock')
  p.onHide()
  const clock = page('clock/clock', env, routes[0])
  clock.onInit()
  clock.onShow()
  assert.deepEqual(calls, [])
  assert.equal([...timers.pending.values()].includes(500), false)
  clock.onHide()
  timers.fire(500)
  assert.deepEqual(calls, [false, 77])
  assert.equal(timers.pending.size, 0)
})

test('REDMI 简洁时钟分行旋转且居中，跨分不重复取电量，离页后忽略旧结果', () => {
  for (const showSec of ['1', '0']) {
    let now = new Date(2026, 11, 19, 11, 59, 59, 775).getTime()
    const timers = fakeTimers()
    const reads = []
    const p = page('clock/clock', {
      ...timers, COMPANION: rwCfg, companionGeo: rwGeo,
      Date: class extends Date { constructor() { super(now) } static now() { return now } },
      g: { time, screen: { hold() {}, releaseSoon() {} } },
      battery: { getStatus({ success }) { reads.push(success) } },
      homeEvents: { load() { assert.fail('简洁样式无需读取目标日') } }
    }, { showSec })
    p.onInit()
    p.onShow()
    const g = p.geo, t = p.turns
    const tw = showSec === '1' ? g.timeRowW : g.timeRowWNoSec
    assert.equal(t.cls, 'turnRow')
    assert.equal(t.hintY, 0)
    assert.equal(t.frameW, rw.screen.w)
    assert.equal(t.frameH, rwCfg.drawableH)
    assert.ok(t.timeY + tw <= t.frameH && t.dateY + g.dateRowW <= t.frameH)
    assert.equal(t.dateY * 2 + g.dateRowW, g.stripW)
    assert.equal(t.timeY * 2 + tw, g.stripW)
    assert.equal(t.dateX - g.dateRowH - t.timeX, g.rowGap)
    assert.ok(t.dateX <= rw.screen.w && t.timeX - g.topH > t.hintX && t.hintX >= g.hintH)
    assert.ok(tw * g.topH < g.stripW * g.stripH / 3)
    const t270 = companionGeo.rotatedRows(g, showSec === '1', true)
    assert.equal(t270.cls, 'turnRow270')
    assert.equal(t270.dateX, g.stripH - t.dateX)
    assert.equal(t270.dateY, g.stripW - t.dateY)
    assert.equal(t270.timeX, g.stripH - t.timeX)
    assert.equal(t270.timeY, g.stripW - t.timeY)
    assert.equal(t270.hintX, g.stripH - t.hintX)
    assert.equal(t270.hintY, g.stripW)
    assert.ok(t270.dateX >= 0 && t270.dateX + g.dateRowH < t270.timeX)
    assert.ok(t270.timeX + g.topH < t270.hintX && t270.hintX + g.hintH <= t270.frameW)
    assert.ok(t270.dateY - g.dateRowW >= 0 && t270.timeY - tw >= 0)
    now += 300
    p.refresh()
    assert.equal(p.h1 + p.h2 + p.m1 + p.m2, '1200')
    assert.equal(reads.length, 0)
    timers.fire(rwCfg.batteryDelayMs)
    assert.equal(reads.length, 1)
    p.onHide()
    p.onShow()
    reads[0]({ level: 0.2 })
    assert.equal(p.batShow, false)
    timers.fire(rwCfg.batteryDelayMs)
    reads[1]({ level: 0.7 })
    assert.equal(p.batText, '70%')
    p.onDestroy()
    assert.equal(timers.pending.size, 0)
  }
})

test('切换模式保留普通模式偏好，键盘双通道返回与取消，开始时传参一致', () => {
  let stored = { level: 6, sec: false, fancy: true, color: '#B0A1FF', followSystem: true }
  let route, fallback, held
  const g = {
    time, clock: { sub() {}, unsub() {} }, haptic: { short() {} },
    router: { push(uri, params) { route = { uri, ...params } } },
    screen: { hold(options, owner) { held = { ...options, owner } }, releaseSoon() {} },
    kv: { init(cb) { cb() }, get() { return stored }, set(key, v) { stored = v }, flush() {} }
  }
  const inputResult = { clear() { fallback = null }, take(cb) { cb(fallback); fallback = null } }
  const p = page('companion', { g, inputResult })
  p.onShow()
  assert.equal(p.pomo, false)
  assert.equal(p.innerH, 6 * 56 + 16)
  p.selectMode('pomodoro')
  const followHeight = 4 * 56 + 3 * 50 + 16
  assert.equal(p.innerH, followHeight)
  assert.equal(held.bright, false)
  p.toggleFollow()
  assert.equal(p.innerH, followHeight + 100)
  assert.equal(stored.followSystem, false)
  assert.deepEqual(held, { owner: 'companion', bright: true, value: 160, keepOn: true })
  p.toggleFollow()
  assert.equal(stored.followSystem, true)
  assert.equal(p.innerH, followHeight)
  assert.deepEqual(held, { owner: 'companion', bright: false, value: 160, keepOn: true })
  for (const [key, value, sync] of [['focusMin', '12', true], ['restMin', '3', false], ['rounds', '6', true], ['rounds', null, false]]) {
    p.editPlan(key)
    assert.equal(route.uri, '/pages/numinput')
    assert.equal(route.value, '')
    p.onHide()
    if (sync) numInputSession.set(route.field, value)
    fallback = value && { field: route.field, value }
    p.onShow()
  }
  p.start()
  assert.deepEqual(held, { owner: 'clock', bright: false, value: 160, keepOn: true })
  assert.deepEqual(route, {
    uri: '/pages/companion/clock', mode: 'pomodoro', focusMin: '12', restMin: '3', rounds: '6',
    value: '160', keepOn: '1', showSec: '0', followSystem: '1', fancy: '1', color: '#B0A1FF'
  })
  const reopened = page('companion', { g, inputResult })
  reopened.onShow()
  assert.equal(reopened.pomo, true)
  assert.equal(reopened.followSystem, true)
  assert.equal(held.bright, false)
  reopened.selectMode('normal')
  assert.equal(stored.mode, 'normal')
  assert.equal(stored.fancy, true)
  assert.equal(stored.sec, false)
  assert.deepEqual(settings(stored), { focusMin: 12, restMin: 3, rounds: 6 })
})

test('倒计时着色、跨日、隐藏后恢复、完成后按整分刷新、退出清理', () => {
  let now = new Date(2026, 11, 17, 23, 59, 30, 225).getTime()
  let vibrations = 0, reads = 0, screen
  const timers = new Map()
  const env = {
    Date: class extends Date { constructor() { super(now) } static now() { return now } },
    g: { time, haptic: { long() { vibrations++ } }, screen: { hold(opts) { screen = opts }, releaseSoon() {} } },
    battery: { getStatus({ success }) { reads++; success({ level: 1 }) } },
    homeEvents: { load(cb) { cb({ bestCompanion: { d: { status: 'future', days: 123 } } }) } },
    setTimeout(cb, ms) { timers.set(cb, ms); return cb },
    clearTimeout(id) { timers.delete(id) },
    setInterval() { assert.fail('倒计时不应使用固定间隔累加') }
  }
  const p = page('clock/clock', env, { mode: 'pomodoro', followSystem: '1', focusMin: '1', restMin: '1', rounds: '2' })
  const digits = r => r.h1 + r.h2 + ':' + r.m1 + r.m2
  p.onInit()
  p.onShow()
  // 番茄钟横向拓宽：图片元素按自然宽 nw* 放、挂静态 scaleX 类 mc*（Vela <image> 无 object-fit fill）
  assert.equal(p.count.fw1, 43)
  assert.equal(p.count.nw1, 26)
  assert.equal(p.count.mc1, 'fs1654')
  assert.equal(p.count.fw2, 25)
  assert.equal(p.count.nw2, 15)
  assert.equal(p.count.mc2, 'fs1667')
  assert.equal(p.fw1, 43)
  assert.equal(p.nw1, 26)
  assert.equal(p.mc1, 'fs1654')
  assert.equal(screen.bright, false)
  assert.equal(screen.keepOn, true)
  assert.equal(digits(p.count), '01:00')
  assert.equal(digits(p), '23:59')
  assert.equal(p.phaseText, '专注中 1/2轮')
  assert.equal(p.batText, '100%')
  assert.equal(p.midText, '123天')
  for (let i = 0; i < 7; i++) p.maskReady()
  assert.equal(p.countBg, '#000000')
  p.maskReady()
  assert.equal(p.countBg, FOCUS_COLOR)
  assert.equal(p.digBg, '#B9E7DD')
  now += 1200
  p.refresh()
  assert.equal(digits(p.count), '00:59')
  assert.equal(reads, 1)
  p.onHide()
  assert.equal(timers.size, 0)
  now = p.startedAt + 65000
  p.onShow()
  assert.equal(screen.bright, false)
  assert.equal(digits(p), '00:00')
  assert.equal(p.day, '18')
  assert.equal(digits(p.count), '00:55')
  assert.equal(p.phaseText, '休息中 1/2轮')
  assert.equal(p.countBg, REST_COLOR)
  assert.equal(vibrations, 1)
  p.onHide()
  now = p.startedAt + 240000
  p.onShow()
  assert.equal(p.phaseText, '已完成 2/2轮')
  assert.equal(digits(p.count), '00:00')
  assert.ok(Math.max(...timers.values()) > 10000)
  now += 60000
  p.refresh()
  assert.equal(digits(p), '00:04')
  assert.equal(vibrations, 2)
  p.onDestroy()
  assert.equal(timers.size, 0)
  for (const fancy of ['0', '1']) {
    const normal = page('clock/clock', env, { fancy, showSec: '0' })
    normal.onInit()
    normal.onShow()
    assert.equal(normal.pomo, false)
    assert.equal(normal.useFancy, fancy === '1')
    assert.equal(normal.geoF.timeLeft, 0)
    assert.equal(normal.nw1, normal.fw1)
    assert.equal(normal.mc1, '')
    assert.equal(digits(normal), '00:04')
    normal.onDestroy()
    assert.equal(timers.size, 0)
  }
})

test('桌面伴侣长按 1 秒才短振退出，轻触与提前松手不退出', () => {
  let now = new Date(2026, 11, 18, 12, 0, 0).getTime()
  let vibrations = 0, backs = 0, seq = 0
  const timers = new Map()
  const env = {
    Date: class extends Date { constructor() { super(now) } static now() { return now } },
    g: {
      time,
      haptic: { short() { vibrations++ }, long() {} },
      router: { back() { backs++ } },
      screen: { hold() {}, releaseSoon() {} }
    },
    battery: { getStatus({ success }) { success({ level: 1 }) } },
    homeEvents: { load(cb) { cb({}) } },
    setTimeout(cb, ms) { const id = ++seq; timers.set(id, { cb, ms }); return id },
    clearTimeout(id) { timers.delete(id) }
  }
  const p = page('clock/clock', env)
  p.onInit()
  p.onShow()
  timers.clear()
  p.onTouchStart()
  assert.equal(timers.size, 1)
  const [, short] = [...timers][0]
  assert.equal(short.ms, 1000)
  p.onTouchEnd()
  assert.equal(timers.size, 0)
  assert.equal(vibrations, 0)
  assert.equal(backs, 0)
  now += 500
  p.onTouchStart()
  const [longId, long] = [...timers][0]
  assert.equal(long.ms, 1000)
  timers.delete(longId)
  long.cb()
  assert.equal(vibrations, 1)
  assert.equal(backs, 1)
  assert.equal(timers.size, 0)
  p.onTouchStart()
  p.onHide()
  assert.equal(timers.size, 0)
  assert.equal(vibrations, 1)
  assert.equal(backs, 1)
  // 系统返回（右滑手势 / 返回键）一律屏蔽：仅长按 1 秒能退出
  assert.equal(p.onBackPress(), true)
  assert.equal(backs, 1)
  p.onDestroy()
})

test('圆屏双击转屏：双击旋转 90° 并取消退出计时，长按 1 秒仍退出', () => {
  let now = new Date(2026, 11, 19, 12, 0, 0).getTime()
  let vibrations = 0, backs = 0, seq = 0
  const timers = new Map()
  const env = {
    SHAPE: 'circle',
    SCREEN: { w: 466, h: 466, shape: 'circle' },
    Date: class extends Date { constructor() { super(now) } static now() { return now } },
    g: {
      time,
      haptic: { short() { vibrations++ }, long() {} },
      router: { back() { backs++ } },
      screen: { hold() {}, releaseSoon() {} }
    },
    battery: { getStatus({ success }) { success({ level: 1 }) } },
    homeEvents: { load(cb) { cb({}) } },
    setTimeout(cb, ms) { const id = ++seq; timers.set(id, { cb, ms }); return id },
    clearTimeout(id) { timers.delete(id) }
  }
  const p = page('clock/clock', env)
  assert.equal(p.isCircle, true)
  p.onInit()
  p.onShow()
  timers.clear()
  // 第一下：启动长按退出计时
  p.onTouchStart()
  assert.equal(timers.size, 1)
  assert.equal(vibrations, 0)
  // 300ms 内第二下：双击转屏，取消退出计时、不退出
  now += 100
  p.onTouchStart()
  assert.equal(timers.size, 0)
  assert.equal(p.deg, 180)
  assert.equal(p.rotCls, 'fcRot180')
  assert.equal(vibrations, 1)
  assert.equal(backs, 0)
  // 双击后再按：重新启动退出计时，长按 1 秒才退出
  now += 1000
  p.onTouchStart()
  assert.equal(timers.size, 1)
  const [id, t] = [...timers][0]
  assert.equal(t.ms, 1000)
  timers.delete(id)
  t.cb()
  assert.equal(vibrations, 2)
  assert.equal(backs, 1)
  p.onDestroy()
})

test('桌面伴侣双击旋转 180°（普通/精美/REDMI 分行），不误触退出且边界安全', () => {
  let now = new Date(2026, 11, 18, 12, 0, 0).getTime()
  let vibrations = 0, backs = 0, seq = 0
  const timers = new Map()
  const mkEnv = (extra = {}) => ({
    Date: class extends Date { constructor() { super(now) } static now() { return now } },
    g: {
      time,
      haptic: { short() { vibrations++ }, long() {} },
      router: { back() { backs++ } },
      screen: { hold() {}, releaseSoon() {} }
    },
    battery: { getStatus({ success }) { success({ level: 1 }) } },
    homeEvents: { load(cb) { cb({}) } },
    setTimeout(cb, ms) { const id = ++seq; timers.set(id, { cb, ms }); return id },
    clearTimeout(id) { timers.delete(id) },
    ...extra
  })

  // 普通模式（band10）：90° ↔ 270°，框架锚点贴可绘制区 stripW
  const p = page('clock/clock', mkEnv())
  p.onInit()
  p.onShow()
  timers.clear()
  assert.equal(p.flipped, false)
  assert.equal(p.frameL, p.geo.stripH)
  assert.equal(p.frameT, 0)
  assert.equal(p.frameW, p.geo.stripW)
  assert.equal(p.frameH, p.geo.stripH)

  p.onTouchStart()
  p.onTouchEnd()
  now += 200
  p.onTouchStart()
  p.onTouchEnd()
  assert.equal(p.flipped, true)
  assert.equal(p.frameL, 0)
  assert.equal(p.frameT, p.geo.stripW)
  assert.equal(timers.size, 0, '双击后不应启动退出计时')
  assert.equal(vibrations, 1)
  assert.equal(backs, 0)

  // 第三击只开启新一轮，不重复翻转
  now += 150
  p.onTouchStart()
  p.onTouchEnd()
  assert.equal(p.flipped, true)
  assert.equal(vibrations, 1)

  // 超过双击窗口的第二击不翻转，仍可触发长按退出
  now += 400
  p.onTouchStart()
  assert.equal(p.flipped, true)
  assert.equal(timers.size, 1)
  p.onTouchEnd()

  // 再双击翻回 90°
  now += 400
  p.onTouchStart()
  p.onTouchEnd()
  now += 250
  p.onTouchStart()
  p.onTouchEnd()
  assert.equal(p.flipped, false)
  assert.equal(p.frameL, p.geo.stripH)
  assert.equal(p.frameT, 0)
  assert.equal(vibrations, 2)

  // 时钟回拨（now < lastTap）不误翻，onHide 清空 lastTap
  now += 400
  p.onTouchStart()
  p.onTouchEnd()
  now -= 50
  p.onTouchStart()
  p.onTouchEnd()
  assert.equal(p.flipped, false)
  p.onHide()
  p.onShow()
  timers.clear()
  now += 100
  p.onTouchStart()
  p.onTouchEnd()
  assert.equal(p.flipped, false)
  p.onDestroy()

  // 精美模式：翻转不重置已上色的遮罩状态
  const f = page('clock/clock', mkEnv(), { fancy: '1', color: '#FFAA00' })
  f.onInit()
  f.onShow()
  f.revealDigits()
  assert.equal(f.digBg, '#FFAA00')
  now += 500
  f.onTouchStart()
  f.onTouchEnd()
  now += 180
  f.onTouchStart()
  f.onTouchEnd()
  assert.equal(f.flipped, true)
  assert.equal(f.digBg, '#FFAA00')
  assert.equal(f.maskCount, 4)
  f.onDestroy()

  // REDMI 分行模式：双击切换 turnRow ↔ turnRow270 且不切回 landWrap
  const r = page('clock/clock', mkEnv({ COMPANION: rwCfg, companionGeo: rwGeo }), { showSec: '1' })
  r.onInit()
  r.onShow()
  assert.equal(r.turns.cls, 'turnRow')
  assert.equal(r.frameL, 0)
  assert.equal(r.frameT, 0)
  now += 500
  r.onTouchStart()
  r.onTouchEnd()
  now += 180
  r.onTouchStart()
  r.onTouchEnd()
  assert.equal(r.flipped, true)
  assert.equal(r.turns.cls, 'turnRow270')
  assert.equal(r.turns.hintY, r.geo.stripW)
  assert.equal(r.frameL, 0)
  assert.equal(r.frameT, 0)
  r.onDestroy()
})

test('手环 9 番茄钟两行均按遮罩原尺寸绘制，精美时钟仍用通用遮罩', () => {
  const b = JSON.parse(readFileSync(new URL('../profiles/band9.json', import.meta.url)))
  const cfg = b.layout.companion
  const geo = pomodoroFor(b.screen, cfg.drawableH)
  const env = {
    COMPANION: cfg, g: { time },
    companionGeo: {
      ...companionGeo,
      build: () => companionGeo.layoutFor(b.screen, cfg.drawableH),
      buildFancy: () => fancyFor(b.screen, cfg.drawableH),
      buildPomodoro: () => geo
    },
    Date: class extends Date { constructor() { super(2026, 11, 21, 23, 4) } }
  }
  const p = page('clock/clock', env, { mode: 'pomodoro' })
  p.onInit()
  p.updatePhase(p.startedAt + 18000) // 照片中的 24:42
  assert.ok(p.maskDir)
  for (const row of [p.count, p]) {
    for (let i = 1; i <= 4; i++) {
      assert.equal(row['mc' + i], '')
      assert.equal(row['nw' + i], row['fw' + i])
    }
  }
  for (let d = 0; d < 10; d++) {
    const png = readFileSync(new URL('../assets/' + p.maskDir + 'fdm_' + d + '.png', import.meta.url))
    assert.equal(png.readUInt32BE(16), geo.widths[d])
    assert.equal(png.readUInt32BE(20), geo.digitH)
    assert.equal(png[25], 6) // RGBA，保留反相透明度
  }
  const fancy = page('clock/clock', env, { fancy: '1' })
  fancy.onInit()
  assert.equal(fancy.maskDir, '')
})

test('充电预计：机型别名最长匹配、0.5W 匀速分钟数与文本', () => {
  assert.equal(capacityForModel('Xiaomi Smart Band 10'), 233)
  assert.equal(capacityForModel('小米手环 10 Pro'), 350)
  assert.equal(capacityForModel('Xiaomi Watch S4 Sport'), 586)
  assert.equal(capacityForModel('Xiaomi Watch S4 41mm'), 320)
  assert.equal(capacityForModel('Xiaomi Watch S4'), 486)
  assert.equal(capacityForModel('REDMI Watch 5 Active'), 470)
  assert.equal(capacityForModel('REDMI Watch 5'), 550)
  assert.equal(capacityForModel(['Xiaomi', 'M2530W1']), 815)
  assert.equal(capacityForModel('M2459B1'), 233)
  assert.equal(capacityForModel('Some Unknown Watch'), 0)
  assert.equal(chargeEstimate.estimateMinutes(80, 233), 21)
  assert.equal(chargeEstimate.estimateMinutes(50, 815), 186)
  assert.equal(chargeEstimate.estimateMinutes(100, 233), 0)
  assert.equal(chargeEstimate.estimateMinutes(80, 0), 0)
  assert.equal(chargeText(80, true, 233), '21分')
  assert.equal(chargeText(100, true, 233), '已满')
  assert.equal(chargeText(80, false, 233), '')
  assert.equal(chargeText(80, true, 0), '')
})

test('桌面伴侣充电态：电量与闪电变绿、右侧显示预计分钟、精美样式切充电几何，断电还原', () => {
  let reads = []
  const p = page('clock/clock', {
    battery: { getStatus({ success }) { reads.push(success) } },
    device: { getInfo({ success }) { success({ model: 'Xiaomi Smart Band 10' }) } },
    g: { time, screen: { hold() {}, releaseSoon() {} }, haptic: { short() {}, long() {} } },
    homeEvents: { load(cb) { cb({}) } },
    setTimeout(cb) { return cb }, clearTimeout() {}, setInterval(cb) { return cb }, clearInterval() {}
  }, { fancy: '1' })
  p.onInit()
  p.onShow()
  const base = p.geoF
  assert.equal(p.useFancy, true)
  assert.equal(p.charging, false)
  assert.equal(p.batColor, '#FFFFFF')
  assert.equal(p.batBolt, '/common/images/bolt.png')
  assert.equal(p.chgShow, false)
  reads[0]({ level: 0.8, charging: true })
  assert.equal(p.charging, true)
  assert.equal(p.batColor, '#00C853')
  assert.equal(p.batBolt, '/common/images/boltGreen.png')
  assert.equal(p.chgText, '21分')
  assert.equal(p.chgShow, true)
  assert.ok(p.geoF !== base)
  assert.equal(p.geoF.rowW, base.rowW)
  assert.equal(p.geoF.padL, base.padL)
  assert.ok(p.geoF.infoW > base.infoW)
  assert.ok(p.geoF.digitH < base.digitH)
  reads[0]({ level: 0.99, charging: false })
  assert.equal(p.charging, false)
  assert.equal(p.batColor, '#FFFFFF')
  assert.equal(p.batBolt, '/common/images/bolt.png')
  assert.equal(p.chgShow, false)
  assert.equal(p.geoF, base)
  p.onDestroy()
})

test('桌面伴侣充电态：未知机型仍变绿但不显示预计时间；番茄钟几何不随充电改变', () => {
  let reads = []
  const p = page('clock/clock', {
    mode: 'pomodoro',
    battery: { getStatus({ success }) { reads.push(success) } },
    device: { getInfo({ success }) { success({ model: 'Unknown Wearable' }) } },
    g: { time, screen: { hold() {}, releaseSoon() {} }, haptic: { short() {}, long() {} } },
    homeEvents: { load(cb) { cb({}) } },
    setTimeout(cb) { return cb }, clearTimeout() {}, setInterval(cb) { return cb }, clearInterval() {}
  })
  p.onInit()
  p.onShow()
  const geo = p.geoF
  reads[0]({ level: 0.5, charging: true })
  assert.equal(p.charging, true)
  assert.equal(p.batColor, '#00C853')
  assert.equal(p.batBolt, '/common/images/boltGreen.png')
  assert.equal(p.capMah, 0)
  assert.equal(p.chgShow, false)
  assert.equal(p.geoF, geo)
  p.onDestroy()
})

test('桌面伴侣充电态模板与资源：绿色闪电图、充电子项与颜色绑定齐全', () => {
  const text = readFileSync(new URL('../src/pages/companion/clock/clock.ux', import.meta.url), 'utf8')
  const greens = (text.match(/boltGreen\.png/g) || []).length
  assert.equal(greens, 1, 'clock.ux 应只引用一次 boltGreen.png（动态 src 由脚本切换）')
  assert.equal((text.match(/class="f chgTxt"/g) || []).length, 3, '非圆屏三种版式各有一个 chgTxt')
  assert.equal((text.match(/color: \{\{ batColor \}\}/g) || []).length, 6, '非圆屏与圆屏共六种版式的 batTxt 都应绑定 batColor')
  assert.equal((text.match(/src="\{\{ batBolt \}\}"/g) || []).length, 6, '非圆屏与圆屏共六种版式的闪电都应绑定 batBolt')
  assert.match(text, /\.chgTxt \{[^}]*color: #00C853/)
  const g = readFileSync(new URL('../src/common/images/boltGreen.png', import.meta.url))
  assert.equal(g.readUInt32BE(16), 40)
  assert.equal(g.readUInt32BE(20), 66)
  assert.equal(g[25], 6, 'boltGreen.png 必须是 RGBA（与 bolt.png 同 alpha 形状）')
})
