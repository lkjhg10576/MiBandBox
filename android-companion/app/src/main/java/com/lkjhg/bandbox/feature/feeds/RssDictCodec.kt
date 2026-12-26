package com.lkjhg.bandbox.feature.feeds

/**
 * RSS dict-v1 编解码器与段落感知自适应分页器。
 *
 * 规范（连续滚动阅读升级）：
 *   - 超过 [FeedProtocol.RSS_WATCH_MAX_CHARS]（2000 码点）的文章，优先在最后 200 码点内寻找
 *     完整段末，其次寻找句末，均不存在时才在上限处截断；
 *   - 默认目标容量 360 字节，允许为完整段落延伸至 400 字节，也允许提前结束；
 *   - 单页编码内容含 JSON 转义后的字节数严格 ≤ pageBytes（默认 400）；
 *   - 单页解码后严格 ≤ maxChars（默认 240 Unicode 码点）；
 *   - 切分优先级：① 完整段落换行处 ② 略超目标时延伸至段末 ③ 无法容纳整段时提前结束
 *     ④ 单段过长时先句末标点再分句标点或空格 ⑤ 无自然断点按 Unicode 码点安全切分；
 *   - 绝不切开 UTF-16 代理对（Emoji）；
 *   - 每页保留 raw 与 dict-v1 对比与兼容回退机制（dictVersion != 1 自动回退 raw）。
 */
object RssDictCodec {

    const val DEFAULT_TARGET_PAGE_BYTES = 360
    const val TRUNCATE_LOOKBACK_CHARS = 200
    private const val MIN_EARLY_BREAK_BYTES = 80
    private const val MIN_NATURAL_RATIO_NUM = 3
    private const val MIN_NATURAL_RATIO_DEN = 10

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

    private data class SplitResult(
        val codePoints: List<String>,
        val truncated: Boolean,
        val nextCodePoint: String?,
    )

