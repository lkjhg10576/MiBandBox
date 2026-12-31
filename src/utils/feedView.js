/**
 * 信息流页面纯展示逻辑联合视图：股指（feedStockView）+ 汇率（feedFxView）
 * 的再导出合集，保持旧 `import feedView from './feedView'` 调用点的导出面不变。
 * 页面一律改用窄模块（feedStockView / feedFxView），避免单页携带另一侧代码。
 *
 * 约束：无 @system.*、无 g、无跨 bundle 状态 —— 页面只 bind 结果，
 * Node 单测可直接 import（tools/test-feed-bridge.mjs 覆盖）。
 */
import {
  groupName, shiftGroup, pctTone, buyText, sharesText,
  stockDetail, hmText, stockSrcLabel, indexOfCode
} from './feedStockView.js'
import {
  fxCurrencies, fxFind, fxConvert, fxRow, fxRows, fxSubText, baseLabel,
  viewHint, fxUpdatedStamp, fxUpdatedAt, isFxOutdated, fxFooterSrc,
  fxSrcLabel, formatRate, convertLine, FX_OUTDATED_MS, parseShortStamp
} from './feedFxView.js'

export {
  groupName,
  shiftGroup,
  pctTone,
  buyText,
  sharesText,
  stockDetail,
  hmText,
  stockSrcLabel,
  indexOfCode,
  fxCurrencies,
  fxFind,
  fxConvert,
  fxRow,
  fxRows,
  fxSubText,
  baseLabel,
  viewHint,
  fxUpdatedStamp,
  fxUpdatedAt,
  isFxOutdated,
  fxFooterSrc,
  fxSrcLabel,
  formatRate,
  convertLine,
  FX_OUTDATED_MS,
  parseShortStamp
}

export default {
  groupName,
  shiftGroup,
  pctTone,
  buyText,
  sharesText,
  stockDetail,
  hmText,
  stockSrcLabel,
  fxSrcLabel,
  fxFooterSrc,
  baseLabel,
  viewHint,
  formatRate,
  fxRow,
  fxRows,
  convertLine,
  indexOfCode,
  FX_OUTDATED_MS,
  parseShortStamp,
  fxUpdatedStamp,
  fxUpdatedAt,
  isFxOutdated,
  fxCurrencies,
  fxFind,
  fxConvert,
  fxSubText
}