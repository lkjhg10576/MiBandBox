/**
 * BandBox 信息流协议联合视图：公共信封（feedBase）+ 股指子集（feedStockProtocol）
 * + 汇率子集（feedFxProtocol）的再导出合集。
 *
 * 真源：股指 / 汇率业务逻辑分别在 feedStockProtocol.js / feedFxProtocol.js，
 * 公共信封在 feedBase.js；本文件只做联合再导出与跨子集的类型归属判断
 * （typeKind 等），保持旧 `import feed from './feedProtocol'` 调用点的导出面
 * 不变（tools/test-feed-protocol.mjs 读 Kotlin 源与共享 fixtures 断言两端一致）。
 * Android 端对齐实现见
 * android-companion/app/src/main/java/com/lkjhg/bandbox/feature/feeds/FeedProtocol.kt。
 * 两端常量、字段、reason 枚举与错误语义必须逐项一致。
 *
 * 自包含零平台依赖：无 @system.*、无 TextEncoder/console、无 ES 新方法。
 * 与 lyrics / otp / qr / note / clip 协议共用同一条 @system.interconnect 通道，
 * 靠 app 字段分流。
 *
 * 公共信封（字段顺序固定）：
 *   { app:'bandbox-feed', v:1, type, id, ...业务字段 }
 *
 * 单帧 UTF-8 上限 8192 字节；不分片、无 crc。发送前必须裁剪到限内，
 * 手环收到超限帧直接丢弃并记日志。
 *
 * ok / cached 语义（手环据此决定「最后更新 hh:mm」红字）：
 *   ok=true,  cached=false → 本次成功拉取到最新数据（非 stale）
 *   ok=true,  cached=true  → 可用但非最新（TTL 命中 / force 冷却 / 上游失败回退缓存），
 *                            src / fetchedAt 保留最后一次成功值（stale）
 *   ok=false               → 无可用数据，带 reason 与可选 msg（≤ 40 字）（stale）
 * 汇率 stale 与股指同口径（ok=false / cached=true / 请求失败超时）。date 仅作「汇率日」展示，
 * 不参与 stale 判定：Frankfurter date 是 UTC 0 点翻篇的日历起息日，与手环本地日期直接比较
 * 会在北京时间 00:00–08:00 把刚拉到的 cached=false 新鲜帧误判为 stale。
 */
import {
  APP_ID, VERSION, MAX_FRAME_BYTES, REQUEST_TIMEOUT_MS, MAX_MSG_CHARS,
  MAX_ID_CHARS, MAX_SRC_CHARS, MAX_NUMBER_CHARS, WAITING_TEXT, REASONS,
  REASON_TEXT, PARSE_ERRORS, byteLength, trimText, asText, truncateText,
  makeId, isValidId, message, encode, parse, pad2, normalizeForce,
  normalizeSrc, normalizeReason, reasonText, isNumericText, formatShortTime,
  formatIsoDate, isShortTime, isIsoDate, updatedHm, withinLimit,
  trimToLimit, fitFrame
} from './feedBase.js'
import {
  TYPES as STOCK_TYPES, MAX_STOCK_ITEMS, MAX_STOCK_NAME,
  MAX_STOCK_CODE_CHARS, DEFAULT_STOCK_GROUP, STOCK_GROUPS, TZ_LIST,
  normalizeGroup, normalizeTz, formatPct, normalizePct, pctSign,
  normalizePrice, normalizeBuy, normalizeShares, normalizeChange,
  isStockStale, validateStockReq, validateStockRes,
  stockReqMessage, stockResMessage, stockPushMessage
} from './feedStockProtocol.js'
import {
  TYPES as FX_TYPES, MAX_FX_ITEMS, MAX_FX_NAME, DEFAULT_FX_BASE, FX_UNITS,
  normalizeBase, normalizeRate, normalizeInv, fxDisplayUnit, formatFxValue,
  isFxStale, validateFxReq, validateFxRes,
  fxReqMessage, fxResMessage, fxPushMessage
} from './feedFxProtocol.js'

/** 目标快应用包名（手表端 BandBox）。两端保持一致。 */
export const TARGET_PKG = 'com.lkjhg.bandbox'

