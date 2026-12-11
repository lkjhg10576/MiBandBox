package com.lkjhg.bandbox.feature.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LRC 歌词推送：选文件（SAF）→ 编码探测 + 时间轴剥离 + 预览 → 分片推送至手环。
 *
 * 版式照参考图 `docs/new-plan/assets/mockups/02_plugin_sync_lyrics_otp.jpg` 左屏。
 */
@Composable
fun LyricsScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: LyricsViewModel = viewModel()
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) { vm.onScreenOpened() }

    var menuOpen by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = withContext(Dispatchers.IO) { readPickedFile(context, uri) }
                loaded.fold(
                    onSuccess = { (name, bytes) -> vm.loadFile(name, bytes) },
                    onFailure = { e -> vm.reportError("读取文件失败：${e.message ?: "未知错误"}") },
                )
            }
        }
    }

    PageScaffold(
        title = "LRC 歌词推送",
        onBack = onBack,
        actions = {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_more),
                        contentDescription = "更多",
                        tint = palette.textPrimary,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("使用说明") },
                        onClick = {
                            menuOpen = false
                            infoOpen = true
                        },
                    )
                }
            }
        },
        bottomBar = if (state.lines.isNotEmpty()) {
            {
                PrimaryButton(
                    text = buttonText(state),
                    onClick = { vm.send() },
                    enabled = state.status != LyricsStatus.SENDING,
                    iconRes = R.drawable.ic_send,
                )
            }
        } else null,
    ) {
        SecondaryButton(
            text = "选择 .lrc / .txt 文件",
            onClick = { pickFile.launch(arrayOf("text/plain", "*/*")) },
            iconRes = R.drawable.ic_lyrics,
            neutral = true,
        )

        if (state.fileName == null) {
            Text(
                text = "支持 .lrc / .txt：自动识别编码、剥离时间轴，按 12 KB 分片推送至手环歌词本。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            FileCard(state = state, container = features.lyrics.container, tint = features.lyrics.primary)

            if (state.lines.isNotEmpty()) {
                PreviewCard(state = state)
            }

            when (state.status) {
                LyricsStatus.SENDING -> StatusLine(
                    text = when {
                        state.sendDispatched -> "已发往手环，等待手环确认…"
                        state.progressReceived > 0 -> "正在传输 ${state.progressReceived}/${state.progressTotal}…"
                        else -> "正在发送至手环（共 ${state.progressTotal} 包）…"
                    },
                    color = palette.brandPrimary,
                )
                LyricsStatus.SENT -> StatusLine(
                    text = if (state.ackConfirmed) {
                        "手环已确认保存：${state.savedName ?: state.title}"
                    } else {
                        "已发送至手环：${state.title}（未收到手环回执，请在手环「歌词本 → 从手机传输」页面查看）"
                    },
                    color = palette.statusConnected,
                )
                LyricsStatus.FAILED -> if (state.error != null) {
                    StatusLine(text = state.error!!, color = palette.statusWarning)
                } else {
                    Spacer(Modifier.height(0.dp))
                }
                else -> Spacer(Modifier.height(0.dp))
            }
        }
    }

    if (infoOpen) {
        AlertDialog(
            onDismissRequest = { infoOpen = false },
            title = { Text("使用说明") },
            text = {
                Text(
                    "在手环上打开「歌词本 → 从手机传输」后，回到这里选择 .lrc / .txt 文件并推送。" +
                        "编码自动识别（UTF-8 / GB18030），时间轴与元数据标签会被剥离；" +
                        "超过 12 KB 的歌词按行分片发送。"
                )
            },
            confirmButton = {
                TextButton(onClick = { infoOpen = false }) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun FileCard(state: LyricsUiState, container: androidx.compose.ui.graphics.Color, tint: androidx.compose.ui.graphics.Color) {
    val palette = BandBoxTheme.palette
    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                iconRes = R.drawable.ic_lyrics,
                contentDescription = null,
                container = container,
                tint = tint,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.fileName ?: "",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                StatusChip(
                    text = "${state.encodingLabel} · 自动剥离时间轴",
                    color = palette.brandPrimary,
                    container = palette.surfaceSubtle,
                )
            }
        }
    }
}

@Composable
private fun PreviewCard(state: LyricsUiState) {
    val palette = BandBoxTheme.palette
    BandBoxCard {
        Text(
            text = "歌词预览",
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            state.lines.forEach { line ->
                Text(
                    text = line,
                    style = BandBoxTheme.typography.body,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun StatusLine(text: String, color: androidx.compose.ui.graphics.Color) {
    BandBoxCard {
        Text(text = text, style = BandBoxTheme.typography.body, color = color)
    }
}

private fun buttonText(state: LyricsUiState): String = when (state.status) {
    LyricsStatus.SENDING -> when {
        state.sendDispatched -> "等待手环确认…"
        state.progressReceived > 0 -> "传输中 ${state.progressReceived}/${state.progressTotal}"
        else -> "发送中…"
    }
    LyricsStatus.SENT -> "再次推送至手环"
    else -> "分片推送至手环"
}

/** 读取 SAF 选中的文件：文件名走 OpenableColumns.DISPLAY_NAME，正文走 openInputStream。 */
private fun readPickedFile(context: Context, uri: Uri): Result<Pair<String?, ByteArray>> = runCatching {
    val name = queryDisplayName(context, uri)
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IllegalStateException("无法读取所选文件")
    name to bytes
}

private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
    }
}.getOrNull()
