package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * 一次 HTTP GET 的结果。
 *
 * [status] 保留原始状态码（422 / 403 / 429 等由仓库层判定语义），
 * [body] 已按响应头 charset（或调用方强制 charset）解码成字符串。
 */
data class HttpResult(
    val status: Int,
    val body: String,
    val charset: String,
    val bytes: Int,
) {
    val isSuccess: Boolean get() = status in 200..299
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
}

/**
 * 基于 [HttpURLConnection] 的零依赖 GET 客户端。
 *
 * - 连接 5 秒 / 读取 8 秒超时；
 * - 跟随重定向；
 * - 显式声明 gzip 并手动解压（部分 ROM 不会替我们解）；
 * - 按 `Content-Type: charset=` 解码，调用方可强制 GBK（腾讯行情）；
 * - 响应体上限 2 MB，超限按 IO 失败处理；
 * - 注入 UA，不带 Cookie / 登录态。
 *
 * 只用于公网只读接口（行情 / 汇率），不用于上传任何用户数据。
 */
class HttpClient(
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MS,
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
) : HttpFetcher {

    override suspend fun get(
        url: String,
        forceCharset: Charset?,
        headers: Map<String, String>,
    ): HttpResult = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.instanceFollowRedirects = true
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "*/*")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }

            val status = connection.responseCode
            val rawStream = try {
                connection.inputStream
            } catch (e: IOException) {
                // 4xx / 5xx 的正文在 errorStream 里（422 的 message 需要读）。
                connection.errorStream ?: throw e
            }
            val decoded = rawStream.use { stream ->
                val encoding = connection.contentEncoding.orEmpty()
                val source = if (encoding.lowercase(Locale.US).contains("gzip")) {
                    GZIPInputStream(stream)
                } else {
                    stream
                }
                readLimited(source, maxBodyBytes)
            }
            val charset = resolveCharset(connection.contentType, forceCharset)
            HttpResult(
                status = status,
                body = decoded.toString(charset),
                charset = charset.name(),
                bytes = decoded.size,
            )
        } finally {
            connection.disconnect()
        }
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
        const val DEFAULT_USER_AGENT = "BandBox-Companion/1.0 (Android)"

        private const val READ_BUFFER = 8 * 1024
        private val CHARSET_PATTERN = Regex("charset\\s*=\\s*\"?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    }
}