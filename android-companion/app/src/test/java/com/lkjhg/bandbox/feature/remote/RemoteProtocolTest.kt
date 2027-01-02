package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机遥控协议（v1 + v2）单测，向量与 `tools/test-remote-protocol.mjs` 对齐。
 * 纯 JVM，不触碰 android.*。
 */
class RemoteProtocolTest {

    private fun cmd(action: String, seq: Int, id: String = "rm-test-$seq", ts: Long = 1000L): String {
        val json = RemoteProtocol.encodeCmd(action, seq, id, ts)
        assertTrue("应编码成功：$action/$seq", json != null)
        return json!!
    }

    @Test
    fun `encodeCmd roundtrip keeps all fields`() {
        val msg = RemoteProtocol.validateCmd(cmd("up", 1, "rm-test-1", 1000L))
        assertTrue(msg.ok)
        assertEquals("rm-test-1", msg.cmd!!.id)
        assertEquals(1, msg.cmd!!.seq)
        assertEquals("up", msg.cmd!!.action)
        assertEquals(1000L, msg.cmd!!.ts)
    }

    @Test
    fun `all five actions are valid and roundtrip`() {
        for (action in RemoteProtocol.ACTION_LIST) {
            assertTrue(RemoteProtocol.isValidAction(action))
            assertEquals(action, RemoteProtocol.validateCmd(cmd(action, 2)).cmd!!.action)
        }
    }

    @Test
    fun `wire field order is fixed for cmd and ack`() {
        assertEquals(
            """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-test-1","seq":1,"action":"up","ts":1000}""",
            RemoteProtocol.encodeCmd("up", 1, "rm-test-1", 1000L),
        )
        assertEquals(
            """{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-test-1","ok":true,"reason":""}""",
            RemoteProtocol.encodeAck("rm-test-1", true, ""),
        )
    }

    @Test
    fun `nextSeq increments and clamps illegal values to 1`() {
        assertEquals(1, RemoteProtocol.nextSeq(null))
        assertEquals(1, RemoteProtocol.nextSeq(0))
        assertEquals(2, RemoteProtocol.nextSeq(1))
        assertEquals(100, RemoteProtocol.nextSeq(99))
        assertEquals(1, RemoteProtocol.nextSeq(-5))
    }

    @Test
    fun `illegal action is rejected before encoding`() {
        for (bad in listOf<String?>(null, "click", "UP", "", "up ")) {
            assertNull(RemoteProtocol.encodeCmd(bad, 1, "rm-x", 1L))
        }
        for (bad in listOf("click", "UP", "", null)) {
            assertFalse(RemoteProtocol.isValidAction(bad))
        }
    }

    @Test
    fun `missing or illegal seq is rejected before encoding`() {
        assertNull(RemoteProtocol.encodeCmd("up", null, "rm-x", 1L))
        assertNull(RemoteProtocol.encodeCmd("up", -1, "rm-x", 1L))
    }

    @Test
    fun `cmd frame boundary length is 120 bytes`() {
        val normal = cmd("up", 1, "rm-1765123456-abcd", 1765123456789L)
        assertTrue(RemoteProtocol.byteLength(normal) < RemoteProtocol.MAX_CMD_BYTES)

        var maxFit = -1
        for (n in 1..400) {
            val json = RemoteProtocol.encodeCmd("up", 1, "x".repeat(n), 1L)
            if (json != null) maxFit = n else break
        }
        assertTrue(maxFit > 0)
        val atLimit = RemoteProtocol.encodeCmd("up", 1, "x".repeat(maxFit), 1L)
        assertNotNull(atLimit)
        assertEquals(RemoteProtocol.MAX_CMD_BYTES, RemoteProtocol.byteLength(atLimit!!))
        assertNull(RemoteProtocol.encodeCmd("up", 1, "x".repeat(maxFit + 1), 1L))
    }

