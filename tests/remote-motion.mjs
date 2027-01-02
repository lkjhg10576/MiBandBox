// node tests/remote-motion.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createRemoteMotion } from '../src/utils/remoteMotion.js'
import { createInterconnect } from '../src/utils/interconnectCore.js'
import remoteProtocol from '../src/utils/remoteProtocol.js'
import remotePad from '../src/utils/remotePad.js'
import remoteClient from '../src/utils/remoteClient.js'
import remoteGesture from '../src/utils/remoteGesture.js'
import { HEAD_EXIT_DOUBLE_TAP_MS } from '../src/utils/homePaging.js'
import { SCREEN } from '../src/common/layout.js'

const waves = [
  ['up', 1, 9], ['down', -1, -9], ['left', -9, 2], ['right', 9, -2]
]
// 表盘左长边朝下时，右边指向上方，表盘顶端指向左方。换边后两轴同时反向。
const leftEdgeDown = [
  ['up', 9, -1], ['down', -9, 1], ['left', 2, 9], ['right', -2, -9]
]
const rightEdgeDown = [
  ['up', -9, 1], ['down', 9, -1], ['left', -2, -9], ['right', 2, 9]
]

// 两档采样率，左右长边朝下、斜戴，兼容平放与竖持。起挥、刹停和回摆只能出一个方向。
for (const dt of [20, 60]) {
  for (const [gx, gy, gz, gestures] of [
    [9.8, 0, 0, leftEdgeDown], [-9.8, 0, 0, rightEdgeDown],
    [6, -2, 7.5, leftEdgeDown], [-6, 2, 7.5, rightEdgeDown],
    [4.5, 0, 8.7, leftEdgeDown], [-4.5, 0, 8.7, rightEdgeDown],
    [0, 0, 9.8, waves], [0, 9.8, 0, waves], [-3, 6, 7.1, waves]
  ]) {
    const motion = createRemoteMotion()
    const actions = []
    let now = 0
    function frames(ms, x = 0, y = 0, z = 0) {
      for (let t = 0; t < ms; t += dt) {
        const action = motion.feed({ x: gx + x, y: gy + y, z: gz + z }, now)
        if (action) actions.push(action)
        now += dt
      }
    }

    frames(dt)
    frames(100, 10) // 开启开关时手还没稳
    frames(900)
    frames(200, 2, 1)
    frames(900)
    frames(dt, 23) // 单帧冲击
    frames(900)
    frames(120, 10, -10)
    frames(900)
    frames(120, 6, -2, 18) // 表面法向占主导
    frames(900)
    motion.mute(now, 400)
    frames(100, -12)
    frames(900)
    now += 1000
    frames(100, 10) // 断帧后重新校准
    frames(900)
    assert.deepEqual(actions, [])

    for (const [, x, y] of gestures) {
      frames(120, x, y)
      frames(120, -x, -y)
      frames(120)
      frames(120, -x, -y)
      frames(900)
    }
    assert.deepEqual(actions, gestures.map(([dir]) => dir), `dt=${dt}, gx=${gx}`)
  }
}

// 开启时还在看表，之后才侧立。平放时的轻微晃动不能清除已识别的朝向。
{
  const motion = createRemoteMotion()
  const actions = []
  let now = 0
  function hold(x, y, z, ms = 1000) {
    for (let t = 0; t < ms; t += 20) {
      const action = motion.feed({ x, y, z }, now)
      if (action) actions.push(action)
      now += 20
    }
  }
  hold(0, 0, 9.8)
  for (let i = 1; i <= 60; i++) {
    const angle = i * Math.PI / 120
    hold(9.8 * Math.sin(angle), 0, 9.8 * Math.cos(angle), 20)
  }
  hold(9.8, 0, 0)
  hold(9.8, 9, 0, 80)
  hold(9.8, 0, 0)
  hold(-0.5, 0, 9.8)
  hold(0, 9, 9.8, 80)
  hold(9.8, 0, 0)
  hold(-9.8, 0, 0) // 换边本身不能翻页
  hold(-9.8, 9, 0, 80)
  assert.deepEqual(actions, ['left', 'left', 'right'])
}

// 用真实页面方法、传感器中枢和互联协议，替换设备接口与时钟。
function load(file, deps) {
  const src = readFileSync(new URL('../src/' + file, import.meta.url), 'utf8')
  const body = (file.endsWith('.ux') ? src.split('<script>')[1].split('</script>')[0] : src)
    .replace(/^import .*$/gm, '').replace(/^export function /gm, 'function ').replace('export default', 'return')
  return new Function(...Object.keys(deps), body)(...Object.values(deps))
}

