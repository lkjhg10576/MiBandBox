/**
 * 高级计算器表达式编辑器（纯 JS，无 UI 依赖）：
 *   - 支持光标移动（左/右/行首/行尾/上行/下行/点选行）
 *   - 原子块编辑（函数名、Ans、<=/>=、^2/^3）
 *   - 函数自动配对括号、多参数函数（root/logb）参数提示与「下一项」
 *   - 智能 ±（仅翻转当前操作数）、10^、常数 e 与科学计数 E 区分
 *   - 重复小数点/无效关系符即时阻止、连续二元运算符替换、保留负号
 *   - 撤销栈（清空与修改均可撤销）、轻量方程语法检查、光标跟随窗口展示
 *   - 上限保护：256 字符、32 层嵌套、3 行方程（\n 与 ; 统一计数）
 */
import calc from './calc.js'

const MAX_LEN = 256
const MAX_DEPTH = 32
const MAX_LINES = 3
const MAX_UNDO = 12

const ATOMS = [
  'logb(', 'root(', 'sqrt(', 'asin(', 'acos(', 'atan(',
  'sin(', 'cos(', 'tan(', 'log(', 'inv(', 'ln(',
  'Ans', '>=', '<=', '^2', '^3'
]

const ONE_ARG_FNS = [
  'sin(', 'cos(', 'tan(', 'asin(', 'acos(', 'atan(', 'ln(', 'log(', 'inv(', 'sqrt('
]
const TWO_ARG_FNS = ['root(', 'logb(']
const BIN_OPS = ['+', '-', '*', '/', '^']
const RELS = ['=', '<', '>', '<=', '>=']
const CONTINUE_OPS = ['+', '-', '*', '/', '^', '%', '!', '^2', '^3', '°']

function createState(expr) {
  const s = String(expr || '')
  return {
    expr: s,
    cursor: s.length,
    undo: []
  }
}

function pushUndo(st) {
  const prev = st.undo ? st.undo.slice() : []
  const top = prev.length ? prev[prev.length - 1] : null
  if (top && top.expr === st.expr && top.cursor === st.cursor) return prev
  prev.push({ expr: st.expr, cursor: st.cursor })
  if (prev.length > MAX_UNDO) prev.shift()
  return prev
}

function atomBefore(expr, cursor) {
  for (let i = 0; i < ATOMS.length; i++) {
    const a = ATOMS[i]
    if (cursor >= a.length && expr.slice(cursor - a.length, cursor) === a) return a
  }
  return cursor > 0 ? expr[cursor - 1] : ''
}

function atomAfter(expr, cursor) {
  for (let i = 0; i < ATOMS.length; i++) {
    const a = ATOMS[i]
    if (expr.slice(cursor, cursor + a.length) === a) return a
  }
  return cursor < expr.length ? expr[cursor] : ''
}

function parenDepth(expr) {
  let d = 0
  let maxD = 0
  for (let i = 0; i < expr.length; i++) {
    if (expr[i] === '(') {
      d++
      if (d > maxD) maxD = d
    } else if (expr[i] === ')' && d > 0) {
      d--
    }
  }
  return maxD
}

function countLines(expr) {
  let n = 1
  for (let i = 0; i < expr.length; i++) {
    if (expr[i] === '\n' || expr[i] === ';') n++
  }
  return n
}

/** 获取光标所在行（\n 或 ; 切分）的起止索引 */
function currentClauseBounds(expr, cursor) {
  let start = 0
  for (let i = cursor - 1; i >= 0; i--) {
    if (expr[i] === '\n' || expr[i] === ';') {
      start = i + 1
      break
    }
  }
  let end = expr.length
  for (let i = cursor; i < expr.length; i++) {
    if (expr[i] === '\n' || expr[i] === ';') {
      end = i
      break
    }
  }
  return { start, end }
}

/** 获取光标所在 \n 物理行的起止索引与行号 */
function physicalLines(expr) {
  const lines = []
  let start = 0
  for (let i = 0; i <= expr.length; i++) {
    if (i === expr.length || expr[i] === '\n') {
      lines.push({ start, end: i, text: expr.slice(start, i) })
      start = i + 1
    }
  }
  return lines
}

function activeLineIndex(lines, cursor) {
  for (let i = 0; i < lines.length; i++) {
    if (cursor >= lines[i].start && cursor <= lines[i].end) return i
  }
  return lines.length - 1
}

