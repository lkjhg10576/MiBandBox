// 首页翻页渲染纯逻辑模块（无运行时副作用，供 home.ux 与单测复用）

export function normalizeHomeLayout(mode) {
  if (mode === 'list' || mode === 'cat' || mode === 'grid2') return mode
  return 'grid'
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

export default {
  normalizeHomeLayout,
  getGridCols,
  buildSignature,
  buildGridPlan
}