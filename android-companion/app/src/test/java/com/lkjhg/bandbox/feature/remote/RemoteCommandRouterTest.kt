package com.lkjhg.bandbox.feature.remote

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [RemoteCommandRouter] 纯 JVM 单测：
 * - 完整 v1 兼容（成功 / 无障碍未开 / 息屏 / 失败 / 去重 / 节流 / 锁屏门控）
 * - A7 禁用键与需确认动作阻断（绝不回退默认滑动、绝不自动执行）
 * - 旧反转仅对默认五键生效
 * - v2 `hello -> caps`、`touch`（布局版本/旋转/越界/不二次旋转/多态回执）、`qlist -> qpage`（无包名与轨迹）
 * - `qexec`（过期配置/确认令牌单次消费）、录制互斥、锁屏策略
 * - H1 多步回放与 `stop` / 转屏 / 断连 / 目标切换 / 取消中止（零自动重试）
 */
class RemoteCommandRouterTest {

    private class MemoryStorage : RemoteKeyValueStorage {
        var json: String? = null
        override fun load(): String? = json
        override fun save(json: String) {
            this.json = json
        }
    }

    private class FakeClient : CompanionClient {
        val connectionFlow = MutableStateFlow(ConnectionState.CONNECTED)
        override val connection: StateFlow<ConnectionState> = connectionFlow
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()
        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(HeartbeatSnapshot())

        val sent = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return SendResult(ok = true)
        }

        suspend fun emit(app: String, json: String) {
            _incoming.emit(IncomingMessage(app, "", json, 1L))
        }

        override suspend fun probeLink(timeoutMillis: Long): Boolean = true
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = true
        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    private fun router(
        client: FakeClient,
        serviceAvailable: () -> Boolean = { true },
        screenOn: () -> Boolean = { true },
        throttleMs: Long = 150L,
        invertVertical: Boolean = false,
        invertHorizontal: Boolean = false,
        clock: () -> Long = { 0L },
        displaySnapshot: () -> GestureEngine.DisplaySnapshot = {
            GestureEngine.DisplaySnapshot(
                GestureEngine.DisplayInfo(100, 200, GestureEngine.Rotation.ROTATION_0),
                layoutVersion = 1,
            )
        },
        actionStore: RemoteActionStore? = null,
        systemExecutor: ((RemoteAction) -> SystemActionOutcome)? = null,
        availabilityResolver: ((RemoteAction, Boolean) -> ActionAvailability)? = null,
        macroLoader: ((String) -> GestureMacro?)? = null,
        recordingActive: () -> Boolean = { false },
        foregroundPkg: () -> String? = { null },
        ringtonePlaying: () -> Boolean = { false },
        stopRingtone: () -> Boolean = { false },
        delayFn: suspend (Long) -> Unit = { },
        dispatchStep: (suspend (GestureEngine.TimedGestureStep, AtomicBoolean) -> Boolean)? = null,
        dispatch: (GestureEngine.GesturePlan) -> Boolean = { true },
    ): RemoteCommandRouter {
        val adaptedStep: suspend (GestureEngine.TimedGestureStep, AtomicBoolean) -> Boolean =
            dispatchStep ?: { step, _ ->
                val s = step.strokes.first()
                val p0 = s.points.first()
                val p1 = s.points.last()
                dispatch(GestureEngine.GesturePlan(p0.x, p0.y, p1.x, p1.y, s.durationMs))
            }
        return RemoteCommandRouter(
            client = client,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            serviceAvailable = serviceAvailable,
            screenOn = screenOn,
            display = { displaySnapshot().display },
            displaySnapshot = displaySnapshot,
            dispatch = { plan -> dispatch(plan) },
            dispatchStep = adaptedStep,
            config = {
                GestureEngine.GestureConfig(
                    throttleMs = throttleMs,
                    invertVertical = invertVertical,
                    invertHorizontal = invertHorizontal,
                )
            },
            actionStore = actionStore,
            systemActionsExecutor = systemExecutor,
            availabilityResolver = availabilityResolver,
            macroLoader = macroLoader,
            recordingActiveProvider = recordingActive,
            foregroundPackageProvider = foregroundPkg,
            ringtonePlayingProvider = ringtonePlaying,
            stopRingtone = stopRingtone,
            delayFn = delayFn,
            clock = clock,
        )
    }

    private fun cmd(action: String, seq: Int, id: String): String {
        val json = RemoteProtocol.encodeCmd(action, seq, id, seq.toLong())
        assertNotNull("应编码成功：$action", json)
        return json!!
    }

