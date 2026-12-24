package com.lkjhg.bandbox.feature.otp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxTopBar
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 动态口令双向同步页：时钟校准横幅 + 账户列表（验证码 + 倒计时环）+ 增量同步。
 * 账户只存内存，密钥不进入任何 UI 文案。
 */
@Composable
fun OtpScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val vm = remember { OtpViewModel(AppContainer.client) }
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) { vm.onOpen() }
    DisposableEffect(Unit) { onDispose { vm.onClose() } }

    var menuOpen by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    var showOffset by remember { mutableStateOf(false) }
    var showClear by remember { mutableStateOf(false) }
    var showScan by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        BandBoxTopBar(
            title = "动态口令同步",
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = { vm.refresh() },
                    modifier = Modifier.size(48.dp),
                    minWidth = 48.dp,
                    minHeight = 48.dp,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Refresh,
                        contentDescription = "刷新",
                        modifier = Modifier.size(24.dp),
                        tint = palette.textPrimary,
                    )
                }
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(48.dp),
                    minWidth = 48.dp,
                    minHeight = 48.dp,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.More,
                        contentDescription = "更多",
                        modifier = Modifier.size(24.dp),
                        tint = palette.textPrimary,
                    )
                }
            },
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ClockBanner(
                driftSec = state.driftSec,
                onApplyOffset = { vm.applyDriftOffset() },
            )

            when {
                state.error != null -> Text(
                    text = state.error!!,
                    style = BandBoxTheme.typography.body,
                    color = palette.statusWarning,
                )
                state.progress.isNotEmpty() -> Text(
                    text = state.progress,
                    style = BandBoxTheme.typography.body,
                    color = palette.textSecondary,
                )
                state.status.isNotEmpty() -> Text(
                    text = state.status,
                    style = BandBoxTheme.typography.body,
                    color = palette.textSecondary,
                )
            }

            if (!state.loaded && state.accounts.isEmpty()) {
                BandBoxCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BandBoxIcon(
                            icon = BandBoxIcons.Totp,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = palette.brandPrimary,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "尚未从手环拉取账户",
                            style = BandBoxTheme.typography.cardTitle,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(12.dp))
                        PrimaryButton(
                            text = "从手环拉取",
                            onClick = { vm.refresh() },
                            icon = BandBoxIcons.Refresh,
                        )
                    }
                }
            } else if (state.accounts.isNotEmpty()) {
                // 参考图：所有账户共用一张卡，行间细分割线，而不是每行一张独立卡。
                BandBoxCard(modifier = Modifier.fillMaxWidth()) {
                    state.accounts.forEachIndexed { index, item ->
                        if (index > 0) {
                            BandBoxDivider()
                        }
                        AccountRow(
                            item = item,
                            ringColor = features.totp.primary,
                            trackColor = palette.divider,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SecondaryButton(
                text = "扫码导入",
                onClick = { showScan = true },
                modifier = Modifier.weight(1f),
                icon = BandBoxIcons.Scan,
                fillMaxWidth = false,
                neutral = true,
                compact = true,
            )
            PrimaryButton(
                text = if (state.sending) "同步中…" else "增量同步至手环",
                onClick = { vm.syncDelta() },
                modifier = Modifier.weight(1f),
                icon = BandBoxIcons.Refresh,
                fillMaxWidth = false,
                compact = true,
                enabled = !state.sending,
            )
        }
    }

    if (menuOpen) {
        BandBoxDialog(
            title = "更多操作",
            onDismissRequest = { menuOpen = false },
            content = {
                Column {
                    ArrowPreference(
                        title = "从手环拉取",
                        onClick = { menuOpen = false; vm.refresh() },
                    )
                    BandBoxDivider()
                    ArrowPreference(
                        title = "粘贴导入",
                        onClick = { menuOpen = false; showPaste = true },
                    )
                    BandBoxDivider()
                    ArrowPreference(
                        title = "设置时钟偏移",
                        onClick = { menuOpen = false; showOffset = true },
                    )
                    BandBoxDivider()
                    ArrowPreference(
                        title = "清空本地",
                        onClick = { menuOpen = false; showClear = true },
                    )
                }
            },
            actions = {
                BandBoxDialogButton(text = "取消", onClick = { menuOpen = false })
            },
        )
    }

    if (showScan) {
        BandBoxDialog(
            title = "扫码导入",
            onDismissRequest = { showScan = false },
            content = {
                Text(
                    text = "扫码导入为第二阶段能力，当前请用「粘贴导入 otpauth:// 文本」。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            },
            actions = {
                BandBoxDialogButton(text = "知道了", onClick = { showScan = false }, primary = true)
            },
        )
    }

    if (showPaste) {
        PasteImportDialog(
            onDismiss = { showPaste = false },
            onConfirm = { text -> vm.importText(text); showPaste = false },
        )
    }

    if (showOffset) {
        SetOffsetDialog(
            initial = state.offsetSec,
            onDismiss = { showOffset = false },
            onConfirm = { offset -> vm.setOffset(offset); showOffset = false },
        )
    }

    if (showClear) {
        BandBoxDialog(
            title = "清空本地账户",
            onDismissRequest = { showClear = false },
            content = {
                Text(
                    text = "将删除本机保存的全部账户并同步到手环，手环上的对应账户也会被移除。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            },
            actions = {
                BandBoxDialogButton(
                    text = "清空",
                    onClick = { vm.clearLocal(); showClear = false },
                    danger = true,
                )
                BandBoxDialogButton(
                    text = "取消",
                    onClick = { showClear = false },
                )
            },
        )
    }
}

@Composable
private fun ClockBanner(driftSec: Int?, onApplyOffset: () -> Unit) {
    val palette = BandBoxTheme.palette
    val calibrated = driftSec != null && kotlin.math.abs(driftSec) < 5
    val color = if (calibrated) palette.statusInfo else palette.statusWarning
    val container = if (calibrated) palette.statusInfoContainer else palette.statusWarningContainer
    val accent = if (calibrated) palette.statusInfoAccent else color
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        colors = CardDefaults.defaultColors(color = container, contentColor = color),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BandBoxIcon(
                icon = BandBoxIcons.Timer,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = accent,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    driftSec == null -> "等待手环时钟信息…"
                    else -> "手环时钟已校准 · 偏差 ${driftSec}s"
                },
                style = BandBoxTheme.typography.body,
                color = color,
                modifier = Modifier.weight(1f),
            )
            if (driftSec != null && !calibrated) {
                TextButton(
                    text = "一键下发偏移",
                    onClick = onApplyOffset,
                    colors = ButtonDefaults.textButtonColors(
                        color = Color.Transparent,
                        disabledColor = Color.Transparent,
                        textColor = color,
                        disabledTextColor = color.copy(alpha = 0.4f),
                    ),
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun AccountRow(
    item: OtpAccountUi,
    ringColor: Color,
    trackColor: Color,
) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val a = item.account
    val title = a.issuer.ifBlank { a.name }
    val subtitle = if (a.issuer.isNotBlank()) a.name else ""
    val badge = (a.issuer.ifBlank { a.name }).trim().take(1).uppercase()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountAvatar(
            issuer = a.issuer.ifBlank { a.name },
            fallbackBadge = badge,
            fallbackContainer = features.totp.container,
            fallbackTint = features.totp.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
        }
        Text(
            text = if (item.code.isEmpty()) "暂不支持" else item.code,
            style = BandBoxTheme.typography.numeric.copy(
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = if (item.code.isEmpty()) palette.textSecondary else palette.brandPrimary,
        )
        Spacer(Modifier.width(12.dp))
        CountdownRing(
            remaining = item.remaining,
            period = item.period,
            color = ringColor,
            track = trackColor,
        )
    }
}

/** 账户发行方品牌（仅用于头像区分，未知发行方回落到字母占位）。 */
private enum class AvatarBrand { GITHUB, GOOGLE }

private fun avatarBrandOf(issuer: String): AvatarBrand? {
    val s = issuer.lowercase()
    return when {
        s.contains("github") -> AvatarBrand.GITHUB
        s.contains("google") -> AvatarBrand.GOOGLE
        else -> null
    }
}

/**
 * 账户头像：GitHub / Google 用品牌标（参考图），其余发行方沿用首字母占位。
 * 品牌标为 24dp 标准矢量，白底 GitHub 近黑方 / Google 白底彩 G。
 */
@Composable
private fun AccountAvatar(
    issuer: String,
    fallbackBadge: String,
    fallbackContainer: Color,
    fallbackTint: Color,
) {
    val palette = BandBoxTheme.palette
    val brand = avatarBrandOf(issuer)
    if (brand == AvatarBrand.GITHUB) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.avatarGithub),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_brand_github),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    } else if (brand == AvatarBrand.GOOGLE) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White)
                .border(BorderStroke(1.dp, palette.divider), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_brand_google),
                contentDescription = null,
                // 保留矢量自带的四色，不能被 LocalContentColor 覆盖。
                tint = Color.Unspecified,
                modifier = Modifier.size(24.dp),
            )
        }
    } else {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(fallbackContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = fallbackBadge,
                style = BandBoxTheme.typography.cardTitle,
                color = fallbackTint,
            )
        }
    }
}

