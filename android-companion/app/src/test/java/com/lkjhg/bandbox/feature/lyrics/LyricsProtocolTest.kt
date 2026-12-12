package com.lkjhg.bandbox.feature.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：照抄 `plugin/bandbox-helper/test/protocol.test.mjs` 与
 * `tools/test-protocol.mjs` 的协议向量。只依赖 JUnit4 + Gson + JDK 标准库。
 */
class LyricsProtocolTest {

    private fun msgOf(json: String): LyricsProtocol.LyricMessage {
        val r = LyricsProtocol.parse(json)
        assertTrue("应为 Ok: $json", r is LyricsProtocol.ParseOutcome.Ok)
        return (r as LyricsProtocol.ParseOutcome.Ok).message
    }

    private fun failReason(raw: Any?): String {
        val r = LyricsProtocol.parse(raw)
        assertTrue(r is LyricsProtocol.ParseOutcome.Fail)
        return (r as LyricsProtocol.ParseOutcome.Fail).reason
    }

    // ---------- 消息构造 / 解析 ----------

    @Test
    fun `message 带上公共字段且键序固定`() {
        val m = LyricsProtocol.message("lyrics", linkedMapOf("id" to "x"))
        assertEquals(listOf("app", "v", "type", "id"), m.entrySet().map { it.key })
        assertEquals("bandbox-lyrics", m.get("app").asString)
        assertEquals(1, m.get("v").asInt)
        assertEquals("lyrics", m.get("type").asString)
        assertEquals("x", m.get("id").asString)
    }

    @Test
    fun `encode decode 往返一致`() {
        val json = LyricsProtocol.encode(
            "lyrics",
            linkedMapOf("id" to "a", "title" to "歌", "lines" to listOf("一")),
        )
        val m = msgOf(json)
        assertEquals("lyrics", m.type)
        assertEquals("a", m.string("id"))
        assertEquals("歌", m.string("title"))
        val lines = m.obj.getAsJsonArray("lines")
        assertEquals(1, lines.size())
        assertEquals("一", lines[0].asString)
    }

    @Test
    fun `decode 拒绝坏 JSON 与非对象`() {
        assertEquals(LyricsProtocol.BAD_JSON, failReason("{oops"))
        assertEquals(LyricsProtocol.BAD_JSON, failReason(42))
        assertEquals(LyricsProtocol.BAD_JSON, failReason(null))
        assertEquals(LyricsProtocol.BAD_JSON, failReason("[1,2]"))
        assertEquals(LyricsProtocol.BAD_JSON, failReason("\"str\""))
    }

    @Test
    fun `decode 拒绝错误的 app`() {
        assertEquals(LyricsProtocol.BAD_APP, failReason("""{"app":"x","v":1,"type":"a"}"""))
    }

    @Test
    fun `decode 拒绝错误版本`() {
        val bad = LyricsProtocol.message("hello")
        bad.addProperty("v", 7)
        assertEquals(LyricsProtocol.BAD_VERSION, failReason(bad.toString()))
    }

    @Test
    fun `decode 拒绝缺少 type`() {
        assertEquals(LyricsProtocol.BAD_TYPE, failReason("""{"app":"bandbox-lyrics","v":1}"""))
    }

    @Test
    fun `decode 拒绝非字符串 type`() {
        val bad = LyricsProtocol.message("hello")
        bad.addProperty("type", 3)
        assertEquals(LyricsProtocol.BAD_TYPE, failReason(bad.toString()))
    }

    // ---------- 成本与预算 ----------

    @Test
    fun `jsonTextCost 向量`() {
        assertEquals(0, LyricsProtocol.jsonTextCost(""))
        assertEquals(3, LyricsProtocol.jsonTextCost("abc"))
        assertEquals(3, LyricsProtocol.jsonTextCost("中"))
        assertEquals(4, LyricsProtocol.jsonTextCost("\uD83D\uDE00")) // 😀
        assertEquals(2, LyricsProtocol.jsonTextCost("\""))
        assertEquals(2, LyricsProtocol.jsonTextCost("\n"))
        assertEquals(2, LyricsProtocol.jsonTextCost("\\"))
        assertEquals(4, LyricsProtocol.jsonTextCost("a\"b"))
        assertEquals(6, LyricsProtocol.jsonTextCost("中文"))
    }

