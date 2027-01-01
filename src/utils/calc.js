/**
 * 功能与按键语义借鉴 Open_Modular_Boardgame_Companion（MIT, Copyright (c) 2025 MinimumBubble11）；求值引擎为本项目自研，未复制其源码。
 *
 * 表达式求值：+ - * / % ^、括号、一元正负号、开方/n 次根、三角/反三角、ln/log/任意底对数/倒数/绝对值/阶乘、常数 π/e、Ans、角度单位 °。
 * 统一 AST 解析，供数值求值与方程求解/自动验根共用，不依赖 eval。
 *
 * 内部统一用 Val 表示数值：
 *   Val = { k:'q', num, den }                 精确有理数（已约分）
 *       | { k:'r', num, den, rad }            精确根式 (num/den)*√rad
 *       | { k:'s', a:{num,den}, b:{num,den}, rad, dec? }  精确二次根式 a + b*√rad
 *       | { k:'f', v }                        浮点回退
 * 只有两边都是精确表示且不溢出时才走 fraction / radical 内核；
 * 一旦降级为浮点就全程保持浮点，绝不从舍入小数反猜分数。
 */
import fraction from './fraction.js'
import radical from './radical.js'

const MAX_DEPTH = 32
const MAX_EVAL_LEN = 1024

// ---------- 错误 ----------

function calcErr(code, msg, pos) {
  const e = new Error(msg)
  e.code = code
  e.userMsg = msg
  e.pos = typeof pos === 'number' && pos >= 0 ? pos : -1
  return e
}

function checkFinite(n, pos) {
  if (typeof n !== 'number' || isNaN(n) || !isFinite(n)) {
    throw calcErr('overflow', '数值超出表示范围', pos)
  }
  return n
}

function checkUnderflow(nz, r, pos) {
  checkFinite(r, pos)
  if (nz && r === 0) throw calcErr('underflow', '数值超出表示范围', pos)
  return r
}

// ---------- Val 基础操作 ----------

function qv(num, den) {
  const f = fraction.make(num, den)
  return { k: 'q', num: f.num, den: f.den }
}

function wrapQ(f) {
  return { k: 'q', num: f.num, den: f.den }
}

function rv(num, den, rad) {
  const r = radical.make(num, den, rad)
  if (!r) return fv((num / den) * Math.sqrt(rad))
  if (r.rad === 1) return { k: 'q', num: r.num, den: r.den }
  return { k: 'r', num: r.num, den: r.den, rad: r.rad }
}

function wrapR(r) {
  if (r.rad === 1) return { k: 'q', num: r.num, den: r.den }
  return { k: 'r', num: r.num, den: r.den, rad: r.rad }
}

/** 构造二次根式 a + b*√rad；b=0 退化为 q，a=0 退化为 r */
function sv(a, b, rad, dec) {
  if (b.num === 0) return wrapQ(a)
  const mr = radical.make(b.num, b.den, rad)
  if (!mr) {
    const n = typeof dec === 'number' && isFinite(dec) ? dec : (a.num / a.den) + (b.num / b.den) * Math.sqrt(rad)
    return fv(n)
  }
  if (mr.rad === 1) {
    const q = fraction.add(a, { num: mr.num, den: mr.den })
    return q ? wrapQ(q) : fv((a.num / a.den) + mr.num / mr.den)
  }
  if (a.num === 0) return { k: 'r', num: mr.num, den: mr.den, rad: mr.rad }
  const out = { k: 's', a: { num: a.num, den: a.den }, b: { num: mr.num, den: mr.den }, rad: mr.rad }
  if (typeof dec === 'number' && isFinite(dec)) out.dec = dec
  return out
}

function fv(v) {
  return { k: 'f', v: v === 0 ? 0 : v }
}

function zero() {
  return { k: 'q', num: 0, den: 1 }
}

function one() {
  return { k: 'q', num: 1, den: 1 }
}

function isQ(a) {
  return !!a && a.k === 'q'
}

function isR(a) {
  return !!a && a.k === 'r'
}

function isS(a) {
  return !!a && a.k === 's'
}

function isExact(a) {
  return !!a && (a.k === 'q' || a.k === 'r' || a.k === 's')
}

function isZero(a) {
  if (!a) return false
  if (a.k === 'q' || a.k === 'r') return a.num === 0
  if (a.k === 's') return toNumber(a) === 0
  return a.v === 0
}

function isIntVal(a) {
  return isQ(a) && a.den === 1
}

function toIntOrNull(a) {
  if (isQ(a) && a.den === 1) return a.num
  if (a && a.k === 'f' && isFinite(a.v)) {
    const r = Math.round(a.v)
    if (Math.abs(a.v - r) <= 1e-12 && Math.abs(r) <= fraction.MAX_SAFE) return r
  }
  return null
}

function toNumber(a) {
  if (!a) return NaN
  if (a.k === 'q') return a.num / a.den
  if (a.k === 'r') return radical.toNumber(a)
  if (a.k === 's') {
    if (typeof a.dec === 'number' && isFinite(a.dec)) return a.dec
    return (a.a.num / a.a.den) + (a.b.num / a.b.den) * Math.sqrt(a.rad)
  }
  return a.v
}

function cloneVal(a) {
  if (!a) return a
  if (a.k === 's') {
    const c = { k: 's', a: { num: a.a.num, den: a.a.den }, b: { num: a.b.num, den: a.b.den }, rad: a.rad }
    if (typeof a.dec === 'number') c.dec = a.dec
    return c
  }
  const c = { ...a }
  delete c.deg
  return c
}

function fromNum(n) {
  if (typeof n !== 'number' || !isFinite(n) || Math.floor(n) !== n) return fv(n)
  if (Math.abs(n) > fraction.MAX_SAFE) return fv(n)
  return { k: 'q', num: n === 0 ? 0 : n, den: 1 }
}

