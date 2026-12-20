/**
 * 路由封装：统一错误兜底，避免页面出现死路；限制页面栈最大深度，防止深链残留。
 *
 * 深栈（>= MAX_STACK）不再直接丢掉父页：pageLife 抓一份状态胶囊进 navStore，
 * 父页从物理栈销毁但保留在虚拟帧栈里；back() 时用 replace 重建并还原。
 * 正常栈深仍走 router.push/back，返回语义与改造前一致。
 *
 * 失败回滚：原生 push/replace/back 抛错或走 fail 回调时，把虚拟帧栈、胶囊与
 * pending 恢复到动作前，并唤醒被 preNap 卸下的当前页。避免「虚拟栈已变、原生
 * 栈没变」导致的页面/导航状态错位。
 */
import router from '@system.router'
import { rebalance } from './pageLife'
import {
  beginNavigation, endNavigation, markBack, preNap, wakePrevious,
  currentFrame, snapshotCurrent, dispose as disposePage
} from './pageLifeHost'
import navStore from './navStore'

const MAX_STACK = 5

if (typeof globalThis !== 'undefined') globalThis.__bbNav = navStore

function rollback(snap) {
  try {
    navStore.restore(snap)
  } catch (e) {}
  // preNap 可能已卸下当前页；失败路径必须把它唤醒，否则页面停在「加载中」。
  wakePrevious()
  endNavigation()
}

// 原生动作：throw 同步失败，fail 回调异步失败，两条路径都回滚到 snap。
// Vela 官方签名里 back 无参（无 success/fail），保持 no-arg 调用 + throw 兜底；
// push/replace 传 {uri, params, success, fail}。
function runNative(method, payload, snap) {
  try {
    if (method === 'back') {
      router.back()
      return true
    }
    router[method]({
      uri: payload && payload.uri,
      params: (payload && payload.params) || {},
      success: function () {},
      fail: function () { rollback(snap) }
    })
    return true
  } catch (e) {
    rollback(snap)
    return false
  }
}

function push(uri, params, owner) {
  if (!beginNavigation(owner)) return false
  let len = 1
  try {
    if (typeof router.getLength === 'function') len = router.getLength()
  } catch (e) {}

  const snap = navStore.backup()
  try {
    if (len >= MAX_STACK) {
      const frame = currentFrame()
      const state = frame ? snapshotCurrent() : null
      try {
        navStore.freezeCurrent(state)
      } catch (e) {}
      navStore.pushFrame(uri, params)
      preNap(len)
      if (!runNative('replace', { uri, params }, snap)) return false
      rebalance()
      return true
    }

    navStore.pushFrame(uri, params)
    // 传原生栈深：栈深 <3 不睡，首页/一级页保持 UI 树，返回免整树重建
    //（真机重建比返回转场慢，会先黑屏一瞬再亮起——2026-11-28 报障）
    preNap(len)
    if (!runNative('push', { uri, params }, snap)) return false
    rebalance()
    return true
  } catch (e) {
    rollback(snap)
    return false
  }
}

function replace(uri, params, owner) {
  if (!beginNavigation(owner)) return false
  const snap = navStore.backup()
  try {
    navStore.replaceFrame(uri, params)
    if (!runNative('replace', { uri, params }, snap)) return false
  } catch (e) {
    rollback(snap)
    return false
  }
  rebalance()
  return true
}

function back(owner) {
  if (!beginNavigation(owner)) return false
  markBack()
  // 栈深=1 时（直接落到非首页的入口场景）router.back() 静默无响应，兜底回首页；
  // getLength 探测失败就退回普通 back，不影响原行为
  let len = 0
  try {
    if (typeof router.getLength === 'function') len = router.getLength()
  } catch (e) {}
  if (len === 1) {
    return replaceHome()
  }

  const snap = navStore.backup()
  const parent = navStore.previous()
  if (parent && parent.frozen) {
    try {
      navStore.setPending(parent)
      navStore.popFrame()
      navStore.thaw(parent)
      if (!runNative('replace', { uri: parent.route, params: parent.params }, snap)) return false
    } catch (e) {
      rollback(snap)
      return false
    }
    rebalance()
    return true
  }

  try {
    navStore.popFrame()
    if (!runNative('back', null, snap)) return false
  } catch (e) {
    rollback(snap)
    return false
  }
  rebalance()
  return true
}

function home(owner) {
  if (!beginNavigation(owner)) return false
  return replaceHome()
}

function replaceHome() {
  const snap = navStore.backup()
  try {
    navStore.reset('/pages/home')
    if (!runNative('replace', { uri: '/pages/home', params: {} }, snap)) return false
  } catch (e) {
    rollback(snap)
    return false
  }
  rebalance()
  return true
}

function length() {
  try {
    if (typeof router.getLength === 'function') return router.getLength()
  } catch (e) {}
  return 1
}

function dispose() {
  disposePage()
  navStore.dispose()
}

export default { push, replace, back, home, length, dispose }