    @Test
    fun `jsonTextCost 覆盖 U+2028 与 Gson 的转义差异`() {
        // Gson 2.11 把 U+2028 转义成 \u2028（含引号共 8 字节）；JSON.stringify 原样输出为 5 字节。
        // 本实现的 encode() 与预算都基于同一份 Gson 输出，内部自洽；这里锁定实际值。
        assertEquals(6, LyricsProtocol.jsonTextCost("\u2028"))
        assertEquals(
            LyricsProtocol.gson.toJson("\u2028").toByteArray(Charsets.UTF_8).size - 2,
            LyricsProtocol.jsonTextCost("\u2028"),
        )
    }

    @Test
    fun `chunkBudget 与 jsonTextCost 口径一致`() {
        assertEquals(LyricsProtocol.CHUNK_LIMIT - LyricsProtocol.ENVELOPE_RESERVE, LyricsProtocol.chunkBudget(""))
        assertEquals(LyricsProtocol.CHUNK_LIMIT - LyricsProtocol.ENVELOPE_RESERVE - 3, LyricsProtocol.chunkBudget("abc"))
        assertEquals(LyricsProtocol.CHUNK_LIMIT - LyricsProtocol.ENVELOPE_RESERVE - 6, LyricsProtocol.chunkBudget("标题"))
    }

    @Test
    fun `byteLength 按 UTF-8 计算`() {
        assertEquals(3, LyricsProtocol.byteLength("abc"))
        assertEquals(3, LyricsProtocol.byteLength("中"))
        assertEquals(4, LyricsProtocol.byteLength("\uD83D\uDE00"))
    }

    // ---------- 分片 ----------

    @Test
    fun `splitChunks 短文本单片`() {
        val sp = LyricsProtocol.splitChunks("a\nb\nc")
        assertEquals(1, sp.total)
        assertEquals("a\nb\nc", sp.chunks[0])
    }

    @Test
    fun `splitChunks 按行切分且可无损重组`() {
        val lines = (0 until 200).map { "line $it " + "x".repeat(20) }
        val body = lines.joinToString("\n")
        val sp = LyricsProtocol.splitChunks(body, 256)
        assertTrue(sp.total > 1)
        for (c in sp.chunks) assertTrue(LyricsProtocol.jsonTextCost(c) <= 256)
        assertEquals(body, sp.chunks.joinToString("\n"))
    }

    @Test
    fun `splitChunks 中文按字节切分`() {
        val lines = (0 until 60).map { "好".repeat(10) }
        val text = lines.joinToString("\n")
        assertTrue(LyricsProtocol.byteLength(text) > 1024)
        assertTrue(text.length < 1024)
        val sp = LyricsProtocol.splitChunks(text, 1024)
        assertTrue(sp.total >= 2)
        for (c in sp.chunks) assertTrue(LyricsProtocol.jsonTextCost(c) <= 1024)
        assertEquals(text, sp.chunks.joinToString("\n"))
    }

    @Test
    fun `splitChunks 保留前导空行`() {
        val sp = LyricsProtocol.splitChunks("\nabc\ndef")
        assertEquals("\nabc\ndef", sp.chunks.joinToString("\n"))
    }

    @Test
    fun `splitChunks 保留尾随空行`() {
        val sp = LyricsProtocol.splitChunks("a\n")
        assertEquals(1, sp.total)
        assertEquals("a\n", sp.chunks[0])
    }

    @Test
    fun `splitChunks 单行超长独占一片`() {
        val long = "y".repeat(5000)
        val sp = LyricsProtocol.splitChunks(long, 1024)
        assertEquals(1, sp.total)
        assertEquals(long, sp.chunks[0])
    }

    @Test
    fun `splitChunks 空文本仍产生一片`() {
        val sp = LyricsProtocol.splitChunks("")
        assertEquals(1, sp.total)
        assertEquals("", sp.chunks[0])
    }

