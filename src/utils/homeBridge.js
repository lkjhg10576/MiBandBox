/**
 * 首页自定义排序同步桥接层（bandbox-home v1）。
 *
 * 设计要点：
 *   - 不进 app.ux 启动路径：由首页（home.ux）与统一接收页（set/transfer.ux）按需 init；
 *   - 全局单例挂在 globalThis.__bbHomeBridge，跨页面 bundle 共享状态与幂等回执缓存；
 *   - disarm() 只摘除当前页面的闭包监听与 layoutApi 引用，防止内存泄漏；
 *   - 保存仅在 g.kv.flush(cb) 确认落盘成功后才返回 ack，写盘失败回滚内存并返回 err；
 *   - 支持重复请求 id 幂等重放、并发 busy 保护、baseRev 冲突回传最新快照、profile 校验；
 *   - 目标日显隐仅读取布尔值 hasToday（不读取、不外发目标日标题/内容/日期）。
 */
import g from './g'
import interconnectUtil from './ic'
import pushInbox from './pushInboxApi'
import layoutFlag from './layoutFlag'
import homeToday from './homeToday'
import homeEvents from './homeEvents'
import homeTools from './homeTools'
import homeProtocol from './homeProtocol'
import { PROFILE, SHAPE, HOME } from '../common/layout.js'

const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

const KEY = '__bbHomeBridge'
const REQ_CACHE_CAP = 16

if (!root[KEY]) {
  root[KEY] = {
    claimed: false,
    apps: [],
    listeners: [],
    getLayoutApi: null,
    writing: false,
    layoutDirty: false,
    reqOrder: [],
    reqCache: Object.create(null)
  }
}

const st = root[KEY]

function reply(json) {
  if (!json) return
  setTimeout(() => {
    try {
      if (!interconnectUtil.isReady()) interconnectUtil.init()
      interconnectUtil.send(json, () => {}, () => {})
    } catch (e) {}
  }, 0)
}

function cacheReq(id, entry) {
  if (!id) return
  if (!st.reqCache[id]) {
    st.reqOrder.push(id)
    while (st.reqOrder.length > REQ_CACHE_CAP) {
      const oldest = st.reqOrder.shift()
      if (oldest) delete st.reqCache[oldest]
    }
  }
  st.reqCache[id] = entry
}

function notifySaved(info) {
  const list = st.listeners.slice()
  for (let i = 0; i < list.length; i++) {
    try {
      list[i](info)
    } catch (e) {}
  }
}

function currentLayoutMode() {
  const api = typeof st.getLayoutApi === 'function' ? st.getLayoutApi() : null
  if (api && api.getHomeLayout && api.isHomeLayoutReady && api.isHomeLayoutReady()) {
    return homeProtocol.normalizeLayoutMode(api.getHomeLayout())
  }
  return homeProtocol.normalizeLayoutMode(g.kv.get('home', 'grid'))
}

function loadSnapshot(cb) {
  g.kv.init(() => {
    if (g.kv.readFailed && g.kv.readFailed()) {
      cb(null, homeProtocol.ERRORS.STORAGE_FAILED)
      return
    }
    homeToday.read((todayAuto) => {
      homeEvents.load((evRes) => {
        homeTools.read((prefs) => {
          const layout = currentLayoutMode()
          const homeStyle = homeProtocol.normalizeHomeStyle(g.kv.get('homeStyle', layout === 'cat' ? 'grid' : layout))
          const lowPerf = g.lowPerf && typeof g.lowPerf.peek === 'function' ? g.lowPerf.peek() : false
          const snap = homeProtocol.buildStateSnapshot({
            profile: PROFILE,
            shape: SHAPE,
            cols: HOME.cols,
            layout,
            homeStyle,
            todayAuto: todayAuto === true,
            hasToday: !!(evRes && evRes.bestHome),
            lowPerf: lowPerf === true,
            catalog: st.apps,
            order: prefs ? prefs.order : [],
            pin: prefs ? prefs.pin : [],
            fav: prefs ? prefs.fav : [],
            hide: prefs ? prefs.hide : []
          })
          cb(snap, '')
        })
      })
    })
  })
}

function cloneMaybeArray(val) {
  return Array.isArray(val) ? val.slice() : val
}

