/**
 * 触觉反馈：短振/长振/节奏，以及节拍类工具用的两档力度（弱/强）。设备不支持时静默降级。
 *
 * 平台限制（小米 Vela JS 快应用 @system.vibrator）：
 *   - 没有「振幅 / 强度」参数，vibrate 只认 mode: 'short' | 'long'；
 *   - start({duration, interval, count})、stop(id)、getSystemDefaultMode() 只有 Xiaomi Watch S5 支持；
 *   - 其余机型（手环 8/9/10、Redmi Watch 4/5/6、Watch S3/S4 等）只有短振与长振两种波形。
 * 所以「力度」只能靠脉冲波形/时长表达：短振轻、长振重。
 *
 * 两档定义（不加中间档：弱强两档与设备能力一一对应，够用且不会做不出中间手感）：
 *   弱   一次短振
 *   强   一次长振
 *
 * 全局「全局触感」开关（KV 键 hapticOn，默认开）：
 *   - 关掉后所有「操作反馈」类调用（short / long / pattern）静默；
 *   - 振动为主的功能输出不受影响：beat / ready / stop、以及按功能语义显式走
 *     rawShort / rawLong / rawPattern 的调用（节拍器、振动器、摩斯电码播放、
 *     体感游戏、魔方计时提示等）；
 *   - 设置页「全局触感」卡片读写本模块的 readFeedback / toggleFeedback，
 *     app.ux 读完 KV 后调 readFeedback 同步内存态。
 */
import vibrator from '@system.vibrator'

/** 两档力度：label 中文名；mode 通用机型波形；duration/count 是 S5 定长脉冲参数 */
export const LEVELS = {
  weak: { label: '弱', mode: 'short', duration: 45, count: 1 },
  strong: { label: '强', mode: 'long', duration: 300, count: 1 }
}

/** 力度档位顺序（弱 → 强），界面按这个顺序摆 */
export const LEVEL_ORDER = ['weak', 'strong']

/** 强弱以外的取值一律按强档处理（与节拍器默认档位一致） */
const DEFAULT_LEVEL = 'strong'

/** 全局触感 KV 键（默认开；只有显式 false 才关闭操作反馈） */
export const FEEDBACK_KEY = 'hapticOn'
let feedbackOn = true

/** 取全局 KV（经 global.__bb 单例；测试环境无 KV 时返回 null） */
function prefKv() {
  const root =
    typeof globalThis !== 'undefined'
      ? globalThis
      : typeof global !== 'undefined'
        ? global
        : null
  const bb = root && root.__bb
  return bb && bb.kv && typeof bb.kv.get === 'function' ? bb.kv : null
}

let timers = []

/**
 * 清理定时器。gated 缺省 = 全部；传 true/false 只清对应一类：
 *   gated=true  —— 操作反馈节奏（pattern），随全局开关静默；
 *   gated=false —— 功能输出节奏（rawPattern/ready），不受开关影响。
 */
function clearTimers(gated) {
  const keep = []
  for (let i = 0; i < timers.length; i++) {
    const e = timers[i]
    if (gated === undefined || !!e.gated === !!gated) clearTimeout(e.t)
    else keep.push(e)
  }
  timers = keep
}

/** 延时执行：句柄登记在 timers 里，stop() 时一并取消；触发后自己出队，不让数组无限增长 */
function later(fn, ms, gated) {
  const t = setTimeout(() => {
    for (let i = 0; i < timers.length; i++) {
      if (timers[i].t === t) {
        timers.splice(i, 1)
        break
      }
    }
    fn()
  }, ms)
  timers.push({ t: t, gated: !!gated })
}

function vibrateMode(mode) {
  try {
    vibrator.vibrate({ mode: mode })
  } catch (e) {}
}

/** 功能输出：跳过全局触感开关，始终振动（振动类工具/事件提示专用） */
function rawShort() {
  vibrateMode('short')
}

