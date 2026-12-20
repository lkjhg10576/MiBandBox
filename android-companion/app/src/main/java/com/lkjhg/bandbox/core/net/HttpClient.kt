package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * 一次 HTTP GET 的结果。
 *
 * [status] 保留原始状态码（304 / 422 / 403 / 429 等由仓库层判定语义），
 * [body] 已按响应头 charset（或调用方强制 charset）解码成字符串，
 * [rawBytes] 保留解压后的原始字节（供 RSS 按 BOM / Content-Type / XML 声明判定编码），
 * [headers] 保存小写化的响应头（etag / last-modified / retry-after / content-type 等）。
 */
data class HttpResult(
    val status: Int,
    val body: String,
    val charset: String,
    val bytes: Int,
    val rawBytes: ByteArray = body.toByteArray(Charsets.UTF_8),
    val headers: Map<String, String> = emptyMap(),
    val finalUrl: String = "",
) {
    val isSuccess: Boolean get() = status in 200..299

    fun header(name: String): String? = headers[name.lowercase(Locale.US)]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpResult) return false
        return status == other.status &&
            body == other.body &&
            charset == other.charset &&
            bytes == other.bytes &&
            rawBytes.contentEquals(other.rawBytes) &&
            headers == other.headers &&
            finalUrl == other.finalUrl
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + body.hashCode()
        result = 31 * result + charset.hashCode()
        result = 31 * result + bytes
        result = 31 * result + rawBytes.contentHashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + finalUrl.hashCode()
        return result
    }
}

/**
 * 仓库层依赖的最小网络抽象：便于单测注入确定性报文，不触碰真实网络。
 */
