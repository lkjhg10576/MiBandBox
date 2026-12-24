package com.lkjhg.bandbox.feature.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lkjhg.bandbox.ui.components.BandBoxIcons

@Composable
fun LyricsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: LyricsViewModel = viewModel()
    val state by vm.state.collectAsState()
    val preview = state.lines.isNotEmpty()
    val resultsScroll = key(state.search.results) { rememberLazyListState() }
    val sending = state.status == LyricsStatus.SENDING
    var albums by rememberSaveable { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.onScreenOpened() }
    BackHandler(enabled = preview && !sending) { vm.closePreview() }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            reading = true
            scope.launch {
                val loaded = withContext(Dispatchers.IO) { readPickedFile(context, uri) }
                reading = false
                loaded.fold(
                    onSuccess = { (name, bytes) -> vm.loadFile(name, bytes) },
                    onFailure = { e -> vm.reportError("读取文件失败：${e.message ?: "未知错误"}") },
                )
            }
        }
    }

    if (albums && !preview) {
        AlbumScreen(state.search, vm, onBack, onHelp = { infoOpen = true }, onImport = { albums = false })
    } else key(preview) {
        PageScaffold(
            title = if (preview) "歌词预览" else "歌词本同步",
            onBack = { if (preview && !sending) vm.closePreview() else onBack() },
            actions = {
                TextButton(
                    text = "使用说明",
                    onClick = { infoOpen = true },
                    colors = ButtonDefaults.textButtonColors(
                        color = Color.Transparent,
                        disabledColor = Color.Transparent,
                        textColor = BandBoxTheme.palette.brandPrimary,
                        disabledTextColor = BandBoxTheme.palette.textSecondary,
                    ),
                    insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                )
            },
            bottomBar = if (preview) {
                {
                    TransferStatus(state)
                    PrimaryButton(
                        text = buttonText(state),
                        onClick = vm::send,
                        enabled = !sending,
                        icon = BandBoxIcons.Send,
                    )
                }
            } else null,
        ) {
            if (preview) {
                PreviewCard(state, vm::selectFormat, vm::setIncludeTranslation, vm::searchTranslation)
            } else if (reading) {
                Hint("正在读取文件…")
            } else {
                LyricsTabs(false) {
                    if (it && state.search.fetchingId != null) vm.cancelLookup()
                    albums = it
                }
                SearchCard(state.search, vm)
                state.error?.let { Hint(it, warning = true) }
                if (state.search.results.isNotEmpty()) ResultsCard(state.search, resultsScroll, vm::selectSong)
                SecondaryButton(
                    text = "选择本地 .lrc / .txt 文件",
                    onClick = {
                        vm.cancelLookup()
                        pickFile.launch(arrayOf("text/plain", "*/*"))
                    },
                    icon = BandBoxIcons.Lyrics,
                    neutral = true,
                )
            }
        }
    }

    if (infoOpen) {
        BandBoxDialog(
            title = "使用说明",
            onDismissRequest = { infoOpen = false },
            content = {
                Text(
                    text = "选择歌词源，输入歌名或歌手搜索，点选歌曲预览。搜索词和所选歌曲信息只发送给所选平台；若外语歌词附带翻译，可选择「含翻译」或「仅原文」导入，当前平台暂无翻译时也可手动从另一平台补充搜索。也可读取本地 .lrc / .txt 文件。\n\n" +
                        "选好导入格式与翻译选项后，在手环打开「设置 → 从手机传输」，再点「导入手环」。请以手环保存回执为准。\n\n" +
                        "在「专辑图片」搜索并点选封面，手机会从封面提取三种颜色并预览渐变。保持手环在「设置 → 从手机传输」页，选择已保存的歌词，点「应用渐变背景」。图片只在手机上处理。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = BandBoxTheme.palette.textSecondary,
                )
            },
            actions = {
                BandBoxDialogButton(
                    text = "知道了",
                    onClick = { infoOpen = false },
                    primary = true,
                )
            },
        )
    }
}

@Composable
internal fun LyricsTabs(albums: Boolean, onChange: (Boolean) -> Unit) {
    ChoiceRow(listOf("歌词导入", "专辑图片"), if (albums) 1 else 0) { onChange(it == 1) }
}