/** 消息类型全表：stock / fx 本期实现，其余为后续工作包预留。 */
export const TYPES = {
  STOCK_REQ: STOCK_TYPES.STOCK_REQ,
  STOCK_RES: STOCK_TYPES.STOCK_RES,
  STOCK_PUSH: STOCK_TYPES.STOCK_PUSH,
  FX_REQ: FX_TYPES.FX_REQ,
  FX_RES: FX_TYPES.FX_RES,
  FX_PUSH: FX_TYPES.FX_PUSH,
  HOT_REQ: 'hot_req',
  HOT_RES: 'hot_res',
  HOT_PUSH: 'hot_push',
  EXP_LIST_REQ: 'exp_list_req',
  EXP_LIST_RES: 'exp_list_res',
  EXP_LIST_PUSH: 'exp_list_push',
  EXP_DETAIL_REQ: 'exp_detail_req',
  EXP_DETAIL_RES: 'exp_detail_res',
  RSS_FEEDS_REQ: 'rss_feeds_req',
  RSS_FEEDS_RES: 'rss_feeds_res',
  RSS_FEEDS_PUSH: 'rss_feeds_push',
  RSS_LIST_REQ: 'rss_list_req',
  RSS_LIST_RES: 'rss_list_res',
  RSS_BODY_REQ: 'rss_body_req',
  RSS_BODY_RES: 'rss_body_res',
  RSS_READ: 'rss_read',
  RSS_READ_ACK: 'rss_read_ack',
  HOT_OPEN: 'hot_open',
  RSS_OPEN: 'rss_open'
}

export const REASON_LIST = [
  REASONS.BAD_REQUEST,
  REASONS.UNKNOWN_PLATFORM,
  REASONS.SOURCE_BLOCKED,
  REASONS.SOURCE_TIMEOUT,
  REASONS.SOURCE_ERROR,
  REASONS.RATE_LIMITED,
  REASONS.NO_KEY,
  REASONS.KEY_INVALID,
  REASONS.QUOTA_EXHAUSTED,
  REASONS.NOT_FOUND,
  REASONS.PHONE_OFFLINE,
  REASONS.TOO_LARGE,
  REASONS.INTERNAL
]

/** type 所属业务（未知返回空串；供桥接层静默分流）。 */
export function typeKind(type) {
  if (typeof type !== 'string') return ''
  switch (type) {
    case TYPES.STOCK_REQ:
    case TYPES.STOCK_RES:
    case TYPES.STOCK_PUSH:
      return 'stock'
    case TYPES.FX_REQ:
    case TYPES.FX_RES:
    case TYPES.FX_PUSH:
      return 'fx'
    case TYPES.HOT_REQ:
    case TYPES.HOT_RES:
    case TYPES.HOT_PUSH:
    case TYPES.HOT_OPEN:
      return 'hot'
    case TYPES.EXP_LIST_REQ:
    case TYPES.EXP_LIST_RES:
    case TYPES.EXP_LIST_PUSH:
    case TYPES.EXP_DETAIL_REQ:
    case TYPES.EXP_DETAIL_RES:
      return 'exp'
    case TYPES.RSS_FEEDS_REQ:
    case TYPES.RSS_FEEDS_RES:
    case TYPES.RSS_FEEDS_PUSH:
    case TYPES.RSS_LIST_REQ:
    case TYPES.RSS_LIST_RES:
    case TYPES.RSS_BODY_REQ:
    case TYPES.RSS_BODY_RES:
    case TYPES.RSS_READ:
    case TYPES.RSS_READ_ACK:
    case TYPES.RSS_OPEN:
      return 'rss'
    default:
      return ''
  }
}

export function isKnownType(type) {
  return typeKind(type) !== ''
}

/** type 是否为请求 / 应答 / 推送。 */
export function isRequestType(type) {
  return type === TYPES.STOCK_REQ || type === TYPES.FX_REQ ||
    type === TYPES.HOT_REQ || type === TYPES.EXP_LIST_REQ ||
    type === TYPES.EXP_DETAIL_REQ || type === TYPES.RSS_FEEDS_REQ ||
    type === TYPES.RSS_LIST_REQ || type === TYPES.RSS_BODY_REQ
}

export function isResType(type) {
  return type === TYPES.STOCK_RES || type === TYPES.FX_RES ||
    type === TYPES.HOT_RES || type === TYPES.EXP_LIST_RES ||
    type === TYPES.EXP_DETAIL_RES || type === TYPES.RSS_FEEDS_RES ||
    type === TYPES.RSS_LIST_RES || type === TYPES.RSS_BODY_RES ||
    type === TYPES.RSS_READ_ACK
}

