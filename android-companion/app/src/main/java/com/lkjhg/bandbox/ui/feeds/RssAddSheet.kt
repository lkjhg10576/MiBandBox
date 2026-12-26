package com.lkjhg.bandbox.ui.feeds

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.feature.feeds.RssCatalog
import com.lkjhg.bandbox.feature.feeds.RssCatalogEntry
import com.lkjhg.bandbox.feature.feeds.RssTextCleaner
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * 添加订阅内容视图（渲染在 [RssManagerSheet] 同一底部面板容器内）。
 *
 * - 「精选订阅」按目录分类展示，支持连续点击「＋」即时订阅并首次抓取；
 * - 「自定义地址」支持粘贴快捷操作、自动去除首尾空格、就地反馈错误或重复提示。
 */
@Composable
internal fun RssAddContent(
    state: HotRssViewModel.RssUiState,
    onAddCatalog: (RssCatalogEntry) -> Unit,
    onCustomUrlChange: (String) -> Unit,
    onCustomTitleChange: (String) -> Unit,
    onAddCustom: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var tabIndex by remember { mutableIntStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "添加订阅",
            onBack = {
                keyboard?.hide()
                onBack()
            },
        )

        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            BandBoxSegmentedControl(
                labels = listOf("精选订阅", "自定义地址"),
                selectedIndex = tabIndex,
                onSelect = {
                    keyboard?.hide()
                    tabIndex = it
                },
                height = 38.dp,
            )
        }

        Spacer(Modifier.height(10.dp))

        if (tabIndex == 0) {
            RssCatalogList(
                existingFeeds = state.feeds,
                onAddCatalog = onAddCatalog,
                modifier = Modifier.weight(1f),
            )
        } else {
            RssCustomAddForm(
                state = state,
                onUrlChange = onCustomUrlChange,
                onTitleChange = onCustomTitleChange,
                onSubmit = {
                    keyboard?.hide()
                    onAddCustom()
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RssCatalogList(
    existingFeeds: List<com.lkjhg.bandbox.feature.feeds.RssFeed>,
    onAddCatalog: (RssCatalogEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val motionEnabled = BandBoxTheme.motion.enabled
    val existingIds = remember(existingFeeds) { existingFeeds.map { it.id }.toSet() }
    val existingUrls = remember(existingFeeds) {
        existingFeeds.map { RssTextCleaner.canonicalizeUrl(it.url) }.toSet()
    }
    val grouped = remember { RssCatalog.ENTRIES.groupBy { it.groupName } }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
    ) {
        grouped.forEach { (category, entries) ->
            item(key = "cat_$category") {
                FeedListGroupHeader(title = category)
            }
            itemsIndexed(
                items = entries,
                key = { _, e -> e.id },
            ) { idx, entry ->
                if (idx > 0) BandBoxDivider()
                val subscribed = existingIds.contains(entry.id) ||
                    existingUrls.contains(RssTextCleaner.canonicalizeUrl(entry.url))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = entry.title,
                                style = BandBoxTheme.typography.body.copy(
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = palette.textPrimary,
                            )
                            if (entry.summaryOnly) FeedBadgeTag(text = "仅摘要")
                            if (entry.english) FeedBadgeTag(text = "EN")
                        }
                        if (entry.note.isNotBlank() && entry.note != "仅摘要") {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = entry.note,
                                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                                color = palette.textSecondary,
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = subscribed,
                        transitionSpec = {
                            if (motionEnabled) {
                                (fadeIn(tween(180)) + scaleIn(
                                    initialScale = 0.72f,
                                    animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
                                )) togetherWith (fadeOut(tween(120)) + scaleOut(targetScale = 0.8f))
                            } else {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            }
                        },
                        label = "rssCatalogAddState",
                    ) { isAdded ->
                        if (isAdded) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                BandBoxIcon(
                                    icon = BandBoxIcons.Ok,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = palette.textSecondary,
                                )
                                Text(
                                    text = "已订阅",
                                    style = BandBoxTheme.typography.caption.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = palette.textSecondary,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(
                                        role = Role.Button,
                                        onClick = { onAddCatalog(entry) },
                                    )
                                    .semantics { contentDescription = "订阅${entry.title}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                BandBoxIcon(
                                    icon = BandBoxIcons.AddCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp),
                                    tint = palette.brandPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun RssCustomAddForm(
    state: HotRssViewModel.RssUiState,
    onUrlChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "订阅地址",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) {
                            val pasted = clipboard.getText()?.text?.trim().orEmpty()
                            if (pasted.isNotEmpty()) onUrlChange(pasted)
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Paste,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = palette.brandPrimary,
                    )
                    Text(
                        text = "粘贴",
                        style = BandBoxTheme.typography.caption.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = palette.brandPrimary,
                    )
                }
            }
            BandBoxTextField(
                value = state.customUrlInput,
                onValueChange = onUrlChange,
                placeholder = "https://example.com/feed.xml",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            state.customUrlError?.let { err ->
                Text(
                    text = err,
                    style = BandBoxTheme.typography.caption,
                    color = palette.stockUp,
                    modifier = Modifier.padding(top = 5.dp, start = 4.dp),
                )
            }
            state.customAddSuccess?.let { okMsg ->
                Text(
                    text = okMsg,
                    style = BandBoxTheme.typography.caption,
                    color = palette.statusConnected,
                    modifier = Modifier.padding(top = 5.dp, start = 4.dp),
                )
            }
        }

        Column {
            Text(
                text = "订阅名称（可选）",
                style = BandBoxTheme.typography.caption.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = palette.textSecondary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            BandBoxTextField(
                value = state.customTitleInput,
                onValueChange = onTitleChange,
                placeholder = "留空使用默认名称",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Text(
            text = "仅支持公网 HTTPS 订阅地址。保存成功后将自动执行首次刷新。",
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = palette.textSecondary,
        )

        Spacer(Modifier.height(4.dp))

        PrimaryButton(
            text = "添加订阅",
            onClick = onSubmit,
            enabled = state.customUrlInput.trim().isNotEmpty(),
            fillMaxWidth = true,
        )
    }
}
