package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.charset.Charset
import java.util.zip.GZIPOutputStream

/**
 * [HttpClient] 纯 JVM 单测：GBK / 强制 charset / gzip / 重定向 / 响应体上限 / UA 注入。
 *
 * 用本地 `ServerSocket` 起一个最小 HTTP/1.1 服务，只验证客户端行为，不访问公网。
 */
class HttpClientTest {

    private data class MockResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private class OneShotServer(private val responses: List<MockResponse>) : AutoCloseable {
        private val server = ServerSocket(0)
        val port: Int get() = server.localPort

        @Volatile
        var lastRequestHeaders: String = ""
            private set

        private val thread = Thread {
            try {
                for (response in responses) {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val headers = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            headers.append(line).append("\r\n")
                            if (line.isEmpty()) break
                        }
                        lastRequestHeaders = headers.toString()

                        val head = buildString {
                            append("HTTP/1.1 ").append(response.status).append(' ')
                                .append(reason(response.status)).append("\r\n")
                            for ((key, value) in response.headers) {
                                append(key).append(": ").append(value).append("\r\n")
                            }
                            append("Content-Length: ").append(response.body.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        val output = socket.getOutputStream()
                        output.write(head.toByteArray(Charsets.US_ASCII))
                        output.write(response.body)
                        output.flush()
                    }
                }
            } catch (_: Exception) {
                // 测试主动关闭 / 客户端提前断开都走这里。
            } finally {
                runCatching { server.close() }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            runCatching { server.close() }
        }

        private fun reason(status: Int): String = when (status) {
            200 -> "OK"
            302 -> "Found"
            403 -> "Forbidden"
            else -> "Status"
        }
    }

    @Test
    fun `decodes GBK declared by content type`() = runBlocking {
        val charset = Charset.forName("GBK")
        val body = "上证指数 3629.10".toByteArray(charset)
        OneShotServer(
            listOf(
                MockResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/html; charset=GBK"),
                    body = body,
                ),
            ),
        ).use { server ->
            val result = HttpClient().get("http://127.0.0.1:${server.port}/q")
            assertEquals(200, result.status)
            assertEquals("上证指数 3629.10", result.body)
            assertEquals("GBK", result.charset)
            assertEquals(body.size, result.bytes)
        }
    }

    @Test
    fun `forced charset overrides a wrong header`() = runBlocking {
        val body = "深证成指".toByteArray(Charset.forName("GBK"))
        OneShotServer(
            listOf(
                MockResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/html; charset=UTF-8"),
                    body = body,
                ),
            ),
        ).use { server ->
            val result = HttpClient().get(
                "http://127.0.0.1:${server.port}/q",
                forceCharset = Charset.forName("GBK"),
            )
            assertEquals("深证成指", result.body)
            assertEquals("GBK", result.charset)
        }
    }

    @Test
    fun `gzip response is decompressed`() = runBlocking {
        val raw = """{"ok":true,"items":[]}""".toByteArray(Charsets.UTF_8)
        val gzipped = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(raw) }
        }.toByteArray()
        OneShotServer(
            listOf(
                MockResponse(
                    status = 200,
                    headers = mapOf(
                        "Content-Type" to "application/json; charset=UTF-8",
                        "Content-Encoding" to "gzip",
                    ),
                    body = gzipped,
                ),
            ),
        ).use { server ->
            val result = HttpClient().get("http://127.0.0.1:${server.port}/q")
            assertEquals("""{"ok":true,"items":[]}""", result.body)
            assertEquals("UTF-8", result.charset)
        }
    }

    @Test
    fun `follows redirects`() = runBlocking {
        OneShotServer(
            listOf(
                MockResponse(
                    status = 302,
                    headers = mapOf("Location" to "/final"),
                    body = ByteArray(0),
                ),
                MockResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/plain; charset=UTF-8"),
                    body = "redirected".toByteArray(Charsets.UTF_8),
                ),
            ),
        ).use { server ->
            val result = HttpClient().get("http://127.0.0.1:${server.port}/start")
            assertEquals(200, result.status)
            assertEquals("redirected", result.body)
        }
    }

    @Test
    fun `reads 422 error body from the error stream`() = runBlocking {
        val body = """{"status":422,"message":"invalid currency: ABC"}""".toByteArray(Charsets.UTF_8)
        OneShotServer(
            listOf(
                MockResponse(
                    status = 422,
                    headers = mapOf("Content-Type" to "application/json; charset=UTF-8"),
                    body = body,
                ),
            ),
        ).use { server ->
            val result = HttpClient().get("http://127.0.0.1:${server.port}/v2/rates")
            assertEquals(422, result.status)
            assertEquals("""{"status":422,"message":"invalid currency: ABC"}""", result.body)
            assertEquals(body.size, result.bytes)
            assertEquals("UTF-8", result.charset)
        }
    }

    @Test
    fun `rejects response body over the configured limit`() {
        val body = ByteArray(100) { 'a'.code.toByte() }
        OneShotServer(
            listOf(
                MockResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/plain; charset=UTF-8"),
                    body = body,
                ),
            ),
        ).use { server ->
            assertThrows(IOException::class.java) {
                runBlocking {
                    HttpClient(maxBodyBytes = 16).get("http://127.0.0.1:${server.port}/big")
                }
            }
        }
    }

    @Test
    fun `injects user agent`() = runBlocking {
        OneShotServer(
            listOf(
                MockResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to "text/plain; charset=UTF-8"),
                    body = "ok".toByteArray(),
                ),
            ),
        ).use { server ->
            val client = HttpClient(userAgent = "BandBox-Test/9.9")
            client.get("http://127.0.0.1:${server.port}/ua")
            assertTrue(server.lastRequestHeaders.contains("User-Agent: BandBox-Test/9.9"))
            assertTrue(server.lastRequestHeaders.contains("Accept-Encoding: gzip"))
        }
    }
}