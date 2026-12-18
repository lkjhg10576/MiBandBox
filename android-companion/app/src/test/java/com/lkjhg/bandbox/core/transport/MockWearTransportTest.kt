package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mock「小米手环 10（模拟）」协议行为单测。
 *
 * 直接调用 [MockWearTransport.handle]，不依赖 Android framework。
 */
class MockWearTransportTest {

    private fun mock(): MockWearTransport = MockWearTransport(versionName = "0.2.0")

    private fun parse(reply: IncomingMessage): JsonObject =
        JsonParser.parseString(reply.json).asJsonObject

    private fun type(reply: IncomingMessage): String = parse(reply).get("type").asString

    private fun notePush(mock: MockWearTransport, id: String, title: String, conflict: String = "rename"): IncomingMessage {
        val json = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_NOTE)
            addProperty("v", 1)
            addProperty("type", "note_push")
            addProperty("id", id)
            addProperty("title", title)
            addProperty("body", "便签正文")
            addProperty("conflict", conflict)
        }
        return mock.handle(MockWearTransport.APP_NOTE, json.toString()).single()
    }

    private fun qrImport(mock: MockWearTransport, id: String, text: String): IncomingMessage {
        val json = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_QR)
            addProperty("v", 1)
            addProperty("type", "qr_import")
            addProperty("id", id)
            addProperty("text", text)
        }
        return mock.handle(MockWearTransport.APP_QR, json.toString()).single()
    }

    private fun otpListAccounts(mock: MockWearTransport): JsonArray {
        val json = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_OTP)
            addProperty("v", 1)
            addProperty("type", "list_accounts")
            addProperty("id", "ol-1")
        }
        val reply = mock.handle(MockWearTransport.APP_OTP, json.toString()).single()
        assertEquals("accounts", type(reply))
        return parse(reply).getAsJsonArray("accounts")
    }

    // ------------------------------------------------------------------
    // 便签 rename / overwrite
    // ------------------------------------------------------------------

    @Test
    fun noteRenameFirstSaveKeepsBaseName() {
        val reply = notePush(mock(), "n1", "便签")
        assertEquals("note_ack", type(reply))
        assertEquals("便签", parse(reply).get("name").asString)
        assertFalse(parse(reply).get("overwritten").asBoolean)
    }

    @Test
    fun noteRenameSecondSaveGetsSuffix2() {
        val mock = mock()
        notePush(mock, "n1", "便签")
        val reply = notePush(mock, "n2", "便签")
        assertEquals("便签 (2)", parse(reply).get("name").asString)
        assertFalse(parse(reply).get("overwritten").asBoolean)
    }

    @Test
    fun noteRenameThirdSaveGetsSuffix3() {
        val mock = mock()
        notePush(mock, "n1", "便签")
        notePush(mock, "n2", "便签")
        val reply = notePush(mock, "n3", "便签")
        assertEquals("便签 (3)", parse(reply).get("name").asString)
    }

    @Test
    fun noteOverwriteReportsOverwritten() {
        val mock = mock()
        notePush(mock, "n1", "备忘")
        val reply = notePush(mock, "n2", "备忘", conflict = "overwrite")
        assertEquals("备忘", parse(reply).get("name").asString)
        assertTrue(parse(reply).get("overwritten").asBoolean)
    }

    // ------------------------------------------------------------------
    // 二维码 duplicate
    // ------------------------------------------------------------------

    @Test
    fun qrFirstImportIsNotDuplicate() {
        val reply = qrImport(mock(), "q1", "https://example.com/a")
        assertEquals("qr_ack", type(reply))
        assertFalse(parse(reply).get("duplicate").asBoolean)
    }

    @Test
    fun qrSecondSameTextIsDuplicate() {
        val mock = mock()
        qrImport(mock, "q1", "https://example.com/a")
        val reply = qrImport(mock, "q2", "https://example.com/a")
        assertTrue(parse(reply).get("duplicate").asBoolean)
    }

    @Test
    fun qrThirdSameTextIsStillDuplicate() {
        val mock = mock()
        qrImport(mock, "q1", "https://example.com/a")
        qrImport(mock, "q2", "https://example.com/a")
        val reply = qrImport(mock, "q3", "https://example.com/a")
        assertTrue(parse(reply).get("duplicate").asBoolean)
    }

    // ------------------------------------------------------------------
    // OTP list_accounts
    // ------------------------------------------------------------------

    @Test
    fun otpListAccountsReturnsTwoSampleAccounts() {
        val accounts = otpListAccounts(mock())
        assertEquals(2, accounts.size())
    }

    @Test
    fun otpListAccountsContainsGitHubAccount() {
        val accounts = otpListAccounts(mock())
        val github = accounts[0].asJsonObject
        assertEquals("GitHub", github.get("issuer").asString)
        assertEquals("lkjhg10576", github.get("name").asString)
        assertEquals("JBSWY3DPEHPK3PXP", github.get("secret").asString)
        assertEquals("totp", github.get("type").asString)
        assertEquals("SHA1", github.get("algorithm").asString)
        assertEquals(6, github.get("digits").asInt)
        assertEquals(30, github.get("period").asInt)
        assertTrue(github.get("createdAt").asLong > 0L)
    }

    @Test
    fun otpListAccountsContainsGoogleAccount() {
        val accounts = otpListAccounts(mock())
        val google = accounts[1].asJsonObject
        assertEquals("Google", google.get("issuer").asString)
        assertEquals("bandbox", google.get("name").asString)
        assertEquals("KRSXG5CTMVRXEZLU", google.get("secret").asString)
    }

    @Test
    fun otpHelloReturnsPongWithAccountsAndTime() {
        val json = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_OTP)
            addProperty("v", 1)
            addProperty("type", "hello")
            addProperty("id", "oh-1")
            addProperty("time", 1_700_000_000L)
        }
        val reply = mock().handle(MockWearTransport.APP_OTP, json.toString()).single()
        val obj = parse(reply)
        assertEquals("pong", obj.get("type").asString)
        assertEquals("oh-1", obj.get("id").asString)
        assertEquals(2, obj.get("accountsCount").asInt)
        assertEquals(0, obj.get("timeOffsetSec").asInt)
        assertTrue(obj.get("time").asLong > 0L)
    }

    // ------------------------------------------------------------------
    // 歌词分片
    // ------------------------------------------------------------------

    @Test
    fun lyricsChunksReportProgressThenAck() {
        val mock = mock()
        val first = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_LYRICS)
            addProperty("v", 1)
            addProperty("type", "chunk")
            addProperty("id", "ly-1")
            addProperty("seq", 0)
            addProperty("total", 2)
            addProperty("title", "标题")
            addProperty("data", "第一片")
        }
        val firstReplies = mock.handle(MockWearTransport.APP_LYRICS, first.toString())
        assertEquals(1, firstReplies.size)
        assertEquals("progress", type(firstReplies[0]))
        assertEquals(1, parse(firstReplies[0]).get("received").asInt)
        assertEquals(2, parse(firstReplies[0]).get("total").asInt)

        val second = JsonObject().apply {
            addProperty("app", MockWearTransport.APP_LYRICS)
            addProperty("v", 1)
            addProperty("type", "chunk")
            addProperty("id", "ly-1")
            addProperty("seq", 1)
            addProperty("total", 2)
            addProperty("title", "标题")
            addProperty("data", "第二片")
        }
        val secondReplies = mock.handle(MockWearTransport.APP_LYRICS, second.toString())
        assertEquals(2, secondReplies.size)
        assertEquals("progress", type(secondReplies[0]))
        assertEquals(2, parse(secondReplies[0]).get("received").asInt)
        assertEquals("ack", type(secondReplies[1]))
        assertEquals("标题", parse(secondReplies[1]).get("name").asString)
    }

    // ------------------------------------------------------------------
    // 状态与容错
    // ------------------------------------------------------------------

    @Test
    fun startStopExposesMockDeviceAndRtt() {
        val mock = mock()
        runBlocking { mock.start() }
        assertEquals(ConnectionState.CONNECTED, mock.connection.value)
        assertEquals("小米手环 10（模拟）", mock.device.value?.name)
        assertEquals("0.2.0", mock.device.value?.versionName)
        assertEquals(42, mock.rttMs.value)

        mock.stop()
        assertEquals(ConnectionState.DISCONNECTED, mock.connection.value)
        assertNull(mock.device.value)
        assertNull(mock.rttMs.value)
    }

    @Test
    fun unknownAppOnlyLogsAndDoesNotCrash() {
        val replies = mock().handle(
            "bandbox-unknown",
            """{"app":"bandbox-unknown","v":1,"type":"mystery"}"""
        )
        assertTrue(replies.isEmpty())
    }

    @Test
    fun malformedJsonDoesNotCrash() {
        val replies = mock().handle(MockWearTransport.APP_OTP, "not-json")
        assertTrue(replies.isEmpty())
    }

    @Test
    fun launchAppRequiresConnectedAndRecordsUri() = runBlocking {
        val mock = MockWearTransport(versionName = "0.2.0", fixedLatencyMillis = 0L)
        val offline = mock.launchApp("/pages/home")
        assertFalse(offline.ok)
        assertEquals(TransportErrorText.NOT_CONNECTED, offline.error)
        assertEquals(0, mock.launchCount)

        mock.start()
        val online = mock.launchApp("/pages/home")
        assertTrue(online.ok)
        assertEquals(1, mock.launchCount)
        assertEquals("/pages/home", mock.lastLaunchedUri)
        mock.stop()
    }

    // ------------------------------------------------------------------
    // bandbox-feed（模拟通道）
    // ------------------------------------------------------------------

    private fun feedRequest(type: String, payload: String, id: String? = "fd-m1x2k3-a7f9"): String {
        val idPart = if (id == null) "" else "\"id\":\"$id\","
        return """{"app":"${MockWearTransport.APP_FEED}","v":1,"type":"$type",$idPart$payload}"""
    }

    @Test
    fun feedStockRequestReturnsCompliantFreshResponse() {
        val replies = mock().handle(
            MockWearTransport.APP_FEED,
            feedRequest("stock_req", "\"group\":\"cn\",\"force\":1"),
            atMillis = 1_700_000_000_000L,
        )
        assertEquals(1, replies.size)
        val reply = replies.single()
        assertEquals(MockWearTransport.APP_FEED, reply.app)
        assertTrue(FeedProtocol.withinLimit(reply.json))

        val check = FeedProtocol.validateStockRes(reply.json)
        assertTrue(check.ok)
        val res = check.res!!
        assertTrue(res.ok)
        assertFalse(res.cached)
        assertEquals("cn", res.group)
        assertEquals("mock", res.src)
        assertEquals("CN", res.tz)
        assertEquals(3, res.items.size)
        assertEquals("sh000001", res.items.first().code)
        assertEquals("上证指数", res.items.first().name)
        assertTrue(res.items.all { it.pct.matches(Regex("[+-]?\\d+\\.\\d{2}")) })
    }

    @Test
    fun feedStockGroupsCarryTheirOwnMarketTz() {
        val replies = mock().handle(
            MockWearTransport.APP_FEED,
            feedRequest("stock_req", "\"group\":\"us\",\"force\":0", id = "fd-us-1"),
            atMillis = 1_700_000_000_000L,
        )
        val res = FeedProtocol.validateStockRes(replies.single().json).res!!
        assertTrue(res.ok)
        assertEquals("us", res.group)
        assertEquals("US", res.tz)
        assertEquals(2, res.items.size)
        assertEquals("usDJI", res.items.first().code)

        val customReplies = mock().handle(
            MockWearTransport.APP_FEED,
            feedRequest("stock_req", "\"group\":\"custom\",\"force\":1", id = "fd-custom-1"),
            atMillis = 1_700_000_000_000L,
        )
        val customRes = FeedProtocol.validateStockRes(customReplies.single().json).res!!
        assertTrue(customRes.ok)
        assertEquals("1450.00", customRes.items[0].buy)
        assertEquals("100", customRes.items[0].shares)
        assertEquals("420.000", customRes.items[1].buy)
        assertEquals("200", customRes.items[1].shares)
    }

    @Test
    fun feedFxRequestReturnsUnitsAndInverseRates() {
        val replies = mock().handle(
            MockWearTransport.APP_FEED,
            feedRequest("fx_req", "\"base\":\"CNY\",\"force\":1", id = "fd-fx-4d5e"),
            atMillis = 1_700_000_000_000L,
        )
        assertEquals(1, replies.size)
        val reply = replies.single()
        assertTrue(FeedProtocol.withinLimit(reply.json))
        val check = FeedProtocol.validateFxRes(reply.json)
        assertTrue(check.ok)
        val res = check.res!!
        assertTrue(res.ok)
        assertFalse(res.cached)
        assertEquals("CNY", res.base)
        assertEquals("mock", res.src)
        assertEquals(5, res.items.size)

        val usd = res.items.first { it.code == "USD" }
        assertEquals("美元", usd.name)
        assertEquals(1, usd.u)
        val jpy = res.items.first { it.code == "JPY" }
        assertEquals(100, jpy.u)
        val krw = res.items.first { it.code == "KRW" }
        assertEquals(1000, krw.u)
        assertTrue(res.items.all { it.inv.toDouble() > 0 })
    }

    @Test
    fun feedInvalidRequestGetsBadRequestWithSameId() {
        val replies = mock().handle(
            MockWearTransport.APP_FEED,
            feedRequest("stock_req", "\"group\":\"global\",\"force\":1", id = "fd-bad"),
            atMillis = 1L,
        )
        val check = FeedProtocol.validateStockRes(replies.single().json)
        assertTrue(check.ok)
        val res = check.res!!
        assertFalse(res.ok)
        assertEquals("fd-bad", res.id)
        assertEquals(FeedProtocol.REASONS.BAD_REQUEST, res.reason)
    }

    @Test
    fun feedMissingIdAndUnknownTypeProduceNoReply() {
        assertTrue(
            mock().handle(
                MockWearTransport.APP_FEED,
                """{"app":"bandbox-feed","v":1,"type":"stock_req","group":"cn"}""",
            ).isEmpty(),
        )
        assertTrue(
            mock().handle(
                MockWearTransport.APP_FEED,
                """{"app":"bandbox-feed","v":1,"type":"hot_req","id":"fd-hot"}""",
            ).isEmpty(),
        )
    }
}