function markDeg(a) {
  const t = a.k === 's' ? cloneVal(a) : { ...a }
  t.deg = true
  return t
}

function keepDeg(src, dst) {
  if (src && src.deg) dst.deg = true
  return dst
}

function degToRad(n) {
  return (n * Math.PI) / 180
}

function combineAddDeg(a, b, isDegMode) {
  const ad = !!(a && a.deg)
  const bd = !!(b && b.deg)
  if (ad && bd) return { a, b, deg: true }
  if (!ad && !bd) return { a, b, deg: false }
  if (isDegMode) return { a, b, deg: true }
  // RAD 模式下显式角度与弧度混加：把 ° 转弧度再相加
  const aa = ad ? fv(degToRad(toNumber(a))) : a
  const bb = bd ? fv(degToRad(toNumber(b))) : b
  return { a: aa, b: bb, deg: false }
}

function addRaw(a, b) {
  if (a.k === 'q' && b.k === 'q') {
    const r = fraction.add(a, b)
    if (r) return wrapQ(r)
  } else if ((a.k === 'q' || a.k === 'r') && (b.k === 'q' || b.k === 'r')) {
    const ar = a.k === 'r' ? a : { num: a.num, den: a.den, rad: 1 }
    const br = b.k === 'r' ? b : { num: b.num, den: b.den, rad: 1 }
    const r = radical.add(ar, br)
    if (r) return wrapR(r)
  } else if (a.k === 's' && b.k === 'q') {
    const na = fraction.add(a.a, b)
    if (na) return sv(na, a.b, a.rad)
  } else if (a.k === 'q' && b.k === 's') {
    const na = fraction.add(a, b.a)
    if (na) return sv(na, b.b, b.rad)
  } else if (a.k === 's' && b.k === 'r' && a.rad === b.rad) {
    const nb = fraction.add(a.b, { num: b.num, den: b.den })
    if (nb) return sv(a.a, nb, a.rad)
  } else if (a.k === 'r' && b.k === 's' && a.rad === b.rad) {
    const nb = fraction.add({ num: a.num, den: a.den }, b.b)
    if (nb) return sv(b.a, nb, b.rad)
  } else if (a.k === 's' && b.k === 's' && a.rad === b.rad) {
    const na = fraction.add(a.a, b.a)
    const nb = fraction.add(a.b, b.b)
    if (na && nb) return sv(na, nb, a.rad)
  }
  const r = toNumber(a) + toNumber(b)
  return fv(checkFinite(r))
}

function add(a, b, isDegMode) {
  const m = combineAddDeg(a, b, isDegMode)
  const r = addRaw(m.a, m.b)
  if (m.deg) r.deg = true
  return r
}

function sub(a, b, isDegMode) {
  const m = combineAddDeg(a, b, isDegMode)
  const r = addRaw(m.a, negRaw(m.b))
  if (m.deg) r.deg = true
  return r
}

function mulRaw(a, b) {
  if (a.k === 'q' && b.k === 'q') {
    const r = fraction.mul(a, b)
    if (r) return wrapQ(r)
  } else if ((a.k === 'q' || a.k === 'r') && (b.k === 'q' || b.k === 'r')) {
    const ar = a.k === 'r' ? a : { num: a.num, den: a.den, rad: 1 }
    const br = b.k === 'r' ? b : { num: b.num, den: b.den, rad: 1 }
    const r = radical.mul(ar, br)
    if (r) return wrapR(r)
  } else if (a.k === 's' && b.k === 'q') {
    if (b.num === 0) return zero()
    const na = fraction.mul(a.a, b)
    const nb = fraction.mul(a.b, b)
    if (na && nb) return sv(na, nb, a.rad)
  } else if (a.k === 'q' && b.k === 's') {
    if (a.num === 0) return zero()
    const na = fraction.mul(b.a, a)
    const nb = fraction.mul(b.b, a)
    if (na && nb) return sv(na, nb, b.rad)
  } else if (a.k === 's' && b.k === 's' && a.rad === b.rad) {
    // (a1 + b1√r)(a2 + b2√r) = (a1a2 + b1b2r) + (a1b2 + a2b1)√r
    const p1 = fraction.mul(a.a, b.a)
    const p2 = fraction.mul(a.b, b.b)
    const p3 = fraction.mul(a.a, b.b)
    const p4 = fraction.mul(a.b, b.a)
    if (p1 && p2 && p3 && p4) {
      const p2r = fraction.mul(p2, { num: a.rad, den: 1 })
      if (p2r) {
        const na = fraction.add(p1, p2r)
        const nb = fraction.add(p3, p4)
        if (na && nb) return sv(na, nb, a.rad)
      }
    }
  }
  const an = toNumber(a)
  const bn = toNumber(b)
  return fv(checkUnderflow(an !== 0 && bn !== 0, an * bn))
}

function mul(a, b) {
  const r = mulRaw(a, b)
  const ad = !!(a && a.deg)
  const bd = !!(b && b.deg)
  if (ad !== bd) r.deg = true
  return r
}

function divRaw(a, b) {
  if (a.k === 'q' && b.k === 'q') {
    if (b.num === 0) throw calcErr('div_zero', '除数不能为零')
    const r = fraction.div(a, b)
    if (r) return wrapQ(r)
  } else if ((a.k === 'q' || a.k === 'r') && (b.k === 'q' || b.k === 'r')) {
    if (b.num === 0) throw calcErr('div_zero', '除数不能为零')
    const ar = a.k === 'r' ? a : { num: a.num, den: a.den, rad: 1 }
    const br = b.k === 'r' ? b : { num: b.num, den: b.den, rad: 1 }
    const r = radical.div(ar, br)
    if (r) return wrapR(r)
  } else if (a.k === 's' && b.k === 'q') {
    if (b.num === 0) throw calcErr('div_zero', '除数不能为零')
    const na = fraction.div(a.a, b)
    const nb = fraction.div(a.b, b)
    if (na && nb) return sv(na, nb, a.rad)
  }
  const d = toNumber(b)
  if (d === 0) throw calcErr('div_zero', '除数不能为零')
  const an = toNumber(a)
  return fv(checkUnderflow(an !== 0, an / d))
}