function isValueEnd(expr, pos) {
  if (pos <= 0) return false
  const ch = expr[pos - 1]
  if (/[0-9x-zπe)!%°]/.test(ch)) return true
  if (pos >= 3 && expr.slice(pos - 3, pos) === 'Ans') return true
  if (ch === '|') {
    const b = currentClauseBounds(expr, pos)
    let cnt = 0
    for (let i = b.start; i < pos; i++) if (expr[i] === '|') cnt++
    return cnt > 0 && cnt % 2 === 0
  }
  return false
}

function isClausePrefixChar(ch) {
  return !ch || ch === '(' || ch === ',' || ch === ';' || ch === '\n' || ch === '=' || ch === '<' || ch === '>'
}

function relBefore(expr, pos) {
  if (pos >= 2) {
    const two = expr.slice(pos - 2, pos)
    if (two === '<=' || two === '>=') return two
  }
  if (pos >= 1) {
    const one = expr[pos - 1]
    if (one === '=' || one === '<' || one === '>') return one
  }
  return ''
}

function clauseHasRel(clauseText) {
  return /<=|>=|[=<>]/.test(clauseText)
}

function isInNumberWithDot(expr, cursor) {
  let l = cursor
  while (l > 0 && /[0-9.]/.test(expr[l - 1])) l--
  let r = cursor
  while (r < expr.length && /[0-9.]/.test(expr[r])) r++
  return expr.slice(l, r).indexOf('.') >= 0
}

function isAfterNumberForSci(expr, cursor) {
  let l = cursor
  while (l > 0 && /[0-9.]/.test(expr[l - 1])) l--
  const seg = expr.slice(l, cursor)
  if (!seg || !/[0-9]/.test(seg)) return false
  // 已经处于科学计数法指数段中不再插 E
  if (l >= 2 && (expr[l - 1] === 'E' || expr[l - 1] === 'e') && /[0-9]/.test(expr[l - 2])) return false
  if (l >= 3 && (expr[l - 1] === '+' || expr[l - 1] === '-') && (expr[l - 2] === 'E' || expr[l - 2] === 'e')) return false
  return true
}

/** 当前光标是否位于多参数函数 root( / logb( 内，用于提示与「下一项」 */
function getArgHint(expr, cursor) {
  const stack = []
  let i = 0
  while (i < cursor) {
    let matchedFn = null
    for (let k = 0; k < TWO_ARG_FNS.length; k++) {
      const f = TWO_ARG_FNS[k]
      if (expr.slice(i, i + f.length) === f) {
        matchedFn = f.slice(0, -1)
        i += f.length
        break
      }
    }
    if (matchedFn) {
      stack.push({ fn: matchedFn, argIndex: 0, start: i })
      continue
    }
    if (expr[i] === '(') stack.push({ fn: '', argIndex: 0, start: i + 1 })
    else if (expr[i] === ')' && stack.length) stack.pop()
    else if (expr[i] === ',' && stack.length) stack[stack.length - 1].argIndex++
    i++
  }
  for (let s = stack.length - 1; s >= 0; s--) {
    const top = stack[s]
    if (top.fn === 'root') {
      return {
        fn: 'root',
        argIndex: top.argIndex,
        label: top.argIndex === 0 ? '第1项：根指数 n' : '第2项：被开方数 x'
      }
    }
    if (top.fn === 'logb') {
      return {
        fn: 'logb',
        argIndex: top.argIndex,
        label: top.argIndex === 0 ? '第1项：底数 a' : '第2项：真数 x'
      }
    }
  }
  return null
}

function withExpr(st, expr, cursor, blocked) {
  if (expr.length > MAX_LEN) return { ...st, blocked: '已达 256 字符上限' }
  if (parenDepth(expr) > MAX_DEPTH) return { ...st, blocked: '括号嵌套最多 32 层' }
  const cur = Math.max(0, Math.min(expr.length, cursor))
  return {
    expr,
    cursor: cur,
    undo: pushUndo(st),
    blocked: blocked || null
  }
}