    // ---------- 校验 ----------

    @Test
    fun `checkTransferable 拒绝超长单行`() {
        val r = LyricsProtocol.checkTransferable("歌", listOf("第一行", "长".repeat(30000), "第三行"))
        assertFalse(r.ok)
        assertEquals("line-too-long", r.reason)
        assertEquals(1, r.lineIndex)
        assertTrue(r.bytes!! > r.limit!!)
    }

    @Test
    fun `checkTransferable 拒绝超长标题`() {
        val r = LyricsProtocol.checkTransferable("标".repeat(6000), listOf("a"))
        assertFalse(r.ok)
        assertEquals("title-too-long", r.reason)
        assertTrue(r.bytes!! > r.limit!!)
    }

    @Test
    fun `checkTransferable 接受普通中文长歌词`() {
        val lines = (0 until 400).map { "第$it 行：明月几时有，把酒问青天。" }
        val r = LyricsProtocol.checkTransferable("水调歌头", lines)
        assertTrue(r.ok)
        assertEquals(null, r.reason)
    }

    @Test
    fun `needsChunk 依据字节数判断`() {
        val small = LyricsProtocol.encode("lyrics", linkedMapOf("id" to "a", "title" to "t", "lines" to listOf("x")))
        assertFalse(LyricsProtocol.needsChunk(small))
        val big = LyricsProtocol.encode(
            "lyrics",
            linkedMapOf("id" to "a", "title" to "t", "lines" to listOf("x".repeat(20000))),
        )
        assertTrue(LyricsProtocol.needsChunk(big))
    }

    // ---------- 发送计划 ----------

    @Test
    fun `planSend 短歌词走单包`() {
        val p = LyricsProtocol.planSend("歌", listOf("一", "二"), "id1")
        assertEquals("single", p.mode)
        assertEquals("id1", p.id)
        val m = msgOf(p.json!!)
        assertEquals("lyrics", m.type)
        assertEquals(2, m.int("count"))
    }

    @Test
    fun `planSend 长歌词走分片`() {
        val lines = (0 until 2000).map { "第$it 行歌词内容" }
        val p = LyricsProtocol.planSend("长歌", lines, "id2")
        assertEquals("chunk", p.mode)
        assertEquals(p.chunks.size, p.total)
        assertTrue(p.total > 1)
        assertEquals(lines.joinToString("\n"), p.chunks.joinToString("\n"))
    }

    @Test
    fun `planSend 每片上线消息不超 CHUNK_LIMIT`() {
        val lines = (0 until 2000).map { "第$it 行歌词内容，验证按字节切分。" }
        val title = "长歌"
        val p = LyricsProtocol.planSend(title, lines, "id-byte")
        assertEquals("chunk", p.mode)
        for (i in p.chunks.indices) {
            val json = LyricsProtocol.chunkMessage(p.id, i, p.total, title, p.chunks[i])
            assertTrue(
                "上线消息应 ≤ ${LyricsProtocol.CHUNK_LIMIT} 字节，实际 ${LyricsProtocol.byteLength(json)}",
                LyricsProtocol.byteLength(json) <= LyricsProtocol.CHUNK_LIMIT,
            )
        }
        assertEquals(lines.joinToString("\n"), p.chunks.joinToString("\n"))
    }

    @Test
    fun `chunkMessage 字段正确`() {
        val m = msgOf(LyricsProtocol.chunkMessage("id3", 0, 2, "标题", "内容"))
        assertEquals("chunk", m.type)
        assertEquals(0, m.int("seq"))
        assertEquals(2, m.int("total"))
        assertEquals("标题", m.string("title"))
        assertEquals("内容", m.string("data"))
    }

    // ---------- 心跳 ----------

    @Test
    fun `hello 消息`() {
        val m = msgOf(LyricsProtocol.hello("h1"))
        assertEquals("hello", m.type)
        assertEquals("h1", m.string("id"))
    }

    @Test
    fun `pong 可构造并解码`() {
        val m = msgOf(LyricsProtocol.pong("p-1"))
        assertEquals("pong", m.type)
        assertEquals("p-1", m.string("id"))
    }

