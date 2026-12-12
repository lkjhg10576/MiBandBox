package com.lkjhg.bandbox.feature.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * bandbox-backup 协议单测（纯 JVM，不触碰 android.* / Robolectric）。
 *
 * 向量与手环端 `tools/test-backup-protocol.mjs` 完全一致：
 * 同一组 CRC32 向量、同一组边界/快照用例；两端结果必须逐字节相同。
 */
class BackupProtocolTest {

    private fun msg(json: String): BackupProtocol.BackupMessage {
        val parsed = BackupProtocol.parse(json)
        assertTrue("应解析成功：$json", parsed is BackupProtocol.ParseOutcome.Ok)
        return (parsed as BackupProtocol.ParseOutcome.Ok).message
    }

    private fun reason(json: String): String {
        val parsed = BackupProtocol.parse(json)
        assertTrue(parsed is BackupProtocol.ParseOutcome.Fail)
        return (parsed as BackupProtocol.ParseOutcome.Fail).reason
    }

    private fun copyOf(obj: com.google.gson.JsonObject): com.google.gson.JsonObject =
        com.google.gson.JsonParser.parseString(obj.toString()).asJsonObject

    @Test
    fun `常量与单帧预算`() {
        assertEquals("bandbox-backup", BackupProtocol.APP_ID)
        assertEquals(1, BackupProtocol.VERSION)
        assertEquals("bandbox-backup", BackupProtocol.SCHEMA)
        assertEquals(1, BackupProtocol.SCHEMA_VERSION)
        assertEquals(1, BackupProtocol.MAX_SCHEMA_VERSION)
        assertEquals(12 * 1024, BackupProtocol.CHUNK_LIMIT)
        assertEquals(256, BackupProtocol.ENVELOPE_RESERVE)
        assertEquals(12032, BackupProtocol.MAX_PAYLOAD_BYTES)
        assertEquals("restore_pending.json", BackupProtocol.PENDING_FILE)
        assertEquals("restore_ready.flag", BackupProtocol.READY_FLAG_FILE)
        assertEquals(10, BackupProtocol.MESSAGE_TYPE_LIST.size)
    }

    @Test
    fun `byteLength 手写 UTF-8 口径`() {
        assertEquals(0, BackupProtocol.byteLength(""))
        assertEquals(3, BackupProtocol.byteLength("abc"))
        assertEquals(3, BackupProtocol.byteLength("中"))
        assertEquals(4, BackupProtocol.byteLength("😀"))
        assertEquals(13, BackupProtocol.byteLength("abc中😀文"))
    }

    @Test
    fun `CRC32 向量与 JS 端一致`() {
        // [原文, 无符号整数, 8 位十六进制] —— 与 tools/test-backup-protocol.mjs 同表
        assertEquals(0L, BackupProtocol.crc32(""))
        assertEquals(0x3610a686L, BackupProtocol.crc32("hello"))
        assertEquals(0x2238fa2fL, BackupProtocol.crc32("BandBox 全量备份 中文测试"))
        assertEquals(0x054db544L, BackupProtocol.crc32("😀"))
        assertEquals(0x507aa98cL, BackupProtocol.crc32("abc中😀文"))
        assertEquals(0x054a5ccaL, BackupProtocol.crc32("A".repeat(10240)))

        assertEquals("00000000", BackupProtocol.crcHex(""))
        assertEquals("3610a686", BackupProtocol.crcHex("hello"))
        assertEquals("2238fa2f", BackupProtocol.crcHex("BandBox 全量备份 中文测试"))
        assertEquals("054db544", BackupProtocol.crcHex("😀"))
        assertEquals("507aa98c", BackupProtocol.crcHex("abc中😀文"))
        assertEquals("054a5cca", BackupProtocol.crcHex("A".repeat(10240)))

        assertTrue(BackupProtocol.verifyCrc("hello", "3610a686"))
        assertTrue(BackupProtocol.verifyCrc("hello", 0x3610a686))
        assertFalse(BackupProtocol.verifyCrc("hello", "deadbeef"))
    }

