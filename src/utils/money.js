// 所有运算以分为单位。直接拆开十进制字符串，不对浮点元数乘 100。
export function cents(value) {
  const m = /^(\d{1,6})(?:\.(\d{0,2}))?$/.exec(String(value))
  if (!m) return null
  return Number(m[1]) * 100 + Number(((m[2] || '') + '00').slice(0, 2))
}

export function money(amount) {
  const n = Math.abs(amount)
  return (amount < 0 ? '-' : '') + Math.floor(n / 100) + '.' + (n % 100 < 10 ? '0' : '') + (n % 100)
}

// 只预览，不修改账本。未设预算时可预览今日累计收支。
export function preview(mode, base, amount) {
  if (mode === 'left') {
    const left = base - amount
    return (left < 0 ? '今日将超 ' : '今日将余 ') + money(Math.abs(left))
  }
  return (mode === 'income' ? '今日收入 ' : '今日支出 ') + money(base + amount)
}
