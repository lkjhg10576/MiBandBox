/**
 * 桌面伴侣横屏几何 —— 纯函数、无状态，由 SCREEN 算出，供 clock.ux 内联成 style（首帧即正确）。
 *
 * 旋转映射：(x, y) → (屏宽 − y, x)。条形内容（宽 = 可绘制高度、高 = 屏宽）旋转 90° 后铺满屏幕：
 *   local x → 观看者视角的横向（左→右），local y → 纵向（上→下）。
 *
 * 两种版式（2026-11-19 第二次改版：按机型自适应，用户选定）：
 *   cols（矮横条，band10 466×212）：左列几号 + 周几（红色加粗），右列 HH:MM:SS + 电量徽标；
 *                                   两列上排/下排同高 → 时间与几号同顶、电量与周几同顶。
 *   rows（高横条，pro336 466×336）：上排「几号 + 周几 + 电量」占一行，下排整行大号 HH:MM:SS。
 * 两种版式共用同一个时间行（8 个定宽格：6 数字 + 2 冒号），关闭秒钟时只保留 5 格；
 * 行宽随之变窄并整组居中 → 时分整体向右平移、保持居中（用户口径）。
 *
 * 精美样式（2026-11-22 第三版式，fancyFor/buildFancy，参考图表盘风）：三机型同一公式，
 * 时间居左（自绘粗 condensed 数字，2026-11-23 起为**反相遮罩位图** fdm_*.png，
 * 页面用「彩色底容器 + 黑色遮罩图」合成出任意取色的字形）
 * + 右栏「周几几号 / 目标日倒计时 / 分隔线 / 电量」；固定 HH:MM 无秒，
 * 由设置页「精美样式」开关经路由参数启用，简洁样式（上述两种版式）保持不变。
 *
 * 圆屏精美样式（2026-12-12 用户定，fancyCircleFor/buildFancyCircle）：
 * 不再用「左时间 + 右信息列」，改为沿圆的中线纵向堆叠 —— 日期在上、时间压在
 * 圆心所在直径线上（字高按圆周弦宽试算到最满，可超过旧 190 的显示上限）、电量在下；
 * 页面另支持双击把整个界面旋转 90°（跑马灯同款）。三套圆屏共用同一公式，只随屏宽变。
 * 非圆屏的四机型仍走旧的左右版式（fancyFor），零像素改动。
 *
 * 圆屏简洁样式（2026-12-12 用户定，simpleCircleFor/buildSimpleCircle）：
 * 同样四行纵向堆叠并支持双击转屏 —— 日期（周几 + 几号）/ 目标日倒计时 / 时间压在
 * 圆心直径线上 / 电量；时间仍是普通 <text> 数字（定宽格），字号按含秒的 8 格时间行
 * 弦宽试算。旋转帧与精美样式共用 circleFrames。
 *
 * 跑道屏（band10，212×520）与矩形屏（pro336，336×480）的应用可绘制高度都是 466
 * （theme.css：band10 的 y466 以下是系统栏/药丸收窄区；Pro 实测 480 − 14 系统栏）——
 * 旋转后 local x 对应这块高度，所以内容宽度只能用 466，用满 SCREEN.h 会让最后一位秒
 * 落进系统栏被裁掉（实测 9/0 的右半边缺失）。
 *
 * **药丸屏可见宽约束（2026-11-23 起）**：band10 / band9 的物理屏是跑道（胶囊）形，
 * 竖屏两端的圆角带逐行收窄 —— 旋转后，local x 小的一端（屏幕顶部）可见宽度不足整条高。
 * 若时间行贴 pad=14，数字上下角会落进圆角被边框削掉（用户实测报障）。
 * 所以 layoutFancy 同时试算 pad ∈ [14,56]：pad 越大，时间行左端离圆角越远、可见宽越大，
 * 但内容区越窄，两条约束取平衡：
 *   cap   ≤ 数字盒在 local x=pad 处的可见宽（盒纵向居中，圆角带按 sqrt(R²−d²) 收窄）；
 *   infoH ≤ 右栏右沿（local x=stripW−pad，底部圆角带）处的可见宽。
 * Pro（stripH ≥ 280）是矩形屏，可见宽恒 = stripH，约束不生效、pad 保持 14。
 * 圆角带中心：顶部在 y=0、底部在 y=物理屏高（band10 520 / band9 490）——
 * 可绘制高 466 之外还有 54px 已进入底部圆角带，所以函数要 screen.h。
 *
 * 左右留白的依据：可绘制区左端 = 竖屏顶部圆角（收窄），右端 = y466（圆角尚未开始）。
 * 圆角半径约 54（theme.css：y0..40 与 y466..500 是收窄带），横向 20px 处纵向可绘制带
 * 仍有 12..200 —— 内容纵向带（约 37..163）完全在带内，两列版式取 pad 20 即安全。
 *
 * 宽度是稀缺资源（8 个字符铺 466px），定宽格按实测墨迹取：
 *   band10 62px 截图数字墨迹最宽 0.50em、冒号 0.10em → 取 0.60em / 0.36em，
 *   每格两侧各留约 3px 静区，既不截字也不把数字挤在一起。
 * 字号从大到小递减试算，取「6 数字格 + 2 冒号格 ≤ 时间列宽」的最大整数；
 * 定宽格消除「11:11:11 → 22:22:22」每秒的横向抖动。
 *
 * 所有数值都是整数；改版式时优先调对应机型常量，再跑 tools/test-companion-geo.mjs。
 */
import { SCREEN, COMPANION } from '../common/layout.js'
import { CIRCLE, RECT, halfWidthAtY } from './circleGeo.js'
import { textWidth } from './textMetrics.js'
import { CHARGE_SAMPLE } from './chargeEstimate.js'

/** 数字格 / 冒号格的字宽（单位 em，含粗体度量余量） */
const DIGIT_EM = 0.6
const COLON_EM = 0.36

/** 两列版式的列间距（日期列与时间列之间唯一的留白） */
const COL_GAP = 12

/** 矮横条（band10）：左列日期 / 右列时间 */
const COLS = {
  pad: 20,
  dateRatio: 0.224,
  hintH: 14,
  hintFont: 12
}

/** 高横条（pro336）：上排日期行 / 下排大时间 */
const ROWS = {
  pad: 18,
  rowGap: 16,
  hintH: 14,
  hintFont: 12
}

/**
 * 精美样式（2026-11-22 第三版式，参考图表盘风，用户可选）：三机型同一套公式 ——
 * 时间居左（**反相遮罩位图** src/common/images/fdm_*.png：页面给每位数字一个彩色底容器 +
 * 一张黑色反相遮罩图，合成出任意取色的字形），右栏信息列自上而下：
 * 周几 + 几号 / 目标日倒计时 / 分隔线 / 电量徽标，全部左对齐。
 * 简洁样式的周几是红色；精美样式按参考图为白色。冒号是两个圆点 div，不占图片资产。
 *
 * 全部比例都从参考图（用户给的手环照片）量出来，归一化到「字高」：
 *   数字墨迹宽 0.322、笔画粗 0.106、字距 0.0625、冒号点径 0.098、点心距 0.32、
 *   右栏文字高 0.144 字高、右栏总高 0.68 字高、时间字高 0.75 屏高。
 * 字形真源是 tools/gen-assets/gen.py 的 _fd_glyph（设计坐标空间 58×180），
 * 出图时等比放大成 190 高的反相遮罩（FD_OUT_CAP），实测宽度见 FD_SRC_W。
 */
