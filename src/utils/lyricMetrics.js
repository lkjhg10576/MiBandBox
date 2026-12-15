/** 普通阅读页只需要屏幕几何，不加载逐字播放器和时间轴解析。 */
export function lyricMetrics(screen, safe) {
  const circle = screen.shape === 'circle'
  const band = screen.shape === 'pill-shaped'
  // 跑道屏排满七个全角字，剩余宽度均分为两侧留白。212 → 28px，192 → 26px。
  const columns = band ? 7 : circle ? 9 : Math.round((screen.w - 16) / 34)
  const available = circle ? safe.cardW : screen.w - (band ? 10 : 16)
  const font = Math.floor(available / columns)
  const side = Math.floor((screen.w - columns * font) / 2)
  const trFont = Math.round(font * 0.7)
  const controls = circle ? safe.contentBottom - 44 : screen.h - 100
  const barW = Math.min(circle ? safe.cardW : screen.w, screen.w - 36)
  const top = 100
  const menuTop = (safe && safe.contentTop) || 92
  const menuSpan = controls - menuTop
  const menuTipTop = menuSpan >= 288 ? controls - 34 : 0
  const menuAvail = (menuTipTop ? menuTipTop - 8 : controls - 10) - menuTop
  const menuGap = menuAvail >= 260 ? 8 : 6
  const menuRowH = Math.min(64, Math.floor((menuAvail - menuGap * 3) / 4))
  return {
    barW, barLeft: Math.round((screen.w - barW) / 2), btnW: Math.floor((barW - 8) / 2),
    side, width: screen.w - 2 * side, top, height: controls - top - 10, controls,
    font, pitch: font + 7, trFont, trPitch: trFont + 6, gap: Math.round(font * 0.72),
    featherRadius: Math.round(font / 4),
    menuTop, menuRowH, menuStep: menuRowH + menuGap, menuTipTop
  }
}

// 纯阅读模式与逐字模式共用跑道屏字号。旋转后长边方向仍要给页头和按钮让位。
export function readerMetrics(screen, safe, landscape) {
  const m = lyricMetrics(screen, safe)
  const top = screen.shape === 'circle' ? safe.contentTop : 80
  const span = m.controls - top - 6
  const font = landscape ? m.font + 2 : m.font
  return {
    left: landscape ? top : m.side, top: landscape ? m.side : top,
    width: landscape ? span : m.width, height: landscape ? m.width : span,
    font, pitch: font + 10, controls: m.controls,
    barW: m.barW, barLeft: m.barLeft, btnW: m.btnW
  }
}
