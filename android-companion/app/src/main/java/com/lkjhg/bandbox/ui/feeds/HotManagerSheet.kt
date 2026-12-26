package com.lkjhg.bandbox.ui.feeds

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.lkjhg.bandbox.feature.feeds.HotPlatformStatus
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text

/** 热搜底部面板内部路由。 */
internal sealed interface HotSheetRoute {
    data object Picker : HotSheetRoute
    data object Manage : HotSheetRoute
    data object Sort : HotSheetRoute
    data object BackupSource : HotSheetRoute
}

/**
 * 热搜平台选择、启停管理、拖拽排序与备用数据源面板（单容器管理）。
 */
@Composable
internal fun HotManagerSheet(
    route: HotSheetRoute?,
    state: HotRssViewModel.HotUiState,
    onSelectPlatform: (String) -> Unit,
    onSetEnabled: (String, Boolean) -> Unit,
    onSaveOrder: (List<String>) -> Unit,
    onResetPlatform: (String) -> Unit,
    onDailyHotInput: (String) -> Unit,
    onSaveDailyHot: () -> Unit,
    onClearDailyHot: () -> Unit,
    onTestDailyHot: () -> Unit,
    onNavigate: (HotSheetRoute) -> Unit,
    onDismiss: () -> Unit,
    onConsumeToast: (Long) -> Unit,
) {
    val active = route != null
    var lastRoute by remember { mutableStateOf<HotSheetRoute>(HotSheetRoute.Picker) }
    if (route != null) lastRoute = route

    var errorDetailTarget by remember { mutableStateOf<HotPlatformStatus?>(null) }

    val sheetSize = when (lastRoute) {
        HotSheetRoute.Picker -> FeedSheetSize.HALF
        else -> FeedSheetSize.LARGE
    }

    val handleBack: () -> Unit = {
        when (route) {
            HotSheetRoute.Sort -> onNavigate(HotSheetRoute.Manage)
            HotSheetRoute.BackupSource -> onNavigate(HotSheetRoute.Manage)
            else -> onDismiss()
        }
    }

    FeedSheetContainer(
        show = active,
        size = sheetSize,
        onDismissRequest = onDismiss,
        onBackPress = handleBack,
        toastEvent = state.toast,
        onConsumeToast = onConsumeToast,
    ) { _, _ ->
        FeedSheetViewTransition(
            targetState = lastRoute,
            depthOf = {
                when (it) {
                    HotSheetRoute.Picker -> 0
                    HotSheetRoute.Manage -> 1
                    HotSheetRoute.Sort -> 2
                    HotSheetRoute.BackupSource -> 2
                }
            },
            modifier = Modifier.then(
                if (sheetSize == FeedSheetSize.LARGE) Modifier.weight(1f) else Modifier,
            ),
        ) { current ->
            when (current) {
                HotSheetRoute.Picker -> HotPickerContent(
                    state = state,
                    onSelect = { id ->
                        onSelectPlatform(id)
                        onDismiss()
                    },
                    onOpenManager = { onNavigate(HotSheetRoute.Manage) },
                )
                HotSheetRoute.Manage -> HotManageContent(
                    state = state,
                    onSetEnabled = onSetEnabled,
                    onOpenSort = { onNavigate(HotSheetRoute.Sort) },
                    onOpenBackup = { onNavigate(HotSheetRoute.BackupSource) },
                    onOpenErrorDetail = { errorDetailTarget = it },
                    onClose = onDismiss,
                )
                HotSheetRoute.Sort -> HotSortContent(
                    enabledPlatforms = state.statuses.filter { it.enabled },
                    onSave = { orderedIds ->
                        onSaveOrder(orderedIds)
                        onNavigate(HotSheetRoute.Manage)
                    },
                    onBack = { onNavigate(HotSheetRoute.Manage) },
                )
                HotSheetRoute.BackupSource -> HotBackupSourceContent(
                    state = state,
                    onInputChange = onDailyHotInput,
                    onSave = onSaveDailyHot,
                    onClear = onClearDailyHot,
                    onTest = onTestDailyHot,
                    onBack = { onNavigate(HotSheetRoute.Manage) },
                )
            }
        }
    }

    errorDetailTarget?.let { target ->
        val latest = state.statuses.firstOrNull { it.id == target.id } ?: target
        val statusTitle = when {
            latest.blocked -> "源站访问受限"
            latest.pausedUntil > System.currentTimeMillis() -> "已自动暂停请求"
            latest.failCount >= 3 -> "连续获取失败"
            else -> "最近获取异常"
        }
        val detailMsg = buildString {
            append("状态：")
            append(statusTitle)
            if (latest.failCount > 0) append("\n连续失败：${latest.failCount} 次")
            if (latest.lastError.isNotBlank()) append("\n原因：${latest.lastError}")
            if (latest.blocked) append("\n说明：遇到访问限制或验证要求时已停止直连，不会回退至备用源。")
        }
        BandBoxDialog(
            title = latest.name,
            summary = detailMsg,
            onDismissRequest = { errorDetailTarget = null },
            actions = {
                BandBoxDialogButton(
                    text = "解除限制并重试",
                    primary = true,
                    onClick = {
                        onResetPlatform(latest.id)
                        errorDetailTarget = null
                    },
                )
                if (latest.enabled) {
                    BandBoxDialogButton(
                        text = "停用该平台",
                        danger = true,
                        onClick = {
                            onSetEnabled(latest.id, false)
                            errorDetailTarget = null
                        },
                    )
                }
                BandBoxDialogButton(
                    text = "关闭",
                    onClick = { errorDetailTarget = null },
                )
            },
        )
    }
}

