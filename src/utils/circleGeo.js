/**
 * 屏幕形状几何契约 —— 圆屏 / 胶囊屏 / 方屏的可视宽与安全盒计算（纯函数、无状态）。
 *
 * 形状必须由调用方显式传入（来自 profile 的 screen.shape），禁止再用「屏宽 < N」
 * 之类的启发式猜形状：466 圆屏比 432 方屏更宽，靠宽度猜会把圆屏当方屏铺满，
 * 内容直接掉进圆角外。
 *
 * 约定：所有输入输出都是 CSS 像素整数（手环 1.6" 屏 1 CSS px = 1 物理像素）。
 * 宽度一律向下取整（宁可少一像素也不越界），居中偏移四舍五入。
 */

export const CIRCLE = 'circle'
export const RECT = 'rect'
export const PILL = 'pill-shaped'

const SHAPES = [CIRCLE, RECT, PILL]

/** 非圆形状左右各留 3px：band10 卡片基线就是 206 = 212 − 6 */
const SIDE_PAD = 3

function floor1(v) {
  const n = Math.floor(v)
  return n > 0 ? n : 0
}

function assertShape(shape) {
  if (SHAPES.indexOf(shape) === -1) throw new Error('未知 screen.shape: ' + shape)
}

/** 圆半径（圆屏取短边一半；非圆返回 0） */
export function radiusOf(shape, screen) {
  assertShape(shape)
  return shape === CIRCLE ? circleOf(screen).r : 0
}

/** 形状垂直中线 y（圆屏 = h/2；胶囊屏同样，两端是半径 w/2 的半圆帽） */
export function centerY(shape, screen) {
  assertShape(shape)
  return shape === CIRCLE ? circleOf(screen).cy : screen.h / 2
}

/** y 行在形状内的可视半宽（未扣 inset） */
export function halfWidthAtY(shape, screen, y) {
  assertShape(shape)
  const w = screen.w
  const h = screen.h
  if (shape === RECT) return w / 2
  if (shape === PILL) {
    // 跑道屏 = 直边段 + 两端半径 cap 的半圆帽。band10 实测直边一直到 y≈466，
    // 严格胶囊（cap = w/2）会把直边段算短，故允许 profile 用 screen.cap 记录真实帽半径。
    const cap = Math.min(screen.cap != null ? screen.cap : w / 2, h / 2)
    if (y < cap) return Math.sqrt(cap * cap - (cap - y) * (cap - y))
    if (y > h - cap) return Math.sqrt(cap * cap - (y - (h - cap)) * (y - (h - cap)))
    return w / 2
  }
  const m = circleOf(screen)
  const dy = Math.abs(y - m.cy)
  if (dy >= m.r) return 0
  return Math.sqrt(m.r * m.r - dy * dy)
}

/**
 * 圆屏的实际可视圆：模拟器皮肤 mask 测出来圆心并不在几何中心（466 屏可视圆 cy≈218、
 * 表壳开孔还左右偏 2~7px），拿理想圆算会把内容整体压低十几像素。
 * profile 有 screen.mask 时按实测，没有时退回理想圆。
 */
export function circleOf(screen) {
  const m = screen.mask
  if (m) return { cx: m.cx, cy: m.cy, r: m.r }
  const r = Math.min(screen.w, screen.h) / 2
  return { cx: screen.w / 2, cy: screen.h / 2, r: r }
}

/** y 行整行可视宽（物理边界，不含安全内缩） */
export function visibleWidthAtY(shape, screen, y) {
  return floor1(2 * halfWidthAtY(shape, screen, y))
}

/**
 * y 行可用安全宽 = 可视宽 − 2×inset。
 * 跨行盒取「离中心最远的那一端」为准（那一端最窄），保证整盒都在圆内。
 */
export function safeWidthAtY(shape, screen, y, opts) {
  assertShape(shape)
  const inset = (opts && opts.inset) || 0
  return floor1(Math.max(0, 2 * halfWidthAtY(shape, screen, y) - 2 * inset))
}

/** [y, y+h] 竖带内始终可用的宽度（含 inset）—— 取两端较窄的一侧 */
export function bandWidth(shape, screen, y, h, opts) {
  assertShape(shape)
  return Math.min(safeWidthAtY(shape, screen, y, opts), safeWidthAtY(shape, screen, y + h, opts))
}

