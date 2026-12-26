package com.lkjhg.bandbox.feature.note

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 手机闪传便签（对照参考图左屏）：
 * 标题（可选，留空取首行）+ 正文（≥300dp 高）+ 实时双限计数 + 重名处理分段 + 底部发送。
 *
 * 页面可滚动（PageScaffold 内建 verticalScroll），输入框聚焦时底部按钮可滚入视野。
 */
@Composable
fun NoteScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val vm: NoteViewModel = viewModel()
    val overLimit = vm.charCount > NoteProtocol.MAX_BODY_CHARS || vm.byteCount > NoteProtocol.MAX_BODY_BYTES

    PageScaffold(
        title = "闪传便签",
        onBack = onBack,
        bottomBar = {
            PrimaryButton(
                text = if (vm.status == NoteUiStatus.SENDING) "发送中…" else "发送至手环笔记本",
                onClick = vm::send,
                icon = BandBoxIcons.Send,
                enabled = vm.canSend && vm.status != NoteUiStatus.SENDING,
            )
        },
    ) {
        BandBoxCard {
            BandBoxTextField(
                value = vm.title,
                onValueChange = vm::onTitleChange,
                placeholder = "标题（可选，留空取首行）",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            BandBoxTextField(
                value = vm.body,
                onValueChange = vm::onBodyChange,
                placeholder = "正文",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 300.dp),
                minLines = 8,
                maxLines = 16,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = "${vm.charCount} / ${NoteProtocol.MAX_BODY_CHARS} 字 · " +
                        "${vm.byteCount} / ${NoteProtocol.MAX_BODY_BYTES} B",
                    style = BandBoxTheme.typography.numeric.copy(fontSize = 13.sp),
                    color = if (overLimit) palette.stockUp else palette.textSecondary,
                )
            }
        }

        BandBoxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "重名处理",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.width(16.dp))
                BandBoxSegmentedControl(
                    labels = listOf("自动重命名", "覆盖原文件"),
                    selectedIndex = if (vm.conflict == NoteProtocol.CONFLICT_MODES.RENAME) 0 else 1,
                    onSelect = { idx ->
                        vm.selectConflict(
                            if (idx == 0) NoteProtocol.CONFLICT_MODES.RENAME
                            else NoteProtocol.CONFLICT_MODES.OVERWRITE,
                        )
                    },
                    modifier = Modifier.weight(1f),
                    height = 38.dp,
                )
            }
        }

        vm.error?.let { message ->
            StatusChip(text = message, color = palette.stockUp, container = palette.surfaceSubtle)
        }
        if (vm.error == null && vm.status == NoteUiStatus.SENDING) {
            StatusChip(
                text = "发送中…",
                color = palette.brandPrimary,
                container = palette.surfaceSubtle,
            )
        }
        vm.savedText?.let { message ->
            StatusChip(
                text = message,
                // 只有收到 note_ack 才是确认保存；在线未回执用警告色。
                color = if (vm.ackConfirmed) palette.statusConnected else palette.statusWarning,
                container = if (vm.ackConfirmed) {
                    palette.statusConnectedContainer
                } else {
                    palette.statusWarningContainer
                },
                showDot = true,
            )
        }
    }
}
