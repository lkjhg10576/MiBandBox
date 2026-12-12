// node tests/ledger.mjs
import assert from 'node:assert/strict'
import ledger from '../src/utils/ledger.js'
import { cents, money, preview } from '../src/utils/money.js'
import pager from '../src/utils/pager.js'
import { snapshotJson, validateSnapshot } from '../src/utils/backupProtocol.js'

function store() {
  const data = {}
  return {
    data, writes: 0,
    get(key, fallback) { return data[key] === undefined ? fallback : data[key] },
    set(key, value) { assert.notEqual(data[key], value); data[key] = value },
    flush() { this.writes++ }
  }
}

const kv = store()
let book = ledger.read(kv)
assert.equal(kv.writes, 0)
assert.equal(new Set(ledger.EXPENSE.concat(ledger.INCOME)).size, 24)
assert.equal(book.pins.length, 8)
assert.equal(book.budget, 0)
for (const bad of ['', '.', '-1', 'abc', '1.005', '1e3', '1000000', '1.2.3', ' 1']) {
  assert.equal(cents(bad), null)
}
for (const [input, n] of [['0', 0], ['0.01', 1], ['1.', 100], ['12.5', 1250], ['19.99', 1999], ['999999.99', 99999999]]) {
  assert.equal(cents(input), n)
  assert.equal(cents(money(n)), n)
}
assert.equal(money(-1), '-0.01')
assert.equal(cents('0.10') + cents('0.20'), 30)
assert.equal(preview('left', 100, 101), '今日将超 0.01')
assert.equal(preview('income', 120, 170), '今日收入 2.90')
assert.equal(preview('spent', 20, 50), '今日支出 0.70')
assert.equal(ledger.monthAt('2027-01', -1), '2026-12')
assert.equal(ledger.monthAt('2026-12-31', 1), '2027-01')

function add(day, cat, amount, note = '') {
  book = ledger.write(kv, book, { day, cat, amount, note }, day)
  assert.ok(book)
}
const today = '2024-02-28'
book = ledger.budget(kv, book, 10001)
add('2024-01-31', '出行', 999)
add('2024-02-27', '餐食', 5000)
add(today, '饮品', 1200)
add(today, '工资', 99000)
let d = ledger.dashboard(book, today)
assert.equal(d.received, 99000)
assert.equal(d.spent, 1200)
assert.equal(d.left, 1300)
assert.equal(d.balance, 3801)
assert.equal(d.average, Math.round(5000 / 14))
assert.equal(d.suggestion, Math.round(5000 * 29 / 14))
assert.equal(ledger.dashboard(book, '2024-02-29').left, 3801)
assert.equal(ledger.dashboard(book, '2024-03-01').left, Math.floor(10001 / 31))
const before = book
book = ledger.write(kv, book, { ...book.rows[1], amount: 5100, note: '聚餐', cat: '餐食' }, today)
assert.equal(ledger.dashboard(book, today).left, -2600)
assert.equal(ledger.dashboard(book, today).balance, -99)
assert.equal(ledger.dashboard(book, '2024-02-29').left, 0)
assert.equal(before.rows[1].amount, 1200)
let r = ledger.report(book, '2024-02', today, true, 1)
assert.deepEqual(r.rows, [{ cat: '餐食', amount: 10100, ratio: 100 }])
assert.equal(r.previous, 999)
assert.equal(r.count, 3)
assert.equal(r.average, Math.round(10100 / 28))
assert.equal(ledger.report(book, '2024-02', '2024-03-01', true, 1).average, Math.round(10100 / 29))
book = ledger.write(kv, book, { ...book.rows[1], day: '2024-01-30' }, today)
assert.equal(book.rows[3].note, '聚餐')
assert.equal(ledger.dashboard(book, today).spent, 0)
book = ledger.write(kv, book, book.rows[3], today, true)
assert.equal(book.rows.length, 3)
const writes = kv.writes
for (const bad of [{ amount: 0 }, { amount: 1.2 }, { cat: '未知' }, { day: '2024-02-30' }, { day: '2024-03-01' }, { id: 888 }]) {
  assert.equal(ledger.write(kv, book, { ...book.rows[0], ...bad }, today), null)
}
assert.equal(kv.writes, writes)
book = ledger.budget(kv, book, 0)
book = ledger.swap(kv, book, '餐食', '出行')
assert.deepEqual(book.pins.slice(0, 2), ['出行', '餐食'])
book = ledger.swap(kv, book, '出行', '奖金')
assert.equal(book.pins[0], '奖金')
assert.equal(new Set(book.pins).size, 8)
for (let i = 0; i < 10; i++) add(today, ledger.EXPENSE[i], 100 + i)
r = ledger.report(book, '2024-02', today, false, 100)
assert.equal(r.page, pager.count(12))
assert.equal(r.rows.length, 12 % pager.SIZE)
r = ledger.report(book, '2024-02', today, true, 1)
assert.equal(r.rows.length, pager.SIZE)
assert.equal(r.rows[0].cat, '餐食')
assert.ok(r.rows[1].amount > r.rows[2].amount)
while (book.rows.length < ledger.LIMIT) add(today, '餐食', 1)
assert.equal(ledger.write(kv, book, { day: today, cat: '餐食', amount: 1, note: '' }, today), null)
assert.equal(ledger.read(kv).rows.length, ledger.LIMIT)
const saved = JSON.parse(snapshotJson({ kv: kv.data }))
assert.ok(validateSnapshot(saved).ok)
const restored = store()
Object.assign(restored.data, saved.kv)
assert.deepEqual(ledger.read(restored), book)
restored.data.ledger.rows[0].amount = -1
assert.equal(ledger.read(restored), null)
assert.equal(restored.writes, 0)
console.log('记账测试通过，覆盖金额、预览、闰月、换年、收支、改删、排行、分页、容量及备份恢复。')