/**
 * 把期望盒 {y,h,w?} 收进形状安全区：宽度取竖带可用宽与期望宽的较小值，水平居中。
 * 返回 {x,y,w,h} —— 调用方直接绑到 style 上，不再自行算 left。
 */
export function fitBox(shape, screen, box, opts) {
  assertShape(shape)
  const inset = (opts && opts.inset) || 0
  const maxW = opts && opts.width != null ? Math.min(opts.width, screen.w) : screen.w
  const avail = Math.min(bandWidth(shape, screen, box.y, box.h, { inset }), maxW)
  const w = floor1(box.w != null ? Math.min(box.w, avail) : avail)
  const h = box.h
  return { x: Math.round((screen.w - w) / 2), y: box.y, w: w, h: h }
}

/**
 * 正文视口：[contentTop, contentBottom] 之间能整块绘制的矩形。
 * 圆屏下这个矩形的宽由最窄一端决定，比屏宽小得多 —— 这就是卡片/列表/底栏的宽度口径。
 */
export function safeViewport(shape, screen, top, bottom, opts) {
  assertShape(shape)
  const inset = (opts && opts.inset) || 0
  const h = Math.max(0, bottom - top)
  return fitBox(shape, screen, { y: top, h: h }, { inset })
}

/**
 * 一行 n 格的网格几何（**圆屏专用**，非圆形状返回 null、不参与任何矩形屏排版）。
 *
 * 列数 n 是设计取值（首页 3-4-3，不由弦宽反推）；格宽 = min(设计宽 cfg.w,
 * floor((该行竖带 bandWidth − gap×(n−1)) / n))。行宽取 y..y+h 两端较窄的弦宽（inset 缺省 6），
 * 保证整行四角都在圆内。返回 {x, rowW, cellW}：
 *   x    = 整行居中偏移（round((屏宽 − rowW)/2)；模板也可用 flex 居中，值供测试/对账）
 *   rowW = n×cellW + gap×(n−1)
 *   cellW= 格宽
 * 首页与后续「一行 n 格、按该行弦宽收宽」的网格必须走同一公式，禁止逐页手算。
 */
export function rowCells(shape, screen, y, h, cfg) {
  assertShape(shape)
  if (shape !== CIRCLE) return null
  const c = cfg || {}
  const n = Math.floor(c.n || 0)
  if (!n || n < 1) return null
  const gap = c.gap != null ? c.gap : 6
  const design = c.w != null ? c.w : screen.w
  const inset = c.inset != null ? c.inset : 6
  const bandW = bandWidth(shape, screen, y, h, { inset })
  const cellW = Math.min(design, floor1((bandW - gap * (n - 1)) / n))
  if (cellW < 1) return null
  const rowW = cellW * n + gap * (n - 1)
  return { x: Math.round((screen.w - rowW) / 2), rowW: rowW, cellW: cellW }
}

/**
 * 键盘逐行几何：每行 keys 个键 + 行距，键宽由该行可用宽反推（只缩不放，上限 maxKeyW）。
 * rows 自上而下；返回每行 {y, x, w, keyW, gap, h}，整块从 bottom 往上排。
 */
export function keyboardRows(shape, screen, cfg) {
  assertShape(shape)
  const inset = cfg.inset || 0
  const gap = cfg.gap != null ? cfg.gap : 3
  const keyH = cfg.keyH || 56
  const maxKeyW = cfg.maxKeyW || 64
  const minKeyW = cfg.minKeyW || 28
  const rows = cfg.rows || []
  const out = []
  for (let i = 0; i < rows.length; i++) {
    const n = rows[i]
    if (n <= 0) continue
    const y = (cfg.rowY ? cfg.rowY[i] : cfg.top + i * (keyH + (cfg.rowGap != null ? cfg.rowGap : gap))) || 0
    const avail = bandWidth(shape, screen, y, keyH, { inset })
    let keyW = Math.floor((avail - (n - 1) * gap) / n)
    if (keyW > maxKeyW) keyW = maxKeyW
    if (keyW < minKeyW) keyW = minKeyW
    const w = keyW * n + gap * (n - 1)
    out.push({ y: y, h: keyH, w: w, keyW: keyW, gap: gap, x: Math.round((screen.w - w) / 2) })
  }
  return out
}

/** 键盘块占用的总高（rows 行高 + 行距），供 profile 反推 rootH */
export function keyboardBlockH(rows, rowGap) {
  if (!rows.length) return 0
  const h = rows.reduce((s, r) => s + r.h, 0)
  return h + rowGap * (rows.length - 1)
}

