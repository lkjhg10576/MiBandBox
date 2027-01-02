package com.lkjhg.bandbox.feature.homelayout

import kotlin.math.ceil

/** 支持本轮编辑与预览的七套设备配置（四套非圆屏 + 三套圆屏 3-4-3）。 */
object HomePreviewCatalog {
    val supportedProfiles: Set<String> = HomePreviewCatalogData.PROFILES.keys

    private val toolMap: Map<String, WatchToolMeta> =
        HomePreviewCatalogData.DEFAULT_TOOLS.associateBy { it.id }

    fun isSupported(profile: String, shape: String): Boolean {
        val spec = HomePreviewCatalogData.PROFILES[profile] ?: return false
        return if (shape == "circle") spec.isCircle else !spec.isCircle
    }

    fun profileSpec(profile: String): WatchProfileSpec? =
        HomePreviewCatalogData.PROFILES[profile]

    fun toolMeta(id: String, favCount: Int = 0): WatchToolMeta = when (id) {
        HomePreviewCatalogData.SETTINGS_TILE.id -> HomePreviewCatalogData.SETTINGS_TILE
        HomePreviewCatalogData.FAV_TILE.id -> HomePreviewCatalogData.FAV_TILE.copy(desc = "$favCount 个收藏")
        else -> toolMap[id] ?: WatchToolMeta(
            id = id,
            name = id,
            desc = "手环新增工具",
            iconAsset = HomePreviewCatalogData.SETTINGS_TILE.iconAsset,
        )
    }

    fun defaultCatalogIds(): List<String> =
        HomePreviewCatalogData.DEFAULT_TOOLS.map { it.id }

    fun hasRealIcon(id: String): Boolean =
        id == HomePreviewCatalogData.SETTINGS_TILE.id ||
            id == HomePreviewCatalogData.FAV_TILE.id ||
            toolMap.containsKey(id)

    fun layoutDisplayName(layout: String, cols: Int, shape: String = ""): String = when (layout) {
        "cat" -> "分类单栏"
        "list" -> "单栏列表"
        "grid2" -> "双栏网格"
        "grid" -> when {
            shape == "circle" -> "3-4-3 网格"
            cols == 3 -> "三栏网格"
            else -> "双栏网格"
        }
        else -> layout
    }

    /** 镜像手环端 `pager.homeSizeFor(layout, shape, cols, circlePageSize)`。 */
    fun pageSizeFor(layout: String, shape: String, profile: String): Int {
        if (layout == "grid" && shape == "circle") {
            val circleSize = profileSpec(profile)?.circlePageSize ?: 10
            if (circleSize > 0) return circleSize
        }
        return HomePreviewCatalogData.HOME_PAGE_SIZE
    }
}

/**
 * 手环返回的首页布局配置快照（对应 `bandbox-home` v1 的 `state`）。
 * 目标日只传显隐布尔值，不包含任何用户目标日内容。
 */
data class HomeLayoutState(
    val profile: String,
    val shape: String,
    val cols: Int,
    val layout: String,
    val homeStyle: String,
    val todayAuto: Boolean,
    val hasToday: Boolean,
    val showToday: Boolean,
    val lowPerf: Boolean,
    val rev: String,
    val catalog: List<String>,
    val order: List<String>,
    val hasCustomOrder: Boolean,
    val pin: List<String>,
    val favCount: Int,
    val hasFav: Boolean,
    val hide: List<String>,
) {
    /** 是否为圆屏手表（网格采用 3-4-3 分页，每页 10 项；单栏仍每页 8 项）。 */
    val isCircle: Boolean get() = shape == "circle"

    /** 预览模式中代表「网格」的真实手环 layout 值（2 列机/圆屏为 grid，3 列机为 grid2）。 */
    val dualLayoutMode: String get() = if (cols == 3) "grid2" else "grid"

    /** 指定预览样式下的每页项数。 */
    fun pageSizeFor(previewStyle: String): Int =
        HomePreviewCatalog.pageSizeFor(previewStyle, shape, profile)

    /** 当前手环处于不支持自定义排序的布局（三栏或分类）。 */
    val isNonCustomLayout: Boolean get() = layout == "cat" || (cols == 3 && layout == "grid")

    /** 打开编辑器时默认的预览样式。 */
    val initialPreviewStyle: String
        get() = when {
            layout == "list" -> "list"
            layout == "grid2" -> "grid2"
            layout == "grid" && cols != 3 -> "grid"
            homeStyle == "list" -> "list"
            else -> dualLayoutMode
        }
}