/** 仅翻转光标前当前操作数的正负号 */
function applySign(st) {
  const s = st.expr
  const cur = st.cursor
  if (!s) return withExpr(st, '-', 1)

  const b = currentClauseBounds(s, cur)
  const before = s.slice(0, cur)
  const after = s.slice(cur)

  // 光标刚好在空位或运算符后：插入/取消负号
  if (cur === b.start || isClausePrefixChar(before[before.length - 1]) || /[*\/^]$/.test(before)) {
    if (before.slice(-1) === '-' && (cur - 1 === b.start || isClausePrefixChar(before[before.length - 2]) || /[*\/^]$/.test(before.slice(0, -1)))) {
      return withExpr(st, before.slice(0, -1) + after, cur - 1)
    }
    return withExpr(st, before + '-' + after, cur + 1)
  }

  // 若光标紧跟 (-operand) 闭合括号：直接去括号和负号
  if (before[before.length - 1] === ')') {
    let d = 0
    let openIdx = -1
    for (let i = before.length - 1; i >= b.start; i--) {
      if (before[i] === ')') d++
      else if (before[i] === '(') {
        d--
        if (d === 0) {
          openIdx = i
          break
        }
      }
    }
    if (openIdx >= b.start && before[openIdx + 1] === '-') {
      const inner = before.slice(openIdx + 2, before.length - 1)
      const next = before.slice(0, openIdx) + inner + after
      return withExpr(st, next, openIdx + inner.length)
    }
  }

  // 向前找当前操作数起点（遇到二元符、关系符、左括号、逗号、分隔符停止）
  let start = cur
  let pDepth = 0
  let inBar = false
  while (start > b.start) {
    const ch = s[start - 1]
    if (ch === ')') {
      pDepth++
      start--
      continue
    }
    if (ch === '(') {
      if (pDepth > 0) {
        pDepth--
        start--
        // 连带紧邻的函数名一起纳入操作数（如 sin(30)）
        if (pDepth === 0) {
          while (start > b.start && /[a-zA-Z√ⁿₐ]/.test(s[start - 1])) start--
        }
        continue
      }
      break
    }
    if (ch === '|' && pDepth === 0) {
      if (!inBar) {
        inBar = true
        start--
        continue
      }
      start--
      inBar = false
      break
    }
    if (pDepth === 0 && !inBar && (ch === '+' || ch === '-' || ch === '*' || ch === '/' || ch === '^' || ch === '=' || ch === '<' || ch === '>' || ch === ',')) {
      break
    }
    start--
  }

  const operand = s.slice(start, cur)
  if (!operand) return withExpr(st, before + '-' + after, cur + 1)

  const prefix = s.slice(0, start)
  const prevCh = start > b.start ? s[start - 1] : ''
  const prevPrevCh = start - 1 > b.start ? s[start - 2] : ''

  // 已是一元负号开头：去掉 -
  if (prevCh === '-' && (start - 1 === b.start || isClausePrefixChar(prevPrevCh))) {
    return withExpr(st, prefix.slice(0, -1) + operand + after, cur - 1)
  }
  // 紧跟在 (- 后且后面是 )：unwrap
  if (prevCh === '-' && prevPrevCh === '(' && after[0] === ')') {
    return withExpr(st, prefix.slice(0, -2) + operand + after.slice(1), cur - 2)
  }
  // 位于二元运算符后：包成 (-operand)
  if (prevCh === '+' || prevCh === '-' || prevCh === '*' || prevCh === '/' || prevCh === '^') {
    const wrapped = '(-' + operand + ')'
    return withExpr(st, prefix + wrapped + after, start + wrapped.length)
  }
  // 位于句首 / 括号内首项 / 关系符后：直接加 -
  return withExpr(st, prefix + '-' + operand + after, cur + 1)
}

function jumpNextArg(st) {
  const s = st.expr
  const cur = st.cursor
  const hint = getArgHint(s, cur)
  if (!hint) return { ...st, blocked: '当前不在多参数函数内' }
  // 向右查找同层 ',' 或 ')'
  let d = 0
  for (let i = cur; i < s.length; i++) {
    const ch = s[i]
    if (ch === '(') d++
    else if (ch === ')') {
      if (d === 0) {
        if (hint.argIndex === 0) {
          return withExpr(st, s.slice(0, i) + ',' + s.slice(i), i + 1)
        }
        return { ...st, cursor: i + 1, blocked: null }
      }
      d--
    } else if (ch === ',' && d === 0) {
      return { ...st, cursor: i + 1, blocked: null }
    }
  }
  return withExpr(st, s.slice(0, cur) + ',' + s.slice(cur), cur + 1)
}

