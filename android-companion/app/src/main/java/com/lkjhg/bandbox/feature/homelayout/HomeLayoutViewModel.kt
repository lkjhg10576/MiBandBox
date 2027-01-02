package com.lkjhg.bandbox.feature.homelayout

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 布局编辑器顶部加载状态。 */
sealed class HomeLayoutLoadStatus {
    data object Loading : HomeLayoutLoadStatus()
    data object Ready : HomeLayoutLoadStatus()
    data class Disconnected(val message: String) : HomeLayoutLoadStatus()
    data class Unsupported(val message: String) : HomeLayoutLoadStatus()
    data class Error(val message: String) : HomeLayoutLoadStatus()
}

/** 底部状态提示等级。 */
enum class HomeLayoutNoticeKind { INFO, SUCCESS, WARNING, ERROR }

data class HomeLayoutNotice(
    val text: String,
    val kind: HomeLayoutNoticeKind,
)

/** 布局编辑器 UI 快照。 */
data class HomeLayoutUiState(
    val status: HomeLayoutLoadStatus = HomeLayoutLoadStatus.Loading,
    val draft: HomeLayoutDraft? = null,
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDeviceName: String? = null,
    val previewPage: Int = 1,
    val draggingToolId: String? = null,
    val highlightedToolId: String? = null,
    val searchQuery: String = "",
    val searchOpen: Boolean = false,
    val hiddenExpanded: Boolean = false,
    val saving: Boolean = false,
    val notice: HomeLayoutNotice? = null,
    val conflictState: HomeLayoutState? = null,
    val showStyleSwitchConfirm: Boolean = false,
    val showDiscardDialog: Boolean = false,
    val showEnlargePreview: Boolean = false,
    val moveDialogToolId: String? = null,
    /** 保存时的请求 ID，超时后重发可复用同一 ID 走手环幂等重放。 */
    val pendingRetryId: String? = null,
) {
    val activePageSize: Int
        get() = draft?.let { it.base.pageSizeFor(it.previewStyle) } ?: HomeLayoutPlanner.HOME_PAGE_SIZE

    val previewItems: List<HomePreviewItem>
        get() = draft?.let { HomeLayoutPlanner.buildMainItems(it.base, it.order, activePageSize) } ?: emptyList()

    val hiddenItems: List<HomePreviewItem>
        get() = draft?.let { HomeLayoutPlanner.hiddenItems(it.base, it.order) } ?: emptyList()

    val pageCount: Int
        get() = HomeLayoutPlanner.pageCount(previewItems.size, activePageSize)

    val normalToolIds: List<String>
        get() = draft?.let {
            HomeLayoutPlanner.normalToolIds(it.order, it.base.catalog, it.base.pin, it.base.hide)
        } ?: emptyList()

    val deviceMismatch: Boolean
        get() {
            val d = draft ?: return false
            val cur = connectedDeviceName?.takeIf { it.isNotBlank() } ?: return false
            return connection == ConnectionState.CONNECTED && d.deviceName.isNotBlank() && cur != d.deviceName
        }

    val styleWillLeaveSpecialMode: Boolean
        get() {
            val d = draft ?: return false
            return d.applyStyleOnSave && d.base.isNonCustomLayout && d.previewStyle != d.base.layout
        }
}

/**
 * 首页布局编辑器状态机。
 *
 * 不依赖 Android Framework（可纯 JVM 单测）：持有草稿、拖动、搜索、撤销、恢复默认、
 * 断连继续编辑、设备切换拦截、配置冲突合并与保存确认全流程。
 */
