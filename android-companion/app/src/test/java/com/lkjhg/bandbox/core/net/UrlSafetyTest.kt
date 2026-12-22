package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class UrlSafetyTest {

    @Test
    fun `allows public https urls and rejects unsafe syntax`() {
        assertTrue(UrlSafety.isAllowedSyntax("https://www.ithome.com/rss/"))
        assertTrue(UrlSafety.isAllowedSyntax("https://93.184.216.34/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("http://www.ithome.com/rss/"))
        assertFalse(UrlSafety.isAllowedSyntax("file:///etc/passwd"))
        assertFalse(UrlSafety.isAllowedSyntax("https://user:pass@example.com/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://localhost/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://sub.localhost/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://nas.local/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://127.0.0.1/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://10.0.0.5/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://172.16.1.1/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://192.168.1.1/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://169.254.169.254/latest/meta-data"))
        assertFalse(UrlSafety.isAllowedSyntax("https://100.64.0.1/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://[::1]/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://[fc00::1]/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://[fe80::1]/feed.xml"))
        assertFalse(UrlSafety.isAllowedSyntax("https://[::ffff:127.0.0.1]/feed.xml"))
        assertEquals("https://hot.example.com", UrlSafety.normalizeBaseUrl("https://hot.example.com///"))
        assertNull(UrlSafety.normalizeBaseUrl("http://hot.example.com"))
        assertNull(UrlSafety.normalizeBaseUrl("https://hot.example.com/?a=1"))
    }

    @Test
    fun `blocks domains resolving to private ip`() {
        val privateResolver: (String) -> List<InetAddress> = {
            listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)))
        }
        val publicResolver: (String) -> List<InetAddress> = {
            listOf(InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)))
        }
        assertFalse(UrlSafety.isPublicHttpsUrl("https://rebind.example.com/rss", privateResolver))
        assertTrue(UrlSafety.isPublicHttpsUrl("https://valid.example.com/rss", publicResolver))
        assertNull(UrlSafety.resolveRedirect("https://valid.example.com/a", "http://127.0.0.1/b"))
        assertNull(UrlSafety.resolveRedirect("https://valid.example.com/a", "http://valid.example.com/b"))
        assertNotNull(UrlSafety.resolveRedirect("https://valid.example.com/a", "/b/feed.xml"))
    }

    @Test
    fun `http client blocks unsafe initial url and preserves 304 headers`() {
        assertThrows(SecurityException::class.java) {
            runBlocking {
                HttpClient().getRaw("http://127.0.0.1:8080/secret", requirePublicHttps = true)
            }
        }
        ServerSocket(0).use { server ->
            val t = Thread {
                runCatching {
                    server.accept().use { s ->
                        val r = s.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = r.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = "HTTP/1.1 304 Not Modified\r\nETag: \"v1\"\r\nLast-Modified: Wed, 20 Dec 2026 00:00:00 GMT\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(out.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }
            runBlocking {
                val res = HttpClient().getRaw("http://127.0.0.1:${server.localPort}/feed.xml")
                assertEquals(304, res.status)
                assertEquals("\"v1\"", res.header("etag"))
                assertEquals(0, res.bytes)
            }
            t.join(1000)
        }
    }
}
