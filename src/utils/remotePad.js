/**
 * BandBox 触屏器坐标映射与安全触控板几何计算（纯 JS，QuickJS 兼容，零依赖）。
 *
 * 与 Android 端 `RemoteCoordinateMapper.kt` 保持 1:1 公式与行为一致。
 *
 * 核心约定（docs/remote-controls-plan.md §1 & §6）：
 * - 手机上报当前显示宽高 (screenW, screenH) 与当前显示旋转 rot (0/1/2/3)。
 *   触控板默认直接按当前显示比例绘制，因此归一化坐标 (nx, ny) ∈ [0,1]² 始终处于
 *   「手机当前显示坐标系」——手机端严禁再按 rot 二次旋转！
 * - 换算公式：round(local / (boardSize - 1) * (targetSize - 1))，
 *   四舍五入使用 Math.floor(v + 0.5)（非负半值向正无穷，与 Kotlin 一致）。
 * - 严格拒收越界：面板外坐标一律返回 null，严禁强行夹紧/吸附到边缘。
 * - 横屏手动转 90°（boardRotateDeg = 90 顺时针）只改变手环板的摆放与上沿朝向，
 *   触点经精确逆变换回到当前显示坐标系，绝不双重旋转。
 * - 九宫格精点缩放（zone 0..8，按手环板视觉行优先编号）把选中的 1/3×1/3 子区域
 *   放大到整块触控板，第二次点击再映射回整块手机屏幕。
 */

export const SHAPES = {
  RECT: 'rect',
  CIRCLE: 'circle',
  CAPSULE: 'capsule'
}

export const TOP_DIRS = {
  TOP: 'top',
  RIGHT: 'right',
  BOTTOM: 'bottom',
  LEFT: 'left'
}

/** 与 android.view.Surface.ROTATION_* 一致。 */
export const ROTATION_0 = 0
export const ROTATION_90 = 1
export const ROTATION_180 = 2
export const ROTATION_270 = 3

export const BOARD_DEG_LIST = [0, 90, 180, 270]
export const GRID_DIV = 3
export const THIN_LANDSCAPE_HEIGHT_RATIO = 0.55
export const THIN_LANDSCAPE_GAIN_RATIO = 1.15
export const DEFAULT_MAX_PATH_POINTS = 16

function isFin(v) {
  return typeof v === 'number' && Number.isFinite(v)
}

function roundHalfUp(v) {
  return Math.floor(v + 0.5)
}

export function roundNorm(v) {
  return Math.round(v * 100000) / 100000
}

/** 归一化触控板手动旋转角度到 0 / 90 / 180 / 270。 */
export function normalizeBoardDeg(deg) {
  if (!isFin(deg)) return 0
  const m = ((Math.round(deg) % 360) + 360) % 360
  if (m === 90 || m === 180 || m === 270) return m
  return 0
}

/** 触控板旋转后，手机当前显示「顶部边缘」在手环板上的朝向。 */
export function topDirection(boardRotateDeg) {
  const d = normalizeBoardDeg(boardRotateDeg)
  if (d === 90) return TOP_DIRS.RIGHT
  if (d === 180) return TOP_DIRS.BOTTOM
  if (d === 270) return TOP_DIRS.LEFT
  return TOP_DIRS.TOP
}

/**
 * 计算异形屏安全内接框（rect / circle / capsule）。
 * opts:
 * - rect:    { padX?, padY? }
 * - circle:  { topY?, bottomY?, inset? }（给 topY/bottomY 时按弦宽保证四角均在圆内；否则取最大内接正方形）
 * - capsule: { edgeInsetX?, capInsetTop?, capInsetBottom? }（避开帽区与系统侧滑边缘）
 */