@Composable
internal fun SearchCard(search: SongSearchState, vm: LyricsViewModel, albums: Boolean = false) {
    val focus = LocalFocusManager.current
    val submit = {
        focus.clearFocus()
        vm.searchSongs()
    }
    BandBoxCard(Modifier.fillMaxWidth()) {
        if (!albums) {
            Text("在线获取歌词", style = BandBoxTheme.typography.cardTitle)
            Spacer(Modifier.height(12.dp))
        }
        ChoiceRow(LyricsSource.entries.map { it.label }, search.source.ordinal) { index ->
            vm.editSearch(search.query, LyricsSource.entries[index])
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BandBoxTextField(
                value = search.query,
                onValueChange = { vm.editSearch(it) },
                singleLine = true,
                placeholder = "歌名或歌手",
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
            PrimaryButton(
                text = if (search.searching) "搜索中" else "搜索",
                onClick = submit,
                enabled = search.query.isNotBlank() && !search.searching,
                modifier = Modifier.width(80.dp),
                fillMaxWidth = false,
                compact = true,
            )
        }
        search.message?.let {
            Spacer(Modifier.height(10.dp))
            Hint(it, warning = true)
        }
    }
}

@Composable
private fun ChoiceRow(labels: List<String>, selected: Int, enabled: Boolean = true, onSelect: (Int) -> Unit) {
    val palette = BandBoxTheme.palette
    TabRow(
        tabs = labels,
        selectedTabIndex = selected.coerceIn(0, (labels.size - 1).coerceAtLeast(0)),
        onTabSelected = { index -> if (enabled) onSelect(index) },
        modifier = Modifier.fillMaxWidth(),
        colors = TabRowDefaults.tabRowColors(
            backgroundColor = palette.surfaceSubtle,
            contentColor = palette.textSecondary,
            selectedBackgroundColor = palette.brandPrimary,
            selectedContentColor = Color.White,
        ),
        minWidth = 64.dp,
        maxWidth = 160.dp,
        height = 44.dp,
        cornerRadius = 12.dp,
    )
}

@Composable
private fun ResultsCard(search: SongSearchState, scroll: LazyListState, onPick: (OnlineSong) -> Unit) {
    val palette = BandBoxTheme.palette
    BandBoxCard(Modifier.fillMaxWidth()) {
        Text("${search.results.size} 首歌曲", style = BandBoxTheme.typography.cardTitle)
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.heightIn(max = 440.dp), state = scroll) {
            itemsIndexed(search.results, key = { _, song -> song.id }) { index, song ->
                if (index > 0) BandBoxDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onPick(song) }.padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            song.title, style = BandBoxTheme.typography.body, color = palette.textPrimary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        val detail = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ")
                        if (detail.isNotEmpty()) {
                            Text(
                                detail, style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (song.seconds > 0) Hint(clock(song.seconds))
                    if (song.id == search.fetchingId) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            size = 18.dp,
                        )
                    } else {
                        BandBoxIcon(
                            icon = BandBoxIcons.Next,
                            contentDescription = "预览",
                            modifier = Modifier.size(18.dp),
                            tint = palette.textSecondary,
                            weight = 330f,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewCard(
    state: LyricsUiState,
    onFormat: (LyricsFormat) -> Unit,
    onTranslationChoice: (Boolean) -> Unit,
    onSearchTranslation: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val colors = BandBoxTheme.features.lyrics
    BandBoxCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(BandBoxIcons.Lyrics, null, colors.container, colors.primary)
            Column(Modifier.weight(1f)) {
                Text(state.title, style = BandBoxTheme.typography.cardTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val details = state.song?.let { listOf(it.artist, it.source.label) }
                    ?: listOf(state.fileName.orEmpty(), state.encodingLabel)
                Hint(details.filter { it.isNotBlank() }.joinToString(" · "))
            }
        }
        if (state.hasTimestamp && state.nativeWordTiming) {
            Spacer(Modifier.height(16.dp))
            Text("导入格式", style = BandBoxTheme.typography.cardTitle)
            Spacer(Modifier.height(8.dp))
            ChoiceRow(
                labels = LyricsFormat.entries.map { it.label },
                selected = LyricsFormat.entries.indexOfFirst { it.wireName == state.format },
                enabled = state.status != LyricsStatus.SENDING,
            ) { onFormat(LyricsFormat.entries[it]) }
            Spacer(Modifier.height(6.dp))
            Hint(when {
                state.format == "line" -> "保留每行的开始时间"
                state.format == "word" -> "按词的开始时间分配逐字进度"
                else -> "按原始词时间细化逐字进度，保留可用的停顿"
            })
        } else if (state.hasTimestamp) {
            Spacer(Modifier.height(10.dp))
            Hint("此版本只有行时间，播放时整行亮起")
        } else {
            Spacer(Modifier.height(10.dp))
            Hint("纯文本歌词，将按默认节奏逐行播放")
        }
        if (state.hasTranslation) {
            Spacer(Modifier.height(16.dp))
            Text("歌词翻译", style = BandBoxTheme.typography.cardTitle)
            Spacer(Modifier.height(8.dp))
            ChoiceRow(
                labels = listOf("含翻译", "仅原文"),
                selected = if (state.includeTranslation) 0 else 1,
                enabled = state.status != LyricsStatus.SENDING,
            ) { onTranslationChoice(it == 0) }
            Spacer(Modifier.height(6.dp))
            val trSource = state.translationSource?.let { "（来自${it.label}）" }.orEmpty()
            Hint(
                if (state.includeTranslation) {
                    "已匹配 ${state.translationCount} 句翻译$trSource，手环将双语对照显示"
                } else {
                    "已保留 ${state.translationCount} 句可用翻译，当前仅导入原文"
                },
            )
        } else if (state.isForeign && state.song != null) {
            val other = if (state.song.source == LyricsSource.NETEASE) LyricsSource.QQ else LyricsSource.NETEASE
            Spacer(Modifier.height(16.dp))
            Text("歌词翻译", style = BandBoxTheme.typography.cardTitle)
            Spacer(Modifier.height(6.dp))
            Hint(
                state.translationMessage ?: "当前歌词在${state.song.source.label}未附带翻译",
                warning = state.translationMessage != null,
            )
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = if (state.searchingTranslation) "正在从${other.label}搜索翻译…" else "从${other.label}搜索翻译",
                onClick = onSearchTranslation,
                enabled = !state.searchingTranslation && state.status != LyricsStatus.SENDING,
                neutral = true,
                compact = true,
            )
        }
    }
    BandBoxCard(Modifier.fillMaxWidth()) {
        val pairs = if (state.pairCount > 0) " · ${state.pairCount} 句翻译" else ""
        Text("歌词 · ${state.lines.size} 行$pairs", style = BandBoxTheme.typography.cardTitle)
        Spacer(Modifier.height(8.dp))
        val subIndices = remember(state.pairs) { state.pairs.map { it.second }.toSet() }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            itemsIndexed(state.lines) { index, line ->
                val isSub = index in subIndices
                Row(
                    Modifier.fillMaxWidth().padding(
                        top = if (isSub) 0.dp else 5.dp,
                        bottom = 5.dp,
                    ),
                ) {
                    if (state.hasTimestamp) {
                        val t = state.lineTimes[index]
                        Text(
                            if (isSub) "" else if (t >= 0) clock((t / 1000).toInt()) else "—",
                            modifier = Modifier.width(55.dp), color = palette.textSecondary,
                            style = BandBoxTheme.typography.numeric,
                        )
                    }
                    Text(
                        line,
                        style = if (isSub) BandBoxTheme.typography.bodySecondary else BandBoxTheme.typography.body,
                        color = if (isSub) palette.textSecondary else palette.textPrimary,
                    )
                }
            }
        }
    }
}

private fun clock(seconds: Int) =
    (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')

@Composable
internal fun Hint(text: String, warning: Boolean = false) {
    val palette = BandBoxTheme.palette
    Text(text, style = BandBoxTheme.typography.bodySecondary, color = if (warning) palette.statusWarning else palette.textSecondary)
}

@Composable
private fun TransferStatus(state: LyricsUiState) {
    val palette = BandBoxTheme.palette
    val text = when (state.status) {
        LyricsStatus.SENDING -> if (state.sendDispatched) "已发往手环，等待手环确认…" else "正在发送至手环（共 ${state.progressTotal} 包）…"
        LyricsStatus.SENT -> {
            val result = if (state.ackConfirmed) "手环已确认保存：${state.savedName ?: state.title}"
                else "未收到保存回执，请在手环「设置 → 从手机传输」查看"
            result + state.timesNote?.let { "（$it）" }.orEmpty()
        }
        LyricsStatus.FAILED -> state.error.orEmpty()
        else -> state.timesNote ?: "请在手环打开「设置 → 从手机传输」"
    }
    Text(
        text, style = BandBoxTheme.typography.bodySecondary, modifier = Modifier.padding(vertical = 8.dp),
        color = when {
            state.status == LyricsStatus.FAILED || state.timesNote != null -> palette.statusWarning
            state.status != LyricsStatus.SENT -> palette.textSecondary
            state.ackConfirmed -> palette.statusConnected
            else -> palette.statusWarning
        },
    )
}

private fun buttonText(state: LyricsUiState): String = when (state.status) {
    LyricsStatus.SENDING -> when {
        state.sendDispatched -> "等待手环确认…"
        state.progressReceived > 0 -> "传输中 ${state.progressReceived}/${state.progressTotal}"
        else -> "发送中…"
    }
    LyricsStatus.SENT -> "再次导入手环"
    else -> "导入手环"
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