function restoreKvSnapshot(hadOrder, prevOrder, hadHome, prevHome, hadStyle, prevStyle) {
  if (hadOrder) g.kv.set(homeTools.ORDER_KEY, prevOrder)
  else g.kv.remove(homeTools.ORDER_KEY)
  if (hadHome) g.kv.set('home', prevHome)
  else g.kv.remove('home')
  if (hadStyle) g.kv.set('homeStyle', prevStyle)
  else g.kv.remove('homeStyle')
}

function handleGet(msg) {
  loadSnapshot((snap, errReason) => {
    if (!snap) {
      reply(homeProtocol.errMessage(msg.id, errReason || homeProtocol.ERRORS.STORAGE_FAILED))
      return
    }
    reply(homeProtocol.stateMessage(msg.id, snap))
  })
}

function handleSet(msg) {
  const id = msg.id
  const fp = homeProtocol.setFingerprint(msg)
  const cached = st.reqCache[id]
  if (cached) {
    if (cached.fp !== fp) {
      reply(homeProtocol.errMessage(id, homeProtocol.ERRORS.BAD_REQUEST))
      return
    }
    if (cached.status === 'pending') return
    if (cached.reply) reply(cached.reply)
    return
  }
  if (st.writing) {
    reply(homeProtocol.errMessage(id, homeProtocol.ERRORS.BUSY))
    return
  }
  if (typeof msg.profile === 'string' && msg.profile && msg.profile !== PROFILE) {
    loadSnapshot((snap) => {
      reply(homeProtocol.errMessage(id, homeProtocol.ERRORS.PROFILE_MISMATCH, {
        rev: snap ? snap.rev : '',
        state: snap || null
      }))
    })
    return
  }
  if (typeof msg.baseRev !== 'string' || !msg.baseRev) {
    reply(homeProtocol.errMessage(id, homeProtocol.ERRORS.BAD_REQUEST))
    return
  }

  const clearOrder = msg.clearOrder === true
  let nextOrder = null
  if (!clearOrder) {
    const check = homeProtocol.validateOrder(msg.order, st.apps)
    if (!check.ok) {
      reply(homeProtocol.errMessage(id, check.reason))
      return
    }
    nextOrder = check.order
  }

  const applyLayout = msg.applyLayout === true
  let nextLayout = ''
  if (applyLayout) {
    if (typeof msg.layout !== 'string' || !homeProtocol.isAllowedApplyLayout(msg.layout, HOME.cols)) {
      reply(homeProtocol.errMessage(id, homeProtocol.ERRORS.BAD_LAYOUT))
      return
    }
    nextLayout = msg.layout
  }

  st.writing = true
  cacheReq(id, { fp, status: 'pending', reply: '' })

  loadSnapshot((snap, errReason) => {
    if (!snap) {
      st.writing = false
      const errJson = homeProtocol.errMessage(id, errReason || homeProtocol.ERRORS.STORAGE_FAILED)
      cacheReq(id, { fp, status: 'err', reply: errJson })
      reply(errJson)
      return
    }
    if (msg.baseRev !== snap.rev) {
      st.writing = false
      const errJson = homeProtocol.errMessage(id, homeProtocol.ERRORS.CONFLICT, {
        rev: snap.rev,
        state: snap
      })
      cacheReq(id, { fp, status: 'err', reply: errJson })
      reply(errJson)
      return
    }

    const kvData = g.kv.all ? g.kv.all() : {}
    const hadOrder = Object.prototype.hasOwnProperty.call(kvData, homeTools.ORDER_KEY)
    const prevOrder = cloneMaybeArray(kvData[homeTools.ORDER_KEY])
    const hadHome = Object.prototype.hasOwnProperty.call(kvData, 'home')
    const prevHome = kvData.home
    const hadStyle = Object.prototype.hasOwnProperty.call(kvData, 'homeStyle')
    const prevStyle = kvData.homeStyle

    if (clearOrder) g.kv.remove(homeTools.ORDER_KEY)
    else g.kv.set(homeTools.ORDER_KEY, nextOrder)

    if (applyLayout) {
      g.kv.set('home', nextLayout)
      g.kv.set('homeStyle', nextLayout)
    }

    g.kv.flush((ok) => {
      st.writing = false
      if (!ok) {
        restoreKvSnapshot(hadOrder, prevOrder, hadHome, prevHome, hadStyle, prevStyle)
        const errJson = homeProtocol.errMessage(id, homeProtocol.ERRORS.WRITE_FAILED, { rev: snap.rev })
        cacheReq(id, { fp, status: 'err', reply: errJson })
        reply(errJson)
        return
      }

      if (applyLayout) {
        const api = typeof st.getLayoutApi === 'function' ? st.getLayoutApi() : null
        if (api && typeof api.setHomeLayout === 'function') {
          api.setHomeLayout(nextLayout)
          st.layoutDirty = false
        } else {
          st.layoutDirty = true
        }
        layoutFlag.write(nextLayout)
      }

      const updatedSnap = homeProtocol.buildStateSnapshot({
        profile: snap.profile,
        shape: snap.shape,
        cols: snap.cols,
        layout: applyLayout ? nextLayout : snap.layout,
        homeStyle: applyLayout ? nextLayout : snap.homeStyle,
        todayAuto: snap.todayAuto,
        hasToday: snap.hasToday,
        lowPerf: snap.lowPerf,
        catalog: snap.catalog,
        order: clearOrder ? [] : nextOrder,
        pin: snap.pin,
        favCount: snap.favCount,
        hide: snap.hide
      })
      const ackJson = homeProtocol.ackMessage(id, updatedSnap)
      cacheReq(id, { fp, status: 'ack', reply: ackJson })
      reply(ackJson)
      notifySaved({
        state: updatedSnap,
        layoutApplied: applyLayout,
        layout: applyLayout ? nextLayout : snap.layout
      })
    })
  })
}

