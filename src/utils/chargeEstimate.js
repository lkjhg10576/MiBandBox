/**
 * 桌面伴侣充电预计：型号 → 电池容量 → 0.5W 匀速充电预计充满分钟数。
 *
 * 口径：
 *   - 电池容量表按官方规格页（mAh）整理；型号/产品代号/产品编码都写进别名，
 *     `capacityForModel` 用「规范化后最长别名命中」匹配（变体长名优先于基础名，
 *     例如 Xiaomi Watch S4 Sport 不会被 Xiaomi Watch S4 抢走）。
 *   - 充电功率取 0.5W 恒功率、单节锂聚合物标称电压 3.8V：
 *       每分钟充入能量 = 0.5W × (1/60)h = 1/120 Wh
 *       电池总能量 = capacity(mAh)/1000 × 3.8V Wh
 *       充满全程分钟 = capacity × 3.8 / 0.5 / 1000 × 60 = capacity × 0.456
 *     当前剩余比例 (100 − level)% 对应预计分钟 = round(capacity × 0.456 × (100 − level) / 100)，
 *     不足 1 分钟按 1 分钟（精确到 1 分钟）；level ≥ 100 视为「已满」。
 *   - 显示文案统一为分钟数「N分」（精确到 1 分钟；电池容量上限 815mAh 即满电全程
 *     372 分，三位数封顶），最长样张取「888分」供布局预留宽度。
 */

/** 电芯标称电压（V）与充电功率（W） */
export const CELL_VOLTAGE = 3.8
export const CHARGE_POWER_W = 0.5

/** 满电全程分钟 / 1mAh = VOLTAGE / POWER * 60 / 1000 = 0.456 */
export const FULL_MIN_PER_MAH = (CELL_VOLTAGE / CHARGE_POWER_W) * 60 / 1000

/** 布局预留的宽度样张（上界：单个小时数字 + 两位分钟 + 时/分） */
export const CHARGE_SAMPLE = '888分'

/**
 * 机型电池容量表（mAh）。只有官方规格页能确认的条目才收录；
 * 未知机型返回 0（不显示预计时间，但仍可按充电状态变绿）。
 * 别名匹配：规范化（小写、去空格与常见分隔符）后「包含」命中，最长别名优先。
 */
const MODELS = [
  // ---- 小米手环 ----
  {
    capacity: 233,
    aliases: [
      '小米手环 9', '小米手环9', 'Xiaomi Smart Band 9', 'Mi Smart Band 9', 'Mi Band 9', 'Smart Band 9',
      'n66cn', 'M2345B1', 'M2346B1'
    ]
  },
  {
    capacity: 350,
    aliases: [
      '小米手环 9 Pro', '小米手环9 Pro', '小米手环9Pro', 'Xiaomi Smart Band 9 Pro', 'Mi Smart Band 9 Pro',
      'Mi Band 9 Pro', 'n67cn', 'M2402B1'
    ]
  },
  {
    capacity: 233,
    aliases: [
      '小米手环 10', '小米手环10', 'Xiaomi Smart Band 10', 'Mi Smart Band 10', 'Mi Band 10',
      'o66cn', 'o66lj', 'o66tc', 'M2458B1', 'M2459B1'
    ]
  },
  {
    capacity: 350,
    aliases: [
      '小米手环 10 Pro', '小米手环10 Pro', '小米手环10Pro', 'Xiaomi Smart Band 10 Pro',
      'Mi Smart Band 10 Pro', 'Mi Band 10 Pro', 'p67cn', 'p67tc', 'M2552B1', 'M2553B1'
    ]
  },
  {
    capacity: 233,
    aliases: [
      '小米手环 11', '小米手环11', 'Xiaomi Smart Band 11', 'Mi Smart Band 11', 'Mi Band 11',
      'q66nfc', 'q66u', 'q66ys', 'q66tc', 'M2616B1', 'M2617B1'
    ]
  },
  // ---- REDMI Watch ----
  {
    capacity: 470,
    aliases: [
      'REDMI Watch 5 Active', 'Redmi Watch 5 Active', '红米手表 5 活力版'
    ]
  },
  {
    capacity: 550,
    aliases: [
      'REDMI Watch 5', 'Redmi Watch 5', '红米手表 5', '红米手表5', 'o65', 'M2427W1', 'M2428W1'
    ]
  },
  {
    capacity: 470,
    aliases: [
      'REDMI Watch 6 活力版', 'Redmi Watch 6 Active', '红米手表 6 活力版', 'q65acn'
    ]
  },
  {
    capacity: 550,
    aliases: [
      'REDMI Watch 6', 'Redmi Watch 6', '红米手表 6', '红米手表6', 'p65', 'M2523W1'
    ]
  },
  // ---- 小米手表 S 系列 ----
  {
    capacity: 486,
    aliases: [
      'Xiaomi Watch S3', 'Mi Watch S3', '小米手表 S3', 'n62', 'n62car', 'n62cg', 'M2323W1'
    ]
  },
  {
    capacity: 320,
    aliases: [
      'Xiaomi Watch S4 41mm', 'Xiaomi Watch S4 41', '小米手表 S4 41mm', '小米手表S4 41', 'o63'
    ]
  },
  {
    capacity: 586,
    aliases: [
      'Xiaomi Watch S4 Sport', 'Mi Watch S4 Sport', '小米手表 S4 Sport', 'n62s', 'M2426W1'
    ]
  },
  {
    capacity: 486,
    aliases: [
      'Xiaomi Watch S4 eSIM', 'Xiaomi Watch S4', 'Mi Watch S4', '小米手表 S4', 'o62lte', 'o62m', 'M2425W1'
    ]
  },
  {
    capacity: 590,
    aliases: [
      'Xiaomi Watch S5 41mm', 'Xiaomi Watch S5 41', '小米手表 S5 41mm', '小米手表S5 41', 'M2531W1'
    ]
  },
  {
    capacity: 815,
    aliases: [
      'Xiaomi Watch S5 46mm', 'Xiaomi Watch S5 46', '小米手表 S5 46mm', '小米手表S5 46', 'p62', 'M2530W1'
    ]
  },
  {
    capacity: 815,
    aliases: [
      'Xiaomi Watch S5', 'Mi Watch S5', '小米手表 S5', 'q63'
    ]
  }
]