    @Test
    fun `splitChunks joinChunks 往返且不切断代理对`() {
        val lim = BackupProtocol.CHUNK_LIMIT

        val exact = BackupProtocol.splitChunks("a".repeat(lim), lim)
        assertEquals(1, exact.total)
        assertEquals(lim, BackupProtocol.byteLength(exact.chunks[0]))

        val over = BackupProtocol.splitChunks("a".repeat(lim + 1), lim)
        assertEquals(2, over.total)
        assertEquals("a".repeat(lim + 1), BackupProtocol.joinChunks(over.chunks))

        // emoji 跨边界：整体进入下一片
        val mixed = "a".repeat(lim - 2) + "😀" + "b".repeat(10)
        val sp = BackupProtocol.splitChunks(mixed, lim)
        assertEquals(2, sp.total)
        assertFalse(sp.chunks[0].contains("😀"))
        assertTrue(sp.chunks[0].endsWith("a"))
        assertEquals(0xD83D, sp.chunks[1][0].toInt())
        assertEquals(mixed, BackupProtocol.joinChunks(sp.chunks))
        for (c in sp.chunks) assertTrue(BackupProtocol.byteLength(c) <= lim)

        val empty = BackupProtocol.splitChunks("", lim)
        assertEquals(1, empty.total)
        assertEquals("", empty.chunks[0])

        val big = BackupProtocol.splitChunks("字😀".repeat(2560), lim)
        assertTrue(big.total > 1)
        assertEquals("字😀".repeat(2560), BackupProtocol.joinChunks(big.chunks))
        for (c in big.chunks) assertTrue(BackupProtocol.byteLength(c) <= lim)
    }

    @Test
    fun `jsonTextCost 计入 JSON 转义开销`() {
        assertEquals(3, BackupProtocol.jsonTextCost("abc"))
        assertEquals(2, BackupProtocol.jsonTextCost("\"")) // \" → 2 字节
        assertEquals(2, BackupProtocol.jsonTextCost("\\")) // \\ → 2 字节
        assertEquals(2, BackupProtocol.jsonTextCost("\n")) // \n → 2 字节
        assertEquals(3, BackupProtocol.jsonTextCost("中"))
        assertEquals(4, BackupProtocol.jsonTextCost("😀")) // 代理对按一个码点算 4 字节
        assertEquals(5, BackupProtocol.jsonTextCost("a\"\\")) // a + \" + \\ = 1+2+2
    }

    /**
     * 回归：分片预算必须按「上线帧字节」计量。
     * 含引号/反斜杠的正文按原始 UTF-8 切会漏算转义，导致帧超过 CHUNK_LIMIT。
     */
    @Test
    fun `planChunks 每片上线帧不超 CHUNK_LIMIT`() {
        val id = "bb-1765123456-abcd"
        val bodies = listOf(
            // 含引号 / 反斜杠 / 换行的正文（转义后膨胀）
            "值\"带引号\\反斜杠\n换行".repeat(1200),
            // 纯中文 + 换行
            "中文内容".repeat(3000) + "\n" + "第二行".repeat(3000),
            // emoji（4 字节 + 代理对不切断）
            "字😀".repeat(6000),
            "a".repeat(60000),
        )
        for (body in bodies) {
            val split = BackupProtocol.planChunks(id, body)
            assertTrue("应切出多片", split.total > 1)
            assertEquals("分片必须可无损重组", body, BackupProtocol.joinChunks(split.chunks))
            for (i in 0 until split.total) {
                val frame = BackupProtocol.chunkMessage(id, i, split.total, split.chunks[i])
                val bytes = BackupProtocol.byteLength(frame)
                assertTrue(
                    "第 $i 片帧 $bytes 字节 > CHUNK_LIMIT ${BackupProtocol.CHUNK_LIMIT}",
                    bytes <= BackupProtocol.CHUNK_LIMIT,
                )
            }
        }
    }

