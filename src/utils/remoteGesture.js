/**
 * BandBox 触控板手势原样识别器（纯 JS，QuickJS 兼容，零 @system.* 依赖）。
 *
 * 将整块手环屏幕上的原始触摸事件直接识别为手机端 `touch` 协议操作：
 *   - 短按抬起（等待窗口内无第二次点击） → `tap`（保留实际按住时长 dur）
 *   - 同区域连按两次短按                   → `double_tap`（不误发第一次单击）
 *   - 按住静止 ≥ longPressMs 后抬起        → `long_press`（保留实际停留时长 hold）
 *   - 按下后直接滑动抬起                   → `swipe`（保留抽稀折线轨迹与滑动耗时）
 *   - 按住静止 ≥ longPressMs 后拖动抬起    → `drag`（保留起手停留 hold 与移动耗时 dur）
 *   - 双指捏合 / 张开                      → `pinch_in` / `pinch_out`（保留中心与缩放比例）
 *
 * 边界原则：
 *   - 快速连点两个不同位置，或点后紧接滑动/长按，会先立即 flush 前一次单击，零丢操作。
 *   - 严格拒收越界坐标（< 0 或 >= surfaceSize），绝不吸附到边缘；合法浮点边缘
 *     [0, surfaceSize) 安全映射到 [0, surfaceSize - 1] 下标空间。
 *   - 保持 QuickJS 兼容，仅使用 ES 基础循环与下标查找，无 Node/浏览器全局依赖。
 */
import remotePad from './remotePad.js'
import remoteProtocol from './remoteProtocol.js'

export const MOVE_SLOP_PX = 12
export const DOUBLE_TAP_GAP_MS = 260
export const DOUBLE_TAP_SLOP_PX = 28
export const LONG_PRESS_MS = 450

export const MIN_TAP_DUR_MS = 30
export const MAX_TAP_DUR_MS = 300
export const MIN_LONG_PRESS_MS = 450
export const MAX_LONG_PRESS_MS = 5000
export const MIN_SWIPE_DUR_MS = 80
export const MAX_SWIPE_DUR_MS = 3000
export const MIN_DRAG_HOLD_MS = 150
export const MAX_DRAG_HOLD_MS = 2000

export const MIN_PINCH_DELTA_PX = 14
export const MIN_PINCH_RATIO = 1.12
export const MIN_PINCH_SCALE = 1.1
export const MAX_PINCH_SCALE = 3.0
export const MIN_PINCH_DUR_MS = 120
export const MAX_PINCH_DUR_MS = 1500

export const MIN_SWIPE_NORM_DELTA = 0.01
export const PATH_MIN_STEP_PX = 3
export const MAX_RAW_PATH_POINTS = 64

function isFin(v) {
  return typeof v === 'number' && Number.isFinite(v)
}

function clamp(v, lo, hi) {
  if (v < lo) return lo
  if (v > hi) return hi
  return v
}

function dist2(ax, ay, bx, by) {
  const dx = bx - ax
  const dy = by - ay
  return Math.sqrt(dx * dx + dy * dy)
}

function readOneTouch(raw, fallbackId) {
  if (!raw || typeof raw !== 'object') return null
  const x = isFin(raw.clientX) ? raw.clientX : raw.pageX
  const y = isFin(raw.clientY) ? raw.clientY : raw.pageY
  if (!isFin(x) || !isFin(y)) return null
  const id = isFin(raw.identifier) ? raw.identifier : fallbackId
  return { id: id, x: x, y: y }
}

function normalizeTouchList(list) {
  const out = []
  if (!list || typeof list.length !== 'number') return out
  for (let i = 0; i < list.length; i++) {
    const pt = readOneTouch(list[i], i)
    if (pt) out.push(pt)
  }
  return out
}

/**
 * 读取 TouchEvent 中全部当前在屏触点（touches）与变化触点（changedTouches）。
 * 优先使用 clientX/clientY，避免 Vela pageX/pageY 叠加祖先偏移。
 */
