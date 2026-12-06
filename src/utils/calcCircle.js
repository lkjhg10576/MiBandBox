/**
 * 圆屏计算器键区与显示屏几何 —— 纯函数、无状态。
 *
 * 策略（照图 1「沿弦宽逐行铺开」）：
 *   - 显示屏固定在页头命中区下方 y=78..156（h=78），宽度取该竖带安全弦宽；
 *   - 键位区在 y=158..contentBottom 之间拆成 5 个等高行槽，每行宽不超过其自身竖带弦宽与
 *     视口顶 y=158 安全弦宽的较小值，确保纵向滚动时任何行滑到视口顶也不会越出圆边；
 *   - 按键胶囊圆角（floor(keyH / 2)），设计键宽上限 96px，行内间距 6px，整行居中；
 *   - 显式传 'circle' 给 circleGeo，不写死 466/480，不按屏宽猜形状。
 */
import { CIRCLE, bandWidth, safeWidthAtY } from './circleGeo.js'

export const KEY_GAP = 6
export const DESIGN_KEY_W = 96
export const DISP_TOP = 78
export const DISP_H = 78
export const BODY_TOP = 158
export const ROW_SLOTS = 5

const INSET = 6
const ROW_VGAP = 4

/** 显示屏安全盒：{ x, y:78, w, h:78 } */
export function displayBox(screen) {
  const w = bandWidth(CIRCLE, screen, DISP_TOP, DISP_H, { inset: INSET })
  return {
    x: Math.round((screen.w - w) / 2),
    y: DISP_TOP,
    w: w,
    h: DISP_H
  }
}

/** 键位滚动视口安全盒：{ x:0, y:158, w:screen.w, h:contentBottom - 158 } */
export function bodyBox(screen, safe) {
  return {
    x: 0,
    y: BODY_TOP,
    w: screen.w,
    h: Math.max(0, safe.contentBottom - BODY_TOP)
  }
}

/**
 * 5 个竖向行槽：{ y, pitch, keyH, band }
 * band 取「当前槽竖带可用宽」与「视口顶 y=158 安全弦宽」的较小值，保证任意滚动位置都不出圆。
 */
export function rowSlots(screen, safe) {
  const bodyH = Math.max(0, safe.contentBottom - BODY_TOP)
  const pitch = Math.floor(bodyH / ROW_SLOTS)
  const keyH = Math.max(40, pitch - ROW_VGAP)
  const topBand = safeWidthAtY(CIRCLE, screen, BODY_TOP, { inset: INSET })
  const out = []
  for (let i = 0; i < ROW_SLOTS; i++) {
    const y = BODY_TOP + i * pitch
    const band = Math.min(bandWidth(CIRCLE, screen, y, pitch, { inset: INSET }), topBand)
    out.push({ y: y, pitch: pitch, keyH: keyH, band: band })
  }
  return out
}

/**
 * 按行键数 spec 把 keys 切行并计算每行/每键几何：
 *   [{ rowKey, x, y, w, h, keyH, keys: [{ ...key, w, h, fs, r, mr }] }]
 */
export function buildPage(screen, safe, spec, keys) {
  const slots = rowSlots(screen, safe)
  const bump = (screen.ppi || 0) >= 340 ? 1 : 0
  const out = []
  let idx = 0
  const maxRows = Math.min(spec.length, slots.length)
  for (let i = 0; i < maxRows; i++) {
    const want = spec[i]
    const n = Math.min(want, keys.length - idx)
    if (n <= 0) break
    const slot = slots[i]
    const cellW = Math.min(DESIGN_KEY_W, Math.floor((slot.band - KEY_GAP * (n - 1)) / n))
    const rowW = n * cellW + KEY_GAP * (n - 1)
    const x = Math.round((screen.w - rowW) / 2)
    const r = Math.floor(slot.keyH / 2)
    const rowKeys = []
    for (let j = 0; j < n; j++) {
      const k = keys[idx + j]
      const fs = (k.cls === 'keySm' ? 22 : 28) + bump
      const mr = j < n - 1 ? KEY_GAP : 0
      rowKeys.push({
        t: k.t,
        v: k.v,
        cls: k.cls,
        w: cellW,
        h: slot.keyH,
        fs: fs,
        r: r,
        mr: mr
      })
    }
    out.push({
      rowKey: 'r' + i,
      x: x,
      y: slot.y,
      w: rowW,
      h: slot.pitch,
      keyH: slot.keyH,
      keys: rowKeys
    })
    idx += n
  }
  return out
}

export default {
  KEY_GAP,
  DESIGN_KEY_W,
  DISP_TOP,
  DISP_H,
  BODY_TOP,
  ROW_SLOTS,
  displayBox,
  bodyBox,
  rowSlots,
  buildPage
}
