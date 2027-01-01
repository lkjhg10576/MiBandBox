/**
 * 方程 / 不等式求解器（增强版）：
 *   一次方程 / 二次方程 / 一元·二元·三元一次方程组
 *   一次不等式 / 二次不等式 / 一元不等式组 / 绝对值方程与不等式
 *   指数方程 / 对数方程（含 logb）/ 分式方程 / 单根式方程
 *
 * 统一自动验根：保留原始表达式 AST，将候选根逐一代回原式校验定义域与等式成立性，
 * 输出结构兼容旧字段 { kind, noSolution, lines, error, raw } 并附带验证详情与精确/近似标记。
 *
 * 注意：绝不抛未捕获异常，也不在本文件或 poly.js 中直接调用浮点开方或字符串求值入口（结构锁）。
 */
import calc from './calc.js'
import fraction from './fraction.js'
import radical from './radical.js'
import poly from './poly.js'

const V = calc.val

// ---------- 结果封装 ----------

const KIND_LABELS = {
  linear: '一次方程',
  quadratic: '二次方程',
  sys0: '常数等式组',
  sys1: '一元方程组',
  sys2: '二元一次方程组',
  sys3: '三元一次方程组',
  ineq1: '一次不等式',
  ineq2: '二次不等式',
  ineqsys: '不等式组',
  absEq: '绝对值方程',
  absIneq: '绝对值不等式',
  expEq: '指数方程',
  logEq: '对数方程',
  fracEq: '分式方程',
  radEq: '根式方程'
}

function makeRes(kind, noSolution, lines, raw, extra) {
  const ex = extra || {}
  const kLabel = ex.kindLabel || KIND_LABELS[kind] || '求解'
  const out = {
    kind,
    kindLabel: kLabel,
    noSolution: !!noSolution,
    lines: noSolution ? [] : lines,
    displayLines: noSolution ? [] : (ex.displayLines || lines.slice(1)),
    exact: ex.exact !== undefined ? !!ex.exact : true,
    varName: ex.varName || null,
    roots: ex.roots || [],
    vars: ex.vars || null,
    solutionVals: ex.solutionVals || null,
    candidates: ex.candidates || [],
    discardedCount: ex.discardedCount || 0,
    domainNote: ex.domainNote || '',
    verified: !!ex.verified,
    error: null,
    errorPos: null,
    raw: raw || null
  }
  return out
}

function fail(msg, errorPos) {
  return {
    kind: 'error',
    kindLabel: '',
    noSolution: false,
    lines: [],
    displayLines: [],
    exact: false,
    varName: null,
    roots: [],
    vars: null,
    solutionVals: null,
    candidates: [],
    discardedCount: 0,
    domainNote: '',
    verified: false,
    error: msg,
    errorPos: errorPos || null,
    raw: null
  }
}

function solveErr(msg, line, col, index) {
  const e = new Error(msg)
  e.userMsg = msg
  if (typeof line === 'number') e.errorPos = { line, col: col || 1, index: index || 0 }
  return e
}

const KNOWN_PREFIXES = [
  '第 ',
  '语法错误',
  '括号不匹配',
  '缺少右括号',
  '缺少左括号',
  '缺少关系符',
  '缺少绝对值竖线',
  '每段一个关系符',
  '输入为空',
  '未知变量',
  '变量不一致',
  '变量不能在分母',
  '除以零',
  '除数不能为零',
  '指数含变量',
  '指数须为整数',
  '次数为负',
  '次数超过 2',
  '平方后次数超过 2',
  '展开规模超过支持范围',
  '不支持阶乘',
  '不支持函数',
  '不支持绝对值',
  '不支持嵌套绝对值',
  '不支持这种形式',
  '不支持多变量不等式组',
  '暂不支持多重根式方程',
  '暂不支持分式与根式混合方程',
  '暂不支持这种根式形式',
  '方程组暂不支持分式',
  '方程组暂不支持根式',
  '底数须为正且非 1',
  '对数底数须为正且不等于 1',
  '对数真数须大于 0',
  '负数不能开偶次方',
  '数值超出表示范围',
  '方程与不等式不能混用',
  '方程组只支持一次',
  '一元方程最多 1 个未知数',
  '一元不等式最多 1 个未知数',
  '未知数最多 3 个',
  '存在空方程',
  '存在非法字符',
  '小数格式错误',
  '括号嵌套过深',
  '表达式不完整'
]

function shortError(e) {
  const msg = e && (e.userMsg || e.message) ? String(e.userMsg || e.message) : ''
  for (let i = 0; i < KNOWN_PREFIXES.length; i++) {
    const p = KNOWN_PREFIXES[i]
    if (msg === p || msg.indexOf(p) === 0) return msg
  }
  return '不支持这种形式'
}

function fmt(v, fracOn) {
  return calc.format(v, { fracOn })
}

function fmtMathRel(s) {
  return String(s || '')
    .replace(/<=/g, '≤')
    .replace(/>=/g, '≥')
    .replace(/\+inf/g, '+∞')
    .replace(/-inf/g, '-∞')
    .replace(/ U /g, ' ∪ ')
}

function toMathCompare(s) {
  return fmtMathRel(s).replace(/</g, '＜').replace(/>/g, '＞')
}

// ---------- 区间集合 ----------

const NEG = { k: 'inf', s: -1 }
const POS = { k: 'inf', s: 1 }

function numOf(v) {
  if (!v) return NaN
  if (v.k === 'inf') return v.s > 0 ? Infinity : -Infinity
  return V.toNumber(v)
}

function cmpV(a, b) {
  const x = numOf(a)
  const y = numOf(b)
  if (x < y) return -1
  if (x > y) return 1
  return 0
}

function iv(lo, hi, loOpen, hiOpen) {
  return { lo, hi, loOpen, hiOpen }
}

function allIv() {
  return iv(NEG, POS, true, true)
}

function intersect(a, b) {
  if (!a || !b) return null
  let lo, loOpen
  const cl = cmpV(a.lo, b.lo)
  if (cl > 0) {
    lo = a.lo
    loOpen = a.loOpen
  } else if (cl < 0) {
    lo = b.lo
    loOpen = b.loOpen
  } else {
    lo = a.lo
    loOpen = a.loOpen || b.loOpen
  }
  let hi, hiOpen
  const ch = cmpV(a.hi, b.hi)
  if (ch < 0) {
    hi = a.hi
    hiOpen = a.hiOpen
  } else if (ch > 0) {
    hi = b.hi
    hiOpen = b.hiOpen
  } else {
    hi = a.hi
    hiOpen = a.hiOpen || b.hiOpen
  }
  const c = cmpV(lo, hi)
  if (c > 0) return null
  if (c === 0 && (loOpen || hiOpen)) return null
  return iv(lo, hi, loOpen, hiOpen)
}

function merge(a, b) {
  if (!a) return b
  if (!b) return a
  let x = a
  let y = b
  if (cmpV(x.lo, y.lo) > 0) {
    x = b
    y = a
  }
  const c = cmpV(x.hi, y.lo)
  if (c < 0) return null
  if (c === 0 && (x.hiOpen || y.loOpen)) return null
  const hc = cmpV(x.hi, y.hi)
  const hi = hc >= 0 ? x.hi : y.hi
  const hiOpen = hc > 0 ? x.hiOpen : hc < 0 ? y.hiOpen : x.hiOpen || y.hiOpen
  return iv(x.lo, hi, x.loOpen, hiOpen)
}

function normList(list) {
  const arr = []
  for (let i = 0; i < list.length; i++) if (list[i]) arr.push(list[i])
  arr.sort((a, b) => cmpV(a.lo, b.lo))
  const out = []
  for (let i = 0; i < arr.length; i++) {
    if (!out.length) {
      out.push(arr[i])
      continue
    }
    const m = merge(out[out.length - 1], arr[i])
    if (m) out[out.length - 1] = m
    else out.push(arr[i])
  }
  return out
}

function interAll(lists) {
  let acc = [allIv()]
  for (let i = 0; i < lists.length; i++) {
    const next = []
    for (let a = 0; a < acc.length; a++) {
      for (let b = 0; b < lists[i].length; b++) {
        const r = intersect(acc[a], lists[i][b])
        if (r) next.push(r)
      }
    }
    acc = normList(next)
    if (!acc.length) return []
  }
  return acc
}

function isAll(list) {
  return list.length === 1 && cmpV(list[0].lo, NEG) === 0 && cmpV(list[0].hi, POS) === 0
}

function allValsExact(list) {
  for (let i = 0; i < list.length; i++) {
    const v = list[i]
    if (!v || v.k === 'inf') continue
    if (!V.isExact(v)) return false
  }
  return true
}

function setExact(list) {
  for (let i = 0; i < list.length; i++) {
    const x = list[i]
    if (x.lo.k !== 'inf' && !V.isExact(x.lo)) return false
    if (x.hi.k !== 'inf' && !V.isExact(x.hi)) return false
  }
  return true
}

// ---------- 文案 ----------

function epText(v, fracOn) {
  if (v.k === 'inf') return v.s > 0 ? '+inf' : '-inf'
  return fmt(v, fracOn)
}

function ivText(i, fracOn) {
  return (i.loOpen ? '(' : '[') + epText(i.lo, fracOn) + ', ' + epText(i.hi, fracOn) + (i.hiOpen ? ')' : ']')
}

