package com.lkjhg.bandbox.feature.feeds

/**
 * RSS dict-v1 编解码器与自适应 400 字节分页器。
 *
 * 规范（PLAN.md §3.1）：
 *   - 手机正文先按 Unicode 码点截到 [FeedProtocol.RSS_WATCH_MAX_CHARS]（2000 字）；
 *   - 每页同时尝试普通 UTF-8（raw）与 dict-v1 编码，选容纳更多原文的方案（相同用 raw）；
 *   - 单页编码内容含 JSON 转义后的字节数严格 ≤ pageBytes（默认 400）；
 *   - 单页解码后严格 ≤ maxChars（默认 240 Unicode 码点）；
 *   - 达到容量 94% 后优先在段落换行或句末标点处断句；
 *   - 绝不切开 UTF-16 代理对（Emoji）；
 *   - 若请求端不支持 dict-v1（dictVersion != 1），自动回退 raw 并按 raw 重新分页。
 */
object RssDictCodec {

    data class PaginatedArticle(
        val watchChars: Int,
        val truncated: Boolean,
        val dictVersion: Int,
        val pages: List<FeedProtocol.RssPageSlice>,
    )

    private data class Tables(
        val esc: Char,
        val singleEnc: Map<Char, Char>,
        val twoEnc: Map<Char, String>,
        val singleRev: Map<Char, Char>,
        val bmpRev: Map<Char, Char>,
        val pairRev: Map<String, Char>,
        val leadSet: Set<Char>,
        val reserved: Set<Char>,
    )

    private val tables: Tables by lazy { buildTables() }

    private fun buildTables(): Tables {
        val esc = RssDictV1Data.ESC
        val single = RssDictV1Data.SINGLE_MARKERS
        val leads = RssDictV1Data.LEAD_MARKERS
        val seconds = RssDictV1Data.SECOND_BYTES
        val chars = RssDictV1Data.CHARS
        val bmpChars = ArrayList<Char>(RssDictV1Data.BMP_COUNT)
        for (range in RssDictV1Data.BMP_RANGES) {
            for (cp in range[0]..range[1]) bmpChars.add(cp.toChar())
        }
        require(bmpChars.size == RssDictV1Data.BMP_COUNT) { "dict-v1 BMP count mismatch" }
        val total = single.length + bmpChars.size + RssDictV1Data.PAIR_COUNT
        require(chars.length == total && total == 1274) { "dict-v1 char count mismatch" }

        val singleEnc = HashMap<Char, Char>(single.length * 2)
        val twoEnc = HashMap<Char, String>((bmpChars.size + RssDictV1Data.PAIR_COUNT) * 2)
        val singleRev = HashMap<Char, Char>(single.length * 2)
        val bmpRev = HashMap<Char, Char>(bmpChars.size * 2)
        val pairRev = HashMap<String, Char>(RssDictV1Data.PAIR_COUNT * 2)
        val leadSet = HashSet<Char>(leads.length * 2)
        val reserved = HashSet<Char>((1 + single.length + leads.length + bmpChars.size) * 2)

        reserved.add(esc)
        for (i in single.indices) {
            val m = single[i]
            val ch = chars[i]
            reserved.add(m)
            singleEnc[ch] = m
            singleRev[m] = ch
        }
        for (l in leads) {
            reserved.add(l)
            leadSet.add(l)
        }
        for (i in bmpChars.indices) {
            val m = bmpChars[i]
            val ch = chars[single.length + i]
            reserved.add(m)
            twoEnc[ch] = m.toString()
            bmpRev[m] = ch
        }
        for (i in 0 until RssDictV1Data.PAIR_COUNT) {
            val lead = leads[i / seconds.length]
            val sec = seconds[i % seconds.length]
            val key = "$lead$sec"
            val ch = chars[single.length + bmpChars.size + i]
            twoEnc[ch] = key
            pairRev[key] = ch
        }
        return Tables(esc, singleEnc, twoEnc, singleRev, bmpRev, pairRev, leadSet, reserved)
    }

