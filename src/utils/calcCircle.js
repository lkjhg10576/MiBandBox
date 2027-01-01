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

/**
 * 高级计算器圆屏布局 —— 沿圆的弦宽逐行铺开（6×6 主键盘 / 4×6 函数·符号 / 4×4 编辑 / 6 行更多 / 详情覆盖层）。
 *   - 固定显示屏 y=76..156（h=80），可同时容纳 3 行算式（3×18=54）与底栏状态/预览（22）；
 *   - 模式标签栏 y=160..190（科学 / 方程 / 编辑 / 更多，4 个胶囊居中铺在最宽弦带）；
 *   - 按键区 y=194..contentBottom：6 行按各自高度安全弦宽收窄（中心 6 列宽 64px，底行 6 列仍 46~50px）。
 */
export const ADV_DISP_TOP = 76
export const ADV_DISP_H = 80
export const ADV_MODE_TOP = 160
export const ADV_MODE_H = 30
export const ADV_PAD_TOP = 194
const ADV_KEY_HGAP = 4
const ADV_KEY_VGAP = 3
const ADV_INSET = 8
const ADV_TAB_GAP = 4
const ADV_DESIGN_W_6 = 64
const ADV_DESIGN_W_4 = 84

export function advLayoutFor(screen, safe) {
  const w = screen.w
  const h = screen.h
  const bump = (screen.ppi || 0) >= 340 ? 1 : 0
  const dispW = bandWidth(CIRCLE, screen, ADV_DISP_TOP, ADV_DISP_H, { inset: ADV_INSET })
  const dispX = Math.round((w - dispW) / 2)
  const dispInW = dispW - 20
  const chipW = 54
  const previewW = dispInW - chipW - 6

  const modeMax = h >= 478 ? 380 : 368
  const modeW = Math.min(modeMax, bandWidth(CIRCLE, screen, ADV_MODE_TOP, ADV_MODE_H, { inset: 10 }))
  const modeX = Math.round((w - modeW) / 2)
  const tabW = Math.floor((modeW - ADV_TAB_GAP * 3) / 4)
  const realModeW = tabW * 4 + ADV_TAB_GAP * 3
  const realModeX = Math.round((w - realModeW) / 2)

  const padH = Math.max(180, safe.contentBottom - ADV_PAD_TOP)

  const ovTop = 74
  const ovH = h - ovTop
  const ovTitleW = Math.min(safe.cardW, bandWidth(CIRCLE, screen, ovTop + 2, 26, { inset: 10 }))
  const ovTitleX = Math.round((w - ovTitleW) / 2)
  const ovBackH = 38
  const ovBackAbsY = safe.contentBottom - ovBackH
  const ovBackW = Math.min(safe.cardW, bandWidth(CIRCLE, screen, ovBackAbsY, ovBackH, { inset: 10 }))
  const ovBackX = Math.round((w - ovBackW) / 2)
  const ovBackY = ovBackAbsY - ovTop
  const ovScrollTop = 30
  const ovScrollH = Math.max(120, ovBackY - ovScrollTop - 6)
  const ovCardW = safe.cardW
  const ovCardX = Math.round((w - ovCardW) / 2)
  const ovTextW = ovCardW - 18

  return {
    screenW: w,
    screenH: h,
    bump,
    disp: {
      x: dispX,
      y: ADV_DISP_TOP,
      w: dispW,
      h: ADV_DISP_H,
      inW: dispInW,
      badgeW: 18,
      lineTextW: dispInW - 20,
      chipW,
      argChipW: dispInW - 4,
      previewW
    },
    mode: {
      x: realModeX,
      y: ADV_MODE_TOP,
      w: realModeW,
      h: ADV_MODE_H,
      tabW,
      tabGap: ADV_TAB_GAP,
      r: Math.floor(ADV_MODE_H / 2)
    },
    pad: {
      y: ADV_PAD_TOP,
      h: padH,
      bottom: ADV_PAD_TOP + padH
    },
    overlay: {
      top: ovTop,
      h: ovH,
      titleX: ovTitleX,
      titleW: ovTitleW,
      scrollTop: ovScrollTop,
      scrollH: ovScrollH,
      cardX: ovCardX,
      cardW: ovCardW,
      textW: ovTextW,
      backX: ovBackX,
      backY: ovBackY,
      backW: ovBackW,
      backH: ovBackH,
      backR: Math.floor(ovBackH / 2)
    },
    wrapUnits: Math.max(24, Math.floor(ovTextW / 8))
  }
}

/** 按 cols 切分高级键盘，每行按自身高度安全弦宽计算键宽并居中 */
export function buildAdvRows(advLayout, screen, keys, cols) {
  const nCols = cols || 6
  const rowCount = Math.ceil(keys.length / nCols)
  const pitch = Math.floor(advLayout.pad.h / rowCount)
  const vGap = rowCount <= 4 ? 8 : ADV_KEY_VGAP
  const keyH = Math.max(30, pitch - vGap)
  const designW = nCols >= 6 ? ADV_DESIGN_W_6 : ADV_DESIGN_W_4
  const r = Math.floor(keyH / 2)
  const rows = []
  for (let rowIdx = 0; rowIdx < rowCount; rowIdx++) {
    const slice = keys.slice(rowIdx * nCols, (rowIdx + 1) * nCols)
    const n = slice.length
    const y = advLayout.pad.y + rowIdx * pitch
    const band = bandWidth(CIRCLE, screen, y, keyH, { inset: ADV_INSET })
    const keyW = Math.min(designW, Math.floor((band - ADV_KEY_HGAP * (n - 1)) / n))
    const rowW = n * keyW + ADV_KEY_HGAP * (n - 1)
    const x = Math.round((screen.w - rowW) / 2)
    const rowKeys = []
    for (let j = 0; j < n; j++) {
      const item = slice[j]
      const single = item.t && item.t.length === 1
      const fs = (single && item.cls !== 'keySm' ? 16 : 14) + (advLayout.bump && keyW >= 50 && single ? 1 : 0)
      rowKeys.push({
        t: item.t,
        v: item.v,
        cls: item.cls,
        w: keyW,
        h: keyH,
        lh: keyH - 2,
        r,
        fs,
        mr: j < n - 1 ? ADV_KEY_HGAP : 0
      })
    }
    rows.push({
      rowKey: 'ar' + rowIdx,
      x,
      y,
      w: rowW,
      h: keyH,
      keys: rowKeys
    })
  }
  return rows
}

/** 「更多」面板 6 行胶囊按钮几何，按各自高度弦宽收窄居中 */
export function buildMoreRows(advLayout, screen, count) {
  const n = count || 6
  const pitch = Math.floor(advLayout.pad.h / n)
  const rowH = Math.max(30, pitch - ADV_KEY_VGAP)
  const r = Math.floor(rowH / 2)
  const maxW = screen.h >= 478 ? 364 : 348
  const out = []
  for (let i = 0; i < n; i++) {
    const y = advLayout.pad.y + i * pitch
    const band = bandWidth(CIRCLE, screen, y, rowH, { inset: 10 })
    const w = Math.min(maxW, band)
    out.push({
      x: Math.round((screen.w - w) / 2),
      y,
      w,
      h: rowH,
      r
    })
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
  ADV_DISP_TOP,
  ADV_DISP_H,
  ADV_MODE_TOP,
  ADV_MODE_H,
  ADV_PAD_TOP,
  displayBox,
  bodyBox,
  rowSlots,
  buildPage,
  advLayoutFor,
  buildAdvRows,
  buildMoreRows
}
