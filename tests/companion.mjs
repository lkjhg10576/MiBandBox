// node --test tests/companion.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import * as pomodoro from '../src/utils/pomodoro.js'
import companionGeo, { fancyFor, pomodoroFor, visibleHalfAt } from '../src/utils/companionGeo.js'
import time from '../src/utils/time.js'
import color from '../src/utils/color.js'
import numInputSession from '../src/utils/numInputSession.js'
import { SCREEN, SHAPE } from '../src/common/layout.js'
import { nextDeg } from '../src/utils/marqueeState.js'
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
  const env = { ...pomodoro, companionGeo, color, numInputSession, SCREEN, SHAPE, nextDeg, ...deps }
  const def = new Function(...Object.keys(env), script)(...Object.values(env))
  return { ...def, ...def.data, ...def.private, ...def.protected, ...params, $valid: true }
}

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
  const now = new Date(2026, 11, 18, 12, 0, 0).getTime()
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