function rawLong() {
  vibrateMode('long')
}

// 模拟器中 vibrate 要在 JS 线程等待振动服务回复。先让本轮点击、路由和
// 视图更新提交，普通反馈最多保留一记。过了点按时机的反馈直接丢弃。
const TAP_GAP_MS = 150
const TAP_EXPIRY_MS = 250
let pendingTap = null
let lastTapAt = null

function cancelTap() {
  const tap = pendingTap
  pendingTap = null
  if (tap && tap.timer != null) clearTimeout(tap.timer)
}

function feedback(mode) {
  if (!feedbackOn) return
  const now = Date.now()
  if (pendingTap) {
    const age = now - pendingTap.at
    if (age >= 0 && age < TAP_EXPIRY_MS) {
      if (mode === 'long') pendingTap.mode = mode
      return
    }
    cancelTap()
  }
  if (lastTapAt != null && now >= lastTapAt && now - lastTapAt < TAP_GAP_MS) return
  const tap = { at: now, mode, timer: null }
  pendingTap = tap
  try {
    tap.timer = setTimeout(() => {
      if (pendingTap !== tap) return
      pendingTap = null
      const age = Date.now() - tap.at
      if (!feedbackOn || age < 0 || age >= TAP_EXPIRY_MS) return
      vibrateMode(tap.mode)
      lastTapAt = Date.now()
    }, 0)
  } catch (e) {
    pendingTap = null
  }
}

function feedbackNow(mode) {
  if (!feedbackOn) return
  const now = Date.now()
  if (lastTapAt != null && now >= lastTapAt && now - lastTapAt < TAP_GAP_MS) return
  cancelTap()
  vibrateMode(mode)
  lastTapAt = Date.now()
}

function short() { feedback('short') }
function shortNow() { feedbackNow('short') }
function long() { feedback('long') }

/** 「已就绪」提示振的目标时长：拉长到 1s，跟普通长振明确拉开差距 */
export const READY_MS = 1000
/** 单次 long 波形的时长（实测 0.2~0.3s，取中值；节拍器强档一次调用就是这个） */
export const LONG_MS = 250
/** 重触发节奏：必须小于波形时长 —— 马达还没停就重新起振，听感才是连续的一段 */
export const READY_TICK_MS = 200

/**
 * 就绪提示振：约 1s 的长震动（体感游戏「已就绪」用，比普通长振更明确）。
 * S5 等支持定长脉冲的机型一记振满 1s；其余机型波形时长固定，
 * 按 200ms 的节奏重叠重触发 long（马达没停就重新起振 → 听感不间断），
 * 5 记覆盖 0~约 1050ms。
 *
 * @returns {number} 提示振时长（毫秒），页面用它设静默窗口
 */
function ready() {
  if (canStart()) {
    cancelTask()
    if (startPulse(READY_MS, 1)) return READY_MS
  }
  rawPattern(Math.ceil(READY_MS / READY_TICK_MS), READY_TICK_MS, 'long')
  return READY_MS
}

/** S5 专属的定长脉冲任务句柄 */
let taskId = 0

/**
 * 能力探测：start/stop 与 getSystemDefaultMode 在官方支持表里同属 Watch S5 一组，
 * 用后者的存在性做无副作用的探测——不支持的机型不会误调 start 而丢掉这一拍。
 */
function canStart() {
  return !!(
    vibrator &&
    typeof vibrator.start === 'function' &&
    typeof vibrator.getSystemDefaultMode === 'function'
  )
}

/** 停掉上一次还没播完的定长脉冲，避免下一拍被 205「任务已存在」挡掉 */
function cancelTask() {
  if (!taskId) return
  try {
    vibrator.stop(taskId)
  } catch (e) {}
  taskId = 0
}

