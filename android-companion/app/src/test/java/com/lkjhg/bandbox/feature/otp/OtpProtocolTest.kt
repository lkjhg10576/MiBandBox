package com.lkjhg.bandbox.feature.otp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：协议常量 / 消息 / 分片 / 会话 / 回执文案。
 * 只依赖 JUnit4 + Gson + JDK 标准库。
 */
class OtpProtocolTest {

    private fun mkAccount(i: Int): Account = Account(
        id = "acc_1730000000_$i",
        name = "账户名称第${i}号用于测试分片数据量",
        issuer = "测试颁发者组织",
        secret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP",
        type = "totp",
        algorithm = "SHA1",
        digits = 6,
        period = 30,
        counter = 0,
        createdAt = 1730000000L,
        counterModifiedAt = 0L,
        extraParams = emptyMap(),
    )

    private fun chunkMsg(
        id: String,
        seq: Int,
        total: Int,
        kind: String,
        field: String,
        data: String,
    ): JsonObject {
        val o = JsonObject()
        o.addProperty("app", OtpProtocol.APP_ID)
        o.addProperty("v", 1)
        o.addProperty("type", "chunk")
        o.addProperty("id", id)
        o.addProperty("seq", seq)
        o.addProperty("total", total)
        o.addProperty("kind", kind)
        o.addProperty("field", field)
        o.addProperty("data", data)
        return o
    }

    @Test
    fun `constants match contract`() {
        assertEquals("bandbox-otp", OtpProtocol.APP_ID)
        assertEquals(1, OtpProtocol.VERSION)
        assertEquals("com.lkjhg.bandbox", OtpProtocol.TARGET_PKG)
        assertEquals(12 * 1024, OtpProtocol.CHUNK_LIMIT)
        assertEquals(256, OtpProtocol.ENVELOPE_RESERVE)
        assertEquals(12032, OtpProtocol.chunkBudget())
    }

    @Test
    fun `message encode parse roundtrip`() {
        val json = OtpProtocol.encode("hello", linkedMapOf("time" to 123L, "id" to "x"))
        val r = OtpProtocol.parse(json)
        assertTrue(r.ok)
        assertEquals("hello", r.msg!!.get("type").asString)
        assertEquals("bandbox-otp", r.msg.get("app").asString)
        assertEquals(1, r.msg.get("v").asInt)
        assertEquals(123, r.msg.get("time").asInt)
    }

    @Test
    fun `parse rejects bad json bad app bad version missing type`() {
        assertEquals("bad-json", OtpProtocol.parse("not-json").reason)
        assertEquals("bad-app", OtpProtocol.parse("{\"app\":\"bandbox-lyrics\",\"v\":1,\"type\":\"hello\"}").reason)
        assertEquals("version", OtpProtocol.parse("{\"app\":\"bandbox-otp\",\"v\":2,\"type\":\"hello\"}").reason)
        assertEquals("bad-type", OtpProtocol.parse("{\"app\":\"bandbox-otp\",\"v\":1}").reason)
    }

    @Test
    fun `parse tolerates non-string app and fractional version`() {
        // 契约 F.5：未知 app 不抛异常、不崩溃，返回 bad-app。
        assertEquals("bad-app", OtpProtocol.parse("{\"app\":null,\"v\":1,\"type\":\"hello\"}").reason)
        assertEquals("bad-app", OtpProtocol.parse("{\"app\":{},\"v\":1,\"type\":\"hello\"}").reason)
        assertEquals("bad-app", OtpProtocol.parse("{\"app\":[],\"v\":1,\"type\":\"hello\"}").reason)
        assertEquals("bad-app", OtpProtocol.parse("{\"app\":1,\"v\":1,\"type\":\"hello\"}").reason)
        assertEquals("bad-app", OtpProtocol.parse("{\"v\":1,\"type\":\"hello\"}").reason)
        // JS `obj.v !== 1`：1.9 必须拒，1.0 等价于 1 放行。
        assertEquals("version", OtpProtocol.parse("{\"app\":\"bandbox-otp\",\"v\":1.9,\"type\":\"hello\"}").reason)
        assertEquals("version", OtpProtocol.parse("{\"app\":\"bandbox-otp\",\"v\":\"1\",\"type\":\"hello\"}").reason)
        assertTrue(OtpProtocol.parse("{\"app\":\"bandbox-otp\",\"v\":1.0,\"type\":\"hello\"}").ok)
    }

