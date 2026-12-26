package com.lkjhg.bandbox.ui.diagnostics

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxTopBarAction
import com.lkjhg.bandbox.ui.components.SectionTitle
import top.yukonga.miuix.kmp.basic.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.log.LogEntry
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.TransportErrorText
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.launch
import com.lkjhg.bandbox.ui.components.BandBoxIcons

// ------------------------------------------------------------------
// 纯逻辑（可单测，不依赖 Android framework）
// ------------------------------------------------------------------


/** 日志区最多显示的条数（取最近 [LOG_LIMIT] 条）。 */
const val DIAG_LOG_LIMIT = 50

/** 测试 Ping 的超时时间。 */
const val DIAG_PING_TIMEOUT_MS = 3_000L

private const val PING_APP = "bandbox-lyrics"
private const val PING_TYPE = "hello"
private const val PONG_TYPE = "pong"
private const val PROTOCOL_VERSION = 1

/** 构造测试 Ping 负载：`{"app":"bandbox-lyrics","v":1,"type":"hello","id":"ping-<随机>"}`。 */
fun buildPingEnvelope(id: String): String {
    val obj = JsonObject()
    obj.addProperty("app", PING_APP)
    obj.addProperty("v", PROTOCOL_VERSION)
    obj.addProperty("type", PING_TYPE)
    obj.addProperty("id", id)
    return obj.toString()
}

/** 从 JSON 中取顶层 `id`；解析失败或缺失返回 null。 */
fun extractPongId(json: String): String? = try {
    val element = JsonParser.parseString(json)
    if (element.isJsonObject && element.asJsonObject.has("id")) {
        val id = element.asJsonObject.get("id")
        if (id.isJsonPrimitive && id.asJsonPrimitive.isString) id.asString else null
    } else {
        null
    }
} catch (_: Exception) {
    null
}

/** 是否是指定 id 的 pong 回执。 */
fun isPongFor(message: IncomingMessage, id: String): Boolean =
    message.app == PING_APP && message.type == PONG_TYPE && extractPongId(message.json) == id

/** 单条日志展示格式：`[TX]/[RX]/[SYS] app · 摘要`（[LogBus] 文本已脱敏）。 */
fun formatLogLine(direction: LogDirection, app: String, text: String): String =
    "[${direction.name}] $app · $text"

/**
 * 把 [LogBus] 的条目（新→旧）转成展示用行：取最近 [limit] 条并反转为时间正序（旧→新），
 * 最新一条在最后，配合日志区自动滚动到底部。
 */
fun formatLogLines(entries: List<LogEntry>, limit: Int = DIAG_LOG_LIMIT): List<String> =
    entries.take(limit).reversed().map { formatLogLine(it.direction, it.app, it.text) }

/** 生成 `ping-<随机>` 形式的请求 id。 */
fun newPingId(
    nowMillis: Long = System.currentTimeMillis(),
    salt: Int = (1000..9999).random(),
): String = "ping-" + nowMillis.toString(36) + "-" + salt

/** 测试 Ping 的界面状态。 */
sealed interface PingState {
    data object Idle : PingState
    data object Running : PingState
    data class Success(val rttMs: Int) : PingState
    data class Failed(val reason: String?) : PingState
}

/** 状态文案；[PingState.Idle] 返回 null（不展示）。 */
fun pingStatusText(state: PingState): String? = when (state) {
    PingState.Idle -> null
    PingState.Running -> "正在测试…"
    is PingState.Success -> "Ping 成功 · ${state.rttMs}ms"
    is PingState.Failed ->
        if (state.reason.isNullOrBlank()) "Ping 失败 · 超时" else "Ping 失败 · ${state.reason}"
}

/** 手动唤醒并打开手环端 BandBox 的界面状态。 */
sealed interface LaunchState {
    data object Idle : LaunchState
    data object Running : LaunchState
    data object Success : LaunchState
    data class Failed(val reason: String?) : LaunchState
}

/** 唤醒状态文案；[LaunchState.Idle] 返回 null（不展示）。 */
fun launchStatusText(state: LaunchState): String? = when (state) {
    LaunchState.Idle -> null
    LaunchState.Running -> "正在唤醒手环…"
    LaunchState.Success -> "已唤醒手环并打开「从手机传输」"
    is LaunchState.Failed ->
        if (state.reason.isNullOrBlank()) "唤醒失败" else "唤醒失败 · ${state.reason}"
}

// ------------------------------------------------------------------
// 视觉常量
// ------------------------------------------------------------------

private val LogLineStyle = TextStyle(
    fontSize = 12.sp,
    lineHeight = 18.sp,
    fontFamily = FontFamily.Monospace,
)

private val StatLabelStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

private val StatNumberStyle = TextStyle(
    fontSize = 28.sp,
    lineHeight = 34.sp,
    fontWeight = FontWeight.Bold,
    fontFeatureSettings = "tnum",
)

private val InfoValueStyle = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)