function insertToken(st, v) {
  const s = st.expr
  const cur = st.cursor
  const before = s.slice(0, cur)
  const after = s.slice(cur)

  if (v === 'NEXT_ARG') return jumpNextArg(st)
  if (v === 'SIGN') return applySign(st)
  if (v === 'ENTER') {
    if (!s || !s.trim()) return { ...st, blocked: '请先输入当前行' }
    if (countLines(s) >= MAX_LINES) return { ...st, blocked: '最多 3 行方程' }
    const b = currentClauseBounds(s, cur)
    if (cur === b.start && s.slice(b.start, b.end).length === 0) return { ...st, blocked: '当前行为空' }
    if (before.slice(-1) === '\n' || before.slice(-1) === ';') return { ...st, blocked: '不能连续换行' }
    return withExpr(st, before + '\n' + after, cur + 1)
  }
  if (v === ';') {
    if (!s) return { ...st, blocked: '请先输入当前行' }
    if (countLines(s) >= MAX_LINES) return { ...st, blocked: '最多 3 行方程' }
    if (before.slice(-1) === '\n' || before.slice(-1) === ';') return { ...st, blocked: '不能连续分句' }
    return withExpr(st, before + '\n' + after, cur + 1)
  }
  if (v === 'POW10') {
    const needMul = isValueEnd(s, cur)
    const piece = needMul ? '*10^' : '10^'
    return withExpr(st, before + piece + after, cur + piece.length)
  }
  if (v === 'EE') {
    if (!isAfterNumberForSci(s, cur)) return { ...st, blocked: '请先输入数字再输入 EE' }
    return withExpr(st, before + 'E' + after, cur + 1)
  }
  if (v === 'e') {
    // 键盘常数 e 与科学计数法彻底分离：数字/值后显式补 *e
    const prevCh = before.slice(-1)
    const needMul = /[0-9.]/.test(prevCh)
    const piece = needMul ? '*e' : 'e'
    return withExpr(st, before + piece + after, cur + piece.length)
  }
  if (TWO_ARG_FNS.indexOf(v) >= 0) {
    if (parenDepth(s + '()') > MAX_DEPTH) return { ...st, blocked: '括号嵌套最多 32 层' }
    const piece = v + ',)'
    return withExpr(st, before + piece + after, cur + v.length)
  }
  if (ONE_ARG_FNS.indexOf(v) >= 0) {
    if (parenDepth(s + '()') > MAX_DEPTH) return { ...st, blocked: '括号嵌套最多 32 层' }
    const piece = v + ')'
    return withExpr(st, before + piece + after, cur + v.length)
  }
  if (v === '|') {
    const b = currentClauseBounds(s, cur)
    let cnt = 0
    for (let i = b.start; i < cur; i++) if (s[i] === '|') cnt++
    if (cnt % 2 === 1) {
      if (after[0] === '|') return { ...st, cursor: cur + 1, blocked: null }
      return withExpr(st, before + '|' + after, cur + 1)
    }
    return withExpr(st, before + '||' + after, cur + 1)
  }
  if (v === ')') {
    if (after[0] === ')') return { ...st, cursor: cur + 1, blocked: null }
    return withExpr(st, before + ')' + after, cur + 1)
  }
  if (v === '.') {
    if (isInNumberWithDot(s, cur)) return { ...st, blocked: '同一数字不能有多个小数点' }
    const prev = before.slice(-1)
    const piece = !prev || !/[0-9]/.test(prev) ? '0.' : '.'
    return withExpr(st, before + piece + after, cur + piece.length)
  }
  if (RELS.indexOf(v) >= 0) {
    const adjRel = relBefore(s, cur)
    if (adjRel) {
      return withExpr(st, before.slice(0, before.length - adjRel.length) + v + after, cur - adjRel.length + v.length)
    }
    const b = currentClauseBounds(s, cur)
    const clause = s.slice(b.start, b.end)
    if (!clause.trim()) return { ...st, blocked: '请先输入左侧表达式' }
    if (clauseHasRel(clause)) return { ...st, blocked: '每行只能有一个关系符' }
    return withExpr(st, before + v + after, cur + v.length)
  }
  if (BIN_OPS.indexOf(v) >= 0) {
    const prev = before.slice(-1)
    const prevPrev = before.slice(-2, -1)
    const atPrefix = !prev || isClausePrefixChar(prev)
    if (v === '-') {
      if (prev === '+') return withExpr(st, before.slice(0, -1) + '-' + after, cur)
      if (prev === '-') return { ...st, blocked: null }
      return withExpr(st, before + '-' + after, cur + 1)
    }
    if (atPrefix) return { ...st, blocked: '不能在此处输入运算符' }
    if (BIN_OPS.indexOf(prev) >= 0) {
      // 前面是 "*-" 等一元负号时拒绝用二元符覆盖成非法 "**"
      if (prev === '-' && isClausePrefixChar(prevPrev)) return { ...st, blocked: '此处需要数字或变量' }
      if (prev === '-' && (prevPrev === '*' || prevPrev === '/' || prevPrev === '^')) {
        return withExpr(st, before.slice(0, -2) + v + after, cur - 2 + v.length)
      }
      return withExpr(st, before.slice(0, -1) + v + after, cur - 1 + v.length)
    }
    return withExpr(st, before + v + after, cur + v.length)
  }
  if (v === ',') {
    const hint = getArgHint(s, cur)
    if (!hint) return { ...st, blocked: '逗号仅用于 n√ / logb 参数分隔' }
    return withExpr(st, before + ',' + after, cur + 1)
  }
  return withExpr(st, before + v + after, cur + v.length)
}