/** 规范化：小写 + 去掉空白与常见分隔符/括号（保留中文与字母数字）。 */
export function normalizeModel(text) {
  return String(text == null ? '' : text)
    .toLowerCase()
    .replace(/[\s\-_/\\()（）·.]+/g, '')
}

/** 展开并按别名长度降序排列的匹配表（长别名优先，变体抢在基础名之前）。 */
const ALIASES = (() => {
  const out = []
  for (let i = 0; i < MODELS.length; i++) {
    const m = MODELS[i]
    for (let j = 0; j < m.aliases.length; j++) {
      const a = normalizeModel(m.aliases[j])
      if (a.length >= 3) out.push({ alias: a, capacity: m.capacity })
    }
  }
  out.sort((x, y) => y.alias.length - x.alias.length)
  return out
})()

/**
 * 根据 device.getInfo 返回的型号数据匹配电池容量（mAh）。
 * @param {string|string[]} info 型号字符串或多个候选字段（model / product / brand 等）
 * @returns {number} 匹配到的容量（mAh），未知返回 0
 */
export function capacityForModel(info) {
  const parts = Array.isArray(info) ? info : [info]
  let text = ''
  for (let i = 0; i < parts.length; i++) {
    if (parts[i] != null) text += ' ' + parts[i]
  }
  const norm = normalizeModel(text)
  if (!norm) return 0
  for (let i = 0; i < ALIASES.length; i++) {
    if (norm.indexOf(ALIASES[i].alias) >= 0) return ALIASES[i].capacity
  }
  return 0
}

/** 0.5W 匀速充电从 level% 到充满的预计分钟数（四舍五入到 1 分钟，最少 1 分钟）。 */
export function estimateMinutes(level, capacity) {
  const lv = Number(level)
  const cap = Number(capacity)
  if (!(cap > 0) || !(lv >= 0) || lv >= 100) return 0
  const minutes = Math.round(cap * FULL_MIN_PER_MAH * (100 - lv) / 100)
  return minutes < 1 ? 1 : minutes
}

/** 分钟数 → 显示文本：「N分」（精确到 1 分钟）。 */
export function formatMinutes(minutes) {
  const m = Math.max(0, Math.round(Number(minutes) || 0))
  return m + '分'
}

/**
 * 充电文案：未充电 / 未知容量返回空串；100% 返回「已满」；其余为预计剩余分钟。
 * @param {number} level 当前电量（0..100）
 * @param {boolean} charging 是否正在充电
 * @param {number} capacity 电池容量（mAh，0 表示未匹配）
 */
export function chargeText(level, charging, capacity) {
  if (!charging || !(Number(capacity) > 0)) return ''
  const lv = Number(level)
  if (!(lv >= 0)) return ''
  if (lv >= 100) return '已满'
  return formatMinutes(estimateMinutes(lv, capacity))
}

export default {
  CELL_VOLTAGE,
  CHARGE_POWER_W,
  FULL_MIN_PER_MAH,
  CHARGE_SAMPLE,
  normalizeModel,
  capacityForModel,
  estimateMinutes,
  formatMinutes,
  chargeText
}