export function computeSafeBox(shape, containerW, containerH, opts) {
  if (!isFin(containerW) || !isFin(containerH) || containerW < 2 || containerH < 2) return null
  const o = opts && typeof opts === 'object' ? opts : {}
  let left = 0
  let top = 0
  let width = 0
  let height = 0

  if (shape === SHAPES.CIRCLE) {
    const inset = isFin(o.inset) && o.inset > 0 ? o.inset : 0
    const cx = containerW / 2
    const cy = containerH / 2
    const r = Math.min(containerW, containerH) / 2 - inset
    if (r < 1) return null
    if (isFin(o.topY) || isFin(o.bottomY)) {
      const t = isFin(o.topY) ? o.topY : 0
      const b = isFin(o.bottomY) ? o.bottomY : containerH
      const dy = Math.max(Math.abs(t - cy), Math.abs(b - cy))
      if (dy >= r || b <= t) return null
      const halfW = Math.floor(Math.sqrt(r * r - dy * dy))
      left = Math.floor(cx - halfW)
      width = halfW * 2
      top = Math.ceil(t)
      height = Math.floor(b) - top
    } else {
      const side = Math.floor(r * Math.SQRT2)
      left = Math.floor(cx - side / 2)
      top = Math.floor(cy - side / 2)
      width = side
      height = side
    }
  } else if (shape === SHAPES.CAPSULE) {
    const edgeX = isFin(o.edgeInsetX) && o.edgeInsetX >= 0 ? o.edgeInsetX : 0
    const capT = isFin(o.capInsetTop) && o.capInsetTop >= 0 ? o.capInsetTop : 0
    const capB = isFin(o.capInsetBottom) && o.capInsetBottom >= 0 ? o.capInsetBottom : 0
    left = Math.round(edgeX)
    top = Math.round(capT)
    width = Math.floor(containerW - edgeX * 2)
    height = Math.floor(containerH - capT - capB)
  } else {
    const padX = isFin(o.padX) && o.padX >= 0 ? o.padX : 0
    const padY = isFin(o.padY) && o.padY >= 0 ? o.padY : 0
    left = Math.round(padX)
    top = Math.round(padY)
    width = Math.floor(containerW - padX * 2)
    height = Math.floor(containerH - padY * 2)
  }

  if (width < 2 || height < 2) return null
  return { left: left, top: top, width: width, height: height }
}

/**
 * 在安全框内按手机当前显示宽高比居中拟合最大整数触控板。
 * boardRotateDeg 为 90 或 270 时交换板的宽高比。
 */
export function computeBoardRect(safeBox, screenW, screenH, boardRotateDeg) {
  if (!safeBox || !isFin(safeBox.left) || !isFin(safeBox.top) ||
      !isFin(safeBox.width) || !isFin(safeBox.height) ||
      safeBox.width < 2 || safeBox.height < 2) {
    return null
  }
  if (!isFin(screenW) || !isFin(screenH) || screenW < 2 || screenH < 2) return null

  const deg = normalizeBoardDeg(boardRotateDeg)
  const swap = deg === 90 || deg === 270
  const effW = swap ? screenH : screenW
  const effH = swap ? screenW : screenH
  const scale = Math.min(safeBox.width / effW, safeBox.height / effH)
  const width = Math.floor(effW * scale)
  const height = Math.floor(effH * scale)
  if (width < 2 || height < 2) return null
  const left = Math.floor(safeBox.left + Math.floor((safeBox.width - width) / 2))
  const top = Math.floor(safeBox.top + Math.floor((safeBox.height - height) / 2))
  return {
    left: left,
    top: top,
    width: width,
    height: height,
    screenW: screenW,
    screenH: screenH,
    boardRotateDeg: deg,
    topDir: topDirection(deg)
  }
}

/** 判断横屏板是否过薄、建议提示手动旋转 90°。 */
export function shouldSuggestRotate(safeBox, screenW, screenH) {
  if (!isFin(screenW) || !isFin(screenH) || screenW <= screenH) return false
  const normal = computeBoardRect(safeBox, screenW, screenH, 0)
  const rotated = computeBoardRect(safeBox, screenW, screenH, 90)
  if (!normal || !rotated) return false
  const normalArea = normal.width * normal.height
  const rotArea = rotated.width * rotated.height
  return normal.height < safeBox.height * THIN_LANDSCAPE_HEIGHT_RATIO &&
    rotArea > normalArea * THIN_LANDSCAPE_GAIN_RATIO
}

