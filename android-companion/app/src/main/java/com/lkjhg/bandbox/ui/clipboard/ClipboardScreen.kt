package com.lkjhg.bandbox.ui.clipboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.feature.clipboard.ClipUiStatus
import com.lkjhg.bandbox.feature.clipboard.ClipboardViewModel
import com.lkjhg.bandbox.feature.clipboard.ClipProtocol
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 剪贴板传入（Phase 2.2 实现页）。
 *
 * 进入页面（界面已获焦）自动读取一次剪贴板填入文本框，可手动微调后发送到手环；
 * 双限计数 1000 字 / 3072 字节，超限拦截发送。底部主操作贴底。
 */
@Composable
fun ClipboardScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val vm: ClipboardViewModel = viewModel(
        factory = ClipboardViewModel.factory(ClipboardViewModel.systemClipboard(context)),
    )

    // 进入页面（已获焦）自动读取一次剪贴板。
    LaunchedEffect(Unit) { vm.loadClipboard() }

    PageScaffold(
        title = "剪贴板传入",
        onBack = onBack,
        bottomBar = {
            PrimaryButton(
                text = if (vm.status == ClipUiStatus.SENDING) "发送中…" else "发送到手环",
                onClick = { vm.send() },
                icon = BandBoxIcons.Send,
                enabled = vm.canSend,
            )
        },
    ) {
        BandBoxCard {
            BandBoxTextField(
                value = vm.text,
                onValueChange = vm::onTextChange,
                placeholder = "读取剪贴板后在此编辑",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp),
                minLines = 6,
                maxLines = 12,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = "${vm.charCount} / ${ClipProtocol.MAX_CHARS} 字 · " +
                        "${vm.byteCount} / ${ClipProtocol.MAX_BYTES} B",
                    style = BandBoxTheme.typography.numeric.copy(fontSize = 13.sp),
                    color = if (vm.overCharLimit || vm.overByteLimit) {
                        palette.stockUp
                    } else {
                        palette.textSecondary
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = "重新读取剪贴板",
                onClick = vm::loadClipboard,
                icon = BandBoxIcons.Refresh,
                tonal = true,
                enabled = vm.status != ClipUiStatus.SENDING,
            )
        }

        vm.bannerText?.let { message ->
            StatusChip(
                text = message,
                color = when {
                    vm.error != null -> palette.statusDanger
                    vm.overCharLimit || vm.overByteLimit -> palette.statusWarning
                    vm.status == ClipUiStatus.SENT && vm.ackConfirmed -> palette.statusConnected
                    vm.status == ClipUiStatus.SENT -> palette.statusWarning
                    else -> palette.brandPrimary
                },
                container = when {
                    vm.error != null -> palette.statusDangerContainer
                    vm.overCharLimit || vm.overByteLimit -> palette.statusWarningContainer
                    vm.status == ClipUiStatus.SENT && vm.ackConfirmed -> palette.statusConnectedContainer
                    vm.status == ClipUiStatus.SENT -> palette.statusWarningContainer
                    else -> palette.brandContainer
                },
                showDot = true,
            )
        }

        SectionTitle("快捷触发方式")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            SettingRow(
                title = "控制中心磁贴",
                subtitle = "下拉通知栏点「传剪贴板」磁贴，自动读取并发送",
                trailing = {
                    StatusChip(
                        text = "已支持",
                        color = palette.statusConnected,
                        container = palette.statusConnectedContainer,
                        showDot = true,
                    )
                },
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "系统分享菜单",
                subtitle = "选中文字 → 分享 → BandBox 剪贴板",
                trailing = {
                    StatusChip(
                        text = "已支持",
                        color = palette.statusConnected,
                        container = palette.statusConnectedContainer,
                        showDot = true,
                    )
                },
            )
        }

        BandBoxCard {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "关于系统限制",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Android 10 起应用不能在后台读取剪贴板：磁贴与分享入口会先打开一个透明页面获取焦点，再读取并发送。应用不申请任何剪贴板权限。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
        }
    }
}