    @Test
    fun `byteLength utf8`() {
        assertEquals(3, OtpProtocol.byteLength("abc"))
        assertEquals(3, OtpProtocol.byteLength("中"))
        assertEquals(9, OtpProtocol.byteLength("中文abc"))
    }

    @Test
    fun `jsonTextCost counts escapes and utf8`() {
        assertEquals(4, OtpProtocol.jsonTextCost("a\"b"))
        assertEquals(6, OtpProtocol.jsonTextCost("中文"))
        assertEquals(0, OtpProtocol.jsonTextCost(""))
        assertEquals(2, OtpProtocol.jsonTextCost("\""))
        assertEquals(2, OtpProtocol.jsonTextCost("\n"))
        assertEquals(2, OtpProtocol.jsonTextCost("\\"))
        assertEquals(4, OtpProtocol.jsonTextCost("😀"))
        assertEquals(3, OtpProtocol.jsonTextCost("abc"))
        assertEquals(3, OtpProtocol.jsonTextCost("中"))
        // Gson 默认会转义 U+2028/2029，JSON.stringify 不转义：必须为 3。
        assertEquals(3, OtpProtocol.jsonTextCost("\u2028"))
        assertEquals(3, OtpProtocol.jsonTextCost("\u2029"))
    }

    @Test
    fun `splitAccountChunks 60 chinese accounts each chunk within 12KB`() {
        val accounts = (0 until 60).map { mkAccount(it) }
        val plan = OtpProtocol.planSync("accounts", OtpProtocol.SyncPayload(accounts = accounts), "t1")
        assertTrue(plan is OtpProtocol.SyncPlan.Chunk)
        val chunk = plan as OtpProtocol.SyncPlan.Chunk
        assertTrue(chunk.jsons.size > 1)
        for (j in chunk.jsons) {
            assertTrue("chunk too large: ${OtpProtocol.byteLength(j)}", OtpProtocol.byteLength(j) <= OtpProtocol.CHUNK_LIMIT)
        }
        val session = OtpProtocol.createSession()
        var last = OtpProtocol.ChunkResult(false)
        for (j in chunk.jsons) {
            last = OtpProtocol.acceptChunk(session, JsonParser.parseString(j).asJsonObject)
            assertTrue(last.ok)
            if (!last.done) assertTrue(last.received > 0 && last.received < last.total)
        }
        assertTrue(last.done)
        assertEquals(60, last.payload!!.accounts.size)
        assertEquals("acc_1730000000_59", last.payload.accounts[59].asJsonObject.get("id").asString)
    }

    @Test
    fun `splitAccountChunks single oversized account goes tooLarge`() {
        val huge = mkAccount(0).copy(name = "巨".repeat(7000))
        val sp = OtpProtocol.splitAccountChunks(listOf(huge, mkAccount(1)))
        assertEquals(1, sp.tooLarge.size)
        assertEquals(0, sp.tooLarge[0])
        assertEquals(1, sp.groups[0].size)
    }

    @Test
    fun `acceptChunk rejects out of order`() {
        val session = OtpProtocol.createSession()
        val c0 = chunkMsg("t", 0, 3, "accounts", "accounts", "[]")
        val c2 = chunkMsg("t", 2, 3, "accounts", "accounts", "[]")
        assertTrue(OtpProtocol.acceptChunk(session, c0).ok)
        val r = OtpProtocol.acceptChunk(session, c2)
        assertFalse(r.ok)
        assertEquals("bad-seq", r.reason)
    }

    @Test
    fun `acceptChunk rejects gap`() {
        val session = OtpProtocol.createSession()
        OtpProtocol.acceptChunk(session, chunkMsg("t", 0, 3, "accounts", "accounts", "[1]"))
        OtpProtocol.acceptChunk(session, chunkMsg("t", 1, 3, "accounts", "accounts", "[2]"))
        val r = OtpProtocol.acceptChunk(session, chunkMsg("t", 3, 3, "accounts", "accounts", "[4]"))
        assertFalse(r.ok)
        assertEquals("bad-seq", r.reason)
    }

