package com.lkjhg.bandbox.ui.homelayout

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutDraft
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutLoadStatus
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutNotice
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutNoticeKind
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutPlanner
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutUiState
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutViewModel
import com.lkjhg.bandbox.feature.homelayout.HomePreviewCatalog
import com.lkjhg.bandbox.feature.homelayout.HomePreviewItem
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.BandBoxTopBar
import com.lkjhg.bandbox.ui.components.LocalBottomInset
import com.lkjhg.bandbox.ui.components.LocalTopInset
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * 「手环主页布局」独立编辑器：
 * - 上方常驻手环实时预览（单/双栏切换、页内纵向滚动、左右翻页、点击放大）；
 * - 中间独立滚动排序列表（长按拖动手柄跨页拖拽 + 边缘自动滚动 + ↑/↓ + 搜索 + 指定位置）；
 * - 底部固定保存操作（可选「同时应用预览样式」+ 状态提示 + 保存到手环）。
 */
@Composable
fun HomeLayoutScreen(
    onBack: () -> Unit,
    registerBackGuard: ((() -> Boolean)?) -> Unit = {},
) {
    val palette = BandBoxTheme.palette
    val topInset = LocalTopInset.current
    val bottomInset = LocalBottomInset.current
    val scope = rememberCoroutineScope()

    val viewModel = remember {
        HomeLayoutViewModel(
            client = AppContainer.client,
            repository = AppContainer.homeLayoutRepository,
        )
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.load()
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.clear() }
    }

    val handleBack: () -> Unit = {
        viewModel.requestBack(onConfirmExit = onBack)
    }

    // 系统返回键 / 预测性返回：有未保存修改时弹放弃确认。
    BackHandler(enabled = uiState.draft?.isDirty == true) {
        viewModel.requestBack(onConfirmExit = onBack)
    }

    // 边缘滑动返回拦截（供 BandBoxApp edgeBackGesture 查询）。
    val latestDirty by rememberUpdatedState(uiState.draft?.isDirty == true)
    DisposableEffect(registerBackGuard) {
        registerBackGuard {
            if (latestDirty) {
                viewModel.requestBack(onConfirmExit = onBack)
                true
            } else {
                false
            }
        }
        onDispose { registerBackGuard(null) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        BandBoxTopBar(
            title = "手环主页布局",
            onBack = handleBack,
            actions = {
                if (uiState.draft != null) {
                    Text(
                        text = "恢复默认",
                        style = BandBoxTheme.typography.bodySecondary.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.brandPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { viewModel.restoreDefaultOrder() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            },
        )

        when (val st = uiState.status) {
            is HomeLayoutLoadStatus.Loading -> {
                LoadingStateView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = bottomInset),
                )
            }
            is HomeLayoutLoadStatus.Disconnected -> {
                DisconnectedStateView(
                    message = st.message,
                    onConnectAndWake = { viewModel.connectAndWake() },
                    onRetry = { viewModel.load() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = bottomInset),
                )
            }
            is HomeLayoutLoadStatus.Unsupported -> {
                InfoStateView(
                    title = "暂不支持此设备或版本",
                    message = st.message,
                    actionLabel = "重新检测",
                    onAction = { viewModel.load() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = bottomInset),
                )
            }
            is HomeLayoutLoadStatus.Error -> {
                InfoStateView(
                    title = "读取失败",
                    message = st.message,
                    actionLabel = "重试",
                    onAction = { viewModel.load() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = bottomInset),
                )
            }
            is HomeLayoutLoadStatus.Ready -> {
                val draft = uiState.draft
                if (draft != null) {
                    EditorContent(
                        uiState = uiState,
                        draft = draft,
                        viewModel = viewModel,
                        bottomInset = bottomInset,
                        onScrollToTool = { /* 由内部 LazyListState 处理 */ },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }

    // 1) 放大预览弹窗。
    val draft = uiState.draft
    val spec = draft?.let { HomePreviewCatalog.profileSpec(it.base.profile) }
    if (uiState.showEnlargePreview && draft != null && spec != null) {
        val styleName = HomePreviewCatalog.layoutDisplayName(draft.previewStyle, draft.base.cols, draft.base.shape)
        val scrollHint = if (draft.base.isCircle && draft.previewStyle != "list") "可左右滑翻页 · 每页 ${uiState.activePageSize} 项" else "可左右滑翻页、列表内纵向滚动"
        BandBoxDialog(
            title = "${spec.label} · 放大预览",
            summary = "$styleName · " +
                "${if (draft.base.showToday) "显示目标日" else "收起目标日"}" +
                "${if (draft.base.lowPerf) " · 低性能纯色" else ""} · $scrollHint",
            onDismissRequest = { viewModel.toggleEnlargePreview(false) },
            content = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WatchHomePreview(
                        spec = spec,
                        previewStyle = draft.previewStyle,
                        showToday = draft.base.showToday,
                        lowPerf = draft.base.lowPerf,
                        items = uiState.previewItems,
                        page = uiState.previewPage,
                        pageCount = uiState.pageCount,
                        highlightedToolId = uiState.highlightedToolId,
                        onPageChange = { viewModel.setPreviewPage(it) },
                        pageSize = uiState.activePageSize,
                        maxWidth = 280.dp,
                        maxHeight = 420.dp,
                    )
                }
            },
            actions = {
                BandBoxDialogButton(
                    text = "关闭",
                    onClick = { viewModel.toggleEnlargePreview(false) },
                    primary = true,
                )
            },
        )
    }

    // 2) 放弃未保存修改确认。
    if (uiState.showDiscardDialog) {
        BandBoxDialog(
            title = "放弃未保存修改？",
            summary = "你对首页布局的调整尚未保存到手环，返回后本次草稿将被丢弃。",
            onDismissRequest = { viewModel.dismissDiscardDialog() },
            actions = {
                BandBoxDialogButton(
                    text = "放弃修改",
                    onClick = {
                        viewModel.dismissDiscardDialog()
                        onBack()
                    },
                    danger = true,
                )
                BandBoxDialogButton(
                    text = "继续编辑",
                    onClick = { viewModel.dismissDiscardDialog() },
                )
            },
        )
    }

    // 3) 切换离开分类 / 三栏模式确认。
    if (uiState.showStyleSwitchConfirm && draft != null) {
        val fromName = HomePreviewCatalog.layoutDisplayName(draft.base.layout, draft.base.cols, draft.base.shape)
        val toName = HomePreviewCatalog.layoutDisplayName(draft.previewStyle, draft.base.cols, draft.base.shape)
        BandBoxDialog(
            title = "切换手环首页样式？",
            summary = "手环当前处于「$fromName」模式，勾选「同时应用预览样式」后，保存将把首页切换为「$toName」并应用新的工具顺序。",
            onDismissRequest = { viewModel.dismissStyleSwitchConfirm() },
            actions = {
                BandBoxDialogButton(
                    text = "确认切换并保存",
                    onClick = { viewModel.confirmStyleSwitchAndSave() },
                    primary = true,
                )
                BandBoxDialogButton(
                    text = "取消",
                    onClick = { viewModel.dismissStyleSwitchConfirm() },
                )
            },
        )
    }

    // 4) 配置冲突处理弹窗。
    if (uiState.conflictState != null) {
        BandBoxDialog(
            title = "手环配置已发生变化",
            summary = "在你编辑期间，手环上的排序、置顶、隐藏或样式已被修改。请选择处理方式：",
            onDismissRequest = { viewModel.dismissConflictDialog() },
            actions = {
                BandBoxDialogButton(
                    text = "保留草稿有效排序并重新确认",
                    onClick = { viewModel.resolveConflictKeepDraft() },
                    primary = true,
                )
                BandBoxDialogButton(
                    text = "重新载入手环最新配置",
                    onClick = { viewModel.resolveConflictReload() },
                )
                BandBoxDialogButton(
                    text = "暂不处理",
                    onClick = { viewModel.dismissConflictDialog() },
                )
            },
        )
    }

    // 5) 移动到指定位置弹窗。
    val moveToolId = uiState.moveDialogToolId
    if (moveToolId != null && draft != null) {
        val normals = uiState.normalToolIds
        val currentIdx = normals.indexOf(moveToolId)
        val meta = HomePreviewCatalog.toolMeta(moveToolId, draft.base.favCount)
        var targetText by remember(moveToolId) {
            mutableStateOf(if (currentIdx >= 0) (currentIdx + 1).toString() else "1")
        }
        val maxPos = normals.size.coerceAtLeast(1)
        val parsedPos = targetText.trim().toIntOrNull()
        val validPos = parsedPos != null && parsedPos in 1..maxPos

        BandBoxDialog(
            title = "移动「${meta.name}」",
            summary = "输入目标位置（1 ～ $maxPos），置顶与收藏入口始终固定在最前，设置固定在末尾。",
            onDismissRequest = { viewModel.openMoveDialog(null) },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BandBoxTextField(
                        value = targetText,
                        onValueChange = { targetText = it.filter(Char::isDigit).take(3) },
                        label = "目标序号（1 - $maxPos）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryButton(
                            text = "移到第 1 位",
                            onClick = { viewModel.moveToolToNormalIndex(moveToolId, 0) },
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryButton(
                            text = "移到末尾",
                            onClick = { viewModel.moveToolToNormalIndex(moveToolId, maxPos - 1) },
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            },
            actions = {
                BandBoxDialogButton(
                    text = "确定移动",
                    enabled = validPos,
                    onClick = {
                        if (parsedPos != null) {
                            viewModel.moveToolToNormalIndex(moveToolId, parsedPos - 1)
                        }
                    },
                    primary = true,
                )
                BandBoxDialogButton(
                    text = "取消",
                    onClick = { viewModel.openMoveDialog(null) },
                )
            },
        )
    }

    // 避免未使用变量告警（保留 topInset 供后续适配）。
    @Suppress("UNUSED_EXPRESSION")
    topInset
    @Suppress("UNUSED_EXPRESSION")
    scope
}

@Composable
private fun EditorContent(
    uiState: HomeLayoutUiState,
    draft: HomeLayoutDraft,
    viewModel: HomeLayoutViewModel,
    bottomInset: androidx.compose.ui.unit.Dp,
    onScrollToTool: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val spec = HomePreviewCatalog.profileSpec(draft.base.profile) ?: return

    val allPreviewItems = uiState.previewItems
    val lockedTop = remember(allPreviewItems) {
        allPreviewItems.filter { it.kind == HomePreviewItem.Kind.PINNED || it.kind == HomePreviewItem.Kind.FAV_ENTRY }
    }
    val normalItems = remember(allPreviewItems) {
        allPreviewItems.filter { it.kind == HomePreviewItem.Kind.NORMAL }
    }
    val settingsItem = remember(allPreviewItems) {
        allPreviewItems.firstOrNull { it.kind == HomePreviewItem.Kind.SETTINGS }
    }
    val hiddenItems = uiState.hiddenItems

    val query = uiState.searchQuery.trim()
    val filteredNormalItems = remember(normalItems, query) {
        if (query.isEmpty()) normalItems
        else normalItems.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.id.contains(query, ignoreCase = true) ||
                it.desc.contains(query, ignoreCase = true)
        }
    }

    val listState = rememberLazyListState()
    var draggedId by remember { mutableStateOf<String?>(null) }
    var draggedCenterY by remember { mutableFloatStateOf(0f) }
    var dragBeforeOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragBeforeClear by remember { mutableStateOf(false) }

    val latestNormalItems by rememberUpdatedState(normalItems)
    val latestDraft by rememberUpdatedState(draft)

    // 边缘自动滚动：拖到列表顶/底边缘时持续滚动，支持直接从最后一页拖回第一页。
    val edgeThresholdPx = with(density) { 68.dp.toPx() }
    LaunchedEffect(draggedId) {
        val activeId = draggedId ?: return@LaunchedEffect
        while (draggedId == activeId) {
            val layoutInfo = listState.layoutInfo
            val vpStart = layoutInfo.viewportStartOffset.toFloat()
            val vpEnd = layoutInfo.viewportEndOffset.toFloat()
            val scrollSpeed = when {
                draggedCenterY < vpStart + edgeThresholdPx -> {
                    val ratio = ((vpStart + edgeThresholdPx - draggedCenterY) / edgeThresholdPx).coerceIn(0f, 1f)
                    -(6f + ratio * 22f)
                }
                draggedCenterY > vpEnd - edgeThresholdPx -> {
                    val ratio = ((draggedCenterY - (vpEnd - edgeThresholdPx)) / edgeThresholdPx).coerceIn(0f, 1f)
                    6f + ratio * 22f
                }
                else -> 0f
            }
            if (scrollSpeed != 0f) {
                listState.scrollBy(scrollSpeed)
                // 滚动后再次检测落点并即时切换目标槽位。
                val visibleNormals = listState.layoutInfo.visibleItemsInfo.filter {
                    (it.key as? String)?.startsWith("normal:") == true
                }
                val currentIdx = latestNormalItems.indexOfFirst { it.id == activeId }
                val target = visibleNormals.firstOrNull { info ->
                    draggedCenterY >= info.offset && draggedCenterY <= info.offset + info.size
                }
                val targetId = (target?.key as? String)?.removePrefix("normal:")
                val targetIdx = targetId?.let { tid -> latestNormalItems.indexOfFirst { it.id == tid } } ?: -1
                if (currentIdx >= 0 && targetIdx >= 0 && targetIdx != currentIdx) {
                    viewModel.dragMoveTool(activeId, targetIdx)
                }
            }
            delay(16L)
        }
    }

    Column(modifier = modifier) {
        // 1) 上方常驻实时预览区。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val statusText = when {
                uiState.deviceMismatch -> "${uiState.connectedDeviceName} · 设备已切换（禁止覆盖）"
                uiState.connection == ConnectionState.CONNECTED -> "${draft.deviceName} · 已连接"
                else -> "${draft.deviceName} · 已断连（可继续编辑）"
            }
            val statusColor = when {
                uiState.deviceMismatch -> palette.statusDanger
                uiState.connection == ConnectionState.CONNECTED -> palette.statusConnected
                else -> palette.statusWarning
            }
            Text(
                text = statusText,
                style = BandBoxTheme.typography.caption,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(6.dp))

            val styleModes = remember(draft.base.cols) {
                listOf("list", draft.base.dualLayoutMode)
            }
            val styleLabels = remember(draft.base.isCircle) {
                listOf("单栏", if (draft.base.isCircle) "3-4-3" else "双栏")
            }
            val selectedIdx = styleModes.indexOf(draft.previewStyle).coerceAtLeast(0)
            BandBoxSegmentedControl(
                labels = styleLabels,
                selectedIndex = selectedIdx,
                onSelect = { idx -> viewModel.selectPreviewStyle(styleModes[idx]) },
                modifier = Modifier.width(188.dp),
                height = 34.dp,
            )

            Spacer(Modifier.height(8.dp))

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                WatchHomePreview(
                    spec = spec,
                    previewStyle = draft.previewStyle,
                    showToday = draft.base.showToday,
                    lowPerf = draft.base.lowPerf,
                    items = allPreviewItems,
                    page = uiState.previewPage,
                    pageCount = uiState.pageCount,
                    highlightedToolId = uiState.highlightedToolId,
                    onPageChange = { viewModel.setPreviewPage(it) },
                    pageSize = uiState.activePageSize,
                    maxWidth = 196.dp,
                    maxHeight = 236.dp,
                    onEnlarge = { viewModel.toggleEnlargePreview(true) },
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surfaceSubtle)
                        .clickable { viewModel.toggleEnlargePreview(true) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BandBoxIcon(
                            icon = BandBoxIcons.FullScreen,
                            contentDescription = "放大预览",
                            modifier = Modifier.size(13.dp),
                            tint = palette.textSecondary,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "放大",
                            style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp),
                            color = palette.textSecondary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // 预览页码控制条。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PreviewPageArrow(
                    icon = BandBoxIcons.ChevronLeft,
                    enabled = uiState.previewPage > 1,
                    contentDescription = "上一页",
                    onClick = { viewModel.stepPreviewPage(-1) },
                )
                Text(
                    text = "第 ${uiState.previewPage} / ${uiState.pageCount} 页",
                    style = BandBoxTheme.typography.bodySecondary.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.textPrimary,
                )
                PreviewPageArrow(
                    icon = BandBoxIcons.ChevronRight,
                    enabled = uiState.previewPage < uiState.pageCount,
                    contentDescription = "下一页",
                    onClick = { viewModel.stepPreviewPage(1) },
                )
            }

            Spacer(Modifier.height(6.dp))
        }

        // 2) 中间功能排序头栏（含撤销 + 搜索）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "功能排序",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (draft.canUndo) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surfaceSubtle)
                        .clickable { viewModel.undo() }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Undo,
                        contentDescription = "撤销",
                        modifier = Modifier.size(14.dp),
                        tint = palette.brandPrimary,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "撤销",
                        style = BandBoxTheme.typography.caption.copy(color = palette.brandPrimary),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (uiState.searchOpen) palette.brandContainer else palette.surfaceSubtle)
                    .clickable { viewModel.toggleSearchOpen(!uiState.searchOpen) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BandBoxIcon(
                    icon = BandBoxIcons.Search,
                    contentDescription = "搜索",
                    modifier = Modifier.size(14.dp),
                    tint = if (uiState.searchOpen) palette.brandPrimary else palette.textSecondary,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (uiState.searchOpen) "收起" else "搜索",
                    style = BandBoxTheme.typography.caption,
                    color = if (uiState.searchOpen) palette.brandPrimary else palette.textSecondary,
                )
            }
        }

        AnimatedVisibility(visible = uiState.searchOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BandBoxTextField(
                    value = uiState.searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    placeholder = "搜索工具名 / ID（共 ${normalItems.size} 项可排序）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = if (uiState.searchQuery.isNotEmpty()) {
                        {
                            BandBoxIcon(
                                icon = BandBoxIcons.Clear,
                                contentDescription = "清除搜索",
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { viewModel.updateSearchQuery("") },
                                tint = palette.textSecondary,
                            )
                        }
                    } else null,
                )
            }
        }

        BandBoxDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // 3) 独立滚动的排序列表。
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 置顶与收藏入口（搜索时隐藏以突出结果）。
            if (query.isEmpty() && lockedTop.isNotEmpty()) {
                itemsIndexed(lockedTop, key = { _, it -> "locked_top:${it.id}" }) { _, item ->
                    LockedToolRow(
                        item = item,
                        badge = if (item.kind == HomePreviewItem.Kind.PINNED) "置顶" else "收藏入口",
                        onClick = { viewModel.focusTool(item.id) },
                    )
                }
            }

            if (query.isNotEmpty() && filteredNormalItems.isEmpty()) {
                item(key = "search_empty") {
                    Text(
                        text = "未找到匹配的可排序工具",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            }

            itemsIndexed(
                items = filteredNormalItems,
                key = { _, item -> "normal:${item.id}" },
            ) { idx, item ->
                val normalIndex = normalItems.indexOfFirst { it.id == item.id }
                val prevPage = if (query.isEmpty() && idx > 0) filteredNormalItems[idx - 1].previewPage else null
                val showPageTag = query.isEmpty() && item.previewPage != null && (idx == 0 || item.previewPage != prevPage)
                val isDragging = draggedId == item.id
                val isHighlighted = uiState.highlightedToolId == item.id

                val visibleInfo = if (isDragging) {
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "normal:${item.id}" }
                } else null
                val translationY = if (isDragging && visibleInfo != null) {
                    draggedCenterY - (visibleInfo.offset + visibleInfo.size / 2f)
                } else 0f

                Column(
                    modifier = Modifier
                        .zIndex(if (isDragging) 10f else 0f)
                        .graphicsLayer { this.translationY = translationY },
                ) {
                    if (showPageTag) {
                        Text(
                            text = "第 ${item.previewPage} 页",
                            style = BandBoxTheme.typography.caption.copy(fontSize = 11.5.sp),
                            color = palette.textSecondary,
                            modifier = Modifier.padding(start = 6.dp, top = if (idx == 0) 0.dp else 4.dp, bottom = 4.dp),
                        )
                    }
                    SortableToolRow(
                        item = item,
                        rank = item.normalRank ?: (normalIndex + 1),
                        canMoveUp = normalIndex > 0,
                        canMoveDown = normalIndex in 0 until normalItems.lastIndex,
                        isDragging = isDragging,
                        isHighlighted = isHighlighted,
                        dragEnabled = query.isEmpty(),
                        dragModifier = if (query.isEmpty()) {
                            Modifier.pointerInput(item.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        val info = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == "normal:${item.id}" }
                                        draggedId = item.id
                                        dragBeforeOrder = latestDraft.order
                                        dragBeforeClear = latestDraft.clearOrder
                                        draggedCenterY = if (info != null) {
                                            info.offset + info.size / 2f
                                        } else 0f
                                        viewModel.beginDrag(item.id)
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        draggedCenterY += dragAmount.y
                                        val activeId = draggedId ?: return@detectDragGesturesAfterLongPress
                                        val visibleNormals = listState.layoutInfo.visibleItemsInfo.filter {
                                            (it.key as? String)?.startsWith("normal:") == true
                                        }
                                        val curIdx = latestNormalItems.indexOfFirst { it.id == activeId }
                                        val target = visibleNormals.firstOrNull { info ->
                                            draggedCenterY >= info.offset && draggedCenterY <= info.offset + info.size
                                        }
                                        val targetId = (target?.key as? String)?.removePrefix("normal:")
                                        val targetIdx = targetId?.let { tid ->
                                            latestNormalItems.indexOfFirst { it.id == tid }
                                        } ?: -1
                                        if (curIdx >= 0 && targetIdx >= 0 && targetIdx != curIdx) {
                                            viewModel.dragMoveTool(activeId, targetIdx)
                                        }
                                    },
                                    onDragEnd = {
                                        if (draggedId != null) {
                                            viewModel.commitDrag(dragBeforeOrder, dragBeforeClear)
                                            draggedId = null
                                        }
                                    },
                                    onDragCancel = {
                                        if (draggedId != null) {
                                            viewModel.commitDrag(dragBeforeOrder, dragBeforeClear)
                                            draggedId = null
                                        }
                                    },
                                )
                            }
                        } else Modifier,
                        onRowClick = {
                            if (query.isNotEmpty()) {
                                viewModel.focusTool(item.id)
                                viewModel.toggleSearchOpen(false)
                                scope.launch {
                                    val targetListIdx = lockedTop.size + normalIndex
                                    if (targetListIdx >= 0) listState.animateScrollToItem(targetListIdx)
                                }
                                onScrollToTool(item.id)
                            } else {
                                viewModel.focusTool(item.id)
                                viewModel.openMoveDialog(item.id)
                            }
                        },
                        onMoveUp = { viewModel.stepMoveTool(item.id, -1) },
                        onMoveDown = { viewModel.stepMoveTool(item.id, 1) },
                    )
                }
            }

            // 固定末尾：设置入口。
            if (query.isEmpty() && settingsItem != null) {
                item(key = "locked_settings") {
                    LockedToolRow(
                        item = settingsItem,
                        badge = "固定末尾",
                        onClick = { viewModel.focusTool(settingsItem.id) },
                    )
                }
            }

            // 已隐藏工具（保留原顺序位置，不参与拖动）。
            if (query.isEmpty() && hiddenItems.isNotEmpty()) {
                item(key = "hidden_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { viewModel.toggleHiddenExpanded() }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BandBoxIcon(
                            icon = BandBoxIcons.Hide,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = palette.textSecondary,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "已隐藏工具（${hiddenItems.size}，保留原顺序位置）",
                            style = BandBoxTheme.typography.caption,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        CompactArrowIcon(
                            up = !uiState.hiddenExpanded,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (uiState.hiddenExpanded) {
                    itemsIndexed(hiddenItems, key = { _, it -> "hidden:${it.id}" }) { _, item ->
                        LockedToolRow(
                            item = item,
                            badge = "已隐藏",
                            onClick = {},
                            dimmed = true,
                        )
                    }
                }
            }
        }

        // 4) 底部固定保存栏（仅顶部细分割线，HyperOS 无多余外框）。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surfaceCard),
        ) {
            BandBoxDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .padding(bottom = bottomInset),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                uiState.notice?.let { NoticeBanner(notice = it) }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { viewModel.setApplyStyleOnSave(!draft.applyStyleOnSave) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val checked = draft.applyStyleOnSave
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (checked) palette.brandPrimary else Color.Transparent)
                            .border(
                                width = if (checked) 0.dp else 1.5.dp,
                                color = if (checked) Color.Transparent else palette.textSecondary.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(6.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (checked) {
                            BandBoxIcon(
                                icon = BandBoxIcons.Ok,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = Color.White,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "同时应用预览样式（${HomePreviewCatalog.layoutDisplayName(draft.previewStyle, draft.base.cols, draft.base.shape)}）",
                            style = BandBoxTheme.typography.bodySecondary,
                            color = palette.textPrimary,
                        )
                        if (uiState.styleWillLeaveSpecialMode) {
                            Text(
                                text = "注意：手环当前为「${HomePreviewCatalog.layoutDisplayName(draft.base.layout, draft.base.cols, draft.base.shape)}」，保存将切换为所选样式",
                                style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp),
                                color = palette.statusWarning,
                            )
                        }
                    }
                }

                if (uiState.deviceMismatch) {
                    SecondaryButton(
                        text = "重新载入当前设备配置",
                        onClick = { viewModel.load() },
                        compact = true,
                    )
                } else {
                    PrimaryButton(
                        text = if (uiState.saving) "正在保存到手环…" else "保存到手环",
                        enabled = !uiState.saving,
                        onClick = { viewModel.requestSave() },
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewPageArrow(
    icon: top.yukonga.miuix.kmp.symbol.VariableSymbol,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(palette.surfaceSubtle)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BandBoxIcon(
            icon = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(16.dp),
            tint = if (enabled) palette.brandPrimary else palette.textSecondary.copy(alpha = 0.35f),
        )
    }
}

@Composable
private fun SortableToolRow(
    item: HomePreviewItem,
    rank: Int,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isDragging: Boolean,
    isHighlighted: Boolean,
    dragEnabled: Boolean,
    dragModifier: Modifier,
    onRowClick: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val iconBmp = rememberPreviewAsset(item.iconAsset)
    val bgColor = when {
        isDragging -> if (palette.isDark) Color(0xFF1F2B44) else Color(0xFFEAF2FF)
        isHighlighted -> if (palette.isDark) Color(0xFF1B2740) else Color(0xFFF0F6FF)
        else -> palette.surfaceCard
    }
    val borderColor = if (isDragging || isHighlighted) palette.brandPrimary else palette.cardBorder

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isDragging) Modifier.shadow(6.dp, RoundedCornerShape(16.dp)) else Modifier)
            .squircleSurface(color = bgColor, cornerRadius = 16.dp)
            .border(if (isDragging || isHighlighted) 1.dp else 0.5.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable { onRowClick() }
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 拖动手柄（长按开始拖动）。
        Box(
            modifier = Modifier
                .size(width = 32.dp, height = 36.dp)
                .then(dragModifier),
            contentAlignment = Alignment.Center,
        ) {
            BandBoxIcon(
                icon = BandBoxIcons.DragHandle,
                contentDescription = "长按拖动排序",
                modifier = Modifier.size(18.dp),
                tint = if (dragEnabled) palette.textSecondary else palette.textSecondary.copy(alpha = 0.25f),
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF141C2E)),
            contentAlignment = Alignment.Center,
        ) {
            if (iconBmp != null) {
                Image(
                    bitmap = iconBmp,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = item.name,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$rank",
            style = BandBoxTheme.typography.caption.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.SemiBold,
            ),
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = canMoveUp, onClick = onMoveUp),
            contentAlignment = Alignment.Center,
        ) {
            CompactArrowIcon(
                up = true,
                tint = if (canMoveUp) palette.textPrimary else palette.textSecondary.copy(alpha = 0.25f),
                modifier = Modifier.size(15.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = canMoveDown, onClick = onMoveDown),
            contentAlignment = Alignment.Center,
        ) {
            CompactArrowIcon(
                up = false,
                tint = if (canMoveDown) palette.textPrimary else palette.textSecondary.copy(alpha = 0.25f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

/** 清晰的上 / 下排序箭头图标（替代 Miuix 折叠角落符号，确保语义直观）。 */
@Composable
private fun CompactArrowIcon(
    up: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(
            width = minOf(w, h) * 0.13f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        val cx = w * 0.5f
        val topY = h * 0.22f
        val botY = h * 0.78f
        val wing = w * 0.28f
        val shaft = Path().apply {
            moveTo(cx, topY)
            lineTo(cx, botY)
        }
        val head = Path().apply {
            if (up) {
                moveTo(cx - wing, topY + h * 0.26f)
                lineTo(cx, topY)
                lineTo(cx + wing, topY + h * 0.26f)
            } else {
                moveTo(cx - wing, botY - h * 0.26f)
                lineTo(cx, botY)
                lineTo(cx + wing, botY - h * 0.26f)
            }
        }
        drawPath(shaft, color = tint, style = stroke)
        drawPath(head, color = tint, style = stroke)
    }
}

@Composable
private fun LockedToolRow(
    item: HomePreviewItem,
    badge: String,
    onClick: () -> Unit,
    dimmed: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val iconBmp = rememberPreviewAsset(item.iconAsset)
    val alpha = if (dimmed) 0.55f else 1f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = palette.surfaceSubtle, cornerRadius = 16.dp)
            .clickable(enabled = !dimmed, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BandBoxIcon(
            icon = BandBoxIcons.Lock,
            contentDescription = "已锁定",
            modifier = Modifier.size(15.dp),
            tint = palette.textSecondary.copy(alpha = alpha),
        )
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF141C2E)),
            contentAlignment = Alignment.Center,
        ) {
            if (iconBmp != null) {
                Image(
                    bitmap = iconBmp,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    contentScale = ContentScale.Fit,
                    alpha = alpha,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = item.name,
            style = BandBoxTheme.typography.bodySecondary.copy(fontWeight = FontWeight.Medium),
            color = palette.textPrimary.copy(alpha = alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        StatusChip(
            text = badge,
            color = palette.textSecondary,
            container = palette.surfaceCard,
        )
    }
}

@Composable
private fun NoticeBanner(notice: HomeLayoutNotice) {
    val palette = BandBoxTheme.palette
    val (fg, bg) = when (notice.kind) {
        HomeLayoutNoticeKind.SUCCESS -> palette.statusConnected to palette.statusConnectedContainer
        HomeLayoutNoticeKind.WARNING -> palette.statusWarning to palette.statusWarningContainer
        HomeLayoutNoticeKind.ERROR -> palette.statusDanger to palette.statusDangerContainer
        HomeLayoutNoticeKind.INFO -> palette.brandPrimary to palette.brandContainer
    }
    Text(
        text = notice.text,
        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Medium),
        color = fg,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun LoadingStateView(modifier: Modifier = Modifier) {
    val palette = BandBoxTheme.palette
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            text = "正在读取手环当前主页配置…",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun DisconnectedStateView(
    message: String,
    onConnectAndWake: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BandBoxCard(cornerRadius = 22.dp, contentPadding = PaddingValues(20.dp)) {
            Text(
                text = "未连接到手环",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(16.dp))
            PrimaryButton(text = "连接并唤醒手环", onClick = onConnectAndWake)
            Spacer(Modifier.height(8.dp))
            SecondaryButton(text = "重新读取", onClick = onRetry, neutral = true)
        }
    }
}

@Composable
private fun InfoStateView(
    title: String,
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BandBoxCard(cornerRadius = 22.dp, contentPadding = PaddingValues(20.dp)) {
            Text(
                text = title,
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(16.dp))
            PrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}