@Composable
private fun CountdownRing(
    remaining: Int,
    period: Int,
    color: Color,
    track: Color,
    size: Dp = 36.dp,
) {
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val stroke = 3.dp.toPx()
            val sweep = if (period > 0) (remaining.toFloat() / period).coerceIn(0f, 1f) else 0f
            drawArc(
                color = track,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (sweep > 0f) {
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * sweep,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        // 参考图：环内显示剩余秒数（仅 TOTP；HOTP 无周期不显示）。
        if (period > 0) {
            Text(
                text = "${remaining}s",
                style = BandBoxTheme.typography.bodySecondary.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PasteImportDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    BandBoxDialog(
        title = "粘贴导入 otpauth:// 文本",
        onDismissRequest = onDismiss,
        content = {
            BandBoxTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = "每行一条 otpauth://totp/…",
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )
        },
        actions = {
            BandBoxDialogButton(
                text = "导入",
                onClick = { onConfirm(text) },
                primary = true,
            )
            BandBoxDialogButton(
                text = "取消",
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun SetOffsetDialog(initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var text by remember { mutableStateOf(initial.toString()) }
    val parsed = text.trim().toIntOrNull()
    BandBoxDialog(
        title = "设置时钟偏移",
        onDismissRequest = onDismiss,
        content = {
            Column {
                Text(
                    text = "手环钟快了传负数，范围 -300..300 秒。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = BandBoxTheme.palette.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                BandBoxTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isDigit() || c == '-' } },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
        },
        actions = {
            BandBoxDialogButton(
                text = "下发",
                onClick = { if (parsed != null) onConfirm(parsed) },
                enabled = parsed != null,
                primary = true,
            )
            BandBoxDialogButton(
                text = "取消",
                onClick = onDismiss,
            )
        },
    )
}