const FANCY = {
  /** 时间行左端/右栏右端的留白（自适应下限；layoutFancy 会在 [PAD_MIN,PAD_MAX] 里挑） */
  pad: 14,
  /** 时间区与右栏之间的最小余量（实际间隙由剩余空间决定，通常更大） */
  gapMin: 12,
  /** 字距（字高比例，参考图实测 0.0625） */
  trackRatio: 0.06,
  /** 冒号圆点直径 / 两点净间隙（字高比例；点心距 = 直径 + 净间隙 = 0.32） */
  dotRatio: 0.10,
  dotGapRatio: 0.22,
  /** 字高上限（屏高比例；参考图 0.75）。位图遮罩**只缩不放**：非圆屏显示字高仍夹到
   *  FD_CAP（190；Pro 正好取 190，band10 165 / band9 149 都更小），源图已翻倍到 380，
   *  所以这条上限是版式口径、不是资产分辨率口径。圆屏走 fancyCircleFor，另有弦宽试算。 */
  hCap: 0.78,
  /** 日期行 / 倒计时行 / 电量字号 = 字高比例（实测：参考图白字墨迹高 0.144 字高，
   *  而中文字形墨迹只有字号的 ~0.85 → 字号比例取 0.17 才等效） */
  dateRatio: 0.17,
  midRatio: 0.16,
  batRatio: 0.145,
  /** 右栏行间隙 = 字高比例 */
  rowGapRatio: 0.05,
  hintH: 14,
  hintFont: 12
}

/** 时间行留白的自适应范围：pad 越大，时间行左端越远离药丸圆角、可见宽越大（换更大的字高）。 */
export const PAD_MIN = 14
export const PAD_MAX = 56

/** 字形源规格：**反相遮罩位图**（src/common/images/fdm_*.png）的实测墨迹宽表 + 出图字高。
 *  显示宽 = ceil(源宽 × 显示字高 / FD_SRC_H)（见 fancyWidths 的取整理由）；
 *  改字形要 gen.py（生成器打实测值）与本表两边同步。
 *  FD_SRC_H = 380（2026-12-12 由 190 翻倍）：圆屏精美样式的时间字高会到 ~232/242，
 *  190 源图放大 1.2× 会糊；380 对圆屏仍是只缩不放，对旧机型是 0.43~0.5× 缩小。
 *  FD_CAP = 190 保留为**非圆屏布局的字高上限**（= Pro 最大显示字高），与源图高度脱钩。 */
export const FD_SRC_W = [122, 70, 122, 122, 122, 122, 122, 122, 122, 122]
export const FD_SRC_H = 380
export const FD_CAP = 190

/**
 * 彩色底相对数字容器（= 遮罩图画布 = 墨迹盒）的**内缩量**（px）。
 *
 * 真机渲染器在图像的远边（右/下）做半纹素采样时，会把遮罩边缘与图像外的透明区混合 →
 * 容器底色从 1px 边缘透出来，在数字右边缘/底边缘各显出一条 L 形彩色细线（2026-11-24 真机
 * 照片报障；模拟器 1:1 渲染复现不出）。修法是让**彩色底比容器内缩 1px**：图像最外圈的
 * 采样污染落在黑底（容器自身的 background-color = #000000）上，线就看不见了。
 *
 * 为什么不用「遮罩图加黑边 + 图放大到容器外」：2026-11-24 实测该做法在真机上触发了
 * Vela 对**旋转容器里绝对定位子图**的裁剪 —— 字形上下各被削掉一块（2 的圆弧顶变平）。
 * 图必须**正好铺满容器**（尺寸 = fw × digitH、不偏移、不做 absolute），不要再放大。
 *
 * 代价：字形在右/下最外 1px 没有底色（被黑底吃掉），是抗锯齿最外缘，肉眼基本看不出。
 */
export const FD_INSET = 1

/** 最宽数字的源墨迹宽（时间行宽试算用） */
const FD_MAX_SRC_W = Math.max.apply(null, FD_SRC_W)

function scaledDigitWidth(srcW, cap) {
  return Math.max(1, Math.ceil((srcW * cap) / FD_SRC_H))
}

/**
 * 每个数字在给定显示字高下的墨迹宽（「1」明显窄，其余同宽）。
 *
 * **必须向上取整（ceil）**：Vela 的 <image> 按高度等比缩放后画在盒子里，
 * 盒子比缩放后的宽度窄时，图像左缘会留出 ~0.2px 的缝 → 容器底色从缝里透出来，
 * 在数字左侧显出一条 1px 的淡色竖线（「1」最明显：它的宽高比与格子差得最多）。
 * 向上取整让盒子永远 ≥ 缩放后的宽度，图像左缘正好压住盒左 → 缝消失。
 * @param {number} cap 显示字高（px）
 * @returns {number[]} 10 个数字的显示宽
 */
export function fancyWidths(cap) {
  return FD_SRC_W.map((w) => scaledDigitWidth(w, cap))
}

/** 应用可绘制高度（主题安全区）：band10 / pro336 实测 466；band9（192×490）竖屏收窄带同比例，436。
 *  真源在各 profile 的 layout.companion.drawableH（apply-profile 生成进 layout.js）。 */
const DRAWABLE_H = COMPANION.drawableH || 466

/** 横条高度 ≥ 280 视为「高横条」：band10 横条 212 / pro336 横条 336 分列两侧 */
const TALL_STRIP_MIN = 280

/**
 * 跑道（胶囊）屏在竖屏 y 处的可见半宽。
 * 物理屏宽 = stripH，两端圆角半径 pillR = stripH/2：顶部圆角带 y∈[0,pillR)、
 * 底部圆角带 y∈(screenH−pillR, screenH]，中间是整宽直边。
 * stripH ≥ 280（Pro 336）是矩形屏，没有收窄 → 恒 pillR。
 * @param {number} y 竖屏纵向坐标（旋转后 = local x）
 * @param {number} stripH 屏宽（旋转后横条高）
 * @param {number} screenH 物理屏高（band10 520 / band9 490；缺省按 stripH）
 */
export function visibleHalfAt(y, stripH, screenH, shape) {
  const total = screenH || stripH
  // 圆屏：横竖屏同形，可见半宽就是圆方程（直径 = 短边），不能再靠 stripH 猜形状
  if (shape === CIRCLE) return halfWidthAtY(CIRCLE, { w: stripH, h: Math.max(total, stripH) }, y)
  const r = stripH / 2
  // stripH ≥ 280 的「高横条即矩形」只在未显式给 shape 时兜底（旧单测与历史调用）
  if (shape === RECT || (!shape && stripH >= TALL_STRIP_MIN)) return r
  let d = 0
  if (y < r) d = r - y
  else if (y > total - r) d = y - (total - r)
  if (d > r) d = r
  if (d < 0) d = 0
  return Math.sqrt(r * r - d * d)
}

/** 时间/几号行盒 = 字号 × 1.2；周几行盒 = 字号 × 1.16 */
const TOP_LINE = 1.2
const WEEK_LINE = 1.16
/** 电量文字行盒 = 字号 × 1.3 */
const BAT_LINE = 1.3

/** 底部提示与横条底边之间留 2px，避免文字盒贴边 */
const BOTTOM_GAP = 2

function cellW(font, em) {
  return Math.ceil(font * em)
}

/** 8 格时间行宽度（HH:MM:SS） */
function timeRowW(font) {
  return 6 * cellW(font, DIGIT_EM) + 2 * cellW(font, COLON_EM)
}

/** 递减试算字号：取「8 格 ≤ maxW」的最大整数（整数 ceil 会溢出，不能解方程直接取整） */
function fitTimeFont(maxW, maxFont) {
  for (let f = maxFont; f >= 1; f--) {
    if (timeRowW(f) <= maxW) return f
  }
  return 1
}