/** 预览与排序列表中呈现的单个条目。 */
data class HomePreviewItem(
    val id: String,
    val name: String,
    val desc: String,
    val iconAsset: String,
    val kind: Kind,
    /** 仅普通可排序工具拥有 1-based 排序号；锁定/隐藏项为 null。 */
    val normalRank: Int? = null,
    /** 当前条目在预览分页中的 1-based 页码（隐藏项为 null）。 */
    val previewPage: Int? = null,
) {
    enum class Kind {
        PINNED,
        FAV_ENTRY,
        NORMAL,
        SETTINGS,
        HIDDEN,
    }
}

/** 撤销栈记录。 */
data class OrderUndoEntry(
    val order: List<String>,
    val clearOrder: Boolean,
)

/** 手机端编辑草稿；所有拖动/搜索/重置操作只改草稿，不自动发往手环。 */
data class HomeLayoutDraft(
    val deviceName: String,
    val base: HomeLayoutState,
    val order: List<String>,
    val clearOrder: Boolean = false,
    val previewStyle: String = base.initialPreviewStyle,
    val applyStyleOnSave: Boolean = false,
    val undoStack: List<OrderUndoEntry> = emptyList(),
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val isStyleDirty: Boolean
        get() = applyStyleOnSave && previewStyle != base.layout

    val isOrderDirty: Boolean
        get() {
            val baseNormalized = HomeLayoutPlanner.normalizeOrder(base.order, base.catalog)
            if (clearOrder) return base.hasCustomOrder || order != baseNormalized
            return order != baseNormalized
        }

    val isDirty: Boolean get() = isOrderDirty || isStyleDirty
}

/**
 * 纯函数布局计算器：严格镜像手环端 `homeTools.js` + `pager.js` + `homePaging.js`。
 * 跨端测试直接用同一份 JSON 测试向量校验每页工具 ID、先后顺序与页数完全一致。
 */
object HomeLayoutPlanner {
    const val HOME_PAGE_SIZE = HomePreviewCatalogData.HOME_PAGE_SIZE

    /** 归一化完整顺序：去重、剔除未知 ID，新版本工具自动追加到末尾。 */
    fun normalizeOrder(rawOrder: List<String>, catalog: List<String>): List<String> {
        val valid = HashSet<String>(catalog.size)
        val defaultIds = ArrayList<String>(catalog.size)
        for (id in catalog) {
            if (id.isNotEmpty() && !id.startsWith("__") && valid.add(id)) {
                defaultIds.add(id)
            }
        }
        val seen = HashSet<String>(defaultIds.size)
        val out = ArrayList<String>(defaultIds.size)
        for (id in rawOrder) {
            if (valid.contains(id) && seen.add(id)) {
                out.add(id)
            }
        }
        for (id in defaultIds) {
            if (seen.add(id)) {
                out.add(id)
            }
        }
        return out
    }

    /** 构造首页完整渲染顺序：置顶工具 → 收藏入口 → 自定义排序普通工具 → 设置。 */
    fun buildMainItems(
        catalog: List<String>,
        pin: List<String>,
        hasFav: Boolean,
        favCount: Int,
        hide: List<String>,
        order: List<String>,
        pageSize: Int = HOME_PAGE_SIZE,
    ): List<HomePreviewItem> {
        val validSet = catalog.filter { it.isNotEmpty() && !it.startsWith("__") }.toHashSet()
        val hideSet = hide.toHashSet()
        val pinSet = pin.toHashSet()
        val out = ArrayList<HomePreviewItem>()

        // 1) 置顶工具（保持 pin 顺序，隐藏跳过）
        val addedPin = HashSet<String>()
        for (id in pin) {
            if (validSet.contains(id) && !hideSet.contains(id) && addedPin.add(id)) {
                val meta = HomePreviewCatalog.toolMeta(id, favCount)
                out.add(
                    HomePreviewItem(
                        id = meta.id,
                        name = meta.name,
                        desc = meta.desc,
                        iconAsset = meta.iconAsset,
                        kind = HomePreviewItem.Kind.PINNED,
                    ),
                )
            }
        }

        // 2) 收藏入口（紧跟置顶区之后）
        if (hasFav) {
            val favMeta = HomePreviewCatalog.toolMeta(HomePreviewCatalogData.FAV_TILE.id, favCount)
            out.add(
                HomePreviewItem(
                    id = favMeta.id,
                    name = favMeta.name,
                    desc = favMeta.desc,
                    iconAsset = favMeta.iconAsset,
                    kind = HomePreviewItem.Kind.FAV_ENTRY,
                ),
            )
        }

        // 3) 自定义排序的普通工具（去置顶去隐藏）
        val fullOrder = normalizeOrder(order, catalog)
        var normalRank = 0
        for (id in fullOrder) {
            if (!pinSet.contains(id) && !hideSet.contains(id) && validSet.contains(id)) {
                normalRank++
                val meta = HomePreviewCatalog.toolMeta(id, favCount)
                out.add(
                    HomePreviewItem(
                        id = meta.id,
                        name = meta.name,
                        desc = meta.desc,
                        iconAsset = meta.iconAsset,
                        kind = HomePreviewItem.Kind.NORMAL,
                        normalRank = normalRank,
                    ),
                )
            }
        }

        // 4) 设置入口固定末尾
        val settingsMeta = HomePreviewCatalog.toolMeta(HomePreviewCatalogData.SETTINGS_TILE.id, favCount)
        out.add(
            HomePreviewItem(
                id = settingsMeta.id,
                name = settingsMeta.name,
                desc = settingsMeta.desc,
                iconAsset = settingsMeta.iconAsset,
                kind = HomePreviewItem.Kind.SETTINGS,
            ),
        )

        // 补齐每项所在的预览页码（非圆屏与圆屏单栏每页 8 项，圆屏 3-4-3 每页 10 项）。
        val safePageSize = if (pageSize > 0) pageSize else HOME_PAGE_SIZE
        return out.mapIndexed { idx, item ->
            item.copy(previewPage = (idx / safePageSize) + 1)
        }
    }

