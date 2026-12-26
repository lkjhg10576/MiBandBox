package com.lkjhg.bandbox.feature.qr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 二维码文本导入：粘贴原文本 → 实时 UTF-8 字节计数（上限 512 B）→ 发送至手环「我的收藏」。
 *
 * 页面可滚动（PageScaffold 内建 verticalScroll），输入框聚焦时底部按钮可滚入视野。
 */
@Composable
fun QrScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val vm: QrViewModel = viewModel()
    val overLimit = vm.byteCount > QrProtocol.MAX_TEXT_BYTES

    PageScaffold(
        title = "二维码导入",
        onBack = onBack,
        bottomBar = {
            PrimaryButton(
                text = if (vm.status == QrUiStatus.SENDING) "发送中…" else "发送至手环",
                onClick = vm::send,
                icon = BandBoxIcons.Send,
                enabled = vm.canSend && vm.status != QrUiStatus.SENDING,
            )
        },
    ) {
        BandBoxCard {
            BandBoxTextField(
                value = vm.text,
                onValueChange = vm::onTextChange,
                placeholder = "粘贴二维码文本（可多行）",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp),
                minLines = 6,
                maxLines = 12,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = "${vm.byteCount} / ${QrProtocol.MAX_TEXT_BYTES} B",
                    style = BandBoxTheme.typography.numeric.copy(fontSize = 13.sp),
                    color = if (overLimit) palette.stockUp else palette.textSecondary,
                )
            }
        }

        vm.error?.let { message ->
            StatusChip(
                text = message,
                color = palette.statusDanger,
                container = palette.statusDangerContainer,
                showDot = true,
            )
        }
        if (vm.error == null && vm.statusText.isNotEmpty()) {
            val chipColors = when {
                vm.status == QrUiStatus.SENDING -> palette.brandPrimary to palette.brandContainer
                vm.status == QrUiStatus.DUPLICATE -> palette.statusWarning to palette.statusWarningContainer
                vm.status == QrUiStatus.SENT && !vm.ackConfirmed ->
                    palette.statusWarning to palette.statusWarningContainer
                else -> palette.statusConnected to palette.statusConnectedContainer
            }
            StatusChip(
                text = vm.statusText,
                color = chipColors.first,
                container = chipColors.second,
                showDot = true,
            )
        }
    }
}
