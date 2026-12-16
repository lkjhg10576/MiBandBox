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
) {

    private var job: Job? = null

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
                                // 每帧独立子协程：股指上游「腾讯→东财」顺序降级可能耗时
                                // 十几秒，不能阻塞随后到达的汇率请求（手环 8 秒应答窗口）。
                                launch { runFrame(msg) }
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
    }
}