function backspace(st) {
  const s = st.expr
  const cur = st.cursor
  if (cur <= 0) return { ...st, blocked: null }
  const a = atomBefore(s, cur)
  // 若删的是刚自动补全的空函数 / 空绝对值，连同闭合符号一起删
  if (TWO_ARG_FNS.indexOf(a) >= 0 && s.slice(cur, cur + 2) === ',)') {
    return withExpr(st, s.slice(0, cur - a.length) + s.slice(cur + 2), cur - a.length)
  }
  if (ONE_ARG_FNS.indexOf(a) >= 0 && s[cur] === ')') {
    return withExpr(st, s.slice(0, cur - a.length) + s.slice(cur + 1), cur - a.length)
  }
  if (a === '|' && s[cur] === '|') {
    const b = currentClauseBounds(s, cur)
    let cnt = 0
    for (let i = b.start; i < cur; i++) if (s[i] === '|') cnt++
    if (cnt % 2 === 1) return withExpr(st, s.slice(0, cur - 1) + s.slice(cur + 1), cur - 1)
  }
  return withExpr(st, s.slice(0, cur - a.length) + s.slice(cur), cur - a.length)
}

function clear(st) {
  if (!st.expr) return { ...st, blocked: null }
  return { expr: '', cursor: 0, undo: pushUndo(st), blocked: null }
}

function undo(st) {
  if (!st.undo || !st.undo.length) return { ...st, blocked: '没有可撤销操作' }
  const stack = st.undo.slice()
  const prev = stack.pop()
  return { expr: prev.expr, cursor: prev.cursor, undo: stack, blocked: null }
}

function moveLeft(st) {
  if (st.cursor <= 0) return st
  const a = atomBefore(st.expr, st.cursor)
  return { ...st, cursor: Math.max(0, st.cursor - a.length), blocked: null }
}

function moveRight(st) {
  if (st.cursor >= st.expr.length) return st
  const a = atomAfter(st.expr, st.cursor)
  return { ...st, cursor: Math.min(st.expr.length, st.cursor + a.length), blocked: null }
}

function moveHome(st) {
  const lines = physicalLines(st.expr)
  const idx = activeLineIndex(lines, st.cursor)
  return { ...st, cursor: lines[idx].start, blocked: null }
}

function moveEnd(st) {
  const lines = physicalLines(st.expr)
  const idx = activeLineIndex(lines, st.cursor)
  return { ...st, cursor: lines[idx].end, blocked: null }
}

function movePrevLine(st) {
  const lines = physicalLines(st.expr)
  const idx = activeLineIndex(lines, st.cursor)
  if (idx <= 0) return st
  const col = st.cursor - lines[idx].start
  const target = lines[idx - 1]
  return { ...st, cursor: Math.min(target.end, target.start + col), blocked: null }
}

function moveNextLine(st) {
  const lines = physicalLines(st.expr)
  const idx = activeLineIndex(lines, st.cursor)
  if (idx >= lines.length - 1) return st
  const col = st.cursor - lines[idx].start
  const target = lines[idx + 1]
  return { ...st, cursor: Math.min(target.end, target.start + col), blocked: null }
}

function selectLine(st, lineIdx) {
  const lines = physicalLines(st.expr)
  if (lineIdx < 0 || lineIdx >= lines.length) return st
  return { ...st, cursor: lines[lineIdx].end, blocked: null }
}