    @Test
    fun `makeId 唯一且带前缀`() {
        val a = LyricsProtocol.makeId("ly")
        val b = LyricsProtocol.makeId("ly")
        assertTrue(a.startsWith("ly-"))
        assertTrue(a != b)
    }

    // ---------- 回执解释 ----------

    private fun reply(type: String, vararg fields: Pair<String, Any?>): LyricsProtocol.ReplyDescription {
        val map = linkedMapOf<String, Any?>()
        for ((k, v) in fields) map[k] = v
        return LyricsProtocol.describeReply(LyricsProtocol.message(type, map))
    }

    @Test
    fun `describeReply 解释各类回执`() {
        assertEquals("sent", LyricsProtocol.describeReply(
            LyricsProtocol.message("ack", linkedMapOf("name" to "歌")),
        ).state)
        val failed = reply("err", "reason" to "not-armed")
        assertEquals("failed", failed.state)
        assertTrue(failed.text.contains("从手机传输"))
        assertEquals("pong", LyricsProtocol.describeReply(LyricsProtocol.message("pong")).state)
        assertEquals("ready", LyricsProtocol.describeReply(LyricsProtocol.message("ready")).state)
        val progress = reply("progress", "received" to 1, "total" to 3)
        assertEquals("progress", progress.state)
        assertEquals("传输中 1/3", progress.text)
    }

    @Test
    fun `describeReply 对未知回执安全`() {
        assertEquals("unknown", LyricsProtocol.describeReply(null).state)
        assertEquals("unknown", LyricsProtocol.describeReply(LyricsProtocol.message("zzz")).state)
    }

    // ---------- 落盘 / 会话（对齐真源） ----------

    @Test
    fun `buildText 首行标题加正文`() {
        assertEquals("起风了\n一\n二", LyricsProtocol.buildText("起风了", listOf("一", "二")))
        assertEquals("起风了", LyricsProtocol.buildText("起风了", emptyList<String>()))
        assertEquals("起风了", LyricsProtocol.buildText("起风了", ""))
    }

    @Test
    fun `toLyricsPayload 正常与拒绝`() {
        val ok = LyricsProtocol.toLyricsPayload(
            msgOf(LyricsProtocol.encode("lyrics", linkedMapOf("title" to "歌", "lines" to listOf("a", "b")))),
        )
        assertTrue(ok.ok)
        assertEquals("歌\na\nb", ok.text)

        val noTitle = LyricsProtocol.toLyricsPayload(msgOf(LyricsProtocol.encode("lyrics", linkedMapOf("lines" to listOf("a")))))
        assertFalse(noTitle.ok)
        assertEquals(LyricsProtocol.EMPTY, noTitle.reason)

        val emptyLines = LyricsProtocol.toLyricsPayload(msgOf(LyricsProtocol.encode("lyrics", linkedMapOf("title" to "x", "lines" to emptyList<String>()))))
        assertFalse(emptyLines.ok)
        assertEquals(LyricsProtocol.EMPTY, emptyLines.reason)
    }

    @Test
    fun `acceptChunk 顺序收齐后完成`() {
        val s = LyricsProtocol.ChunkSession()
        val r1 = LyricsProtocol.acceptChunk(s, chunkMsg("c1", 0, 2, "T", "第一片"))
        assertTrue(r1 is LyricsProtocol.AcceptResult.Partial)
        assertEquals(1, (r1 as LyricsProtocol.AcceptResult.Partial).received)
        val r2 = LyricsProtocol.acceptChunk(s, chunkMsg("c1", 1, 2, "T", "第二片"))
        assertTrue(r2 is LyricsProtocol.AcceptResult.Done)
        val done = r2 as LyricsProtocol.AcceptResult.Done
        assertEquals("第一片\n第二片", done.text)
        assertEquals("T", done.title)
    }

