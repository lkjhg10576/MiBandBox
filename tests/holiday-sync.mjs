// node --test tests/holiday-sync.mjs
import { register } from 'node:module'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import assert from 'node:assert/strict'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))
const g = globalThis.__bb = { haptic: { short() {} } }
const load = async name => (await import('../src/utils/' + name + '.js')).default
g.time = await load('time')
const native = (await import('@system.interconnect')).default
const link = await load('interconnect')
const inbox = g.pushInbox = await load('pushInbox')
const holidays = await load('holidays')
const calendar = await load('calendar')
const lunar = await load('lunar')
const path = 'internal://files/bandbox/holidays.json'
const jan = [[1, '元旦'], [2, '元旦'], [3, '元旦'], [-31, '春节']]
const winter = { '2026-11': [], '2026-12': [], '2027-01': jan }

function setup(cached) {
  const replies = [], writes = []
  const connection = {
    send({ data, success }) {
      replies.push(typeof data === 'string' ? JSON.parse(data) : data)
      success({})
    }
  }
  native.instance = () => connection
  g.fs = {
    readText(file, cb) { assert.equal(file, path); cb(cached) },
    ensureDir(dir, cb) { cb(true) },
    writeText(file, text, cb) {
      assert.equal(file, path)
      writes.push(JSON.parse(text))
      cb(true)
    }
  }
  inbox.dispose()
  link.dispose()
  link.start()
  inbox.init()
  function send(id, months, extra) {
    connection.onmessage(JSON.stringify({ app: 'bandbox-holiday', v: 1, type: 'sync', id, months, ...extra }))
  }
  return { replies, writes, send }
}

const settle = () => new Promise(resolve => setTimeout(resolve, 8))

test('任意页面收全量，写成功才 ACK，重复连接只回执不重写，独立缓存可离线重开', async () => {
  const { send, replies, writes } = setup()
  send('h1', winter)
  send('h2', winter)
  assert.equal(replies.length, 0)
  await settle()
  assert.deepEqual(replies, ['h1', 'h2'].map(id => ({ app: 'bandbox-holiday', v: 1, type: 'ack', id })))
  assert.deepEqual(writes, [winter])
  assert.deepEqual(holidays.month(2027, 0)[31], { name: '春节', work: true })
  assert.equal(holidays.month(2027, 0)[4], undefined)
  setup(JSON.stringify(writes[0]))
  const off = holidays.subscribe(() => {})
  assert.deepEqual(holidays.month(2027, 0)[1], { name: '元旦', work: false })
  off()
})

test('拒绝坏帧、超窗、非闰日、同日冲突、非法节名，写失败保持旧缓存', async () => {
  const { send, replies, writes } = setup(JSON.stringify(winter))
  const off = holidays.subscribe(() => {})
  const bad = [null, {}, [], { ...winter, '2027-02': [] }, { '2026-09': [], '2027-01': [] },
    { '2027-00': [] }, { '2027-02': [[29, '春节']] }, { '2027-01': [[1, '元旦'], [-1, '元旦']] },
    { '2027-01': [[0, '元旦']] }, { '2027-01': [[1.1, '元旦']] }, { '2027-01': [[1, '']] },
    { '2027-01': [[1, '元旦\n']] }, { '2027-01': [['1', '元旦']] }]
  bad.forEach((data, n) => send('bad' + n, data))
  send('wrong-type', winter, { type: 'ack' })
  send('wrong-v', winter, { v: 0 })
  send('x'.repeat(49), winter)
  let failed = 0
  g.fs.writeText = (file, text, cb) => { failed++; cb(false) }
  send('failed', { '2027-01': [] })
  await settle()
  assert.equal(failed, 1)
  assert.deepEqual(writes, [])
  assert.deepEqual(replies, [])
  assert.equal(holidays.month(2027, 0)[1].name, '元旦')
  off()
})

test('慢读与新帧串行，跨年部分更新保留旧月，已确认空月可清掉旧标记，注销后不触发旧回调', async () => {
  const { send, replies } = setup()
  let read, save, updates = 0
  g.fs.readText = (file, cb) => { read = cb }
  g.fs.writeText = (file, text, cb) => { save = cb }
  const off = holidays.subscribe(() => updates++)
  send('partial', { '2027-02': [[5, '春节']] })
  read(JSON.stringify(winter))
  assert.equal(holidays.month(2027, 0)[31].work, true)
  assert.equal(holidays.month(2027, 1)[5], undefined)
  save(true)
  assert.equal(updates, 2)
  assert.equal(holidays.month(2027, 1)[5].name, '春节')
  off()
  send('empty', { '2027-01': [] })
  save(true)
  assert.deepEqual(holidays.month(2027, 0), {})
  assert.equal(updates, 2)
  await settle()
  assert.deepEqual(replies.map(r => r.id), ['partial', 'empty'])
  send('late', winter)
  inbox.dispose()
  save(true)
  await settle()
  assert.equal(replies.length, 2)
  assert.deepEqual(holidays.month(2027, 0), {})
})