class HomeLayoutViewModel(
    private val client: CompanionClient,
    private val repository: HomeLayoutRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val _uiState = MutableStateFlow(
        HomeLayoutUiState(
            connection = client.connection.value,
            connectedDeviceName = client.device.value?.name,
        ),
    )
    val uiState: StateFlow<HomeLayoutUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var saveJob: Job? = null
    private val observeJobs = mutableListOf<Job>()

    init {
        observeJobs += scope.launch {
            client.connection.collect { conn ->
                _uiState.update { cur ->
                    val notice = if (conn != ConnectionState.CONNECTED && cur.draft != null && cur.notice?.kind != HomeLayoutNoticeKind.ERROR) {
                        HomeLayoutNotice("手环已断开，可继续编辑草稿，重连后保存", HomeLayoutNoticeKind.WARNING)
                    } else {
                        cur.notice
                    }
                    cur.copy(connection = conn, notice = notice)
                }
            }
        }
        observeJobs += scope.launch {
            client.device.collect { dev ->
                _uiState.update { cur ->
                    cur.copy(connectedDeviceName = dev?.name)
                }
            }
        }
    }

    fun load(preserveNotice: Boolean = false) {
        loadJob?.cancel()
        _uiState.update { cur ->
            val hasDraft = cur.draft != null
            cur.copy(
                status = if (hasDraft) cur.status else HomeLayoutLoadStatus.Loading,
                notice = if (preserveNotice) cur.notice else null,
                conflictState = null,
                pendingRetryId = null,
            )
        }
        loadJob = scope.launch {
            when (val res = repository.fetchState()) {
                is LoadLayoutResult.Success -> {
                    val draft = HomeLayoutDraft(
                        deviceName = res.deviceName,
                        base = res.state,
                        order = res.state.order,
                        clearOrder = false,
                        previewStyle = res.state.initialPreviewStyle,
                        applyStyleOnSave = false,
                        undoStack = emptyList(),
                    )
                    _uiState.update { cur ->
                        cur.copy(
                            status = HomeLayoutLoadStatus.Ready,
                            draft = draft,
                            previewPage = 1,
                            draggingToolId = null,
                            highlightedToolId = null,
                            conflictState = null,
                            pendingRetryId = null,
                            notice = if (preserveNotice) cur.notice else null,
                        )
                    }
                }
                is LoadLayoutResult.Disconnected -> _uiState.update { cur ->
                    if (cur.draft != null) {
                        cur.copy(notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.WARNING))
                    } else {
                        cur.copy(status = HomeLayoutLoadStatus.Disconnected(res.message))
                    }
                }
                is LoadLayoutResult.UnsupportedWatch -> _uiState.update { cur ->
                    cur.copy(status = HomeLayoutLoadStatus.Unsupported(res.message), draft = null)
                }
                is LoadLayoutResult.UnsupportedProfile -> _uiState.update { cur ->
                    val label = if (res.state.shape == "circle") "圆屏设备(${res.state.profile})" else res.state.profile
                    cur.copy(
                        status = HomeLayoutLoadStatus.Unsupported("当前设备（$label）暂不支持布局编辑，当前支持 band9 / band10 / pro336 / rw432 / watch466 / watch466_41 / watch480。"),
                        draft = null,
                    )
                }
                is LoadLayoutResult.Failed -> _uiState.update { cur ->
                    if (cur.draft != null) {
                        cur.copy(notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.ERROR))
                    } else {
                        cur.copy(status = HomeLayoutLoadStatus.Error(res.message))
                    }
                }
            }
        }
    }

    /** 连接并唤醒手环（用于未连接态引导按钮）。 */
    fun connectAndWake() {
        scope.launch {
            client.restart()
            val connected = client.ensureConnected(4_000L)
            if (connected) {
                client.launchWatchApp("/pages/home")
            }
            load()
        }
    }

    fun selectPreviewStyle(style: String) {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            val allowed = if (d.base.cols == 3) setOf("list", "grid2") else setOf("list", "grid")
            if (style !in allowed || style == d.previewStyle) return@update cur
            val nextPageSize = d.base.pageSizeFor(style)
            val nextItems = HomeLayoutPlanner.buildMainItems(d.base, d.order, nextPageSize)
            val nextPageCount = HomeLayoutPlanner.pageCount(nextItems.size, nextPageSize)
            val nextPage = cur.highlightedToolId?.let { HomeLayoutPlanner.pageOfItem(nextItems, it) }
                ?: HomeLayoutPlanner.clampPage(cur.previewPage, nextPageCount)
            cur.copy(
                draft = d.copy(previewStyle = style),
                previewPage = nextPage,
            )
        }
    }

    fun setApplyStyleOnSave(apply: Boolean) {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            cur.copy(draft = d.copy(applyStyleOnSave = apply))
        }
    }

    fun setPreviewPage(page: Int) {
        _uiState.update { cur ->
            val total = cur.pageCount
            cur.copy(previewPage = HomeLayoutPlanner.clampPage(page, total))
        }
    }

    fun stepPreviewPage(delta: Int) {
        val cur = _uiState.value
        setPreviewPage(cur.previewPage + delta)
    }

    fun toggleEnlargePreview(show: Boolean) {
        _uiState.update { it.copy(showEnlargePreview = show) }
    }

    fun toggleSearchOpen(open: Boolean) {
        _uiState.update {
            it.copy(searchOpen = open, searchQuery = if (open) it.searchQuery else "")
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleHiddenExpanded() {
        _uiState.update { it.copy(hiddenExpanded = !it.hiddenExpanded) }
    }

    /** 聚焦某个工具：切换预览至其所在页并高亮显示。 */
    fun focusTool(toolId: String) {
        _uiState.update { cur ->
            val items = cur.previewItems
            val page = HomeLayoutPlanner.pageOfItem(items, toolId) ?: cur.previewPage
            cur.copy(
                previewPage = page,
                highlightedToolId = toolId,
            )
        }
    }

    fun beginDrag(toolId: String) {
        val cur = _uiState.value
        val d = cur.draft ?: return
        if (toolId in d.base.pin || toolId in d.base.hide || toolId.startsWith("__")) return
        _uiState.update {
            it.copy(
                draggingToolId = toolId,
                highlightedToolId = toolId,
                pendingRetryId = null,
            )
        }
    }

    /** 拖动过程中连续更新位置（每一步即时更新预览、翻页与高亮，不写 undo 栈直到结束）。 */
    fun dragMoveTool(toolId: String, targetNormalIndex: Int) {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            val nextOrder = HomeLayoutPlanner.moveNormalTool(
                order = d.order,
                catalog = d.base.catalog,
                pin = d.base.pin,
                hide = d.base.hide,
                toolId = toolId,
                targetNormalIndex = targetNormalIndex,
            )
            if (nextOrder == d.order) return@update cur
            val nextItems = HomeLayoutPlanner.buildMainItems(d.base, nextOrder, d.base.pageSizeFor(d.previewStyle))
            val targetPage = HomeLayoutPlanner.pageOfItem(nextItems, toolId) ?: cur.previewPage
            cur.copy(
                draft = d.copy(order = nextOrder, clearOrder = false),
                previewPage = targetPage,
                highlightedToolId = toolId,
                pendingRetryId = null,
            )
        }
    }

    /** 结束拖动时若顺序变化则压入一次撤销记录（供单步撤销）。 */
    fun commitDrag(beforeOrder: List<String>, beforeClearOrder: Boolean) {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur.copy(draggingToolId = null)
            val changed = d.order != beforeOrder || d.clearOrder != beforeClearOrder
            val nextUndo = if (changed) {
                (d.undoStack + OrderUndoEntry(beforeOrder, beforeClearOrder)).takeLast(MAX_UNDO)
            } else {
                d.undoStack
            }
            cur.copy(
                draft = d.copy(undoStack = nextUndo),
                draggingToolId = null,
            )
        }
    }

    /** 单步移动工具到目标普通位置（支持 ↑ / ↓ 与「移动到指定位置」）。 */
    fun moveToolToNormalIndex(toolId: String, targetNormalIndex: Int) {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            val nextOrder = HomeLayoutPlanner.moveNormalTool(
                order = d.order,
                catalog = d.base.catalog,
                pin = d.base.pin,
                hide = d.base.hide,
                toolId = toolId,
                targetNormalIndex = targetNormalIndex,
            )
            if (nextOrder == d.order) return@update cur.copy(moveDialogToolId = null)
            val nextUndo = (d.undoStack + OrderUndoEntry(d.order, d.clearOrder)).takeLast(MAX_UNDO)
            val nextItems = HomeLayoutPlanner.buildMainItems(d.base, nextOrder, d.base.pageSizeFor(d.previewStyle))
            val page = HomeLayoutPlanner.pageOfItem(nextItems, toolId) ?: cur.previewPage
            cur.copy(
                draft = d.copy(order = nextOrder, clearOrder = false, undoStack = nextUndo),
                previewPage = page,
                highlightedToolId = toolId,
                moveDialogToolId = null,
                pendingRetryId = null,
                notice = null,
            )
        }
    }

    fun stepMoveTool(toolId: String, delta: Int) {
        val normals = _uiState.value.normalToolIds
        val idx = normals.indexOf(toolId)
        if (idx < 0) return
        moveToolToNormalIndex(toolId, idx + delta)
    }

    fun openMoveDialog(toolId: String?) {
        _uiState.update { it.copy(moveDialogToolId = toolId) }
    }

    fun undo() {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            if (d.undoStack.isEmpty()) return@update cur
            val last = d.undoStack.last()
            val rest = d.undoStack.dropLast(1)
            val ps = d.base.pageSizeFor(d.previewStyle)
            val nextItems = HomeLayoutPlanner.buildMainItems(d.base, last.order, ps)
            val nextPage = HomeLayoutPlanner.clampPage(cur.previewPage, HomeLayoutPlanner.pageCount(nextItems.size, ps))
            cur.copy(
                draft = d.copy(order = last.order, clearOrder = last.clearOrder, undoStack = rest),
                previewPage = nextPage,
                pendingRetryId = null,
                notice = HomeLayoutNotice("已撤销上一步操作", HomeLayoutNoticeKind.INFO),
            )
        }
    }

    /** 恢复默认顺序：仅重置排序，不清空置顶、收藏和隐藏。 */
    fun restoreDefaultOrder() {
        _uiState.update { cur ->
            val d = cur.draft ?: return@update cur
            val defaultOrder = HomeLayoutPlanner.normalizeOrder(emptyList(), d.base.catalog)
            if (d.clearOrder && d.order == defaultOrder) {
                return@update cur.copy(notice = HomeLayoutNotice("当前已是默认顺序", HomeLayoutNoticeKind.INFO))
            }
            val nextUndo = (d.undoStack + OrderUndoEntry(d.order, d.clearOrder)).takeLast(MAX_UNDO)
            cur.copy(
                draft = d.copy(order = defaultOrder, clearOrder = true, undoStack = nextUndo),
                previewPage = 1,
                highlightedToolId = null,
                pendingRetryId = null,
                notice = HomeLayoutNotice("已恢复默认顺序（置顶/收藏/隐藏未变），请点击保存到手环", HomeLayoutNoticeKind.INFO),
            )
        }
    }

    fun requestBack(onConfirmExit: () -> Unit) {
        val d = _uiState.value.draft
        if (d != null && d.isDirty) {
            _uiState.update { it.copy(showDiscardDialog = true) }
        } else {
            onConfirmExit()
        }
    }

    fun dismissDiscardDialog() {
        _uiState.update { it.copy(showDiscardDialog = false) }
    }

    fun dismissStyleSwitchConfirm() {
        _uiState.update { it.copy(showStyleSwitchConfirm = false) }
    }

    /** 点击保存：若勾选了应用样式且当前处于分类/三栏，先弹窗二次确认。 */
    fun requestSave() {
        val cur = _uiState.value
        val d = cur.draft ?: return
        if (cur.saving) return
        if (cur.deviceMismatch) {
            _uiState.update {
                it.copy(
                    notice = HomeLayoutNotice(
                        "已切换设备（当前：${cur.connectedDeviceName}，草稿来源：${d.deviceName}），禁止直接覆盖，请重新载入。",
                        HomeLayoutNoticeKind.ERROR,
                    ),
                )
            }
            return
        }
        if (cur.styleWillLeaveSpecialMode) {
            _uiState.update { it.copy(showStyleSwitchConfirm = true) }
            return
        }
        executeSave()
    }

    fun confirmStyleSwitchAndSave() {
        _uiState.update { it.copy(showStyleSwitchConfirm = false) }
        executeSave()
    }

    private fun executeSave() {
        val cur = _uiState.value
        val d = cur.draft ?: return
        if (cur.saving) return
        val reqId = cur.pendingRetryId ?: HomeLayoutProtocol.newId("set")
        _uiState.update {
            it.copy(
                saving = true,
                pendingRetryId = reqId,
                notice = HomeLayoutNotice("正在保存到手环…", HomeLayoutNoticeKind.INFO),
            )
        }
        saveJob?.cancel()
        saveJob = scope.launch {
            when (val res = repository.saveDraft(d, requestId = reqId)) {
                is SaveLayoutResult.Saved -> {
                    val updatedBase = res.state ?: d.base.copy(
                        order = d.order,
                        hasCustomOrder = !d.clearOrder,
                        layout = if (d.applyStyleOnSave) d.previewStyle else d.base.layout,
                        homeStyle = if (d.applyStyleOnSave) d.previewStyle else d.base.homeStyle,
                    )
                    _uiState.update { state ->
                        state.copy(
                            saving = false,
                            pendingRetryId = null,
                            conflictState = null,
                            draft = d.copy(
                                base = updatedBase,
                                order = updatedBase.order,
                                clearOrder = false,
                                previewStyle = if (d.applyStyleOnSave) updatedBase.initialPreviewStyle else d.previewStyle,
                                applyStyleOnSave = false,
                                undoStack = emptyList(),
                            ),
                            notice = HomeLayoutNotice("已保存到手环", HomeLayoutNoticeKind.SUCCESS),
                        )
                    }
                }
                is SaveLayoutResult.Conflict -> {
                    _uiState.update { state ->
                        state.copy(
                            saving = false,
                            pendingRetryId = null,
                            conflictState = res.latest,
                            notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.WARNING),
                        )
                    }
                }
                is SaveLayoutResult.DeviceChanged -> {
                    _uiState.update { state ->
                        state.copy(
                            saving = false,
                            pendingRetryId = null,
                            notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.ERROR),
                        )
                    }
                }
                is SaveLayoutResult.Unconfirmed -> {
                    // 保留 pendingRetryId：用户再次点击保存可复用同 ID 触发手环幂等回执重放。
                    _uiState.update { state ->
                        state.copy(
                            saving = false,
                            notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.WARNING),
                        )
                    }
                }
                is SaveLayoutResult.Failed -> {
                    _uiState.update { state ->
                        state.copy(
                            saving = false,
                            pendingRetryId = if (res.reason == "send-failed" || res.reason == "timeout" || res.reason == "disconnected") reqId else null,
                            notice = HomeLayoutNotice(res.message, HomeLayoutNoticeKind.ERROR),
                        )
                    }
                }
            }
        }
    }

    /** 冲突处理 1：丢弃草稿并重新载入手环最新配置。 */
    fun resolveConflictReload() {
        val latest = _uiState.value.conflictState
        if (latest == null) {
            load()
            return
        }
        val devName = _uiState.value.draft?.deviceName ?: _uiState.value.connectedDeviceName ?: "手环设备"
        _uiState.update { cur ->
            cur.copy(
                conflictState = null,
                pendingRetryId = null,
                draft = HomeLayoutDraft(
                    deviceName = devName,
                    base = latest,
                    order = latest.order,
                    clearOrder = false,
                    previewStyle = latest.initialPreviewStyle,
                    applyStyleOnSave = false,
                    undoStack = emptyList(),
                ),
                previewPage = 1,
                notice = HomeLayoutNotice("已重新载入手环最新配置", HomeLayoutNoticeKind.INFO),
            )
        }
    }

    /** 冲突处理 2：保留草稿中仍有效的排序并基于最新配置重新确认。 */
    fun resolveConflictKeepDraft() {
        _uiState.update { cur ->
            val latest = cur.conflictState ?: return@update cur
            val d = cur.draft ?: return@update cur.copy(conflictState = null)
            val rebasedOrder = HomeLayoutPlanner.rebaseOrder(d.order, latest.catalog)
            val nextPreview = if (latest.cols == 3 && d.previewStyle == "grid") "grid2"
            else if (latest.cols == 2 && d.previewStyle == "grid2") "grid"
            else d.previewStyle
            cur.copy(
                conflictState = null,
                pendingRetryId = null,
                draft = d.copy(
                    base = latest,
                    order = rebasedOrder,
                    previewStyle = nextPreview,
                ),
                previewPage = 1,
                notice = HomeLayoutNotice("已保留草稿有效排序，请核对预览后再次点击保存到手环", HomeLayoutNoticeKind.INFO),
            )
        }
    }

    fun dismissConflictDialog() {
        _uiState.update { it.copy(conflictState = null) }
    }

    fun clear() {
        loadJob?.cancel()
        saveJob?.cancel()
        observeJobs.forEach { it.cancel() }
        observeJobs.clear()
        scope.cancel()
    }

    companion object {
        const val MAX_UNDO = 20
    }
}