function setText(list, fracOn) {
  if (!list.length) return null
  if (isAll(list)) return '全体实数'
  const parts = []
  for (let i = 0; i < list.length; i++) parts.push(ivText(list[i], fracOn))
  return parts.join(' U ')
}

function oneDesc(i, fracOn, vName) {
  const vn = vName || 'x'
  const loInf = cmpV(i.lo, NEG) === 0
  const hiInf = cmpV(i.hi, POS) === 0
  if (loInf && hiInf) return '全体实数'
  if (loInf) return vn + ' ' + (i.hiOpen ? '<' : '<=') + ' ' + epText(i.hi, fracOn)
  if (hiInf) return vn + ' ' + (i.loOpen ? '>' : '>=') + ' ' + epText(i.lo, fracOn)
  if (cmpV(i.lo, i.hi) === 0) return vn + ' = ' + epText(i.lo, fracOn)
  return (
    epText(i.lo, fracOn) +
    ' ' + (i.loOpen ? '<' : '<=') + ' ' + vn + ' ' + (i.hiOpen ? '<' : '<=') + ' ' +
    epText(i.hi, fracOn)
  )
}

function descText(list, fracOn, vName) {
  if (!list.length) return null
  const parts = []
  for (let i = 0; i < list.length; i++) parts.push(oneDesc(list[i], fracOn, vName))
  return parts.join(' 或 ')
}

function units(s) {
  let n = 0
  for (let i = 0; i < s.length; i++) n += s.charCodeAt(i) > 0x2e80 ? 2 : 1
  return n
}

function twoRootLines(label, a, b) {
  const joined = a + '，' + b
  if (units(joined) <= 28) return [label, joined]
  return [label, a, b]
}

function rootLabelEq(vName, idx, v, fracOn) {
  const isApprox = !V.isExact(v) || (!fracOn && ((v.k === 'q' && v.den !== 1) || v.k === 'r' || v.k === 's'))
  const sym = isApprox ? ' ≈ ' : ' = '
  const name = idx < 0 ? vName : vName + (idx + 1)
  return name + sym + fmt(v, fracOn)
}

// ---------- 求根（数值稳定 Citardauq + 精确根式） ----------

function roots2(a, b, c) {
  const af = numOf(a)
  const bf = numOf(b)
  const cf = numOf(c)
  if (!isFinite(af) || !isFinite(bf) || !isFinite(cf)) {
    throw solveErr('数值超出表示范围')
  }
  const exactABC = V.isQ(a) && V.isQ(b) && V.isQ(c)
  if (exactABC) {
    const b2 = fraction.mul(b, b)
    const ac = fraction.mul(a, c)
    const ac4 = ac ? fraction.mul({ num: 4, den: 1 }, ac) : null
    const discQ = b2 && ac4 ? fraction.sub(b2, ac4) : null
    if (discQ) {
      if (discQ.num < 0) return { real: false, disc: V.fromQ(discQ) }
      const twoA = fraction.mul({ num: 2, den: 1 }, a)
      if (twoA) {
        if (discQ.num === 0) {
          const r0 = fraction.div(fraction.neg(b), twoA)
          if (r0) return { real: true, roots: [V.fromQ(r0)], single: true, disc: V.fromQ(discQ) }
        }
        const ex = fraction.sqrt(discQ)
        if (ex) {
          const r1 = fraction.div(fraction.sub(fraction.neg(b), ex), twoA)
          const r2 = fraction.div(fraction.add(fraction.neg(b), ex), twoA)
          if (r1 && r2) {
            const v1 = V.fromQ(r1)
            const v2 = V.fromQ(r2)
            return { real: true, roots: numOf(v1) <= numOf(v2) ? [v1, v2] : [v2, v1], single: false, disc: V.fromQ(discQ) }
          }
        }
        // 非完全平方但精确有理系数：中小根号输出精确根式 / 二次根式，超大系数直接走数值稳定浮点路径
        const radS = Math.abs(bf) <= 1e6 && Math.abs(af) <= 1e6 ? radical.sqrtQ(discQ) : null
        if (radS && radS.rad <= 10000) {
          const ratPart = fraction.div(fraction.neg(b), twoA)
          const coeffB = fraction.div({ num: radS.num, den: radS.den }, twoA)
          if (ratPart && coeffB) {
            const sd = Math.sqrt(discQ.num / discQ.den)
            const qVal = -0.5 * (bf + (bf >= 0 ? 1 : -1) * sd)
            const d1 = qVal / af
            const d2 = qVal === 0 ? 0 : cf / qVal
            // 与 -b/(2a) - √disc/(2a) 和 -b/(2a) + √disc/(2a) 对应
            const decMinus = (-bf - sd) / (2 * af)
            const decPlus = (-bf + sd) / (2 * af)
            const pickDec = (rawDec) => {
              const e1 = Math.abs(rawDec - d1)
              const e2 = Math.abs(rawDec - d2)
              return e1 <= e2 ? d1 : d2
            }
            const rMinus = ratPart.num === 0
              ? V.fromR({ num: -coeffB.num, den: coeffB.den, rad: radS.rad })
              : V.s(ratPart, fraction.neg(coeffB), radS.rad, pickDec(decMinus))
            const rPlus = ratPart.num === 0
              ? V.fromR({ num: coeffB.num, den: coeffB.den, rad: radS.rad })
              : V.s(ratPart, coeffB, radS.rad, pickDec(decPlus))
            const pair = numOf(rMinus) <= numOf(rPlus) ? [rMinus, rPlus] : [rPlus, rMinus]
            return { real: true, roots: pair, single: false, disc: V.fromQ(discQ) }
          }
        }
      }
    }
  }
  // 浮点稳定路径：仅在极端量级才缩放（避免 1/scale 舍入误差），并用 Citardauq 防相消
  const maxC = Math.max(Math.abs(af), Math.abs(bf), Math.abs(cf))
  const needScale = maxC > 1e100 || (maxC > 0 && maxC < 1e-100)
  const scale = needScale ? maxC : 1
  const as = af / scale
  const bs = bf / scale
  const cs = cf / scale
  const discS = bs * bs - 4 * as * cs
  const discScale = Math.max(bs * bs, Math.abs(4 * as * cs), 1)
  if (!isFinite(discS)) throw solveErr('数值超出表示范围')
  if (discS < -1e-14 * discScale) return { real: false, disc: V.f(discS * scale * scale) }
  if (Math.abs(discS) <= 1e-14 * discScale) {
    return { real: true, roots: [V.f(-bs / (2 * as))], single: true, disc: V.zero() }
  }
  const s = Math.sqrt(discS)
  const q = -0.5 * (bs + (bs >= 0 ? 1 : -1) * s)
  const x1 = q / as
  const x2 = q === 0 ? 0 : cs / q
  if (!isFinite(x1) || !isFinite(x2)) throw solveErr('数值超出表示范围')
  const v1 = V.f(x1 === 0 ? 0 : x1)
  const v2 = V.f(x2 === 0 ? 0 : x2)
  return {
    real: true,
    roots: numOf(v1) <= numOf(v2) ? [v1, v2] : [v2, v1],
    single: false,
    disc: V.f(discS * scale * scale)
  }
}

function rootsOf(p) {
  const zeros = []
  for (let i = 0; i < p.n; i++) zeros.push(0)
  const a0 = poly.coeff(p, zeros)
  const one = zeros.slice()
  one[0] = 1
  const a1 = poly.coeff(p, one)
  if (p.n >= 1) {
    const two = zeros.slice()
    two[0] = 2
    const a2 = poly.coeff(p, two)
    if (!V.isZero(a2)) {
      const r = roots2(a2, a1, a0)
      if (!r.real) return { kind: 'quadratic', real: false, roots: [], single: false, disc: r.disc }
      return { kind: 'quadratic', real: true, roots: r.roots, single: !!r.single, disc: r.disc }
    }
  }
  if (!V.isZero(a1)) {
    const rt = V.div(V.neg(a0), a1)
    if (!isFinite(numOf(rt))) throw solveErr('数值超出表示范围')
    return { kind: 'linear', roots: [rt] }
  }
  return { kind: 'const', isZero: V.isZero(a0) }
}

function eqLinesFromRoots(roots, label, fracOn, vName) {
  const vn = vName || 'x'
  if (roots.length === 1) return [label, vn + ' = ' + fmt(roots[0], fracOn)]
  return twoRootLines(label, vn + '1 = ' + fmt(roots[0], fracOn), vn + '2 = ' + fmt(roots[1], fracOn))
}

function eqDisplayFromRoots(roots, fracOn, vName) {
  const vn = vName || 'x'
  if (roots.length === 1) return [rootLabelEq(vn, -1, roots[0], fracOn)]
  return roots.map((r, i) => rootLabelEq(vn, i, r, fracOn))
}

// ---------- 统一自动验根 ----------

function safeParseExpr(tokens) {
  try {
    return calc.parseAst(tokens)
  } catch (e) {
    return null
  }
}

function evalSideAt(ast, varName, rootVal) {
  const vars = {}
  vars[varName] = rootVal
  try {
    const v = calc.evalAst(ast, { deg: true, vars })
    return { ok: true, val: v, num: V.toNumber(v) }
  } catch (e) {
    return { ok: false, reason: e && e.userMsg ? e.userMsg : '无定义' }
  }
}