/** 电量徽标组：闪电图标 + 百分比（充电时右侧再加预计充满时间）。
 *  百分比格按「100%」定宽；充电子项按最长样张 CHARGE_SAMPLE 预留宽度，
 *  非充电态的 batGroupW 与改前逐字段相同（单测锁定），额外字段只供充电态引用。 */
function batteryGeo(batFont) {
  const boltH = Math.round(batFont * 1.15)
  const boltW = Math.max(1, Math.round(boltH * 0.6))
  const batGap = Math.max(2, Math.round(batFont * 0.2))
  const pctW = Math.ceil(batFont * 2.75)
  const batGroupW = boltW + batGap + pctW
  const chgFont = Math.max(14, Math.round(batFont * 0.6))
  const chgGap = Math.max(2, Math.round(batFont * 0.18))
  const chgW = Math.ceil(textWidth(CHARGE_SAMPLE, chgFont))
  return {
    batFont,
    batLineH: Math.round(batFont * BAT_LINE),
    boltW,
    boltH,
    batGap,
    pctW,
    batGroupW,
    chgFont,
    chgGap,
    chgW,
    batChargeW: batGroupW + chgGap + chgW
  }
}

/**
 * 矮横条：左列几号 + 周几，右列 HH:MM:SS + 电量。
 * @param {number} stripW 横条宽（= 可绘制高度 466）
 * @param {number} stripH 横条高（= 屏宽 212）
 */
function layoutCols(stripW, stripH) {
  const p = COLS
  const rowW = stripW - p.pad * 2
  const dateColW = Math.round(rowW * p.dateRatio)
  const timeColW = rowW - dateColW - COL_GAP

  const timeFont = fitTimeFont(timeColW, Math.min(stripH, 200))
  const digitW = cellW(timeFont, DIGIT_EM)
  const colonW = cellW(timeFont, COLON_EM)

  // 几号最多两位：列宽 ÷ 两个数字格；字号不超过时间，保证同顶对齐时视觉一致
  const dayFont = Math.max(1, Math.min(timeFont, Math.floor(dateColW / (2 * DIGIT_EM))))
  // 周几两字：明显小于时间（参考图口径），同时不得超出日期列宽
  const weekFont = Math.max(1, Math.min(Math.round(timeFont * 0.68), Math.floor((dateColW - 4) / 2)))

  const bat = batteryGeo(Math.max(1, Math.round(timeFont * 0.45)))

  const topH = Math.max(Math.round(timeFont * TOP_LINE), dayFont + 4)
  const weekLineH = Math.round(weekFont * WEEK_LINE)
  const bottomH = Math.max(weekLineH, bat.batLineH + 2)
  const contentH = topH + bottomH

  return {
    mode: 'cols',
    rows: false,
    stripW,
    stripH,
    padL: p.pad,
    padR: p.pad,
    rowW,
    rowH: stripH - p.hintH - BOTTOM_GAP,
    hintH: p.hintH,
    hintFont: p.hintFont,
    timeFont,
    digitW,
    colonW,
    timeRowW: 6 * digitW + 2 * colonW,
    timeRowWNoSec: 4 * digitW + colonW,
    topH,
    dayFont,
    weekFont,
    weekLineH,
    dateColW,
    gap: COL_GAP,
    timeColW,
    bottomH,
    contentH,
    // 高横条版式的字段（cols 下不渲染，保留键名避免模板另一分支取到 undefined）
    dateRowW: 0,
    dateRowH: 0,
    rowGap: 0,
    dayW: 0,
    weekW: 0,
    dayWeekGap: 0,
    ...bat
  }
}

/**
 * 高横条：上排几号 + 周几（左）与电量（右），下排整行大号 HH:MM:SS。
 * @param {number} stripW 横条宽（= 可绘制高度 466）
 * @param {number} stripH 横条高（= 屏宽 336）
 */
function layoutRows(stripW, stripH) {
  const p = ROWS
  const rowW = stripW - p.pad * 2

  const timeFont = fitTimeFont(rowW, Math.min(stripH, 200))
  const digitW = cellW(timeFont, DIGIT_EM)
  const colonW = cellW(timeFont, COLON_EM)

  // 日期行字号约为时间的一半；几号与周几同一行，左对齐、电量贴右
  const dayFont = Math.max(1, Math.round(timeFont * 0.5))
  const weekFont = Math.max(1, Math.round(timeFont * 0.44))
  const dayW = cellW(dayFont, 2 * DIGIT_EM)
  const weekW = Math.max(Math.ceil(weekFont * 2) + 4, 1)
  const dayWeekGap = Math.max(4, Math.round(dayFont * 0.35))

  const bat = batteryGeo(Math.max(1, Math.round(timeFont * 0.34)))

  const topH = Math.round(timeFont * TOP_LINE)
  const dateRowH = Math.round(dayFont * 1.4)

  return {
    mode: 'rows',
    rows: true,
    stripW,
    stripH,
    padL: p.pad,
    padR: p.pad,
    rowW,
    rowH: stripH - p.hintH - BOTTOM_GAP,
    hintH: p.hintH,
    hintFont: p.hintFont,
    timeFont,
    digitW,
    colonW,
    timeRowW: 6 * digitW + 2 * colonW,
    timeRowWNoSec: 4 * digitW + colonW,
    topH,
    dayFont,
    weekFont,
    weekLineH: dateRowH,
    dateRowW: rowW,
    dateRowH,
    rowGap: p.rowGap,
    dayW,
    weekW,
    dayWeekGap,
    // 两列版式的字段（rows 下不渲染，保留键名避免模板另一分支取到 undefined）
    dateColW: 0,
    gap: 0,
    timeColW: 0,
    bottomH: 0,
    contentH: 0,
    ...bat
  }
}

/** 两行共用精美样式字距、冒号和内缩规则。普通模式沿用原版外框试算宽度，
 *  分屏按向上取整的最大墨迹宽预留整行空间。 */
function digitMetrics(cap, digitW) {
  const track = Math.max(1, Math.round(cap * FANCY.trackRatio))
  const dotD = Math.max(2, Math.round(cap * FANCY.dotRatio))
  return {
    digitW, track, dotD,
    dotGap: Math.max(2, Math.round(cap * FANCY.dotGapRatio)),
    inkH: Math.max(1, cap - FD_INSET),
    timeRowW: 4 * (digitW + track) + dotD
  }
}

/**
 * 精美样式在给定字高下的全部几何：时间行（上界）+ 右栏信息列。
 * 右栏宽 = 各行内容宽的max（日期组 / 倒计时 / 电量组）—— 列宽跟着内容走，
 * 分隔线铺满整列，文字左对齐（参考图口径）。
 */