// ------------------------------------------------------------------
// 页面
// ------------------------------------------------------------------

/**
 * 连接诊断页：包名 / 签名 SHA-256 核验、TX/RX 计数、脱敏实时日志、测试 Ping。
 *
 * 只读 [AppContainer]，不申请权限、不改 manifest。
 */
@Composable
fun DiagnosticsScreen(onBack: (() -> Unit)? = null) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val signature = remember { SignatureInfo.from(context) }

    val stats by AppContainer.client.stats.collectAsState()
    val logs by AppContainer.logs.entries.collectAsState()
    val connection by AppContainer.client.connection.collectAsState()
    val device by AppContainer.client.device.collectAsState()
    val heartbeat by AppContainer.client.heartbeat.collectAsState()
    val failureReason by AppContainer.client.failureReason.collectAsState()
    val reconnectAttempt by AppContainer.client.reconnectAttempt.collectAsState()
    val reconnectExhausted by AppContainer.client.reconnectExhausted.collectAsState()

    // 「…」清空的是本页面的日志显示（LogBus 为共享只读源，不清空底层条目）。
    var clearedAt by remember { mutableStateOf(0L) }
    val visibleLogs = logs.filter { it.atMillis >= clearedAt }
    val lines = remember(visibleLogs) { formatLogLines(visibleLogs) }

    val logListState = rememberLazyListState()
    LaunchedEffect(lines.size, lines.lastOrNull()) {
        if (lines.isNotEmpty()) {
            logListState.animateScrollToItem(lines.lastIndex)
        }
    }

    val scope = rememberCoroutineScope()
    var pingState by remember { mutableStateOf<PingState>(PingState.Idle) }
    var launchState by remember { mutableStateOf<LaunchState>(LaunchState.Idle) }

    fun startPing() {
        if (pingState is PingState.Running) return
        pingState = PingState.Running
        scope.launch {
            // 走客户端统一的双向心跳（bandbox-hb ping → pong），不依赖手环停在哪个页面。
            val startedAt = SystemClock.elapsedRealtime()
            val ok = AppContainer.client.probeLink(DIAG_PING_TIMEOUT_MS)
            if (ok) {
                pingState = PingState.Success(
                    (SystemClock.elapsedRealtime() - startedAt).toInt()
                )
            } else {
                pingState = PingState.Failed(
                    if (AppContainer.client.connection.value == ConnectionState.CONNECTED) {
                        "手环应用未响应"
                    } else {
                        "未连接"
                    }
                )
            }
        }
    }

    fun startLaunch() {
        if (launchState is LaunchState.Running) return
        launchState = LaunchState.Running
        scope.launch {
            val result = AppContainer.watchAutoLauncher.launchNow()
            launchState = if (result.ok) {
                LaunchState.Success
            } else {
                LaunchState.Failed(TransportErrorText.text(result.error))
            }
        }
    }

    PageScaffold(
        title = "连接诊断",
        onBack = onBack,
        largeTitle = onBack == null,
        actions = {
            BandBoxTopBarAction(
                icon = BandBoxIcons.Delete,
                contentDescription = "清空日志",
                onClick = { clearedAt = System.currentTimeMillis() },
            )
        },
    ) {
        // ---- 信息卡：包名 / 签名指纹 / 连接 / 心跳 ----
        BandBoxCard(contentPadding = PaddingValues(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("应用包名", style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
                Spacer(Modifier.weight(1f))
                Text(
                    text = BuildConfig.APPLICATION_ID,
                    style = InfoValueStyle.copy(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp),
                    color = palette.textSecondary,
                )
            }
            Spacer(Modifier.height(10.dp))
            BandBoxDivider()
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("签名指纹", style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
                Spacer(Modifier.weight(1f))
                StatusChip(
                    text = if (signature.debugBuild) "调试签名" else "SHA-256 已校验",
                    color = if (signature.debugBuild) palette.statusWarning else palette.statusConnected,
                    container = if (signature.debugBuild) palette.statusWarningContainer else palette.statusConnectedContainer,
                    showDot = true,
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceSubtle)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (signature.hasFingerprint) signature.sha256Hex else "无法读取签名信息",
                    style = LogLineStyle.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                    color = palette.textSecondary,
                )
            }
            Spacer(Modifier.height(10.dp))
            BandBoxDivider()
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("连接状态", style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
                Spacer(Modifier.weight(1f))
                StatusChip(
                    text = when {
                        reconnectExhausted -> "连接失败"
                        connection == ConnectionState.CONNECTED -> "已连接"
                        connection == ConnectionState.CONNECTING || reconnectAttempt > 0 -> "连接中"
                        else -> "未连接"
                    },
                    color = if (connection == ConnectionState.CONNECTED) {
                        palette.statusConnected
                    } else {
                        palette.statusWarning
                    },
                    container = if (connection == ConnectionState.CONNECTED) {
                        palette.statusConnectedContainer
                    } else {
                        palette.statusWarningContainer
                    },
                    showDot = true,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = ConnectionStatusUi.subtitle(
                    device,
                    connection,
                    reconnectAttempt,
                    failureReason,
                    reconnectExhausted,
                ),
                style = BandBoxTheme.typography.bodySecondary,
                color = if (connection == ConnectionState.CONNECTED) {
                    palette.textSecondary
                } else {
                    palette.statusWarning
                },
            )
            Spacer(Modifier.height(10.dp))
            BandBoxDivider()
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("双向心跳", style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
                Spacer(Modifier.weight(1f))
                Text(
                    text = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
                    style = BandBoxTheme.typography.bodySecondary.copy(fontWeight = FontWeight.Medium),
                    color = when {
                        connection == ConnectionState.CONNECTED &&
                            heartbeat.state == HeartbeatState.RESPONSIVE -> palette.statusConnected
                        heartbeat.state == HeartbeatState.SILENT -> palette.statusWarning
                        else -> palette.textSecondary
                    },
                )
            }
        }

        // ---- TX / RX 统计（严格等高 + 方向徽标）----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BandBoxCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "已发包",
                        style = StatLabelStyle,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        text = "TX ↑",
                        color = palette.brandPrimary,
                        container = palette.brandContainer,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${stats.txCount}",
                    style = BandBoxTheme.typography.displayNumber,
                    color = palette.textPrimary,
                )
            }
            BandBoxCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "已收包",
                        style = StatLabelStyle,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        text = "RX ↓",
                        color = palette.statusConnected,
                        container = palette.statusConnectedContainer,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${stats.rxCount}",
                    style = BandBoxTheme.typography.displayNumber,
                    color = palette.textPrimary,
                )
            }
        }

        // ---- 实时通信日志（暗色终端面板 + 方向语法着色）----
        SectionTitle(
            text = "实时通信日志",
            action = {
                Text(
                    text = "${lines.size} 条",
                    style = BandBoxTheme.typography.caption,
                    color = palette.textSecondary,
                )
            },
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(230.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.terminalBackground)
                .border(0.75.dp, palette.terminalBorder, RoundedCornerShape(18.dp)),
        ) {
            if (lines.isEmpty()) {
                Text(
                    text = "等待通信数据包…",
                    style = LogLineStyle,
                    color = Color(0xFF7C8596),
                    modifier = Modifier.padding(14.dp),
                )
            } else {
                LazyColumn(
                    state = logListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(count = lines.size) { index ->
                        val line = lines[index]
                        val lineColor = when {
                            line.startsWith("[RX]") -> Color(0xFF4ADE80)
                            line.startsWith("[TX]") -> Color(0xFF60A5FA)
                            line.startsWith("[SYS]") -> Color(0xFFFBBF24)
                            else -> Color(0xFFD1D5DB)
                        }
                        Text(
                            text = line,
                            style = LogLineStyle,
                            color = lineColor,
                        )
                    }
                }
            }
        }

        // ---- 测试 Ping 与唤醒操作 ----
        val statusText = pingStatusText(pingState)
        if (statusText != null) {
            StatusChip(
                text = statusText,
                color = when (pingState) {
                    is PingState.Success -> palette.statusConnected
                    is PingState.Failed -> palette.statusWarning
                    else -> palette.textSecondary
                },
                container = when (pingState) {
                    is PingState.Success -> palette.statusConnectedContainer
                    is PingState.Failed -> palette.statusWarningContainer
                    else -> palette.surfaceSubtle
                },
                showDot = true,
            )
        }
        val launchText = launchStatusText(launchState)
        if (launchText != null) {
            StatusChip(
                text = launchText,
                color = when (launchState) {
                    LaunchState.Success -> palette.statusConnected
                    is LaunchState.Failed -> palette.statusWarning
                    else -> palette.textSecondary
                },
                container = when (launchState) {
                    LaunchState.Success -> palette.statusConnectedContainer
                    is LaunchState.Failed -> palette.statusWarningContainer
                    else -> palette.surfaceSubtle
                },
                showDot = true,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrimaryButton(
                text = if (pingState is PingState.Running) "测试中…" else "测试 Ping",
                onClick = { startPing() },
                modifier = Modifier.weight(1f),
                enabled = pingState !is PingState.Running,
                fillMaxWidth = false,
                compact = true,
                icon = BandBoxIcons.Send,
            )
            SecondaryButton(
                text = if (launchState is LaunchState.Running) "唤醒中…" else "唤醒手环端",
                onClick = { startLaunch() },
                modifier = Modifier.weight(1f),
                enabled = launchState !is LaunchState.Running,
                fillMaxWidth = false,
                tonal = true,
                compact = true,
                icon = BandBoxIcons.Remote,
            )
        }
        if (connection != ConnectionState.CONNECTED) {
            SecondaryButton(
                text = "重新连接手环",
                onClick = { AppContainer.client.restart() },
                icon = BandBoxIcons.Refresh,
            )
        }
    }
}
