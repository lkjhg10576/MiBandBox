package com.lkjhg.bandbox.feature.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二维码协议单测，向量照抄 `plugin/bandbox-helper/test/qr-protocol.test.mjs`。
 * 纯 JVM：只依赖 JUnit4 + Gson + JDK 标准库。
 */
class QrProtocolTest {

    private fun success(json: String): QrProtocol.QrMessage {
        val parsed = QrProtocol.parse(json)
        assertTrue("应解析成功：$json", parsed is QrProtocol.ParseResult.Success)
        return (parsed as QrProtocol.ParseResult.Success).msg
    }

    private fun failure(json: String?): String {
        val parsed = QrProtocol.parse(json)
        assertTrue(parsed is QrProtocol.ParseResult.Failure)
        return (parsed as QrProtocol.ParseResult.Failure).reason
    }

    @Test
    fun `encode qr_import roundtrip`() {
        val json = QrProtocol.encode("qr_import", mapOf("id" to "qi-1", "text" to "https://example.com"))
        val msg = success(json)
        assertEquals(QrProtocol.APP_ID, msg.app)
        assertEquals(QrProtocol.VERSION, msg.v)
        assertEquals("qr_import", msg.type)
        assertEquals("qi-1", msg.id)
        assertEquals("https://example.com", msg.text)
    }

    @Test
    fun `qrImportMessage fields and auto id`() {
        val msg = success(QrProtocol.qrImportMessage("hello", "qi-9"))
        assertEquals("qr_import", msg.type)
        assertEquals("qi-9", msg.id)
        assertEquals("hello", msg.text)
        assertTrue(msg.ts != null && msg.ts!! > 0L)

        val auto = success(QrProtocol.qrImportMessage("hello"))
        assertTrue("未指定 id 应自动生成", !auto.id.isNullOrEmpty())
        assertTrue("默认 id 前缀应为 qi-，实际：${auto.id}", auto.id!!.startsWith("qi-"))
    }

    @Test
    fun `qrAckMessage and qrErrMessage fields and defaults`() {
        val ack = success(QrProtocol.qrAckMessage("qi-2", true))
        assertEquals("qr_ack", ack.type)
        assertEquals("qi-2", ack.id)
        assertEquals(true, ack.ok)
        assertEquals(true, ack.duplicate)

        val noDup = success(QrProtocol.qrAckMessage("qi-3", false))
        assertEquals(false, noDup.duplicate)

        val err = success(QrProtocol.qrErrMessage("qi-4", "too-large"))
        assertEquals("qr_err", err.type)
        assertEquals("qi-4", err.id)
        assertEquals("too-large", err.reason)

        val errDefault = success(QrProtocol.qrErrMessage(null, null))
        assertEquals("", errDefault.id)
        assertEquals(QrProtocol.ERRORS.WRITE_FAILED, errDefault.reason)
    }

    @Test
    fun `parse rejects malformed and foreign messages`() {
        assertEquals(QrProtocol.ERRORS.BAD_JSON, failure("garbage"))
        assertEquals(QrProtocol.ERRORS.BAD_JSON, failure(""))
        assertEquals(QrProtocol.ERRORS.BAD_JSON, failure(null))
        assertEquals(QrProtocol.ERRORS.BAD_JSON, failure("[]"))
        assertEquals(QrProtocol.ERRORS.BAD_APP, failure("{\"app\":\"bandbox-lyrics\",\"v\":1,\"type\":\"hello\"}"))
        assertEquals(QrProtocol.ERRORS.BAD_APP, failure("{\"app\":\"bandbox-otp\",\"v\":1,\"type\":\"hello\"}"))
        assertEquals(QrProtocol.ERRORS.VERSION, failure("{\"app\":\"bandbox-qr\",\"v\":2,\"type\":\"qr_import\"}"))
        assertEquals(QrProtocol.ERRORS.BAD_TYPE, failure("{\"app\":\"bandbox-qr\",\"v\":1}"))
    }

    @Test
    fun `byteLength counts utf8 bytes`() {
        assertEquals(0, QrProtocol.byteLength(""))
        assertEquals(3, QrProtocol.byteLength("abc"))
        assertEquals(6, QrProtocol.byteLength("中文"))
        assertEquals(4, QrProtocol.byteLength("😀"))
        assertEquals(8, QrProtocol.byteLength("a中😀"))
        assertEquals(0, QrProtocol.byteLength(null))
    }

    @Test
    fun `describeReply distinguishes saved and duplicate`() {
        val fresh = QrProtocol.describeReply(
            QrProtocol.QrMessage(QrProtocol.APP_ID, QrProtocol.VERSION, "qr_ack", duplicate = false)
        )
        assertEquals("sent", fresh.state)
        assertEquals("手环已保存，可在「我的收藏」查看", fresh.text)

        val dup = QrProtocol.describeReply(
            QrProtocol.QrMessage(QrProtocol.APP_ID, QrProtocol.VERSION, "qr_ack", duplicate = true)
        )
        assertEquals("sent", dup.state)
        assertEquals("手环已收藏过该内容", dup.text)

        val err = QrProtocol.describeReply(
            QrProtocol.QrMessage(QrProtocol.APP_ID, QrProtocol.VERSION, "qr_err", reason = "too-large")
        )
        assertEquals("failed", err.state)
        assertEquals(QrProtocol.ERROR_TEXT["too-large"], err.text)

        val unknown = QrProtocol.describeReply(
            QrProtocol.QrMessage(QrProtocol.APP_ID, QrProtocol.VERSION, "qr_xxx")
        )
        assertEquals("unknown", unknown.state)
    }

    @Test
    fun `max text bytes is 512`() {
        assertEquals(512, QrProtocol.MAX_TEXT_BYTES)
    }

    @Test
    fun `encode keeps key order and does not escape html`() {
        val json = QrProtocol.encode(
            "qr_import",
            linkedMapOf("id" to "qi-1", "text" to "a<b>&c", "ts" to 1L),
        )
        assertTrue(json, json.startsWith("{\"app\":\"bandbox-qr\",\"v\":1,\"type\":\"qr_import\",\"id\":\"qi-1\",\"text\":"))
        assertFalse("不应转义 < > &：$json", json.contains("\\u003c") || json.contains("\\u003e") || json.contains("\\u0026"))
        assertTrue(json, json.contains("\"text\":\"a<b>&c\""))
        assertTrue(json, json.endsWith("\"ts\":1}"))
    }
}