/**
 * 输入法根容器几何（所有屏幕形状共用）。
 *
 * 根高 = 完成栏 32 + 拼音行 28 + 键盘体 containerH（基线 305）= 365，
 * 根底 = **页面画布底**。2026-12-03 起（真机确认）：band 系画布高按 profile 的
 * `ime.canvasH`，值 = 各自屏高（520 / 490 / 480 / 514）——333 轮按模拟器里量到的
 * 466 锚定后键盘下方仍有 54/24/14/48px 黑边，页面根 `.page` 本身是满屏高，改为
 * 满屏底后真机显示正常。模拟器只绘制到 y466，band 系在模拟器上会看到键盘底部
 * 被裁，这是模拟器限制，**不是真机回归**。
 *
 * **模板只许绑 top，不许绑 bottom，组件 CSS 也不留 bottom:0**：Vela 里绝对定位节点的
 * `bottom` 压过 `top`，而根节点的包含块是页面（= 屏高），bottom=0 会把锚定权交给
 * 页面而不是这里的显式常量；这里仍返回 bottom 只作对账用（单测断言
 * 「top + rootH + bottom == 屏高」），不是给模板绑的。
 * 圆屏的 canvasH == 屏高，profile 的 top 由 `gen-watch-profile.mjs` 按
 * `canvasH − rootH` 生成（根底同样贴满屏底）。
 */
export function keyboardRootGeometry(ime, screen) {
  const cfg = ime || {}
  const scr = screen || {}
  const rootH = cfg.rootH != null ? cfg.rootH : (cfg.containerH || 305) + 60
  const canvasH = cfg.canvasH != null ? cfg.canvasH : (scr.h || 466)
  const top = cfg.top != null ? cfg.top : canvasH - rootH
  const bottom = Math.max(0, (scr.h || canvasH) - (top + rootH))
  return { canvasH, rootH, top, bottom }
}

/**
 * 非圆形状的安全令牌默认值：与现状字面量一一对应（卡片 206/186/330/426 = 屏宽−6、
 * 正文起点 92、快应用画布底 466），保证旧机型零像素回归。
 * 圆屏必须由 profile 显式声明 safe（校准产物），不给默认值 —— 默认值会掩盖未校准。
 */
export function defaultSafe(shape, screen) {
  assertShape(shape)
  if (shape === CIRCLE) throw new Error('圆屏的 layout.safe 必须显式校准，不提供默认值')
  const card = screen.w - SIDE_PAD * 2
  return {
    headerW: card,
    cardW: card,
    rowW: card,
    actionW: card,
    pagerW: card,
    contentTop: 92,
    contentBottom: 466,
    landscapeSafe: card
  }
}

/** 校验 profile 的 safe 块：整数、单调、圆屏必须落在屏内 */
export function validateSafe(shape, screen, safe) {
  const problems = []
  assertShape(shape)
  const keys = ['headerW', 'cardW', 'rowW', 'actionW', 'pagerW', 'contentTop', 'contentBottom', 'landscapeSafe']
  for (const k of keys) {
    const v = safe[k]
    if (typeof v !== 'number' || !isFinite(v) || Math.floor(v) !== v) problems.push(`safe.${k} 必须是整数，实际 ${JSON.stringify(v)}`)
  }
  if (problems.length) return problems
  if (safe.contentTop >= safe.contentBottom) problems.push('safe.contentTop 必须小于 contentBottom')
  if (safe.contentBottom > screen.h) problems.push(`safe.contentBottom ${safe.contentBottom} 超出屏高 ${screen.h}`)
  for (const k of ['headerW', 'cardW', 'rowW', 'actionW', 'pagerW']) {
    if (safe[k] > screen.w) problems.push(`safe.${k} ${safe[k]} 超出屏宽 ${screen.w}`)
  }
  if (shape === CIRCLE) {
    const vp = safeViewport(shape, screen, safe.contentTop, safe.contentBottom, { inset: 0 })
    for (const k of ['cardW', 'rowW', 'actionW', 'pagerW']) {
      if (safe[k] > vp.w) problems.push(`safe.${k} ${safe[k]} 超出圆屏正文竖带可用宽 ${vp.w}（未校准或越界）`)
    }
    const head = visibleWidthAtY(shape, screen, Math.min(screen.h / 2, safe.contentTop - 10))
    if (safe.headerW > head) problems.push(`safe.headerW ${safe.headerW} 超出页头行可视宽 ${head}`)
  }
  return problems
}