/** 定长脉冲；抛异常说明这台机器不支持，已由调用方降级 */
function startPulse(duration, count) {
  try {
    vibrator.start({
      duration: duration,
      interval: 90,
      count: count,
      success: function (data) {
        if (data && data.id) taskId = data.id
      },
      fail: function () {
        taskId = 0
      }
    })
    return true
  } catch (e) {
    taskId = 0
    return false
  }
}

/**
 * 节拍 / 打点用的力度脉冲。
 *
 * @param {string} [level] 'weak' | 'strong'，非法值按强档处理
 */
function beat(level) {
  const key = LEVELS[level] ? level : DEFAULT_LEVEL
  const lv = LEVELS[key]

  // S5：定长脉冲，脉冲时长直接对应力度
  if (canStart()) {
    cancelTask()
    if (startPulse(lv.duration, lv.count)) return
  }

  // 通用机型：弱=短振，强=长振
  vibrateMode(lv.mode)
}

/** 档位中文名，界面直接显示 */
function label(level) {
  return LEVELS[level] ? LEVELS[level].label : LEVELS[DEFAULT_LEVEL].label
}

/**
 * 排程一组脉冲（内部实现）。
 * gated=true 的「操作反馈节奏」在每一记出发时再核一次全局开关：
 * 开关在这组脉冲播完前被关掉时，剩下的脉冲直接丢弃，不让过期反馈补发。
 */
function schedulePattern(count, gap, mode, gated) {
  clearTimers()
  const n = Math.max(1, Math.min(12, count || 1))
  for (let i = 0; i < n; i++) {
    later(function () {
      if (gated && !feedbackOn) return
      if (mode === 'long') rawLong()
      else rawShort()
    }, i * (gap || 250), gated)
  }
}

/** 操作反馈节奏：受「全局触感」开关控制 */
function pattern(count, gap, mode) {
  if (!feedbackOn) return
  schedulePattern(count, gap, mode, true)
}

/** 功能输出节奏：绕过全局触感开关（体感游戏空仓、节拍测定结束等） */
function rawPattern(count, gap, mode) {
  schedulePattern(count, gap, mode, false)
}

function stop() {
  cancelTap()
  lastTapAt = null
  clearTimers()
  cancelTask()
}

/** 当前是否允许操作反馈（默认 true） */
function isFeedbackOn() {
  return feedbackOn
}

/** 直接设置内存开关（恢复默认设置 / app 启动同步用） */
function setFeedback(on) {
  feedbackOn = on !== false
  if (!feedbackOn) {
    cancelTap()
    // 只取消已排程的操作反馈节奏：开关关掉后不再补发剩余脉冲；
    // rawPattern / ready 属功能输出，不受开关影响，不能在这里被截断。
    clearTimers(true)
  }
  return feedbackOn
}

/** 从 KV 读回开关；KV 尚未就绪时经 kv.init 等读盘完成 */
function readFeedback(cb) {
  const kv = prefKv()
  if (!kv || typeof kv.init !== 'function') {
    if (typeof cb === 'function') cb(feedbackOn)
    return
  }
  kv.init(function () {
    setFeedback(kv.get(FEEDBACK_KEY, true))
    if (typeof cb === 'function') cb(feedbackOn)
  })
}

/** 设置页开关：取反并立即落盘 */
function toggleFeedback(cb) {
  const kv = prefKv()
  if (!kv || typeof kv.init !== 'function') {
    setFeedback(!feedbackOn)
    if (typeof cb === 'function') cb(feedbackOn)
    return
  }
  kv.init(function () {
    const next = kv.get(FEEDBACK_KEY, true) === false
    setFeedback(next)
    kv.set(FEEDBACK_KEY, next)
    kv.flush()
    if (typeof cb === 'function') cb(next)
  })
}

export default {
  short, shortNow, long, rawShort, rawLong, ready, pattern, rawPattern, stop, beat, label,
  isFeedbackOn, setFeedback, readFeedback, toggleFeedback, FEEDBACK_KEY,
  LEVELS, LEVEL_ORDER, READY_MS, LONG_MS, READY_TICK_MS
}