@Composable
private fun HotPickerContent(
    state: HotRssViewModel.HotUiState,
    onSelect: (String) -> Unit,
    onOpenManager: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val enabled = state.statuses.filter { it.enabled }

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "切换平台",
            trailing = {
                FeedActionTextButton(
                    text = "管理平台",
                    onClick = onOpenManager,
                )
            },
        )
        if (enabled.isEmpty()) {
            FeedEmptyState(
                icon = BandBoxIcons.Hot,
                title = "暂无已启用的平台",
                subtitle = "点击右上角管理平台进行开启",
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
            ) {
                itemsIndexed(
                    items = enabled,
                    key = { _, item -> item.id },
                ) { idx, platform ->
                    if (idx > 0) BandBoxDivider()
                    val selected = platform.id == state.selectedPlatform
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(role = Role.RadioButton) { onSelect(platform.id) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = platform.name,
                            style = BandBoxTheme.typography.body.copy(
                                fontSize = 16.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) palette.brandPrimary else palette.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            BandBoxIcon(
                                icon = BandBoxIcons.Ok,
                                contentDescription = "当前平台",
                                modifier = Modifier.size(20.dp),
                                tint = palette.brandPrimary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun HotManageContent(
    state: HotRssViewModel.HotUiState,
    onSetEnabled: (String, Boolean) -> Unit,
    onOpenSort: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenErrorDetail: (HotPlatformStatus) -> Unit,
    onClose: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val enabled = state.statuses.filter { it.enabled }
    val disabled = state.statuses.filter { !it.enabled }
    val now = System.currentTimeMillis()

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "平台管理",
            onClose = onClose,
            trailing = {
                if (enabled.size > 1) {
                    FeedActionTextButton(
                        text = "排序",
                        onClick = onOpenSort,
                    )
                }
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            item(key = "__enabled_header__") {
                FeedListGroupHeader(title = "已启用", count = enabled.size)
            }
            if (enabled.isEmpty()) {
                item(key = "__enabled_empty__") {
                    Text(
                        text = "请从下方开启至少一个热搜平台",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = enabled,
                    key = { _, item -> "on_${item.id}" },
                ) { idx, st ->
                    if (idx > 0) BandBoxDivider()
                    val hasIssue = st.blocked || st.pausedUntil > now || st.failCount >= 3 || st.lastError.isNotEmpty()
                    val subtitle = when {
                        st.blocked -> "暂时无法获取数据（点此查看）"
                        st.pausedUntil > now -> "暂时无法获取数据（已暂停）"
                        st.lastError.isNotEmpty() -> "暂时无法获取数据（点此查看）"
                        st.lastSuccessAt > 0L -> "最近更新 ${FeedFormatters.formatClockMillis(st.lastSuccessAt)}"
                        else -> "开启后自动拉取"
                    }
                    FeedSwitchRow(
                        title = st.name,
                        subtitle = subtitle,
                        subtitleIsError = hasIssue,
                        checked = true,
                        onCheckedChange = { onSetEnabled(st.id, it) },
                        onRowClick = if (hasIssue) {
                            { onOpenErrorDetail(st) }
                        } else {
                            null
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            if (disabled.isNotEmpty()) {
                item(key = "__disabled_header__") {
                    Spacer(Modifier.height(10.dp))
                    FeedListGroupHeader(title = "更多平台", count = disabled.size)
                }
                itemsIndexed(
                    items = disabled,
                    key = { _, item -> "off_${item.id}" },
                ) { idx, st ->
                    if (idx > 0) BandBoxDivider()
                    val subtitle = when {
                        st.blocked -> "上次访问受限"
                        st.id == "baidu" -> "每 5 分钟更新"
                        else -> ""
                    }
                    FeedSwitchRow(
                        title = st.name,
                        subtitle = subtitle,
                        subtitleIsError = st.blocked,
                        checked = false,
                        onCheckedChange = { onSetEnabled(st.id, it) },
                        onRowClick = if (st.blocked) {
                            { onOpenErrorDetail(st) }
                        } else {
                            null
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            item(key = "__advanced_header__") {
                Spacer(Modifier.height(14.dp))
                FeedListGroupHeader(title = "高级设置")
            }
            item(key = "__backup_source__") {
                FeedMenuRow(
                    title = "备用数据源",
                    value = if (state.dailyHotInput.isNotBlank()) "已配置" else "未配置",
                    onClick = onOpenBackup,
                )
            }
        }
    }
}

@Composable
private fun HotSortContent(
    enabledPlatforms: List<HotPlatformStatus>,
    onSave: (List<String>) -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val haptic = LocalHapticFeedback.current
    val motionEnabled = BandBoxTheme.motion.enabled
    val density = LocalDensity.current
    val rowHeightPx = with(density) { 58.dp.toPx() }

    val orderList = remember(enabledPlatforms) {
        mutableStateListOf<HotPlatformStatus>().apply { addAll(enabledPlatforms) }
    }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragDeltaY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(enabledPlatforms) {
        if (draggingId == null && enabledPlatforms.map { it.id } != orderList.map { it.id }) {
            orderList.clear()
            orderList.addAll(enabledPlatforms)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "平台排序",
            onBack = onBack,
            trailing = {
                FeedActionTextButton(
                    text = "完成",
                    onClick = { onSave(orderList.map { it.id }) },
                )
            },
        )
        Text(
            text = "长按左侧手柄上下拖动，或使用右侧箭头调整顺序",
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
        ) {
            items(
                items = orderList,
                key = { it.id },
            ) { item ->
                val isDragging = draggingId == item.id
                val index = orderList.indexOfFirst { it.id == item.id }
                val elevation by animateDpAsState(
                    targetValue = if (isDragging) 8.dp else 0.dp,
                    animationSpec = if (motionEnabled) spring() else snap(),
                    label = "sortElevation",
                )
                val rowBg = if (isDragging) palette.surfaceSubtle else palette.surfaceCard

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragging) dragDeltaY else 0f
                            scaleX = if (isDragging) 1.015f else 1f
                            scaleY = if (isDragging) 1.015f else 1f
                        }
                        .shadow(
                            elevation = elevation,
                            shape = RoundedCornerShape(14.dp),
                            ambientColor = Color.Black.copy(alpha = 0.14f),
                            spotColor = Color.Black.copy(alpha = 0.18f),
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .background(rowBg)
                        .then(if (!isDragging) Modifier.animateItem() else Modifier),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 长按拖动手柄（48dp 热区）
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = "拖动调整${item.name}顺序" }
                            .pointerInput(item.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingId = item.id
                                        dragDeltaY = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragCancel = {
                                        draggingId = null
                                        dragDeltaY = 0f
                                    },
                                    onDragEnd = {
                                        draggingId = null
                                        dragDeltaY = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragDeltaY += dragAmount.y
                                        val curIdx = orderList.indexOfFirst { it.id == item.id }
                                        if (curIdx >= 0) {
                                            if (dragDeltaY > rowHeightPx * 0.65f && curIdx < orderList.lastIndex) {
                                                val moving = orderList.removeAt(curIdx)
                                                orderList.add(curIdx + 1, moving)
                                                dragDeltaY -= rowHeightPx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (dragDeltaY < -rowHeightPx * 0.65f && curIdx > 0) {
                                                val moving = orderList.removeAt(curIdx)
                                                orderList.add(curIdx - 1, moving)
                                                dragDeltaY += rowHeightPx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        BandBoxIcon(
                            icon = BandBoxIcons.DragHandle,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (isDragging) palette.brandPrimary else palette.textSecondary,
                        )
                    }

                    Text(
                        text = item.name,
                        style = BandBoxTheme.typography.body.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // 无障碍上移 / 下移按钮
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable(
                                    enabled = index > 0,
                                    role = Role.Button,
                                ) {
                                    if (index > 0) {
                                        val moving = orderList.removeAt(index)
                                        orderList.add(index - 1, moving)
                                    }
                                }
                                .semantics { contentDescription = "上移${item.name}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            BandBoxIcon(
                                icon = BandBoxIcons.ChevronRight,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(-90f),
                                tint = if (index > 0) palette.textSecondary else palette.textSecondary.copy(alpha = 0.25f),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable(
                                    enabled = index in 0 until orderList.lastIndex,
                                    role = Role.Button,
                                ) {
                                    if (index in 0 until orderList.lastIndex) {
                                        val moving = orderList.removeAt(index)
                                        orderList.add(index + 1, moving)
                                    }
                                }
                                .semantics { contentDescription = "下移${item.name}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            BandBoxIcon(
                                icon = BandBoxIcons.ChevronRight,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(90f),
                                tint = if (index in 0 until orderList.lastIndex) palette.textSecondary else palette.textSecondary.copy(alpha = 0.25f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HotBackupSourceContent(
    state: HotRssViewModel.HotUiState,
    onInputChange: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onTest: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "备用数据源",
            onBack = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "可选配置自建 DailyHotApi 实例（仅限公网 HTTPS）。常规网络故障时自动尝试回退；遇到源站拒绝访问或验证码限制时不会调用备用源。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )

            Column {
                Text(
                    text = "实例地址",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                BandBoxTextField(
                    value = state.dailyHotInput,
                    onValueChange = onInputChange,
                    placeholder = "https://hot.example.com",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            state.dailyHotMessage?.let { msg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (state.dailyHotIsError) palette.stockUpContainer else palette.statusConnectedContainer,
                        )
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BandBoxIcon(
                        icon = if (state.dailyHotIsError) BandBoxIcons.Error else BandBoxIcons.Ok,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (state.dailyHotIsError) palette.stockUp else palette.statusConnected,
                    )
                    Text(
                        text = msg,
                        style = BandBoxTheme.typography.caption.copy(fontSize = 12.5.sp),
                        color = if (state.dailyHotIsError) palette.stockUp else palette.statusConnected,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            PrimaryButton(
                text = "保存地址",
                onClick = onSave,
                fillMaxWidth = true,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SecondaryButton(
                    text = if (state.testingDailyHot) "测试中…" else "连接测试",
                    onClick = onTest,
                    enabled = !state.testingDailyHot && state.dailyHotInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                )
                if (state.dailyHotInput.isNotBlank()) {
                    SecondaryButton(
                        text = "清空地址",
                        onClick = onClear,
                        neutral = true,
                        modifier = Modifier.weight(1f),
                        fillMaxWidth = false,
                    )
                }
            }
        }
    }
}
