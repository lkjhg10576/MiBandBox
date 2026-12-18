package com.lkjhg.bandbox.ui.feeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FeedTabTest {

    @Test
    fun `tabs cover five feeds in order without all`() {
        assertEquals(
            listOf("股指", "汇率", "热搜", "快递", "RSS"),
            FeedTab.entries.map { it.label },
        )
        assertFalse(FeedTab.entries.any { it.label == "全部" })
    }

    @Test
    fun `default tab is stock`() {
        assertEquals(FeedTab.STOCK, FeedTab.DEFAULT)
    }
}