export function extractTouches(e) {
  if (!e || typeof e !== 'object') return { touches: [], changed: [] }
  return {
    touches: normalizeTouchList(e.touches),
    changed: normalizeTouchList(e.changedTouches)
  }
}

function findTouchById(list, id) {
  if (!list || list.length === 0) return null
  for (let i = 0; i < list.length; i++) {
    if (list[i].id === id) return list[i]
  }
  return list[0]
}

/**
 * 整块手环屏幕坐标 → 手机当前显示归一化坐标 { x, y } ∈ [0, 1]²。
 * 严格拒收真正越界（< 0 或 >= surfaceW/surfaceH）；对合法浮点像素边缘
 * （如 212 宽屏的 211.7）安全收敛到 surfaceSize - 1 下标后复用 remotePad 逆变换。
 */
export function mapSurfacePointToNorm(x, y, surfaceW, surfaceH, boardRotateDeg) {
  if (!isFin(x) || !isFin(y) || !isFin(surfaceW) || !isFin(surfaceH)) return null
  if (surfaceW < 2 || surfaceH < 2) return null
  if (x < 0 || y < 0 || x >= surfaceW || y >= surfaceH) return null
  const maxX = surfaceW - 1
  const maxY = surfaceH - 1
  const sx = x > maxX ? maxX : x
  const sy = y > maxY ? maxY : y
  const board = {
    left: 0,
    top: 0,
    width: surfaceW,
    height: surfaceH,
    boardRotateDeg: remotePad.normalizeBoardDeg(boardRotateDeg)
  }
  return remotePad.mapLocalToNorm(sx, sy, board, null)
}

function sameMeta(a, b) {
  if (a === b) return true
  if (!a || !b) return false
  return a.lv === b.lv && a.rot === b.rot
}

function pickOptNum(o, key, fallback) {
  return o && isFin(o[key]) && o[key] >= 0 ? o[key] : fallback
}

function pickOptPosInt(o, key, fallback) {
  return o && isFin(o[key]) && o[key] >= 1 ? Math.floor(o[key]) : fallback
}

