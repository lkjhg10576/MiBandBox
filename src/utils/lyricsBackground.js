// 与时间轴分开保存，替换歌词或时间轴不会重置配色。
export const BACKGROUND_DIR = 'lyricsbg'

export function validColor(value) {
  return typeof value === 'string' && /^#[0-9a-fA-F]{6}$/.test(value)
}

export function validPalette(colors) {
  return Array.isArray(colors) && colors.length === 3 &&
    validColor(colors[0]) && validColor(colors[1]) && validColor(colors[2])
}

// Vela 上 CSS 渐变不可用。仅在加载时插值，按相邻边界取整，不留像素缝。
export function gradientRows(value, height, low) {
  if (!value || validColor(value)) return []
  const colors = value.split(',')
  if (!validPalette(colors)) return []
  const rgb = colors.map((hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16)))
  const steps = low ? 32 : 64
  const rows = []
  let y = 0
  for (let i = 0; i <= steps; i++) {
    const t = i * 2 / steps
    const k = t < 1 ? 0 : 1
    const end = Math.round((i + 1) * height / (steps + 1))
    let color = '#'
    for (let j = 0; j < 3; j++) {
      const a = rgb[k][j]
      const channel = Math.round(a + (rgb[k + 1][j] - a) * (t - k))
      color += (channel < 16 ? '0' : '') + channel.toString(16)
    }
    rows.push({ y, h: end - y, color })
    y = end
  }
  return rows
}

export function readBackground(docs, name, done) {
  docs.read(BACKGROUND_DIR, name, (value) => {
    const ok = validColor(value) || (typeof value === 'string' && value.length === 23 && validPalette(value.split(',')))
    done(ok ? value : '')
  })
}

export function moveBackground(docs, from, to, done) {
  readBackground(docs, from, (color) => {
    if (!color) {
      docs.remove(BACKGROUND_DIR, to, done)
      return
    }
    docs.save(BACKGROUND_DIR, to, color, (ok) => {
      if (ok) docs.remove(BACKGROUND_DIR, from, done)
      else done(false)
    })
  })
}