let now = 0, sensorFrame, unsubscribes = 0
const timers = new Map()
function advance(ms) {
  now += ms
  for (const [fn, at] of timers) {
    if (at <= now) {
      timers.delete(fn)
      fn()
    }
  }
}
const sensor = {
  subscribeAccelerometer({ callback }) { sensorFrame = callback },
  unsubscribeAccelerometer() { unsubscribes++ }
}
const accelHub = load('utils/accelHub.js', { sensor, globalThis: {} })
const sent = []
const phone = { send({ data }) { sent.push(data) } }
const interconnectUtil = createInterconnect({ instance: () => phone }, {})
const page = load('pages/remote/remote.ux', {
  accelHub, createRemoteMotion, remoteProtocol, interconnectUtil,
  remotePad, remoteClient, remoteGesture, HEAD_EXIT_DOUBLE_TAP_MS, SCREEN,
  life: opts => opts,
  g: { haptic: { short() {}, pattern() {} }, screen: { leave() {}, enter() {} } },
  Date: { now: () => now },
  setTimeout(fn, ms) { timers.set(fn, now + ms); return fn },
  clearTimeout(fn) { timers.delete(fn) }
})
Object.assign(page, page.data, { $valid: true })
page.armClient()
sent.length = 0 // 丢弃 armClient.start() 发出的 v2 hello 协商帧
assert.equal(page.motionOn, false)
assert.equal(sensorFrame, undefined)
page.toggleMotion()
function inject(x = 0, y = 0, n = 3, z = 9.8) {
  for (let i = 0; i < n; i++) {
    sensorFrame({ x, y, z })
    advance(20)
  }
}
for (const [gx, gestures] of [[9.8, leftEdgeDown], [-9.8, rightEdgeDown]]) {
  for (const [dir, x, y] of gestures) {
    inject(gx, 0, 50, 0)
    inject(gx + x, y, 3, 0)
    assert.equal(page.litKey, dir)
    const cmd = remoteProtocol.validateCmd(sent.at(-1))
    assert.equal(cmd.action, dir)
    phone.onmessage(remoteProtocol.encodeAck(cmd.id, true))
    assert.equal(page.notice, '已执行')
    inject(gx - x, -y, 3, 0)
  }
}
page.press('left')
page.press('tap')
inject(10)
const dirs = ['up', 'down', 'left', 'right']
assert.deepEqual(sent.map(cmd => cmd.action), [...dirs, ...dirs, 'left', 'tap'])
assert.deepEqual(sent.map(cmd => cmd.seq), sent.map((_, i) => i + 1))
const beforeStop = sent.length
page.toggleMotion()
inject(0, 0, 50)
inject(9)
assert.equal(sent.length, beforeStop)
assert.equal(page.litKey, '')
assert.equal(unsubscribes, 1)

// 无帧时恢复点按，重开后离页须清理传感器和所有定时器。
page.toggleMotion()
advance(1900)
assert.equal(page.motionOn, false)
assert.match(page.notice, /不可用/)
page.press('up')
assert.equal(sent.at(-1).action, 'up')
page.toggleMotion()
inject(0, 0, 50)
inject(-9)
page.onHide()
page.onDestroy()
inject(0, 0, 50)
inject(0, 9)
assert.equal(sent.length, beforeStop + 2)
assert.equal(unsubscribes, 3)
assert.equal(timers.size, 0)

// 转场时其他页已先接手订阅，翻页器离开不应把它一起停掉。
page.toggleMotion()
let received = 0
const nextConsumer = () => { received++ }
accelHub.setConsumer(nextConsumer)
page.onHide()
inject()
assert.equal(received, 3)
assert.equal(unsubscribes, 3)
assert.equal(timers.size, 0)
assert.equal(accelHub.clearConsumer(nextConsumer), true)
accelHub.unsubscribe()

// 快速关闭再重开时，旧订阅的失败通知不能启动额外订阅。
const attempts = []
sensor.subscribeAccelerometer = opts => attempts.push(opts)
accelHub.ensureSubscribed()
accelHub.unsubscribe()
accelHub.ensureSubscribed()
attempts[0].fail()
assert.deepEqual(attempts.map(a => a.interval), ['game', 'game'])
attempts[1].fail()
assert.equal(attempts[2].interval, 'ui')
attempts[2].fail()
sensor.subscribeAccelerometer = opts => opts.fail()
assert.equal(accelHub.ensureSubscribed(), false)
console.log('翻页器体感测试通过，覆盖左右手四向挥动、换边、误触抑制、按键指令、回执、无帧降级及离页清理。')