function div(a, b) {
  const r = divRaw(a, b)
  if (a && a.deg && !(b && b.deg)) r.deg = true
  return r
}

function pow(a, b) {
  if (a.k === 'q' && b.k === 'q' && b.den === 1 && Math.abs(b.num) <= 4096) {
    if (a.num === 0 && b.num < 0) throw calcErr('div_zero', '除数不能为零')
    const r = fraction.pow(a, b.num)
    if (r) return wrapQ(r)
  } else if (a.k === 'r' && b.k === 'q' && b.den === 1 && Math.abs(b.num) <= 4096) {
    if (a.num === 0 && b.num < 0) throw calcErr('div_zero', '除数不能为零')
    const r = radical.pow(a, b.num)
    if (r) return wrapR(r)
  } else if (a.k === 's' && b.k === 'q' && b.den === 1 && b.num >= 0 && b.num <= 8) {
    let acc = one()
    for (let i = 0; i < b.num; i++) acc = mulRaw(acc, a)
    return acc
  }
  const an = toNumber(a)
  const bn = toNumber(b)
  if (an === 0 && bn < 0) throw calcErr('div_zero', '除数不能为零')
  if (an < 0 && Math.floor(bn) !== bn) throw calcErr('root_domain', '负数不能开偶次或非整数次方')
  const r = Math.pow(an, bn)
  return fv(checkUnderflow(an !== 0 && isFinite(bn), r))
}

function negRaw(a) {
  if (a.k === 'q') return { k: 'q', num: a.num === 0 ? 0 : -a.num, den: a.den }
  if (a.k === 'r') return { k: 'r', num: a.num === 0 ? 0 : -a.num, den: a.den, rad: a.rad }
  if (a.k === 's') {
    const out = {
      k: 's',
      a: { num: a.a.num === 0 ? 0 : -a.a.num, den: a.a.den },
      b: { num: -a.b.num, den: a.b.den },
      rad: a.rad
    }
    if (typeof a.dec === 'number') out.dec = -a.dec
    return out
  }
  return fv(-a.v)
}

function neg(a) {
  return keepDeg(a, negRaw(a))
}

function absV(a) {
  let res
  if (a.k === 'q') res = { k: 'q', num: Math.abs(a.num), den: a.den }
  else if (a.k === 'r') res = { k: 'r', num: Math.abs(a.num), den: a.den, rad: a.rad }
  else if (a.k === 's') res = toNumber(a) < 0 ? negRaw(a) : cloneVal(a)
  else res = fv(Math.abs(a.v))
  return keepDeg(a, res)
}

function inv(a) {
  if (a.k === 'q') {
    if (a.num === 0) throw calcErr('div_zero', '除数不能为零')
    return wrapQ(fraction.inv(a))
  }
  if (a.k === 'r') {
    if (a.num === 0) throw calcErr('div_zero', '除数不能为零')
    const r = radical.inv(a)
    if (r) return wrapR(r)
  }
  const d = toNumber(a)
  if (d === 0) throw calcErr('div_zero', '除数不能为零')
  return fv(checkUnderflow(true, 1 / d))
}

function sqrtV(a) {
  const n = toNumber(a)
  if (n < 0) throw calcErr('root_domain', '负数不能开偶次方')
  if (n === 0) return zero()
  if (a.k === 'q') {
    const r = fraction.sqrt(a)
    if (r) return wrapQ(r)
    const radR = radical.sqrtQ(a)
    if (radR) return wrapR(radR)
  }
  return fv(Math.sqrt(n))
}

/** 整数 m >= 0 的精确 n 次方根，非完全 n 次幂返回 null */
function exactIntRoot(m, n) {
  if (m === 0) return 0
  if (m === 1) return 1
  if (!fraction.isSafeInt(m)) return null
  const guess = Math.round(Math.pow(m, 1 / n))
  for (let cand = Math.max(1, guess - 1); cand <= guess + 1; cand++) {
    let acc = 1
    let ok = true
    for (let i = 0; i < n; i++) {
      const next = fraction.safeMul(acc, cand)
      if (next === null || next > m) {
        ok = false
        break
      }
      acc = next
    }
    if (ok && acc === m) return cand
  }
  return null
}

function nthRoot(nVal, xVal, pos) {
  const n = toIntOrNull(nVal)
  if (n === null || n < 2) throw calcErr('root_index', '根指数须为 ≥2 的整数', pos)
  const xv = toNumber(xVal)
  if (n % 2 === 0 && xv < 0) throw calcErr('root_domain', '负数不能开偶次方', pos)
  if (xv === 0) return zero()
  const sign = xv < 0 ? -1 : 1
  if (xVal.k === 'q') {
    const rn = exactIntRoot(Math.abs(xVal.num), n)
    const rd = exactIntRoot(xVal.den, n)
    if (rn !== null && rd !== null) return qv(sign * rn, rd)
  }
  return fv(checkUnderflow(true, sign * Math.pow(Math.abs(xv), 1 / n), pos))
}

/** 精确检查 a^k == x（用于任意底对数 logb） */
function exactIntLog(baseQ, argQ) {
  if (baseQ.num <= 0 || baseQ.num === baseQ.den || argQ.num <= 0) return null
  if (argQ.num === 1 && argQ.den === 1) return qv(0, 1)
  for (let k = 1; k <= 64; k++) {
    const p = fraction.pow(baseQ, k)
    if (p && p.num === argQ.num && p.den === argQ.den) return qv(k, 1)
    const invP = fraction.pow(baseQ, -k)
    if (invP && invP.num === argQ.num && invP.den === argQ.den) return qv(-k, 1)
    if (!p && !invP) break
  }
  return null
}

