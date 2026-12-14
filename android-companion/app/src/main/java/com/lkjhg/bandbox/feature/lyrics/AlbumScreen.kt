package com.lkjhg.bandbox.feature.lyrics

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.components.BandBoxTopBar
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
internal fun AlbumScreen(
    search: SongSearchState,
    vm: LyricsViewModel,
    onBack: () -> Unit,
    onHelp: () -> Unit,
    onImport: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val loader = remember { AlbumArtLoader() }
    var selected by remember { mutableStateOf<Pair<OnlineSong, AlbumArt>?>(null) }
    val covers = remember(search.results) {
        search.results.filter { it.coverUrl.isNotEmpty() }.distinctBy { it.coverUrl }
    }
    Column(Modifier.fillMaxSize().background(palette.background)) {
        BandBoxTopBar("歌词本同步", onBack) {
            TextButton(onClick = onHelp) { Text("使用说明") }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { LyricsTabs(true) { if (!it) onImport() } }
            item(span = { GridItemSpan(maxLineSpan) }) { SearchCard(search, vm, albums = true) }
            if (search.message == null && !search.searching) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    if (search.results.isNotEmpty() && covers.isEmpty()) Hint("没有找到封面，试试另一个音乐源", true)
                    else Hint("点选封面取色，为手环中已有的歌词设置渐变背景。")
                }
            }
            items(covers, key = { it.coverUrl }) { song ->
                CoverCard(song, loader) { selected = song to it }
            }
        }
    }
    selected?.let { (song, art) ->
        BackgroundDialog(song, art, vm.albumSync) { selected = null }
    }
}

@Composable
private fun CoverCard(song: OnlineSong, loader: AlbumArtLoader, onPick: (AlbumArt) -> Unit) {
    val palette = BandBoxTheme.palette
    val type = BandBoxTheme.typography
    var art by remember { mutableStateOf<AlbumArt?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(song.coverUrl, retry) {
        failed = false
        try {
            art = loader.load(song)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(
        Modifier.clip(RoundedCornerShape(20.dp)).background(palette.surfaceCard)
            .clickable(enabled = art != null || failed, onClickLabel = if (failed) "重试" else "提取背景色") {
                if (failed) retry++ else art?.let(onPick)
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(palette.surfaceSubtle), contentAlignment = Alignment.Center) {
            val loaded = art
            when {
                loaded != null -> {
                    Image(loaded.image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Text(
                        "${loaded.width}×${loaded.height}", color = Color.White, style = type.bodySecondary,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                            .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                failed -> Hint("加载失败，点按重试", true)
                else -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(song.title, style = type.cardTitle, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            for (line in listOf(song.artist, song.album, song.releaseDate)) {
                Text(line.ifBlank { "—" }, style = type.bodySecondary, color = palette.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun BackgroundDialog(song: OnlineSong, art: AlbumArt, sync: AlbumSync, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var colors by remember { mutableStateOf<List<String>>(emptyList()) }
    var titles by remember { mutableStateOf<List<String>>(emptyList()) }
    var target by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        loading = true
        error = null
        target = null
        titles = emptyList()
        if (colors.isEmpty()) colors = art.background()
        try {
            titles = sync.titles()
        } catch (e: IOException) {
            error = e.message
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(if (saved) "渐变背景已保存" else "选择手环歌词") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (colors.isNotEmpty()) {
                    val stops = remember(colors) { colors.map { Color(android.graphics.Color.parseColor(it)) } }
                    Row(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(stops), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 24.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Image(art.image.asImageBitmap(), null, Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
                        Column {
                            Text(song.title, color = Color.White, style = BandBoxTheme.typography.cardTitle,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artist.ifBlank { "渐变预览" }, color = Color.White.copy(alpha = 0.8f),
                                style = BandBoxTheme.typography.bodySecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (saved) {
                    Text("手环已确认保存《$target》的渐变背景。")
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Hint("请在手环打开「设置 → 从手机传输」") }
                        TextButton(onClick = { refresh++ }, enabled = !loading && !saving) { Text("刷新") }
                    }
                    error?.let { Hint(it, true) }
                    when {
                        loading -> Text("正在读取手环歌词…")
                        titles.isEmpty() && error == null -> Text("手环暂无歌词，请先导入一首。")
                        titles.isNotEmpty() -> LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            items(titles, key = { it }) { name ->
                                Row(
                                    Modifier.fillMaxWidth().selectable(target == name, enabled = !saving, role = Role.RadioButton) {
                                        target = name
                                        error = null
                                    }.heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = target == name, onClick = null)
                                    Text(name, modifier = Modifier.padding(start = 10.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { if (!saved) TextButton(onClick = onClose, enabled = !saving) { Text("取消") } },
        confirmButton = {
            if (saved) TextButton(onClick = onClose) { Text("完成") }
            else TextButton(enabled = target != null && !saving && !loading, onClick = {
                val name = target ?: return@TextButton
                error = null
                saving = true
                scope.launch {
                    try {
                        sync.save(name, colors)
                        saved = true
                    } catch (e: IOException) {
                        error = e.message
                    } finally {
                        saving = false
                    }
                }
            }) { Text(if (saving) "保存中…" else "应用渐变背景") }
        },
    )
}
