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
        val dailyHotIsError: Boolean = false,
        val testingDailyHot: Boolean = false,
        val showManager: Boolean = false,
        val toast: FeedToastEvent? = null,
    )

    data class FeedRefreshFeedback(
        val loading: Boolean = false,
        val ok: Boolean? = null,
        val message: String = "",
        val isCooldown: Boolean = false,
    )

    data class OpmlImportReport(
        val imported: Int,
        val skippedDuplicates: Int,
        val rejected: List<String>,
    )

    data class RssUiState(
        val filter: String = "unread",
        val selectedFid: String = "",
        val feeds: List<RssFeed> = emptyList(),
        val articles: List<RssArticle> = emptyList(),
        val unreadByFeed: Map<String, Int> = emptyMap(),
        val totalUnread: Int = 0,
        val localLoading: Boolean = false,
        val refreshing: Boolean = false,
        val refreshingFeedId: String? = null,
        val feedFeedback: Map<String, FeedRefreshFeedback> = emptyMap(),
        val pushing: Boolean = false,
        val notice: String? = null,
        val error: String? = null,
        val customUrlInput: String = "",
        val customTitleInput: String = "",
        val customUrlError: String? = null,
        val customAddSuccess: String? = null,
        val rssHubInput: String = "",
        val rssHubMessage: String? = null,
        val rssHubIsError: Boolean = false,
        val lastOpmlReport: OpmlImportReport? = null,
        val opmlExportMessage: String? = null,
        val opmlError: String? = null,
        val showManage: Boolean = false,
        val openArticle: RssArticle? = null,
        val resumeFromOffset: Boolean = false,
        val toast: FeedToastEvent? = null,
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
            localLoading = true,
            rssHubInput = rssRepository.rssHubBaseUrl(),
        ),
    )
    val rss: StateFlow<RssUiState> = _rss.asStateFlow()

    val connection: StateFlow<ConnectionState> = client.connection

    private var hotRequestSeq = 0
    private var rssLocalSeq = 0
    private var toastSeq = 0L

    private fun nextToast(message: String, isError: Boolean = false): FeedToastEvent =
        FeedToastEvent(id = ++toastSeq, message = message, isError = isError)

    fun consumeHotToast(id: Long) {
        _hot.update { if (it.toast?.id == id) it.copy(toast = null) else it }
    }

    fun consumeRssToast(id: Long) {
        _rss.update { if (it.toast?.id == id) it.copy(toast = null) else it }
    }

    fun showRssToast(message: String, isError: Boolean = false) {
        _rss.update { it.copy(toast = nextToast(message, isError)) }
    }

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

    fun saveHotEnabledOrder(orderedEnabledIds: List<String>) {
        hotRepository.setPlatformOrder(orderedEnabledIds)
        _hot.update {
            it.copy(
                statuses = hotRepository.platformStatuses(),
                toast = nextToast("已保存平台排序"),
            )
        }
    }

    fun resetHotPlatform(id: String) {
        hotRepository.resetPlatformState(id)
        _hot.update {
            it.copy(
                statuses = hotRepository.platformStatuses(),
                notice = "已解除暂停/停用状态",
                toast = nextToast("已重置并尝试刷新"),
            )
        }
        if (_hot.value.selectedPlatform == id) loadHot(force = true)
    }

    fun onDailyHotInputChange(value: String) {
        _hot.update { it.copy(dailyHotInput = value, dailyHotMessage = null, dailyHotIsError = false) }
    }

    fun saveDailyHotUrl() {
        val err = hotRepository.saveDailyHotApiUrl(_hot.value.dailyHotInput)
        _hot.update {
            it.copy(
                dailyHotMessage = err ?: "已保存备用数据源地址",
                dailyHotIsError = err != null,
                toast = nextToast(err ?: "已保存备用数据源", isError = err != null),
            )
        }
    }

    fun clearDailyHotUrl() {
        hotRepository.saveDailyHotApiUrl("")
        _hot.update {
            it.copy(
                dailyHotInput = "",
                dailyHotMessage = "已清空备用数据源地址",
                dailyHotIsError = false,
                toast = nextToast("已清空备用数据源"),
            )
        }
    }

    fun testDailyHotUrl() {
        val url = _hot.value.dailyHotInput.trim()
        if (url.isEmpty()) {
            _hot.update {
                it.copy(
                    dailyHotMessage = "请先输入自建实例 HTTPS 地址",
                    dailyHotIsError = true,
                )
            }
            return
        }
        _hot.update { it.copy(testingDailyHot = true, dailyHotMessage = "测试连接中…", dailyHotIsError = false) }
        scope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) { hotRepository.testDailyHotApi(url) }
            _hot.update {
                it.copy(
                    testingDailyHot = false,
                    dailyHotMessage = if (ok) "连接成功：$msg" else "连接失败：$msg",
                    dailyHotIsError = !ok,
                )
            }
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
        val filter = _rss.value.filter
        val fid = _rss.value.selectedFid
        val seq = ++rssLocalSeq
        _rss.update { it.copy(localLoading = true) }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val feeds = rssRepository.listFeeds()
                val unreadByFeed = rssRepository.unreadCountsByFeed(feeds)
                val articles = rssRepository.listArticles(filter, fid, limit = 100)
                val totalUnread = rssRepository.countTotalUnread()
                LocalRssSnapshot(feeds, unreadByFeed, articles, totalUnread)
            }
            if (seq != rssLocalSeq) return@launch
            _rss.update {
                it.copy(
                    feeds = loaded.feeds,
                    unreadByFeed = loaded.unreadByFeed,
                    articles = loaded.articles,
                    totalUnread = loaded.totalUnread,
                    localLoading = false,
                )
            }
        }
    }

    private data class LocalRssSnapshot(
        val feeds: List<RssFeed>,
        val unreadByFeed: Map<String, Int>,
        val articles: List<RssArticle>,
        val totalUnread: Int,
    )

    fun refreshRssAll() {
        if (_rss.value.refreshing) return
        _rss.update { it.copy(refreshing = true, error = null, notice = null) }
        scope.launch {
            val results = withContext(Dispatchers.IO) { rssRepository.refreshAll(force = true) }
            val added = results.sumOf { it.added }
            val updated = results.sumOf { it.updated }
            val fails = results.count { !it.ok }
            reloadRssLocal()
            val summary = "刷新完成：新增 $added 篇，更新 $updated 篇" + if (fails > 0) "，$fails 个源异常" else ""
            _rss.update {
                it.copy(
                    refreshing = false,
                    notice = summary,
                    toast = nextToast(summary, isError = fails > 0 && added == 0 && updated == 0),
                )
            }
        }
    }

    fun refreshSingleFeed(fid: String, isInitial: Boolean = false) {
        if (_rss.value.refreshingFeedId == fid) return
        _rss.update { st ->
            st.copy(
                refreshing = true,
                refreshingFeedId = fid,
                error = null,
                notice = null,
                feedFeedback = st.feedFeedback + (fid to FeedRefreshFeedback(loading = true, message = "刷新中…")),
            )
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    rssRepository.refreshFeed(fid, force = !isInitial)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RssRefreshResult(fid, ok = false, error = e.message ?: "刷新失败")
                }
            }
            reloadRssLocal()
            val isCooldown = res.ok && res.notModified && res.error.isNotEmpty()
            val msg = when {
                !res.ok -> if (isInitial) "已添加订阅，首次刷新失败：${res.error}" else res.error.ifEmpty { "刷新失败" }
                isCooldown -> res.error
                res.notModified -> "无新内容（304 / 缓存未到期）"
                else -> "已刷新：新增 ${res.added}，更新 ${res.updated}"
            }
            _rss.update { st ->
                st.copy(
                    refreshing = false,
                    refreshingFeedId = if (st.refreshingFeedId == fid) null else st.refreshingFeedId,
                    feedFeedback = st.feedFeedback + (
                        fid to FeedRefreshFeedback(
                            loading = false,
                            ok = res.ok,
                            message = msg,
                            isCooldown = isCooldown,
                        )
                        ),
                    notice = if (res.ok) msg else null,
                    error = if (!res.ok) msg else null,
                    toast = nextToast(msg, isError = !res.ok),
                )
            }
        }
    }

    fun pushRssFeeds() {
        if (_rss.value.pushing) return
        _rss.update { it.copy(pushing = true, notice = null) }
        scope.launch {
            val res = withContext(Dispatchers.IO) { feedHub.pushRssFeeds() }
            val msg = if (res.ok) "订阅目录已同步到手环（${res.byteLength} 字节）" else "同步失败：${res.error ?: "未知错误"}"
            _rss.update {
                it.copy(
                    pushing = false,
                    notice = msg,
                    toast = nextToast(msg, isError = !res.ok),
                )
            }
        }
    }

    fun onCustomFeedUrlChange(v: String) {
        _rss.update { it.copy(customUrlInput = v, customUrlError = null, customAddSuccess = null, error = null) }
    }

    fun onCustomFeedTitleChange(v: String) {
        _rss.update { it.copy(customTitleInput = v, customAddSuccess = null, error = null) }
    }

    fun clearCustomFeedFeedback() {
        _rss.update { it.copy(customUrlError = null, customAddSuccess = null) }
    }

    fun addCustomFeed() {
        val st = _rss.value
        val trimmedUrl = st.customUrlInput.trim()
        val trimmedTitle = st.customTitleInput.trim()
        val (feed, err) = rssRepository.addCustomFeed(trimmedUrl, trimmedTitle)
        reloadRssLocal()
        if (err != null) {
            _rss.update {
                it.copy(
                    customUrlError = err,
                    customAddSuccess = null,
                    error = err,
                    toast = nextToast(err, isError = true),
                )
            }
            return
        }
        val title = feed?.title ?: trimmedUrl
        _rss.update {
            it.copy(
                customUrlInput = "",
                customTitleInput = "",
                customUrlError = null,
                customAddSuccess = "已添加「$title」，正在首次抓取…",
                error = null,
                notice = "已添加「$title」",
                toast = nextToast("已添加「$title」"),
            )
        }
        if (feed != null) {
            refreshSingleFeed(feed.id, isInitial = true)
        }
    }

    fun addCatalogFeed(entry: RssCatalogEntry) {
        val (feed, err) = rssRepository.addCatalogFeed(entry)
        reloadRssLocal()
        if (err != null) {
            _rss.update { it.copy(error = err, toast = nextToast(err, isError = true)) }
            return
        }
        val title = feed?.title ?: entry.title
        _rss.update {
            it.copy(
                error = null,
                notice = "已添加「$title」",
                toast = nextToast("已添加「$title」"),
            )
        }
        if (feed != null) {
            refreshSingleFeed(feed.id, isInitial = true)
        }
    }

    fun toggleFeedEnabled(fid: String, enabled: Boolean) {
        rssRepository.setFeedEnabled(fid, enabled)
        val shouldResetFilter = !enabled && _rss.value.filter == "feed" && _rss.value.selectedFid == fid
        val name = feedNameOf(fid)
        if (shouldResetFilter) {
            _rss.update {
                it.copy(
                    filter = "unread",
                    selectedFid = "",
                    toast = nextToast("已停用「$name」"),
                )
            }
        } else {
            _rss.update {
                it.copy(toast = nextToast(if (enabled) "已启用「$name」" else "已停用「$name」"))
            }
        }
        reloadRssLocal()
    }

    fun deleteFeed(fid: String) {
        val name = feedNameOf(fid)
        rssRepository.removeFeed(fid)
        _rss.update { st ->
            st.copy(
                filter = if (st.selectedFid == fid) "unread" else st.filter,
                selectedFid = if (st.selectedFid == fid) "" else st.selectedFid,
                feedFeedback = st.feedFeedback - fid,
                toast = nextToast("已删除「$name」"),
            )
        }
        reloadRssLocal()
    }

    fun onRssHubInputChange(v: String) {
        _rss.update { it.copy(rssHubInput = v, rssHubMessage = null, rssHubIsError = false, error = null) }
    }

    fun saveRssHubUrl(): Boolean {
        val err = rssRepository.saveRssHubBaseUrl(_rss.value.rssHubInput)
        val msg = err ?: if (_rss.value.rssHubInput.trim().isEmpty()) "已清空 RSSHub 地址" else "已保存 RSSHub 地址"
        _rss.update {
            it.copy(
                rssHubMessage = msg,
                rssHubIsError = err != null,
                error = err,
                notice = if (err == null) msg else null,
                toast = nextToast(msg, isError = err != null),
            )
        }
        return err == null
    }

    fun openArticle(article: RssArticle, fromOffset: Boolean = false) {
        _rss.update { it.copy(openArticle = article, resumeFromOffset = fromOffset) }
    }

    fun setResumeFromOffset(resume: Boolean) {
        _rss.update { it.copy(resumeFromOffset = resume) }
    }

    fun closeArticle() {
        _rss.update { it.copy(openArticle = null, resumeFromOffset = false) }
        reloadRssLocal()
    }

    fun markArticleRead(aid: String, read: Boolean) {
        scope.launch {
            val updated = withContext(Dispatchers.IO) { rssRepository.markRead(aid, read) }
            reloadRssLocal()
            _rss.update {
                it.copy(
                    openArticle = if (it.openArticle?.aid == aid) updated else it.openArticle,
                    toast = nextToast(if (read) "已标为已读" else "已标为未读"),
                )
            }
        }
    }

    fun importOpmlText(xml: String) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { rssRepository.importOpml(xml) }
            reloadRssLocal()
            val tail = if (res.rejected.isNotEmpty()) "，无效 ${res.rejected.size} 项" else ""
            val summary = "导入完成：新增 ${res.imported}，重复 ${res.skippedDuplicates}$tail"
            _rss.update {
                it.copy(
                    lastOpmlReport = OpmlImportReport(
                        imported = res.imported,
                        skippedDuplicates = res.skippedDuplicates,
                        rejected = res.rejected,
                    ),
                    opmlError = null,
                    notice = summary,
                    error = res.rejected.take(3).joinToString("；").ifEmpty { null },
                    toast = nextToast(summary),
                )
            }
        }
    }

    fun reportOpmlError(message: String) {
        _rss.update { it.copy(opmlError = message, toast = nextToast(message, isError = true)) }
    }

    fun reportOpmlExportSuccess(count: Int) {
        val msg = "已导出 $count 个订阅源"
        _rss.update { it.copy(opmlExportMessage = msg, opmlError = null, toast = nextToast(msg)) }
    }

    suspend fun exportOpmlSuspend(): String = withContext(Dispatchers.IO) { rssRepository.exportOpml() }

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