    private fun acks(client: FakeClient): List<RemoteProtocol.AckMessage> = client.sent
        .filter { it.first == RemoteProtocol.APP_ID }
        .mapNotNull { RemoteProtocol.validateAck(it.second).ack }

    private fun ack2s(client: FakeClient): List<RemoteProtocol.Ack2Message> = client.sent
        .filter { it.first == RemoteProtocol.APP_ID }
        .mapNotNull { RemoteProtocol.validateAck2(it.second).value }

    private fun sampleMacro(
        id: String = "macro-1",
        pkg: String? = "com.example.gallery",
        rotation: Int = GestureEngine.Rotation.ROTATION_0,
    ): GestureMacro = GestureMacro(
        id = id,
        name = "相册演示",
        target = MacroTarget("t1", "相册", pkg, rotation, 1080, 2400, CaptureScope.IN_APP_PASS_THROUGH),
        steps = listOf(
            MacroStep("s1", 0L, listOf(MacroStroke(0, 0L, listOf(TouchPoint(0.5f, 0.5f, 0L)), 50L)), "点击照片"),
            MacroStep("s2", 400L, listOf(MacroStroke(0, 0L, listOf(TouchPoint(0.8f, 0.5f, 0L), TouchPoint(0.2f, 0.5f, 200L)), 200L)), "左滑"),
            MacroStep("s3", 100L, listOf(MacroStroke(0, 0L, listOf(TouchPoint(0.5f, 0.5f, 0L)), 50L)), "结束"),
        ),
        createdAtMs = 1L,
        updatedAtMs = 1L,
    )

    // ---- 原有 v1 回归 ----

    @Test
    fun `success dispatches gesture and acks ok`() = runBlocking {
        val client = FakeClient()
        var dispatched: GestureEngine.GesturePlan? = null
        val r = router(client) { dispatched = it; true }

        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-1"), 1L))

        assertNotNull(dispatched)
        assertEquals(50f, dispatched!!.startX, 0.01f)
        val result = acks(client)
        assertEquals(1, result.size)
        assertTrue(result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.OK, result[0].reason)
        assertEquals("rm-1", result[0].id)
    }