function verifyCandidates(clause, varName, candidates, fracOn, extraCheck, scaleHint) {
  const lAst = safeParseExpr(clause.left)
  const rAst = safeParseExpr(clause.right)
  const kept = []
  const records = []
  let discarded = 0

  for (let i = 0; i < candidates.length; i++) {
    const r = candidates[i]
    const rText = fmt(r, fracOn)
    // 1. 去重（包括已舍弃的候选根，防止约分公因子与原根重复计入）
    let dup = false
    for (let j = 0; j < records.length; j++) {
      const prev = records[j].val
      const diff = Math.abs(numOf(prev) - numOf(r))
      if (diff <= 1e-11 * Math.max(1, Math.abs(numOf(prev)), Math.abs(numOf(r)))) {
        dup = true
        break
      }
    }
    if (dup) continue

    // 2. 题型专属定义域校验（如分式全部原分母非零）
    if (extraCheck) {
      const bad = extraCheck(r)
      if (bad) {
        discarded++
        records.push({ val: r, text: rText, lhsText: '无定义', rhsText: '无定义', kept: false, reason: bad })
        continue
      }
    }

    // 3. 原式代回校验
    if (!lAst || !rAst) {
      kept.push(r)
      records.push({ val: r, text: rText, lhsText: '-', rhsText: '-', kept: true, reason: '保留' })
      continue
    }
    const lv = evalSideAt(lAst, varName, r)
    const rv = evalSideAt(rAst, varName, r)
    if (!lv.ok) {
      discarded++
      const rTxt = rv.ok ? fmt(rv.val, fracOn) : '无定义'
      const reason = lv.reason === '除数不能为零' ? '分母为零' : lv.reason
      records.push({ val: r, text: rText, lhsVal: null, rhsVal: rv.ok ? rv.val : null, lhsText: '无定义', rhsText: rTxt, kept: false, reason })
      continue
    }
    if (!rv.ok) {
      discarded++
      const reason = rv.reason === '除数不能为零' ? '分母为零' : rv.reason
      records.push({ val: r, text: rText, lhsVal: lv.val, rhsVal: null, lhsText: fmt(lv.val, fracOn), rhsText: '无定义', kept: false, reason })
      continue
    }
    const hScale = typeof scaleHint === 'function' ? scaleHint(r) : 0
    const scale = Math.max(1, Math.abs(lv.num), Math.abs(rv.num), hScale)
    // 对大系数方程适当按项幅值缩放容差，避免正确根因浮点舍入被误杀
    const ok = Math.abs(lv.num - rv.num) <= 1e-6 * scale
    if (ok) {
      kept.push(r)
      records.push({
        val: r,
        text: rText,
        lhsVal: lv.val,
        rhsVal: rv.val,
        lhsText: fmt(lv.val, fracOn),
        rhsText: fmt(rv.val, fracOn),
        kept: true,
        reason: '保留'
      })
    } else {
      discarded++
      records.push({
        val: r,
        text: rText,
        lhsVal: lv.val,
        rhsVal: rv.val,
        lhsText: fmt(lv.val, fracOn),
        rhsText: fmt(rv.val, fracOn),
        kept: false,
        reason: '两侧不相等'
      })
    }
  }
  kept.sort((a, b) => numOf(a) - numOf(b))
  records.sort((a, b) => numOf(a.val) - numOf(b.val))
  return { kept, records, discarded }
}

// ---------- 单变量不等式 ----------

function relToIvs(rel, r) {
  if (rel === '>') return [iv(r, POS, true, true)]
  if (rel === '>=') return [iv(r, POS, false, true)]
  if (rel === '<') return [iv(NEG, r, true, true)]
  if (rel === '<=') return [iv(NEG, r, true, false)]
  return [iv(r, r, false, false)]
}

function flipRel(rel) {
  if (rel === '>') return '<'
  if (rel === '>=') return '<='
  if (rel === '<') return '>'
  if (rel === '<=') return '>='
  return '='
}

function holdConst(c, rel) {
  if (rel === '>') return c > 0
  if (rel === '>=') return c >= 0
  if (rel === '<') return c < 0
  if (rel === '<=') return c <= 0
  return c === 0
}

function linIneq(a, b, rel) {
  const av = numOf(a)
  if (av === 0) return holdConst(numOf(b), rel) ? [allIv()] : []
  const r = V.div(V.neg(b), a)
  return relToIvs(av > 0 ? rel : flipRel(rel), r)
}

function quadIneq(a, b, c, rel) {
  const av = numOf(a)
  if (av === 0) return linIneq(b, c, rel)
  const root = roots2(a, b, c)
  const pos = av > 0
  if (!root.real) {
    const truth = pos ? rel === '>' || rel === '>=' : rel === '<' || rel === '<='
    return truth ? [allIv()] : []
  }
  if (root.single) {
    const r = root.roots[0]
    if (pos) {
      if (rel === '>') return [iv(NEG, r, true, true), iv(r, POS, true, true)]
      if (rel === '>=') return [allIv()]
      if (rel === '<') return []
      return [iv(r, r, false, false)]
    }
    if (rel === '>') return []
    if (rel === '>=') return [iv(r, r, false, false)]
    if (rel === '<') return [iv(NEG, r, true, true), iv(r, POS, true, true)]
    return [allIv()]
  }
  const r1 = root.roots[0]
  const r2 = root.roots[1]
  if (pos) {
    if (rel === '>') return [iv(NEG, r1, true, true), iv(r2, POS, true, true)]
    if (rel === '>=') return [iv(NEG, r1, true, false), iv(r2, POS, false, true)]
    if (rel === '<') return [iv(r1, r2, true, true)]
    if (rel === '<=') return [iv(r1, r2, false, false)]
    return [iv(r1, r1, false, false), iv(r2, r2, false, false)]
  }
  if (rel === '>') return [iv(r1, r2, true, true)]
  if (rel === '>=') return [iv(r1, r2, false, false)]
  if (rel === '<') return [iv(NEG, r1, true, true), iv(r2, POS, true, true)]
  if (rel === '<=') return [iv(NEG, r1, true, false), iv(r2, POS, false, true)]
  return [iv(r1, r1, false, false), iv(r2, r2, false, false)]
}

function polyIneqSet(p, rel) {
  if (p.n === 0) return holdConst(numOf(poly.constOf(p)), rel) ? [allIv()] : []
  if (p.degree > 2) throw solveErr('次数超过 2')
  const zeros = []
  for (let i = 0; i < p.n; i++) zeros.push(0)
  const a0 = poly.coeff(p, zeros)
  const one = zeros.slice()
  one[0] = 1
  const a1 = poly.coeff(p, one)
  const two = zeros.slice()
  two[0] = 2
  const a2 = poly.coeff(p, two)
  if (V.isZero(a2)) return linIneq(a1, a0, rel)
  return quadIneq(a2, a1, a0, rel)
}

// ---------- 结构识别 ----------

function hasAbs(tokens) {
  for (let i = 0; i < tokens.length; i++) if (tokens[i].type === 'abs') return true
  return false
}

function hasSqrtFn(tokens) {
  for (let i = 0; i < tokens.length; i++) if (tokens[i].type === 'fn' && tokens[i].value === 'sqrt') return true
  return false
}

function hasVarInDenom(tokens) {
  // 通过 AST 检查任何 '/' 的右子树是否含变量
  const ast = safeParseExpr(tokens)
  if (!ast) return false
  let found = false
  function astHasVar(node) {
    if (!node) return false
    if (node.k === 'var') return true
    if (node.k === 'bin') return astHasVar(node.left) || astHasVar(node.right)
    if (node.k === 'un' || node.k === 'post' || node.k === 'abs') return astHasVar(node.arg)
    if (node.k === 'fn') {
      for (let i = 0; i < node.args.length; i++) if (astHasVar(node.args[i])) return true
    }
    return false
  }
  function walk(node) {
    if (!node || found) return
    if (node.k === 'bin' && node.op === '/' && astHasVar(node.right)) {
      found = true
      return
    }
    if (node.k === 'fn' && node.name === 'inv' && astHasVar(node.args[0])) {
      found = true
      return
    }
    if (node.k === 'bin') {
      walk(node.left)
      walk(node.right)
    } else if (node.k === 'un' || node.k === 'post' || node.k === 'abs') {
      walk(node.arg)
    } else if (node.k === 'fn') {
      for (let i = 0; i < node.args.length; i++) walk(node.args[i])
    }
  }
  walk(ast)
  return found
}

function bareAbs(tokens) {
  if (tokens.length < 3) return null
  if (tokens[0].type !== 'abs' || tokens[0].role !== 'open') return null
  const last = tokens[tokens.length - 1]
  if (last.type !== 'abs' || last.role !== 'close') return null
  for (let i = 1; i < tokens.length - 1; i++) {
    if (tokens[i].type === 'abs') throw solveErr('不支持嵌套绝对值')
  }
  return tokens.slice(1, tokens.length - 1)
}

/** 识别 log(...) / ln(...) / logb(base, expr) */
function logCall(tokens) {
  if (!tokens.length) return null
  const t0 = tokens[0]
  if (t0.type !== 'fn' || (t0.value !== 'log' && t0.value !== 'ln' && t0.value !== 'logb')) return null
  const inner = poly.wholeParen(tokens.slice(1))
  if (!inner || !inner.length) return null
  if (t0.value === 'logb') {
    let depth = 0
    let comma = -1
    for (let i = 0; i < inner.length; i++) {
      const t = inner[i]
      if (t.type === 'paren') depth += t.value === '(' ? 1 : -1
      else if (t.type === 'comma' && depth === 0) {
        comma = i
        break
      }
    }
    if (comma <= 0 || comma >= inner.length - 1) return null
    return { name: 'logb', baseTokens: inner.slice(0, comma), inner: inner.slice(comma + 1) }
  }
  return { name: t0.value, baseTokens: null, inner }
}