function fancyMetrics(cap, withCharge) {
  const p = FANCY
  // 数字显示宽 = 源墨迹宽等比缩放（每位数字宽窄不同，「1」明显窄）
  const digitW = Math.round((FD_MAX_SRC_W * cap) / FD_SRC_H)

  const dateFont = Math.max(1, Math.round(cap * p.dateRatio))
  const dateLineH = Math.round(dateFont * 1.25)
  const midFont = Math.max(1, Math.round(cap * p.midRatio))
  const midLineH = Math.round(midFont * 1.25)
  const bat = batteryGeo(Math.max(1, Math.round(cap * p.batRatio)))

  // 日期行内部：周几（两字）+ 间隙 + 几号（两位数字格，单个数字居中）
  const weekW = Math.ceil(dateFont * 2) + 2
  const dateGap = Math.max(4, Math.round(dateFont * 0.3))
  const dayW = Math.ceil(dateFont * 1.24)
  // 倒计时行固定宽（最长「NNN天」= 3 数字 + 1 汉字 ≈ 2.8em），文本左对齐防抖动
  const midW = Math.ceil(midFont * 3)
  // 右栏宽：取各行内容最宽的一条（列随内容走，文字左对齐，不留空档）。
  // 充电态（withCharge）额外把电量行「闪电 + 百分比 + 预计时间」整组算进右栏宽。
  const infoW = Math.max(weekW + dateGap + dayW, midW, withCharge ? bat.batChargeW : bat.batGroupW)

  const rowGap = Math.max(2, Math.round(cap * p.rowGapRatio))

  return {
    ...digitMetrics(cap, digitW),
    dateFont,
    dateLineH,
    midFont,
    midLineH,
    weekW,
    dateGap,
    dayW,
    midW,
    infoW,
    rowGap,
    // 倒计时 + 间隙 + 分隔线的组高（无目标日时整组不渲染，右栏剩日期/电量两段居中）
    midGrpH: midLineH + rowGap + 2,
    // 右栏总高：日期 + 间隙 + (倒计时 + 间隙 + 分隔线 + 间隙) + 电量
    infoH: dateLineH + rowGap + midLineH + rowGap + 2 + rowGap + bat.batLineH,
    ...bat
  }
}

/**
 * 纵向居中、local y 长 h 的盒，在物理 x 上到屏中心的最大距离（含 floor 取整偏差）。
 * 物理 x = stripH − local y，所以盒范围 = [S − top − h, S − top]，top = floor((S − h)/2)。
 */
function boxHalf(stripH, h) {
  const top = Math.floor((stripH - h) / 2)
  const r = stripH / 2
  return Math.max(r - (stripH - top - h), stripH - top - r)
}

/**
 * 精美样式：时间居左（反相遮罩位图，紧排）+ 右栏信息列（周几几号 / 倒计时 / 分隔线 / 电量）。
 * 三机型同一公式，全部由 stripW/stripH 缩放导出。
 *
 * 字高与 pad 联合试算：
 *   1. 字高从 maxH = min(floor(stripH × hCap), FD_CAP) 递减 —— 非圆屏的版式字高上限
 *      FD_CAP = 190（Pro 的最大显示字高），band10 165 / band9 149 更小、本就不受此限；
 *   2. 每个字高下，pad 从 PAD_MIN 往上找第一个同时满足三条约束的值：
 *      a. 时间行 + 右栏 + gapMin 放得进 stripW − 2×pad；
 *      b. 数字盒（纵向居中）在 local x = pad 处的可见宽足够（跑道屏圆角带）；
 *      c. 右栏（纵向居中）在 local x = stripW − pad 处的可见宽足够。
 * 数字/右栏都**纵向居中**（clock.ux 用绝对 top = floor((stripH − h)/2) 钉死，不靠 flex 居中），
 * 这样物理 x 范围 = pillR ± h/2，可见宽约束才与「盒中心 = 屏中心」的几何一致。
 *
 * @param {number} stripW 横条宽（= 可绘制高度 466 / band9 436）
 * @param {number} stripH 横条高（= 屏宽）
 * @param {number} screenH 物理屏高（band10 520 / band9 490；Pro 矩形屏用不到）
 */
function layoutFancy(stripW, stripH, screenH, shape, withCharge) {
  const p = FANCY
  const rowH = stripH - p.hintH - 2
  const maxH = Math.min(Math.floor(stripH * p.hCap), FD_CAP)

  // 非充电态：三机型同一公式的自由试算（时间居左 + 右栏随内容走）
  if (!withCharge) {
    let cap = 1
    let m = null
    let pad = PAD_MIN
    for (let h = maxH; h >= 1; h--) {
      const cand = fancyMetrics(h, false)
      // 数字盒 / 右栏都纵向居中：local y ∈ [(S−h)/2, (S+h)/2]，物理 x = stripH − local y。
      // 取整后盒中心可能偏离屏中心 0.5px → 用「盒两端到屏中心的最大距离」当所需可见半宽。
      const need = boxHalf(stripH, h)
      const needI = boxHalf(stripH, cand.infoH)
      for (let q = PAD_MIN; q <= PAD_MAX; q++) {
        const rw = stripW - q * 2
        if (cand.timeRowW + cand.infoW + p.gapMin > rw) continue
        if (need > visibleHalfAt(q, stripH, screenH, shape)) continue
        if (needI > visibleHalfAt(stripW - q, stripH, screenH, shape)) continue
        cap = h
        m = cand
        pad = q
        break
      }
      if (m) break
    }
    if (!m) m = fancyMetrics(1, false)

    const timeTop = Math.floor((stripH - cap) / 2)
    const infoTop = Math.floor((stripH - m.infoH) / 2)
    const rowW = stripW - pad * 2

    return {
      mode: 'fancy',
      stripW,
      stripH,
      padL: pad,
      padR: pad,
      rowW,
      rowH,
      hintH: p.hintH,
      hintFont: p.hintFont,
      digitH: cap,
      timeLeft: 0,
      infoRight: 0,
      /** 数字盒 / 右栏的 margin-top（纵向居中；clock.ux 的 .fbody 是 align-items:flex-start） */
      timeTop,
      infoTop,
      colonW: m.dotD,
      timeW: m.timeRowW,
      gap: rowW - m.timeRowW - m.infoW,
      divW: m.infoW,
      ...m
    }
  }

  // 充电态：几何盒（.fbody 的类级宽高与左右内缩）沿用非充电态的 base 试算，
  // 不能为了让右栏多出的预计时间而改 pad/rowW —— .fbody 宽高是类级静态几何（手环 11 固件规则）
  // 且由 profile 替换对物化。只在 base 的可用行宽内把数字字高从大到小重试，
  // 让「时间行 + 逻辑右栏（含预计时间宽） + 最小间隙」重新塞进同一行宽。
  const base = layoutFancy(stripW, stripH, screenH, shape, false)
  let cap = base.digitH
  let m = null
  for (let h = base.digitH; h >= 1; h--) {
    const cand = fancyMetrics(h, true)
    if (cand.timeRowW + cand.infoW + p.gapMin > base.rowW) continue
    const need = boxHalf(stripH, h)
    const needI = boxHalf(stripH, cand.infoH)
    if (need > visibleHalfAt(base.padL, stripH, screenH, shape)) continue
    if (needI > visibleHalfAt(stripW - base.padR, stripH, screenH, shape)) continue
    cap = h
    m = cand
    break
  }
  if (!m) {
    cap = 1
    m = fancyMetrics(1, true)
  }
  return {
    ...base,
    digitH: cap,
    timeTop: Math.floor((stripH - cap) / 2),
    infoTop: Math.floor((stripH - m.infoH) / 2),
    colonW: m.dotD,
    timeW: m.timeRowW,
    gap: base.rowW - m.timeRowW - m.infoW,
    divW: m.infoW,
    ...m
  }
}

/**
 * 按给定屏幕算精美样式几何（导出给单测：各机型都算一遍，不必物化 profile）。
 * @param {{w:number,h:number}} screen 竖屏尺寸
 * @param {number} [drawableH] 可绘制高度（缺省取当前 profile 的 COMPANION.drawableH）
 */
export function fancyFor(screen, drawableH, withCharge) {
  const dh = drawableH || DRAWABLE_H
  const stripW = Math.min(screen.h, dh)
  const stripH = screen.w
  return layoutFancy(stripW, stripH, screen.h, screen.shape, withCharge)
}

