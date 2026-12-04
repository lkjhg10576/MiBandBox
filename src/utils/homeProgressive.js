// 首页渐进渲染与网格行分包纯逻辑模块（无运行时副作用，供 home.ux 与单测复用）

export function isWideRectScreen(shape, screenWidth) {
  return shape !== 'circle' && screenWidth >= 336
}

export function normalizeHomeLayout(mode) {
  if (mode === 'list' || mode === 'cat' || mode === 'grid2') return mode
  return 'grid'
}

export function getGridCols(layout, homeCols) {
  if (layout === 'grid2') return 2
  if (layout === 'grid') return homeCols === 3 ? 3 : 2
  return 1
}

export function getTierConfig(shape, screenWidth, homeCols) {
  const wideRect = isWideRectScreen(shape, screenWidth)
  const initCount = wideRect ? 9 : 8
  return {
    wideRect: wideRect,
    initCount: initCount,
    coolDownMs: wideRect ? 700 : 900,
    resumeCoolMs: 220,
    silentIntervalMs: wideRect ? 280 : 360,
    silentListBatch: wideRect ? 6 : 4,
    demandListBatch: wideRect ? 9 : 8,
    grid2: getGridQuotas(2, wideRect),
    grid3: getGridQuotas(3, wideRect),
    defaultCols: homeCols === 3 ? 3 : 2
  }
}

export function getGridQuotas(cols, wideRect) {
  const initCount = wideRect ? 9 : 8
  const initRows = Math.max(1, Math.floor(initCount / cols))
  return {
    cols: cols,
    initRows: initRows,
    silentRows: 2,
    demandRows: cols === 3 ? 3 : 4
  }
}

export function buildSignature(layout, items) {
  let sig = layout + '|'
  for (let i = 0; i < items.length; i++) {
    const it = items[i]
    sig += it.id + ':' + (it.desc || '') + ','
  }
  return sig
}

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

export function nextAppendRange(total, rendered, batch) {
  if (rendered >= total || batch <= 0) return null
  const end = Math.min(total, rendered + batch)
  return {
    start: rendered,
    end: end,
    isComplete: end >= total
  }
}

export function computeInitialRows(totalRows, initRows, minKeepItems, cols) {
  if (totalRows <= 0) return 0
  let count = Math.min(totalRows, initRows)
  if (minKeepItems > 0) {
    const keepRows = Math.ceil(minKeepItems / cols)
    if (keepRows > count) count = Math.min(totalRows, keepRows)
  }
  return count
}

export function computeInitialItems(totalItems, initCount, minKeepItems) {
  if (totalItems <= 0) return 0
  let count = Math.min(totalItems, initCount)
  if (minKeepItems > count) count = Math.min(totalItems, minKeepItems)
  return count
}

export default {
  isWideRectScreen,
  normalizeHomeLayout,
  getGridCols,
  getTierConfig,
  getGridQuotas,
  buildSignature,
  buildGridPlan,
  nextAppendRange,
  computeInitialRows,
  computeInitialItems
}