function logOf(a, c) {
  if (V.isQ(a) && V.isQ(c)) {
    if (a.num > 0 && a.num !== a.den && c.num > 0) {
      if (c.num === 1 && c.den === 1) return V.zero()
      for (let n = 1; n <= 64; n++) {
        const p = fraction.pow(a, n)
        if (p && p.num === c.num && p.den === c.den) return V.q(n, 1)
        const ip = fraction.pow(a, -n)
        if (ip && ip.num === c.num && ip.den === c.den) return V.q(-n, 1)
        if (!p && !ip) break
      }
    }
  }
  const r = Math.log(numOf(c)) / Math.log(numOf(a))
  if (!isFinite(r)) throw solveErr('数值超出表示范围')
  return V.f(r)
}

// ---------- 分式方程（一元有理式 + 定义域排除 + 自动验根） ----------

function ratConst(v, vars) {
  return { num: poly.polyConst(v, vars), den: poly.polyConst(V.one(), vars), conds: [] }
}

function ratVar(idx, vars) {
  return { num: poly.polyVar(idx, vars), den: poly.polyConst(V.one(), vars), conds: [] }
}

function mergeConds(a, b) {
  const out = a.slice()
  for (let i = 0; i < b.length; i++) {
    let dup = false
    for (let j = 0; j < out.length; j++) {
      if (poly.equal(out[j], b[i])) {
        dup = true
        break
      }
    }
    if (!dup) out.push(b[i])
  }
  return out
}

function ratAddSub(a, b, isSub, vars) {
  const conds = mergeConds(a.conds, b.conds)
  let num, den
  if (poly.equal(a.den, b.den)) {
    num = isSub ? poly.sub(a.num, b.num) : poly.add(a.num, b.num)
    den = a.den
  } else {
    const g = poly.gcd1(a.den, b.den, vars)
    const ad = g.degree > 0 ? (poly.divExact1(a.den, g, vars) || a.den) : a.den
    const bd = g.degree > 0 ? (poly.divExact1(b.den, g, vars) || b.den) : b.den
    const t1 = poly.mul(a.num, bd)
    const t2 = poly.mul(b.num, ad)
    num = isSub ? poly.sub(t1, t2) : poly.add(t1, t2)
    den = poly.mul(a.den, bd)
  }
  if (num.degree > poly.MAX_EXPAND_DEG || den.degree > poly.MAX_EXPAND_DEG) {
    throw solveErr('展开规模超过支持范围')
  }
  return { num, den, conds }
}

function ratMul(a, b) {
  const conds = mergeConds(a.conds, b.conds)
  const num = poly.mul(a.num, b.num)
  const den = poly.mul(a.den, b.den)
  if (num.degree > poly.MAX_EXPAND_DEG || den.degree > poly.MAX_EXPAND_DEG) {
    throw solveErr('展开规模超过支持范围')
  }
  return { num, den, conds }
}

function ratDiv(a, b) {
  if (poly.isConst(b.num) && V.isZero(poly.constOf(b.num))) {
    throw solveErr('除以零')
  }
  let conds = mergeConds(a.conds, b.conds)
  if (!poly.isConst(b.num)) conds = mergeConds(conds, [b.num])
  const num = poly.mul(a.num, b.den)
  const den = poly.mul(a.den, b.num)
  if (num.degree > poly.MAX_EXPAND_DEG || den.degree > poly.MAX_EXPAND_DEG) {
    throw solveErr('展开规模超过支持范围')
  }
  return { num, den, conds }
}

function ratFromAst(node, vars) {
  if (node.k === 'num') return ratConst(node.q ? V.fromQ(node.q) : V.f(node.value), vars)
  if (node.k === 'const') return ratConst(V.f(node.v), vars)
  if (node.k === 'var') {
    const idx = vars.indexOf(node.value)
    if (idx < 0) throw solveErr('未知变量')
    return ratVar(idx, vars)
  }
  if (node.k === 'un') {
    const a = ratFromAst(node.arg, vars)
    return node.op === '-' ? { num: poly.neg(a.num), den: a.den, conds: a.conds } : a
  }
  if (node.k === 'post') {
    const a = ratFromAst(node.arg, vars)
    if (node.op === '%') return ratDiv(a, ratConst(V.q(100, 1), vars))
    throw solveErr('不支持阶乘')
  }
  if (node.k === 'bin') {
    const l = ratFromAst(node.left, vars)
    const r = ratFromAst(node.right, vars)
    if (node.op === '+') return ratAddSub(l, r, false, vars)
    if (node.op === '-') return ratAddSub(l, r, true, vars)
    if (node.op === '*') return ratMul(l, r)
    if (node.op === '/') return ratDiv(l, r)
    if (node.op === '^') {
      if (!poly.isConst(r.num) || !poly.isConst(r.den)) throw solveErr('指数含变量')
      const expV = V.div(poly.constOf(r.num), poly.constOf(r.den))
      if (!V.isInt(expV)) throw solveErr('指数须为整数')
      const k = V.toNumber(expV)
      if (Math.abs(k) > 6) throw solveErr('展开规模超过支持范围')
      if (k === 0) return { num: poly.polyConst(V.one(), vars), den: poly.polyConst(V.one(), vars), conds: l.conds }
      const base = k < 0 ? ratDiv(ratConst(V.one(), vars), l) : l
      const times = Math.abs(k)
      let acc = ratConst(V.one(), vars)
      for (let i = 0; i < times; i++) acc = ratMul(acc, base)
      return acc
    }
  }
  if (node.k === 'fn' && node.name === 'inv') {
    return ratDiv(ratConst(V.one(), vars), ratFromAst(node.args[0], vars))
  }
  if (node.k === 'fn') throw solveErr('暂不支持分式与根式混合方程')
  if (node.k === 'abs') throw solveErr('不支持绝对值')
  throw solveErr('不支持这种形式')
}

function collectExcludedValues(conds) {
  const out = []
  for (let i = 0; i < conds.length; i++) {
    const p = conds[i]
    if (poly.isConst(p) || p.degree > 2) continue
    const r = rootsOf(p)
    if (r.kind === 'linear' || (r.kind === 'quadratic' && r.real)) {
      for (let j = 0; j < r.roots.length; j++) {
        const rv = r.roots[j]
        let dup = false
        for (let k = 0; k < out.length; k++) {
          if (Math.abs(numOf(out[k]) - numOf(rv)) <= 1e-11 * Math.max(1, Math.abs(numOf(rv)))) {
            dup = true
            break
          }
        }
        if (!dup) out.push(rv)
      }
    }
  }
  out.sort((a, b) => numOf(a) - numOf(b))
  return out
}

function eqFrac(clause, fracOn) {
  const vars = poly.unionVars([clause.left, clause.right])
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  if (vars.length === 0) throw solveErr('不支持这种形式')
  const vName = vars[0]
  const lAst = calc.parseAst(clause.left)
  const rAst = calc.parseAst(clause.right)
  const lr = ratFromAst(lAst, vars)
  const rr = ratFromAst(rAst, vars)
  const diff = ratAddSub(lr, rr, true, vars)
  const conds = diff.conds
  const excl = collectExcludedValues(conds)
  const domainNote = excl.length
    ? excl.map((v) => vName + ' ≠ ' + fmt(v, fracOn)).join('，')
    : ''

  // 分子与分母先约分（但保留全部原分母条件 conds，并收集被约掉公因子的候选增根供验根详情展示！）
  let numP = diff.num
  let cancelledCands = []
  if (!poly.isConst(diff.den) && !poly.isConst(numP)) {
    const g = poly.gcd1(numP, diff.den, vars)
    if (g.degree > 0) {
      if (g.degree <= 2) {
        const gr = rootsOf(g)
        if (gr.kind === 'linear' || (gr.kind === 'quadratic' && gr.real)) cancelledCands = gr.roots
      }
      const reduced = poly.divExact1(numP, g, vars)
      if (reduced) numP = reduced
    }
  }
  const label = '【分式方程】'
  const raw = { type: 'frac', vName, conds, excl, lAst, rAst, clause }

  if (poly.isConst(numP)) {
    if (V.isZero(poly.constOf(numP))) {
      const txt = excl.length ? '无穷多解（' + domainNote + '）' : '无穷多解'
      return makeRes('fracEq', false, [label, txt], raw, {
        varName: vName,
        domainNote,
        displayLines: [txt],
        verified: true,
        exact: allValsExact(excl)
      })
    }
    // 若约分消去了公因子（如 1/(x-1)+1/(x+1)=2/(x^2-1)），仍记录被排除的增根
    let records = []
    let discarded = 0
    if (cancelledCands.length) {
      const ver0 = verifyCandidates(clause, vName, cancelledCands, fracOn, checkDen)
      records = ver0.records
      discarded = ver0.discarded
    }
    return makeRes('fracEq', true, [], raw, {
      varName: vName,
      candidates: records,
      discardedCount: discarded,
      domainNote,
      verified: true
    })
  }
  if (numP.degree > 2) throw solveErr('次数超过 2')
  const r = rootsOf(numP)
  const baseCands = r.kind === 'linear' || (r.kind === 'quadratic' && r.real) ? r.roots : []
  const cands = baseCands.concat(cancelledCands)
  raw.candidates = cands

  // 分母为零检查：对所有原分母多项式逐一代入，防止约分掩盖增根
  function checkDen(valX) {
    for (let i = 0; i < conds.length; i++) {
      const p = conds[i]
      if (poly.isConst(p)) continue
      const ev = poly.eval1(p, valX)
      if (ev === null) return '数值超出表示范围'
      let scale = 1
      p.terms.forEach((c) => {
        const a = Math.abs(numOf(c))
        if (a > scale) scale = a
      })
      const tol = 1e-9 * scale * Math.max(1, Math.pow(Math.abs(numOf(valX)), p.degree))
      if (Math.abs(numOf(ev)) <= tol) return '分母为零'
    }
    return null
  }

  const ver = verifyCandidates(clause, vName, cands, fracOn, checkDen)
  raw.roots = ver.kept
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  if (!ver.kept.length) {
    return makeRes('fracEq', true, [], raw, {
      varName: vName,
      candidates: ver.records,
      discardedCount: ver.discarded,
      domainNote,
      verified: true
    })
  }
  return makeRes('fracEq', false, eqLinesFromRoots(ver.kept, label, fracOn, vName), raw, {
    varName: vName,
    roots: ver.kept,
    candidates: ver.records,
    discardedCount: ver.discarded,
    domainNote,
    displayLines: eqDisplayFromRoots(ver.kept, fracOn, vName),
    exact: allValsExact(ver.kept),
    verified: true
  })
}