/** 当前构建目标（band10 基线 / pro336 物化）的精美样式几何；withCharge 给充电态留出预计时间宽度 */
export function buildFancy(withCharge) {
  return fancyFor(SCREEN, undefined, withCharge)
}

/** 状态行最坏文案（宽度决定右栏列宽）；字号相对电量字号收一档，
 *  因为「x轮」变「x/y轮」后同样字号会挤占时间行的横向空间。 */
const STATUS_SAMPLE = '休息中 99/99轮'
const STATUS_RATIO = 0.85

/**
 * 番茄钟时间行的横向拓宽：字高被上下两行锁死（跑道屏 band10 只有 81px），
 * 自然字宽撑不满屏宽，剩余横向空间全部分给数字（字高不变，遮罩图靠 clock.ux 的
 * 静态 scaleX 类横向拉宽——Vela <image> 的 object-fit 没有 fill，只能 contain/cover，
 * 直接铺满会被 cover 居中裁掉字形）。字宽/字距/冒号点径按同一比例 k 放大并向上取奇
 * （奇数宽避免旋转后右笔画被削薄一像素）；冒号点心距仍锁 0.32×字高，避免竖排散开。
 * 宽数字宽 W 从自然值起每次 +2，取 timeRowW ≤ availW 的最大档；natWidths 是图片元素
 * 实际使用的自然宽（round 取整，宽高比误差最小），clock.ux 用 fw/nat 选拉伸类。
 */
function stretchPomodoroMetrics(cap, availW) {
  const baseW = scaledDigitWidth(FD_MAX_SRC_W, cap)
  const baseTrack = Math.max(1, Math.round(cap * FANCY.trackRatio))
  const baseDotD = Math.max(2, Math.round(cap * FANCY.dotRatio))
  const centerDist = Math.round(cap * (FANCY.dotRatio + FANCY.dotGapRatio))
  const inkH = Math.max(1, cap - FD_INSET)
  // 遮罩图按自然比例显示的宽度（round 让 61×190 的源图在显示字高下宽高比误差最小）。
  // Vela <image> 只支持 contain/cover/none/scale-down（没有 fill），直接画进拉宽后的盒子会
  // 被 cover 居中裁掉上下；所以图片保持自然宽度，再用静态 scaleX 类横向拉到目标盒宽。
  const natWidths = FD_SRC_W.map((srcW) => Math.max(1, Math.round(srcW * cap / FD_SRC_H)))
  let best = null
  for (let W = baseW; ; W += 2) {
    const k = W / baseW
    const track = Math.max(1, Math.round(baseTrack * k))
    const dotD = Math.max(2, Math.round(baseDotD * k))
    const dotGap = Math.max(2, centerDist - dotD)
    const timeRowW = 4 * (W + track) + dotD
    if (timeRowW > availW) break
    const widths = FD_SRC_W.map((srcW) => {
      if (srcW === FD_MAX_SRC_W) return W
      const n = Math.max(1, Math.round(scaledDigitWidth(srcW, cap) * k))
      return n % 2 === 0 ? n + 1 : n
    })
    best = { digitW: W, widths, natWidths, track, dotD, dotGap, inkH, timeRowW }
  }
  return best
}

/** 沿用精美样式的安全外框与右栏字号。左侧两行等高，右侧预留「休息中 99/99轮」。
 *  右栏贴右、时间行贴左：左右各自取满足药丸/圆屏可见宽的最小内缩（不再整组居中），
 *  剩余横向空间经 stretchPomodoroMetrics 横向拓宽时间行，字高按「两行 + 分隔间隙
 *  落在行高内」从大往小试。 */
export function pomodoroFor(screen, drawableH, withCharge) {
  const f = fancyFor(screen, drawableH)
  const statusFont = Math.max(1, Math.floor(f.batFont * STATUS_RATIO))
  const statusH = Math.ceil(statusFont * 1.3)
  const statusW = Math.ceil(textWidth(STATUS_SAMPLE, statusFont))
  // 充电态把电量行整组宽度也算进来（预计时间只用分钟数的短文案，三机型均 ≤ 状态行宽，不改变数字几何/遮罩尺寸）
  const infoW = Math.max(f.infoW, statusW, withCharge ? f.batChargeW : f.batGroupW)
  const infoH = f.infoH + f.rowGap + statusH
  const splitGap = 2 * f.rowGap
  const maxBlockH = 2 * f.rowH - f.stripH
  const maxH = Math.min(FD_CAP, Math.max(1, Math.floor((maxBlockH - splitGap) / 2)))
  const needI = boxHalf(f.stripH, infoH)
  let infoRight = 0
  while (infoRight <= f.rowW && needI > visibleHalfAt(f.stripW - f.padR - infoRight, f.stripH, screen.h, screen.shape)) infoRight++
  for (let h = maxH; h > 0; h--) {
    // 奇数宽源图缩到偶数宽时，旋转后的右笔画会少约 1px。宽数字和窄「1」都要对齐。
    const digitW = scaledDigitWidth(FD_MAX_SRC_W, h)
    if (digitW % 2 === 0 || scaledDigitWidth(FD_SRC_W[1], h) % 2 === 0) continue
    const digits = digitMetrics(h, digitW)
    const blockH = 2 * h + splitGap
    const countTop = Math.floor((f.stripH - blockH) / 2)
    if (countTop + blockH > f.rowH) continue
    const needT = boxHalf(f.stripH, blockH)
    let edge = f.padL
    while (edge <= f.stripW / 2 && needT > visibleHalfAt(edge, f.stripH, screen.h, screen.shape)) edge++
    if (needT > visibleHalfAt(edge, f.stripH, screen.h, screen.shape)) continue
    const timeLeft = edge - f.padL
    const availW = f.rowW - timeLeft - infoRight - infoW - FANCY.gapMin
    const wide = stretchPomodoroMetrics(h, availW)
    if (!wide || wide.timeRowW < digits.timeRowW) continue
    const gap = f.rowW - timeLeft - infoRight - wide.timeRowW - infoW
    if (gap < FANCY.gapMin) continue
    return {
      ...f, ...wide, digitH: h, colonW: wide.dotD, timeW: wide.timeRowW,
      countTop, splitTop: Math.floor(f.stripH / 2) - 1, timeTop: countTop + h + splitGap, timeLeft,
      gap, infoRight, infoW, divW: infoW, infoH,
      infoTop: Math.floor((f.stripH - infoH) / 2), statusFont, statusH
    }
  }
  return f
}


export function buildPomodoro() {
  return pomodoroFor(SCREEN)
}

/* ===== 圆屏精美样式（2026-12-12）：日期在上 / 时间压中线 / 电量在下 =====
 *
 * 用户口径（watch480 真机照片）：「时间放在中间，占满半径线，日期放在时间上方，
 * 电显放在时间下方」，并支持双击把整个界面旋转 90°（与跑马灯一致）。
 *
 * 版式在一个 S×S 的方形本地坐标系里排（圆屏横竖同形）：
 *   · 时间盒纵向居中 → 盒中心 = 圆心，数字在**直径线**上；字高从 S/2 向下试算，
 *     要求时间行两端仍在圆周内（弦宽约束 timeRowW/2 ≤ sqrt(R²−(h/2)²) − EDGE）。
 *     这使时间宽约 82% 屏宽，远大于旧左右版式（64%），且 380 源图仍是缩小，不糊。
 *   · 日期行（周几 + 几号）在时间上方；目标日倒计时若存在，夹在日期与时间之间
 *     （无倒计时时日期下移一段，回到紧贴时间上方）。
 *   · 电量行在时间下方；再下面是「长按 1 秒退出 · 双击转屏」提示（14px）。
 * 全部数值由 S 缩放导出，三套圆屏同一公式；横向 left 由页面按实际内容宽居中。
 */
