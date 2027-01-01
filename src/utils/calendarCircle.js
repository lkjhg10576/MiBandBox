/**
 * 圆屏日历页几何计算 —— 纯函数、无状态。
 *
 * 布局思路（沿圆的弦宽铺开，不再居中一根 210px 窄柱）：
 *   - 顶部页头 y=0..74 由 PageHead + BackBtn 占用；
 *   - 月份切换条 y=76..114 把 ‹ / › 放到月份标题两侧，释放原本夹在网格与详情之间的独立按钮行；
 *   - 星期头 y=118..140、分隔线 y=142、日期网格 y=146..gridBot（466 屏 350 / 480 屏 362），
 *     列宽固定按 6 行最大竖带安全弦宽计算（切换月份时 7 列不左右跳动）；
 *     实际渲染行数按当月 4/5/6 行自适应拉高行槽并居中，5 行月格子更大更易点按；
 *   - 底部详情区（公历 / 农历 / 周次）下探至圆弧下方（466 屏 y=362..438 / 480 屏 y=374..450），
 *     每行宽度按各自高度的弦宽收窄，四角留在实测 mask 圆内。
 *
 * 显式传 'circle' 给 circleGeo，不写死 466/480，不按屏宽猜形状。
 */
import { CIRCLE, bandWidth } from './circleGeo.js'

export const WEEK_NAMES = ['日', '一', '二', '三', '四', '五', '六']
export const NAV_TOP = 76
export const NAV_H = 38
export const WEEK_TOP = 118
export const WEEK_H = 22
export const LINE1_TOP = 142
export const GRID_TOP = 146
export const INSET = 10
export const LINE_INSET = 14
export const DIV_INSET = 16

const WEEKDAY_COLOR = 'rgba(255,255,255,0.60)'
const WEEKEND_COLOR = '#9FC4FF'
const TODAY_BG = 'rgba(13,110,255,0.26)'
const SEL_BG = '#0D6EFF'
const REST_BG = '#0B2A23'
const REST_COLOR = '#5BE0B2'
const WORK_BG = '#37260C'
const WORK_COLOR = '#FFC052'
const SEL_REST_BORDER = '#49DAA6'
const SEL_WORK_BORDER = '#FFB737'
const TODAY_BORDER = '#9FC4FF'

function cellStyle(cls, hasDay, isWeekend) {
  if (!hasDay) {
    return { bg: 'transparent', color: 'transparent', bw: 0, bc: 'transparent' }
  }
  switch (cls) {
    case 'sel':
      return { bg: SEL_BG, color: '#FFFFFF', bw: 0, bc: 'transparent' }
    case 'today':
      return { bg: TODAY_BG, color: WEEKEND_COLOR, bw: 0, bc: 'transparent' }
    case 'dayRest':
      return { bg: REST_BG, color: REST_COLOR, bw: 0, bc: 'transparent' }
    case 'dayWork':
      return { bg: WORK_BG, color: WORK_COLOR, bw: 0, bc: 'transparent' }
    case 'selRest':
      return { bg: SEL_BG, color: '#FFFFFF', bw: 2, bc: SEL_REST_BORDER }
    case 'selWork':
      return { bg: SEL_BG, color: '#FFFFFF', bw: 2, bc: SEL_WORK_BORDER }
    case 'todayRest':
      return { bg: REST_BG, color: REST_COLOR, bw: 1, bc: TODAY_BORDER }
    case 'todayWork':
      return { bg: WORK_BG, color: WORK_COLOR, bw: 1, bc: TODAY_BORDER }
    default:
      return {
        bg: 'transparent',
        color: isWeekend ? WEEKEND_COLOR : '#FFFFFF',
        bw: 0,
        bc: 'transparent'
      }
  }
}

function evenFloor(v) {
  const n = Math.floor(v)
  return n - (n % 2)
}

