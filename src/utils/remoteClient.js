/**
 * BandBox 遥控会话与状态客户端（纯 JS，QuickJS 兼容，零 @system.* 依赖）。
 *
 * 供 `pages/remote`（触屏器）与 `pages/quickctl`（快捷控制）共用：
 * - 进页自动发送 v2 hello 协商能力，兼容旧版伴侣（自动回落 v1 五键模式）
 * - 多指令并发回执表按 id 索引（绝不因连发而覆盖先发指令的追踪）
 * - 区分 received / running / completed / sent / cancelled / failed 与 runId 进度
 * - 快捷控制分页缓存按 group + page + configVersion 索引，版本变化自动失效
 * - 追踪进行中的触控手势；转屏 / 布局变化时立即取消并通知上层拒发
 * - 离页 stop() 后严禁继续发送任何指令，清理全部定时器与订阅
 *
 * 注意：保持 QuickJS 兼容，只使用循环与 indexOf。
 */
import defaultProtocol from './remoteProtocol.js'
import defaultPager from './pager.js'

export const DEFAULT_ACK_TIMEOUT_MS = 2000
export const DEFAULT_HELLO_TIMEOUT_MS = 1500
export const DEFAULT_RUNNING_TIMEOUT_MS = 15000
export const MAX_PENDING_ENTRIES = 24
export const LEGACY_HINT = '旧版伴侣，仅支持五键'

export const QUICK_GROUP_LABELS = {
  all: '全部',
  common: '常用',
  media: '媒体',
  tools: '工具',
  apps: '应用'
}

export const QUICK_STATUS_LABELS = {
  ready: '可执行',
  unknown: '未知',
  disabled: '已禁用',
  unavailable: '不可用',
  'permission-missing': '缺权限',
  'api-unsupported': '不支持',
  busy: '忙',
  on: '已开启',
  off: '已关闭'
}

export const GESTURE_LABELS = {
  tap: '单击',
  double_tap: '双击',
  long_press: '长按',
  swipe: '滑动',
  drag: '拖动',
  pinch_in: '缩小',
  pinch_out: '放大'
}

export const GESTURE_LIST = [
  'tap',
  'double_tap',
  'long_press',
  'swipe',
  'drag',
  'pinch_out',
  'pinch_in'
]

export function linkText(link) {
  if (link === 'connected') return '已连接'
  if (link === 'silent') return '手机未响应'
  return '等待手机连接'
}

export function topDirText(topDir) {
  if (topDir === 'right') return '→右'
  if (topDir === 'bottom') return '↓下'
  if (topDir === 'left') return '←左'
  return '↑上'
}

export function quickGroupLabel(group) {
  return QUICK_GROUP_LABELS[group] || '常用'
}

export function quickStatusText(item) {
  if (!item) return '未知'
  if (item.running) return '执行中'
  if (item.status === 'ready') return item.confirm ? '需确认' : '可执行'
  return QUICK_STATUS_LABELS[item.status] || '未知'
}

export function quickItemBlockedReason(item, proto) {
  const p = proto || defaultProtocol
  if (!item) return ''
  const s = item.status
  if (s === 'disabled') return p.ERROR_TEXT.disabled || '已禁用'
  if (s === 'unavailable') return p.ERROR_TEXT['app-unavailable'] || '不可用'
  if (s === 'permission-missing') return p.ERROR_TEXT['permission-missing'] || '缺权限'
  if (s === 'api-unsupported') return p.ERROR_TEXT['api-unsupported'] || '不支持'
  if (s === 'busy') return p.ERROR_TEXT.busy || '忙'
  return ''
}

export function receiptText(state, reason, note, proto) {
  const p = proto || defaultProtocol
  if (note && typeof note === 'string') return note
  if (reason && reason === p.REASONS.NO_PLAYER) return '已发出(无播放器确认)'
  if (state === p.STATES.FAILED || state === p.STATES.CANCELLED) {
    if (reason && p.ERROR_TEXT[reason]) return p.ERROR_TEXT[reason]
    return p.STATE_TEXT[state] || '执行失败'
  }
  if (state === p.STATES.COMPLETED && reason && p.ERROR_TEXT[reason]) {
    return p.ERROR_TEXT[reason]
  }
  if (state && p.STATE_TEXT[state]) return p.STATE_TEXT[state]
  if (reason && p.ERROR_TEXT[reason]) return p.ERROR_TEXT[reason]
  return '已执行'
}