test('真实页面在推送后保留选中日期，显示休、班及普通日周数，离页后停止刷新', async () => {
  // 冻结「今天」为 2026-12-31（非节假日），避免在元旦假期运行时 1 月 2 日额外带上 today 标记
  const RealDate = globalThis.Date
  class FixedDate extends RealDate {
    constructor(...args) {
      if (args.length === 0) super(2026, 11, 31)
      else super(...args)
    }
  }
  globalThis.Date = FixedDate
  try {
  const calendarCircle = await load('calendarCircle')
  const { send } = setup('bad-json')
  const script = readFileSync(new URL('../src/pages/calendar/calendar.ux', import.meta.url), 'utf8')
    .split('<script>')[1].split('</script>')[0]
    .replace(/^import .*$/gm, '').replace('export default life(', 'return (')
  const loadDef = (shape, screen) => Function('g', 'holidays', 'calendar', 'lunarUtil', 'calendarCircle', 'SCREEN', 'SHAPE', script)(
    g, holidays, calendar, lunar, calendarCircle, screen, shape
  )
  const def = loadDef('pill-shaped', { w: 212, h: 520, shape: 'pill-shaped' })
  const page = { ...def, ...def.data, $valid: true }
  page.onShow()
  Object.assign(page, { year: 2027, month: 0, day: 1 })
  page.update()
  assert.match(page.weekText, /第53周/)
  send('new', winter)
  assert.equal(page.weekText, '星期五 · 元旦（休）')
  assert.equal(page.cells.length, 42)
  assert.equal(page.cells[5].cls, 'selRest')
  assert.equal(page.cells[6].cls, 'dayRest')
  assert.equal(page.cells[35].cls, 'dayWork')
  assert.equal(page.weekClass, 'restText')
  assert.equal(page.weekColor, '#5BE0B2')
  assert.equal(page.day, 1)
  page.pick(page.cells.find(c => c.d === 31))
  assert.equal(page.weekText, '星期日 · 春节补班（班）')
  assert.equal(page.cells[35].cls, 'selWork')
  assert.equal(page.weekClass, 'workText')
  assert.equal(page.weekColor, '#FFC052')
  page.pick(page.cells.find(c => c.d === 15))
  assert.match(page.weekText, /星期五\s+第2周/)
  assert.equal(page.weekClass, '')
  assert.equal(page.weekColor, 'rgba(255,255,255,0.60)')
  assert.equal(page.cells[19].cls, 'sel')
  page.shift(-1)
  assert.equal(page.monthText, '2026年12月')
  page.shift(1)
  page.pick({ d: 1 })
  page.onHide()
  send('clear', { '2027-01': [] })
  assert.equal(page.weekText, '星期五 · 元旦（休）')
  page.onDestroy()
  // 圆屏分支同步验证：calRows 渲染放假/补班配色与边框
  const cDef = loadDef('circle', { w: 466, h: 466, shape: 'circle', ppi: 326, mask: { cx: 232, cy: 232, r: 231 } })
  const cPage = { ...cDef, ...cDef.data, $valid: true }
  cPage.onShow()
  send('cnew', winter)
  Object.assign(cPage, { year: 2027, month: 0, day: 1 })
  cPage.update()
  const cFlat = cPage.calRows.flatMap(r => r.cells)
  assert.equal(cFlat.find(c => c.d === 1).bg, '#0D6EFF')
  assert.equal(cFlat.find(c => c.d === 1).bc, '#49DAA6')
  assert.equal(cFlat.find(c => c.d === 2).bg, '#0B2A23')
  assert.equal(cFlat.find(c => c.d === 31).bg, '#37260C')
  assert.equal(cPage.weekColor, '#5BE0B2')
  cPage.onHide()
  cPage.onDestroy()
  inbox.dispose()
  link.dispose()
  } finally {
    globalThis.Date = RealDate
  }
})

test('今天恰逢放假或补班时保留今日标记，普通周末和空格不误标', () => {
  const marks = { 1: { work: false }, 31: { work: true } }
  const grid = day => calendar.buildMonthCells(2027, 0, 15, new Date(2027, 0, day), marks)
  assert.equal(grid(1)[5].cls, 'todayRest')
  assert.equal(grid(31)[35].cls, 'todayWork')
  assert.equal(grid(4)[8].cls, 'today')
  assert.equal(grid(4)[13].cls, '')
  assert.equal(grid(4)[0].cls, '')
})
