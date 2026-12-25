package com.lkjhg.bandbox.ui.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxTopBarAction
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.feature.backup.BackupDeviceCatalog
import com.lkjhg.bandbox.feature.backup.BackupEntry
import com.lkjhg.bandbox.feature.backup.BackupStatus
import com.lkjhg.bandbox.feature.backup.BackupViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.components.rememberDeviceArtByAsset
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 数据备份与恢复。
 *
 * - 状态卡：手环是否停留在备份页（`backup_ready` / `backup_ping`）。
 * - 进度条：手环 → 手机接收、手机 → 手环下发恢复。
 * - 历史快照列表：时间 / 大小 / 机型 / 笔记 / 歌词 / 动态口令账户数。
 * - 操作：发送到手环恢复（要求手环先停留在备份页）、导出（SAF CreateDocument）、
 *   导入本地备份（SAF OpenDocument）、删除（二次确认）。
 *
 * 界面与日志都不展示快照正文与 TOTP secret。
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val context = LocalContext.current
    val vm: BackupViewModel = viewModel(factory = BackupViewModel.factory(context.applicationContext))
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) { vm.onScreenOpened() }

    var pendingExportId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<BackupEntry?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val id = pendingExportId
        pendingExportId = null
        if (uri != null && id != null) vm.exportTo(id, uri.toString())
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importFrom(uri.toString())
    }

    PageScaffold(
        title = "数据备份与恢复",
        onBack = onBack,
        actions = {
            BandBoxTopBarAction(
                icon = BandBoxIcons.Refresh,
                contentDescription = "刷新",
                onClick = { vm.onScreenOpened() },
            )
        },
        bottomBar = {
            PrimaryButton(
                text = "导入本地备份",
                onClick = { importLauncher.launch(arrayOf("application/json")) },
                icon = BandBoxIcons.Backup,
            )
        },
    ) {
        // 状态卡
        BandBoxCard {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    (if (state.ready) palette.statusConnected else features.backup.primary)
                                        .copy(alpha = if (palette.isDark) 0.24f else 0.16f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    CircleBadge(
                        icon = BandBoxIcons.Backup,
                        container = features.backup.container,
                        tint = features.backup.primary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "数据备份与恢复",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (state.ready) {
                        "手环已在备份页就绪，可备份或接收恢复包"
                    } else {
                        "请在手环上打开「数据备份与恢复」页面"
                    },
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                StatusChip(
                    text = if (state.ready) "已就绪" else "未就绪",
                    color = if (state.ready) palette.statusConnected else palette.textSecondary,
                    container = if (state.ready) palette.statusConnectedContainer else palette.surfaceSubtle,
                    showDot = true,
                )
                if (!state.connected) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (state.reconnecting) "手环连接中…" else "手环未连接",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.statusWarning,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // 进度条
        if (state.status == BackupStatus.RECEIVING || state.status == BackupStatus.RESTORING) {
            val total = state.progressTotal.coerceAtLeast(1)
            val fraction = (state.progressReceived.toFloat() / total).coerceIn(0f, 1f)
            BandBoxCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (state.status == BackupStatus.RECEIVING) "正在接收手环备份" else "正在发送到手环",
                        style = BandBoxTheme.typography.cardTitle,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${state.progressReceived}/${state.progressTotal}",
                        style = BandBoxTheme.typography.numeric,
                        color = palette.brandPrimary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                state.notice?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                }
            }
        }

        // 错误 / 提示
        state.error?.let { message ->
            BandBoxCard {
                Text(
                    text = message,
                    style = BandBoxTheme.typography.body,
                    color = palette.statusWarning,
                )
            }
        }
        state.notice?.let { message ->
            if (state.status == BackupStatus.RECEIVED || state.status == BackupStatus.STAGED) {
                BandBoxCard {
                    Text(
                        text = message,
                        style = BandBoxTheme.typography.body,
                        color = palette.statusConnected,
                    )
                }
            }
        }

        SectionTitle("历史快照")
        if (state.entries.isEmpty()) {
            BandBoxCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "暂无历史快照",
                        style = BandBoxTheme.typography.cardTitle,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "备份完成后将自动保存在手机本地，或点下方导入已有备份文件。",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BackupStepRow("1", "在手环打开「设置 → 数据备份与恢复」")
                        BackupStepRow("2", "点击手环上的「备份到手机」等待完成")
                        BackupStepRow("3", "快照自动入库，支持随时导出或恢复")
                    }
                }
            }
        } else {
            state.entries.forEach { entry ->
                SnapshotCard(
                    entry = entry,
                    restoring = state.status == BackupStatus.RESTORING,
                    ready = state.ready,
                    onRestore = { vm.sendRestore(entry.id) },
                    onExport = {
                        pendingExportId = entry.id
                        exportLauncher.launch(entry.fileName)
                    },
                    onDelete = { deleteTarget = entry },
                )
            }
        }
    }

    deleteTarget?.let { target ->
        BandBoxDialog(
            title = "删除快照",
            onDismissRequest = { deleteTarget = null },
            content = {
                Text(
                    text = "确定删除这份备份吗？删除后无法恢复。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            },
            actions = {
                BandBoxDialogButton(
                    text = "删除",
                    onClick = {
                        vm.delete(target.id)
                        deleteTarget = null
                    },
                    danger = true,
                )
                BandBoxDialogButton(
                    text = "取消",
                    onClick = { deleteTarget = null },
                )
            },
        )
    }
}

@Composable
private fun SnapshotCard(
    entry: BackupEntry,
    restoring: Boolean,
    ready: Boolean,
    onRestore: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    // 来源机型：优先接收备份时记录的实际设备名，其次快照里的 profile id。
    val source = remember(entry.deviceProfile, entry.deviceName) {
        BackupDeviceCatalog.resolve(entry.deviceProfile, entry.deviceName)
    }
    val deviceArt = rememberDeviceArtByAsset(source?.artAsset)
    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 来源机型已知时在左侧显示对应机型外观图；未知才回退通用备份图标。
            if (deviceArt != null) {
                Image(
                    bitmap = deviceArt,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(width = 52.dp, height = 78.dp),
                )
            } else {
                CircleBadge(
                    icon = BandBoxIcons.Backup,
                    container = features.backup.container,
                    tint = features.backup.primary,
                    size = 44.dp,
                    iconSize = 24.dp,
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = formatTime(entry.exportedAt),
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatSize(entry.totalBytes) + " · " +
                        (source?.displayName ?: "未知机型") +
                        (if (entry.appVersion.isNotEmpty()) " · ${entry.appVersion}" else ""),
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "笔记 ${entry.notesCount} · 歌词 ${entry.lyricsCount} · 动态口令 ${entry.otpCount}",
            style = BandBoxTheme.typography.body,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(8.dp))
        PrimaryButton(
            text = if (restoring) "正在发送…" else "发送到手环恢复",
            onClick = onRestore,
            enabled = !restoring && ready,
            icon = BandBoxIcons.Send,
            compact = true,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                text = "导出",
                onClick = onExport,
                colors = ButtonDefaults.textButtonColors(
                    color = Color.Transparent,
                    disabledColor = Color.Transparent,
                    textColor = palette.brandPrimary,
                    disabledTextColor = palette.textSecondary,
                ),
                insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            )
            TextButton(
                text = "删除",
                onClick = onDelete,
                colors = ButtonDefaults.textButtonColors(
                    color = Color.Transparent,
                    disabledColor = Color.Transparent,
                    textColor = palette.statusWarning,
                    disabledTextColor = palette.textSecondary,
                ),
                insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * 圆形图标底托（状态卡 / 快照卡共用，视觉沿用预留页样式）。
 */
@Composable
private fun CircleBadge(
    icon: VariableSymbol,
    container: Color,
    tint: Color,
    size: Dp = 56.dp,
    iconSize: Dp = 32.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        BandBoxIcon(
            icon = icon,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = tint,
        )
    }
}

@Composable
private fun BackupStepRow(step: String, text: String) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(palette.brandContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = step,
                style = BandBoxTheme.typography.caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                color = palette.brandPrimary,
            )
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
}

private fun formatTime(millis: Long): String {
    if (millis <= 0L) return "未知时间"
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    return fmt.format(Date(millis))
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