    @Test
    fun `a11y disabled acks a11y-disabled`() = runBlocking {
        val client = FakeClient()
        val r = router(client, serviceAvailable = { false })
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("down", 1, "rm-2"), 1L))
        val result = acks(client)
        assertEquals(1, result.size)
        assertFalse(result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.A11Y_DISABLED, result[0].reason)
    }

    @Test
    fun `screen off acks screen-off`() = runBlocking {
        val client = FakeClient()
        val r = router(client, screenOn = { false })
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("left", 1, "rm-3"), 1L))
        val result = acks(client)
        assertEquals(1, result.size)
        assertFalse(result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.SCREEN_OFF, result[0].reason)
    }

    @Test
    fun `dispatch failure acks gesture-failed`() = runBlocking {
        val client = FakeClient()
        val r = router(client) { false }
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("right", 1, "rm-4"), 1L))
        val result = acks(client)
        assertEquals(1, result.size)
        assertFalse(result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.GESTURE_FAILED, result[0].reason)
    }

    @Test
    fun `duplicate id is deduped`() = runBlocking {
        val client = FakeClient()
        val r = router(client)
        val json = cmd("up", 1, "rm-dup")
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", json, 1L))
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", json, 2L))
        assertEquals(1, acks(client).size)
    }

    @Test
    fun `same-axis gesture inside throttle window is dropped`() = runBlocking {
        val client = FakeClient()
        var now = 0L
        val r = router(client, clock = { now }, throttleMs = 150L)

        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-a"), 1L))
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 2, "rm-b"), 2L))
        assertEquals(1, acks(client).size)

        now = 200L
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 3, "rm-c"), 3L))
        assertEquals(2, acks(client).size)
    }

    @Test
    fun `other app and invalid cmd are ignored`() = runBlocking {
        val client = FakeClient()
        val r = router(client)
        r.handleIncoming(IncomingMessage("bandbox-otp", "cmd", cmd("up", 1, "rm-x"), 1L))
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", "{ not json", 2L))
        r.handleIncoming(
            IncomingMessage(
                RemoteProtocol.APP_ID,
                "cmd",
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-y","seq":3,"action":"bogus","ts":3}""",
                3L,
            ),
        )
        assertTrue(acks(client).isEmpty())
    }

    @Test
    fun `inject gate requires screen on and keyguard unlocked`() {
        assertTrue(RemoteCommandRouter.gateAllows(screenOn = true, keyguardLocked = false))
        assertFalse(RemoteCommandRouter.gateAllows(screenOn = true, keyguardLocked = true))
        assertFalse(RemoteCommandRouter.gateAllows(screenOn = false, keyguardLocked = false))
        assertFalse(RemoteCommandRouter.gateAllows(screenOn = false, keyguardLocked = true))
    }

    // ---- 新增 A7 / 二次确认 / 反转隔离 ----

    @Test
    fun `disabled key blocks swipe and reports disabled reason`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        store.disableKey(RemoteKey.UP)
        var dispatched = false
        val r = router(client, actionStore = store) { dispatched = true; true }

        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-dis"), 1L))

        assertFalse("禁用键不得执行滑动", dispatched)
        assertFalse(acks(client).single().ok)
        assertEquals(RemoteProtocol.REASONS.DISABLED, ack2s(client).single().reason)
    }

    @Test
    fun `confirm required action rejects unconfirmed v1 and executes once confirmed via qexec`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        store.bindKeyToAction(RemoteKey.TAP, "act_lock_screen")
        var executed = 0
        val r = router(
            client,
            actionStore = store,
            systemExecutor = { executed++; SystemActionOutcome.Completed("已锁屏") },
        )

        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("tap", 1, "rm-c1"), 1L))
        assertEquals(0, executed)
        assertEquals(RemoteProtocol.REASONS.CONFIRM_REQUIRED, ack2s(client).single().reason)

        val unconfirmedExec = RemoteProtocol.encodeQExec("act_lock_screen", seq = 1, id = "qe-1")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", unconfirmedExec, 2L))
        assertEquals(0, executed)
        val confirmAck = ack2s(client).last { it.id == "qe-1" }
        assertEquals(RemoteProtocol.REASONS.CONFIRM_REQUIRED, confirmAck.reason)
        assertTrue(confirmAck.token.isNotEmpty())

        val confirmedExec = RemoteProtocol.encodeQExec(
            "act_lock_screen",
            seq = 2,
            confirmed = true,
            token = confirmAck.token,
            id = "qe-2",
        )!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", confirmedExec, 3L))
        assertEquals(1, executed)
        assertEquals(RemoteProtocol.STATES.COMPLETED, ack2s(client).last { it.id == "qe-2" }.state)

        // 确认令牌单次消费，禁止重放。
        val replayExec = RemoteProtocol.encodeQExec(
            "act_lock_screen",
            seq = 3,
            confirmed = true,
            token = confirmAck.token,
            id = "qe-3",
        )!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", replayExec, 4L))
        assertEquals(1, executed)
        assertEquals(RemoteProtocol.REASONS.STALE_CONFIG, ack2s(client).last { it.id == "qe-3" }.reason)
    }

    @Test
    fun `legacy inversion applies only to default keys never to explicitly bound swipe`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        val customSwipe = store.createAction(
            kind = RemoteActionKind.SWIPE_PRESET,
            name = "上滑",
            shortName = "上滑",
            params = ActionParams(
                points = listOf(
                    GestureEngine.NormalizedPoint(0.5f, 0.8f),
                    GestureEngine.NormalizedPoint(0.5f, 0.2f),
                ),
            ),
        )
        store.bindKeyToAction(RemoteKey.LEFT, customSwipe.id)
        val plans = mutableListOf<GestureEngine.GesturePlan>()
        val r = router(
            client,
            actionStore = store,
            invertVertical = true,
            invertHorizontal = true,
        ) { p -> plans += p; true }

        // 默认 UP 键：受 invertVertical 影响，变为从上向下滑动。
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-def"), 1L))
        assertTrue(plans[0].endY > plans[0].startY)

        // 显式绑定的自定义滑动：绝不受旧反转影响，保持 y: 0.8 -> 0.2。
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("left", 2, "rm-cust"), 2L))
        assertTrue(plans[1].endY < plans[1].startY)
    }

    // ---- v2 协议 / 坐标 / 分页 / 锁屏 / 录制互斥 ----

    @Test
    fun `hello replies with live caps snapshot`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        val r = router(
            client,
            actionStore = store,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(1080, 2400, GestureEngine.Rotation.ROTATION_90),
                    layoutVersion = 4,
                )
            },
            recordingActive = { true },
        )
        val hello = RemoteProtocol.encodeHello(id = "h-1")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "hello", hello, 1L))

        val caps = RemoteProtocol.validateCaps(client.sent.single().second).value
        assertNotNull(caps)
        assertEquals(1080, caps!!.w)
        assertEquals(2400, caps.h)
        assertEquals(GestureEngine.Rotation.ROTATION_90, caps.rot)
        assertEquals(4, caps.lv)
        assertEquals(store.configVersion, caps.cv)
        assertTrue(caps.rec)
        assertEquals(store.allResolvedQuickCards().size, caps.quickCount)
    }

    @Test
    fun `touch validates layoutVersion bounds and does not double rotate`() = runBlocking {
        val client = FakeClient()
        val steps = mutableListOf<GestureEngine.TimedGestureStep>()
        val r = router(
            client,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(2400, 1080, GestureEngine.Rotation.ROTATION_90),
                    layoutVersion = 3,
                )
            },
            dispatchStep = { step, _ -> steps += step; true },
        )

        // 过期 layoutVersion -> stale-layout
        val stale = RemoteProtocol.encodeTouch(
            RemoteProtocol.TouchParams(RemoteProtocol.TOUCH_OPS.TAP, lv = 2, x = 0.5, y = 0.5),
            seq = 1,
            id = "t-stale",
        )!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "touch", stale, 1L))
        assertEquals(RemoteProtocol.REASONS.STALE_LAYOUT, ack2s(client).last { it.id == "t-stale" }.reason)
        assertTrue(steps.isEmpty())

        // 越界 -> out-of-bounds（不夹紧）
        val oob = """{"app":"bandbox-remote","v":2,"type":"touch","id":"t-oob","seq":2,"op":"tap","lv":3,"x":1.2,"y":0.5,"ts":1}"""
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "touch", oob, 2L))
        assertEquals(RemoteProtocol.REASONS.OUT_OF_BOUNDS, ack2s(client).last { it.id == "t-oob" }.reason)
        assertTrue(steps.isEmpty())

        // 合法横屏触控：不得按 rot 二次旋转。
        val ok = RemoteProtocol.encodeTouch(
            RemoteProtocol.TouchParams(
                RemoteProtocol.TOUCH_OPS.TAP,
                lv = 3,
                rot = GestureEngine.Rotation.ROTATION_90,
                x = 0.25,
                y = 0.75,
            ),
            seq = 3,
            id = "t-ok",
        )!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "touch", ok, 3L))
        assertEquals(1, steps.size)
        val pt = steps[0].strokes[0].points[0]
        assertEquals(600f, pt.x, 1f)
        assertEquals(809f, pt.y, 1f)
        val states = ack2s(client).filter { it.id == "t-ok" }.map { it.state }
        assertEquals(listOf("received", "running", "completed"), states)
    }

    @Test
    fun `qlist paginates by 5 and excludes package names and trajectories`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        store.createAction(
            kind = RemoteActionKind.LAUNCH_APP,
            name = "微信",
            shortName = "微信",
            group = QuickGroup.APPS,
            params = ActionParams(packageName = "com.tencent.mm", appLabel = "微信"),
        )
        store.createAction(
            kind = RemoteActionKind.MACRO_REF,
            name = "连招",
            shortName = "连招",
            group = QuickGroup.APPS,
            params = ActionParams(macroId = "m1", macroName = "连招"),
        )
        val r = router(client, actionStore = store)

        val qlist = RemoteProtocol.encodeQList(group = RemoteProtocol.QUICK_GROUPS.ALL, page = 1, size = 5, id = "q-1")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qlist", qlist, 1L))
        val raw = client.sent.single().second
        val page = RemoteProtocol.validateQPage(raw).value
        assertNotNull(page)
        assertEquals(5, page!!.items.size)
        assertTrue(page.pages >= 2)
        assertFalse("qpage 不得包含包名字段", raw.contains("packageName"))
        assertFalse("qpage 不得包含包名值", raw.contains("com.tencent.mm"))
        assertFalse("qpage 不得包含轨迹字段", raw.contains("points") || raw.contains("steps"))
    }

    @Test
    fun `qlist preserves specific permission-missing and api-unsupported statuses`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        val r = router(
            client,
            actionStore = store,
            availabilityResolver = { act, _ ->
                when (act.kind) {
                    RemoteActionKind.VIBRATE -> ActionAvailability(false, "unavailable", "permission-missing")
                    RemoteActionKind.SCREENSHOT -> ActionAvailability(false, "unavailable", "api-unsupported")
                    else -> ActionAvailability(true, "ready")
                }
            },
        )
        val qlist = RemoteProtocol.encodeQList(group = RemoteProtocol.QUICK_GROUPS.TOOLS, page = 1, size = 5, id = "q-stat")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qlist", qlist, 1L))
        val page = RemoteProtocol.validateQPage(client.sent.single().second).value!!
        assertEquals(RemoteProtocol.QUICK_STATUS.API_UNSUPPORTED, page.items.first { it.id == "act_screenshot" }.status)
        assertEquals(RemoteProtocol.QUICK_STATUS.PERMISSION_MISSING, page.items.first { it.id == "act_vibrate" }.status)
    }

    @Test
    fun `recording active rejects all commands without queueing`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        var dispatches = 0
        val r = router(client, actionStore = store, recordingActive = { true }) { dispatches++; true }

        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "r1"), 1L))
        r.handleIncoming(
            IncomingMessage(
                RemoteProtocol.APP_ID,
                "touch",
                RemoteProtocol.encodeTouch(
                    RemoteProtocol.TouchParams(RemoteProtocol.TOUCH_OPS.TAP, lv = 1, x = 0.5, y = 0.5),
                    seq = 1,
                    id = "r2",
                )!!,
                2L,
            ),
        )
        r.handleIncoming(
            IncomingMessage(
                RemoteProtocol.APP_ID,
                "qexec",
                RemoteProtocol.encodeQExec("act_torch", seq = 1, id = "r3")!!,
                3L,
            ),
        )

        assertEquals(0, dispatches)
        assertEquals(RemoteProtocol.REASONS.RECORDING_ACTIVE, ack2s(client).last { it.id == "r1" }.reason)
        assertEquals(RemoteProtocol.REASONS.RECORDING_ACTIVE, ack2s(client).last { it.id == "r2" }.reason)
        assertEquals(RemoteProtocol.REASONS.RECORDING_ACTIVE, ack2s(client).last { it.id == "r3" }.reason)
    }

    @Test
    fun `lock screen policy allows only media and ringtone when enabled`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        var executedKinds = mutableListOf<RemoteActionKind>()
        val r = router(
            client,
            screenOn = { false },
            actionStore = store,
            systemExecutor = { act ->
                executedKinds += act.kind
                if (act.kind.isMediaControl) SystemActionOutcome.Sent("sent")
                else SystemActionOutcome.Completed("ok")
            },
        )

        // 默认关闭：媒体键也被拦截。
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", RemoteProtocol.encodeQExec("act_media_toggle", 1, id = "l1")!!, 1L))
        assertEquals(RemoteProtocol.REASONS.SCREEN_OFF, ack2s(client).last { it.id == "l1" }.reason)
        assertTrue(executedKinds.isEmpty())

        // 开启开关：允许媒体键与找手机提示音，但触屏/应用启动/锁屏依然严禁穿越锁屏。
        store.setAllowMediaAndRingOnLockScreen(true)
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", RemoteProtocol.encodeQExec("act_media_toggle", 2, id = "l2")!!, 2L))
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", RemoteProtocol.encodeQExec("act_ringtone", 3, id = "l3")!!, 3L))
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", RemoteProtocol.encodeQExec("act_camera", 4, id = "l4")!!, 4L))
        r.handleIncoming(
            IncomingMessage(
                RemoteProtocol.APP_ID,
                "touch",
                RemoteProtocol.encodeTouch(
                    RemoteProtocol.TouchParams(RemoteProtocol.TOUCH_OPS.TAP, lv = 1, x = 0.5, y = 0.5),
                    seq = 1,
                    id = "l5",
                )!!,
                5L,
            ),
        )

        assertEquals(listOf(RemoteActionKind.MEDIA_PLAY_PAUSE, RemoteActionKind.RINGTONE_TOGGLE), executedKinds)
        assertEquals(RemoteProtocol.STATES.SENT, ack2s(client).last { it.id == "l2" }.state)
        assertEquals(RemoteProtocol.STATES.COMPLETED, ack2s(client).last { it.id == "l3" }.state)
        assertEquals(RemoteProtocol.REASONS.SCREEN_OFF, ack2s(client).last { it.id == "l4" }.reason)
        assertEquals(RemoteProtocol.REASONS.SCREEN_OFF, ack2s(client).last { it.id == "l5" }.reason)
    }

    @Test
    fun `macro stops immediately on stop command and never retries failed step`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        val macroAction = store.createAction(
            kind = RemoteActionKind.MACRO_REF,
            name = "相册演示",
            confirmRequired = false,
            params = ActionParams(macroId = "macro-1", macroName = "相册演示"),
        )
        val waitEntered = CompletableDeferred<Unit>()
        val releaseWait = CompletableDeferred<Unit>()
        var stepCalls = 0
        var ringStopped = false

        val r = router(
            client,
            actionStore = store,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(1080, 2400, GestureEngine.Rotation.ROTATION_0),
                    layoutVersion = 1,
                )
            },
            macroLoader = { sampleMacro() },
            foregroundPkg = { "com.example.gallery" },
            stopRingtone = { ringStopped = true; true },
            delayFn = {
                waitEntered.complete(Unit)
                releaseWait.await()
            },
            dispatchStep = { _, _ -> stepCalls++; true },
        )

        val execJob = launch {
            val qexec = RemoteProtocol.encodeQExec(macroAction.id, seq = 1, runId = "run-abc", id = "m1")!!
            r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", qexec, 1L))
        }
        waitEntered.await()
        assertEquals(1, stepCalls)
        assertEquals("run-abc", r.activeRunId.value)

        val stopMsg = RemoteProtocol.encodeStop(RemoteProtocol.STOP_TARGETS.ALL, runId = "run-abc", id = "st-1")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "stop", stopMsg, 2L))
        execJob.join()

        assertTrue(ringStopped)
        assertEquals(1, stepCalls)
        assertEquals("", r.activeRunId.value)
        assertEquals(RemoteProtocol.STATES.CANCELLED, ack2s(client).last { it.id == "m1" }.state)
        assertEquals("run-abc", ack2s(client).last { it.id == "m1" }.runId)

        // 步骤失败立即终止，严禁自动重试。
        var failCalls = 0
        val rFail = router(
            client,
            actionStore = store,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(1080, 2400, GestureEngine.Rotation.ROTATION_0),
                    layoutVersion = 1,
                )
            },
            macroLoader = { sampleMacro() },
            foregroundPkg = { "com.example.gallery" },
            dispatchStep = { _, _ -> failCalls++; false },
        )
        val qexecFail = RemoteProtocol.encodeQExec(macroAction.id, seq = 2, runId = "run-fail", id = "m2")!!
        rFail.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", qexecFail, 3L))
        assertEquals("失败步骤不得自动重试", 1, failCalls)
        assertEquals(RemoteProtocol.REASONS.GESTURE_FAILED, ack2s(client).last { it.id == "m2" }.reason)
    }

    @Test
    fun `macro aborts on target switch and rotation change`() = runBlocking {
        val client = FakeClient()
        val store = RemoteActionStore(MemoryStorage()) { 1L }
        val macroAction = store.createAction(
            kind = RemoteActionKind.MACRO_REF,
            name = "相册演示",
            confirmRequired = false,
            params = ActionParams(macroId = "macro-1", macroName = "相册演示"),
        )
        var fg = "com.example.gallery"
        var steps = 0
        val r = router(
            client,
            actionStore = store,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(1080, 2400, GestureEngine.Rotation.ROTATION_0),
                    layoutVersion = 1,
                )
            },
            macroLoader = { sampleMacro() },
            foregroundPkg = { fg },
            delayFn = { fg = "com.other.app" },
            dispatchStep = { _, _ -> steps++; true },
        )
        val qexec = RemoteProtocol.encodeQExec(macroAction.id, seq = 1, id = "msw")!!
        r.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", qexec, 1L))
        assertEquals(1, steps)
        assertEquals(RemoteProtocol.STATES.CANCELLED, ack2s(client).last { it.id == "msw" }.state)

        // 转屏后 layoutVersion 变化立即中止。
        var lv = 1
        var rotSteps = 0
        val rRot = router(
            client,
            actionStore = store,
            displaySnapshot = {
                GestureEngine.DisplaySnapshot(
                    GestureEngine.DisplayInfo(1080, 2400, GestureEngine.Rotation.ROTATION_0),
                    layoutVersion = lv,
                )
            },
            macroLoader = { sampleMacro() },
            foregroundPkg = { "com.example.gallery" },
            delayFn = { lv = 2 },
            dispatchStep = { _, _ -> rotSteps++; true },
        )
        val qexecRot = RemoteProtocol.encodeQExec(macroAction.id, seq = 2, id = "mrot")!!
        rRot.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "qexec", qexecRot, 2L))
        assertEquals(1, rotSteps)
        assertEquals(RemoteProtocol.REASONS.STALE_LAYOUT, ack2s(client).last { it.id == "mrot" }.reason)
    }
}
