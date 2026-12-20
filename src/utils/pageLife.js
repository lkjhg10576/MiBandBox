/**
 * 页面各自编译为独立的 jsc。只保留转发入口，避免每进一个新工具就在
 * 运行时再载入一份生命周期、返回拦截和快照恢复逻辑。
 * app.ux 通过 global → router → pageLifeHost 在首个页面创建前注册实现。
 */
const root = typeof globalThis !== 'undefined' ? globalThis : global

export default function life(options) {
  return root.__bbPageLife.life(options)
}

export function rebalance() {
  root.__bbPageLife.rebalance()
}

export function restore(page, state) {
  root.__bbPageLife.restore(page, state)
}

export function isCurrent(page, gen) {
  return root.__bbPageLife.isCurrent(page, gen)
}

export function current() {
  return root.__bbPageLife.current()
}