    fun dictVersion(): Int = RssDictV1Data.VERSION

    fun fingerprint(): String = RssDictV1Data.FINGERPRINT

    /** 编码一段文本为 dict-v1 字符串（无损可逆）。 */
    fun encode(raw: String): String {
        val t = tables
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (Character.isHighSurrogate(c) && i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                sb.append(c).append(raw[i + 1])
                i += 2
                continue
            }
            val s = t.singleEnc[c]
            if (s != null) {
                sb.append(s)
            } else {
                val pair = t.twoEnc[c]
                if (pair != null) {
                    sb.append(pair)
                } else if (t.reserved.contains(c)) {
                    sb.append(t.esc).append(c)
                } else {
                    sb.append(c)
                }
            }
            i++
        }
        return sb.toString()
    }

    /** 解码 dict-v1 字符串；遇到损坏/非法转义/未知标记返回 null（安全失败）。 */
    fun decode(enc: String, text: String): String? {
        if (enc == FeedProtocol.RSS_ENC_RAW) return text
        if (enc != FeedProtocol.RSS_ENC_DICT) return null
        val t = tables
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == t.esc) {
                if (i + 1 >= text.length) return null
                val next = text[i + 1]
                if (!t.reserved.contains(next)) return null
                sb.append(next)
                i += 2
                continue
            }
            val s = t.singleRev[c]
            if (s != null) {
                sb.append(s)
                i++
                continue
            }
            if (t.leadSet.contains(c)) {
                if (i + 1 >= text.length) return null
                val mapped = t.pairRev["$c${text[i + 1]}"] ?: return null
                sb.append(mapped)
                i += 2
                continue
            }
            val b = t.bmpRev[c]
            if (b != null) {
                sb.append(b)
                i++
                continue
            }
            if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                sb.append(c).append(text[i + 1])
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** 将字符串拆分为 Unicode 码点字符串切片，便于精确按码点偏移分页。 */
    private fun splitCodePoints(text: String, maxCodePoints: Int): Pair<List<String>, Boolean> {
        val out = ArrayList<String>(text.length.coerceAtMost(maxCodePoints + 1))
        var i = 0
        while (i < text.length && out.size < maxCodePoints) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            out.add(text.substring(i, i + len))
            i += len
        }
        val truncated = i < text.length
        return out to truncated
    }

    private fun encodedPieceFor(cp: String, useDict: Boolean): String {
        if (!useDict) return cp
        if (cp.length == 2) return cp
        val c = cp[0]
        val t = tables
        t.singleEnc[c]?.let { return it.toString() }
        t.twoEnc[c]?.let { return it }
        return if (t.reserved.contains(c)) "${t.esc}$c" else cp
    }

    private fun maxEnd(cps: List<String>, start: Int, useDict: Boolean, pageBytes: Int, maxChars: Int): Pair<Int, Int> {
        var idx = start
        var bytes = 0
        val limit = (start + maxChars).coerceAtMost(cps.size)
        while (idx < limit) {
            val piece = encodedPieceFor(cps[idx], useDict)
            val need = FeedProtocol.jsonContentBytes(piece)
            if (bytes + need > pageBytes) break
            bytes += need
            idx++
        }
        return idx to bytes
    }

    /**
     * 自适应分页：
     * - 仅截取前 [maxWatchChars] 个 Unicode 码点；
     * - 当 [clientDictVersion] == 1 时每页同时比较 raw 与 dict-v1，容纳更多原文者胜（平局 raw）；
     * - 否则全部用 raw 分页。
     */
    fun paginate(
        body: String,
        clientDictVersion: Int = FeedProtocol.RSS_DICT_VERSION,
        pageBytes: Int = FeedProtocol.RSS_PAGE_MAX_BYTES,
        maxChars: Int = FeedProtocol.RSS_PAGE_MAX_CHARS,
        maxWatchChars: Int = FeedProtocol.RSS_WATCH_MAX_CHARS,
    ): PaginatedArticle {
        val safePageBytes = pageBytes.coerceIn(120, FeedProtocol.RSS_PAGE_MAX_BYTES)
        val safeMaxChars = maxChars.coerceIn(1, FeedProtocol.RSS_PAGE_MAX_CHARS)
        val allowDict = clientDictVersion == RssDictV1Data.VERSION
        val (cps, truncated) = splitCodePoints(body, maxWatchChars)
        if (cps.isEmpty()) {
            return PaginatedArticle(0, false, if (allowDict) RssDictV1Data.VERSION else 0, emptyList())
        }

        val pages = ArrayList<FeedProtocol.RssPageSlice>()
        var pos = 0
        var pageNum = 1
        while (pos < cps.size) {
            val (rawEnd, rawBytes) = maxEnd(cps, pos, useDict = false, safePageBytes, safeMaxChars)
            val (dictEnd, dictBytes) = if (allowDict) {
                maxEnd(cps, pos, useDict = true, safePageBytes, safeMaxChars)
            } else {
                rawEnd to rawBytes
            }
            val useDict = allowDict && dictEnd > rawEnd
            var end = if (useDict) dictEnd else rawEnd
            val usedBytes = if (useDict) dictBytes else rawBytes

            // 保障极端情况下（单字符超预算）仍至少前进 1 个码点
            if (end <= pos) end = (pos + 1).coerceAtMost(cps.size)

            // 非末页且已达到容量的 94%：优先回退到段落换行，其次句末标点
            if (end < cps.size && end - pos > 1) {
                val snapped = snapBoundary(cps, pos, end, useDict, safePageBytes, safeMaxChars, usedBytes)
                if (snapped > pos) end = snapped
            }

            val sb = StringBuilder()
            for (k in pos until end) {
                sb.append(encodedPieceFor(cps[k], useDict))
            }
            pages.add(
                FeedProtocol.RssPageSlice(
                    page = pageNum++,
                    enc = if (useDict) FeedProtocol.RSS_ENC_DICT else FeedProtocol.RSS_ENC_RAW,
                    text = sb.toString(),
                    start = pos,
                    end = end,
                ),
            )
            pos = end
        }
        return PaginatedArticle(
            watchChars = cps.size,
            truncated = truncated,
            dictVersion = if (allowDict) RssDictV1Data.VERSION else 0,
            pages = pages,
        )
    }

    private fun snapBoundary(
        cps: List<String>,
        pos: Int,
        end: Int,
        useDict: Boolean,
        pageBytes: Int,
        maxChars: Int,
        usedBytes: Int,
    ): Int {
        val len = end - pos
        val byteCapped = usedBytes >= (pageBytes * 94) / 100
        val charCapped = len >= (maxChars * 94) / 100
        if (!byteCapped && !charCapped) return end

        val minLen = (len * 94 + 99) / 100
        val minEnd = (pos + minLen).coerceAtLeast(pos + 1)

        // 第一优先：段落换行 '\n'（切在换行符之后，保持段落完整性）
        for (i in end downTo minEnd) {
            if (cps[i - 1] == "\n") return i
        }
        // 第二优先：中文/英文句末标点
        for (i in end downTo minEnd) {
            val ch = cps[i - 1]
            if (ch.length == 1 && isSentenceEnd(ch[0])) {
                if (ch[0] in ".!?;") {
                    // 英文句末避免在小数点或域名中间断开：要求下一个字符是空白或换行
                    if (i < cps.size && (cps[i] == " " || cps[i] == "\n")) return i
                } else {
                    return i
                }
            }
        }
        return end
    }

    private fun isSentenceEnd(c: Char): Boolean =
        c == '。' || c == '！' || c == '？' || c == '；' || c == '…' ||
            c == '.' || c == '!' || c == '?' || c == ';'
}
