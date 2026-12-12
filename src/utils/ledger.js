import time from './time.js'
import pager from './pager.js'

// 分类名也是持久化的标识，改名时需迁移已有记录。
const EXPENSE = ['餐食', '出行', '饮品', '购物', '居家', '娱乐', '其他', '零食', '生鲜', '衣物',
  '学习', '通讯', '房租', '水电', '医疗', '运动', '旅行', '宠物', '人情']
const INCOME = ['收入', '工资', '奖金', '兼职', '礼金']
const DEFAULTS = ['餐食', '出行', '饮品', '购物', '居家', '娱乐', '其他', '收入']
const KEY = 'ledger'
const LIMIT = 1000
const NOTE_LEN = 20

function income(cat) {
  return INCOME.indexOf(cat) >= 0
}

function known(cat) {
  return income(cat) || EXPENSE.indexOf(cat) >= 0
}

function validAmount(n) {
  return typeof n === 'number' && n > 0 && n <= 99999999 && Math.floor(n) === n
}

function valid(entry) {
  return entry && known(entry.cat) && validAmount(entry.amount) &&
    typeof entry.day === 'string' && entry.day.length === 10 && time.parseDate(entry.day) &&
    typeof entry.note === 'string' && entry.note.length <= NOTE_LEN
}

// 只在进入工具时校验快照。读到损坏的账本时不以空账本覆盖。
function read(kv) {
  const book = kv.get(KEY, null)
  if (book === null) return { budget: 0, pins: DEFAULTS.slice(), rows: [], seq: 0 }
  if (!book || !Array.isArray(book.rows) || !Array.isArray(book.pins) ||
      book.pins.length !== DEFAULTS.length || (book.budget !== 0 && !validAmount(book.budget)) ||
      !(book.seq >= 0 && book.seq < 9007199254740991 && Math.floor(book.seq) === book.seq)) return null
  for (let i = 0; i < book.pins.length; i++) {
    if (!known(book.pins[i]) || book.pins.indexOf(book.pins[i]) !== i) return null
  }
  const ids = {}
  for (let i = 0; i < book.rows.length; i++) {
    const r = book.rows[i]
    if (!valid(r) || !(r.id > 0 && Math.floor(r.id) === r.id) || r.id > book.seq || ids[r.id]) return null
    ids[r.id] = true
  }
  return book
}

function save(kv, book) {
  kv.set(KEY, book)
  kv.flush()
  return book
}

function budget(kv, book, amount) {
  if (amount !== 0 && !validAmount(amount)) return null
  return save(kv, Object.assign({}, book, { budget: amount }))
}

// 已在快捷区的分类直接交换位置，保证入口不重复。
function swap(kv, book, from, to) {
  const pins = book.pins.slice()
  const a = pins.indexOf(from)
  const b = pins.indexOf(to)
  if (a < 0 || !known(to)) return null
  pins[a] = to
  if (b >= 0) pins[b] = from
  return save(kv, Object.assign({}, book, { pins }))
}

function find(book, id) {
  for (let i = 0; i < book.rows.length; i++) {
    if (book.rows[i].id === id) return book.rows[i]
  }
  return null
}

// 新增、编辑和删除均替换 KV 对象，避免原地改数组绕开 kv.set 的相等判定。
function write(kv, book, entry, today, remove) {
  if (!valid(entry) || (!remove && entry.day > today)) return null
  const old = entry.id ? find(book, entry.id) : null
  if (entry.id && !old) return null
  if (!old && (remove || book.rows.length >= LIMIT)) return null
  const seq = old ? book.seq : book.seq + 1
  const rows = book.rows.slice()
  if (old) rows.splice(rows.indexOf(old), 1)
  if (!remove) {
    const row = { id: old ? old.id : seq, day: entry.day, cat: entry.cat, amount: entry.amount, note: entry.note }
    let i = 0
    while (i < rows.length && (rows[i].day > row.day || (rows[i].day === row.day && rows[i].id > row.id))) i++
    rows.splice(i, 0, row)
  }
  return save(kv, { seq, rows, pins: book.pins, budget: book.budget })
}

function monthAt(day, offset) {
  const d = time.parseDate(day.slice(0, 7) + '-01')
  return time.formatDate(new Date(d.getFullYear(), d.getMonth() + offset, 1)).slice(0, 7)
}

// 每天开头把月预算余款分给含今天在内的剩余日，再减当日支出。
// 收入不抵扣支出，负数表示超支。除不尽的分留到月底。
function dashboard(book, today) {
  const d = time.parseDate(today)
  const days = time.daysInMonth(d.getFullYear(), d.getMonth() + 1)
  const since = time.formatDate(new Date(d.getFullYear(), d.getMonth(), d.getDate() - 14))
  const month = today.slice(0, 7)
  let spent = 0
  let received = 0
  let total = 0
  let recent = 0
  let first = today
  book.rows.forEach((r) => {
    if (r.day > today) return
    if (income(r.cat)) {
      if (r.day === today) received += r.amount
      return
    }
    if (r.day < first) first = r.day
    if (r.day === today) spent += r.amount
    else if (r.day >= since) recent += r.amount
    if (r.day.slice(0, 7) === month) total += r.amount
  })
  const balance = book.budget - total
  const allowance = Math.floor(Math.max(0, balance + spent) / (days - d.getDate() + 1))
  const average = first <= since ? Math.round(recent / 14) : null
  return { spent, received, total, balance, left: allowance - spent,
    average, suggestion: average === null ? 0 : Math.min(99999999, Math.round(recent * days / 14)) }
}

// 只给当前页创建展示项。明细和排行共用月份，跨年比较同样按本地日历算。
function report(book, month, today, ranking, page) {
  const prev = monthAt(month, -1)
  const totals = {}
  let spent = 0
  let received = 0
  let previous = 0
  let count = 0
  book.rows.forEach((r) => {
    const key = r.day.slice(0, 7)
    if (key === prev && !income(r.cat)) previous += r.amount
    if (key !== month) return
    count++
    if (income(r.cat)) received += r.amount
    else {
      spent += r.amount
      totals[r.cat] = (totals[r.cat] || 0) + r.amount
    }
  })
  const keys = Object.keys(totals).sort((a, b) => totals[b] - totals[a])
  const pages = pager.count(ranking ? keys.length : count)
  page = pager.clamp(page, pages)
  const start = pager.start(page)
  const rows = []
  if (ranking) {
    keys.slice(start, start + pager.SIZE).forEach((cat) => {
      rows.push({ cat, amount: totals[cat], ratio: Math.round(totals[cat] * 100 / spent) })
    })
  } else {
    let skip = start
    for (let i = 0; i < book.rows.length && rows.length < pager.SIZE; i++) {
      const r = book.rows[i]
      if (r.day.slice(0, 7) !== month) continue
      if (skip > 0) skip--
      else rows.push(r)
    }
  }
  const days = month === today.slice(0, 7) ? Number(today.slice(8)) :
    time.daysInMonth(Number(month.slice(0, 4)), Number(month.slice(5)))
  return { rows, count, page, pages, spent, received, previous, average: Math.round(spent / days) }
}

export default { EXPENSE, INCOME, LIMIT, NOTE_LEN, income, read, budget, swap, find, write, monthAt, dashboard, report }
