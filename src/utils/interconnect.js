/**
 * 手机端互传通道单例入口：桥接原生能力与全局互联核心。
 *
 * 完整实现只应存在于应用入口（app.ux import 本模块）：求值时把 API 挂到
 * root.__bbICApi，页面 bundle 一律改 import ./ic 轻量垫片转发，避免每个页面
 * 重复打包 interconnectCore + @system.interconnect。状态仍在 root.__bbIC。
 */
import interconnect from '@system.interconnect'
import { createInterconnect } from './interconnectCore'

const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

const util = createInterconnect(interconnect, root)
root.__bbICApi = util

export default util