    /**
     * 回归（生产路径）：`doRestore` 用 `planChunks(txId, json)`（crc 缺省 null）切片，
     * 而 `sendChunkWithRetry` 实际发送带 `crcHex(data)` 的 `chunkMessage`。
     * planChunks 必须为 crc 预留，否则生产帧会超出 CHUNK_LIMIT。
     */
    @Test
    fun `planChunks 为 crc 预留后带 crc 帧仍不超 CHUNK_LIMIT`() {
        val id = "bb-1765123456-abcd"
        val bodies = listOf(
            "值\"带引号\\反斜杠\n换行".repeat(1200),
            "中文内容".repeat(3000) + "\n" + "第二行".repeat(3000),
            "字😀".repeat(6000),
            "a".repeat(60000),
        )
        for (body in bodies) {
            // 与 BackupViewModel.doRestore 一致：不传 crc
            val split = BackupProtocol.planChunks(id, body)
            assertTrue(split.total > 1)
            for (i in 0 until split.total) {
                // 与 BackupViewModel.sendChunkWithRetry 一致：带 crcHex(data)
                val frame = BackupProtocol.chunkMessage(
                    id, i, split.total, split.chunks[i],
                    BackupProtocol.crcHex(split.chunks[i]),
                )
                val bytes = BackupProtocol.byteLength(frame)
                assertTrue(
                    "第 $i 片带 crc 帧 $bytes 字节 > CHUNK_LIMIT ${BackupProtocol.CHUNK_LIMIT}",
                    bytes <= BackupProtocol.CHUNK_LIMIT,
                )
            }
        }
    }

    /** 回归：ack 丢失导致发送端重发同一 seq，接收端不得判 BAD_SEQ 中止整单。 */
    @Test
    fun `重复 seq 视为 ack 丢失重发并补 ack 不中止`() {
        // 正文要够大以切出多片，才能验证「重发后仍能继续按序收齐」
        val text = "0123456789".repeat(12000)
        val sp = BackupProtocol.splitChunks(text, 8192)
        assertTrue("应切出多片", sp.total > 1)
        val session = BackupProtocol.ChunkSession()
        val id = "bk-retry"

        // seq=0 收下后，发送端未收到 ack → 重发 seq=0
        val first = BackupProtocol.acceptChunk(
            session,
            msg(BackupProtocol.chunkMessage(id, 0, sp.total, sp.chunks[0])),
        )
        assertTrue("首片应为 Partial，实际 $first", first is BackupProtocol.AcceptResult.Partial)

        val dup = BackupProtocol.acceptChunk(
            session,
            msg(BackupProtocol.chunkMessage(id, 0, sp.total, sp.chunks[0])),
        )
        assertTrue("重发不得判 Bad", dup !is BackupProtocol.AcceptResult.Bad)
        assertTrue(dup is BackupProtocol.AcceptResult.Partial)
        assertEquals(1, (dup as BackupProtocol.AcceptResult.Partial).received)

        // 后续片按序补齐 → 正常收齐
        for (i in 1 until sp.total) {
            val r = BackupProtocol.acceptChunk(
                session,
                msg(BackupProtocol.chunkMessage(id, i, sp.total, sp.chunks[i])),
            )
            if (i < sp.total - 1) {
                assertTrue(r is BackupProtocol.AcceptResult.Partial)
            } else {
                assertTrue(r is BackupProtocol.AcceptResult.Done)
                assertEquals(text, (r as BackupProtocol.AcceptResult.Done).text)
            }
        }
    }