function logBase(baseVal, argVal, pos) {
  const bv = toNumber(baseVal)
  if (isNaN(bv) || bv <= 0 || Math.abs(bv - 1) <= 1e-15) {
    throw calcErr('log_base_domain', '对数底数须为正且不等于 1', pos)
  }
  const xv = toNumber(argVal)
  if (isNaN(xv) || xv <= 0) {
    throw calcErr('log_domain', '对数真数须大于 0', pos)
  }
  if (isQ(baseVal) && isQ(argVal)) {
    const ex = exactIntLog(baseVal, argVal)
    if (ex) return ex
  }
  const r = Math.log(xv) / Math.log(bv)
  return fv(checkFinite(r, pos))
}

function fact(a, pos) {
  const n = toIntOrNull(a)
  if (n === null || n < 0 || n > 170) throw calcErr('fact_domain', '阶乘须为 0～170 的整数', pos)
  let r = 1
  for (let i = 2; i <= n; i++) r *= i
  return fv(checkFinite(r, pos))
}

// ---------- 三角 / 反三角（特殊角精确化） ----------

function snapClose(x, target) {
  return Math.abs(x - target) < 1e-12
}

function evalTrigDeg(name, degVal, pos) {
  let m = degVal % 360
  if (m < 0) m += 360
  if (snapClose(m, 360)) m = 0
  if (name === 'sin') {
    if (snapClose(m, 0) || snapClose(m, 180)) return zero()
    if (snapClose(m, 90)) return one()
    if (snapClose(m, 270)) return qv(-1, 1)
    if (snapClose(m, 30) || snapClose(m, 150)) return qv(1, 2)
    if (snapClose(m, 210) || snapClose(m, 330)) return qv(-1, 2)
    if (snapClose(m, 45) || snapClose(m, 135)) return rv(1, 2, 2)
    if (snapClose(m, 225) || snapClose(m, 315)) return rv(-1, 2, 2)
    if (snapClose(m, 60) || snapClose(m, 120)) return rv(1, 2, 3)
    if (snapClose(m, 240) || snapClose(m, 300)) return rv(-1, 2, 3)
    return fv(Math.sin(degToRad(m)))
  }
  if (name === 'cos') {
    if (snapClose(m, 90) || snapClose(m, 270)) return zero()
    if (snapClose(m, 0)) return one()
    if (snapClose(m, 180)) return qv(-1, 1)
    if (snapClose(m, 60) || snapClose(m, 300)) return qv(1, 2)
    if (snapClose(m, 120) || snapClose(m, 240)) return qv(-1, 2)
    if (snapClose(m, 45) || snapClose(m, 315)) return rv(1, 2, 2)
    if (snapClose(m, 135) || snapClose(m, 225)) return rv(-1, 2, 2)
    if (snapClose(m, 30) || snapClose(m, 330)) return rv(1, 2, 3)
    if (snapClose(m, 150) || snapClose(m, 210)) return rv(-1, 2, 3)
    return fv(Math.cos(degToRad(m)))
  }
  // tan
  if (snapClose(m, 90) || snapClose(m, 270)) {
    throw calcErr('tan_undef', '正切函数在此处无定义', pos)
  }
  if (snapClose(m, 0) || snapClose(m, 180)) return zero()
  if (snapClose(m, 45) || snapClose(m, 225)) return one()
  if (snapClose(m, 135) || snapClose(m, 315)) return qv(-1, 1)
  if (snapClose(m, 30) || snapClose(m, 210)) return rv(1, 3, 3)
  if (snapClose(m, 150) || snapClose(m, 330)) return rv(-1, 3, 3)
  if (snapClose(m, 60) || snapClose(m, 240)) return rv(1, 1, 3)
  if (snapClose(m, 120) || snapClose(m, 300)) return rv(-1, 1, 3)
  return fv(Math.tan(degToRad(m)))
}

function evalTrig(name, inner, isDeg, pos) {
  const n = checkFinite(toNumber(inner), pos)
  if ((inner && inner.deg) || isDeg) return evalTrigDeg(name, n, pos)
  const c = Math.cos(n)
  if (name === 'tan') {
    if (Math.abs(c) < 1e-14) throw calcErr('tan_undef', '正切函数在此处无定义', pos)
    const s = Math.sin(n)
    return fv(Math.abs(s) < 1e-14 ? 0 : s / c)
  }
  const r = name === 'sin' ? Math.sin(n) : c
  if (Math.abs(r) < 1e-14) return fv(0)
  if (Math.abs(r - 1) < 1e-14) return fv(1)
  if (Math.abs(r + 1) < 1e-14) return fv(-1)
  return fv(r)
}

function evalInvTrig(name, inner, isDeg, pos) {
  const n = checkFinite(toNumber(inner), pos)
  if ((name === 'asin' || name === 'acos') && (n < -1 || n > 1)) {
    throw calcErr('invtrig_domain', '反三角函数参数须在 [-1, 1]', pos)
  }
  let res = name === 'asin' ? Math.asin(n) : name === 'acos' ? Math.acos(n) : Math.atan(n)
  if (isDeg) {
    res = (res * 180) / Math.PI
    const rd = Math.round(res)
    if (Math.abs(res - rd) < 1e-12 && Math.abs(rd) <= 180) return qv(rd, 1)
  }
  return fv(Math.abs(res) < 1e-14 ? 0 : res)
}