/** 根据 screen 计算圆屏日历各区域安全几何 */
export function layoutFor(screen) {
  const w = screen.w
  const h = screen.h
  const bump = (screen.ppi || 0) >= 340 ? 1 : 0
  const isLarge = h >= 478

  const navW = bandWidth(CIRCLE, screen, NAV_TOP, NAV_H, { inset: INSET })
  const navX = Math.round((w - navW) / 2)
  const navBtnW = isLarge ? 56 : 52
  const navGap = 6
  const navTitleW = navW - navBtnW * 2 - navGap * 2
  const navTitleX = navX + navBtnW + navGap
  const navNextX = navX + navW - navBtnW

  const gridMaxH = isLarge ? 216 : 204 // 480: 6×36；466: 6×34
  const gridBot = GRID_TOP + gridMaxH
  const gridBand = bandWidth(CIRCLE, screen, GRID_TOP, gridMaxH, { inset: INSET })
  const colW = Math.floor(gridBand / 7)
  const gridW = colW * 7
  const gridX = Math.round((w - gridW) / 2)

  const line1W = Math.min(gridW - 8, bandWidth(CIRCLE, screen, LINE1_TOP, 1, { inset: LINE_INSET }))
  const line1X = Math.round((w - line1W) / 2)

  const line2Top = gridBot + 6
  const line2W = Math.min(gridW - 20, bandWidth(CIRCLE, screen, line2Top, 1, { inset: DIV_INSET }))
  const line2X = Math.round((w - line2W) / 2)

  const dtTop = line2Top + 6
  const dtH = 28
  const dtW = bandWidth(CIRCLE, screen, dtTop, dtH, { inset: INSET })
  const dtX = Math.round((w - dtW) / 2)

  const luTop = dtTop + dtH + 2
  const luH = 24
  const luW = bandWidth(CIRCLE, screen, luTop, luH, { inset: INSET })
  const luX = Math.round((w - luW) / 2)

  const wkTop = luTop + luH + 2
  const wkH = 20
  const wkW = bandWidth(CIRCLE, screen, wkTop, wkH, { inset: INSET })
  const wkX = Math.round((w - wkW) / 2)

  const weekItems = WEEK_NAMES.map((t, idx) => ({
    t,
    w: colW,
    color: idx === 0 || idx === 6 ? WEEKEND_COLOR : WEEKDAY_COLOR
  }))

  return {
    screenW: w,
    screenH: h,
    bump,
    nav: {
      x: navX,
      y: NAV_TOP,
      w: navW,
      h: NAV_H,
      btnW: navBtnW,
      titleX: navTitleX,
      titleW: navTitleW,
      titleFs: 21 + bump,
      nextX: navNextX,
      chevFs: 26
    },
    week: {
      x: gridX,
      y: WEEK_TOP,
      w: gridW,
      h: WEEK_H,
      fs: 15 + bump,
      items: weekItems
    },
    line1: { x: line1X, y: LINE1_TOP, w: line1W },
    grid: { x: gridX, y: GRID_TOP, w: gridW, h: gridMaxH, bot: gridBot, colW },
    line2: { x: line2X, y: line2Top, w: line2W },
    detailDate: { x: dtX, y: dtTop, w: dtW, h: dtH, fs: 21 + bump },
    detailLunar: { x: luX, y: luTop, w: luW, h: luH, fs: 16 + bump },
    detailWeek: { x: wkX, y: wkTop, w: wkW, h: wkH, fs: 14 + bump }
  }
}

/**
 * 把 calendar.buildMonthCells() 的 42 格切成 4/5/6 行，按实际行数放大行高与圆标并在 grid 内垂直居中。
 * 返回 { rowCount, rowH, yOffset, dia, rows }。
 */
export function buildRows(layout, cells) {
  let lastIdx = -1
  for (let i = 0; i < cells.length; i++) {
    if (cells[i] && cells[i].d > 0) lastIdx = i
  }
  const rowCount = Math.max(4, Math.min(6, Math.ceil((lastIdx + 1) / 7)))
  const rowH = rowCount === 6
    ? Math.floor(layout.grid.h / 6)
    : rowCount === 5
      ? Math.min(44, Math.floor(layout.grid.h / 5))
      : 44
  const yOffset = Math.floor((layout.grid.h - rowCount * rowH) / 2)
  const dia = Math.max(28, evenFloor(Math.min(layout.grid.colW - 6, rowH - 2)))
  const radius = Math.floor(dia / 2)
  const baseFs = rowCount === 6 ? (rowH >= 36 ? 20 : 19) : rowCount === 5 ? 21 : 22
  const fs = baseFs + layout.bump

  const rows = []
  for (let r = 0; r < rowCount; r++) {
    const rowCells = []
    for (let c = 0; c < 7; c++) {
      const idx = r * 7 + c
      const src = cells[idx] || { d: 0, k: 'c' + idx, cls: '' }
      const isWeekend = c === 0 || c === 6
      const st = cellStyle(src.cls, !!src.d, isWeekend)
      rowCells.push({
        d: src.d,
        k: src.k,
        cls: src.cls || '',
        label: src.d ? String(src.d) : '',
        w: layout.grid.colW,
        h: rowH,
        dia,
        r: radius,
        fs,
        bg: st.bg,
        color: st.color,
        bw: st.bw,
        bc: st.bc
      })
    }
    rows.push({
      key: 'r' + r,
      y: yOffset + r * rowH,
      h: rowH,
      cells: rowCells
    })
  }
  return { rowCount, rowH, yOffset, dia, fs, rows }
}

export default {
  WEEK_NAMES,
  NAV_TOP,
  NAV_H,
  WEEK_TOP,
  WEEK_H,
  LINE1_TOP,
  GRID_TOP,
  INSET,
  LINE_INSET,
  DIV_INSET,
  layoutFor,
  buildRows
}