/** 光标跟随窗口裁剪 */
function windowLine(disp, dispCur, maxChars, showCursor) {
  const marker = showCursor ? '▏' : ''
  const limit = Math.max(8, maxChars || 16)
  if (disp.length <= limit) {
    if (!showCursor) return disp
    return disp.slice(0, dispCur) + marker + disp.slice(dispCur)
  }
  let start = Math.max(0, dispCur - Math.floor(limit * 0.7))
  if (start + limit > disp.length) start = Math.max(0, disp.length - limit)
  const end = Math.min(disp.length, start + limit)
  const prefix = start > 0 ? '…' : ''
  const suffix = end < disp.length ? '…' : ''
  const sub = disp.slice(start, end)
  if (!showCursor) return prefix + sub + suffix
  const relCur = Math.max(0, Math.min(sub.length, dispCur - start))
  return prefix + sub.slice(0, relCur) + marker + sub.slice(relCur) + suffix
}

const LINE_BADGES = ['①', '②', '③']

/** 生成给界面直接渲染的显示行数组 */
function displayLines(expr, cursor, maxChars, isEqMode, showCursor) {
  const lines = physicalLines(expr)
  const act = activeLineIndex(lines, cursor)
  const multi = isEqMode || lines.length > 1
  const out = []
  for (let i = 0; i < lines.length; i++) {
    const ln = lines[i]
    const isAct = i === act
    const rel = isAct ? cursor - ln.start : ln.text.length
    const mapped = calc.mapDisplay(ln.text, rel)
    const text = windowLine(mapped.text, mapped.cursor, maxChars, showCursor && isAct)
    out.push({
      idx: i,
      badge: multi ? (LINE_BADGES[i] || String(i + 1)) : '',
      text: text || (showCursor && isAct ? '▏' : ''),
      active: isAct
    })
  }
  return out
}

/** 轻量语法检查（方程编辑期间调用，不触发完整求解） */
function lightCheck(expr, mode) {
  const s = String(expr || '')
  if (!s.trim()) return { ok: true, message: '', line: 0 }
  let depth = 0
  let line = 1
  let barOpen = false
  const clauses = ['']
  for (let i = 0; i < s.length; i++) {
    const ch = s[i]
    if (ch === '\n' || ch === ';') {
      if (barOpen) return { ok: false, message: '第 ' + line + ' 行缺少绝对值竖线', line }
      if (depth > 0) return { ok: false, message: '第 ' + line + ' 行缺少右括号', line }
      clauses.push('')
      line++
      continue
    }
    if (ch === '(') depth++
    else if (ch === ')') {
      depth--
      if (depth < 0) return { ok: false, message: '第 ' + line + ' 行括号不匹配', line }
    } else if (ch === '|') {
      barOpen = !barOpen
    }
    clauses[clauses.length - 1] += ch
  }
  if (clauses.length > MAX_LINES) return { ok: false, message: '最多 3 行方程', line: MAX_LINES }
  if (barOpen) return { ok: false, message: '第 ' + line + ' 行缺少绝对值竖线', line }
  if (depth > 0) return { ok: false, message: '第 ' + line + ' 行缺少右括号', line }
  if (mode === 'eq') {
    for (let i = 0; i < clauses.length; i++) {
      const c = clauses[i].trim()
      if (!c) {
        if (clauses.length > 1) return { ok: false, message: '第 ' + (i + 1) + ' 行为空', line: i + 1 }
        continue
      }
      if (!clauseHasRel(c)) return { ok: false, message: '第 ' + (i + 1) + ' 行缺少关系符', line: i + 1 }
      const rels = c.match(/<=|>=|[=<>]/g) || []
      if (rels.length > 1) return { ok: false, message: '第 ' + (i + 1) + ' 行只能有一个关系符', line: i + 1 }
      if (/^(<=|>=|[=<>])|(<=|>=|[=<>])$/.test(c)) {
        return { ok: false, message: '第 ' + (i + 1) + ' 行关系符两侧不完整', line: i + 1 }
      }
    }
  }
  return { ok: true, message: '', line: 0 }
}

function isContinueOp(v) {
  return CONTINUE_OPS.indexOf(v) >= 0
}

export default {
  createState,
  insertToken,
  backspace,
  clear,
  undo,
  moveLeft,
  moveRight,
  moveHome,
  moveEnd,
  movePrevLine,
  moveNextLine,
  selectLine,
  getArgHint,
  physicalLines,
  activeLineIndex,
  displayLines,
  lightCheck,
  isContinueOp,
  MAX_LEN,
  MAX_DEPTH,
  MAX_LINES
}
