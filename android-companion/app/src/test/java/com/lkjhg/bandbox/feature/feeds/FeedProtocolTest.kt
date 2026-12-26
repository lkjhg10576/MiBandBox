package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 信息流协议单测，向量照抄 `tools/test-feed-protocol.mjs`。
 * 共享 fixtures 在 `app/src/test/resources/feeds/`，Node 侧读同一批文件。
 * 纯 JVM，不触碰 android.* / Robolectric。
 */
class FeedProtocolTest {

    private fun fixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("feeds/$name")
        assertNotNull("缺少 fixture feeds/$name", stream)
        return stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }

    private fun frame(block: JsonObject.() -> Unit): String {
        val obj = JsonObject()
        obj.addProperty("app", FeedProtocol.APP_ID)
        obj.addProperty("v", FeedProtocol.VERSION)
        obj.block()
        return obj.toString()
    }

    private fun stockItem(
        code: String,
        name: String,
        price: String,
        pct: String,
    ): JsonObject = JsonObject().apply {
        addProperty("code", code)
        addProperty("name", name)
        addProperty("price", price)
        addProperty("pct", pct)
    }

    private fun fxItem(
        code: String,
        name: String,
        rate: String,
        inv: String,
        u: Int,
    ): JsonObject = JsonObject().apply {
        addProperty("code", code)
        addProperty("name", name)
        addProperty("rate", rate)
        addProperty("inv", inv)
        addProperty("u", u)
    }

    private fun defaultStockItems(): JsonArray = JsonArray().apply {
        add(stockItem("sh000001", "上证指数", "3629.10", "-0.65"))
    }

    private fun defaultFxItems(): JsonArray = JsonArray().apply {
        add(fxItem("USD", "美元", "0.14982", "6.6747", 1))
    }

    private fun stockResFrame(
        id: String = "fd-bad",
        okValue: Boolean = true,
        group: String = "cn",
        src: String = "tencent",
        tz: String = "CN",
        quoteAt: String = "12-11 16:14",
        fetchedAt: String = "12-13 20:05",
        cached: Boolean = false,
        items: JsonArray = defaultStockItems(),
        reason: String? = null,
        msg: String? = null,
    ): String = frame {
        addProperty("type", FeedProtocol.TYPES.STOCK_RES)
        addProperty("id", id)
        addProperty("ok", okValue)
        addProperty("group", group)
        addProperty("src", src)
        addProperty("tz", tz)
        addProperty("quoteAt", quoteAt)
        addProperty("fetchedAt", fetchedAt)
        addProperty("cached", cached)
        if (reason != null) addProperty("reason", reason)
        if (msg != null) addProperty("msg", msg)
        add("items", items)
    }

    private fun fxResFrame(
        id: String = "fd-fx-bad",
        okValue: Boolean = true,
        base: String = "CNY",
        src: String = "frankfurter",
        date: String = "2026-12-13",
        fetchedAt: String = "12-13 20:05",
        cached: Boolean = false,
        items: JsonArray = defaultFxItems(),
        reason: String? = null,
        msg: String? = null,
    ): String = frame {
        addProperty("type", FeedProtocol.TYPES.FX_RES)
        addProperty("id", id)
        addProperty("ok", okValue)
        addProperty("base", base)
        addProperty("src", src)
        addProperty("date", date)
        addProperty("fetchedAt", fetchedAt)
        addProperty("cached", cached)
        if (reason != null) addProperty("reason", reason)
        if (msg != null) addProperty("msg", msg)
        add("items", items)
    }

    @Test
    fun `constants match the frozen spec`() {
        assertEquals("bandbox-feed", FeedProtocol.APP_ID)
        assertEquals(1, FeedProtocol.VERSION)
        assertEquals("com.lkjhg.bandbox", FeedProtocol.TARGET_PKG)
        assertEquals(8192, FeedProtocol.MAX_FRAME_BYTES)
        assertEquals(8000, FeedProtocol.REQUEST_TIMEOUT_MS)
        assertEquals(40, FeedProtocol.MAX_MSG_CHARS)
        assertEquals(64, FeedProtocol.MAX_ID_CHARS)
        assertEquals(12, FeedProtocol.MAX_STOCK_ITEMS)
        assertEquals(12, FeedProtocol.MAX_FX_ITEMS)
        assertEquals(12, FeedProtocol.MAX_STOCK_NAME)
        assertEquals(12, FeedProtocol.MAX_FX_NAME)
        assertEquals(32, FeedProtocol.MAX_STOCK_CODE_CHARS)
        assertEquals(24, FeedProtocol.MAX_SRC_CHARS)
        assertEquals(24, FeedProtocol.MAX_NUMBER_CHARS)
        assertEquals("cn", FeedProtocol.DEFAULT_STOCK_GROUP)
        assertEquals("CNY", FeedProtocol.DEFAULT_FX_BASE)
        assertEquals("刷新中，请确保手机端在线...", FeedProtocol.WAITING_TEXT)
        assertEquals(listOf("cn", "hk", "us", "custom"), FeedProtocol.STOCK_GROUPS)
        assertEquals(listOf("CN", "HK", "US"), FeedProtocol.TZ_LIST)
        assertEquals(listOf(1, 100, 1000), FeedProtocol.FX_UNITS)
        assertEquals(13, FeedProtocol.REASON_LIST.size)
        assertEquals(13, FeedProtocol.REASON_TEXT.size)
        assertEquals("bad-request", FeedProtocol.REASONS.BAD_REQUEST)
        assertEquals("source-timeout", FeedProtocol.REASONS.SOURCE_TIMEOUT)
        assertEquals("phone-offline", FeedProtocol.REASONS.PHONE_OFFLINE)
        assertEquals("too-large", FeedProtocol.REASONS.TOO_LARGE)
        assertEquals("internal", FeedProtocol.REASONS.INTERNAL)
        assertEquals("stock_req", FeedProtocol.TYPES.STOCK_REQ)
        assertEquals("stock_res", FeedProtocol.TYPES.STOCK_RES)
        assertEquals("stock_push", FeedProtocol.TYPES.STOCK_PUSH)
        assertEquals("fx_req", FeedProtocol.TYPES.FX_REQ)
        assertEquals("fx_res", FeedProtocol.TYPES.FX_RES)
        assertEquals("fx_push", FeedProtocol.TYPES.FX_PUSH)
    }

    @Test
    fun `byteLength and truncateText keep surrogate pairs intact`() {
        assertEquals(3, FeedProtocol.byteLength("abc"))
        assertEquals(3, FeedProtocol.byteLength("中"))
        assertEquals(4, FeedProtocol.byteLength("😀"))
        assertEquals(0, FeedProtocol.byteLength(null))
        assertEquals("😀", FeedProtocol.truncateText("😀😀", 3))
        assertEquals("ab", FeedProtocol.truncateText("ab😀", 3))
        assertEquals("中文", FeedProtocol.truncateText("中文", 3))
        assertEquals("abcd", FeedProtocol.truncateText("abcdef", 4))
        assertEquals("", FeedProtocol.truncateText("abc", 0))
    }

    @Test
    fun `makeId and isValidId`() {
        val id = FeedProtocol.makeId()
        assertTrue(Regex("^fd-[0-9a-z]+-[0-9a-z]{4}$").matches(id))
        val pushId = FeedProtocol.makeId("fd-push")
        assertTrue(Regex("^fd-push-[0-9a-z]+-[0-9a-z]{4}$").matches(pushId))
        assertTrue(FeedProtocol.isValidId(id))
        assertFalse(FeedProtocol.isValidId(""))
        assertFalse(FeedProtocol.isValidId(null))
        assertFalse(FeedProtocol.isValidId("x".repeat(FeedProtocol.MAX_ID_CHARS + 1)))
    }

    @Test
    fun `request wire format is frozen`() {
        assertEquals(
            """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-t1","group":"cn","force":1}""",
            FeedProtocol.stockReqMessage(group = "CN", force = 1, id = "fd-t1"),
        )
        assertEquals(
            """{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-t2","base":"CNY","force":1}""",
            FeedProtocol.fxReqMessage(base = "cny", force = 1, id = "fd-t2"),
        )

        val stock = FeedProtocol.validateStockReq(
            FeedProtocol.stockReqMessage(group = "us", force = 1, id = "fd-t1"),
        )
        assertTrue(stock.ok)
        assertEquals("fd-t1", stock.id)
        assertEquals("us", stock.group)
        assertEquals(1, stock.force)

        val fx = FeedProtocol.validateFxReq(
            FeedProtocol.fxReqMessage(base = "usd", force = 0, id = "fd-t2"),
        )
        assertTrue(fx.ok)
        assertEquals("USD", fx.base)
        assertEquals(0, fx.force)

        assertEquals("cn", JsonParser.parseString(FeedProtocol.stockReqMessage(id = "fd-t3"))
            .asJsonObject.get("group").asString)
        assertEquals(0, JsonParser.parseString(FeedProtocol.stockReqMessage(id = "fd-t3"))
            .asJsonObject.get("force").asInt)
        assertEquals("CNY", JsonParser.parseString(FeedProtocol.fxReqMessage(id = "fd-t4"))
            .asJsonObject.get("base").asString)
    }

    @Test
    fun `request validation rejects bad fields`() {
        assertEquals(
            FeedProtocol.PARSE_ERRORS.MISSING_ID,
            FeedProtocol.validateStockReq(
                """{"app":"bandbox-feed","v":1,"type":"stock_req","group":"cn","force":1}""",
            ).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockReq(
                """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-x","group":"global","force":1}""",
            ).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockReq(
                """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-x","group":"cn","force":2}""",
            ).reason,
        )
        assertEquals(
            FeedProtocol.PARSE_ERRORS.BAD_TYPE,
            FeedProtocol.validateStockReq(
                """{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-x","base":"CNY","force":1}""",
            ).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateFxReq(
                """{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-y","base":"CNY1","force":0}""",
            ).reason,
        )
    }

    @Test
    fun `envelope errors and unknown types stay silent`() {
        assertEquals(FeedProtocol.PARSE_ERRORS.BAD_JSON, parseFailure("garbage{"))
        assertEquals(
            FeedProtocol.PARSE_ERRORS.BAD_APP,
            parseFailure("""{"app":"bandbox-qr","v":1,"type":"stock_req"}"""),
        )
        assertEquals(
            FeedProtocol.PARSE_ERRORS.VERSION,
            parseFailure("""{"app":"bandbox-feed","v":2,"type":"stock_req"}"""),
        )
        assertEquals(
            FeedProtocol.PARSE_ERRORS.BAD_TYPE,
            parseFailure("""{"app":"bandbox-feed","v":1}"""),
        )

        val future = FeedProtocol.parse(
            """{"app":"bandbox-feed","v":1,"type":"future_type","id":"fd-z"}""",
        )
        assertTrue(future is FeedProtocol.ParseResult.Success)
        assertFalse(FeedProtocol.isKnownType("future_type"))
        assertEquals("", FeedProtocol.typeKind("future_type"))
        assertTrue(FeedProtocol.isKnownType("hot_req"))
        assertEquals("fx", FeedProtocol.typeKind("fx_push"))
        assertTrue(FeedProtocol.isPushType("stock_push"))
        assertTrue(FeedProtocol.isResType("fx_res"))
        assertTrue(FeedProtocol.isRequestType("fx_req"))
        assertEquals(
            FeedProtocol.PARSE_ERRORS.BAD_TYPE,
            FeedProtocol.validateStockRes(
                """{"app":"bandbox-feed","v":1,"type":"future_type","id":"fd-z"}""",
            ).reason,
        )
    }

    private fun parseFailure(raw: String): String {
        val parsed = FeedProtocol.parse(raw)
        assertTrue(parsed is FeedProtocol.ParseResult.Failure)
        return (parsed as FeedProtocol.ParseResult.Failure).reason
    }

    @Test
    fun `stock_res fresh fixture`() {
        val checked = FeedProtocol.validateStockRes(fixture("stock_res_fresh.json"))
        assertTrue(checked.ok)
        val res = checked.res!!
        assertEquals(FeedProtocol.TYPES.STOCK_RES, res.type)
        assertEquals("fd-mk-1a2b", res.id)
        assertTrue(res.ok)
        assertEquals("cn", res.group)
        assertEquals("tencent", res.src)
        assertEquals("CN", res.tz)
        assertEquals("12-11 16:14", res.quoteAt)
        assertEquals("12-13 20:05", res.fetchedAt)
        assertFalse(res.cached)
        assertEquals(3, res.items.size)
        assertEquals(
            FeedProtocol.StockItem("sh000001", "上证指数", "3629.10", "-0.65"),
            res.items[0],
        )
        assertEquals(-1, FeedProtocol.pctSign(res.items[0].pct))
        assertEquals(1, FeedProtocol.pctSign(res.items[2].pct))
        assertEquals("20:05", FeedProtocol.updatedHm(res))
        assertFalse(FeedProtocol.isStockStale(res))
    }

    @Test
    fun `stock custom buy and shares fixture wire format and holding math`() {
        val checked = FeedProtocol.validateStockRes(fixture("stock_res_custom.json"))
        assertTrue(checked.ok)
        val res = checked.res!!
        assertEquals("custom", res.group)
        assertEquals(2, res.items.size)
        assertEquals("sh600519", res.items[0].code)
        assertEquals("1450.00", res.items[0].buy)
        assertEquals("100", res.items[0].shares)
        assertEquals("18.52", res.items[0].change)
        assertEquals("缺省 buy 不丢弃条目", "", res.items[1].buy)
        assertEquals("缺省 shares 不丢弃条目", "", res.items[1].shares)
        assertEquals("缺省 change 不丢弃条目", "", res.items[1].change)

        assertEquals("1450.00", FeedProtocol.normalizeBuy(" 1450.00 "))
        assertEquals("", FeedProtocol.normalizeBuy("abc"))
        assertEquals("", FeedProtocol.normalizeBuy("0"))
        assertEquals("", FeedProtocol.normalizeBuy("-1"))
        assertEquals("", FeedProtocol.normalizeBuy(null))

        assertEquals("100", FeedProtocol.normalizeShares(" 100 "))
        assertEquals("2.5", FeedProtocol.normalizeShares("2.5"))
        assertEquals("", FeedProtocol.normalizeShares("abc"))
        assertEquals("", FeedProtocol.normalizeShares("0"))
        assertEquals("", FeedProtocol.normalizeShares("-10"))
        assertEquals("", FeedProtocol.normalizeShares(null))

        assertEquals("18.52", FeedProtocol.normalizeChange(" 18.52 "))
        assertEquals("-2.000", FeedProtocol.normalizeChange(" -2.000 "))
        assertEquals("0.00", FeedProtocol.normalizeChange("0.00"))
        assertEquals("", FeedProtocol.normalizeChange("abc"))
        assertEquals("", FeedProtocol.normalizeChange(null))

        val wire = FeedProtocol.stockPushMessage(
            group = "custom",
            src = "tencent",
            tz = "CN",
            quoteAt = "12-11 16:14",
            fetchedAt = "12-13 20:05",
            items = listOf(
                FeedProtocol.StockItem("sh600519", "贵州茅台", "1500.00", "+1.25", "1450.00", "100", "18.52"),
                FeedProtocol.StockItem("hk00700", "腾讯控股", "400.000", "-0.50"),
            ),
        )
        assertNotNull(wire)
        val obj = JsonParser.parseString(wire!!).asJsonObject
        val items = obj.getAsJsonArray("items")
        assertEquals("1450.00", items[0].asJsonObject.get("buy").asString)
        assertEquals("100", items[0].asJsonObject.get("shares").asString)
        assertEquals("18.52", items[0].asJsonObject.get("change").asString)
        assertFalse("未设置买入价不输出 buy 字段", items[1].asJsonObject.has("buy"))
        assertFalse("未设置股数不输出 shares 字段", items[1].asJsonObject.has("shares"))
        assertFalse("缺失涨跌额不输出 change 字段", items[1].asJsonObject.has("change"))
        val wireRes = FeedProtocol.validateStockRes(wire).res!!
        assertEquals("1450.00", wireRes.items[0].buy)
        assertEquals("100", wireRes.items[0].shares)
        assertEquals("18.52", wireRes.items[0].change)
        assertEquals("", wireRes.items[1].buy)
        assertEquals("", wireRes.items[1].shares)
        assertEquals("", wireRes.items[1].change)

        val win = FeedProtocol.computeStockHolding(wireRes.items[0])
        assertEquals("1450.00", win.buy)
        assertEquals("100", win.shares)
        assertEquals("145000.00", win.buyTotal)
        assertEquals("150000.00", win.curTotal)
        assertEquals("赚 +5000.00", win.pnlText)
        assertEquals(1, win.pnlSign)
        assertEquals("赚 +1852.00", win.todayPnlText)
        assertEquals(1, win.todayPnlSign)

        val lose = FeedProtocol.computeStockHolding(
            FeedProtocol.StockItem("hk00700", "腾讯控股", "400.000", "-0.50", "420.000", "200", "-2.000"),
        )
        assertEquals("84000.00", lose.buyTotal)
        assertEquals("80000.00", lose.curTotal)
        assertEquals("亏 -4000.00", lose.pnlText)
        assertEquals(-1, lose.pnlSign)
        assertEquals("亏 -400.00", lose.todayPnlText)
        assertEquals(-1, lose.todayPnlSign)

        val partial = FeedProtocol.computeStockHolding(
            FeedProtocol.StockItem("usAAPL", "苹果", "200.00", "+0.50", "", "10", "0.00"),
        )
        assertEquals("--", partial.buy)
        assertEquals("10", partial.shares)
        assertEquals("--", partial.buyTotal)
        assertEquals("2000.00", partial.curTotal)
        assertEquals("--", partial.pnlText)
        assertEquals(0, partial.pnlSign)
        assertEquals("持平 0.00", partial.todayPnlText)
        assertEquals(0, partial.todayPnlSign)

        val missingChange = FeedProtocol.computeStockHolding(
            FeedProtocol.StockItem("usAAPL", "苹果", "200.00", "+0.50", "190.00", "10"),
        )
        assertEquals("--", missingChange.todayPnlText)
        assertEquals(0, missingChange.todayPnlSign)
    }

    @Test
    fun `stock_res cached and error fixtures`() {
        val cached = FeedProtocol.validateStockRes(fixture("stock_res_cached.json")).res!!
        assertTrue(cached.ok)
        assertTrue(cached.cached)
        assertEquals("hk", cached.group)
        assertEquals("HK", cached.tz)
        assertTrue(FeedProtocol.isStockStale(cached))
        assertEquals("19:35", FeedProtocol.updatedHm(cached))

        val failed = FeedProtocol.validateStockRes(fixture("stock_res_error.json")).res!!
        assertFalse(failed.ok)
        assertEquals("us", failed.group)
        assertEquals(FeedProtocol.REASONS.SOURCE_TIMEOUT, failed.reason)
        assertEquals("行情源超时，已回退缓存", failed.msg)
        assertTrue(failed.items.isEmpty())
        assertTrue(FeedProtocol.isStockStale(failed))
        assertTrue(FeedProtocol.isStockStale(failed, requestFailed = true))
        assertEquals("数据源响应超时", FeedProtocol.reasonText(failed.reason))
    }

    @Test
    fun `stock_push fixture is accepted without id pairing`() {
        val res = FeedProtocol.validateStockRes(fixture("stock_push.json")).res!!
        assertEquals(FeedProtocol.TYPES.STOCK_PUSH, res.type)
        assertTrue(Regex("^fd-push-.*").matches(res.id))
        assertTrue(res.ok)
        assertEquals("us", res.group)
        assertEquals("eastmoney", res.src)
        assertEquals("+1.09", res.items[1].pct)
        assertFalse(FeedProtocol.isStockStale(res))
    }

    @Test
    fun `stock_res normalization drops bad items and caps at 12`() {
        val items = JsonArray()
        items.add(stockItem("bad0", "坏", "1.0", "abc"))
        items.add(stockItem("sh000001", "长".repeat(20), "1.00", "1.2%"))
        items.add(stockItem("sh000002", "条目二", "2.00", "-0.30"))
        for (i in 0 until 12) {
            items.add(stockItem("sh9$i", "补$i", "3.0", "0"))
        }
        val res = FeedProtocol.validateStockRes(stockResFrame(id = "fd-norm", items = items)).res!!
        assertTrue(res.ok)
        assertEquals(12, res.items.size)
        assertEquals("长".repeat(12), res.items[0].name)
        assertEquals("+1.20", res.items[0].pct)
        assertEquals("-0.30", res.items[1].pct)
        assertEquals("0.00", res.items[2].pct)
    }

    @Test
    fun `stock_res rejects malformed fields and empty payload`() {
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockRes(stockResFrame(tz = "JP")).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockRes(stockResFrame(quoteAt = "12-11 16:4")).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockRes(stockResFrame(src = "")).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockRes(
                frame {
                    addProperty("type", FeedProtocol.TYPES.STOCK_RES)
                    addProperty("id", "fd-bad")
                    addProperty("ok", "yes")
                    addProperty("group", "cn")
                    addProperty("src", "tencent")
                    addProperty("tz", "CN")
                    addProperty("quoteAt", "12-11 16:14")
                    addProperty("fetchedAt", "12-13 20:05")
                    addProperty("cached", false)
                    add("items", defaultStockItems())
                },
            ).reason,
        )
        // ok=false 必须带 reason
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateStockRes(
                frame {
                    addProperty("type", FeedProtocol.TYPES.STOCK_RES)
                    addProperty("id", "fd-nr")
                    addProperty("ok", false)
                    addProperty("group", "cn")
                    addProperty("cached", false)
                },
            ).reason,
        )

        val empty = FeedProtocol.validateStockRes(stockResFrame(items = JsonArray()))
        assertTrue(empty.ok)
        assertFalse(empty.res!!.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_ERROR, empty.res!!.reason)
        assertEquals("暂无行情数据", empty.res!!.msg)

        // 线格式的数值字段必须是 JSON string；数字型 price 整条丢弃
        val numericItems = JsonArray()
        numericItems.add(
            JsonObject().apply {
                addProperty("code", "sh000001")
                addProperty("name", "上证指数")
                addProperty("price", 3629.1)
                addProperty("pct", "-0.65")
            },
        )
        val numeric = FeedProtocol.validateStockRes(stockResFrame(items = numericItems))
        assertTrue(numeric.ok)
        assertFalse(numeric.res!!.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_ERROR, numeric.res!!.reason)
    }

    @Test
    fun `reason normalization and msg truncation`() {
        val res = FeedProtocol.validateStockRes(
            stockResFrame(
                id = "fd-r",
                okValue = false,
                cached = true,
                reason = "future-reason",
                msg = "字".repeat(100),
            ),
        ).res!!
        assertEquals(FeedProtocol.REASONS.INTERNAL, res.reason)
        assertEquals(40, res.msg!!.length)
        assertTrue(res.cached)
        assertEquals("手机端内部错误", FeedProtocol.reasonText("future-reason"))
    }

    @Test
    fun `fx_res fresh fixture and display unit`() {
        val checked = FeedProtocol.validateFxRes(fixture("fx_res_fresh.json"))
        assertTrue(checked.ok)
        val res = checked.res!!
        assertTrue(res.ok)
        assertEquals("CNY", res.base)
        assertEquals("frankfurter", res.src)
        assertEquals("2026-12-13", res.date)
        assertEquals("12-13 20:05", res.fetchedAt)
        assertFalse(res.cached)
        assertEquals(3, res.items.size)
        assertEquals(FeedProtocol.FxItem("USD", "美元", "0.14982", "6.6747", 1), res.items[0])
        assertEquals(FeedProtocol.FxItem("JPY", "日元", "24.172", "0.041370", 100), res.items[1])
        assertEquals(FeedProtocol.FxItem("KRW", "韩元", "198.44", "0.005039", 1000), res.items[2])
        assertEquals("4.1370", FeedProtocol.formatFxValue("0.041370", 100))
        assertEquals("6.6747", FeedProtocol.formatFxValue("6.6747", 1))
        assertEquals("5.0390", FeedProtocol.formatFxValue("0.005039", 1000))
        assertEquals(1, FeedProtocol.fxDisplayUnit(1.0))
        assertEquals(100, FeedProtocol.fxDisplayUnit(0.99))
        assertEquals(1000, FeedProtocol.fxDisplayUnit(0.009))
        assertEquals("20:05", FeedProtocol.updatedHm(res))
        assertFalse(FeedProtocol.isFxStale(res, "2026-12-13"))
        // date 不参与 stale：Frankfurter 在 UTC 0 点翻篇，北京 00:00–08:00 的新鲜帧仍是 cached=false
        assertFalse(FeedProtocol.isFxStale(res, "2026-12-14"))
        assertFalse(FeedProtocol.isFxStale(res, "2026-12-20"))
        assertTrue(FeedProtocol.isFxStale(res, "2026-12-13", requestFailed = true))
    }

    @Test
    fun `fx_res cached and error fixtures`() {
        val cached = FeedProtocol.validateFxRes(fixture("fx_res_cached.json")).res!!
        assertTrue(cached.ok)
        assertTrue(cached.cached)
        assertEquals("2026-12-12", cached.date)
        assertTrue(FeedProtocol.isFxStale(cached, "2026-12-12"))

        val failed = FeedProtocol.validateFxRes(fixture("fx_res_error.json")).res!!
        assertFalse(failed.ok)
        assertEquals(FeedProtocol.REASONS.PHONE_OFFLINE, failed.reason)
        assertEquals("手机当前无网络", failed.msg)
        assertEquals("CNY", failed.base)
        assertTrue(failed.items.isEmpty())
        assertTrue(FeedProtocol.isFxStale(failed, "2026-12-13"))
        assertEquals("手机当前无网络", FeedProtocol.reasonText(failed.reason))
    }

    @Test
    fun `fx_push fixture and generated push id`() {
        val res = FeedProtocol.validateFxRes(fixture("fx_push.json")).res!!
        assertEquals(FeedProtocol.TYPES.FX_PUSH, res.type)
        assertTrue(Regex("^fd-push-.*").matches(res.id))
        assertEquals("frankfurter-cfets", res.src)
        assertEquals(1, res.items[0].u)
        assertFalse(FeedProtocol.isFxStale(res, "2026-12-13"))
        assertFalse(FeedProtocol.isFxStale(res, "2026-12-16")) // date 不参与 stale
        assertTrue(FeedProtocol.isFxStale(res, "2026-12-13", requestFailed = true))

        val generated = FeedProtocol.fxPushMessage(
            src = "frankfurter",
            date = "2026-12-13",
            fetchedAt = "12-13 20:05",
            items = listOf(FeedProtocol.FxItem("USD", "美元", "0.14982", "6.6747", 1)),
        )
        assertNotNull(generated)
        val obj = JsonParser.parseString(generated!!).asJsonObject
        assertTrue(Regex("^fd-push-[0-9a-z]+-[0-9a-z]{4}$").matches(obj.get("id").asString))
    }

    @Test
    fun `fx_res normalization upper-cases codes and derives u from inv`() {
        val items = JsonArray()
        items.add(fxItem("jpy", "日元", "24.172", "0.041370", 1))
        items.add(fxItem("Z1", "坏币", "1.0", "1.0", 1))
        items.add(fxItem("EUR", "欧元", "0", "0.1", 1))
        items.add(fxItem("GBP", "英镑", "1.1", "-0.9", 1))
        items.add(fxItem("usd", "美元", "0.14982", "6.6747", 9))
        val res = FeedProtocol.validateFxRes(fxResFrame(base = "cny", items = items)).res!!
        assertEquals("CNY", res.base)
        assertEquals(2, res.items.size)
        assertEquals(FeedProtocol.FxItem("JPY", "日元", "24.172", "0.041370", 100), res.items[0])
        assertEquals(FeedProtocol.FxItem("USD", "美元", "0.14982", "6.6747", 1), res.items[1])
    }

    @Test
    fun `fx_res rejects malformed fields and empty payload`() {
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateFxRes(fxResFrame(date = "2026-02-30")).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateFxRes(fxResFrame(base = "CNY1")).reason,
        )
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateFxRes(fxResFrame(fetchedAt = "12-13 20:5")).reason,
        )
        // ok=false 必须带 reason
        assertEquals(
            FeedProtocol.REASONS.BAD_REQUEST,
            FeedProtocol.validateFxRes(
                frame {
                    addProperty("type", FeedProtocol.TYPES.FX_RES)
                    addProperty("id", "fd-fx-nr")
                    addProperty("ok", false)
                    addProperty("base", "CNY")
                    addProperty("cached", false)
                },
            ).reason,
        )
        val empty = FeedProtocol.validateFxRes(fxResFrame(items = JsonArray()))
        assertTrue(empty.ok)
        assertFalse(empty.res!!.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_ERROR, empty.res!!.reason)
        assertEquals("暂无汇率数据", empty.res!!.msg)
    }

    @Test
    fun `pct time and date helpers`() {
        assertEquals("+0.82", FeedProtocol.formatPct(0.824))
        assertEquals("-1.04", FeedProtocol.formatPct(-1.036))
        assertEquals("0.00", FeedProtocol.formatPct(0.0))
        assertEquals("+0.82", FeedProtocol.normalizePct("0.82"))
        assertEquals("-0.30", FeedProtocol.normalizePct("-0.3"))
        assertEquals("+1.20", FeedProtocol.normalizePct("1.2%"))
        assertEquals("", FeedProtocol.normalizePct("abc"))
        assertEquals(0, FeedProtocol.pctSign("+0.00"))
        assertEquals(-1, FeedProtocol.pctSign("-0.01"))
        assertTrue(FeedProtocol.isShortTime("12-11 16:14"))
        assertTrue(FeedProtocol.isShortTime("02-29 23:59"))
        assertFalse(FeedProtocol.isShortTime("02-30 00:00"))
        assertFalse(FeedProtocol.isShortTime("12-11 24:00"))
        assertFalse(FeedProtocol.isShortTime("12-11 16:4"))
        assertTrue(FeedProtocol.isIsoDate("2024-02-29"))
        assertFalse(FeedProtocol.isIsoDate("2026-02-29"))
        assertFalse(FeedProtocol.isIsoDate("2026-13-01"))
        assertTrue(FeedProtocol.isIsoDate("2026-12-13"))

        val cal = Calendar.getInstance()
        cal.set(2026, 11, 13, 20, 5, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val date = cal.time
        assertEquals("12-13 20:05", FeedProtocol.formatShortTime(date))
        assertEquals("2026-12-13", FeedProtocol.formatIsoDate(date))
    }

    @Test
    fun `trimToLimit drops items and keeps the 8192 byte ceiling`() {
        val small = FeedProtocol.stockReqMessage(id = "fd-small", group = "cn", force = 1)
        val untouched = FeedProtocol.trimToLimit(small)
        assertTrue(untouched.ok)
        assertEquals(small, untouched.json)
        assertEquals(0, untouched.dropped)
        assertEquals(FeedProtocol.byteLength(small), untouched.bytes)

        val items = JsonArray()
        for (i in 0 until 60) {
            items.add(stockItem("sh000001", "长".repeat(300), "3629.10", "-0.65"))
        }
        val big = stockResFrame(id = "fd-big", items = items)
        assertTrue(FeedProtocol.byteLength(big) > FeedProtocol.MAX_FRAME_BYTES)
        assertFalse(FeedProtocol.withinLimit(big))
        val trimmed = FeedProtocol.trimToLimit(big)
        assertTrue(trimmed.ok)
        assertTrue(trimmed.bytes <= FeedProtocol.MAX_FRAME_BYTES)
        assertTrue(trimmed.dropped > 0)
        val parsed = JsonParser.parseString(trimmed.json!!).asJsonObject
        val remaining = parsed.getAsJsonArray("items").size()
        assertTrue(remaining < 60)
        assertEquals(60 - remaining, trimmed.dropped)

        val longMsg = stockResFrame(
            id = "fd-msg",
            okValue = false,
            items = JsonArray(),
            reason = "internal",
            msg = "字".repeat(4000),
        )
        val msgTrimmed = FeedProtocol.trimToLimit(longMsg)
        assertTrue(msgTrimmed.ok)
        val msg = JsonParser.parseString(msgTrimmed.json!!).asJsonObject.get("msg").asString
        assertTrue(msg.length <= FeedProtocol.MAX_MSG_CHARS)

        assertEquals(FeedProtocol.PARSE_ERRORS.BAD_JSON, FeedProtocol.trimToLimit("garbage{").reason)
        assertEquals(FeedProtocol.PARSE_ERRORS.BAD_JSON, FeedProtocol.trimToLimit("[]").reason)
    }

    @Test
    fun `constructors respect empty input and size ceiling`() {
        assertNull(FeedProtocol.stockResMessage(id = "fd-empty", items = emptyList()))
        assertNull(FeedProtocol.fxResMessage(id = "fd-empty", items = emptyList()))

        val longItems = ArrayList<FeedProtocol.StockItem>()
        for (i in 0 until 12) {
            longItems.add(FeedProtocol.StockItem("sh$i", "指数".repeat(20), "3629.10", "+1.00"))
        }
        val push = FeedProtocol.stockPushMessage(
            group = "cn",
            src = "tencent",
            tz = "CN",
            quoteAt = "12-11 16:14",
            fetchedAt = "12-13 20:05",
            items = longItems,
        )
        assertNotNull(push)
        assertTrue(FeedProtocol.byteLength(push!!) <= FeedProtocol.MAX_FRAME_BYTES)
        val res = FeedProtocol.validateStockRes(push).res!!
        assertTrue(res.ok)
        assertEquals(12, res.items.size)
        assertEquals("指数".repeat(6), res.items[0].name)

        val err = FeedProtocol.stockResMessage(
            id = "fd-err",
            ok = false,
            reason = "source-error",
            msg = "坏".repeat(80),
        )
        assertNotNull(err)
        val obj = JsonParser.parseString(err!!).asJsonObject
        assertEquals(FeedProtocol.MAX_MSG_CHARS, obj.get("msg").asString.length)
        assertFalse(obj.get("cached").asBoolean)
    }

    @Test
    fun `message omits null values and generic encode works`() {
        val msg = FeedProtocol.message("x", linkedMapOf("a" to 1, "b" to null))
        assertFalse(msg.containsKey("b"))
        assertEquals(1, msg["a"] as Int)
        assertEquals(
            """{"app":"bandbox-feed","v":1,"type":"future_type","id":"fd-f"}""",
            FeedProtocol.encode("future_type", linkedMapOf("id" to "fd-f")),
        )
    }
}