interface HttpFetcher {
    suspend fun get(
        url: String,
        forceCharset: Charset? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResult

    /** 原始字节 GET（支持安全公网 HTTPS 校验、手动重定向与条件请求头）；默认回退 [get]。 */
    suspend fun getRaw(
        url: String,
        headers: Map<String, String> = emptyMap(),
        requirePublicHttps: Boolean = false,
        maxRedirects: Int = HttpClient.MAX_REDIRECTS,
    ): HttpResult = get(url, forceCharset = null, headers = headers)
}

/**
 * 基于 [HttpURLConnection] 的零依赖 GET 客户端。
 *
 * - 连接 5 秒 / 读取 8 秒超时；
 * - 支持手动逐跳重定向校验（[requirePublicHttps]=true 时每跳均拦截非公网 HTTPS 与私网 IP）；
 * - 显式声明 gzip 并手动解压（部分 ROM 不会替我们解），解压后严格限制 2 MiB；
 * - 按 `Content-Type: charset=` 解码，调用方可强制 GBK（腾讯行情）或用 [getRaw] 取原始字节；
 * - 304 Not Modified 直接返回空正文与响应头；
 * - 注入 UA，不带 Cookie / 登录态。
 *
 * 只用于公网只读接口（行情 / 汇率 / 热搜 / RSS），不用于上传任何用户数据。
 */
class HttpClient(
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MS,
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
    private val hostResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
) : HttpFetcher {

    override suspend fun get(
        url: String,
        forceCharset: Charset?,
        headers: Map<String, String>,
    ): HttpResult = execute(
        initialUrl = url,
        forceCharset = forceCharset,
        headers = headers,
        requirePublicHttps = false,
        maxRedirects = MAX_REDIRECTS,
    )

    override suspend fun getRaw(
        url: String,
        headers: Map<String, String>,
        requirePublicHttps: Boolean,
        maxRedirects: Int,
    ): HttpResult = execute(
        initialUrl = url,
        forceCharset = null,
        headers = headers,
        requirePublicHttps = requirePublicHttps,
        maxRedirects = maxRedirects,
    )

    private suspend fun execute(
        initialUrl: String,
        forceCharset: Charset?,
        headers: Map<String, String>,
        requirePublicHttps: Boolean,
        maxRedirects: Int,
    ): HttpResult = withContext(Dispatchers.IO) {
        var currentUrl = initialUrl
        var redirectsLeft = maxRedirects.coerceAtLeast(0)
        while (true) {
            if (requirePublicHttps && !UrlSafety.isPublicHttpsUrl(currentUrl, hostResolver)) {
                throw SecurityException("Blocked non-public or non-HTTPS URL")
            }
            val connection = URL(currentUrl).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = connectTimeoutMillis
                connection.readTimeout = readTimeoutMillis
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept", "*/*")
                connection.setRequestProperty("Accept-Encoding", "gzip")
                headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }

                val status = connection.responseCode
                val respHeaders = extractHeaders(connection)
                if (status in REDIRECT_STATUSES) {
                    val location = respHeaders["location"]
                    if (location.isNullOrBlank()) {
                        return@withContext HttpResult(
                            status = status,
                            body = "",
                            charset = Charsets.UTF_8.name(),
                            bytes = 0,
                            rawBytes = ByteArray(0),
                            headers = respHeaders,
                            finalUrl = currentUrl,
                        )
                    }
                    if (redirectsLeft <= 0) throw IOException("Too many redirects")
                    val nextUrl = if (requirePublicHttps) {
                        UrlSafety.resolveRedirect(currentUrl, location)
                            ?: throw SecurityException("Blocked redirect target")
                    } else {
                        java.net.URI(currentUrl).resolve(location).toString()
                    }
                    currentUrl = nextUrl
                    redirectsLeft--
                    continue
                }

                if (status == HttpURLConnection.HTTP_NOT_MODIFIED || status == HttpURLConnection.HTTP_NO_CONTENT) {
                    return@withContext HttpResult(
                        status = status,
                        body = "",
                        charset = Charsets.UTF_8.name(),
                        bytes = 0,
                        rawBytes = ByteArray(0),
                        headers = respHeaders,
                        finalUrl = currentUrl,
                    )
                }

                val rawStream = try {
                    connection.inputStream
                } catch (e: IOException) {
                    // 4xx / 5xx 的正文在 errorStream 里（422 的 message 需要读）。
                    connection.errorStream ?: throw e
                }
                val decoded = rawStream.use { stream ->
                    val encoding = respHeaders["content-encoding"].orEmpty()
                    val source = if (encoding.lowercase(Locale.US).contains("gzip")) {
                        GZIPInputStream(stream)
                    } else {
                        stream
                    }
                    readLimited(source, maxBodyBytes)
                }
                val charset = resolveCharset(respHeaders["content-type"], forceCharset)
                return@withContext HttpResult(
                    status = status,
                    body = decoded.toString(charset),
                    charset = charset.name(),
                    bytes = decoded.size,
                    rawBytes = decoded,
                    headers = respHeaders,
                    finalUrl = currentUrl,
                )
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IOException("Redirect loop terminated unexpectedly")
    }

    private fun extractHeaders(connection: HttpURLConnection): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((key, values) in connection.headerFields) {
            if (key == null || values.isNullOrEmpty()) continue
            val lower = key.lowercase(Locale.US)
            out[lower] = if (lower == "set-cookie") "" else values.last().trim()
        }
        out.remove("set-cookie")
        return out
    }

    private fun resolveCharset(contentType: String?, forced: Charset?): Charset {
        if (forced != null) return forced
        val match = CHARSET_PATTERN.find(contentType.orEmpty())
        val name = match?.groupValues?.getOrNull(1)
        if (!name.isNullOrBlank()) {
            try {
                return Charset.forName(name)
            } catch (_: Exception) {
                // 未知 charset 回退 UTF-8，避免整次请求因响应头写错而失败。
            }
        }
        return Charsets.UTF_8
    }

    private fun readLimited(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > max) throw IOException("response body exceeds $max bytes")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 8_000
        const val MAX_BODY_BYTES = 2 * 1024 * 1024
        const val MAX_REDIRECTS = 5
        const val DEFAULT_USER_AGENT = "BandBox-Companion/1.0 (Android)"

        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private const val READ_BUFFER = 8 * 1024
        private val CHARSET_PATTERN = Regex("charset\\s*=\\s*\"?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    }
}