/** 手机当前显示归一化坐标 (u,v) → 旋转后触控板归一化坐标 (bu,bv)。越界返回 null。 */
export function forwardBoardNorm(u, v, boardRotateDeg) {
  if (!isFin(u) || !isFin(v) || u < 0 || u > 1 || v < 0 || v > 1) return null
  const d = normalizeBoardDeg(boardRotateDeg)
  if (d === 90) return { bu: 1 - v, bv: u }
  if (d === 180) return { bu: 1 - u, bv: 1 - v }
  if (d === 270) return { bu: v, bv: 1 - u }
  return { bu: u, bv: v }
}

/** 旋转后触控板归一化坐标 (bu,bv) → 手机当前显示归一化坐标 (x,y)（精确逆变换）。越界返回 null。 */
export function inverseBoardNorm(bu, bv, boardRotateDeg) {
  if (!isFin(bu) || !isFin(bv) || bu < 0 || bu > 1 || bv < 0 || bv > 1) return null
  const d = normalizeBoardDeg(boardRotateDeg)
  if (d === 90) return { x: bv, y: 1 - bu }
  if (d === 180) return { x: 1 - bu, y: 1 - bv }
  if (d === 270) return { x: 1 - bv, y: bu }
  return { x: bu, y: bv }
}

/** 整屏归一化子区域。 */
export function fullNormRect() {
  return { x0: 0, y0: 0, x1: 1, y1: 1 }
}

function isValidSubRect(r) {
  if (!r || typeof r !== 'object') return false
  if (!isFin(r.x0) || !isFin(r.y0) || !isFin(r.x1) || !isFin(r.y1)) return false
  return r.x0 >= 0 && r.y0 >= 0 && r.x1 <= 1 && r.y1 <= 1 && r.x1 > r.x0 && r.y1 > r.y0
}

/**
 * 九宫格分区 (0..8，按手环板视觉行优先) → 手机当前显示归一化子区域 {x0,y0,x1,y1}。
 * 非法分区返回 null。
 */
export function zoneNormRect(zone, boardRotateDeg) {
  if (typeof zone !== 'number' || !Number.isInteger(zone) || zone < 0 || zone >= GRID_DIV * GRID_DIV) {
    return null
  }
  const col = zone % GRID_DIV
  const row = Math.floor(zone / GRID_DIV)
  const bu0 = col / GRID_DIV
  const bv0 = row / GRID_DIV
  const bu1 = (col + 1) / GRID_DIV
  const bv1 = (row + 1) / GRID_DIV
  const a = inverseBoardNorm(bu0, bv0, boardRotateDeg)
  const b = inverseBoardNorm(bu1, bv1, boardRotateDeg)
  if (!a || !b) return null
  return {
    x0: Math.min(a.x, b.x),
    y0: Math.min(a.y, b.y),
    x1: Math.max(a.x, b.x),
    y1: Math.max(a.y, b.y)
  }
}

/** 点是否在触控板有效下标范围内 [0, size-1]。 */
export function isInsideBoard(touchX, touchY, board) {
  if (!board || !isFin(touchX) || !isFin(touchY)) return false
  if (!isFin(board.left) || !isFin(board.top) || !isFin(board.width) || !isFin(board.height)) return false
  if (board.width < 2 || board.height < 2) return false
  const lx = touchX - board.left
  const ly = touchY - board.top
  return lx >= 0 && lx <= board.width - 1 && ly >= 0 && ly <= board.height - 1
}

/**
 * 触摸点对应的九宫格分区编号 (0..8)。越界返回 -1。
 */
export function zoneAtPoint(touchX, touchY, board) {
  if (!isInsideBoard(touchX, touchY, board)) return -1
  const maxX = board.width - 1
  const maxY = board.height - 1
  const lx = touchX - board.left
  const ly = touchY - board.top
  const col = lx === maxX ? GRID_DIV - 1 : Math.floor((lx / maxX) * GRID_DIV)
  const row = ly === maxY ? GRID_DIV - 1 : Math.floor((ly / maxY) * GRID_DIV)
  return row * GRID_DIV + col
}

/**
 * 手环触摸点 → 手机当前显示归一化坐标 {x,y} ∈ [0,1]²。
 * 越界一律返回 null（严禁吸附到边缘）。支持 90° 板逆变换与九宫格精点子区域。
 */