const FANCY_CIRCLE = {
  /** 时间行两端到圆周的最小余量（px）：留出数字圆角与抗锯齿边缘 */
  edge: 10,
  /** 其他行到圆周的横向余量 */
  edgeRow: 6,
  hintFont: 14,
  hintH: 16,
  /** 提示行底边距画布底（px） */
  hintBottom: 24,
  /** 提示行顶到电量行底的最小间隙（px） */
  hintGap: 10,
  /** 行间空隙 = 字高比例 */
  gapRatio: 0.05,
  /** 日期 / 倒计时 / 电量的字号 = 字高比例 */
  dateRatio: 0.13,
  midRatio: 0.12,
  batRatio: 0.14
}

/** 圆屏精美样式在给定字高下的度量（不含纵向位置）。 */
function circleFancyMetrics(cap) {
  const p = FANCY_CIRCLE
  const digitW = Math.max(1, Math.ceil((FD_MAX_SRC_W * cap) / FD_SRC_H))
  const track = Math.max(1, Math.round(cap * 0.06))
  const dotD = Math.max(2, Math.round(cap * 0.10))
  const dotGap = Math.max(2, Math.round(cap * 0.22))
  const timeRowW = 4 * digitW + dotD + 4 * track

  const dateFont = Math.max(1, Math.round(cap * p.dateRatio))
  const dateLineH = Math.round(dateFont * 1.25)
  const midFont = Math.max(1, Math.round(cap * p.midRatio))
  const midLineH = Math.round(midFont * 1.25)
  const bat = batteryGeo(Math.max(1, Math.round(cap * p.batRatio)))
  const weekW = Math.ceil(dateFont * 2) + 2
  const dateGap = Math.max(4, Math.round(dateFont * 0.28))
  const dayW = Math.ceil(dateFont * 1.24)
  const dateW = weekW + dateGap + dayW
  const midW = Math.ceil(midFont * 3)

  return {
    digitW,
    inkH: Math.max(1, cap - FD_INSET),
    track,
    dotD,
    dotGap,
    colonW: dotD,
    timeRowW,
    dateFont,
    dateLineH,
    weekW,
    dateGap,
    dayW,
    dateW,
    midFont,
    midLineH,
    midW,
    ...bat
  }
}

/** 圆（直径 W，圆心在 W/2 处）在本地 y 上的可见半宽。 */
function circleHalfAt(W, y) {
  const R = W / 2
  const d = Math.abs(y - R)
  return d >= R ? 0 : Math.sqrt(R * R - d * d)
}

/** 行盒 [top, top+h] 的上下两条边是否都容得下宽度 w（两端各留 edge，缺省取精美版式的 edgeRow）。 */
function rowFitsCircle(W, top, h, w, edge) {
  const minHalf = Math.min(circleHalfAt(W, top), circleHalfAt(W, top + h))
  const e = edge == null ? FANCY_CIRCLE.edgeRow : edge
  return w / 2 + e <= minHalf
}

/**
 * 圆屏双击旋转的四个静态帧（屏幕绝对坐标）：本地坐标系经 transform 旋转后落回屏内。
 * 0° → 左上；90° → left=S,top=0；180° → left=S,top=S；270° → left=0,top=S。
 * 圆屏 S 相等，横竖帧同尺寸；三元组与 textShow 的旋转坐标同口径。
 * 精美样式与简洁样式共用同一套帧（内容帧尺寸只取决于屏幕）。
 */
function circleFrames(screen) {
  const sw = screen.w
  const sh = screen.h
  return {
    0: { left: 0, top: 0, width: sw, height: sh },
    90: { left: sw, top: 0, width: sh, height: sw },
    180: { left: sw, top: sh, width: sw, height: sh },
    270: { left: 0, top: sh, width: sh, height: sw }
  }
}

/**
 * 圆屏精美样式几何：时间压圆心中线，日期在上、电量在下。
 *
 * 试算顺序：字高 h 从 floor(S/2) 递减，找到第一个同时满足
 *   ① 时间行两端在圆周内（弦宽约束）；
 *   ② 日期（含倒计时槽的最坏情况）与电量行都在圆周内；
 *   ③ 电量底 + 提示行 + 间隙不越过画布底；
 *   ④ 提示行在圆周内。
 * 这样在「时间尽量占满直径」与「三行不越圆」之间取最大可行字高。
 * 说明：倒计时槽始终预留（midShow=false 时日期下移到 dateTopNoMid），
 * 避免目标日数据异步到达时整块跳动。
 *
 * @param {{w:number,h:number}} screen 竖屏尺寸（圆屏为正方形）
 */
export function fancyCircleFor(screen) {
  const p = FANCY_CIRCLE
  const W = Math.min(screen.w, screen.h)
  const H = Math.max(screen.w, screen.h)
  const hintTop = W - p.hintH - p.hintBottom
  // 提示文案「长按 1 秒退出 · 双击转屏」在 14px 下约 150px，按 170 留余量
  const HINT_W = 170

  let m = null
  let cap = 1
  for (let h = Math.floor(W / 2); h >= 1; h--) {
    const cand = circleFancyMetrics(h)
    const gap = Math.max(6, Math.round(h * p.gapRatio))
    const timeTop = Math.round((W - h) / 2)
    const midTop = timeTop - gap - cand.midLineH
    const dateTop = midTop - gap - cand.dateLineH
    const dateTopNoMid = timeTop - gap - cand.dateLineH
    const batTop = timeTop + h + gap
    const batBottom = batTop + cand.batLineH
    // ① 时间行两端必须在圆周内（盒纵向居中，取上下两条边里更窄的一条）
    const timeHalf = Math.min(circleHalfAt(W, timeTop), circleHalfAt(W, timeTop + h))
    if (cand.timeRowW / 2 + p.edge > timeHalf) continue
    // ② 日期 / 电量行不越圆
    if (dateTop < 6) continue
    if (!rowFitsCircle(W, dateTop, cand.dateLineH, cand.dateW)) continue
    if (!rowFitsCircle(W, dateTopNoMid, cand.dateLineH, cand.dateW)) continue
    if (!rowFitsCircle(W, batTop, cand.batLineH, cand.batGroupW)) continue
    // ③ 电量与提示行之间留出间隙
    if (batBottom + p.hintGap > hintTop) continue
    // ④ 提示行本身在圆周内
    if (!rowFitsCircle(W, hintTop, p.hintH, HINT_W)) continue
    m = cand
    cap = h
    break
  }
  if (!m) {
    cap = 1
    m = circleFancyMetrics(1)
  }

  const gap = Math.max(6, Math.round(cap * p.gapRatio))
  const timeTop = Math.round((W - cap) / 2)
  const midTop = timeTop - gap - m.midLineH
  const dateTop = midTop - gap - m.dateLineH
  const dateTopNoMid = timeTop - gap - m.dateLineH
  const batTop = timeTop + cap + gap

  // 双击旋转的四个静态帧：精美样式与简洁样式共用同一套帧（见 circleFrames）
  const frames = circleFrames(screen)

  return {
    mode: 'fancyCircle',
    W,
    H,
    digitH: cap,
    timeTop,
    gap,
    dateTop,
    dateTopNoMid,
    midTop,
    batTop,
    dateLeft: Math.round((W - m.dateW) / 2),
    midLeft: Math.round((W - m.midW) / 2),
    batLeft: Math.round((W - m.batGroupW) / 2),
    hintFont: p.hintFont,
    hintH: p.hintH,
    hintTop,
    hintW: W,
    frames,
    ...m
  }
}