    /** 将字符串拆分为 Unicode 码点字符串切片，便于精确按码点偏移分页。 */
    private fun splitCodePoints(text: String, maxCodePoints: Int): SplitResult {
        val out = ArrayList<String>(text.length.coerceAtMost(maxCodePoints + 1))
        var i = 0
        while (i < text.length && out.size < maxCodePoints) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            out.add(text.substring(i, i + len))
            i += len
        }
        val truncated = i < text.length
        val nextCp = if (truncated) {
            val cp = text.codePointAt(i)
            text.substring(i, i + Character.charCount(cp))
        } else {
            null
        }
        return SplitResult(out, truncated, nextCp)
    }

    /** 超过上限时优先在最后 [TRUNCATE_LOOKBACK_CHARS] 码点内寻找完整段末，其次句末，否则硬截断。 */
    private fun truncateAtNaturalBoundary(
        cps: List<String>,
        nextCodePoint: String?,
        maxWatchChars: Int,
    ): List<String> {
        if (cps.size < maxWatchChars || maxWatchChars <= 1) return cps
        val minEnd = (maxWatchChars - TRUNCATE_LOOKBACK_CHARS).coerceAtLeast(1)

        // 1. 优先在最后 200 码点内找完整段末（遇到连续 \n\n 时停在首个 \n 之后，避免尾部空行）
        for (i in maxWatchChars downTo minEnd) {
            if (cps[i - 1] == "\n" && i >= 2 && cps[i - 2] != "\n") {
                return cps.subList(0, i)
            }
        }
        // 2. 其次在最后 200 码点内找中英文句末标点
        for (i in maxWatchChars downTo minEnd) {
            val after = if (i < cps.size) cps[i] else nextCodePoint
            if (isSentenceBreakAt(cps, i, after)) {
                return cps.subList(0, i)
            }
        }
        // 3. 均不存在时在上限处截断
        return cps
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

    private fun encodedBytesRange(cps: List<String>, start: Int, end: Int, useDict: Boolean): Int {
        var bytes = 0
        for (k in start until end) {
            bytes += FeedProtocol.jsonContentBytes(encodedPieceFor(cps[k], useDict))
        }
        return bytes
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
     * 段落感知自适应分页：
     * - 仅截取前 [maxWatchChars] 个 Unicode 码点（超限时在最后 200 码点内优先段末/句末）；
     * - 默认目标容量 [DEFAULT_TARGET_PAGE_BYTES]（360 B），允许为完整段落延伸至 [pageBytes]（400 B）或提前结束；
     * - 当 [clientDictVersion] == 1 时每页同时比较 raw 与 dict-v1，容纳更多原文者胜（同区间选字节更小，平局 raw）；
     * - 否则全部用 raw 分页。
     */
    fun paginate(
        body: String,
        clientDictVersion: Int = FeedProtocol.RSS_DICT_VERSION,
        pageBytes: Int = FeedProtocol.RSS_PAGE_MAX_BYTES,
        maxChars: Int = FeedProtocol.RSS_PAGE_MAX_CHARS,
        maxWatchChars: Int = FeedProtocol.RSS_WATCH_MAX_CHARS,
        targetPageBytes: Int? = null,
    ): PaginatedArticle {
        val safePageBytes = pageBytes.coerceIn(120, FeedProtocol.RSS_PAGE_MAX_BYTES)
        val safeMaxChars = maxChars.coerceIn(1, FeedProtocol.RSS_PAGE_MAX_CHARS)
        val defaultTarget = if (safePageBytes == FeedProtocol.RSS_PAGE_MAX_BYTES) {
            DEFAULT_TARGET_PAGE_BYTES
        } else {
            (safePageBytes * 9 / 10).coerceAtLeast(120)
        }
        val safeTargetBytes = (targetPageBytes ?: defaultTarget).coerceIn(120, safePageBytes)
        val allowDict = clientDictVersion == RssDictV1Data.VERSION
        val split = splitCodePoints(body, maxWatchChars)
        if (split.codePoints.isEmpty()) {
            return PaginatedArticle(0, false, if (allowDict) RssDictV1Data.VERSION else 0, emptyList())
        }
        val cps = if (split.truncated) {
            truncateAtNaturalBoundary(split.codePoints, split.nextCodePoint, maxWatchChars)
        } else {
            split.codePoints
        }

        val pages = ArrayList<FeedProtocol.RssPageSlice>()
        var pos = 0
        var pageNum = 1
        while (pos < cps.size) {
            val (rawEnd, _) = maxEnd(cps, pos, useDict = false, safePageBytes, safeMaxChars)
            val (dictEnd, _) = if (allowDict) {
                maxEnd(cps, pos, useDict = true, safePageBytes, safeMaxChars)
            } else {
                rawEnd to 0
            }
            var useDict = allowDict && dictEnd > rawEnd
            var hardEnd = if (useDict) dictEnd else rawEnd

            // 保障极端情况下（单字符超预算）仍至少前进 1 个码点
            if (hardEnd <= pos) hardEnd = (pos + 1).coerceAtMost(cps.size)

            var end = if (hardEnd >= cps.size) {
                cps.size
            } else {
                pickSliceEnd(
                    cps = cps,
                    pos = pos,
                    hardEnd = hardEnd,
                    useDict = useDict,
                    allowDict = allowDict,
                    safePageBytes = safePageBytes,
                    safeTargetBytes = safeTargetBytes,
                    safeMaxChars = safeMaxChars,
                )
            }
            if (end <= pos) end = (pos + 1).coerceAtMost(cps.size)

            // 选定最终切分区间后，若 raw 不劣于 dict-v1 则优先回退 raw，减少解码开销且更兼容
            if (useDict) {
                val rawBytes = encodedBytesRange(cps, pos, end, useDict = false)
                val dictBytes = encodedBytesRange(cps, pos, end, useDict = true)
                if (rawBytes <= safePageBytes && rawBytes <= dictBytes) {
                    useDict = false
                }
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
            truncated = split.truncated,
            dictVersion = if (allowDict) RssDictV1Data.VERSION else 0,
            pages = pages,
        )
    }

    private fun pickSliceEnd(
        cps: List<String>,
        pos: Int,
        hardEnd: Int,
        useDict: Boolean,
        allowDict: Boolean,
        safePageBytes: Int,
        safeTargetBytes: Int,
        safeMaxChars: Int,
    ): Int {
        val targetEnd = maxEnd(cps, pos, useDict, safeTargetBytes, safeMaxChars).first.coerceIn(pos + 1, hardEnd)

        // 优先级 1：目标容量处恰好落在完整段落换行后（顺带带上紧跟的连续换行）
        if (cps[targetEnd - 1] == "\n") {
            return extendNewlines(cps, targetEnd, hardEnd)
        }

        // 优先级 2：当前段落略超目标容量（360 B），但能在硬上限（400 B / 240 码点）内收尾 → 向后延伸至段末
        for (i in (targetEnd + 1)..hardEnd) {
            if (cps[i - 1] == "\n") {
                return extendNewlines(cps, i, hardEnd)
            }
        }

        // 优先级 3：完整段落无法容纳 → 在目标容量内回退到上一个完整段末，把整段留给下一片段
        for (i in (targetEnd - 1) downTo (pos + 1)) {
            if (cps[i - 1] == "\n") {
                val cand = extendNewlines(cps, i, targetEnd)
                val candBytes = encodedBytesRange(cps, pos, cand, useDict)
                val minEarly = MIN_EARLY_BREAK_BYTES.coerceAtMost(safeTargetBytes / 4)
                if (candBytes >= minEarly || nextParaFitsSingleSlice(cps, cand, allowDict, safePageBytes, safeMaxChars)) {
                    return cand
                }
                break
            }
        }

        // 优先级 4：单段过长 → 优先中英文句末标点，其次分句标点或空格（限定在后 70% 区间避免极短碎片）
        val minNaturalEnd = pos + (((hardEnd - pos) * MIN_NATURAL_RATIO_NUM) / MIN_NATURAL_RATIO_DEN).coerceAtLeast(1)
        for (i in hardEnd downTo minNaturalEnd) {
            val after = if (i < cps.size) cps[i] else null
            if (isSentenceBreakAt(cps, i, after)) return i
        }
        for (i in hardEnd downTo minNaturalEnd) {
            val after = if (i < cps.size) cps[i] else null
            if (isClauseOrSpaceBreakAt(cps, i, after)) return i
        }

        // 优先级 5：无自然断点 → 按 Unicode 码点在硬上限安全切分
        return hardEnd
    }

    private fun extendNewlines(cps: List<String>, idx: Int, limit: Int): Int {
        var j = idx
        while (j < limit && cps[j] == "\n") j++
        return j
    }

    private fun nextParaFitsSingleSlice(
        cps: List<String>,
        startIdx: Int,
        allowDict: Boolean,
        safePageBytes: Int,
        safeMaxChars: Int,
    ): Boolean {
        var s = startIdx
        while (s < cps.size && cps[s] == "\n") s++
        if (s >= cps.size) return true
        var paraEnd = s
        while (paraEnd < cps.size && cps[paraEnd] != "\n") paraEnd++
        val rawEnd = maxEnd(cps, startIdx, useDict = false, safePageBytes, safeMaxChars).first
        if (paraEnd <= rawEnd) return true
        if (allowDict) {
            val dictEnd = maxEnd(cps, startIdx, useDict = true, safePageBytes, safeMaxChars).first
            if (paraEnd <= dictEnd) return true
        }
        return false
    }

    private fun isSentenceBreakAt(cps: List<String>, endIdx: Int, nextCp: String?): Boolean {
        if (endIdx <= 0 || endIdx > cps.size) return false
        // 不要把句末标点与紧跟的右引号/右括号拆到两个片段里
        if (isClosingQuote(nextCp)) return false
        var checkIdx = endIdx - 1
        while (checkIdx > 0 && isClosingQuote(cps[checkIdx])) {
            checkIdx--
        }
        val piece = cps[checkIdx]
        if (piece.length != 1) return false
        val ch = piece[0]
        if (!isSentenceEnd(ch)) return false
        if (ch == '.' || ch == '!' || ch == '?') {
            // 英文句末避免在小数点、版本号或域名中间断开
            return nextCp == null || nextCp == " " || nextCp == "\t" || nextCp == "\u3000" || nextCp == "\n"
        }
        return true
    }

    private fun isClauseOrSpaceBreakAt(cps: List<String>, endIdx: Int, nextCp: String?): Boolean {
        if (endIdx <= 0 || endIdx > cps.size) return false
        if (isClosingQuote(nextCp)) return false
        val piece = cps[endIdx - 1]
        if (piece.length != 1) return false
        val ch = piece[0]
        if (ch == ' ' || ch == '\t' || ch == '\u3000') return true
        if (ch == '，' || ch == '；' || ch == '、' || ch == '：' || ch == '—' || ch == '–') return true
        if (ch == ',' || ch == ';' || ch == ':') {
            // 避免拆开千分位数字或时间（如 1,000 / 12:30）
            return nextCp == null || !(nextCp.length == 1 && nextCp[0].isDigit())
        }
        return false
    }

    private fun isClosingQuote(cp: String?): Boolean {
        if (cp == null || cp.length != 1) return false
        return when (cp[0]) {
            '”', '’', '」', '』', '）', '】', ')', ']', '"', '\'' -> true
            else -> false
        }
    }

    private fun isSentenceEnd(c: Char): Boolean =
        c == '。' || c == '！' || c == '？' || c == '…' ||
            c == '.' || c == '!' || c == '?'
}