export function mapLocalToNorm(touchX, touchY, board, subRect) {
  if (!isInsideBoard(touchX, touchY, board)) return null
  const sr = subRect == null ? null : subRect
  if (sr !== null && !isValidSubRect(sr)) return null
  const maxX = board.width - 1
  const maxY = board.height - 1
  const bu = (touchX - board.left) / maxX
  const bv = (touchY - board.top) / maxY
  const unrot = inverseBoardNorm(bu, bv, board.boardRotateDeg)
  if (!unrot) return null
  if (sr === null) return unrot
  return {
    x: sr.x0 + unrot.x * (sr.x1 - sr.x0),
    y: sr.y0 + unrot.y * (sr.y1 - sr.y0)
  }
}

/**
 * 归一化坐标 (nx, ny) ∈ [0,1]² → 手机目标区域像素坐标 {x,y} ∈ [0..targetMax]。
 * 越界返回 null，严禁吸附。
 */
export function mapNormToTarget(nx, ny, targetW, targetH) {
  if (!isFin(nx) || !isFin(ny) || nx < 0 || nx > 1 || ny < 0 || ny > 1) return null
  if (!isFin(targetW) || !isFin(targetH) || targetW < 2 || targetH < 2) return null
  return {
    x: roundHalfUp(nx * (targetW - 1)),
    y: roundHalfUp(ny * (targetH - 1))
  }
}

/** §6 精确比例公式：round(local / (boardSize - 1) * (targetSize - 1))。越界返回 null。 */
export function mapDisplayRatio(localX, localY, boardW, boardH, targetW, targetH) {
  if (!isFin(localX) || !isFin(localY)) return null
  if (!isFin(boardW) || !isFin(boardH) || boardW < 2 || boardH < 2) return null
  if (!isFin(targetW) || !isFin(targetH) || targetW < 2 || targetH < 2) return null
  const maxBX = boardW - 1
  const maxBY = boardH - 1
  if (localX < 0 || localX > maxBX || localY < 0 || localY > maxBY) return null
  return {
    x: roundHalfUp((localX / maxBX) * (targetW - 1)),
    y: roundHalfUp((localY / maxBY) * (targetH - 1))
  }
}

/**
 * 手环触摸点 → 手机目标像素坐标 {x,y}。越界返回 null。
 * 未旋转且未缩放时直接走整数比值公式，避免中间浮点舍入。
 */
export function mapLocalToTarget(touchX, touchY, board, targetW, targetH, subRect) {
  if (!isInsideBoard(touchX, touchY, board)) return null
  const deg = normalizeBoardDeg(board.boardRotateDeg)
  if (subRect == null && deg === 0) {
    return mapDisplayRatio(
      touchX - board.left,
      touchY - board.top,
      board.width,
      board.height,
      targetW,
      targetH
    )
  }
  const norm = mapLocalToNorm(touchX, touchY, board, subRect)
  if (!norm) return null
  return mapNormToTarget(norm.x, norm.y, targetW, targetH)
}

/** 手机像素坐标 → 手环板内落点坐标 {x,y}（用于标定/回显）。越界或不在放大子区内返回 null。 */
export function mapTargetToLocal(phoneX, phoneY, board, targetW, targetH, subRect) {
  if (!board || !isFin(phoneX) || !isFin(phoneY)) return null
  if (!isFin(targetW) || !isFin(targetH) || targetW < 2 || targetH < 2) return null
  if (board.width < 2 || board.height < 2) return null
  if (phoneX < 0 || phoneX > targetW - 1 || phoneY < 0 || phoneY > targetH - 1) return null
  const nx = phoneX / (targetW - 1)
  const ny = phoneY / (targetH - 1)
  let cx = nx
  let cy = ny
  if (subRect != null) {
    if (!isValidSubRect(subRect)) return null
    if (nx < subRect.x0 || nx > subRect.x1 || ny < subRect.y0 || ny > subRect.y1) return null
    cx = (nx - subRect.x0) / (subRect.x1 - subRect.x0)
    cy = (ny - subRect.y0) / (subRect.y1 - subRect.y0)
  }
  const fwd = forwardBoardNorm(cx, cy, board.boardRotateDeg)
  if (!fwd) return null
  return {
    x: board.left + fwd.bu * (board.width - 1),
    y: board.top + fwd.bv * (board.height - 1)
  }
}