    @Test
    fun `validateCmd rejects missing id seq action app version and bad json`() {
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_ID,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","seq":1,"action":"up","ts":1}""",
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_SEQ,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-1","action":"up","ts":1}""",
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.UNKNOWN_ACTION,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-1","seq":1,"action":"click"}""",
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_APP,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-note","v":1,"type":"cmd","id":"rm-1","seq":1,"action":"up"}""",
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.VERSION,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":2,"type":"cmd","id":"rm-1","seq":1,"action":"up"}""",
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_JSON,
            RemoteProtocol.validateCmd("garbage").reason,
        )
    }

    @Test
    fun `ack reasons encode and validate with Chinese text`() {
        val okJson = RemoteProtocol.encodeAck("rm-1", true, "")
        assertNotNull(okJson)
        val okCheck = RemoteProtocol.validateAck(okJson)
        assertTrue(okCheck.ok)
        assertTrue(okCheck.ack!!.ok)
        assertEquals("", okCheck.ack.reason)

        for (reason in listOf("a11y-disabled", "screen-off", "gesture-failed")) {
            val check = RemoteProtocol.validateAck(RemoteProtocol.encodeAck("rm-1", false, reason))
            assertTrue(reason, check.ok)
            assertFalse(check.ack!!.ok)
            assertEquals(reason, check.ack.reason)
            assertTrue(RemoteProtocol.ERROR_TEXT.containsKey(reason))
        }
        assertEquals(
            "",
            RemoteProtocol.validateAck(RemoteProtocol.encodeAck("rm-1", true, null)).ack!!.reason,
        )
    }

    @Test
    fun `ack rejects illegal input`() {
        assertNull(RemoteProtocol.encodeAck("rm-1", true, "nope"))
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, RemoteProtocol.validateAck("garbage").reason)
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck("""{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","reason":""}""").reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck("""{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","ok":true}""").reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck("""{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","ok":false,"reason":"boom"}""").reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_ID,
            RemoteProtocol.validateAck("""{"app":"bandbox-remote","v":1,"type":"ack","ok":true,"reason":""}""").reason,
        )
        assertEquals(RemoteProtocol.ERRORS.BAD_TYPE, RemoteProtocol.validateAck(cmd("up", 1)).reason)
    }

    @Test
    fun `parse rejects foreign app version type and malformed json`() {
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse("garbage") as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse("[]") as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse(null) as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(
            RemoteProtocol.ERRORS.BAD_APP,
            (RemoteProtocol.parse("""{"app":"bandbox-qr","v":1,"type":"qr_ack"}""") as RemoteProtocol.ParseResult.Failure).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.VERSION,
            (RemoteProtocol.parse("""{"app":"bandbox-remote","v":2,"type":"cmd"}""") as RemoteProtocol.ParseResult.Failure).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_TYPE,
            (RemoteProtocol.parse("""{"app":"bandbox-remote","v":1}""") as RemoteProtocol.ParseResult.Failure).reason,
        )
    }

    @Test
    fun `four-way compatibility parseAny and toV1AckReason`() {
        val c1 = cmd("up", 1)
        val h2 = RemoteProtocol.encodeHello(id = "rm-h1", ts = 1L)!!
        val e1 = RemoteProtocol.parseAny(c1) as RemoteProtocol.EnvelopeResult.Success
        assertEquals(1, e1.v)
        assertEquals("cmd", e1.type)
        val e2 = RemoteProtocol.parseAny(h2) as RemoteProtocol.EnvelopeResult.Success
        assertEquals(2, e2.v)
        assertEquals("hello", e2.type)

        assertEquals(
            RemoteProtocol.ERRORS.BAD_TYPE,
            (RemoteProtocol.parseAny("""{"app":"bandbox-remote","v":1,"type":"touch","id":"x"}""") as RemoteProtocol.EnvelopeResult.Failure).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_TYPE,
            (RemoteProtocol.parseAny("""{"app":"bandbox-remote","v":2,"type":"cmd","id":"x"}""") as RemoteProtocol.EnvelopeResult.Failure).reason,
        )
        assertEquals("", RemoteProtocol.toV1AckReason(""))
        assertEquals("a11y-disabled", RemoteProtocol.toV1AckReason("a11y-disabled"))
        assertEquals("screen-off", RemoteProtocol.toV1AckReason("screen-off"))
        assertEquals("gesture-failed", RemoteProtocol.toV1AckReason("disabled"))
        assertEquals("gesture-failed", RemoteProtocol.toV1AckReason("confirm-required"))
        assertEquals("gesture-failed", RemoteProtocol.toV1AckReason("recording-active"))
    }

    @Test
    fun `v2 hello and caps roundtrip`() {
        val hello = RemoteProtocol.encodeHello("rm-h1", "watch", 2, listOf("keys", "touch", "ignored"), 42L)
        assertNotNull(hello)
        val hc = RemoteProtocol.validateHello(hello)
        assertTrue(hc.ok)
        assertEquals(listOf("keys", "touch"), hc.value!!.feats)
        assertNull(RemoteProtocol.encodeHello(maxV = 1))

        val caps = RemoteProtocol.encodeCaps(
            RemoteProtocol.CapsSnapshot(
                pv = 2,
                feats = RemoteProtocol.FEATURE_LIST,
                w = 1080,
                h = 2400,
                rot = 0,
                lv = 3,
                cv = 7,
                a11y = true,
                screenAllowed = true,
                rec = false,
                torch = RemoteProtocol.TORCH_STATES.OFF,
                activeRunId = "",
                quickCount = 12,
            ),
            id = "rm-h1",
            ts = 99L,
        )
        assertNotNull(caps)
        val cc = RemoteProtocol.validateCaps(caps)
        assertTrue(cc.ok)
        assertEquals(1080, cc.value!!.w)
        assertEquals(2400, cc.value.h)
        assertEquals(7, cc.value.cv)
        assertEquals(12, cc.value.quickCount)
    }

    @Test
    fun `v2 touch validates all ops bounds and path limits`() {
        for (op in RemoteProtocol.TOUCH_OP_LIST) {
            val path = if (op == "swipe" || op == "drag") {
                listOf(RemoteProtocol.NormPoint(0.2, 0.8), RemoteProtocol.NormPoint(0.8, 0.2))
            } else {
                null
            }
            val json = RemoteProtocol.encodeTouch(
                RemoteProtocol.TouchParams(
                    op = op,
                    lv = 2,
                    x = 0.75,
                    y = 0.25,
                    rot = 1,
                    path = path,
                    dur = if (path != null) 300 else null,
                    hold = if (op == "long_press" || op == "drag") 400 else null,
                    scale = if (op == "pinch_in") 0.6 else if (op == "pinch_out") 1.6 else null,
                ),
                seq = 5,
                id = "rm-t-$op",
                ts = 500L,
            )
            assertNotNull(op, json)
            val chk = RemoteProtocol.validateTouch(json)
            assertTrue(op, chk.ok)
            assertEquals(op, chk.value!!.op)
        }
        assertNull(RemoteProtocol.encodeTouch(RemoteProtocol.TouchParams("tap", 1, -0.01, 0.5), 1))
        assertNull(RemoteProtocol.encodeTouch(RemoteProtocol.TouchParams("tap", 1, 1.01, 0.5), 1))
        assertEquals(
            RemoteProtocol.REASONS.OUT_OF_BOUNDS,
            RemoteProtocol.validateTouch("""{"app":"bandbox-remote","v":2,"type":"touch","id":"t1","seq":1,"op":"tap","lv":1,"x":1.2,"y":0.5}""").reason,
        )
        val tooMany = (0..16).map { RemoteProtocol.NormPoint(it / 16.0, 0.5) }
        assertNull(RemoteProtocol.encodeTouch(RemoteProtocol.TouchParams("swipe", 1, 0.0, 0.5, path = tooMany), 1))
    }

    @Test
    fun `v2 qlist qpage enforces page size and forbids sensitive keys`() {
        val ql = RemoteProtocol.encodeQList("media", 2, 5, 4, "ql-1", 10L)
        assertTrue(RemoteProtocol.validateQList(ql).ok)
        assertNull(RemoteProtocol.encodeQList("all", 1, 6))

        val qp = RemoteProtocol.encodeQPage(
            id = "ql-1",
            group = "apps",
            page = 1,
            pages = 2,
            total = 7,
            cv = 4,
            items = listOf(
                RemoteProtocol.QuickItemSummary("a1", "相机", "apps", "ready", false, false),
                RemoteProtocol.QuickItemSummary("a2", "锁屏", "tools", "ready", true, false),
            ),
            ts = 20L,
        )
        assertNotNull(qp)
        val qpc = RemoteProtocol.validateQPage(qp)
        assertTrue(qpc.ok)
        assertEquals(2, qpc.value!!.items.size)

        for (key in RemoteProtocol.FORBIDDEN_QUICK_KEYS) {
            val forged = """{"app":"bandbox-remote","v":2,"type":"qpage","id":"q1","group":"apps","page":1,"pages":1,"total":1,"cv":1,"items":[{"id":"a1","name":"X","group":"apps","status":"ready","confirm":false,"running":false,"$key":"leak"}]}"""
            assertFalse("$key must be rejected", RemoteProtocol.validateQPage(forged).ok)
        }
    }

    @Test
    fun `v2 qexec stop ack2 status roundtrip`() {
        val qx = RemoteProtocol.encodeQExec("macro-1", 9, 5, true, "tok1", "run-a", "qx-9", 30L)
        val qxc = RemoteProtocol.validateQExec(qx)
        assertTrue(qxc.ok)
        assertTrue(qxc.value!!.confirmed)
        assertEquals("run-a", qxc.value.runId)

        val stp = RemoteProtocol.encodeStop("macro", "run-a", "sp-1", 40L)
        assertEquals("macro", RemoteProtocol.validateStop(stp).value!!.target)

        for (state in RemoteProtocol.STATE_LIST) {
            val a2 = RemoteProtocol.encodeAck2("cmd-1", state, if (state == "failed") "bal-blocked" else "", "run-a", 2, 5, null, "示例目标", 50L)
            val a2c = RemoteProtocol.validateAck2(a2)
            assertTrue(state, a2c.ok)
            assertEquals(state, a2c.value!!.state)
            assertEquals(RemoteProtocol.TERMINAL_STATE_LIST.contains(state), RemoteProtocol.isTerminalState(state))
        }

        val st = RemoteProtocol.encodeStatus(
            RemoteProtocol.StatusSnapshot(w = 2400, h = 1080, rot = 1, lv = 4, rec = true, torch = "on", ring = false, activeRunId = "run-a"),
            id = "st-1",
            ts = 60L,
        )
        val stc = RemoteProtocol.validateStatus(st)
        assertTrue(stc.ok)
        assertEquals(2400, stc.value!!.status.w)
        assertEquals(true, stc.value.status.rec)
        assertEquals("on", stc.value.status.torch)
    }

    @Test
    fun `makeId byteLength and ERROR_TEXT STATE_TEXT coverage`() {
        val a = RemoteProtocol.makeId()
        val b = RemoteProtocol.makeId()
        assertTrue(a != b)
        assertTrue(Regex("^rm-[0-9a-z]+-[0-9a-z]+$").matches(a))
        assertTrue(RemoteProtocol.makeId("zz").startsWith("zz-"))
        assertEquals(3, RemoteProtocol.byteLength("abc"))
        assertEquals(3, RemoteProtocol.byteLength("字"))
        assertEquals(4, RemoteProtocol.byteLength("😀"))
        assertEquals(0, RemoteProtocol.byteLength(null))

        for (reason in RemoteProtocol.REASON_LIST) {
            assertTrue("缺少原因文案 $reason", RemoteProtocol.ERROR_TEXT.containsKey(reason))
        }
        for (st in RemoteProtocol.STATE_LIST) {
            assertTrue("缺少状态文案 $st", RemoteProtocol.STATE_TEXT.containsKey(st))
        }
    }
}