const val = {
  q: qv,
  fromQ: wrapQ,
  r: rv,
  fromR: wrapR,
  s: sv,
  f: fv,
  zero,
  one,
  fromNum,
  add,
  sub,
  mul,
  div,
  pow,
  neg,
  abs: absV,
  inv,
  sqrt: sqrtV,
  nthRoot,
  logBase,
  toNumber,
  isZero,
  isInt: isIntVal,
  isQ,
  isR,
  isS,
  isExact,
  cloneVal
}

// ---------- 词法 ----------

/** 多字符单词按最长匹配；logb/asin/acos/atan/root/Ans 必须在短词之前 */
const FUNCS = ['sqrt', 'root', 'logb', 'logₐ', 'ⁿ√', 'n√', 'asin', 'acos', 'atan', 'sin', 'cos', 'tan', 'log', 'inv', 'ln']

function canEndValue(t) {
  if (!t) return false
  if (t.type === 'num' || t.type === 'var' || t.type === 'const' || t.type === 'ans' || t.type === 'post') return true
  if (t.type === 'abs') return t.role === 'close'
  if (t.type === 'paren') return t.value === ')'
  return false
}

function canStartValue(t) {
  if (t.type === 'num' || t.type === 'var' || t.type === 'const' || t.type === 'ans' || t.type === 'fn') return true
  if (t.type === 'abs') return t.role === 'open'
  if (t.type === 'paren') return t.value === '('
  return false
}

/** 小数/整数原文 -> 精确有理数；支持科学计数法；超出安全整数时返回 null */
function numberToQ(raw) {
  let mantissaStr = raw
  let exp = 0
  const ePos = raw.search(/[eE]/)
  if (ePos >= 0) {
    mantissaStr = raw.slice(0, ePos)
    exp = parseInt(raw.slice(ePos + 1), 10)
    if (!isFinite(exp)) return null
  }
  const dot = mantissaStr.indexOf('.')
  let num
  let den
  if (dot < 0) {
    num = Number(mantissaStr)
    den = 1
  } else {
    const ip = mantissaStr.slice(0, dot) || '0'
    const fp = mantissaStr.slice(dot + 1)
    if (fp.length > 15) return null
    den = Math.pow(10, fp.length)
    num = Number(ip + fp)
  }
  if (!isFinite(num) || !isFinite(den)) return null
  if (!fraction.isSafeInt(num) || !fraction.isSafeInt(den) || den <= 0) return null

  if (exp >= 0) {
    if (exp > 15) return null
    const mult = Math.pow(10, exp)
    const newNum = fraction.safeMul(num, mult)
    if (newNum === null) return null
    num = newNum
  } else {
    const absExp = -exp
    if (absExp > 15) return null
    const mult = Math.pow(10, absExp)
    const newDen = fraction.safeMul(den, mult)
    if (newDen === null) return null
    den = newDen
  }
  try {
    return fraction.make(num, den)
  } catch (e) {
    return null
  }
}

function normFnName(name) {
  if (name === 'ⁿ√' || name === 'n√') return 'root'
  if (name === 'logₐ') return 'logb'
  return name
}

function tokenize(input) {
  const raw = String(input || '')
  const tokens = []
  let i = 0
  let barOpen = false

  function push(tok) {
    const prev = tokens.length ? tokens[tokens.length - 1] : null
    if (prev && canEndValue(prev) && canStartValue(tok)) {
      tokens.push({ type: 'op', value: '*', pos: tok.pos, implicit: true })
    }
    tokens.push(tok)
  }

  while (i < raw.length) {
    const ch = raw[i]
    if (ch === ' ' || ch === '\t' || ch === '\r') {
      i++
      continue
    }

    if (/[0-9.]/.test(ch)) {
      const start = i
      let j = i
      let dots = 0
      while (j < raw.length && /[0-9.]/.test(raw[j])) {
        if (raw[j] === '.') dots++
        j++
      }
      if (dots > 1) throw calcErr('bad_number', '小数格式错误', start)
      const mantStr = raw.slice(i, j)
      if (mantStr === '.') throw calcErr('bad_number', '小数格式错误', start)

      // 科学计数法：数字后紧跟 E/e + 可选正负号 + 至少一位数字
      // （键盘常数 e 会由编辑器插成 *e，与科学计数法彻底区分）
      let hasSci = false
      if (j < raw.length && (raw[j] === 'e' || raw[j] === 'E')) {
        let k = j + 1
        if (k < raw.length && (raw[k] === '+' || raw[k] === '-')) k++
        if (k < raw.length && /[0-9]/.test(raw[k])) {
          while (k < raw.length && /[0-9]/.test(raw[k])) k++
          j = k
          hasSci = true
        }
      }

      const numStr = raw.slice(i, j)
      const valNum = Number(numStr)
      if (!isFinite(valNum)) throw calcErr('overflow', '数值超出表示范围', start)
      if (hasSci && valNum === 0 && Number(mantStr) !== 0) {
        throw calcErr('underflow', '数值超出表示范围', start)
      }
      const q = numberToQ(numStr)
      push({ type: 'num', value: q ? q.num / q.den : valNum, q: q, pos: start })
      i = j
      continue
    }

    if (raw.slice(i, i + 3) === 'Ans') {
      push({ type: 'ans', value: 'Ans', pos: i })
      i += 3
      continue
    }

    // 检查多字符函数名
    let fn = null
    for (let k = 0; k < FUNCS.length; k++) {
      const name = FUNCS[k]
      if (raw.slice(i, i + name.length) === name) {
        fn = name
        break
      }
    }
    if (fn) {
      push({ type: 'fn', value: normFnName(fn), pos: i })
      i += fn.length
      continue
    }

    if (ch === '√') {
      push({ type: 'fn', value: 'sqrt', pos: i })
      i++
      continue
    }
    if (ch === 'π') {
      push({ type: 'const', value: 'π', v: Math.PI, pos: i })
      i++
      continue
    }
    if (ch === 'e') {
      push({ type: 'const', value: 'e', v: Math.E, pos: i })
      i++
      continue
    }
    if (ch === 'x' || ch === 'y' || ch === 'z') {
      push({ type: 'var', value: ch, pos: i })
      i++
      continue
    }
    if (raw.slice(i, i + 2) === '>=' || raw.slice(i, i + 2) === '<=') {
      push({ type: 'rel', value: raw.slice(i, i + 2), pos: i })
      i += 2
      continue
    }
    if (ch === '≥') {
      push({ type: 'rel', value: '>=', pos: i })
      i++
      continue
    }
    if (ch === '≤') {
      push({ type: 'rel', value: '<=', pos: i })
      i++
      continue
    }
    if (ch === '=' || ch === '>' || ch === '<') {
      push({ type: 'rel', value: ch, pos: i })
      i++
      continue
    }
    if (ch === ';' || ch === '\n') {
      push({ type: 'sep', value: ';', pos: i })
      i++
      continue
    }
    if (ch === ',') {
      push({ type: 'comma', value: ',', pos: i })
      i++
      continue
    }
    if (ch === '|') {
      push({ type: 'abs', value: '|', role: barOpen ? 'close' : 'open', pos: i })
      barOpen = !barOpen
      i++
      continue
    }
    if (ch === '!' || ch === '%' || ch === '°') {
      push({ type: 'post', value: ch, pos: i })
      i++
      continue
    }
    if (ch === '(' || ch === ')') {
      push({ type: 'paren', value: ch, pos: i })
      i++
      continue
    }
    if (ch === '×') {
      push({ type: 'op', value: '*', pos: i })
      i++
      continue
    }
    if (ch === '÷') {
      push({ type: 'op', value: '/', pos: i })
      i++
      continue
    }
    if (ch === '−') {
      push({ type: 'op', value: '-', pos: i })
      i++
      continue
    }
    if (ch === '+' || ch === '-' || ch === '*' || ch === '/' || ch === '^') {
      push({ type: 'op', value: ch, pos: i })
      i++
      continue
    }
    throw calcErr('bad_char', '存在非法字符「' + ch + '」', i)
  }
  return tokens
}