/**
 * 自然竖屏归一化坐标 → 当前显示旋转方向归一化坐标（对齐 GestureEngine.rotateToDisplay）。
 * 注意：touch 协议帧的 x/y 已经是当前显示坐标，手机端不得对 touch 帧再次调用此函数。
 */
export function rotateNaturalToDisplay(nx, ny, rotation) {
  if (!isFin(nx) || !isFin(ny) || nx < 0 || nx > 1 || ny < 0 || ny > 1) return null
  if (rotation === ROTATION_90) return { x: 1 - ny, y: nx }
  if (rotation === ROTATION_180) return { x: 1 - nx, y: 1 - ny }
  if (rotation === ROTATION_270) return { x: ny, y: 1 - nx }
  return { x: nx, y: ny }
}

/** 当前显示旋转方向归一化坐标 → 自然竖屏归一化坐标（逆变换）。 */
export function unrotateDisplayToNatural(dx, dy, rotation) {
  if (!isFin(dx) || !isFin(dy) || dx < 0 || dx > 1 || dy < 0 || dy > 1) return null
  if (rotation === ROTATION_90) return { x: dy, y: 1 - dx }
  if (rotation === ROTATION_180) return { x: 1 - dx, y: 1 - dy }
  if (rotation === ROTATION_270) return { x: 1 - dy, y: dx }
  return { x: dx, y: dy }
}

/**
 * 将拖动/滑动采集到的轨迹抽稀为最多 maxPoints 个紧凑 [x, y] 点，
 * 始终保留首尾点（抬手后一次性发送，不逐帧流式发送）。
 */
export function samplePath(points, maxPoints) {
  if (!Array.isArray(points) || points.length < 2) return null
  const limit = typeof maxPoints === 'number' && Number.isInteger(maxPoints) && maxPoints >= 2
    ? maxPoints
    : DEFAULT_MAX_PATH_POINTS
  const clean = []
  for (let i = 0; i < points.length; i++) {
    const p = points[i]
    let x = null
    let y = null
    if (Array.isArray(p) && p.length === 2) {
      x = p[0]
      y = p[1]
    } else if (p && typeof p === 'object') {
      x = p.x
      y = p.y
    }
    if (!isFin(x) || !isFin(y) || x < 0 || x > 1 || y < 0 || y > 1) return null
    clean.push([roundNorm(x), roundNorm(y)])
  }
  if (clean.length <= limit) return clean
  const out = []
  const last = clean.length - 1
  for (let i = 0; i < limit; i++) {
    const idx = i === limit - 1 ? last : Math.round((i / (limit - 1)) * last)
    out.push(clean[idx])
  }
  return out
}

/** 九宫格 1/3 与 2/3 分割线坐标（相对于触控板左上角）。 */
export function gridLines(board) {
  if (!board || !isFin(board.width) || !isFin(board.height) || board.width < 2 || board.height < 2) {
    return null
  }
  return {
    v1: Math.round(board.width / 3),
    v2: Math.round((board.width * 2) / 3),
    h1: Math.round(board.height / 3),
    h2: Math.round((board.height * 2) / 3)
  }
}

export default {
  SHAPES,
  TOP_DIRS,
  ROTATION_0,
  ROTATION_90,
  ROTATION_180,
  ROTATION_270,
  BOARD_DEG_LIST,
  GRID_DIV,
  THIN_LANDSCAPE_HEIGHT_RATIO,
  THIN_LANDSCAPE_GAIN_RATIO,
  DEFAULT_MAX_PATH_POINTS,
  roundNorm,
  normalizeBoardDeg,
  topDirection,
  computeSafeBox,
  computeBoardRect,
  shouldSuggestRotate,
  forwardBoardNorm,
  inverseBoardNorm,
  fullNormRect,
  zoneNormRect,
  isInsideBoard,
  zoneAtPoint,
  mapLocalToNorm,
  mapNormToTarget,
  mapDisplayRatio,
  mapLocalToTarget,
  mapTargetToLocal,
  rotateNaturalToDisplay,
  unrotateDisplayToNatural,
  samplePath,
  gridLines
}