export function isPushType(type) {
  return type === TYPES.STOCK_PUSH || type === TYPES.FX_PUSH ||
    type === TYPES.HOT_PUSH || type === TYPES.EXP_LIST_PUSH ||
    type === TYPES.RSS_FEEDS_PUSH
}

/** 通用 stale 入口（kind: 'stock' | 'fx'）。 */
export function isStale(kind, res, today, requestFailed) {
  return kind === 'fx' ? isFxStale(res, today, requestFailed) : isStockStale(res, requestFailed)
}

export {
  APP_ID,
  VERSION,
  MAX_FRAME_BYTES,
  REQUEST_TIMEOUT_MS,
  MAX_MSG_CHARS,
  MAX_ID_CHARS,
  MAX_SRC_CHARS,
  MAX_NUMBER_CHARS,
  WAITING_TEXT,
  REASONS,
  REASON_TEXT,
  PARSE_ERRORS,
  byteLength,
  trimText,
  asText,
  truncateText,
  makeId,
  isValidId,
  message,
  encode,
  parse,
  pad2,
  normalizeForce,
  normalizeGroup,
  normalizeBase,
  normalizeTz,
  normalizeSrc,
  normalizeReason,
  reasonText,
  isNumericText,
  formatShortTime,
  formatIsoDate,
  isShortTime,
  isIsoDate,
  updatedHm,
  withinLimit,
  trimToLimit,
  fitFrame,
  MAX_STOCK_ITEMS,
  MAX_STOCK_NAME,
  MAX_STOCK_CODE_CHARS,
  DEFAULT_STOCK_GROUP,
  STOCK_GROUPS,
  TZ_LIST,
  formatPct,
  normalizePct,
  pctSign,
  normalizePrice,
  normalizeBuy,
  normalizeShares,
  normalizeChange,
  isStockStale,
  validateStockReq,
  validateStockRes,
  stockReqMessage,
  stockResMessage,
  stockPushMessage,
  MAX_FX_ITEMS,
  MAX_FX_NAME,
  DEFAULT_FX_BASE,
  FX_UNITS,
  normalizeRate,
  normalizeInv,
  fxDisplayUnit,
  formatFxValue,
  isFxStale,
  validateFxReq,
  validateFxRes,
  fxReqMessage,
  fxResMessage,
  fxPushMessage
}

export default {
  APP_ID,
  VERSION,
  TARGET_PKG,
  MAX_FRAME_BYTES,
  REQUEST_TIMEOUT_MS,
  MAX_MSG_CHARS,
  MAX_ID_CHARS,
  MAX_STOCK_ITEMS,
  MAX_FX_ITEMS,
  MAX_STOCK_NAME,
  MAX_FX_NAME,
  MAX_STOCK_CODE_CHARS,
  MAX_SRC_CHARS,
  MAX_NUMBER_CHARS,
  DEFAULT_STOCK_GROUP,
  DEFAULT_FX_BASE,
  WAITING_TEXT,
  STOCK_GROUPS,
  TZ_LIST,
  FX_UNITS,
  TYPES,
  REASONS,
  REASON_LIST,
  REASON_TEXT,
  PARSE_ERRORS,
  byteLength,
  truncateText,
  makeId,
  isValidId,
  message,
  encode,
  parse,
  typeKind,
  isKnownType,
  isRequestType,
  isResType,
  isPushType,
  normalizeForce,
  normalizeGroup,
  normalizeBase,
  normalizeTz,
  normalizeSrc,
  normalizeReason,
  reasonText,
  isNumericText,
  formatShortTime,
  formatIsoDate,
  isShortTime,
  isIsoDate,
  formatPct,
  normalizePct,
  pctSign,
  normalizePrice,
  normalizeRate,
  normalizeInv,
  normalizeBuy,
  normalizeShares,
  normalizeChange,
  fxDisplayUnit,
  formatFxValue,
  updatedHm,
  withinLimit,
  trimToLimit,
  validateStockReq,
  validateFxReq,
  validateStockRes,
  validateFxRes,
  isStockStale,
  isFxStale,
  isStale,
  stockReqMessage,
  fxReqMessage,
  stockResMessage,
  stockPushMessage,
  fxResMessage,
  fxPushMessage
}