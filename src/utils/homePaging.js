// 首页翻页渲染纯逻辑模块（无运行时副作用，供 home.ux 与单测复用）
import pager from './pager.js'

/** 连续点击合并窗口：首次点击立即提交，窗口内的后续点击只累计一个待提交目标页 */
export const PAGE_COALESCE_MS = 150

/** 首页左右滑翻页：最小横向位移、横纵比、滑后点击守卫窗口、右滑（上一页）翻页去重窗口 */
export const SWIPE_MIN_DIST = 60
export const SWIPE_ORTHO_RATIO = 1.5
export const SWIPE_CLICK_GUARD_MS = 400
export const SWIPE_BACK_DEDUPE_MS = 500
/** 系统返回手势归因窗口：右滑起手位置超过该时长不再作为拦截依据 */
export const SWIPE_BACK_REGION_MS = 800
/** 首页双击顶部时间区域退出的连点时间窗口 */
export const HEAD_EXIT_DOUBLE_TAP_MS = 450
/** 首页翻页条（.pagerTop）几何：高 40；目标日常驻时相对 contentTop 下移 90（卡片 88 + 间距 2） */
export const HOME_PAGER_HEIGHT = 40
export const HOME_PAGER_TODAY_OFFSET = 90

export function normalizeHomeLayout(mode) {
  if (mode === 'list' || mode === 'cat' || mode === 'grid2') return mode
  return 'grid'
}

/**
 * 仅单栏列表与双栏网格启用左右滑动翻页：分类单栏不是工具分页，三栏大屏也不启用。
 * grid 是否为双栏取决于设备 profile 的 HOME.cols（band10/band9 两列，Pro/rw 三列）。
 */
export function swipePagingEnabled(layout, homeCols) {
  if (layout === 'list' || layout === 'grid2') return true
  if (layout === 'grid') return homeCols !== 3
  return false
}

/**
 * 横向滑动判定（页面坐标）：横向位移 ≥ SWIPE_MIN_DIST 且横向占优才生效。
 * 返回 +1（左滑 → 下一页）/ -1（右滑 → 上一页）/ 0（不是翻页滑动）。
 */
export function horizontalSwipeStep(sx, sy, ex, ey) {
  if (!isFiniteNumber(sx) || !isFiniteNumber(sy) || !isFiniteNumber(ex) || !isFiniteNumber(ey)) return 0
  const dx = ex - sx
  const dy = ey - sy
  if (Math.abs(dx) < SWIPE_MIN_DIST || Math.abs(dx) < Math.abs(dy) * SWIPE_ORTHO_RATIO) return 0
  return dx < 0 ? 1 : -1
}

/**
 * 翻页键（.pagerTop）底边 y：翻页条 top = contentTop + (showToday ? 90 : 0)，高 40，
 * 底边即工具列表视口顶（.appsPg top）。起手在该 y 以下才由首页接管右滑（上一页）翻页与系统返回。
 */
export function pagerBottom(contentTop, showToday) {
  if (!isFiniteNumber(contentTop)) return null
  return contentTop + (showToday ? HOME_PAGER_TODAY_OFFSET : 0) + HOME_PAGER_HEIGHT
}

/** 滑动起手 y 是否落在翻页键以下（列表翻页区） */
export function inSwipeRegion(y, contentTop, showToday) {
  const bottom = pagerBottom(contentTop, showToday)
  return bottom !== null && isFiniteNumber(y) && y >= bottom
}

/**
 * 读取触摸点视口坐标：Vela 上 pageX/pageY 会叠加祖先容器偏移，
 * clientX/clientY 才是真实屏幕坐标；仅在 clientX/clientY 缺失时回退 pageX/pageY。
 */
export function touchPoint(e) {
  const t = (e && e.changedTouches && e.changedTouches[0]) || (e && e.touches && e.touches[0]) || null
  if (!t) return null
  const x = isFiniteNumber(t.clientX) ? t.clientX : t.pageX
  const y = isFiniteNumber(t.clientY) ? t.clientY : t.pageY
  if (!isFiniteNumber(x) || !isFiniteNumber(y)) return null
  return { x, y }
}

function isFiniteNumber(v) {
  return typeof v === 'number' && isFinite(v)
}

export function getGridCols(layout, homeCols) {
  if (layout === 'grid2') return 2
  if (layout === 'grid') return homeCols === 3 ? 3 : 2
  return 1
}

export function buildSignature(layout, items) {
  let sig = layout + '|'
  for (let i = 0; i < items.length; i++) {
    const it = items[i]
    sig += it.id + ':' + (it.desc || '') + ','
  }
  return sig
}