    @Test
    fun `acceptChunk new id starts a fresh session`() {
        val session = OtpProtocol.createSession()
        OtpProtocol.acceptChunk(session, chunkMsg("a", 0, 2, "accounts", "accounts", "[1]"))
        val r = OtpProtocol.acceptChunk(session, chunkMsg("b", 0, 1, "accounts", "accounts", "[9]"))
        assertTrue(r.ok)
        assertTrue(r.done)
        assertEquals(9, r.payload!!.accounts[0].asInt)
    }

    @Test
    fun `acceptChunk total change is bad seq`() {
        val session = OtpProtocol.createSession()
        OtpProtocol.acceptChunk(session, chunkMsg("a", 0, 2, "accounts", "accounts", "[]"))
        val r = OtpProtocol.acceptChunk(session, chunkMsg("a", 1, 3, "accounts", "accounts", "[]"))
        assertFalse(r.ok)
    }

    @Test
    fun `acceptChunk unknown field is bad type`() {
        val session = OtpProtocol.createSession()
        val r = OtpProtocol.acceptChunk(session, chunkMsg("a", 0, 1, "accounts", "weird", "[]"))
        assertFalse(r.ok)
        assertEquals("bad-type", r.reason)
    }

    @Test
    fun `sync_delta chunks upsert groups before remove groups`() {
        val accounts = (0 until 60).map { mkAccount(it) }
        val plan = OtpProtocol.planSync(
            "sync_delta",
            OtpProtocol.SyncPayload(upsert = accounts, remove = listOf("a", "b", "c")),
            "t2",
        )
        assertTrue(plan is OtpProtocol.SyncPlan.Chunk)
        val chunk = plan as OtpProtocol.SyncPlan.Chunk
        for (j in chunk.jsons) {
            assertTrue(OtpProtocol.byteLength(j) <= OtpProtocol.CHUNK_LIMIT)
        }
        val fields = chunk.jsons.map { JsonParser.parseString(it).asJsonObject.get("field").asString }
        val firstRemove = fields.indexOf("remove")
        assertTrue(firstRemove > 0)
        assertEquals(fields.subList(0, firstRemove).distinct(), listOf("upsert"))
        assertEquals(fields.subList(firstRemove, fields.size).distinct(), listOf("remove"))

        val session = OtpProtocol.createSession()
        var last = OtpProtocol.ChunkResult(false)
        for (j in chunk.jsons) last = OtpProtocol.acceptChunk(session, JsonParser.parseString(j).asJsonObject)
        assertTrue(last.done)
        assertEquals(60, last.payload!!.upsert.size)
        assertEquals(listOf("a", "b", "c"), last.payload.remove)
    }

    @Test
    fun `planSync small payload is single`() {
        val plan = OtpProtocol.planSync(
            "sync_delta",
            OtpProtocol.SyncPayload(upsert = listOf(mkAccount(0)), remove = emptyList()),
            "t3",
        )
        assertTrue(plan is OtpProtocol.SyncPlan.Single)
        val single = plan as OtpProtocol.SyncPlan.Single
        assertTrue(OtpProtocol.byteLength(single.json) <= OtpProtocol.CHUNK_LIMIT)
        val r = OtpProtocol.parse(single.json)
        assertTrue(r.ok)
        assertEquals(1, r.msg!!.getAsJsonArray("upsert").size())
    }

