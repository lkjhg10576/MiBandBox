package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 信息流消息中枢（`bandbox-feed`）。
 *
 * - 订阅 [CompanionClient.incoming]，只处理 `app == bandbox-feed`；
 * - `stock_req` / `fx_req` → 调仓库 → 回同 id 的 `stock_res` / `fx_res`；
 * - 每帧独立子协程处理：股指上游「腾讯→东财」慢请求不会阻塞随后到达的汇率请求
 *   （手环等待 `*_res` 的窗口只有 8 秒）；帧级异常只记日志，不终止订阅；
 * - 未知 `type` 静默（只记诊断日志），非法请求回 `ok=false / bad-request`；
 * - [pushStock] / [pushFx] 构造唯一 `id` 的 `*_push`，供手机「同步到手环」按钮使用。
 *
 * 进程级单例（随 client 生命周期存活，不依赖页面打开），由 [com.lkjhg.bandbox.core.di.AppContainer] 启动。
 */
class FeedHub(
    private val client: CompanionClient,
    private val stockRepository: StockRepository,
    private val fxRepository: FxRepository,
    private val logs: LogBus? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val hotRepository: HotRepository? = null,
    private val rssRepository: RssRepository? = null,
) {

    private var job: Job? = null
    // 限制并发处理的上行请求数，防对手帧到达快于上游响应时在 app 级 scope 无限堆协程与 HTTP
    private val framePermits = Semaphore(MAX_CONCURRENT_FRAMES)
    private val rssRefreshing = AtomicBoolean(false)

    /** 幂等启动；重复调用不会重复订阅。 */
    fun start() {
        if (job != null) return
        job = scope.launch {
            // 订阅异常不终止中枢：短暂退避后重新订阅（帧级异常在 [runFrame] 内消化）。
            while (isActive) {
                try {
                    coroutineScope {
                        client.incoming.collect { msg ->
                            if (msg.app == FeedProtocol.APP_ID) {
                                // 每帧独立子协程，但并发执行数由 Semaphore 封顶（默认 4）：
                                // tryAcquire 失败直接丢弃，绝不排队挂起协程堆积；慢股指仍不阻塞汇率。
                                if (framePermits.tryAcquire()) {
                                    launch {
                                        try {
                                            runFrame(msg)
                                        } finally {
                                            framePermits.release()
                                        }
                                    }
                                } else {
                                    log("并发请求已满，丢弃一帧上行请求")
                                }
                            }
                        }
                    }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("订阅异常：${e.javaClass.simpleName}，${SUBSCRIPTION_RETRY_MS}ms 后重试")
                    delay(SUBSCRIPTION_RETRY_MS)
                }
            }
        }
    }

    /** 单帧处理：异常只记日志，绝不让 collect / 兄弟请求一起失败。 */
    private suspend fun runFrame(msg: IncomingMessage) {
        try {
            handle(msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("处理 ${msg.type} 异常：${e.javaClass.simpleName}")
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** 处理一帧手环消息（已按 app 过滤；单测可直接调用）。 */
    suspend fun handle(msg: IncomingMessage) {
        if (msg.app != FeedProtocol.APP_ID) return
        val parsed = FeedProtocol.parse(msg.json)
        if (parsed is FeedProtocol.ParseResult.Failure) {
            log("丢弃非法帧：${parsed.reason}")
            return
        }
        val envelope = (parsed as FeedProtocol.ParseResult.Success).msg
        when (envelope.type) {
            FeedProtocol.TYPES.STOCK_REQ -> handleStockReq(msg.json)
            FeedProtocol.TYPES.FX_REQ -> handleFxReq(msg.json)
            FeedProtocol.TYPES.HOT_REQ -> handleHotReq(msg.json)
            FeedProtocol.TYPES.RSS_FEEDS_REQ -> handleRssFeedsReq(msg.json)
            FeedProtocol.TYPES.RSS_LIST_REQ -> handleRssListReq(msg.json)
            FeedProtocol.TYPES.RSS_BODY_REQ -> handleRssBodyReq(msg.json)
            FeedProtocol.TYPES.RSS_READ -> handleRssRead(msg.json)
            else -> log("未知 type，静默：${envelope.type}")
        }
    }

    private suspend fun handleStockReq(json: String) {
        val check = FeedProtocol.validateStockReq(json)
        if (!check.ok) {
            replyBadRequest(json, check.reason, stock = true)
            return
        }
        val id = check.id!!
        val group = check.group ?: FeedProtocol.DEFAULT_STOCK_GROUP
        val snapshot = try {
            stockRepository.get(group, force = check.force == 1)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("股指查询异常：${e.javaClass.simpleName}")
            StockSnapshot(
                ok = false,
                group = group,
                reason = FeedProtocol.REASONS.INTERNAL,
                msg = "手机端内部错误",
            )
        }
        val message = if (snapshot.ok) {
            FeedProtocol.stockResMessage(
                id = id,
                group = snapshot.group,
                src = snapshot.src,
                tz = snapshot.tz,
                quoteAt = snapshot.quoteAt,
                fetchedAt = snapshot.fetchedAt,
                cached = snapshot.cached,
                items = snapshot.items,
            )
        } else {
            FeedProtocol.stockResMessage(
                id = id,
                ok = false,
                group = snapshot.group,
                reason = snapshot.reason,
                msg = snapshot.msg,
                cached = false,
            )
        } ?: FeedProtocol.stockResMessage(
            id = id,
            ok = false,
            group = group,
            reason = FeedProtocol.REASONS.TOO_LARGE,
            msg = "数据过大",
            cached = false,
        )
        if (message == null) {
            log("股指应答构造失败（$id）")
            return
        }
        send(message, FeedProtocol.TYPES.STOCK_RES)
        log("股指应答 group=$group cached=${snapshot.cached} ok=${snapshot.ok}")
    }

    private suspend fun handleFxReq(json: String) {
        val check = FeedProtocol.validateFxReq(json)
        if (!check.ok) {
            replyBadRequest(json, check.reason, stock = false)
            return
        }
        val id = check.id!!
        // 契约 J.5：fx_req.base 是手环「期望」口径、fx_res.base 是手机「实际」口径。
        // 拉取按请求 base 取数（应答回同 base）；手机页与 pushFx 走用户配置的 base。
        val base = check.base ?: FeedProtocol.DEFAULT_FX_BASE
        val snapshot = try {
            fxRepository.get(base, force = check.force == 1)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("汇率查询异常：${e.javaClass.simpleName}")
            FxSnapshot(
                ok = false,
                base = base,
                reason = FeedProtocol.REASONS.INTERNAL,
                msg = "手机端内部错误",
            )
        }
        val message = if (snapshot.ok) {
            FeedProtocol.fxResMessage(
                id = id,
                base = snapshot.base,
                src = snapshot.src,
                date = snapshot.date,
                fetchedAt = snapshot.fetchedAt,
                cached = snapshot.cached,
                items = snapshot.items,
            )
        } else {
            FeedProtocol.fxResMessage(
                id = id,
                ok = false,
                base = snapshot.base,
                reason = snapshot.reason,
                msg = snapshot.msg,
                cached = false,
            )
        } ?: FeedProtocol.fxResMessage(
            id = id,
            ok = false,
            base = base,
            reason = FeedProtocol.REASONS.TOO_LARGE,
            msg = "数据过大",
            cached = false,
        )
        if (message == null) {
            log("汇率应答构造失败（$id）")
            return
        }
        send(message, FeedProtocol.TYPES.FX_RES)
        log("汇率应答 base=$base cached=${snapshot.cached} ok=${snapshot.ok}")
    }

    /**
     * 非法请求：只要 id 可用就回 `ok=false / bad-request`；id 缺失 / 帧级坏 JSON
     * 属协议「丢弃并记日志」，不构造错误帧。
     */
    private suspend fun replyBadRequest(json: String, reason: String?, stock: Boolean) {
        val parsed = FeedProtocol.parse(json)
        val id = (parsed as? FeedProtocol.ParseResult.Success)?.msg?.id
        if (id == null || !FeedProtocol.isValidId(id)) {
            log("非法请求（无有效 id），丢弃：${reason ?: "unknown"}")
            return
        }
        val frame = if (stock) {
            FeedProtocol.stockResMessage(
                id = id,
                ok = false,
                reason = FeedProtocol.REASONS.BAD_REQUEST,
                msg = "请求参数有误",
                cached = false,
            )
        } else {
            FeedProtocol.fxResMessage(
                id = id,
                ok = false,
                reason = FeedProtocol.REASONS.BAD_REQUEST,
                msg = "请求参数有误",
                cached = false,
            )
        }
        if (frame == null) {
            log("bad-request 应答构造失败")
            return
        }
        send(frame, if (stock) FeedProtocol.TYPES.STOCK_RES else FeedProtocol.TYPES.FX_RES)
        log("非法请求已回 bad-request（$reason）")
    }

    private suspend fun send(json: String, type: String) {
        val result: SendResult = try {
            client.send(FeedProtocol.APP_ID, json)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$type 发送异常：${e.javaClass.simpleName}")
            return
        }
        if (!result.ok) log("$type 发送失败：${result.error ?: "unknown"}")
    }

    /**
     * 手机「同步到手环」：股指推送。使用仓库缓存（`force=0`），不额外穿透限频。
     */
    suspend fun pushStock(group: String): FeedPushResult = pushStock(group, force = false)

    suspend fun pushStock(group: String, force: Boolean): FeedPushResult {
        val normalized = FeedProtocol.normalizeGroup(group)
            ?: return FeedPushResult(false, FeedProtocol.TYPES.STOCK_PUSH, error = "分组无效")
        val snapshot = try {
            stockRepository.get(normalized, force = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("股指推送查询异常：${e.javaClass.simpleName}")
            return FeedPushResult(false, FeedProtocol.TYPES.STOCK_PUSH, error = "手机端内部错误")
        }
        if (!snapshot.ok) {
            return FeedPushResult(
                false,
                FeedProtocol.TYPES.STOCK_PUSH,
                error = snapshot.msg ?: FeedProtocol.reasonText(snapshot.reason),
            )
        }
        val json = FeedProtocol.stockPushMessage(
            group = snapshot.group,
            src = snapshot.src,
            tz = snapshot.tz,
            quoteAt = snapshot.quoteAt,
            fetchedAt = snapshot.fetchedAt,
            cached = snapshot.cached,
            items = snapshot.items,
        ) ?: return FeedPushResult(false, FeedProtocol.TYPES.STOCK_PUSH, error = "数据过大或字段不完整")
        return sendPush(json, FeedProtocol.TYPES.STOCK_PUSH)
    }

    /** 手机「同步到手环」：汇率推送（使用当前配置的基准币与关注币种）。 */
    suspend fun pushFx(): FeedPushResult = pushFx(force = false)

    suspend fun pushFx(force: Boolean): FeedPushResult {
        val base = try {
            fxRepository.base()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("汇率配置读取异常：${e.javaClass.simpleName}")
            return FeedPushResult(false, FeedProtocol.TYPES.FX_PUSH, error = "手机端内部错误")
        }
        val snapshot = try {
            fxRepository.get(base, force = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("汇率推送查询异常：${e.javaClass.simpleName}")
            return FeedPushResult(false, FeedProtocol.TYPES.FX_PUSH, error = "手机端内部错误")
        }
        if (!snapshot.ok) {
            return FeedPushResult(
                false,
                FeedProtocol.TYPES.FX_PUSH,
                error = snapshot.msg ?: FeedProtocol.reasonText(snapshot.reason),
            )
        }
        val json = FeedProtocol.fxPushMessage(
            base = snapshot.base,
            src = snapshot.src,
            date = snapshot.date,
            fetchedAt = snapshot.fetchedAt,
            cached = snapshot.cached,
            items = snapshot.items,
        ) ?: return FeedPushResult(false, FeedProtocol.TYPES.FX_PUSH, error = "数据过大或字段不完整")
        return sendPush(json, FeedProtocol.TYPES.FX_PUSH)
    }

    private suspend fun handleHotReq(json: String) {
        val repo = hotRepository ?: run {
            log("hot_req 忽略：未挂载 HotRepository")
            return
        }
        val check = FeedProtocol.validateHotReq(json)
        if (!check.ok) {
            val id = (FeedProtocol.parse(json) as? FeedProtocol.ParseResult.Success)?.msg?.id
            if (id != null && FeedProtocol.isValidId(id)) {
                FeedProtocol.hotResMessage(
                    id = id, ok = false, reason = FeedProtocol.REASONS.BAD_REQUEST, msg = "请求参数有误",
                    platforms = repo.enabledPlatforms(),
                )?.let { send(it, FeedProtocol.TYPES.HOT_RES) }
            }
            return
        }
        val id = check.id!!
        val snapshot = try {
            repo.get(check.platform, force = check.force == 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("热搜查询异常：${e.javaClass.simpleName}")
            HotSnapshot(
                ok = false, platform = check.platform, name = check.platform,
                platforms = repo.enabledPlatforms(),
                reason = FeedProtocol.REASONS.INTERNAL, msg = "手机端内部错误",
            )
        }
        val frame = if (snapshot.ok) {
            FeedProtocol.hotResMessage(
                id = id,
                platform = snapshot.platform,
                name = snapshot.name,
                src = snapshot.src,
                fetchedAt = snapshot.fetchedAt,
                cached = snapshot.cached,
                platforms = snapshot.platforms,
                items = snapshot.wireItems(),
            )
        } else {
            FeedProtocol.hotResMessage(
                id = id, ok = false, platform = snapshot.platform,
                reason = snapshot.reason, msg = snapshot.msg,
                cached = false, platforms = snapshot.platforms,
            )
        }
        if (frame != null) send(frame, FeedProtocol.TYPES.HOT_RES)
        log("热搜应答 platform=${snapshot.platform} cached=${snapshot.cached} ok=${snapshot.ok}")
    }

    private suspend fun handleRssFeedsReq(json: String) {
        val repo = rssRepository ?: return
        val check = FeedProtocol.validateRssFeedsReq(json)
        if (!check.ok) {
            val id = (FeedProtocol.parse(json) as? FeedProtocol.ParseResult.Success)?.msg?.id
            if (id != null && FeedProtocol.isValidId(id)) {
                FeedProtocol.rssFeedsResMessage(
                    id = id, fetchedAt = "", cached = false, totalUnread = 0, feeds = emptyList(),
                    ok = false, reason = FeedProtocol.REASONS.BAD_REQUEST, msg = "请求参数有误",
                )?.let { send(it, FeedProtocol.TYPES.RSS_FEEDS_RES) }
            }
            return
        }
        val id = check.id!!
        // 先立即返回本地数据库结果，不阻塞手环等待全部源下载
        val snap = repo.feedsSnapshot(includeFirstItems = true)
        FeedProtocol.rssFeedsResMessage(
            id = id,
            fetchedAt = snap.fetchedAt,
            cached = snap.cached,
            totalUnread = snap.totalUnread,
            feeds = snap.feeds,
            items = snap.firstItems,
        )?.let { send(it, FeedProtocol.TYPES.RSS_FEEDS_RES) }
        log("RSS 目录应答 feeds=${snap.feeds.size} unread=${snap.totalUnread}")

        // 后台并发刷新到期源；若有新增或更新则补推一帧 rss_feeds_push
        val force = check.force == 1
        if (repo.hasStaleFeeds(force = force) && rssRefreshing.compareAndSet(false, true)) {
            scope.launch {
                try {
                    val results = repo.refreshAll(force = force)
                    if (results.any { it.added > 0 || it.updated > 0 }) {
                        pushRssFeeds()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("RSS 后台刷新异常：${e.javaClass.simpleName}")
                } finally {
                    rssRefreshing.set(false)
                }
            }
        }
    }

    private suspend fun handleRssListReq(json: String) {
        val repo = rssRepository ?: return
        val check = FeedProtocol.validateRssListReq(json)
        if (!check.ok) {
            val id = (FeedProtocol.parse(json) as? FeedProtocol.ParseResult.Success)?.msg?.id
            if (id != null && FeedProtocol.isValidId(id)) {
                FeedProtocol.rssListResMessage(
                    id = id, filter = "unread", ok = false,
                    reason = FeedProtocol.REASONS.BAD_REQUEST, msg = "请求参数有误",
                )?.let { send(it, FeedProtocol.TYPES.RSS_LIST_RES) }
            }
            return
        }
        val snap = repo.listSnapshot(check.filter, check.fid, check.page, check.pageSize)
        FeedProtocol.rssListResMessage(
            id = check.id!!,
            filter = snap.filter,
            fid = snap.fid,
            page = snap.page,
            pageCount = snap.pageCount,
            total = snap.total,
            fetchedAt = snap.fetchedAt,
            cached = snap.cached,
            items = snap.items,
        )?.let { send(it, FeedProtocol.TYPES.RSS_LIST_RES) }
    }

    private suspend fun handleRssBodyReq(json: String) {
        val repo = rssRepository ?: return
        val check = FeedProtocol.validateRssBodyReq(json)
        if (!check.ok) {
            val id = (FeedProtocol.parse(json) as? FeedProtocol.ParseResult.Success)?.msg?.id
            if (id != null && FeedProtocol.isValidId(id)) {
                FeedProtocol.rssBodyResMessage(
                    id = id, aid = "", ok = false,
                    reason = FeedProtocol.REASONS.BAD_REQUEST, msg = "请求参数有误",
                )?.let { send(it, FeedProtocol.TYPES.RSS_BODY_RES) }
            }
            return
        }
        repo.buildBodyRes(check)?.let { send(it, FeedProtocol.TYPES.RSS_BODY_RES) }
    }

    private suspend fun handleRssRead(json: String) {
        val repo = rssRepository ?: return
        val check = FeedProtocol.validateRssRead(json)
        if (!check.ok) {
            val id = (FeedProtocol.parse(json) as? FeedProtocol.ParseResult.Success)?.msg?.id
            if (id != null && FeedProtocol.isValidId(id)) {
                FeedProtocol.rssReadAckMessage(
                    id = id, ok = false, reason = FeedProtocol.REASONS.BAD_REQUEST, msg = "请求参数有误",
                )?.let { send(it, FeedProtocol.TYPES.RSS_READ_ACK) }
            }
            return
        }
        val updated = repo.applyWatchRead(check.aid, check.rev, check.offset, check.status)
        if (updated == null) {
            FeedProtocol.rssReadAckMessage(
                id = check.id!!, aid = check.aid, ok = false,
                reason = FeedProtocol.REASONS.NOT_FOUND, msg = "文章不存在",
            )?.let { send(it, FeedProtocol.TYPES.RSS_READ_ACK) }
            return
        }
        FeedProtocol.rssReadAckMessage(
            id = check.id!!,
            aid = updated.aid,
            rev = updated.rev,
            offset = updated.readOffset,
            status = check.status,
            ok = true,
        )?.let { send(it, FeedProtocol.TYPES.RSS_READ_ACK) }
    }

    /** 手机「同步到手环」：热搜榜单推送。 */
    suspend fun pushHot(platform: String? = null, force: Boolean = false): FeedPushResult {
        val repo = hotRepository
            ?: return FeedPushResult(false, FeedProtocol.TYPES.HOT_PUSH, error = "热搜模块未初始化")
        val snapshot = try {
            repo.get(platform, force = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return FeedPushResult(false, FeedProtocol.TYPES.HOT_PUSH, error = "手机端内部错误")
        }
        if (!snapshot.ok) {
            return FeedPushResult(
                false, FeedProtocol.TYPES.HOT_PUSH,
                error = snapshot.msg ?: FeedProtocol.reasonText(snapshot.reason),
            )
        }
        val json = FeedProtocol.hotPushMessage(
            platform = snapshot.platform,
            name = snapshot.name,
            src = snapshot.src,
            fetchedAt = snapshot.fetchedAt,
            cached = snapshot.cached,
            platforms = snapshot.platforms,
            items = snapshot.wireItems(),
        ) ?: return FeedPushResult(false, FeedProtocol.TYPES.HOT_PUSH, error = "数据过大或字段不完整")
        return sendPush(json, FeedProtocol.TYPES.HOT_PUSH)
    }

    /** 手机「同步到手环」：RSS 订阅目录及首屏摘要推送。 */
    suspend fun pushRssFeeds(): FeedPushResult {
        val repo = rssRepository
            ?: return FeedPushResult(false, FeedProtocol.TYPES.RSS_FEEDS_PUSH, error = "RSS 模块未初始化")
        val snap = try {
            repo.feedsSnapshot(includeFirstItems = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return FeedPushResult(false, FeedProtocol.TYPES.RSS_FEEDS_PUSH, error = "手机端内部错误")
        }
        val json = FeedProtocol.rssFeedsPushMessage(
            fetchedAt = snap.fetchedAt,
            cached = snap.cached,
            totalUnread = snap.totalUnread,
            feeds = snap.feeds,
            items = snap.firstItems,
        ) ?: return FeedPushResult(false, FeedProtocol.TYPES.RSS_FEEDS_PUSH, error = "数据过大或字段不完整")
        return sendPush(json, FeedProtocol.TYPES.RSS_FEEDS_PUSH)
    }

    private suspend fun sendPush(json: String, type: String): FeedPushResult {
        val result = try {
            client.send(FeedProtocol.APP_ID, json)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return FeedPushResult(false, type, byteLength = FeedProtocol.byteLength(json), error = e.message)
        }
        return if (result.ok) {
            FeedPushResult(true, type, byteLength = FeedProtocol.byteLength(json))
        } else {
            FeedPushResult(false, type, byteLength = FeedProtocol.byteLength(json), error = result.error)
        }
    }

    private fun log(text: String) {
        logs?.add(LogDirection.SYS, FeedProtocol.APP_ID, text)
    }

    /** 推送结果（界面显示成功 / 失败原因）。 */
    data class FeedPushResult(
        val ok: Boolean,
        val type: String,
        val byteLength: Int = 0,
        val error: String? = null,
    )

    private companion object {
        /** 订阅异常后的重试间隔（避免异常时忙转）。 */
        const val SUBSCRIPTION_RETRY_MS = 1_000L
        /** 同时处理的上行请求帧上限：超出直接丢弃，不排队挂起协程。 */
        const val MAX_CONCURRENT_FRAMES = 4
    }
}