    fun buildMainItems(
        state: HomeLayoutState,
        order: List<String>,
        pageSize: Int = HOME_PAGE_SIZE,
    ): List<HomePreviewItem> =
        buildMainItems(
            catalog = state.catalog,
            pin = state.pin,
            hasFav = state.hasFav,
            favCount = state.favCount,
            hide = state.hide,
            order = order,
            pageSize = pageSize,
        )

    /** 已隐藏工具（按完整 order 顺序展示，不参与拖动）。 */
    fun hiddenItems(state: HomeLayoutState, order: List<String>): List<HomePreviewItem> {
        val hideSet = state.hide.toHashSet()
        return normalizeOrder(order, state.catalog)
            .filter { hideSet.contains(it) }
            .map { id ->
                val meta = HomePreviewCatalog.toolMeta(id, state.favCount)
                HomePreviewItem(
                    id = meta.id,
                    name = meta.name,
                    desc = meta.desc,
                    iconAsset = meta.iconAsset,
                    kind = HomePreviewItem.Kind.HIDDEN,
                )
            }
    }

    /** 仅提取可排序的普通工具 ID 列表（按当前 order 顺序）。 */
    fun normalToolIds(order: List<String>, catalog: List<String>, pin: List<String>, hide: List<String>): List<String> {
        val locked = HashSet<String>(pin.size + hide.size)
        locked.addAll(pin)
        locked.addAll(hide)
        return normalizeOrder(order, catalog).filter { it !in locked }
    }

    /**
     * 移动普通工具到目标普通下标（0-based）。
     * 置顶与隐藏工具严格锁定在完整 order 的原始槽位中，取消置顶或恢复显示后自动回到原位置。
     */
    fun moveNormalTool(
        order: List<String>,
        catalog: List<String>,
        pin: List<String>,
        hide: List<String>,
        toolId: String,
        targetNormalIndex: Int,
    ): List<String> {
        val full = normalizeOrder(order, catalog).toMutableList()
        val locked = HashSet<String>(pin.size + hide.size)
        locked.addAll(pin)
        locked.addAll(hide)

        val normalSlots = ArrayList<Int>()
        val normalIds = ArrayList<String>()
        for (i in full.indices) {
            val id = full[i]
            if (id !in locked) {
                normalSlots.add(i)
                normalIds.add(id)
            }
        }
        val fromIdx = normalIds.indexOf(toolId)
        if (fromIdx < 0 || normalIds.size <= 1) return full
        val toIdx = targetNormalIndex.coerceIn(0, normalIds.lastIndex)
        if (fromIdx == toIdx) return full

        normalIds.removeAt(fromIdx)
        normalIds.add(toIdx, toolId)
        for (i in normalSlots.indices) {
            full[normalSlots[i]] = normalIds[i]
        }
        return full
    }