// ---------- 根式方程（单平方根 + 符号与定义域条件 + 自动验根） ----------

function radFromAst(node, vars) {
  if (node.k === 'num') return { poly: poly.polyConst(node.q ? V.fromQ(node.q) : V.f(node.value), vars), rad: poly.polyConst(V.zero(), vars), inner: null }
  if (node.k === 'const') return { poly: poly.polyConst(V.f(node.v), vars), rad: poly.polyConst(V.zero(), vars), inner: null }
  if (node.k === 'var') {
    const idx = vars.indexOf(node.value)
    if (idx < 0) throw solveErr('未知变量')
    return { poly: poly.polyVar(idx, vars), rad: poly.polyConst(V.zero(), vars), inner: null }
  }
  if (node.k === 'un') {
    const a = radFromAst(node.arg, vars)
    if (node.op === '-') return { poly: poly.neg(a.poly), rad: poly.neg(a.rad), inner: a.inner }
    return a
  }
  if (node.k === 'post') {
    const a = radFromAst(node.arg, vars)
    if (node.op === '%' && !a.inner) {
      return { poly: poly.mul(a.poly, poly.polyConst(V.q(1, 100), vars)), rad: a.rad, inner: null }
    }
    throw solveErr('暂不支持这种根式形式')
  }
  if (node.k === 'bin') {
    const l = radFromAst(node.left, vars)
    const r = radFromAst(node.right, vars)
    if (node.op === '+' || node.op === '-') {
      const pPart = node.op === '+' ? poly.add(l.poly, r.poly) : poly.sub(l.poly, r.poly)
      if (!l.inner && !r.inner) return { poly: pPart, rad: poly.polyConst(V.zero(), vars), inner: null }
      if (l.inner && !r.inner) return { poly: pPart, rad: l.rad, inner: l.inner }
      if (!l.inner && r.inner) return { poly: pPart, rad: node.op === '+' ? r.rad : poly.neg(r.rad), inner: r.inner }
      if (poly.equal(l.inner, r.inner)) {
        const rPart = node.op === '+' ? poly.add(l.rad, r.rad) : poly.sub(l.rad, r.rad)
        const zeroRad = poly.isConst(rPart) && V.isZero(poly.constOf(rPart))
        return { poly: pPart, rad: rPart, inner: zeroRad ? null : l.inner }
      }
      throw solveErr('暂不支持多重根式方程')
    }
    if (node.op === '*') {
      if (l.inner && r.inner) throw solveErr('暂不支持多重根式方程')
      if (!l.inner && !r.inner) return { poly: poly.mul(l.poly, r.poly), rad: l.rad, inner: null }
      const pSide = l.inner ? r.poly : l.poly
      const rSide = l.inner ? l : r
      return { poly: poly.mul(pSide, rSide.poly), rad: poly.mul(pSide, rSide.rad), inner: rSide.inner }
    }
    if (node.op === '/') {
      if (r.inner || !poly.isConst(r.poly)) throw solveErr('暂不支持分式与根式混合方程')
      const c = poly.constOf(r.poly)
      if (V.isZero(c)) throw solveErr('除以零')
      const invC = poly.polyConst(V.inv(c), vars)
      return { poly: poly.mul(l.poly, invC), rad: l.inner ? poly.mul(l.rad, invC) : l.rad, inner: l.inner }
    }
    if (node.op === '^') {
      if (r.inner || !poly.isConst(r.poly)) throw solveErr('指数含变量')
      const ev = poly.constOf(r.poly)
      if (!V.isInt(ev)) throw solveErr('指数须为整数')
      const k = V.toNumber(ev)
      if (k < 0) throw solveErr('次数为负')
      if (!l.inner) {
        if (k > 6) throw solveErr('展开规模超过支持范围')
        return { poly: poly.pow(l.poly, k), rad: l.rad, inner: null }
      }
      throw solveErr('暂不支持这种根式形式')
    }
  }
  if (node.k === 'fn' && node.name === 'sqrt') {
    const inner = radFromAst(node.args[0], vars)
    if (inner.inner) throw solveErr('暂不支持多重根式方程')
    if (poly.isConst(inner.poly)) {
      const c = poly.constOf(inner.poly)
      const cn = numOf(c)
      if (cn < 0) throw solveErr('负数不能开偶次方')
      let sv = null
      if (V.isQ(c)) {
        const ex = fraction.sqrt(c)
        if (ex) sv = V.fromQ(ex)
        else {
          const rq = radical.sqrtQ(c)
          if (rq) sv = V.fromR(rq)
        }
      }
      if (!sv) sv = V.f(Math.sqrt(cn))
      return { poly: poly.polyConst(sv, vars), rad: poly.polyConst(V.zero(), vars), inner: null }
    }
    return { poly: poly.polyConst(V.zero(), vars), rad: poly.polyConst(V.one(), vars), inner: inner.poly }
  }
  throw solveErr('暂不支持这种根式形式')
}

function eqRad(clause, fracOn) {
  if (hasVarInDenom(clause.left) || hasVarInDenom(clause.right)) throw solveErr('暂不支持分式与根式混合方程')
  const vars = poly.unionVars([clause.left, clause.right])
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  if (vars.length === 0) throw solveErr('不支持这种形式')
  const vName = vars[0]
  const lAst = calc.parseAst(clause.left)
  const rAst = calc.parseAst(clause.right)
  const lr = radFromAst(lAst, vars)
  const rr = radFromAst(rAst, vars)

  // lr - rr => radTerm * √A = rhsPoly
  let radTerm, rhsPoly, A
  if (lr.inner && rr.inner) {
    if (!poly.equal(lr.inner, rr.inner)) throw solveErr('暂不支持多重根式方程')
    radTerm = poly.sub(lr.rad, rr.rad)
    rhsPoly = poly.sub(rr.poly, lr.poly)
    A = lr.inner
  } else if (lr.inner) {
    radTerm = lr.rad
    rhsPoly = poly.sub(rr.poly, lr.poly)
    A = lr.inner
  } else if (rr.inner) {
    radTerm = poly.neg(rr.rad)
    rhsPoly = poly.sub(lr.poly, rr.poly)
    A = rr.inner
  } else {
    // 根式只作用于常数，退回多项式方程
    return eqPoly(clause, fracOn)
  }

  // 若根式系数相消为 0
  if (poly.isConst(radTerm) && V.isZero(poly.constOf(radTerm))) {
    return eqPoly(clause, fracOn)
  }

  const sq = poly.sub(poly.mul(poly.mul(radTerm, radTerm), A), poly.mul(rhsPoly, rhsPoly))
  const label = '【根式方程】'
  const raw = { type: 'rad', vName, A, radTerm, rhsPoly, clause }

  // 平方后成为恒等式（如 √(x²) = x）：按定义域 A >= 0 与符号条件 radTerm * rhsPoly >= 0 求交
  if (poly.isConst(sq) && V.isZero(poly.constOf(sq))) {
    const domA = normList(polyIneqSet(A, '>='))
    const signCond = poly.mul(radTerm, rhsPoly)
    const domS = normList(polyIneqSet(signCond, '>='))
    const set = normList(interAll([domA, domS]))
    if (!set.length) return makeRes('radEq', true, [], raw, { varName: vName, verified: true })
    const txt = descText(set, fracOn, vName)
    return makeRes('radEq', false, [label, txt], raw, {
      varName: vName,
      set,
      displayLines: [toMathCompare(txt)],
      exact: setExact(set),
      verified: true
    })
  }

  if (sq.degree > 2) throw solveErr('平方后次数超过 2，暂不支持')
  const r = rootsOf(sq)
  if (r.kind === 'const') {
    return r.isZero
      ? makeRes('radEq', false, [label, '无穷多解'], raw, { varName: vName, verified: true })
      : makeRes('radEq', true, [], raw, { varName: vName, verified: true })
  }
  const cands = r.kind === 'linear' || (r.kind === 'quadratic' && r.real) ? r.roots : []
  const ver = verifyCandidates(clause, vName, cands, fracOn, (valX) => {
    const av = poly.eval1(A, valX)
    if (av === null) return '数值超出表示范围'
    if (numOf(av) < -1e-10 * Math.max(1, Math.abs(numOf(valX)))) return '被开方数为负'
    return null
  })
  raw.roots = ver.kept
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  if (!ver.kept.length) {
    return makeRes('radEq', true, [], raw, {
      varName: vName,
      candidates: ver.records,
      discardedCount: ver.discarded,
      verified: true
    })
  }
  return makeRes('radEq', false, eqLinesFromRoots(ver.kept, label, fracOn, vName), raw, {
    varName: vName,
    roots: ver.kept,
    candidates: ver.records,
    discardedCount: ver.discarded,
    displayLines: eqDisplayFromRoots(ver.kept, fracOn, vName),
    exact: allValsExact(ver.kept),
    verified: true
  })
}

