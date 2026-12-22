package com.lkjhg.bandbox.feature.feeds

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 热搜榜与 RSS 阅读页的状态机（独立于 [FeedsViewModel]，不干扰既有股指/汇率单测）。
 */
class HotRssViewModel(
    private val hotRepository: HotRepository,
    private val rssRepository: RssRepository,
    private val feedHub: FeedHub,
    private val client: CompanionClient,
    private val scopeOverride: CoroutineScope? = null,
) : ViewModel() {

    private val scope: CoroutineScope get() = scopeOverride ?: viewModelScope

    data class HotUiState(
        val selectedPlatform: String = "",
        val statuses: List<HotPlatformStatus> = emptyList(),
        val snapshot: HotSnapshot? = null,
        val loading: Boolean = false,
        val pushing: Boolean = false,
        val error: String? = null,
        val notice: String? = null,
        val dailyHotInput: String = "",
        val dailyHotMessage: String? = null,
        val testingDailyHot: Boolean = false,
        val showManager: Boolean = false,
    )

    data class RssUiState(
        val filter: String = "unread",
        val selectedFid: String = "",
        val feeds: List<RssFeed> = emptyList(),
        val articles: List<RssArticle> = emptyList(),
        val totalUnread: Int = 0,
        val refreshing: Boolean = false,
        val pushing: Boolean = false,
        val notice: String? = null,
        val error: String? = null,
        val customUrlInput: String = "",
        val customTitleInput: String = "",
        val rssHubInput: String = "",
        val showManage: Boolean = false,
        val openArticle: RssArticle? = null,
        val resumeFromOffset: Boolean = false,
    )

    private val _hot = MutableStateFlow(
        HotUiState(
            selectedPlatform = hotRepository.enabledPlatforms().firstOrNull()?.id ?: "v2ex",
            statuses = hotRepository.platformStatuses(),
            dailyHotInput = hotRepository.dailyHotApiUrl(),
        ),
    )
    val hot: StateFlow<HotUiState> = _hot.asStateFlow()

    private val _rss = MutableStateFlow(
        RssUiState(
            feeds = rssRepository.listFeeds(),
            articles = rssRepository.listArticles("unread", limit = 60),
            totalUnread = rssRepository.feedsSnapshot(includeFirstItems = false).totalUnread,
            rssHubInput = rssRepository.rssHubBaseUrl(),
        ),
    )
    val rss: StateFlow<RssUiState> = _rss.asStateFlow()

    val connection: StateFlow<ConnectionState> = client.connection

    private var hotRequestSeq = 0

    init {
        loadHot(force = false)
        reloadRssLocal()
    }

    // -----------------------------------------------------------------
    // 热搜榜
    // -----------------------------------------------------------------

    fun selectHotPlatform(id: String) {
        if (_hot.value.selectedPlatform == id) return
        _hot.update { it.copy(selectedPlatform = id, snapshot = null, error = null, notice = null) }
        loadHot(force = false)
    }

    fun refreshHot() = loadHot(force = true)

    private fun loadHot(force: Boolean) {
        val pid = _hot.value.selectedPlatform.ifEmpty {
            hotRepository.enabledPlatforms().firstOrNull()?.id.orEmpty()
        }
        if (pid.isEmpty()) {
            _hot.update { it.copy(loading = false, snapshot = null, error = "请至少启用一个热搜平台") }
            return
        }
        val seq = ++hotRequestSeq
        _hot.update { it.copy(selectedPlatform = pid, loading = true, error = null, notice = null) }
        scope.launch {
            val snap = withContext(Dispatchers.IO) {
                try {
                    hotRepository.get(pid, force = force)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    HotSnapshot(
                        ok = false, platform = pid, name = pid,
                        platforms = hotRepository.enabledPlatforms(),
                        reason = FeedProtocol.REASONS.INTERNAL, msg = "手机端内部错误",
                    )
                }
            }
            if (seq != hotRequestSeq) return@launch
            _hot.update { st ->
                st.copy(
                    loading = false,
                    statuses = hotRepository.platformStatuses(),
                    snapshot = if (snap.ok) snap else st.snapshot,
                    error = if (snap.ok) snap.msg else (snap.msg ?: FeedProtocol.reasonText(snap.reason)),
                )
            }
        }
    }

    fun pushHot() {
        if (_hot.value.pushing) return
        val pid = _hot.value.selectedPlatform
        _hot.update { it.copy(pushing = true, notice = null) }
        scope.launch {
            val res = withContext(Dispatchers.IO) { feedHub.pushHot(pid, force = false) }
            _hot.update {
                it.copy(
                    pushing = false,
                    notice = if (res.ok) "已同步到手环（${res.byteLength} 字节）" else "同步失败：${res.error ?: "未知错误"}",
                )
            }
        }
    }

    fun toggleHotManager() {
        _hot.update { it.copy(showManager = !it.showManager) }
    }

    fun setHotPlatformEnabled(id: String, enabled: Boolean) {
        hotRepository.setPlatformEnabled(id, enabled)
        val enabledList = hotRepository.enabledPlatforms()
        val cur = _hot.value.selectedPlatform
        val nextSel = if (enabledList.any { it.id == cur }) cur else enabledList.firstOrNull()?.id.orEmpty()
        _hot.update {
            it.copy(
                statuses = hotRepository.platformStatuses(),
                selectedPlatform = nextSel,
                snapshot = if (nextSel != cur) null else it.snapshot,
                error = null,
            )
        }
        if (nextSel != cur && nextSel.isNotEmpty()) loadHot(force = false)
    }

    fun moveHotPlatform(id: String, delta: Int) {
        hotRepository.movePlatform(id, delta)
        _hot.update { it.copy(statuses = hotRepository.platformStatuses()) }
    }

    fun resetHotPlatform(id: String) {
        hotRepository.resetPlatformState(id)
        _hot.update { it.copy(statuses = hotRepository.platformStatuses(), notice = "已解除暂停/停用状态") }
        if (_hot.value.selectedPlatform == id) loadHot(force = true)
    }

    fun onDailyHotInputChange(value: String) {
        _hot.update { it.copy(dailyHotInput = value, dailyHotMessage = null) }
    }

    fun saveDailyHotUrl() {
        val err = hotRepository.saveDailyHotApiUrl(_hot.value.dailyHotInput)
        _hot.update { it.copy(dailyHotMessage = err ?: "已保存 DailyHotApi 地址") }
    }

    fun testDailyHotUrl() {
        val url = _hot.value.dailyHotInput.trim()
        if (url.isEmpty()) {
            _hot.update { it.copy(dailyHotMessage = "请先输入自建实例 HTTPS 地址") }
            return
        }
        _hot.update { it.copy(testingDailyHot = true, dailyHotMessage = "测试连接中…") }
        scope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) { hotRepository.testDailyHotApi(url) }
            _hot.update { it.copy(testingDailyHot = false, dailyHotMessage = if (ok) "✓ $msg" else "✗ $msg") }
        }
    }

    // -----------------------------------------------------------------
    // RSS 阅读
    // -----------------------------------------------------------------

    fun selectRssFilter(filter: String, fid: String = "") {
        _rss.update { it.copy(filter = filter, selectedFid = fid, showManage = false, notice = null, error = null) }
        reloadRssLocal()
    }

    fun toggleRssManage() {
        _rss.update { it.copy(showManage = !it.showManage, notice = null, error = null) }
        reloadRssLocal()
    }

    fun reloadRssLocal() {
        val st = _rss.value
        val feeds = rssRepository.listFeeds()
        val articles = rssRepository.listArticles(st.filter, st.selectedFid, limit = 60)
        val totalUnread = rssRepository.feedsSnapshot(includeFirstItems = false).totalUnread
        _rss.update { it.copy(feeds = feeds, articles = articles, totalUnread = totalUnread) }
    }

    fun refreshRssAll() {
        if (_rss.value.refreshing) return
        _rss.update { it.copy(refreshing = true, error = null, notice = null) }
        scope.launch {
            val results = withContext(Dispatchers.IO) { rssRepository.refreshAll(force = true) }
            val added = results.sumOf { it.added }
            val updated = results.sumOf { it.updated }
            val fails = results.count { !it.ok }
            reloadRssLocal()
            _rss.update {
                it.copy(
                    refreshing = false,
                    notice = "刷新完成：新增 $added 篇，更新 $updated 篇" + if (fails > 0) "，$fails 个源异常" else "",
                )
            }
        }
    }

    fun refreshSingleFeed(fid: String) {
        if (_rss.value.refreshing) return
        _rss.update { it.copy(refreshing = true, error = null, notice = null) }
        scope.launch {
            val res = withContext(Dispatchers.IO) { rssRepository.refreshFeed(fid, force = true) }
            reloadRssLocal()
            _rss.update {
                it.copy(
                    refreshing = false,
                    notice = if (res.ok) {
                        if (res.notModified && res.error.isNotEmpty()) res.error
                        else if (res.notModified) "无新内容（304 / 缓存未到期）"
                        else "已刷新：新增 ${res.added}，更新 ${res.updated}"
                    } else null,
                    error = if (!res.ok) res.error else null,
                )
            }
        }
    }

    fun pushRssFeeds() {
        if (_rss.value.pushing) return
        _rss.update { it.copy(pushing = true, notice = null) }
        scope.launch {
            val res = withContext(Dispatchers.IO) { feedHub.pushRssFeeds() }
            _rss.update {
                it.copy(
                    pushing = false,
                    notice = if (res.ok) "订阅目录已同步到手环（${res.byteLength} 字节）" else "同步失败：${res.error ?: "未知错误"}",
                )
            }
        }
    }

    fun onCustomFeedUrlChange(v: String) {
        _rss.update { it.copy(customUrlInput = v, error = null) }
    }

    fun onCustomFeedTitleChange(v: String) {
        _rss.update { it.copy(customTitleInput = v, error = null) }
    }

    fun addCustomFeed() {
        val st = _rss.value
        val (feed, err) = rssRepository.addCustomFeed(st.customUrlInput, st.customTitleInput)
        reloadRssLocal()
        _rss.update {
            it.copy(
                customUrlInput = if (err == null) "" else it.customUrlInput,
                customTitleInput = if (err == null) "" else it.customTitleInput,
                error = err,
                notice = if (err == null && feed != null) "已添加「${feed.title}」" else null,
            )
        }
    }

    fun addCatalogFeed(entry: RssCatalogEntry) {
        val (feed, err) = rssRepository.addCatalogFeed(entry)
        reloadRssLocal()
        _rss.update { it.copy(error = err, notice = if (err == null && feed != null) "已添加「${feed.title}」" else null) }
    }

    fun toggleFeedEnabled(fid: String, enabled: Boolean) {
        rssRepository.setFeedEnabled(fid, enabled)
        reloadRssLocal()
    }

    fun deleteFeed(fid: String) {
        rssRepository.removeFeed(fid)
        if (_rss.value.selectedFid == fid) {
            _rss.update { it.copy(filter = "unread", selectedFid = "") }
        }
        reloadRssLocal()
    }

    fun onRssHubInputChange(v: String) {
        _rss.update { it.copy(rssHubInput = v, error = null) }
    }

    fun saveRssHubUrl() {
        val err = rssRepository.saveRssHubBaseUrl(_rss.value.rssHubInput)
        _rss.update { it.copy(error = err, notice = if (err == null) "已保存 RSSHub 地址" else null) }
    }

    fun openArticle(article: RssArticle, fromOffset: Boolean = false) {
        _rss.update { it.copy(openArticle = article, resumeFromOffset = fromOffset) }
    }

    fun closeArticle() {
        _rss.update { it.copy(openArticle = null, resumeFromOffset = false) }
        reloadRssLocal()
    }

    fun markArticleRead(aid: String, read: Boolean) {
        val updated = rssRepository.markRead(aid, read)
        reloadRssLocal()
        if (_rss.value.openArticle?.aid == aid) {
            _rss.update { it.copy(openArticle = updated) }
        }
    }

    fun importOpmlText(xml: String) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { rssRepository.importOpml(xml) }
            reloadRssLocal()
            val tail = if (res.rejected.isNotEmpty()) "，拒绝 ${res.rejected.size} 项（非公网 HTTPS）" else ""
            _rss.update {
                it.copy(
                    notice = "OPML 导入：新增 ${res.imported}，跳过重复 ${res.skippedDuplicates}$tail",
                    error = res.rejected.take(3).joinToString("；").ifEmpty { null },
                )
            }
        }
    }

    fun exportOpmlText(): String = rssRepository.exportOpml()

    fun feedNameOf(fid: String): String =
        _rss.value.feeds.firstOrNull { it.id == fid }?.title ?: fid

    companion object {
        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                HotRssViewModel(
                    hotRepository = AppContainer.hotRepository,
                    rssRepository = AppContainer.rssRepository,
                    feedHub = AppContainer.feedHub,
                    client = AppContainer.client,
                )
            }
        }
    }
}