    @Test
    fun `message constructors carry fields`() {
        val hello = JsonParser.parseString(OtpProtocol.helloMessage(1700000000L, "h1")).asJsonObject
        assertEquals("hello", hello.get("type").asString)
        assertEquals(1700000000, hello.get("time").asInt)

        val ready = JsonParser.parseString(OtpProtocol.readyMessage(3, -30, 1700000001L)).asJsonObject
        assertEquals("ready", ready.get("type").asString)
        assertEquals(3, ready.get("accountsCount").asInt)
        assertEquals(-30, ready.get("timeOffsetSec").asInt)

        val pong = JsonParser.parseString(OtpProtocol.pongMessage("h1", 3, 0, 1700000002L)).asJsonObject
        assertEquals("pong", pong.get("type").asString)
        assertEquals("h1", pong.get("id").asString)

        val ping = JsonParser.parseString(OtpProtocol.pingMessage("p1")).asJsonObject
        assertEquals("ping", ping.get("type").asString)
        assertEquals("p1", ping.get("id").asString)

        val ack = JsonParser.parseString(OtpProtocol.ackMessage("x", 5)).asJsonObject
        assertTrue(ack.get("ok").asBoolean)
        assertEquals(5, ack.get("received").asInt)

        val err = JsonParser.parseString(OtpProtocol.errMessage("x", "bad-secret")).asJsonObject
        assertEquals("bad-secret", err.get("reason").asString)

        val prog = JsonParser.parseString(OtpProtocol.progressMessage("x", 2, 7)).asJsonObject
        assertEquals(2, prog.get("received").asInt)

        val so = JsonParser.parseString(OtpProtocol.setOffsetMessage(-90, "s1")).asJsonObject
        assertEquals("set_offset", so.get("type").asString)
        assertEquals(-90, so.get("offset").asInt)
    }

    @Test
    fun `describeReply maps to Chinese text`() {
        assertEquals("sent", OtpProtocol.describeReply(JsonParser.parseString("{\"type\":\"ack\"}").asJsonObject).state)
        assertEquals("pong", OtpProtocol.describeReply(JsonParser.parseString("{\"type\":\"pong\"}").asJsonObject).state)
        assertEquals("ping", OtpProtocol.describeReply(JsonParser.parseString("{\"type\":\"ping\"}").asJsonObject).state)
        assertEquals(
            "密钥无效（需 Base32）",
            OtpProtocol.describeReply(JsonParser.parseString("{\"type\":\"err\",\"reason\":\"bad-secret\"}").asJsonObject).text,
        )
        assertEquals(
            "已拉取 2 个账户",
            OtpProtocol.describeReply(
                JsonParser.parseString("{\"type\":\"accounts\",\"accounts\":[1,2]}").asJsonObject,
            ).text,
        )
        assertEquals("unknown", OtpProtocol.describeReply(null).state)
    }

    @Test
    fun `makeId unique`() {
        val seen = mutableSetOf<String>()
        repeat(5000) { seen.add(OtpProtocol.makeId("ot")) }
        assertEquals(5000, seen.size)
    }

    @Test
    fun `acceptChunk rejects total above MAX_SESSION_PARTS`() {
        val session = OtpProtocol.createSession()
        val r = OtpProtocol.acceptChunk(
            session,
            chunkMsg("p1", 0, OtpProtocol.MAX_SESSION_PARTS + 1, "accounts", "accounts", "[]"),
        )
        assertFalse(r.ok)
        assertEquals(OtpProtocol.ERR_BAD_SEQ, r.reason)
        assertEquals(0, session.parts.size)
    }

    @Test
    fun `acceptChunk rejects cumulative bytes above MAX_SESSION_BYTES without growing parts`() {
        val session = OtpProtocol.createSession()
        val big = "x".repeat(12 * 1024) // 170 * 12288 = 2,088,960B <= 2MB；第 171 片超 2MB
        for (i in 0 until 170) {
            val r = OtpProtocol.acceptChunk(session, chunkMsg("big", i, 200, "accounts", "accounts", big))
            assertTrue("part $i should be ok", r.ok)
        }
        val bytesBefore = session.bytes
        val over = OtpProtocol.acceptChunk(session, chunkMsg("big", 170, 200, "accounts", "accounts", big))
        assertFalse(over.ok)
        assertEquals(OtpProtocol.ERR_TOO_LARGE, over.reason)
        assertEquals(170, session.parts.size)
        assertEquals(bytesBefore, session.bytes)

        val fresh = OtpProtocol.acceptChunk(session, chunkMsg("other", 0, 2, "accounts", "accounts", "[]"))
        assertTrue(fresh.ok)
        assertEquals(2, session.bytes)
    }
}