// ---------- AST 解析（单份语法，求值与求解共用） ----------

function parseAst(tokens) {
  let pos = 0
  let depth = 0

  function enter(at) {
    depth++
    if (depth > MAX_DEPTH) throw calcErr('too_deep', '括号嵌套过深（最多 32 层）', at)
  }
  function leave() {
    depth--
  }
  function peek() {
    return tokens[pos]
  }
  function take() {
    return tokens[pos++]
  }

  function expr() {
    let left = term()
    while (peek() && peek().type === 'op' && (peek().value === '+' || peek().value === '-')) {
      const op = take()
      const right = term()
      left = { k: 'bin', op: op.value, left, right, pos: op.pos }
    }
    return left
  }

  function term() {
    let left = unary()
    while (peek() && peek().type === 'op' && (peek().value === '*' || peek().value === '/')) {
      const op = take()
      const right = unary()
      left = { k: 'bin', op: op.value, left, right, pos: op.pos }
    }
    return left
  }

  function unary() {
    if (peek() && peek().type === 'op' && (peek().value === '+' || peek().value === '-')) {
      const op = take()
      enter(op.pos)
      const arg = unary()
      leave()
      return { k: 'un', op: op.value, arg, pos: op.pos }
    }
    return power()
  }

  /** ^ 高于乘除，右结合：2^3^2 = 2^(3^2) = 512 */
  function power() {
    let base = postfix()
    if (peek() && peek().type === 'op' && peek().value === '^') {
      const op = take()
      const exp = unary()
      base = { k: 'bin', op: '^', left: base, right: exp, pos: op.pos }
    }
    return base
  }

  function postfix() {
    let node = primary()
    while (peek() && peek().type === 'post') {
      const t = take()
      node = { k: 'post', op: t.value, arg: node, pos: t.pos }
    }
    return node
  }

  function primary() {
    const t = peek()
    if (!t) throw calcErr('unexpected_end', '表达式不完整', tokens.length ? tokens[tokens.length - 1].pos + 1 : 0)

    if (t.type === 'num') {
      take()
      return { k: 'num', value: t.value, q: t.q, pos: t.pos }
    }
    if (t.type === 'const') {
      take()
      return { k: 'const', value: t.value, v: t.v, pos: t.pos }
    }
    if (t.type === 'ans') {
      take()
      return { k: 'ans', pos: t.pos }
    }
    if (t.type === 'var') {
      take()
      return { k: 'var', value: t.value, pos: t.pos }
    }
    if (t.type === 'paren' && t.value === '(') {
      take()
      enter(t.pos)
      if (peek() && peek().type === 'paren' && peek().value === ')') {
        throw calcErr('unexpected_end', '括号内不能为空', t.pos)
      }
      const node = expr()
      const close = take()
      if (!close || close.type !== 'paren' || close.value !== ')') {
        throw calcErr('missing_rparen', '缺少右括号', t.pos)
      }
      leave()
      return node
    }
    if (t.type === 'abs') {
      if (t.role !== 'open') throw calcErr('missing_bar', '缺少绝对值竖线', t.pos)
      let close = -1
      for (let k = pos + 1; k < tokens.length; k++) {
        if (tokens[k].type === 'abs') {
          if (tokens[k].role !== 'close') throw calcErr('nested_abs', '不支持嵌套绝对值', tokens[k].pos)
          close = k
          break
        }
      }
      if (close < 0) throw calcErr('missing_bar', '缺少绝对值竖线', t.pos)
      const inner = tokens.slice(pos + 1, close)
      if (!inner.length) throw calcErr('missing_bar', '绝对值内不能为空', t.pos)
      enter(t.pos)
      const arg = parseAst(inner)
      leave()
      pos = close + 1
      return { k: 'abs', arg, pos: t.pos }
    }
    if (t.type === 'fn') {
      take()
      const name = t.value
      if (name === 'sqrt' && (!peek() || peek().type !== 'paren' || peek().value !== '(')) {
        enter(t.pos)
        const arg = unary()
        leave()
        return { k: 'fn', name, args: [arg], pos: t.pos }
      }
      const open = take()
      if (!open || open.type !== 'paren' || open.value !== '(') {
        throw calcErr('missing_lparen', '函数「' + name + '」缺少左括号', t.pos)
      }
      enter(t.pos)
      if (peek() && peek().type === 'paren' && peek().value === ')') {
        throw calcErr('missing_arg', '函数参数不能为空', open.pos)
      }
      const args = [expr()]
      if (name === 'root' || name === 'logb') {
        const comma = take()
        if (!comma || comma.type !== 'comma') {
          throw calcErr('missing_arg', (name === 'root' ? 'n 次根' : '对数') + '需要 2 个参数', open.pos)
        }
        if (!peek() || (peek().type === 'paren' && peek().value === ')')) {
          throw calcErr('missing_arg', '缺少第 2 个参数', comma.pos)
        }
        args.push(expr())
      }
      const close = take()
      if (!close || close.type !== 'paren' || close.value !== ')') {
        throw calcErr('missing_rparen', '缺少右括号', open.pos)
      }
      leave()
      return { k: 'fn', name, args, pos: t.pos }
    }
    if (t.type === 'rel') throw calcErr('has_rel', '表达式含关系符，请使用求解', t.pos)
    if (t.type === 'sep') throw calcErr('has_rel', '多行方程请使用求解', t.pos)
    if (t.type === 'comma') throw calcErr('extra_token', '逗号只能用于多参数函数', t.pos)
    if (t.type === 'paren' && t.value === ')') throw calcErr('bad_paren', '多余的右括号', t.pos)
    throw calcErr('extra_token', '无法识别的符号', t.pos)
  }

  const root = expr()
  if (pos !== tokens.length) {
    const rest = tokens[pos]
    if (rest.type === 'rel') throw calcErr('has_rel', '表达式含关系符，请使用求解', rest.pos)
    if (rest.type === 'sep') throw calcErr('has_rel', '多行方程请使用求解', rest.pos)
    if (rest.type === 'paren' && rest.value === ')') throw calcErr('bad_paren', '多余的右括号', rest.pos)
    throw calcErr('extra_token', '存在多余符号', rest.pos)
  }
  return root
}

