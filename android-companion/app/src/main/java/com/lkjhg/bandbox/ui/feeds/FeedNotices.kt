package com.lkjhg.bandbox.ui.feeds

/**
 * 信息流页固定文案（与协议契约 J.7.4 逐字一致）。
 *
 * 顶部提示是 UI 层要求（非线格式）；单测 [com.lkjhg.bandbox.feature.feeds.FeedsNoticeTest]
 * 断言逐字一致，防止双端 / 版本间文案漂移。
 */
object FeedNotices {

    /** 信息流页最顶部红字：提醒用户保持手机伴侣后台存活。 */
    const val KEEPALIVE = "使用时，请确保手机App开启后台保活能力，以确保手环可收到最新数据。"

    /** 股指免责声明（详细计划 §3.5：数据仅供参考 + 港美股可能延时）。 */
    const val STOCK_DISCLAIMER = "数据仅供参考，不构成投资建议；港美股行情可能延时。"

    /** 汇率免责声明（详细计划 §3.5）。 */
    const val FX_DISCLAIMER = "参考汇率，非实时成交价。"

    /** ExchangeRate-API 条款要求的署名（仅在实际使用该源时显示）。 */
    const val FX_ER_API_ATTRIBUTION = "Rates By Exchange Rate API"

    /** Frankfurter 建议署名。 */
    const val FX_FRANKFURTER_ATTRIBUTION = "Exchange rates: Frankfurter (frankfurter.dev)"
}