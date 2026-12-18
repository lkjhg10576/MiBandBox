/**
 * 长列表分页：固定每页 5 项，页面只渲染当前页。
 *
 * 收藏列表与选城列表原先一次物化全部条目（收藏几十张卡、城市首屏 40 个
 * list-item），手环上要 8~25s 才出首帧。分页后每页最多 5 个节点，
 * 翻页时按需重建，首帧只付出 5 项的代价。
 *
 * 股指行情卡片是双倍行高（1 张占原 2 张的空间），单页只放 2 张，走 STOCK_SIZE。
 *
 * 首页也走同一口径：单栏/双栏每页 8 项，三栏（Pro 等大屏）每页 9 项。
 * 首页翻页时整页丢弃上一页节点、只挂当前页，等价于「切换页面」。
 */
const SIZE = 5
const STOCK_SIZE = 2
const HOME_SIZE = 8
const HOME_3COL_SIZE = 9

/** 首页每页项数：三栏 9 项，其余 8 项 */
function homeSize(cols) {
  return cols === 3 ? HOME_3COL_SIZE : HOME_SIZE
}

/**
 * 首页每页项数（按布局与形状分流）：圆屏 grid 用 profile 的圆形每页数（10，3-4-3），
 * 其余（含圆屏 list）维持原口径 —— list 仍 8，不能因为形状是圆就变成 10。
 * circlePageSize 在非圆 profile 上缺省，代码必须守卫（HOME.circlePageSize == null）。
 */
function homeSizeFor(layout, shape, cols, circlePageSize) {
  if (layout === 'grid' && shape === 'circle' && circlePageSize > 0) return circlePageSize
  return homeSize(cols)
}

function count(total, size) {
  const s = size > 0 ? size : SIZE
  const n = Math.ceil((total > 0 ? total : 0) / s)
  return n > 0 ? n : 1
}

function clamp(page, pages) {
  const p = parseInt(page, 10)
  if (!p || p < 1) return 1
  if (p > pages) return pages
  return p
}

/** 当前页第一条在完整列表里的下标 */
function start(page, size) {
  const s = size > 0 ? size : SIZE
  const p = parseInt(page, 10)
  return (p > 1 ? p - 1 : 0) * s
}

export default { SIZE, STOCK_SIZE, HOME_SIZE, HOME_3COL_SIZE, homeSize, homeSizeFor, count, clamp, start }