function cacheKeyOf(group, page) {
  return String(group || 'common') + ':' + String(page || 1)
}

function hasKey(obj, key) {
  return Object.prototype.hasOwnProperty.call(obj, key)
}

function countKeys(obj) {
  let n = 0
  for (const k in obj) {
    if (hasKey(obj, k)) n += 1
  }
  return n
}

function cloneCaps(src) {
  if (!src) return null
  return {
    pv: src.pv,
    feats: Array.isArray(src.feats) ? src.feats.slice() : [],
    w: src.w,
    h: src.h,
    rot: src.rot,
    lv: src.lv,
    cv: src.cv,
    a11y: src.a11y,
    screenAllowed: src.screenAllowed,
    rec: src.rec,
    torch: src.torch,
    activeRunId: src.activeRunId || '',
    ring: !!src.ring,
    quickCount: src.quickCount
  }
}

export function createRemoteClient(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const ic = o.ic || null
  const proto = o.protocol || defaultProtocol
  const nowFn = typeof o.now === 'function' ? o.now : Date.now
  const setTimer = typeof o.setTimeout === 'function' ? o.setTimeout : setTimeout
  const clearTimer = typeof o.clearTimeout === 'function' ? o.clearTimeout : clearTimeout
  const ackTimeoutMs = typeof o.ackTimeoutMs === 'number' && o.ackTimeoutMs > 0
    ? o.ackTimeoutMs : DEFAULT_ACK_TIMEOUT_MS
  const helloTimeoutMs = typeof o.helloTimeoutMs === 'number' && o.helloTimeoutMs > 0
    ? o.helloTimeoutMs : DEFAULT_HELLO_TIMEOUT_MS
  const runningTimeoutMs = typeof o.runningTimeoutMs === 'number' && o.runningTimeoutMs > 0
    ? o.runningTimeoutMs : DEFAULT_RUNNING_TIMEOUT_MS
  const clientName = typeof o.clientName === 'string' && o.clientName.length > 0
    ? o.clientName : 'watch'
  const onEvent = typeof o.onEvent === 'function' ? o.onEvent : null

  let active = false
  let link = 'waiting'
  let protoMode = 'unknown' // 'unknown' | 'v2' | 'v1'
  let caps = null
  let seq = 0
  let activeRunId = ''
  let ringPlaying = false
  let activeGesture = null // { lv, rot, startedAt }
  let pending = {}
  let qCache = {}
  let qCacheCv = null
  let msgUnsub = null
  let statusUnsub = null
  let helloTimer = null
  let v1Notified = false

  function emit(evt) {
    if (onEvent) onEvent(evt)
  }

  function setLink(next) {
    if (link === next) return
    link = next
    emit({ type: 'link', link: link })
  }

  function clearHelloTimer() {
    if (helloTimer != null) {
      clearTimer(helloTimer)
      helloTimer = null
    }
  }

  function clearEntryTimer(entry) {
    if (entry && entry.timer != null) {
      clearTimer(entry.timer)
      entry.timer = null
    }
  }

  function clearAllPending() {
    for (const id in pending) {
      if (hasKey(pending, id)) {
        clearEntryTimer(pending[id])
        delete pending[id]
      }
    }
  }

  function prunePending() {
    while (countKeys(pending) >= MAX_PENDING_ENTRIES) {
      let oldestId = null
      let oldestAt = Infinity
      for (const id in pending) {
        if (hasKey(pending, id) && pending[id].createdAt < oldestAt) {
          oldestAt = pending[id].createdAt
          oldestId = id
        }
      }
      if (!oldestId) break
      clearEntryTimer(pending[oldestId])
      delete pending[oldestId]
    }
  }

  function armPendingTimer(id, ms) {
    const entry = pending[id]
    if (!entry) return
    clearEntryTimer(entry)
    entry.timer = setTimer(() => {
      entry.timer = null
      if (!active || !hasKey(pending, id)) return
      const expired = pending[id]
      delete pending[id]
      if (expired.kind !== 'stop' && expired.kind !== 'hello') {
        setLink('silent')
      }
      emit({
        type: 'timeout',
        id: id,
        kind: expired.kind,
        op: expired.op || '',
        action: expired.action || '',
        actionId: expired.actionId || ''
      })
    }, ms)
  }

  function trackPending(info, timeoutMs) {
    prunePending()
    const entry = {
      id: info.id,
      kind: info.kind,
      op: info.op || '',
      action: info.action || '',
      actionId: info.actionId || '',
      group: info.group || '',
      page: info.page || 1,
      runId: info.runId || '',
      state: 'sent',
      createdAt: nowFn(),
      timer: null
    }
    pending[info.id] = entry
    armPendingTimer(info.id, timeoutMs || ackTimeoutMs)
    return entry
  }

  function setLegacyMode(notifyFallback) {
    clearHelloTimer()
    const changed = protoMode !== 'v1'
    protoMode = 'v1'
    if (changed) {
      emit({ type: 'caps', caps: null, mode: 'v1' })
    }
    if (notifyFallback && !v1Notified) {
      v1Notified = true
      emit({ type: 'v1_fallback', message: LEGACY_HINT })
    }
  }

  function clearQCache() {
    qCache = {}
    qCacheCv = caps && typeof caps.cv === 'number' ? caps.cv : null
  }

  function hasFeature(feat) {
    if (protoMode !== 'v2' || !caps || !Array.isArray(caps.feats)) return false
    return caps.feats.indexOf(feat) >= 0
  }

  function cancelGesture(reason) {
    if (!activeGesture) return false
    activeGesture = null
    emit({ type: 'gesture_cancelled', reason: reason || 'cancelled' })
    return true
  }

  function ensureIcReady() {
    if (!ic) return false
    if (!ic.isReady()) ic.init()
    return ic.isReady()
  }

  function sendRaw(frame, onSendFail) {
    if (!active || !ic) return false
    if (!ensureIcReady()) return false
    return !!ic.send(
      frame,
      () => {},
      () => {
        if (active && onSendFail) onSendFail()
      }
    )
  }

  function armHelloTimeout() {
    clearHelloTimer()
    helloTimer = setTimer(() => {
      helloTimer = null
      if (!active) return
      // 只有通道已连上却一直没回 v2 caps，才降级为旧版伴侣 v1 模式
      if (protoMode === 'unknown' && link === 'connected') {
        setLegacyMode(true)
      }
    }, helloTimeoutMs)
  }

  function sendHello() {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    const id = proto.makeId('hl')
    const frame = proto.encodeHello({
      id: id,
      client: clientName,
      maxV: proto.VERSION_V2,
      feats: proto.FEATURE_LIST,
      ts: nowFn()
    })
    if (!frame) return { ok: false, reason: 'encode-failed', text: '指令编码失败' }
    const sent = sendRaw(frame, () => {
      delete pending[id]
      emit({ type: 'send_fail', id: id, kind: 'hello', text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    if (protoMode === 'unknown') armHelloTimeout()
    return { ok: true, id: id }
  }

  function start() {
    active = true
    if (ic) {
      if (!ic.isReady()) ic.init()
      if (!msgUnsub) {
        msgUnsub = ic.onMessage((text) => {
          handleMessage(text)
        })
      }
      if (!statusUnsub) {
        statusUnsub = ic.onStatus((s) => {
          if (!active) return
          if (s === 1) {
            const wasWaiting = link === 'waiting'
            setLink('connected')
            if (wasWaiting && protoMode === 'unknown') {
              sendHello()
            }
          }
        })
      }
      if (ic.getLinkState && ic.getLinkState() === 1 && link === 'waiting') {
        setLink('connected')
      }
    }
    sendHello()
  }

  function stop() {
    active = false
    cancelGesture('page-leave')
    clearHelloTimer()
    clearAllPending()
    if (msgUnsub) {
      try { msgUnsub() } catch (e) {}
      msgUnsub = null
    }
    if (statusUnsub) {
      try { statusUnsub() } catch (e) {}
      statusUnsub = null
    }
    if (ic && ic.clearLastMessage) {
      try { ic.clearLastMessage() } catch (e) {}
    }
  }

  function checkLegacyForV2() {
    if (protoMode === 'v1') {
      emit({ type: 'v1_fallback', message: LEGACY_HINT })
      return { ok: false, reason: 'legacy-companion', text: LEGACY_HINT }
    }
    return null
  }

  function sendKey(action) {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    seq = proto.nextSeq(seq)
    const id = proto.makeId()
    const frame = proto.encodeCmd(action, seq, { id: id, ts: nowFn() })
    if (!frame) return { ok: false, reason: 'encode-failed', text: '指令编码失败' }
    const sent = sendRaw(frame, () => {
      const entry = pending[id]
      if (entry) {
        clearEntryTimer(entry)
        delete pending[id]
      }
      emit({ type: 'send_fail', id: id, kind: 'cmd', action: action, text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    trackPending({ id: id, kind: 'cmd', action: action }, ackTimeoutMs)
    return { ok: true, id: id }
  }

  function beginGesture() {
    if (!active || !caps) {
      activeGesture = null
      return false
    }
    activeGesture = {
      lv: caps.lv,
      rot: caps.rot,
      startedAt: nowFn()
    }
    return true
  }

  function canCommitGesture() {
    if (!active || !activeGesture || !caps) return false
    if (caps.lv !== activeGesture.lv || caps.rot !== activeGesture.rot) {
      cancelGesture('stale-layout')
      return false
    }
    return true
  }

  function sendTouch(params) {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    const leg = checkLegacyForV2()
    if (leg) return leg
    if (protoMode !== 'v2' || !caps) {
      return { ok: false, reason: 'no-caps', text: '等待手机屏幕信息' }
    }
    if (!hasFeature(proto.FEATURES.TOUCH)) {
      emit({ type: 'v1_fallback', message: LEGACY_HINT })
      return { ok: false, reason: 'legacy-companion', text: LEGACY_HINT }
    }
    if (caps.rec) {
      return { ok: false, reason: proto.REASONS.RECORDING_ACTIVE, text: proto.ERROR_TEXT['recording-active'] }
    }
    if (!params || typeof params !== 'object') {
      return { ok: false, reason: 'bad-params', text: '触控参数无效' }
    }
    const lv = typeof params.lv === 'number' ? params.lv : caps.lv
    const rot = typeof params.rot === 'number' ? params.rot : caps.rot
    if (lv !== caps.lv || rot !== caps.rot) {
      cancelGesture('stale-layout')
      return { ok: false, reason: proto.REASONS.STALE_LAYOUT, text: proto.ERROR_TEXT['stale-layout'] }
    }
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    seq = proto.nextSeq(seq)
    const id = proto.makeId('tc')
    const touchPayload = {
      op: params.op,
      lv: lv,
      rot: rot,
      x: params.x,
      y: params.y
    }
    if (params.path != null) touchPayload.path = params.path
    if (params.dur != null) touchPayload.dur = params.dur
    if (params.hold != null) touchPayload.hold = params.hold
    if (params.scale != null) touchPayload.scale = params.scale
    const frame = proto.encodeTouch(touchPayload, seq, { id: id, ts: nowFn() })
    if (!frame) return { ok: false, reason: proto.REASONS.OUT_OF_BOUNDS, text: proto.ERROR_TEXT['out-of-bounds'] }
    const sent = sendRaw(frame, () => {
      const entry = pending[id]
      if (entry) {
        clearEntryTimer(entry)
        delete pending[id]
      }
      emit({ type: 'send_fail', id: id, kind: 'touch', op: params.op, text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    activeGesture = null
    trackPending({ id: id, kind: 'touch', op: params.op }, ackTimeoutMs)
    return { ok: true, id: id }
  }

  function getCachedQPage(group, page) {
    if (!caps || typeof caps.cv !== 'number') return null
    if (qCacheCv !== caps.cv) return null
    const key = cacheKeyOf(group, page)
    return hasKey(qCache, key) ? qCache[key] : null
  }

  function requestQPage(group, page, reqOpts) {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    const leg = checkLegacyForV2()
    if (leg) return leg
    if (protoMode !== 'v2' || !caps) {
      return { ok: false, reason: 'no-caps', text: '等待手机信息' }
    }
    if (!hasFeature(proto.FEATURES.QUICK)) {
      emit({ type: 'v1_fallback', message: LEGACY_HINT })
      return { ok: false, reason: 'legacy-companion', text: LEGACY_HINT }
    }
    const gName = group || proto.QUICK_GROUPS.COMMON
    const pNum = typeof page === 'number' && page >= 1 ? Math.floor(page) : 1
    const force = !!(reqOpts && reqOpts.force)
    if (!force) {
      const hit = getCachedQPage(gName, pNum)
      if (hit) {
        emit({ type: 'qpage', qpage: hit, cached: true })
        return { ok: true, cached: true, qpage: hit }
      }
    }
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    const id = proto.makeId('ql')
    const frame = proto.encodeQList(
      {
        group: gName,
        page: pNum,
        size: defaultPager.SIZE,
        cv: caps.cv
      },
      { id: id, ts: nowFn() }
    )
    if (!frame) return { ok: false, reason: 'encode-failed', text: '请求编码失败' }
    const sent = sendRaw(frame, () => {
      const entry = pending[id]
      if (entry) {
        clearEntryTimer(entry)
        delete pending[id]
      }
      emit({ type: 'send_fail', id: id, kind: 'qlist', text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    trackPending({ id: id, kind: 'qlist', group: gName, page: pNum }, ackTimeoutMs)
    return { ok: true, cached: false, id: id }
  }

  function sendQExec(actionId, execOpts) {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    const leg = checkLegacyForV2()
    if (leg) return leg
    if (protoMode !== 'v2' || !caps) {
      return { ok: false, reason: 'no-caps', text: '等待手机信息' }
    }
    if (!hasFeature(proto.FEATURES.QUICK)) {
      emit({ type: 'v1_fallback', message: LEGACY_HINT })
      return { ok: false, reason: 'legacy-companion', text: LEGACY_HINT }
    }
    if (caps.rec) {
      return { ok: false, reason: proto.REASONS.RECORDING_ACTIVE, text: proto.ERROR_TEXT['recording-active'] }
    }
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    const eo = execOpts && typeof execOpts === 'object' ? execOpts : {}
    seq = proto.nextSeq(seq)
    const id = proto.makeId('qx')
    const frame = proto.encodeQExec(actionId, seq, {
      id: id,
      cv: eo.cv != null ? eo.cv : caps.cv,
      confirmed: eo.confirmed === true,
      token: eo.token,
      runId: eo.runId,
      ts: nowFn()
    })
    if (!frame) return { ok: false, reason: 'encode-failed', text: '指令编码失败' }
    const sent = sendRaw(frame, () => {
      const entry = pending[id]
      if (entry) {
        clearEntryTimer(entry)
        delete pending[id]
      }
      emit({ type: 'send_fail', id: id, kind: 'qexec', actionId: actionId, text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    trackPending({ id: id, kind: 'qexec', actionId: actionId, runId: eo.runId || '' }, ackTimeoutMs)
    return { ok: true, id: id }
  }

  function sendStop(target, runId) {
    if (!active) return { ok: false, reason: 'inactive', text: '页面已退出' }
    const leg = checkLegacyForV2()
    if (leg) return leg
    if (!ensureIcReady()) return { ok: false, reason: 'disconnected', text: '手机未连接' }
    const tgt = target || proto.STOP_TARGETS.ALL
    const useRunId = typeof runId === 'string' && runId.length > 0
      ? runId
      : (tgt === proto.STOP_TARGETS.MACRO ? activeRunId : '')
    const id = proto.makeId('sp')
    const frame = proto.encodeStop({
      id: id,
      target: tgt,
      runId: useRunId,
      ts: nowFn()
    })
    if (!frame) return { ok: false, reason: 'encode-failed', text: '停止指令无效' }
    const sent = sendRaw(frame, () => {
      const entry = pending[id]
      if (entry) {
        clearEntryTimer(entry)
        delete pending[id]
      }
      emit({ type: 'send_fail', id: id, kind: 'stop', text: '发送失败' })
    })
    if (!sent) return { ok: false, reason: 'send-failed', text: '发送失败' }
    trackPending({ id: id, kind: 'stop', runId: useRunId }, ackTimeoutMs)
    return { ok: true, id: id }
  }

  function handleMessage(text) {
    if (!text) return
    const p = proto.parseAny(text)
    if (!p.ok) return
    if (link === 'waiting') setLink('connected')

    if (p.v === proto.VERSION && p.type === proto.TYPES.ACK) {
      const ack = proto.validateAck(p.msg)
      if (!ack.ok) return
      setLink('connected')
      if (protoMode === 'unknown') {
        setLegacyMode(true)
      }
      const entry = hasKey(pending, ack.id) ? pending[ack.id] : null
      if (!entry) return
      clearEntryTimer(entry)
      delete pending[ack.id]
      const reason = ack.reason || ''
      emit({
        type: 'receipt',
        id: ack.id,
        kind: 'ack',
        state: ack.passed ? proto.STATES.COMPLETED : proto.STATES.FAILED,
        ok: ack.passed,
        reason: reason,
        text: ack.passed ? '已执行' : (proto.ERROR_TEXT[reason] || '执行失败'),
        action: entry.action || '',
        op: entry.op || '',
        actionId: entry.actionId || '',
        runId: '',
        step: null,
        steps: null,
        token: '',
        note: ''
      })
      return
    }

    if (p.v !== proto.VERSION_V2) return

    if (p.type === proto.TYPES.CAPS) {
      const c = proto.validateCaps(p.msg)
      if (!c.ok) return
      clearHelloTimer()
      const prevLv = caps ? caps.lv : null
      const prevRot = caps ? caps.rot : null
      const prevCv = caps ? caps.cv : null
      const layoutChanged = prevLv !== null && c.lv !== prevLv
      const rotationChanged = prevRot !== null && c.rot !== prevRot
      const configChanged = prevCv !== null && c.cv !== prevCv
      protoMode = 'v2'
      v1Notified = false
      caps = {
        pv: c.pv,
        feats: c.feats.slice(),
        w: c.w,
        h: c.h,
        rot: c.rot,
        lv: c.lv,
        cv: c.cv,
        a11y: c.a11y,
        screenAllowed: c.screenAllowed,
        rec: c.rec,
        torch: c.torch,
        activeRunId: c.activeRunId || '',
        ring: ringPlaying,
        quickCount: c.quickCount
      }
      activeRunId = caps.activeRunId
      if (configChanged) clearQCache()
      if (qCacheCv === null) qCacheCv = c.cv
      setLink('connected')
      if (layoutChanged || rotationChanged) cancelGesture('stale-layout')
      emit({
        type: 'caps',
        caps: cloneCaps(caps),
        mode: 'v2',
        layoutChanged: layoutChanged,
        rotationChanged: rotationChanged,
        configChanged: configChanged
      })
      return
    }

    if (p.type === proto.TYPES.STATUS) {
      const st = proto.validateStatus(p.msg)
      if (!st.ok) return
      clearHelloTimer()
      protoMode = 'v2'
      const prevLv = caps ? caps.lv : null
      const prevRot = caps ? caps.rot : null
      const prevCv = caps ? caps.cv : null
      if (!caps) {
        caps = {
          pv: proto.VERSION_V2,
          feats: proto.FEATURE_LIST.slice(),
          w: st.w != null ? st.w : 0,
          h: st.h != null ? st.h : 0,
          rot: st.rot != null ? st.rot : 0,
          lv: st.lv != null ? st.lv : 0,
          cv: st.cv != null ? st.cv : 0,
          a11y: st.a11y != null ? st.a11y : false,
          screenAllowed: st.screenAllowed != null ? st.screenAllowed : false,
          rec: st.rec != null ? st.rec : false,
          torch: st.torch != null ? st.torch : proto.TORCH_STATES.UNKNOWN,
          activeRunId: st.activeRunId != null ? st.activeRunId : '',
          ring: st.ring != null ? st.ring : false,
          quickCount: st.quickCount != null ? st.quickCount : 0
        }
      } else {
        if (st.w != null) caps.w = st.w
        if (st.h != null) caps.h = st.h
        if (st.rot != null) caps.rot = st.rot
        if (st.lv != null) caps.lv = st.lv
        if (st.cv != null) caps.cv = st.cv
        if (st.a11y != null) caps.a11y = st.a11y
        if (st.screenAllowed != null) caps.screenAllowed = st.screenAllowed
        if (st.rec != null) caps.rec = st.rec
        if (st.torch != null) caps.torch = st.torch
        if (st.activeRunId != null) caps.activeRunId = st.activeRunId
        if (st.ring != null) caps.ring = st.ring
        if (st.quickCount != null) caps.quickCount = st.quickCount
      }
      if (st.activeRunId != null) activeRunId = st.activeRunId
      if (st.ring != null) ringPlaying = st.ring
      const layoutChanged = prevLv !== null && st.lv != null && st.lv !== prevLv
      const rotationChanged = prevRot !== null && st.rot != null && st.rot !== prevRot
      const configChanged = prevCv !== null && st.cv != null && st.cv !== prevCv
      if (configChanged) clearQCache()
      setLink('connected')
      if (layoutChanged || rotationChanged) cancelGesture('stale-layout')
      emit({
        type: 'status',
        status: cloneCaps(caps),
        layoutChanged: layoutChanged,
        rotationChanged: rotationChanged,
        configChanged: configChanged
      })
      return
    }

    if (p.type === proto.TYPES.QPAGE) {
      const qp = proto.validateQPage(p.msg)
      if (!qp.ok) return
      setLink('connected')
      if (hasKey(pending, qp.id)) {
        clearEntryTimer(pending[qp.id])
        delete pending[qp.id]
      }
      if (qCacheCv !== null && qp.cv !== qCacheCv) {
        qCache = {}
      }
      qCacheCv = qp.cv
      if (caps && qp.cv !== caps.cv) {
        caps.cv = qp.cv
      }
      const key = cacheKeyOf(qp.group, qp.page)
      qCache[key] = qp
      emit({ type: 'qpage', qpage: qp, cached: false })
      return
    }

    if (p.type === proto.TYPES.ACK2) {
      const a2 = proto.validateAck2(p.msg)
      if (!a2.ok) return
      clearHelloTimer()
      protoMode = 'v2'
      setLink('connected')
      const entry = hasKey(pending, a2.id) ? pending[a2.id] : null
      const terminal = proto.isTerminalState(a2.state)
      if (entry) {
        entry.state = a2.state
        if (a2.runId) entry.runId = a2.runId
        if (terminal) {
          clearEntryTimer(entry)
          delete pending[a2.id]
        } else {
          armPendingTimer(a2.id, runningTimeoutMs)
        }
      }
      if (!terminal && a2.runId) {
        activeRunId = a2.runId
        if (caps) caps.activeRunId = a2.runId
      } else if (terminal && a2.runId && a2.runId === activeRunId) {
        activeRunId = ''
        if (caps) caps.activeRunId = ''
      }
      emit({
        type: 'receipt',
        id: a2.id,
        kind: 'ack2',
        state: a2.state,
        ok: a2.state === proto.STATES.COMPLETED || a2.state === proto.STATES.SENT,
        reason: a2.reason,
        text: receiptText(a2.state, a2.reason, a2.note, proto),
        runId: a2.runId,
        step: a2.step,
        steps: a2.steps,
        token: a2.token,
        note: a2.note,
        action: entry ? entry.action : '',
        op: entry ? entry.op : '',
        actionId: entry ? entry.actionId : ''
      })
    }
  }

  return {
    start: start,
    stop: stop,
    isActive: () => active,
    getLink: () => link,
    getMode: () => protoMode,
    getCaps: () => cloneCaps(caps),
    getActiveRunId: () => activeRunId,
    isRingPlaying: () => ringPlaying,
    getPendingCount: () => countKeys(pending),
    getPending: (id) => (hasKey(pending, id) ? Object.assign({}, pending[id]) : null),
    hasFeature: hasFeature,
    sendHello: sendHello,
    sendKey: sendKey,
    beginGesture: beginGesture,
    cancelGesture: cancelGesture,
    canCommitGesture: canCommitGesture,
    sendTouch: sendTouch,
    getCachedQPage: getCachedQPage,
    clearQCache: clearQCache,
    requestQPage: requestQPage,
    sendQExec: sendQExec,
    sendStop: sendStop,
    handleMessage: handleMessage
  }
}

export default {
  DEFAULT_ACK_TIMEOUT_MS,
  DEFAULT_HELLO_TIMEOUT_MS,
  DEFAULT_RUNNING_TIMEOUT_MS,
  MAX_PENDING_ENTRIES,
  LEGACY_HINT,
  QUICK_GROUP_LABELS,
  QUICK_STATUS_LABELS,
  GESTURE_LABELS,
  GESTURE_LIST,
  linkText,
  topDirText,
  quickGroupLabel,
  quickStatusText,
  quickItemBlockedReason,
  receiptText,
  createRemoteClient
}