    @Test
    fun `acceptChunk 缺片报错 bad-seq`() {
        val s = LyricsProtocol.ChunkSession()
        LyricsProtocol.acceptChunk(s, chunkMsg("c1", 0, 3, "T", "a"))
        val r = LyricsProtocol.acceptChunk(s, chunkMsg("c1", 2, 3, "T", "c"))
        assertTrue(r is LyricsProtocol.AcceptResult.Bad)
        assertEquals(LyricsProtocol.BAD_SEQ, (r as LyricsProtocol.AcceptResult.Bad).reason)
    }

    @Test
    fun `acceptChunk 序号越界报错 bad-seq`() {
        val s = LyricsProtocol.ChunkSession()
        for ((seq, total) in listOf(-1 to 2, 5 to 2, 0 to 0)) {
            val r = LyricsProtocol.acceptChunk(s, chunkMsg("x", seq, total, "T", "a"))
            assertTrue(r is LyricsProtocol.AcceptResult.Bad)
        }
        val missing = LyricsProtocol.acceptChunk(s, msgOf(LyricsProtocol.encode("chunk", linkedMapOf("id" to "x"))))
        assertTrue(missing is LyricsProtocol.AcceptResult.Bad)
    }

    @Test
    fun `acceptChunk 新 id 会重置会话`() {
        val s = LyricsProtocol.ChunkSession()
        LyricsProtocol.acceptChunk(s, chunkMsg("c1", 0, 2, "T", "a"))
        val r = LyricsProtocol.acceptChunk(s, chunkMsg("c2", 0, 1, "U", "z"))
        assertTrue(r is LyricsProtocol.AcceptResult.Done)
        assertEquals("z", (r as LyricsProtocol.AcceptResult.Done).text)
        assertEquals("U", r.title)
    }

    private fun chunkMsg(id: String, seq: Int, total: Int, title: String, data: String): LyricsProtocol.LyricMessage =
        msgOf(LyricsProtocol.chunkMessage(id, seq, total, title, data))

    // ---------- timesMessage ----------

    @Test
    fun `timesMessage 仅 word 和 enhanced 带 ct，超预算先丢 ct 再返回 null`() {
        val lineOnly = LyricsProtocol.timesMessage(
            id = "id-1",
            title = "歌",
            fmt = "line",
            lt = listOf(1000L, 2000L),
            ct = listOf(listOf(1000L), listOf(2000L)),
            pairs = listOf(0 to 1),
        )
        assertNotNull(lineOnly)
        val rLine = msgOf(lineOnly!!)
        assertEquals("times", rLine.type)
        assertEquals("line", rLine.string("fmt"))
        assertFalse(rLine.obj.has("ct"))
        val pairArr = rLine.obj.getAsJsonArray("pair")
        assertEquals(1, pairArr.size())
        assertEquals(0, pairArr[0].asJsonArray[0].asInt)
        assertEquals(1, pairArr[0].asJsonArray[1].asInt)

        val wordOk = LyricsProtocol.timesMessage(
            id = "id-2",
            title = "歌",
            fmt = "word",
            lt = listOf(1000L),
            ct = listOf(listOf(1000L, 1200L)),
            pairs = emptyList(),
        )
        assertNotNull(wordOk)
        val rWord = msgOf(wordOk!!)
        assertTrue(rWord.obj.has("ct"))

        val linesCount = 300
        val bigLt = (0 until linesCount).map { it * 1000L }
        val bigCt = (0 until linesCount).map { i ->
            listOf(i * 1000L, i * 1000L + 100L, i * 1000L + 200L, i * 1000L + 300L, i * 1000L + 400L)
        }
        val droppedCt = LyricsProtocol.timesMessage("id-3", "歌", "enhanced", bigLt, bigCt, emptyList())
        assertNotNull(droppedCt)
        assertTrue(LyricsProtocol.byteLength(droppedCt!!) <= LyricsProtocol.CHUNK_LIMIT - LyricsProtocol.ENVELOPE_RESERVE)
        val rDropped = msgOf(droppedCt)
        assertFalse(rDropped.obj.has("ct"))
        assertEquals(linesCount, rDropped.obj.getAsJsonArray("lt").size())

        val hugeLt = List(3000) { 100000L }
        assertNull(LyricsProtocol.timesMessage("id-4", "歌", "line", hugeLt, null, emptyList()))
    }
}