function evalAst(node, opts) {
  const isDeg = !!(opts && opts.deg)
  const ans = opts && opts.ans ? opts.ans : null
  const vars = opts && opts.vars ? opts.vars : null

  function go(n) {
    if (n.k === 'num') return n.q ? wrapQ(n.q) : fv(n.value)
    if (n.k === 'const') return fv(n.v)
    if (n.k === 'ans') {
      if (!ans) throw calcErr('no_ans', '暂无 Ans 值', n.pos)
      return cloneVal(ans)
    }
    if (n.k === 'var') {
      if (vars && Object.prototype.hasOwnProperty.call(vars, n.value)) {
        return cloneVal(vars[n.value])
      }
      throw calcErr('has_var', '含未知数 ' + n.value + '，请使用求解', n.pos)
    }
    if (n.k === 'un') {
      const a = go(n.arg)
      return n.op === '-' ? neg(a) : a
    }
    if (n.k === 'post') {
      const a = go(n.arg)
      if (n.op === '%') return div(a, qv(100, 1))
      if (n.op === '°') return markDeg(a)
      return fact(a, n.pos)
    }
    if (n.k === 'abs') return absV(go(n.arg))
    if (n.k === 'bin') {
      const l = go(n.left)
      const r = go(n.right)
      if (n.op === '+') return add(l, r, isDeg)
      if (n.op === '-') return sub(l, r, isDeg)
      if (n.op === '*') return mul(l, r)
      if (n.op === '/') {
        try {
          return div(l, r)
        } catch (e) {
          if (e.pos < 0) e.pos = n.pos
          throw e
        }
      }
      if (n.op === '^') {
        try {
          return pow(l, r)
        } catch (e) {
          if (e.pos < 0) e.pos = n.pos
          throw e
        }
      }
    }
    if (n.k === 'fn') {
      const name = n.name
      if (name === 'root') return nthRoot(go(n.args[0]), go(n.args[1]), n.pos)
      if (name === 'logb') return logBase(go(n.args[0]), go(n.args[1]), n.pos)
      const arg = go(n.args[0])
      if (name === 'sqrt') {
        try {
          return sqrtV(arg)
        } catch (e) {
          if (e.pos < 0) e.pos = n.pos
          throw e
        }
      }
      if (name === 'inv') {
        try {
          return inv(arg)
        } catch (e) {
          if (e.pos < 0) e.pos = n.pos
          throw e
        }
      }
      if (name === 'sin' || name === 'cos' || name === 'tan') return evalTrig(name, arg, isDeg, n.pos)
      if (name === 'asin' || name === 'acos' || name === 'atan') return evalInvTrig(name, arg, isDeg, n.pos)
      const x = toNumber(arg)
      if (isNaN(x) || x <= 0) throw calcErr('log_domain', '对数真数须大于 0', n.pos)
      return fv(checkFinite(name === 'log' ? Math.log10(x) : Math.log(x), n.pos))
    }
    throw calcErr('extra_token', '语法错误', n.pos)
  }

  const v = go(node)
  checkFinite(toNumber(v), node.pos)
  return v
}

// ---------- 对外 ----------