// ---------- 各类求解 ----------

function eqPoly(clause, fracOn) {
  const vars = poly.unionVars([clause.left, clause.right])
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  const vName = vars[0] || 'x'
  const p = poly.sub(poly.parsePolyTokens(clause.left, vars), poly.parsePolyTokens(clause.right, vars))
  if (vars.length === 0) {
    const ok = V.isZero(poly.constOf(p))
    return ok ? makeRes('linear', false, ['【一次方程】', '无穷多解'], null, { displayLines: ['无穷多解'] }) : makeRes('linear', true, [], null)
  }
  if (p.degree > 2) throw solveErr('次数超过 2')
  const r = rootsOf(p)
  const isQuad = p.degree >= 2
  const kind = isQuad ? 'quadratic' : 'linear'
  const label = isQuad ? '【二次方程】' : '【一次方程】'
  const raw = { type: 'eq', kind, label, vName, rootRes: r, clause }

  if (r.kind === 'const') {
    return r.isZero
      ? makeRes(kind, false, [label, '无穷多解'], raw, { varName: vName, displayLines: ['无穷多解'] })
      : makeRes(kind, true, [], raw, { varName: vName })
  }
  if (r.kind === 'quadratic' && !r.real) {
    return makeRes(kind, false, [label, '无实数根'], raw, { varName: vName, displayLines: ['无实数根'] })
  }
  const polyScale = (rx) => {
    const xv = Math.abs(numOf(rx))
    let m = 0
    p.terms.forEach((c, k) => {
      const deg = Number(k) || 0
      const t = Math.abs(numOf(c)) * Math.pow(xv, deg)
      if (t > m) m = t
    })
    return m
  }
  const ver = verifyCandidates(clause, vName, r.roots, fracOn, null, polyScale)
  const finalRoots = ver.kept.length ? ver.kept : r.roots
  raw.roots = finalRoots
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  return makeRes(kind, false, eqLinesFromRoots(finalRoots, label, fracOn, vName), raw, {
    varName: vName,
    roots: finalRoots,
    candidates: ver.records,
    discardedCount: ver.discarded,
    displayLines: eqDisplayFromRoots(finalRoots, fracOn, vName),
    exact: allValsExact(finalRoots),
    verified: true
  })
}

function eqAbs(clause, fracOn) {
  let inner = bareAbs(clause.left)
  let other = clause.right
  if (!inner) {
    inner = bareAbs(clause.right)
    other = clause.left
  }
  if (!inner) throw solveErr('不支持这种形式')
  const vars = poly.unionVars([inner, other])
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  if (poly.unionVars([other]).length > 0) throw solveErr('不支持这种形式')
  const vName = vars[0] || 'x'
  const P = poly.parsePolyTokens(inner, vars)
  if (P.degree > 1) throw solveErr('次数超过 2')
  const c = poly.constOf(poly.parsePolyTokens(other, vars))
  const label = '【绝对值方程】'
  const raw = { type: 'eq', kind: 'absEq', label, vName, clause }
  if (numOf(c) < 0) return makeRes('absEq', true, [], raw, { varName: vName, verified: true })
  const targets = numOf(c) === 0 ? [c] : [c, V.neg(c)]
  const cands = []
  for (let i = 0; i < targets.length; i++) {
    const eq = poly.sub(P, poly.polyConst(targets[i], vars))
    const r = rootsOf(eq)
    if (r.kind === 'const') {
      if (r.isZero) return makeRes('absEq', false, [label, '无穷多解'], raw, { varName: vName, displayLines: ['无穷多解'] })
      continue
    }
    if (r.kind === 'linear') cands.push(r.roots[0])
    else if (r.real) for (let j = 0; j < r.roots.length; j++) cands.push(r.roots[j])
  }
  const ver = verifyCandidates(clause, vName, cands, fracOn, null)
  raw.roots = ver.kept
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  if (!ver.kept.length) return makeRes('absEq', true, [], raw, { varName: vName, candidates: ver.records, discardedCount: ver.discarded, verified: true })
  return makeRes('absEq', false, eqLinesFromRoots(ver.kept, label, fracOn, vName), raw, {
    varName: vName,
    roots: ver.kept,
    candidates: ver.records,
    discardedCount: ver.discarded,
    displayLines: eqDisplayFromRoots(ver.kept, fracOn, vName),
    exact: allValsExact(ver.kept),
    verified: true
  })
}

function eqLog(clause, fracOn) {
  let call = logCall(clause.left)
  let other = clause.right
  if (!call) {
    call = logCall(clause.right)
    other = clause.left
  }
  if (!call) throw solveErr('不支持这种形式')
  const vars = poly.unionVars(call.baseTokens ? [call.baseTokens, call.inner, other] : [call.inner, other])
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  if (poly.unionVars([other]).length > 0) throw solveErr('不支持这种形式')
  if (call.baseTokens && poly.unionVars([call.baseTokens]).length > 0) throw solveErr('不支持这种形式')
  const vName = vars[0] || 'x'
  const lab = '【对数方程】'
  const P = poly.parsePolyTokens(call.inner, vars)
  if (P.degree > 2) throw solveErr('次数超过 2')
  const b = poly.constOf(poly.parsePolyTokens(other, vars))
  const bv = numOf(b)

  let baseVal = V.q(10, 1)
  if (call.name === 'ln') baseVal = V.f(Math.E)
  else if (call.name === 'logb') {
    baseVal = poly.constOf(poly.parsePolyTokens(call.baseTokens, vars))
    const bnv = numOf(baseVal)
    if (isNaN(bnv) || bnv <= 0 || Math.abs(bnv - 1) <= 1e-15) throw solveErr('对数底数须为正且不等于 1')
  }

  let target
  if (call.name === 'log') {
    const t = Math.pow(10, bv)
    if (!isFinite(t) || t === 0) throw solveErr('数值超出表示范围')
    target = V.isQ(b) && V.isInt(b) && Math.abs(b.num) <= 15 ? V.fromQ(fraction.pow(V.q(10, 1), b.num)) : V.f(t)
  } else if (call.name === 'ln') {
    const t = Math.exp(bv)
    if (!isFinite(t) || t === 0) throw solveErr('数值超出表示范围')
    target = bv === 0 ? V.one() : V.f(t)
  } else {
    if (V.isQ(baseVal) && V.isQ(b) && V.isInt(b) && Math.abs(b.num) <= 15) {
      const exactP = fraction.pow(baseVal, b.num)
      target = exactP ? V.fromQ(exactP) : V.f(Math.pow(numOf(baseVal), bv))
    } else {
      target = V.f(Math.pow(numOf(baseVal), bv))
    }
    if (!isFinite(numOf(target)) || numOf(target) === 0) throw solveErr('数值超出表示范围')
  }

  const raw = { type: 'eq', kind: 'logEq', label: lab, vName, clause }
  if (vars.length === 0) {
    const pv = numOf(poly.constOf(P))
    if (pv <= 0) throw solveErr('对数真数须大于 0')
    const ok = Math.abs(pv - numOf(target)) <= 1e-9 * Math.max(1, Math.abs(pv), Math.abs(numOf(target)))
    return ok ? makeRes('logEq', false, [lab, '无穷多解'], raw, { displayLines: ['无穷多解'] }) : makeRes('logEq', true, [], raw)
  }

  const r = rootsOf(poly.sub(P, poly.polyConst(target, vars)))
  if (r.kind === 'const') {
    return r.isZero
      ? makeRes('logEq', false, [lab, '无穷多解'], raw, { varName: vName, displayLines: ['无穷多解'] })
      : makeRes('logEq', true, [], raw, { varName: vName })
  }
  if (r.kind === 'quadratic' && !r.real) {
    return makeRes('logEq', false, [lab, '无实数根'], raw, { varName: vName, displayLines: ['无实数根'] })
  }
  const ver = verifyCandidates(clause, vName, r.roots, fracOn, (valX) => {
    const pv = poly.eval1(P, valX)
    if (pv === null) return '数值超出表示范围'
    if (numOf(pv) <= 0) return '对数真数须大于 0'
    return null
  })
  raw.roots = ver.kept
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  if (!ver.kept.length) return makeRes('logEq', true, [], raw, { varName: vName, candidates: ver.records, discardedCount: ver.discarded, verified: true })
  return makeRes('logEq', false, eqLinesFromRoots(ver.kept, lab, fracOn, vName), raw, {
    varName: vName,
    roots: ver.kept,
    candidates: ver.records,
    discardedCount: ver.discarded,
    displayLines: eqDisplayFromRoots(ver.kept, fracOn, vName),
    exact: allValsExact(ver.kept),
    verified: true
  })
}