    @Test
    fun `快照构造与校验给出明确 reason`() {
        val snap = BackupProtocol.buildSnapshot(
            appVersion = "0.3.0",
            deviceProfile = "band10",
            kv = mapOf("home" to "grid"),
            notes = listOf(mapOf("name" to "工作备忘", "text" to "正文")),
            lyrics = listOf(mapOf("name" to "晴天", "text" to "歌词")),
        )
        assertEquals("bandbox-backup", snap.getAsJsonPrimitive("schema").asString)
        assertEquals(1, snap.getAsJsonPrimitive("schemaVersion").asInt)
        val ok = BackupProtocol.validateSnapshot(snap)
        assertTrue(ok is BackupProtocol.Validation.Ok)

        fun bad(obj: Any?): String {
            val v = BackupProtocol.validateSnapshot(obj)
            assertTrue(v is BackupProtocol.Validation.Fail)
            return (v as BackupProtocol.Validation.Fail).reason
        }

        assertEquals(BackupProtocol.ERRORS.BAD_SNAPSHOT, bad(null))
        assertEquals(BackupProtocol.ERRORS.BAD_SCHEMA, bad(mapOf("schema" to "other")))
        val wrongVersion = copyOf(snap)
        wrongVersion.addProperty("schemaVersion", 2)
        assertEquals(BackupProtocol.ERRORS.BAD_SCHEMA_VERSION, bad(wrongVersion))
        val zeroVersion = copyOf(snap)
        zeroVersion.addProperty("schemaVersion", 0)
        assertEquals(BackupProtocol.ERRORS.BAD_SCHEMA_VERSION, bad(zeroVersion))
        val arrayKv = copyOf(snap)
        arrayKv.add("kv", com.google.gson.JsonParser.parseString("[]"))
        assertEquals(BackupProtocol.ERRORS.BAD_KV, bad(arrayKv))
        val objNotes = copyOf(snap)
        objNotes.add("notes", com.google.gson.JsonParser.parseString("{}"))
        assertEquals(BackupProtocol.ERRORS.BAD_NOTES, bad(objNotes))
        val strLyrics = copyOf(snap)
        strLyrics.add("lyrics", com.google.gson.JsonParser.parseString("\"x\""))
        assertEquals(BackupProtocol.ERRORS.BAD_LYRICS, bad(strLyrics))
        val badNote = copyOf(snap)
        badNote.add("notes", com.google.gson.JsonParser.parseString("[{\"name\":1,\"text\":\"x\"}]"))
        assertEquals(BackupProtocol.ERRORS.BAD_NOTES, bad(badNote))
        val missingText = copyOf(snap)
        missingText.add("lyrics", com.google.gson.JsonParser.parseString("[{\"name\":\"n\"}]"))
        assertEquals(BackupProtocol.ERRORS.BAD_LYRICS, bad(missingText))

        assertTrue(BackupProtocol.estimateBytes(kv = mapOf("a" to 1)) > 0)
        assertEquals(listOf("home"), BackupProtocol.kvKeys(mapOf("home" to 1)))

        val summary = BackupProtocol.summarize(snap)
        assertEquals(1, summary.getAsJsonPrimitive("notesCount").asInt)
        assertEquals(1, summary.getAsJsonPrimitive("lyricsCount").asInt)
        assertEquals("bandbox-backup", summary.getAsJsonPrimitive("schema").asString)
    }

    @Test
    fun `消息构造与 parse 往返保留字段`() {
        val ready = msg(BackupProtocol.backupReadyMessage("bk-1", listOf("home", "favApps"), 2, 3, 4096))
        assertEquals("backup_ready", ready.type)
        assertEquals("bk-1", ready.string("id"))
        assertEquals(2, ready.int("notesCount"))
        assertEquals(3, ready.int("lyricsCount"))
        assertEquals(4096, ready.int("estBytes"))

        val snapJson = BackupProtocol.snapshotJson(appVersion = "0.3.0", kv = mapOf("a" to 1))
        val meta = msg(BackupProtocol.backupMetaMessage("bk-1", snapJson, BackupProtocol.summarize(null)))
        assertEquals("backup_meta", meta.type)
        assertEquals(BackupProtocol.byteLength(snapJson), meta.int("totalBytes"))
        assertEquals(BackupProtocol.crcHex(snapJson), meta.string("crc"))

        val chunk = msg(BackupProtocol.chunkMessage("bk-1", 0, 2, "abc", "3610a686"))
        assertEquals("chunk", chunk.type)
        assertEquals(0, chunk.int("seq"))
        assertEquals(2, chunk.int("total"))
        assertEquals("abc", chunk.string("data"))
        assertEquals("3610a686", chunk.string("crc"))

        assertEquals("chunk_ack", msg(BackupProtocol.chunkAckMessage("bk-1", 0)).type)

        val done = msg(BackupProtocol.backupDoneMessage("bk-1", true, "bandbox_backup_1.json"))
        assertEquals("backup_done", done.type)
        assertTrue(done.bool("ok") == true)
        assertEquals("bandbox_backup_1.json", done.string("fileName"))

        val rm = msg(BackupProtocol.restoreMetaMessage("rs-1", snapJson, 1))
        assertEquals("restore_meta", rm.type)
        assertEquals(1, rm.int("schemaVersion"))
        assertEquals(BackupProtocol.crcHex(snapJson), rm.string("crc"))

        assertEquals("restore_accept", msg(BackupProtocol.restoreAcceptMessage("rs-1")).type)
        val staged = msg(BackupProtocol.restoreStagedMessage("rs-1", true))
        assertEquals("restore_staged", staged.type)
        assertTrue(staged.bool("ok") == true)

        val er = msg(BackupProtocol.errMessage("bk-1", BackupProtocol.ERRORS.CRC_MISMATCH))
        assertEquals("err", er.type)
        assertEquals("crc-mismatch", er.string("reason"))
    }