/**
 * 偏好签名：布局 + pin/fav/hide（及自定义排序 order，若当前布局启用自定义排序）。
 * 工具列表完全由 apps（静态）+ 偏好 + 布局推导，签名一致就不必重建完整列表。
 */
export function buildPrefsSignature(layout, prefs) {
  const pin = (prefs && prefs.pin) || []
  const fav = (prefs && prefs.fav) || []
  const hide = (prefs && prefs.hide) || []
  const order = (prefs && Array.isArray(prefs.order)) ? prefs.order : []
  const base = layout + '|p:' + pin.join(',') + '|f:' + fav.join(',') + '|h:' + hide.join(',')
  return order.length > 0 ? base + '|o:' + order.join(',') : base
}

/** 只向响应式视图提供必要字段：open/onLong 需要 id/route/cat，模板需要 name/icon */
export function trimToolItem(item) {
  if (!item) return item
  const row = {
    id: item.id,
    name: item.name,
    route: item.route,
    icon: item.icon
  }
  if (item.cat) row.cat = item.cat
  return row
}

export function trimToolItems(items) {
  const out = []
  const list = items || []
  for (let i = 0; i < list.length; i++) out.push(trimToolItem(list[i]))
  return out
}

/** 分类行额外需要 desc（工具数，动态），其余字段与工具行同口径 */
export function trimCatItem(item) {
  if (!item) return item
  const row = {
    id: item.id,
    name: item.name,
    route: item.route,
    icon: item.icon,
    desc: item.desc
  }
  if (item.cat) row.cat = item.cat
  return row
}

export function trimCatItems(items) {
  const out = []
  const list = items || []
  for (let i = 0; i < list.length; i++) out.push(trimCatItem(list[i]))
  return out
}

/** 当前页切片：页码口径统一走 pager.start */
export function pageItems(items, page, size) {
  const list = items || []
  const s = size > 0 ? size : pager.SIZE
  const from = pager.start(page, s)
  return list.slice(from, from + s)
}

/** 把当前页的工具切片拆成网格整行 + 余项尾行（尾行沿用模板的 tail list-item） */
export function buildGridPlan(items, cols) {
  const total = items.length
  const completeRows = Math.floor(total / cols)
  const rows = []
  for (let r = 0; r < completeRows; r++) {
    const base = r * cols
    const a = items[base]
    const b = items[base + 1]
    if (cols === 3) {
      const c = items[base + 2]
      rows.push({
        rowKey: 'r3_' + a.id + '_' + b.id + '_' + c.id,
        a: a,
        b: b,
        c: c
      })
    } else {
      rows.push({
        rowKey: 'r2_' + a.id + '_' + b.id,
        a: a,
        b: b
      })
    }
  }
  const rem = total % cols
  const tail1 = rem === 1 ? items[total - 1] : null
  const tail2 = rem === 2 ? { a: items[total - 2], b: items[total - 1] } : null
  return {
    cols: cols,
    totalItems: total,
    rows: rows,
    tail1: tail1,
    tail2: tail2
  }
}

/**
 * 合并窗口累计：以已提交页或待提交页为基准走一步，夹紧到合法页码。
 * 同向点击累计、反向点击抵消；始终限制在 [1, pageCount]。
 */
export function pagingStep(committed, pending, step, pageCount) {
  const base = pending != null ? pending : committed
  const pages = pageCount > 0 ? pageCount : 1
  return pager.clamp(base + step, pages)
}

/**
 * 取消待处理翻页：清掉合并窗口定时器与唯一待提交目标页。
 * 页面隐藏/销毁/开始导航/切换布局/低性能重建都要调用。
 */
export function pagingCancel(state) {
  if (!state) return false
  let canceled = false
  if (state.timer != null) {
    clearTimeout(state.timer)
    state.timer = null
    canceled = true
  }
  if (state.pending != null) {
    state.pending = null
    canceled = true
  }
  return canceled
}

export default {
  PAGE_COALESCE_MS,
  SWIPE_MIN_DIST,
  SWIPE_ORTHO_RATIO,
  SWIPE_CLICK_GUARD_MS,
  SWIPE_BACK_DEDUPE_MS,
  SWIPE_BACK_REGION_MS,
  HEAD_EXIT_DOUBLE_TAP_MS,
  HOME_PAGER_HEIGHT,
  HOME_PAGER_TODAY_OFFSET,
  normalizeHomeLayout,
  swipePagingEnabled,
  horizontalSwipeStep,
  pagerBottom,
  inSwipeRegion,
  touchPoint,
  getGridCols,
  buildSignature,
  buildPrefsSignature,
  trimToolItem,
  trimToolItems,
  trimCatItem,
  trimCatItems,
  pageItems,
  buildGridPlan,
  pagingStep,
  pagingCancel
}
