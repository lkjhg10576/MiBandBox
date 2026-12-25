package com.lkjhg.bandbox.ui.feeds

/** 信息流顶部分类页签：点击后只渲染对应功能界面，不再提供「全部」聚合视图。 */
internal enum class FeedTab(val label: String) {
    STOCK("股指"),
    FX("汇率"),
    HOT("热搜"),
    EXPRESS("快递"),
    RSS("RSS");

    companion object {
        val DEFAULT: FeedTab = STOCK
    }
}
