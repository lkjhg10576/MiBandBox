package com.lkjhg.bandbox.ui.feeds

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.RssArticle
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils

/**
 * 全屏 RSS 正文阅读层（覆盖当前页面与悬浮底栏）。
 *
 * - 独立阅读排版：17sp 字号 / 27sp 行高 / 充足段间距；
 * - 顶部提供返回、标记已读/未读、打开原文操作；
 * - 支持从手环已有阅读进度继续，也支持一键切回从头阅读；
 * - 返回后无缝恢复原来的文章列表、筛选状态与滚动位置。
 */
@Composable
internal fun RssReaderOverlay(
    article: RssArticle?,
    sourceName: String,
    resumeFromOffset: Boolean,
    onToggleResume: (Boolean) -> Unit,
    onMarkRead: (String, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val motionEnabled = BandBoxTheme.motion.enabled
    val context = LocalContext.current
    val visibleState = remember { mutableStateOf(article != null) }
    val lastArticle = remember { mutableStateOf(article) }
    if (article != null) lastArticle.value = article

    LaunchedEffect(article) {
        visibleState.value = article != null
    }

    val enterAnim = remember(motionEnabled) {
        if (motionEnabled) {
            slideInVertically(tween(260)) { it / 6 } + fadeIn(tween(220))
        } else {
            fadeIn(snap())
        }
    }
    val exitAnim = remember(motionEnabled) {
        if (motionEnabled) {
            slideOutVertically(tween(200)) { it / 6 } + fadeOut(tween(180))
        } else {
            fadeOut(snap())
        }
    }

    MiuixPopupUtils.DialogLayout(
        visible = visibleState,
        enterTransition = enterAnim,
        exitTransition = exitAnim,
        enableWindowDim = false,
        enableAutoLargeScreen = false,
        dimEnterTransition = null,
        dimExitTransition = null,
        dimAlpha = null,
        onDismissFinished = {
            if (article == null) lastArticle.value = null
        },
        renderInRootScaffold = true,
    ) {
        val current = article ?: lastArticle.value ?: return@DialogLayout
        BackHandler(enabled = article != null) { onClose() }

        val scroll = rememberScrollState()
        LaunchedEffect(current.aid, resumeFromOffset) {
            scroll.scrollTo(0)
        }

        val isRead = current.readState == RssArticle.STATE_READ
        val hasHttpLink = current.link.startsWith("https://") || current.link.startsWith("http://")
        val timeText = FeedFormatters.formatRelativeRssTime(
            epochMillis = current.pubAtMillis ?: if (current.timeUnknown) null else current.firstSeenAtMillis,
            nowMillis = System.currentTimeMillis(),
            timeUnknown = current.timeUnknown,
        )

        val paragraphs = remember(current.body, current.readOffset, resumeFromOffset) {
            val raw = if (resumeFromOffset && current.readOffset > 0) {
                val len = FeedProtocol.codePointLength(current.body)
                val skip = current.readOffset.coerceAtMost(len)
                val startIdx = current.body.offsetByCodePoints(0, skip)
                current.body.substring(startIdx)
            } else {
                current.body
            }
            raw.split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.surfaceCard)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // 顶部阅读栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onClose)
                        .semantics { contentDescription = "返回列表" },
                    contentAlignment = Alignment.Center,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Back,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = palette.textPrimary,
                    )
                }

                Text(
                    text = sourceName,
                    style = BandBoxTheme.typography.body.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )

                FeedActionTextButton(
                    text = if (isRead) "标未读" else "标已读",
                    onClick = { onMarkRead(current.aid, !isRead) },
                )

                if (hasHttpLink) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.link)))
                                } catch (_: Exception) {
                                }
                            }
                            .semantics { contentDescription = "打开原文" },
                        contentAlignment = Alignment.Center,
                    ) {
                        BandBoxIcon(
                            icon = BandBoxIcons.OpenExternal,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = palette.textPrimary,
                        )
                    }
                }
            }

            BandBoxDivider()

            // 正文滚动区
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                ) {
                    Text(
                        text = current.title,
                        style = BandBoxTheme.typography.topBarTitle.copy(
                            fontSize = 22.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = palette.textPrimary,
                    )

                    Spacer(Modifier.height(10.dp))

                    val meta = buildList {
                        add(sourceName)
                        add(timeText)
                        if (current.summaryOnly) add("仅摘要")
                        if (current.truncatedPhone) add("已截断至 50000 字")
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                        color = palette.textSecondary,
                    )

                    // 手环进度续读切换条
                    if (current.readOffset > 0) {
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.brandContainer)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (resumeFromOffset) {
                                    "已从手环进度第 ${current.readOffset} 字处继续"
                                } else {
                                    "手环已读到第 ${current.readOffset} 字"
                                },
                                style = BandBoxTheme.typography.caption.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = palette.brandPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (resumeFromOffset) "从头阅读" else "继续阅读",
                                style = BandBoxTheme.typography.caption.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = palette.brandPrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onToggleResume(!resumeFromOffset) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))

                    if (paragraphs.isEmpty()) {
                        Text(
                            text = "该文章暂无正文内容",
                            style = BandBoxTheme.typography.body.copy(
                                fontSize = 17.sp,
                                lineHeight = 27.sp,
                            ),
                            color = palette.textSecondary,
                        )
                    } else {
                        paragraphs.forEachIndexed { idx, paragraph ->
                            if (idx > 0) Spacer(Modifier.height(14.dp))
                            Text(
                                text = paragraph,
                                style = BandBoxTheme.typography.body.copy(
                                    fontSize = 17.sp,
                                    lineHeight = 27.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                                color = palette.textPrimary,
                            )
                        }
                    }

                    if (hasHttpLink) {
                        Spacer(Modifier.height(24.dp))
                        BandBoxDivider()
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.surfaceSubtle)
                                .clickable {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.link)))
                                    } catch (_: Exception) {
                                    }
                                }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            BandBoxIcon(
                                icon = BandBoxIcons.OpenExternal,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = palette.brandPrimary,
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                text = "在浏览器中打开原文",
                                style = BandBoxTheme.typography.bodySecondary.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = palette.brandPrimary,
                            )
                        }
                    }

                    Spacer(Modifier.height(28.dp))
                }
            }
        }
    }
}
