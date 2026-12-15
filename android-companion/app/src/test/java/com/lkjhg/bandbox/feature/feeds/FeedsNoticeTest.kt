package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.ui.feeds.FeedNotices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 信息流页固定文案单测：保活提示必须与协议契约 J.7.4 **逐字一致**，
 * 免责声明与 ER-API 署名不得被改写。
 */
class FeedsNoticeTest {

    @Test
    fun `keep alive notice matches contract verbatim`() {
        assertEquals(
            "使用时，请确保手机App开启后台保活能力，以确保手环可收到最新数据。",
            FeedNotices.KEEPALIVE,
        )
        assertTrue(FeedNotices.KEEPALIVE.endsWith("。"))
    }

    @Test
    fun `disclaimers and attributions stay stable`() {
        assertEquals("参考汇率，非实时成交价。", FeedNotices.FX_DISCLAIMER)
        assertEquals("Rates By Exchange Rate API", FeedNotices.FX_ER_API_ATTRIBUTION)
        assertTrue(FeedNotices.STOCK_DISCLAIMER.contains("不构成投资建议"))
        assertTrue(FeedNotices.STOCK_DISCLAIMER.contains("延时"))
        assertTrue(FeedNotices.FX_FRANKFURTER_ATTRIBUTION.contains("frankfurter.dev"))
    }
}