    @Test
    fun `解析拦截坏 JSON 错 app 错版本 缺字段 非法枚举`() {
        assertEquals(BackupProtocol.ERRORS.BAD_JSON, reason(""))
        assertEquals(BackupProtocol.ERRORS.BAD_JSON, reason("not json"))
        assertEquals(BackupProtocol.ERRORS.BAD_APP, reason("""{"app":"bandbox-lyrics","v":1,"type":"chunk"}"""))
        assertEquals(BackupProtocol.ERRORS.VERSION, reason("""{"app":"bandbox-backup","v":2,"type":"chunk"}"""))
        assertEquals(BackupProtocol.ERRORS.BAD_TYPE, reason("""{"app":"bandbox-backup","v":1}"""))
        assertEquals(BackupProtocol.ERRORS.BAD_TYPE, reason("""{"app":"bandbox-backup","v":1,"type":"nope"}"""))
    }

    @Test
    fun `分片会话 acceptChunk 顺序收齐与坏序列拦截`() {
        val text = "0123456789".repeat(2000)
        val sp = BackupProtocol.splitChunks(text, 4096)
        val session = BackupProtocol.ChunkSession()
        for (i in 0 until sp.total) {
            val m = msg(BackupProtocol.chunkMessage("s-1", i, sp.total, sp.chunks[i]))
            val r = BackupProtocol.acceptChunk(session, m)
            if (i < sp.total - 1) {
                assertTrue(r is BackupProtocol.AcceptResult.Partial)
                assertEquals(i + 1, (r as BackupProtocol.AcceptResult.Partial).received)
            } else {
                assertTrue(r is BackupProtocol.AcceptResult.Done)
                assertEquals(text, (r as BackupProtocol.AcceptResult.Done).text)
            }
        }

        val seqMsg = msg(BackupProtocol.chunkMessage("s-2", 1, 3, ""))
        val badSeq = BackupProtocol.acceptChunk(BackupProtocol.ChunkSession(), seqMsg)
        assertTrue(badSeq is BackupProtocol.AcceptResult.Bad)
        assertEquals(BackupProtocol.ERRORS.BAD_SEQ, (badSeq as BackupProtocol.AcceptResult.Bad).reason)

        val zeroTotal = msg(BackupProtocol.chunkMessage("s-3", 0, 0, ""))
        val zero = BackupProtocol.acceptChunk(BackupProtocol.ChunkSession(), zeroTotal)
        assertEquals(BackupProtocol.ERRORS.BAD_SEQ, (zero as BackupProtocol.AcceptResult.Bad).reason)
    }

    @Test
    fun `冷启动暂存标记文件契约`() {
        val raw = BackupProtocol.buildReadyFlag("rs-1", "054db544", 1765123456789L)
        val parsed = BackupProtocol.parseReadyFlag(raw)
        assertTrue(parsed is BackupProtocol.FlagResult.Ok)
        val flag = (parsed as BackupProtocol.FlagResult.Ok).flag
        assertEquals("rs-1", flag.id)
        assertEquals("054db544", flag.crc)
        assertEquals(1765123456789L, flag.stagedAt)

        assertTrue(BackupProtocol.parseReadyFlag("") is BackupProtocol.FlagResult.Fail)
        assertTrue(BackupProtocol.parseReadyFlag("{}") is BackupProtocol.FlagResult.Fail)
        assertTrue(BackupProtocol.parseReadyFlag(mapOf("id" to "", "crc" to "x", "stagedAt" to 1)) is BackupProtocol.FlagResult.Fail)
        assertTrue(BackupProtocol.parseReadyFlag(mapOf("id" to "a", "crc" to "x")) is BackupProtocol.FlagResult.Fail)
    }
}
