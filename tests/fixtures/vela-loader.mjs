// 测试只替换 @system 原生入口，应用内模块使用真实源码。
// 每个系统服务各有一个共享对象，具体行为由测试注入。
export function resolve(name, context, next) {
  if (name.startsWith('@system.')) {
    const url = 'data:text/javascript,' + encodeURIComponent('export default {}') + '#' + name
    return { shortCircuit: true, url }
  }
  if (name.startsWith('.') && !/\.\w+$/.test(name)) return next(name + '.js', context)
  return next(name, context)
}