/** 当前构建目标的圆屏精美样式几何（非圆屏调用只用于填默认字段，分支不渲染）。 */
export function buildFancyCircle() {
  return fancyCircleFor({ w: SCREEN.w, h: SCREEN.h, shape: SCREEN.shape })
}

/* ===== 圆屏简洁样式（2026-12-12 用户定）：四行堆叠 + 双击旋转 =====
 *
 * 用户口径：简洁样式（精美样式关闭）也支持与精美样式相同的双击转屏，并拆成四行：
 *   第一行日期（周几 + 几号） → 第二行目标日倒计时（有则显示） → 第三行时间
 *   （盒中心 = 圆心，压在直径线上） → 第四行电量。
 *
 * 与精美版式的差异只在「时间怎么画」：简洁样式仍是普通 <text> 数字（定宽格，
 * DIGIT_EM/COLON_EM 同旧版），字号受**8 格时间行**（含秒）的弦宽约束；
 * 日期 / 倒计时 / 电量字号沿用高横条（rows）版式的比例（时间字号的 0.5/0.44、
 * 0.36、0.34），周几保持简洁样式的红色。
 * 倒计时槽的处理与精美版式一致：有目标日时日期上移一档，无目标日时日期下移
 * 回到紧贴时间上方，数据异步到达不跳动。
 */
const SIMPLE_CIRCLE = {
  /** 时间行两端到圆周的最小余量（px），与精美版式同口径 */
  edge: 10,
  /** 其他行到圆周的横向余量 */
  edgeRow: 6,
  hintFont: 14,
  hintH: 16,
  /** 提示行底边距画布底（px） */
  hintBottom: 24,
  /** 提示行顶到电量行底的最小间隙（px） */
  hintGap: 10,
  /** 行间空隙 = 时间字号比例 */
  gapRatio: 0.10,
  /** 几号 / 周几 / 倒计时 / 电量字号 = 时间字号比例（同 rows 版式的 0.5/0.44/0.34） */
  dayRatio: 0.5,
  weekRatio: 0.44,
  midRatio: 0.36,
  batRatio: 0.34
}

/** 圆屏简洁样式在给定时间字号下的度量（不含纵向位置）。 */
function circleSimpleMetrics(timeFont) {
  const p = SIMPLE_CIRCLE
  const topH = Math.round(timeFont * TOP_LINE)
  const digitW = cellW(timeFont, DIGIT_EM)
  const colonW = cellW(timeFont, COLON_EM)
  // 时间行按 8 格（含秒）最坏情况定字号：关闭秒钟时行变窄但字号不跳
  const fullRowW = timeRowW(timeFont)
  const timeRowWNoSec = 4 * digitW + colonW

  const dayFont = Math.max(1, Math.round(timeFont * p.dayRatio))
  const weekFont = Math.max(1, Math.round(timeFont * p.weekRatio))
  const dateLineH = Math.round(dayFont * 1.4)
  const weekW = Math.ceil(weekFont * 2) + 4
  const dateGap = Math.max(4, Math.round(dayFont * 0.3))
  const dayW = Math.ceil(dayFont * 1.24)
  const dateW = weekW + dateGap + dayW

  const midFont = Math.max(1, Math.round(timeFont * p.midRatio))
  const midLineH = Math.round(midFont * 1.25)
  // 倒计时固定宽（最长「NNN天」≈ 3em），文本居中，数字变化不抖动
  const midW = Math.ceil(midFont * 3)

  const bat = batteryGeo(Math.max(1, Math.round(timeFont * p.batRatio)))

  return {
    timeFont,
    topH,
    digitW,
    colonW,
    timeRowW: fullRowW,
    timeRowWNoSec,
    dayFont,
    weekFont,
    dateLineH,
    weekW,
    dateGap,
    dayW,
    dateW,
    midFont,
    midLineH,
    midW,
    ...bat
  }
}

/**
 * 圆屏简洁样式几何：时间压圆心中线，日期 / 目标日在上、电量在下。
 *
 * 试算顺序：时间字号从 floor(S/2) 递减，找到第一个同时满足
 *   ① 8 格时间行两端在圆周内（弦宽约束，盒上下两条边取更窄的一条）；
 *   ② 日期（含倒计时槽）与电量行都在圆周内；
 *   ③ 电量底 + 间隙不压到提示行；提示行在圆周内。
 * 时间盒纵向居中（盒中心 = 圆心）由 timeTop = round((S − topH)/2) 保证。
 *
 * @param {{w:number,h:number}} screen 竖屏尺寸（圆屏为正方形）
 */
export function simpleCircleFor(screen) {
  const p = SIMPLE_CIRCLE
  const W = Math.min(screen.w, screen.h)
  const H = Math.max(screen.w, screen.h)
  const hintTop = W - p.hintH - p.hintBottom
  // 提示文案「长按 1 秒退出 · 双击转屏」在 14px 下约 150px，按 170 留余量（与精美版式同口径）
  const HINT_W = 170

  let m = null
  let timeFont = 1
  for (let f = Math.floor(W / 2); f >= 1; f--) {
    const cand = circleSimpleMetrics(f)
    const gap = Math.max(6, Math.round(f * p.gapRatio))
    const timeTop = Math.round((W - cand.topH) / 2)
    const midTop = timeTop - gap - cand.midLineH
    const dateTop = midTop - gap - cand.dateLineH
    const dateTopNoMid = timeTop - gap - cand.dateLineH
    const batTop = timeTop + cand.topH + gap
    const batBottom = batTop + cand.batLineH
    // ① 时间行两端必须在圆周内（盒纵向居中，取上下两条边里更窄的一条）
    const timeHalf = Math.min(circleHalfAt(W, timeTop), circleHalfAt(W, timeTop + cand.topH))
    if (cand.timeRowW / 2 + p.edge > timeHalf) continue
    // ② 日期 / 倒计时 / 电量行不越圆
    if (dateTop < 6) continue
    if (!rowFitsCircle(W, dateTop, cand.dateLineH, cand.dateW, p.edgeRow)) continue
    if (!rowFitsCircle(W, dateTopNoMid, cand.dateLineH, cand.dateW, p.edgeRow)) continue
    if (!rowFitsCircle(W, midTop, cand.midLineH, cand.midW, p.edgeRow)) continue
    if (!rowFitsCircle(W, batTop, cand.batLineH, cand.batGroupW, p.edgeRow)) continue
    // ③ 电量与提示行之间留出间隙；提示行本身在圆周内
    if (batBottom + p.hintGap > hintTop) continue
    if (!rowFitsCircle(W, hintTop, p.hintH, HINT_W, p.edgeRow)) continue
    m = cand
    timeFont = f
    break
  }
  if (!m) {
    timeFont = 1
    m = circleSimpleMetrics(1)
  }

  const gap = Math.max(6, Math.round(timeFont * p.gapRatio))
  const timeTop = Math.round((W - m.topH) / 2)
  const midTop = timeTop - gap - m.midLineH
  const dateTop = midTop - gap - m.dateLineH
  const dateTopNoMid = timeTop - gap - m.dateLineH
  const batTop = timeTop + m.topH + gap

  return {
    mode: 'simpleCircle',
    W,
    H,
    timeTop,
    /** 时间盒（定宽 8 格）的 left：盒中心 = 圆心；关秒时可见的 5 格由 justify-content 居中 */
    timeLeft: Math.round((W - m.timeRowW) / 2),
    gap,
    dateTop,
    dateTopNoMid,
    midTop,
    batTop,
    dateLeft: Math.round((W - m.dateW) / 2),
    midLeft: Math.round((W - m.midW) / 2),
    batLeft: Math.round((W - m.batGroupW) / 2),
    hintFont: p.hintFont,
    hintH: p.hintH,
    hintTop,
    hintW: W,
    frames: circleFrames(screen),
    ...m
  }
}