function eqPower(clause, fracOn) {
  const vars = poly.unionVars([clause.left, clause.right])
  if (vars.length === 0) throw solveErr('不支持这种形式')
  if (vars.length > 1) throw solveErr('一元方程最多 1 个未知数')
  const vName = vars[0]
  const lab = '【指数方程】'
  const l = poly.detectPower(clause.left, vars)
  const r = poly.detectPower(clause.right, vars)
  const okBase = (v) => {
    const n = numOf(v)
    return n > 0 && n !== 1
  }
  const raw = { type: 'eq', kind: 'expEq', label: lab, vName, clause }

  let eq
  if (l && r && l.hasVar && r.hasVar) {
    if (!okBase(l.base) || !okBase(r.base)) throw solveErr('底数须为正且非 1')
    if (V.isQ(l.base) && V.isQ(r.base) && l.base.num === r.base.num && l.base.den === r.base.den) {
      eq = poly.sub(l.exp, r.exp)
    } else {
      const la = poly.mul(l.exp, poly.polyConst(V.f(Math.log(numOf(l.base))), vars))
      const lb = poly.mul(r.exp, poly.polyConst(V.f(Math.log(numOf(r.base))), vars))
      eq = poly.sub(la, lb)
    }
  } else {
    let base, expP, constTokens
    if (l && l.hasVar) {
      base = l.base
      expP = l.exp
      constTokens = clause.right
    } else if (r && r.hasVar) {
      base = r.base
      expP = r.exp
      constTokens = clause.left
    } else {
      throw solveErr('不支持这种形式')
    }
    if (!okBase(base)) throw solveErr('底数须为正且非 1')
    const cP = poly.parsePolyTokens(constTokens, vars)
    if (!poly.isConst(cP)) throw solveErr('不支持这种形式')
    const c = poly.constOf(cP)
    if (numOf(c) <= 0) return makeRes('expEq', true, [], raw, { varName: vName, verified: true })
    const k = logOf(base, c)
    eq = poly.sub(expP, poly.polyConst(k, vars))
  }
  if (eq.degree > 2) throw solveErr('次数超过 2')
  const rs = rootsOf(eq)
  if (rs.kind === 'const') {
    return rs.isZero
      ? makeRes('expEq', false, [lab, '无穷多解'], raw, { varName: vName, displayLines: ['无穷多解'] })
      : makeRes('expEq', true, [], raw, { varName: vName })
  }
  if (rs.kind === 'quadratic' && !rs.real) {
    return makeRes('expEq', false, [lab, '无实数根'], raw, { varName: vName, displayLines: ['无实数根'] })
  }
  const ver = verifyCandidates(clause, vName, rs.roots, fracOn, null)
  const finalRoots = ver.kept.length ? ver.kept : rs.roots
  raw.roots = finalRoots
  raw.records = ver.records
  raw.discardedCount = ver.discarded
  return makeRes('expEq', false, eqLinesFromRoots(finalRoots, lab, fracOn, vName), raw, {
    varName: vName,
    roots: finalRoots,
    candidates: ver.records,
    discardedCount: ver.discarded,
    displayLines: eqDisplayFromRoots(finalRoots, fracOn, vName),
    exact: allValsExact(finalRoots),
    verified: true
  })
}

function oneEquation(clause, fracOn) {
  const hasR = hasSqrtFn(clause.tokens)
  const hasD = hasVarInDenom(clause.left) || hasVarInDenom(clause.right)
  if (hasR && hasD) throw solveErr('暂不支持分式与根式混合方程')
  if (hasR) return eqRad(clause, fracOn)
  if (hasAbs(clause.tokens)) return eqAbs(clause, fracOn)
  if (logCall(clause.left) || logCall(clause.right)) return eqLog(clause, fracOn)
  const pl = poly.detectPower(clause.left, null)
  const pr = poly.detectPower(clause.right, null)
  if ((pl && pl.hasVar) || (pr && pr.hasVar)) return eqPower(clause, fracOn)
  if (hasD) return eqFrac(clause, fracOn)
  return eqPoly(clause, fracOn)
}

function oneInequality(clause, fracOn) {
  if (hasAbs(clause.tokens)) return ineqAbs(clause, fracOn)
  if (hasSqrtFn(clause.tokens)) throw solveErr('暂不支持根式不等式')
  const vars = poly.unionVars([clause.left, clause.right])
  if (vars.length > 1) throw solveErr('一元不等式最多 1 个未知数')
  const vName = vars[0] || 'x'
  const p = poly.sub(poly.parsePolyTokens(clause.left, vars), poly.parsePolyTokens(clause.right, vars))
  if (vars.length === 0) {
    const ok = holdConst(numOf(poly.constOf(p)), clause.rel)
    return ok
      ? makeRes('ineq1', false, ['【一次不等式】', '解集：全体实数'], { type: 'ineqSet', kind: 'ineq1', label: '【一次不等式】', set: [allIv()], prefix: '解集：', vName }, { varName: vName, displayLines: ['全体实数'] })
      : makeRes('ineq1', true, [], null, { varName: vName })
  }
  const label = p.degree >= 2 ? '【二次不等式】' : '【一次不等式】'
  const kind = p.degree >= 2 ? 'ineq2' : 'ineq1'
  const set = normList(polyIneqSet(p, clause.rel))
  if (!set.length) return makeRes(kind, true, [], null, { varName: vName })
  const txt = setText(set, fracOn)
  return makeRes(kind, false, [label, '解集：' + txt], { type: 'ineqSet', kind, label, set, prefix: '解集：', vName }, {
    varName: vName,
    displayLines: [fmtMathRel(txt)],
    exact: setExact(set)
  })
}

function ineqAbs(clause, fracOn) {
  let inner = bareAbs(clause.left)
  let other = clause.right
  let rel = clause.rel
  if (!inner) {
    inner = bareAbs(clause.right)
    other = clause.left
    // 绝对值在右侧时交换两侧必须同步翻转不等号！
    rel = flipRel(rel)
  }
  if (!inner) throw solveErr('不支持这种形式')
  const vars = poly.unionVars([inner, other])
  if (vars.length > 1) throw solveErr('一元不等式最多 1 个未知数')
  if (poly.unionVars([other]).length > 0) throw solveErr('不支持这种形式')
  const vName = vars[0] || 'x'
  const P = poly.parsePolyTokens(inner, vars)
  if (P.degree > 1) throw solveErr('次数超过 2')
  const c = poly.constOf(poly.parsePolyTokens(other, vars))
  const lab = '【绝对值不等式】'
  if (rel !== '>' && rel !== '>=' && rel !== '<' && rel !== '<=') throw solveErr('不支持这种形式')
  const flip = flipRel(rel)
  const branchA = polyIneqSet(poly.sub(P, poly.polyConst(c, vars)), rel)
  const branchB = polyIneqSet(poly.sub(P, poly.polyConst(V.neg(c), vars)), flip)
  const set = (rel === '>' || rel === '>=')
    ? normList(branchA.concat(branchB))
    : normList(interAll([branchA, branchB]))
  if (!set.length) return makeRes('absIneq', true, [], null, { varName: vName })
  const text = descText(set, fracOn, vName)
  return makeRes('absIneq', false, [lab, text], { type: 'ineqDesc', kind: 'absIneq', label: lab, set, vName }, {
    varName: vName,
    displayLines: [toMathCompare(text)],
    exact: setExact(set)
  })
}

// ---------- 方程组 ----------

function cramer2(rows) {
  const a = rows[0][0]
  const b = rows[0][1]
  const e = rows[0][2]
  const c = rows[1][0]
  const d = rows[1][1]
  const f = rows[1][2]
  const det = V.sub(V.mul(a, d), V.mul(b, c))
  if (V.isZero(det)) return null
  const x = V.div(V.sub(V.mul(e, d), V.mul(b, f)), det)
  const y = V.div(V.sub(V.mul(a, f), V.mul(e, c)), det)
  return { type: 'unique', x: [x, y] }
}

function gauss(rows, n) {
  const m = rows.length
  let r = 0
  let pivots = 0
  for (let c = 0; c < n && r < m; c++) {
    let p = -1
    for (let i = r; i < m; i++) {
      if (!V.isZero(rows[i][c])) {
        p = i
        break
      }
    }
    if (p < 0) continue
    const tmp = rows[r]
    rows[r] = rows[p]
    rows[p] = tmp
    const pv = rows[r][c]
    for (let j = c; j <= n; j++) rows[r][j] = V.div(rows[r][j], pv)
    for (let i = 0; i < m; i++) {
      if (i === r) continue
      const f = rows[i][c]
      if (V.isZero(f)) continue
      for (let j = c; j <= n; j++) rows[i][j] = V.sub(rows[i][j], V.mul(f, rows[r][j]))
    }
    r++
    pivots++
  }
  for (let i = 0; i < m; i++) {
    let allZero = true
    for (let j = 0; j < n; j++) {
      if (!V.isZero(rows[i][j])) {
        allZero = false
        break
      }
    }
    if (allZero && !V.isZero(rows[i][n])) return { type: 'none' }
  }
  if (pivots < n) return { type: 'infinite' }
  const out = []
  for (let i = 0; i < n; i++) out.push(rows[i][n])
  return { type: 'unique', x: out }
}