function handle(raw) {
  const parsed = homeProtocol.parse(raw)
  if (!parsed.ok) {
    if (parsed.reason === homeProtocol.ERRORS.BAD_APP) return
    if (parsed.id || parsed.reason === homeProtocol.ERRORS.BAD_JSON || parsed.reason === homeProtocol.ERRORS.VERSION) {
      reply(homeProtocol.errMessage(parsed.id || '', parsed.reason))
    }
    return
  }
  const msg = parsed.msg
  if (msg.type === homeProtocol.TYPES.GET) handleGet(msg)
  else if (msg.type === homeProtocol.TYPES.SET) handleSet(msg)
}

function release() {
  st.claimed = false
  st.listeners.length = 0
  st.getLayoutApi = null
}

/**
 * 挂载并认领 pushInbox 的 'home' 桶。
 * @param {Object} opts { apps, getLayoutApi?, onSaved? }
 * @returns {Function} 取消当前页面 onSaved 监听的函数
 */
function init(opts) {
  const o = opts || {}
  if (Array.isArray(o.apps) && o.apps.length > 0) {
    st.apps = o.apps
  }
  const layoutGetter = typeof o.getLayoutApi === 'function' ? o.getLayoutApi : null
  if (layoutGetter) {
    st.getLayoutApi = layoutGetter
  }
  const savedFn = typeof o.onSaved === 'function' ? o.onSaved : null
  if (savedFn && st.listeners.indexOf(savedFn) < 0) {
    st.listeners.push(savedFn)
  }
  if (!st.claimed) {
    st.claimed = true
    pushInbox.claim('home', handle, release)
  }
  return () => {
    disarm(savedFn, layoutGetter)
  }
}

/** 离页时只释放本页注册的监听与 layoutApi 引用，避免生命周期交错误清当前可见页。 */
function disarm(onSaved, layoutGetter) {
  if (typeof onSaved === 'function') {
    const idx = st.listeners.indexOf(onSaved)
    if (idx >= 0) st.listeners.splice(idx, 1)
  } else if (arguments.length === 0) {
    st.listeners.length = 0
  }
  if (layoutGetter) {
    if (st.getLayoutApi === layoutGetter) st.getLayoutApi = null
  } else if (arguments.length === 0) {
    st.getLayoutApi = null
  }
}

function consumeLayoutDirty() {
  const d = st.layoutDirty === true
  st.layoutDirty = false
  return d
}

/** 测试辅助：重置全局单例状态。 */
function _resetForTest() {
  st.claimed = false
  st.apps = []
  st.listeners = []
  st.getLayoutApi = null
  st.writing = false
  st.layoutDirty = false
  st.reqOrder = []
  st.reqCache = Object.create(null)
}

const api = { init, disarm, handle, consumeLayoutDirty, _resetForTest }
// 供 set/transfer 等子页经 ./homeBridgeApi 轻量垫片复用同一份实现（避免重复打包 apps/homeTools/homeEvents）。
root.__bbHomeBridgeApi = api

export { init, disarm, handle, consumeLayoutDirty, _resetForTest }
export default api
