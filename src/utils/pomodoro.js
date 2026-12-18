// 分钟与轮数都限两位，倒计时始终可复用精美样式的四位数字。
export const LIMIT = 99
export const FOCUS_COLOR = '#FF9F32'
export const REST_COLOR = '#4DA3FF'

export function validValue(value) {
  if (typeof value !== 'string' && typeof value !== 'number') return false
  const n = Number(value)
  return n >= 1 && n <= LIMIT && Math.floor(n) === n
}

/** KV 中的数字和路由传来的字符串使用同一份校验与默认值。 */
export function settings(cfg) {
  const c = cfg || {}
  return {
    focusMin: validValue(c.focusMin) ? Number(c.focusMin) : 25,
    restMin: validValue(c.restMin) ? Number(c.restMin) : 5,
    rounds: validValue(c.rounds) ? Number(c.rounds) : 4
  }
}

/** 一轮 = 专注 + 休息。直接按已过秒数定位，回调延误或恢复前台时不补跑旧阶段。 */
export function phaseAt(plan, elapsedMs) {
  const focus = plan.focusMin * 60
  const cycle = focus + plan.restMin * 60
  const elapsed = Math.max(0, Math.floor(elapsedMs / 1000))
  const round = Math.floor(elapsed / cycle) + 1
  if (round > plan.rounds) {
    return { phase: 'done', round: plan.rounds, seconds: 0 }
  }
  const offset = elapsed % cycle
  const resting = offset >= focus
  return {
    phase: resting ? 'rest' : 'focus',
    round,
    seconds: (resting ? cycle : focus) - offset
  }
}