/* ===== 圆屏番茄钟（2026-12-18 同步 main 番茄钟到圆屏）：纵向堆叠 + 双击旋转 =====
 * 圆屏没有右栏空间，把 main 的两行分屏改成上下堆叠：阶段行（专注中/休息中/已完成）
 * → 倒计时（MM:SS）→ 分隔线 → 当前时间（HH:MM）→ 电量，底部提示同其它圆屏伴侣版式。
 * 两行数字按弦宽试算最大字高，四行一起不越圆；颜色由页面按阶段切换。
 */
const POMO_CIRCLE = {
  edge: 10,
  edgeRow: 6,
  hintFont: 14,
  hintH: 16,
  hintBottom: 24,
  hintGap: 10,
  gapRatio: 0.05,
  phaseRatio: 0.14,
  batRatio: 0.14
}

function circlePomoMetrics(cap) {
  const p = POMO_CIRCLE
  const digitW = Math.max(1, Math.ceil((FD_MAX_SRC_W * cap) / FD_SRC_H))
  const track = Math.max(1, Math.round(cap * 0.06))
  const dotD = Math.max(2, Math.round(cap * 0.10))
  const dotGap = Math.max(2, Math.round(cap * 0.22))
  const timeRowW = 4 * digitW + dotD + 4 * track
  const phaseFont = Math.max(14, Math.round(cap * p.phaseRatio))
  const phaseLineH = Math.round(phaseFont * 1.25)
  const bat = batteryGeo(Math.max(1, Math.round(cap * p.batRatio)))
  return {
    digitW,
    inkH: Math.max(1, cap - FD_INSET),
    track,
    dotD,
    dotGap,
    colonW: dotD,
    timeRowW,
    phaseFont,
    phaseLineH,
    ...bat
  }
}

export function pomodoroCircleFor(screen) {
  const p = POMO_CIRCLE
  const W = Math.min(screen.w, screen.h)
  const H = Math.max(screen.w, screen.h)
  const hintTop = W - p.hintH - p.hintBottom
  const HINT_W = 170
  let m = null
  let cap = 1
  for (let h = Math.floor(W / 2); h >= 1; h--) {
    const cand = circlePomoMetrics(h)
    const gap = Math.max(6, Math.round(h * p.gapRatio))
    const splitTop = Math.round(W / 2) - 1
    const countTop = splitTop - gap - h
    const timeTop = splitTop + 2 + gap
    const phaseTop = countTop - gap - cand.phaseLineH
    const batTop = timeTop + h + gap
    const batBottom = batTop + cand.batLineH
    const cntHalf = Math.min(circleHalfAt(W, countTop), circleHalfAt(W, countTop + h))
    const tHalf = Math.min(circleHalfAt(W, timeTop), circleHalfAt(W, timeTop + h))
    if (cand.timeRowW / 2 + p.edge > Math.min(cntHalf, tHalf)) continue
    if (phaseTop < 6) continue
    const phaseW = Math.ceil(cand.phaseFont * 6)
    if (!rowFitsCircle(W, phaseTop, cand.phaseLineH, phaseW, p.edgeRow)) continue
    if (!rowFitsCircle(W, batTop, cand.batLineH, cand.batGroupW, p.edgeRow)) continue
    if (batBottom + p.hintGap > hintTop) continue
    if (!rowFitsCircle(W, hintTop, p.hintH, HINT_W, p.edgeRow)) continue
    m = cand
    cap = h
    break
  }
  if (!m) {
    cap = 1
    m = circlePomoMetrics(1)
  }
  const gap = Math.max(6, Math.round(cap * p.gapRatio))
  const splitTop = Math.round(W / 2) - 1
  const countTop = splitTop - gap - cap
  const timeTop = splitTop + 2 + gap
  const phaseTop = countTop - gap - m.phaseLineH
  const batTop = timeTop + cap + gap
  return {
    mode: 'pomodoroCircle',
    W,
    H,
    digitH: cap,
    gap,
    splitTop,
    countTop,
    timeTop,
    phaseTop,
    phaseH: m.phaseLineH,
    phaseFont: m.phaseFont,
    batTop,
    batLeft: Math.round((W - m.batGroupW) / 2),
    hintFont: p.hintFont,
    hintH: p.hintH,
    hintTop,
    hintW: W,
    frames: circleFrames(screen),
    ...m
  }
}

export function buildPomodoroCircle() {
  return pomodoroCircleFor({ w: SCREEN.w, h: SCREEN.h, shape: SCREEN.shape })
}

/** 当前构建目标的圆屏简洁样式几何（非圆屏调用只用于填默认字段，分支不渲染）。 */
export function buildSimpleCircle() {
  return simpleCircleFor({ w: SCREEN.w, h: SCREEN.h, shape: SCREEN.shape })
}

/**
 * 按给定屏幕算几何（导出给单测：各机型都算一遍，不必物化 profile）。
 * @param {{w:number,h:number}} screen 竖屏尺寸
 * @param {number} [drawableH] 可绘制高度（缺省取当前 profile 的 COMPANION.drawableH）
 */
export function layoutFor(screen, drawableH) {
  const dh = drawableH || DRAWABLE_H
  const stripW = Math.min(screen.h, dh)
  const stripH = screen.w
  return stripH >= TALL_STRIP_MIN ? layoutRows(stripW, stripH) : layoutCols(stripW, stripH)
}

/** 当前构建目标（band10 基线 / pro336 物化）的几何 */
export function build() {
  return layoutFor(SCREEN)
}

// 单行绕左上角旋转 90°/270°，等价于把原横屏的 (x,y) 移到竖屏 (stripH-y,x) 或其 180° 镜像。
// 在 REDMI 上把日期、时间、提示分开，避免为整张 466×432 的画布做旋转合成。
export function rotatedRows(g, showSec, flipped = false) {
  const contentH = g.dateRowH + g.rowGap + g.topH
  const dateX = g.stripH - Math.round((g.rowH - contentH) / 2)
  const timeW = showSec ? g.timeRowW : g.timeRowWNoSec
  const timeX = dateX - g.dateRowH - g.rowGap
  const timeY = Math.floor((g.stripW - timeW) / 2)
  const hintX = g.stripH - g.rowH
  if (flipped) {
    return {
      cls: 'turnRow270',
      frameW: g.stripH, frameH: g.stripW,
      dateX: g.stripH - dateX, dateY: g.stripW - g.padL,
      timeX: g.stripH - timeX, timeY: g.stripW - timeY,
      hintX: g.stripH - hintX, hintY: g.stripW
    }
  }
  return {
    cls: 'turnRow',
    frameW: g.stripH, frameH: g.stripW,
    dateX, dateY: g.padL,
    timeX, timeY,
    hintX, hintY: 0
  }
}

export default {
  build, buildFancy, buildPomodoro, buildFancyCircle, buildSimpleCircle, buildPomodoroCircle, layoutFor, fancyFor, pomodoroFor, fancyCircleFor, simpleCircleFor, pomodoroCircleFor, visibleHalfAt, fancyWidths, rotatedRows,
  FD_SRC_W, FD_SRC_H, FD_CAP, FD_INSET, PAD_MIN, PAD_MAX
}