    /** 页数（单栏、双栏每页固定 8 项）。 */
    fun pageCount(totalItems: Int, pageSize: Int = HOME_PAGE_SIZE): Int {
        val s = if (pageSize > 0) pageSize else HOME_PAGE_SIZE
        val n = ceil(totalItems.coerceAtLeast(0).toDouble() / s.toDouble()).toInt()
        return if (n > 0) n else 1
    }

    fun clampPage(page: Int, pages: Int): Int = page.coerceIn(1, pages.coerceAtLeast(1))

    /** 切片当前页工具。 */
    fun <T> pageSlice(items: List<T>, page: Int, pageSize: Int = HOME_PAGE_SIZE): List<T> {
        val s = if (pageSize > 0) pageSize else HOME_PAGE_SIZE
        val p = page.coerceAtLeast(1)
        val from = (p - 1) * s
        if (from >= items.size) return emptyList()
        return items.subList(from, minOf(from + s, items.size))
    }

    /** 按工具 ID 查找其所在 1-based 预览页码。 */
    fun pageOfItem(items: List<HomePreviewItem>, toolId: String): Int? =
        items.firstOrNull { it.id == toolId }?.previewPage

    /** 冲突合并：保留草稿中仍有效的相对顺序，新工具追加末尾、已删工具移除。 */
    fun rebaseOrder(draftOrder: List<String>, latestCatalog: List<String>): List<String> =
        normalizeOrder(draftOrder, latestCatalog)

    /** 圆屏 3-4-3 单行计算结果（严格镜像手环端 `home.ux` `buildCircleRows` + `circleGeo.rowCells`）。 */
    data class CircleRowCell(
        val item: HomePreviewItem,
        val w: Int,
        val h: Int,
        val nameW: Int,
        val padTop: Int,
    )

    data class CircleGridRow(
        val rowY: Int,
        val rowH: Int,
        val rowW: Int,
        val x: Int,
        val cells: List<CircleRowCell>,
    )

    fun buildCircleRows(
        items: List<HomePreviewItem>,
        spec: WatchProfileSpec,
        showToday: Boolean,
        gap: Int = 4,
        inset: Int = 6,
    ): List<CircleGridRow> {
        val rowSpec = if (spec.circleRows.isNotEmpty()) spec.circleRows else listOf(3, 4, 3)
        val rowsTop = if (showToday) spec.contentTop + 70 else spec.contentTop + 18
        val pagerTop = spec.contentBottom - 40
        val region = maxOf(120, pagerTop - rowsTop)
        val pitch = region / rowSpec.size
        val cellH = pitch - 2
        val designW = if (spec.circleCellW > 0) spec.circleCellW else 84
        val padTop = maxOf(0, (cellH - 62) / 2)
        val out = ArrayList<CircleGridRow>(rowSpec.size)
        var idx = 0
        for (want in rowSpec) {
            if (idx >= items.size) break
            val n = minOf(want, items.size - idx)
            val y = rowsTop + out.size * pitch
            val bandW = circleBandWidth(spec, y, pitch, inset)
            val cellW = minOf(designW, (bandW - gap * (n - 1)) / n)
            if (cellW < 1) break
            val rowW = cellW * n + gap * (n - 1)
            val cells = ArrayList<CircleRowCell>(n)
            for (k in 0 until n) {
                cells.add(
                    CircleRowCell(
                        item = items[idx + k],
                        w = cellW,
                        h = cellH,
                        nameW = maxOf(1, cellW - 2),
                        padTop = padTop,
                    ),
                )
            }
            out.add(
                CircleGridRow(
                    rowY = y,
                    rowH = pitch,
                    rowW = rowW,
                    x = kotlin.math.round((spec.screenW - rowW) / 2.0).toInt(),
                    cells = cells,
                ),
            )
            idx += n
        }
        return out
    }

    private fun circleBandWidth(spec: WatchProfileSpec, y: Int, h: Int, inset: Int): Int {
        val cy = if (spec.maskR > 0) spec.maskCy.toDouble() else spec.screenH / 2.0
        val r = if (spec.maskR > 0) spec.maskR.toDouble() else minOf(spec.screenW, spec.screenH) / 2.0
        fun safeW(yy: Int): Int {
            val dy = kotlin.math.abs(yy - cy)
            if (dy >= r) return 0
            val hw = kotlin.math.sqrt(r * r - dy * dy)
            val w = kotlin.math.floor(maxOf(0.0, 2.0 * hw - 2.0 * inset)).toInt()
            return if (w > 0) w else 0
        }
        return minOf(safeW(y), safeW(y + h))
    }
}
