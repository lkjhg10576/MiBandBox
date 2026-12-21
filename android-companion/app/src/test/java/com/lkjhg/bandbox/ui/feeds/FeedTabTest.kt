package com.lkjhg.bandbox.ui.feeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FeedTabTest {

    @Test
    fun `tabs cover active feeds in order without all`() {
        assertEquals(
            listOf("股指", "汇率", "快递"),
            FeedTab.entries.map { it.label },
        )
        assertFalse(FeedTab.entries.any { it.label == "全部" })
        assertFalse(FeedTab.entries.any { it.label == "热搜" })
        assertFalse(FeedTab.entries.any { it.label == "RSS" })
    }

    @Test
    fun `default tab is stock`() {
        assertEquals(FeedTab.STOCK, FeedTab.DEFAULT)
    }
}