export function createRemoteGestureRecognizer(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const nowFn = typeof o.now === 'function' ? o.now : Date.now
  const setTimer = typeof o.setTimeout === 'function' ? o.setTimeout : setTimeout
  const clearTimer = typeof o.clearTimeout === 'function' ? o.clearTimeout : clearTimeout
  const onGesture = typeof o.onGesture === 'function' ? o.onGesture : null
  const onHoldStart = typeof o.onHoldStart === 'function' ? o.onHoldStart : null
  const onCancel = typeof o.onCancel === 'function' ? o.onCancel : null

  const moveSlopPx = pickOptNum(o, 'moveSlopPx', MOVE_SLOP_PX)
  const doubleTapGapMs = pickOptNum(o, 'doubleTapGapMs', DOUBLE_TAP_GAP_MS)
  const doubleTapSlopPx = pickOptNum(o, 'doubleTapSlopPx', DOUBLE_TAP_SLOP_PX)
  const longPressMs = pickOptPosInt(o, 'longPressMs', LONG_PRESS_MS)
  const minTapDurMs = pickOptPosInt(o, 'minTapDurMs', MIN_TAP_DUR_MS)
  const maxTapDurMs = pickOptPosInt(o, 'maxTapDurMs', MAX_TAP_DUR_MS)
  const minLongPressMs = pickOptPosInt(o, 'minLongPressMs', MIN_LONG_PRESS_MS)
  const maxLongPressMs = pickOptPosInt(o, 'maxLongPressMs', MAX_LONG_PRESS_MS)
  const minSwipeDurMs = pickOptPosInt(o, 'minSwipeDurMs', MIN_SWIPE_DUR_MS)
  const maxSwipeDurMs = pickOptPosInt(o, 'maxSwipeDurMs', MAX_SWIPE_DUR_MS)
  const minDragHoldMs = pickOptPosInt(o, 'minDragHoldMs', MIN_DRAG_HOLD_MS)
  const maxDragHoldMs = pickOptPosInt(o, 'maxDragHoldMs', MAX_DRAG_HOLD_MS)
  const minPinchDeltaPx = pickOptNum(o, 'minPinchDeltaPx', MIN_PINCH_DELTA_PX)
  const minPinchRatio = o && isFin(o.minPinchRatio) && o.minPinchRatio > 1 ? o.minPinchRatio : MIN_PINCH_RATIO
  const maxPinchScale = o && isFin(o.maxPinchScale) && o.maxPinchScale > MIN_PINCH_SCALE ? o.maxPinchScale : MAX_PINCH_SCALE
  const minPinchDurMs = pickOptPosInt(o, 'minPinchDurMs', MIN_PINCH_DUR_MS)
  const maxPinchDurMs = pickOptPosInt(o, 'maxPinchDurMs', MAX_PINCH_DUR_MS)
  const minSwipeNormDelta = o && isFin(o.minSwipeNormDelta) && o.minSwipeNormDelta > 0
    ? o.minSwipeNormDelta : MIN_SWIPE_NORM_DELTA
  const pathMinStepPx = pickOptNum(o, 'pathMinStepPx', PATH_MIN_STEP_PX)
  const maxRawPathPoints = Math.max(2, pickOptPosInt(o, 'maxRawPathPoints', MAX_RAW_PATH_POINTS))
  const maxPathPoints = Math.max(2, pickOptPosInt(o, 'maxPathPoints', remoteProtocol.MAX_PATH_POINTS))

  let phase = 'idle' // 'idle' | 'single' | 'wait_double' | 'pinch' | 'pinch_done'
  let single = null
  let pendingTap = null
  let firstTap = null
  let pinchState = null
  let lastCtx = null
  let longTimer = null
  let doubleTimer = null

  function clearLongTimer() {
    if (longTimer != null) {
      clearTimer(longTimer)
      longTimer = null
    }
  }

  function clearDoubleTimer() {
    if (doubleTimer != null) {
      clearTimer(doubleTimer)
      doubleTimer = null
    }
  }

  function emitGesture(g) {
    if (onGesture) onGesture(g)
  }

  function flushTapRecord(rec) {
    if (!rec) return
    emitGesture({
      op: 'tap',
      x: rec.nx,
      y: rec.ny,
      dur: rec.dur,
      meta: rec.meta
    })
  }

  function flushPendingTap() {
    const rec = pendingTap
    pendingTap = null
    clearDoubleTimer()
    if (phase === 'wait_double') phase = 'idle'
    if (rec) flushTapRecord(rec)
  }

  function flushFirstTap() {
    const rec = firstTap
    firstTap = null
    if (rec) flushTapRecord(rec)
  }

  function beginPinch(t0, t1, ctx, now) {
    const cx = (t0.x + t1.x) / 2
    const cy = (t0.y + t1.y) / 2
    const centerNorm = mapSurfacePointToNorm(cx, cy, ctx.width, ctx.height, ctx.rotateDeg)
    if (!centerNorm) return false
    const d = dist2(t0.x, t0.y, t1.x, t1.y)
    clearLongTimer()
    single = null
    phase = 'pinch'
    pinchState = {
      ctx: ctx,
      center: { x: cx, y: cy },
      centerNorm: centerNorm,
      d0: d,
      d1: d,
      startAt: now
    }
    return true
  }

  function settlePinch(now) {
    const ps = pinchState
    pinchState = null
    if (!ps || ps.d0 < 1) return null
    const delta = ps.d1 - ps.d0
    if (Math.abs(delta) < minPinchDeltaPx) return null
    const ratio = delta > 0 ? (ps.d1 / ps.d0) : (ps.d0 / ps.d1)
    if (ratio < minPinchRatio) return null
    const gesture = {
      op: delta > 0 ? 'pinch_out' : 'pinch_in',
      x: ps.centerNorm.x,
      y: ps.centerNorm.y,
      scale: clamp(Math.round(ratio * 100) / 100, MIN_PINCH_SCALE, maxPinchScale),
      dur: clamp(Math.round(now - ps.startAt), minPinchDurMs, maxPinchDurMs),
      meta: ps.ctx.meta
    }
    emitGesture(gesture)
    return gesture
  }

  function armLongPressTimer(cur) {
    clearLongTimer()
    longTimer = setTimer(() => {
      longTimer = null
      if (phase !== 'single' || single !== cur || cur.moved || cur.oob) return
      cur.holdFired = true
      if (firstTap) flushFirstTap()
      if (onHoldStart) {
        onHoldStart({
          x: cur.startPt.x,
          y: cur.startPt.y,
          nx: cur.startNorm.x,
          ny: cur.startNorm.y,
          meta: cur.ctx.meta
        })
      }
    }, longPressMs)
  }

  function appendPathPoint(cur, pt, norm) {
    const span = Math.max(
      Math.abs(norm.x - cur.startNorm.x),
      Math.abs(norm.y - cur.startNorm.y)
    )
    if (span > cur.maxNormSpan) cur.maxNormSpan = span
    const stepDist = dist2(pt.x, pt.y, cur.lastRecordedPt.x, cur.lastRecordedPt.y)
    if (stepDist >= pathMinStepPx && cur.rawPath.length < maxRawPathPoints) {
      cur.rawPath.push([norm.x, norm.y])
      cur.lastRecordedPt = pt
    }
  }

  function finalizePath(cur, endNorm) {
    const last = cur.rawPath[cur.rawPath.length - 1]
    if (!last || last[0] !== endNorm.x || last[1] !== endNorm.y) {
      if (cur.rawPath.length < maxRawPathPoints) {
        cur.rawPath.push([endNorm.x, endNorm.y])
      } else {
        cur.rawPath[cur.rawPath.length - 1] = [endNorm.x, endNorm.y]
      }
    }
    const span = Math.max(
      Math.abs(endNorm.x - cur.startNorm.x),
      Math.abs(endNorm.y - cur.startNorm.y)
    )
    if (span > cur.maxNormSpan) cur.maxNormSpan = span
    return remotePad.samplePath(cur.rawPath, maxPathPoints)
  }

  function settleSingleMoved(cur, endNorm, now) {
    const sampled = finalizePath(cur, endNorm)
    if (!sampled || sampled.length < 2 || cur.maxNormSpan < minSwipeNormDelta) {
      return null
    }
    if (cur.holdFired) {
      return {
        op: 'drag',
        x: sampled[0][0],
        y: sampled[0][1],
        path: sampled,
        hold: clamp(Math.round(cur.dragHoldMs), minDragHoldMs, maxDragHoldMs),
        dur: clamp(Math.round(now - cur.moveStartAt), minSwipeDurMs, maxSwipeDurMs),
        meta: cur.ctx.meta
      }
    }
    return {
      op: 'swipe',
      x: sampled[0][0],
      y: sampled[0][1],
      path: sampled,
      dur: clamp(Math.round(now - cur.startAt), minSwipeDurMs, maxSwipeDurMs),
      meta: cur.ctx.meta
    }
  }

  function start(e, ctx) {
    if (!ctx || !isFin(ctx.width) || !isFin(ctx.height)) return null
    const now = nowFn()
    const info = extractTouches(e)
    const activeList = info.touches.length > 0 ? info.touches : info.changed
    if (activeList.length === 0) return null
    lastCtx = ctx

    // 多指同时落下 → 双指缩放
    if (activeList.length >= 2) {
      if (phase === 'wait_double') flushPendingTap()
      if (phase === 'pinch' || phase === 'pinch_done') return { phase: phase }
      if (phase === 'single') {
        if (single && !single.moved && !single.holdFired) {
          if (firstTap) flushFirstTap()
        } else {
          // 已经在单指滑动/长按中，不强切成双指
          return { phase: phase }
        }
      }
      const ok = beginPinch(activeList[0], activeList[1], ctx, now)
      if (!ok) {
        clearLongTimer()
        single = null
        phase = 'idle'
        return { phase: 'idle', cancelled: 'out-of-bounds' }
      }
      return { phase: 'pinch', center: pinchState.center }
    }

    if (phase === 'pinch' || phase === 'pinch_done') return { phase: phase }

    const pt = activeList[0]
    const norm = mapSurfacePointToNorm(pt.x, pt.y, ctx.width, ctx.height, ctx.rotateDeg)
    if (!norm) {
      if (phase === 'wait_double') flushPendingTap()
      return { phase: 'idle', cancelled: 'out-of-bounds' }
    }

    if (phase === 'wait_double' && pendingTap) {
      const gap = now - pendingTap.endAt
      const d = dist2(pt.x, pt.y, pendingTap.x, pendingTap.y)
      clearDoubleTimer()
      if (gap >= 0 && gap <= doubleTapGapMs && d <= doubleTapSlopPx && sameMeta(pendingTap.meta, ctx.meta)) {
        firstTap = pendingTap
        pendingTap = null
      } else {
        flushPendingTap()
      }
    }

    const cur = {
      pointerId: pt.id,
      ctx: ctx,
      startPt: pt,
      lastPt: pt,
      lastRecordedPt: pt,
      startNorm: norm,
      startAt: now,
      moveStartAt: now,
      dragHoldMs: 0,
      moved: false,
      holdFired: false,
      oob: false,
      rawPath: [[norm.x, norm.y]],
      maxNormSpan: 0
    }
    single = cur
    phase = 'single'
    armLongPressTimer(cur)
    return { phase: 'single', pt: pt, norm: norm, holdFired: false, moved: false }
  }

  function move(e) {
    const now = nowFn()
    const info = extractTouches(e)

    if (phase === 'pinch' && pinchState) {
      if (info.touches.length >= 2) {
        const d = dist2(info.touches[0].x, info.touches[0].y, info.touches[1].x, info.touches[1].y)
        if (pinchState.d0 < 1 && d >= 1) pinchState.d0 = d
        pinchState.d1 = d
      }
      return { phase: 'pinch', center: pinchState.center }
    }

    if (phase !== 'single' || !single) return null

    // 单指刚落下不久补了第二指 → 转为双指缩放
    if (info.touches.length >= 2 && !single.moved && !single.holdFired) {
      if (firstTap) flushFirstTap()
      const ctx = lastCtx || single.ctx
      const ok = beginPinch(info.touches[0], info.touches[1], ctx, now)
      if (!ok) {
        clearLongTimer()
        single = null
        phase = 'idle'
        return { phase: 'idle', cancelled: 'out-of-bounds' }
      }
      return { phase: 'pinch', center: pinchState.center }
    }

    const cur = single
    const pt = findTouchById(info.touches.length > 0 ? info.touches : info.changed, cur.pointerId)
    if (!pt) return null
    cur.lastPt = pt

    const norm = mapSurfacePointToNorm(pt.x, pt.y, cur.ctx.width, cur.ctx.height, cur.ctx.rotateDeg)
    if (!norm) {
      cur.oob = true
      clearLongTimer()
      if (firstTap) flushFirstTap()
      return { phase: 'single', oob: true }
    }

    const d = dist2(pt.x, pt.y, cur.startPt.x, cur.startPt.y)
    if (!cur.moved && d >= moveSlopPx) {
      cur.moved = true
      clearLongTimer()
      if (firstTap) flushFirstTap()
      cur.moveStartAt = now
      if (cur.holdFired) cur.dragHoldMs = now - cur.startAt
    }

    if (cur.moved) {
      appendPathPoint(cur, pt, norm)
    }
    return {
      phase: 'single',
      pt: pt,
      norm: norm,
      moved: cur.moved,
      holdFired: cur.holdFired,
      oob: cur.oob
    }
  }

  function end(e) {
    const now = nowFn()
    const info = extractTouches(e)
    const remaining = info.touches.length

    if (phase === 'pinch_done') {
      if (remaining === 0) phase = 'idle'
      return { phase: phase }
    }

    if (phase === 'pinch') {
      if (remaining < 2) {
        const gesture = settlePinch(now)
        phase = remaining > 0 ? 'pinch_done' : 'idle'
        return { phase: phase, gesture: gesture }
      }
      return { phase: 'pinch' }
    }

    if (phase !== 'single' || !single) return null

    const cur = single
    single = null
    clearLongTimer()

    if (cur.oob) {
      phase = 'idle'
      if (onCancel) onCancel('out-of-bounds')
      return { phase: 'idle', cancelled: 'out-of-bounds' }
    }

    const pt = findTouchById(info.changed, cur.pointerId) || cur.lastPt || cur.startPt
    const endNorm = mapSurfacePointToNorm(pt.x, pt.y, cur.ctx.width, cur.ctx.height, cur.ctx.rotateDeg)
    if (!endNorm) {
      phase = 'idle'
      if (firstTap) flushFirstTap()
      if (onCancel) onCancel('out-of-bounds')
      return { phase: 'idle', cancelled: 'out-of-bounds' }
    }

    // 快速短滑在部分手环固件上只发 touchstart + touchend（无中间 touchmove）
    if (!cur.moved && dist2(pt.x, pt.y, cur.startPt.x, cur.startPt.y) >= moveSlopPx) {
      cur.moved = true
      if (firstTap) flushFirstTap()
      cur.moveStartAt = cur.holdFired ? (cur.startAt + longPressMs) : cur.startAt
      if (cur.holdFired) cur.dragHoldMs = Math.max(minDragHoldMs, now - cur.startAt)
    }

    if (cur.moved && cur.holdFired) {
      const dragGesture = settleSingleMoved(cur, endNorm, now)
      phase = 'idle'
      if (!dragGesture) {
        const holdGesture = {
          op: 'long_press',
          x: cur.startNorm.x,
          y: cur.startNorm.y,
          hold: clamp(Math.round(now - cur.startAt), minLongPressMs, maxLongPressMs),
          meta: cur.ctx.meta
        }
        emitGesture(holdGesture)
        return { phase: 'idle', gesture: holdGesture }
      }
      emitGesture(dragGesture)
      return { phase: 'idle', gesture: dragGesture }
    }

    if (cur.moved) {
      const swipeGesture = settleSingleMoved(cur, endNorm, now)
      phase = 'idle'
      if (swipeGesture) {
        emitGesture(swipeGesture)
        return { phase: 'idle', gesture: swipeGesture }
      }
      // 滑动过短则按单击兜底，避免微小抖动导致操作丢失
    }

    if (cur.holdFired) {
      phase = 'idle'
      const holdGesture = {
        op: 'long_press',
        x: cur.startNorm.x,
        y: cur.startNorm.y,
        hold: clamp(Math.round(now - cur.startAt), minLongPressMs, maxLongPressMs),
        meta: cur.ctx.meta
      }
      emitGesture(holdGesture)
      return { phase: 'idle', gesture: holdGesture }
    }

    const tapDur = clamp(Math.round(now - cur.startAt), minTapDurMs, maxTapDurMs)
    if (firstTap) {
      const ft = firstTap
      firstTap = null
      phase = 'idle'
      const dblGesture = {
        op: 'double_tap',
        x: ft.nx,
        y: ft.ny,
        dur: clamp(Math.round((ft.dur + tapDur) / 2), minTapDurMs, maxTapDurMs),
        meta: ft.meta
      }
      emitGesture(dblGesture)
      return { phase: 'idle', gesture: dblGesture }
    }

    pendingTap = {
      x: cur.startPt.x,
      y: cur.startPt.y,
      nx: cur.startNorm.x,
      ny: cur.startNorm.y,
      dur: tapDur,
      endAt: now,
      meta: cur.ctx.meta
    }
    phase = 'wait_double'
    clearDoubleTimer()
    doubleTimer = setTimer(() => {
      doubleTimer = null
      flushPendingTap()
    }, doubleTapGapMs)
    return { phase: 'wait_double' }
  }

  function cancel(reason) {
    clearLongTimer()
    clearDoubleTimer()
    const hadState = phase !== 'idle' || single !== null || pendingTap !== null || firstTap !== null || pinchState !== null
    phase = 'idle'
    single = null
    pendingTap = null
    firstTap = null
    pinchState = null
    if (hadState && reason && onCancel) onCancel(reason)
    return hadState
  }

  /**
   * 系统打断触摸（touchcancel）：
   * Vela 右滑返回手势会劫持向右滑动并派发 touchcancel（而非 touchend）。
   * 单指未越界且净位移明确向右（dx >= moveSlopPx 且 dx >= |dy|，按手环原始屏幕坐标）时，
   * 原样结算为 swipe（长按后右拖则结算为 drag）；其余情形（静止/左滑/竖滑/双指/越界）
   * 维持取消并清理定时器。
   */
  function cancelTouch(e) {
    const now = nowFn()
    if (phase !== 'single' || !single) {
      const had = cancel('cancelled')
      return had ? { phase: 'idle', cancelled: 'cancelled' } : null
    }
    const cur = single
    if (cur.oob) {
      cancel('out-of-bounds')
      return { phase: 'idle', cancelled: 'out-of-bounds' }
    }
    const info = extractTouches(e)
    const ptList = info.changed.length > 0 ? info.changed : info.touches
    const pt = findTouchById(ptList, cur.pointerId) || cur.lastPt || cur.startPt
    const endNorm = mapSurfacePointToNorm(pt.x, pt.y, cur.ctx.width, cur.ctx.height, cur.ctx.rotateDeg)
    if (!endNorm) {
      cancel('out-of-bounds')
      return { phase: 'idle', cancelled: 'out-of-bounds' }
    }
    const dx = pt.x - cur.startPt.x
    const dy = pt.y - cur.startPt.y
    if (dx >= moveSlopPx && dx >= Math.abs(dy)) {
      if (!cur.moved) {
        cur.moved = true
        cur.moveStartAt = cur.holdFired ? (cur.startAt + longPressMs) : cur.startAt
        if (cur.holdFired) cur.dragHoldMs = Math.max(minDragHoldMs, now - cur.startAt)
      }
      const gesture = settleSingleMoved(cur, endNorm, now)
      if (gesture) {
        clearLongTimer()
        clearDoubleTimer()
        single = null
        pendingTap = null
        phase = 'idle'
        if (firstTap) flushFirstTap()
        emitGesture(gesture)
        return { phase: 'idle', gesture: gesture, pt: pt }
      }
    }
    cancel('cancelled')
    return { phase: 'idle', cancelled: 'cancelled' }
  }

  return {
    start: start,
    move: move,
    end: end,
    cancel: cancel,
    cancelTouch: cancelTouch,
    getPhase: () => phase
  }
}

export default {
  MOVE_SLOP_PX,
  DOUBLE_TAP_GAP_MS,
  DOUBLE_TAP_SLOP_PX,
  LONG_PRESS_MS,
  MIN_TAP_DUR_MS,
  MAX_TAP_DUR_MS,
  MIN_LONG_PRESS_MS,
  MAX_LONG_PRESS_MS,
  MIN_SWIPE_DUR_MS,
  MAX_SWIPE_DUR_MS,
  MIN_DRAG_HOLD_MS,
  MAX_DRAG_HOLD_MS,
  MIN_PINCH_DELTA_PX,
  MIN_PINCH_RATIO,
  MIN_PINCH_SCALE,
  MAX_PINCH_SCALE,
  MIN_PINCH_DUR_MS,
  MAX_PINCH_DUR_MS,
  MIN_SWIPE_NORM_DELTA,
  PATH_MIN_STEP_PX,
  MAX_RAW_PATH_POINTS,
  extractTouches,
  mapSurfacePointToNorm,
  createRemoteGestureRecognizer
}