function evaluateVal(input, opts) {
  const src = String(input || '')
  if (src.length > MAX_EVAL_LEN) throw calcErr('too_long', '表达式过长')
  const tokens = tokenize(src)
  if (!tokens.length) throw calcErr('empty', '输入为空', 0)
  const ast = parseAst(tokens)
  return evalAst(ast, opts)
}

function evaluate(input, opts) {
  return toNumber(evaluateVal(input, opts))
}

function formatNumber(n) {
  if (typeof n !== 'number' || isNaN(n) || !isFinite(n)) return '错误'
  if (n === 0) return '0'
  const abs = Math.abs(n)
  if (abs >= 1e10 || abs < 1e-6) {
    return n.toExponential(6).replace(/\.?0+e/, 'e')
  }
  let s = n.toFixed(8)
  if (s.indexOf('.') >= 0) s = s.replace(/0+$/, '').replace(/\.$/, '')
  if (s === '-0') s = '0'
  return s
}

function formatSurd(s) {
  const a = s.a
  const b = s.b
  const rad = s.rad
  const radStr = '√' + rad
  if (a.den === b.den) {
    const absB = Math.abs(b.num)
    const bTerm = (b.num < 0 ? '-' : '+') + (absB === 1 ? '' : absB) + radStr
    if (b.den === 1) return a.num + bTerm
    return '(' + a.num + bTerm + ')/' + b.den
  }
  const aStr = a.den === 1 ? String(a.num) : a.num + '/' + a.den
  const bMag = { num: Math.abs(b.num), den: b.den, rad }
  return aStr + (b.num < 0 ? '-' : '+') + radical.format(bMag)
}

function format(result, opts) {
  const fracOn = !!(opts && opts.fracOn)
  if (typeof result === 'number') return formatNumber(result)
  if (!result || (result.k !== 'q' && result.k !== 'f' && result.k !== 'r' && result.k !== 's')) return '错误'
  if (result.k === 'q') {
    if (result.den === 1) return String(result.num === 0 ? 0 : result.num)
    if (fracOn) return result.num + '/' + result.den
    return formatNumber(result.num / result.den)
  }
  if (result.k === 'r') {
    if (fracOn) return radical.format(result)
    return formatNumber(radical.toNumber(result))
  }
  if (result.k === 's') {
    if (fracOn) return formatSurd(result)
    return formatNumber(toNumber(result))
  }
  return formatNumber(result.v)
}

/** 内部规范串 -> 展示数学符号，并同步映射光标位置 */
const DISPLAY_RULES = [
  ['logb(', 'logb('],
  ['root(', 'n√('],
  ['sqrt(', '√('],
  ['<=', '≤'],
  ['>=', '≥'],
  ['*', '×'],
  ['/', '÷'],
  ['-', '−']
]

function mapDisplay(expr, cursor) {
  const s = String(expr || '')
  const cur = typeof cursor === 'number' ? Math.max(0, Math.min(s.length, cursor)) : s.length
  let out = ''
  let outCur = 0
  let i = 0
  while (i < s.length) {
    if (i === cur) outCur = out.length
    let matched = false
    for (let k = 0; k < DISPLAY_RULES.length; k++) {
      const from = DISPLAY_RULES[k][0]
      const to = DISPLAY_RULES[k][1]
      if (s.slice(i, i + from.length) === from) {
        if (cur > i && cur < i + from.length) outCur = out.length + to.length
        out += to
        i += from.length
        matched = true
        break
      }
    }
    if (!matched) {
      out += s[i]
      i++
    }
  }
  if (cur >= s.length) outCur = out.length
  return { text: out, cursor: outCur }
}

function toDisplay(expr) {
  return mapDisplay(expr, 0).text
}

/** 把 raw 字符偏移转成 1-based 行列 */
function posToLineCol(raw, pos) {
  const s = String(raw || '')
  const idx = typeof pos === 'number' && pos >= 0 ? Math.min(pos, s.length) : 0
  let line = 1
  let col = 1
  for (let i = 0; i < idx; i++) {
    if (s[i] === '\n' || s[i] === ';') {
      line++
      col = 1
    } else {
      col++
    }
  }
  return { line, col, index: idx }
}

function errorInfo(e, raw) {
  const msg = (e && (e.userMsg || e.message)) ? String(e.userMsg || e.message) : '输入无效'
  const pos = e && typeof e.pos === 'number' ? e.pos : -1
  const lc = pos >= 0 ? posToLineCol(raw, pos) : null
  const isKnown = e && typeof e.code === 'string'
  return {
    code: isKnown ? e.code : 'invalid',
    message: isKnown ? msg : '输入无效',
    pos: lc
  }
}

/** 会被整块删除的多字符尾巴，按长度降序 */
const MULTI = [
  'sqrt(',
  'root(',
  'logb(',
  'asin(',
  'acos(',
  'atan(',
  'sin(',
  'cos(',
  'tan(',
  'log(',
  'inv(',
  'ln(',
  'Ans',
  '>=',
  '<=',
  '^2',
  '^3'
].sort((a, b) => b.length - a.length)

function backspaceToken(s) {
  const str = String(s || '')
  for (let i = 0; i < MULTI.length; i++) {
    const m = MULTI[i]
    if (str.length >= m.length && str.slice(str.length - m.length) === m) {
      return str.slice(0, str.length - m.length)
    }
  }
  return str.slice(0, str.length - 1)
}

function looksLikeEquation(s) {
  return /[xyz]|>=|<=|[≥≤=<>;\n]/.test(String(s || ''))
}

export default {
  evaluate,
  evaluateVal,
  format,
  formatNumber,
  tokenize,
  parseAst,
  evalAst,
  toDisplay,
  mapDisplay,
  posToLineCol,
  errorInfo,
  backspaceToken,
  looksLikeEquation,
  val,
  MULTI,
  MAX_DEPTH
}