function sysEquation(clauses, fracOn) {
  const parts = []
  for (let i = 0; i < clauses.length; i++) {
    if (hasVarInDenom(clauses[i].left) || hasVarInDenom(clauses[i].right)) throw solveErr('方程组暂不支持分式', clauses[i].line)
    if (hasSqrtFn(clauses[i].tokens)) throw solveErr('方程组暂不支持根式', clauses[i].line)
    parts.push(clauses[i].left)
    parts.push(clauses[i].right)
  }
  const vars = poly.unionVars(parts)
  if (vars.length > 3) throw solveErr('未知数最多 3 个')
  const rows = []
  for (let i = 0; i < clauses.length; i++) {
    const p = poly.sub(
      poly.parsePolyTokens(clauses[i].left, vars),
      poly.parsePolyTokens(clauses[i].right, vars)
    )
    if (p.degree > 1) throw solveErr('方程组只支持一次', clauses[i].line)
    const row = []
    for (let k = 0; k < vars.length; k++) {
      const vec = []
      for (let j = 0; j < vars.length; j++) vec.push(k === j ? 1 : 0)
      row.push(poly.coeff(p, vec))
    }
    row.push(V.neg(poly.constOf(p)))
    rows.push(row)
  }
  const kind = vars.length === 0 ? 'sys0' : vars.length === 1 ? 'sys1' : vars.length === 2 ? 'sys2' : 'sys3'
  const label = '【' + KIND_LABELS[kind] + '】'
  if (vars.length === 0) {
    for (let i = 0; i < rows.length; i++) if (!V.isZero(rows[i][0])) return makeRes(kind, true, [], null)
    return makeRes(kind, false, [label, '无穷多解'], null, { displayLines: ['无穷多解'] })
  }
  let sol = null
  if (vars.length === 2 && rows.length === 2) sol = cramer2(rows)
  if (!sol) sol = gauss(rows, vars.length)
  if (sol.type === 'none') return makeRes(kind, true, [], null)
  if (sol.type === 'infinite') return makeRes(kind, false, [label, '无穷多解'], null, { displayLines: ['无穷多解'] })
  const pairParts = vars.map((v, i) => v + ' = ' + fmt(sol.x[i], fracOn))
  const disp = vars.map((v, i) => rootLabelEq(v, -1, sol.x[i], fracOn))
  const raw = { type: 'sys', kind, label, vars, x: sol.x }
  return makeRes(kind, false, [label, pairParts.join('，')], raw, {
    vars,
    varName: vars.length === 1 ? vars[0] : null,
    solutionVals: sol.x,
    roots: vars.length === 1 ? sol.x : [],
    displayLines: disp,
    exact: allValsExact(sol.x),
    verified: true
  })
}

function sysInequality(clauses, fracOn) {
  const lists = []
  let commonVar = null
  for (let i = 0; i < clauses.length; i++) {
    const c = clauses[i]
    const vars = poly.unionVars([c.left, c.right])
    if (vars.length > 1) throw solveErr('一元不等式最多 1 个未知数', c.line)
    if (vars.length === 1) {
      if (commonVar === null) commonVar = vars[0]
      else if (vars[0] !== commonVar) throw solveErr('不支持多变量不等式组', c.line)
    }
    if (hasAbs(c.tokens)) {
      const r = ineqAbs(c, fracOn)
      if (r.error) throw solveErr(r.error, c.line)
      if (r.noSolution) return makeRes('ineqsys', true, [], null, { varName: commonVar })
      lists.push(r.raw.set)
      continue
    }
    const p = poly.sub(poly.parsePolyTokens(c.left, vars), poly.parsePolyTokens(c.right, vars))
    if (vars.length === 0) {
      if (!holdConst(numOf(poly.constOf(p)), c.rel)) return makeRes('ineqsys', true, [], null, { varName: commonVar })
      continue
    }
    lists.push(normList(polyIneqSet(p, c.rel)))
  }
  const set = normList(interAll(lists))
  if (!set.length) return makeRes('ineqsys', true, [], null, { varName: commonVar })
  const txt = setText(set, fracOn)
  return makeRes('ineqsys', false, ['【不等式组】', '解集：' + txt], {
    type: 'ineqSet',
    kind: 'ineqsys',
    label: '【不等式组】',
    set,
    prefix: '解集：',
    vName: commonVar || 'x'
  }, {
    varName: commonVar || 'x',
    displayLines: [fmtMathRel(txt)],
    exact: setExact(set)
  })
}

// ---------- 入口 ----------

function splitClauses(tokens) {
  const groups = []
  let cur = []
  for (let i = 0; i < tokens.length; i++) {
    const t = tokens[i]
    if (t.type === 'sep') {
      groups.push(cur)
      cur = []
    } else {
      cur.push(t)
    }
  }
  groups.push(cur)
  const out = []
  for (let i = 0; i < groups.length; i++) {
    const g = groups[i]
    const lineNo = i + 1
    if (!g.length) {
      throw solveErr('第 ' + lineNo + ' 行为空', lineNo, 1)
    }
    let idx = -1
    let count = 0
    for (let j = 0; j < g.length; j++) {
      if (g[j].type === 'rel') {
        count++
        if (idx < 0) idx = j
      }
    }
    if (count === 0) throw solveErr('第 ' + lineNo + ' 行缺少关系符', lineNo, 1)
    if (count > 1) throw solveErr('每段一个关系符', lineNo, 1)
    if (idx === 0 || idx === g.length - 1) throw solveErr('语法错误', lineNo, 1)
    out.push({ left: g.slice(0, idx), rel: g[idx].value, right: g.slice(idx + 1), tokens: g, line: lineNo })
  }
  return out
}

function run(input, fracOn) {
  const src = String(input || '').trim()
  if (!src) throw solveErr('输入为空', 1, 1)
  const tokens = calc.tokenize(src)
  const clauses = splitClauses(tokens)
  if (!clauses.length) throw solveErr('输入为空', 1, 1)
  let eqCount = 0
  for (let i = 0; i < clauses.length; i++) if (clauses[i].rel === '=') eqCount++
  if (eqCount > 0 && eqCount < clauses.length) throw solveErr('方程与不等式不能混用')
  if (eqCount === 0) {
    if (clauses.length === 1) return oneInequality(clauses[0], fracOn)
    return sysInequality(clauses, fracOn)
  }
  if (clauses.length === 1) return oneEquation(clauses[0], fracOn)
  return sysEquation(clauses, fracOn)
}

/** 精确形式开关切换时，直接用 raw 刷新显示行而不重算 */
function formatResult(res, opts) {
  const fracOn = !!(opts && opts.fracOn)
  if (!res || res.error || res.noSolution || !res.raw) return res
  const raw = res.raw
  const next = { ...res }
  if (raw.type === 'eq' || raw.type === 'frac' || raw.type === 'rad') {
    if (raw.records && raw.records.length) {
      const updated = raw.records.map((rec) => ({
        ...rec,
        text: fmt(rec.val, fracOn),
        lhsText: rec.lhsVal ? fmt(rec.lhsVal, fracOn) : rec.lhsText,
        rhsText: rec.rhsVal ? fmt(rec.rhsVal, fracOn) : rec.rhsText
      }))
      next.candidates = updated
    }
    if (raw.roots && raw.roots.length) {
      const label = raw.label || ('【' + KIND_LABELS[res.kind] + '】')
      next.lines = eqLinesFromRoots(raw.roots, label, fracOn, raw.vName)
      next.displayLines = eqDisplayFromRoots(raw.roots, fracOn, raw.vName)
    }
    if (raw.excl && raw.excl.length) {
      next.domainNote = raw.excl.map((v) => raw.vName + ' ≠ ' + fmt(v, fracOn)).join('，')
      if (!raw.roots || !raw.roots.length) {
        const txt = '无穷多解（' + next.domainNote + '）'
        next.lines = ['【分式方程】', txt]
        next.displayLines = [txt]
      }
    }
    if (raw.set) {
      const txt = descText(raw.set, fracOn, raw.vName)
      next.lines = ['【根式方程】', txt]
      next.displayLines = [toMathCompare(txt)]
    }
  } else if (raw.type === 'sys' && raw.vars && raw.x) {
    const pairParts = raw.vars.map((v, i) => v + ' = ' + fmt(raw.x[i], fracOn))
    next.lines = [raw.label, pairParts.join('，')]
    next.displayLines = raw.vars.map((v, i) => rootLabelEq(v, -1, raw.x[i], fracOn))
  } else if (raw.type === 'ineqSet' && raw.set) {
    const txt = setText(raw.set, fracOn)
    next.lines = [raw.label, raw.prefix + txt]
    next.displayLines = [fmtMathRel(txt)]
  } else if (raw.type === 'ineqDesc' && raw.set) {
    const txt = descText(raw.set, fracOn, raw.vName)
    next.lines = [raw.label, txt]
    next.displayLines = [toMathCompare(txt)]
  }
  return next
}

function solve(input, opts) {
  const fracOn = !!(opts && opts.fracOn)
  try {
    return run(input, fracOn)
  } catch (e) {
    const pos = e && e.errorPos ? e.errorPos : (e && typeof e.pos === 'number' && e.pos >= 0 ? calc.posToLineCol(input, e.pos) : null)
    return fail(shortError(e), pos)
  }
}

export default { solve, formatResult }

/** 仅供 tools/test-solver.mjs 断言区间运算（页面不要用） */
export const __test = { iv, intersect, merge, normList, interAll, ivText, setText, descText, allIv, NEG, POS, roots2 }
