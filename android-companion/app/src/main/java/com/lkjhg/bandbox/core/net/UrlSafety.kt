package com.lkjhg.bandbox.core.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * URL 安全校验：自定义订阅源、RSSHub、DailyHotApi 及所有重定向跳都必须是公网 HTTPS。
 *
 * 拒绝：非 https 协议、带 userInfo（user:pass@）、localhost / *.local、IPv4/IPv6 回环、
 * 私有网段、链路本地、未指定地址、CGNAT（100.64.0.0/10）、组播及保留地址，
 * 以及通过 DNS 解析到上述地址的域名（防 DNS 重绑定 / SSRF）。
 */
object UrlSafety {

    /** 仅校验 URL 语法、协议、凭据与字面量主机/IP（不做 DNS 解析，适合纯单测与输入即时校验）。 */
    fun isAllowedSyntax(rawUrl: String?): Boolean {
        val uri = parseHttpsUri(rawUrl) ?: return false
        val host = cleanHost(uri.host) ?: return false
        if (isBlockedHostName(host)) return false
        val literal = parseIpLiteral(host)
        if (literal != null) return isPublicBytes(literal)
        return true
    }

    /** 完整校验：语法 + 解析主机所有 IP，任一地址非公网即拒绝。 */
    fun isPublicHttpsUrl(
        rawUrl: String?,
        resolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    ): Boolean {
        val uri = parseHttpsUri(rawUrl) ?: return false
        val host = cleanHost(uri.host) ?: return false
        if (isBlockedHostName(host)) return false
        val literal = parseIpLiteral(host)
        if (literal != null) return isPublicBytes(literal)
        val addresses = try {
            resolver(host)
        } catch (_: Exception) {
            return false
        }
        if (addresses.isEmpty()) return false
        return addresses.all { isPublicAddress(it) }
    }

    /** 校验并归一化公网 HTTPS 基地址（去掉末尾多余斜杠）。 */
    fun normalizeBaseUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty().trimEnd('/')
        if (trimmed.isEmpty()) return null
        if (!isAllowedSyntax(trimmed)) return null
        val uri = parseHttpsUri(trimmed) ?: return null
        if (uri.query != null || uri.fragment != null) return null
        return trimmed
    }

    /** 解析相对或绝对重定向地址并校验公网 HTTPS 约束。 */
    fun resolveRedirect(currentUrl: String, location: String?): String? {
        val target = location?.trim().orEmpty()
        if (target.isEmpty()) return null
        val resolved = try {
            URI(currentUrl).resolve(target).toString()
        } catch (_: Exception) {
            return null
        }
        return if (isAllowedSyntax(resolved)) resolved else null
    }

    private fun parseHttpsUri(rawUrl: String?): URI? {
        val text = rawUrl?.trim().orEmpty()
        if (text.isEmpty() || text.length > 2048) return null
        if (text.any { it.code < 0x21 || it.code == 0x7F }) return null
        val uri = try {
            URI(text)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        if (uri.rawUserInfo != null || uri.userInfo != null) return null
        val host = uri.host
        if (host.isNullOrBlank()) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        return uri
    }

    private fun cleanHost(raw: String?): String? {
        val h = raw?.trim()?.trimStart('[')?.trimEnd(']')?.lowercase(Locale.US)?.trimEnd('.')
        if (h.isNullOrEmpty()) return null
        return h
    }

    private fun isBlockedHostName(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (host == "local" || host.endsWith(".local")) return true
        if (host.endsWith(".localdomain") || host.endsWith(".internal") || host.endsWith(".home.arpa")) return true
        if (host == "metadata.google.internal") return true
        return false
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val raw = address.address
        if (address is Inet4Address) return isPublicIpv4(raw)
        if (address is Inet6Address) return isPublicIpv6(raw)
        return isPublicBytes(raw)
    }

    private fun isPublicBytes(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> isPublicIpv4(bytes)
        16 -> isPublicIpv6(bytes)
        else -> false
    }

    private fun isPublicIpv4(b: ByteArray): Boolean {
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        val d = b[2].toInt() and 0xFF
        return when {
            a == 0 -> false                                  // 0.0.0.0/8 unspecified
            a == 10 -> false                                 // 10.0.0.0/8 private
            a == 100 && c in 64..127 -> false                // 100.64.0.0/10 CGNAT
            a == 127 -> false                                // 127.0.0.0/8 loopback
            a == 169 && c == 254 -> false                    // 169.254.0.0/16 link-local
            a == 172 && c in 16..31 -> false                 // 172.16.0.0/12 private
            a == 192 && c == 0 && d == 0 -> false            // 192.0.0.0/24 IETF protocol
            a == 192 && c == 0 && d == 2 -> false            // TEST-NET-1
            a == 192 && c == 168 -> false                    // 192.168.0.0/16 private
            a == 198 && (c == 18 || c == 19) -> false        // benchmark
            a == 198 && c == 51 && d == 100 -> false         // TEST-NET-2
            a == 203 && c == 0 && d == 113 -> false          // TEST-NET-3
            a >= 224 -> false                                // multicast / reserved / broadcast
            else -> true
        }
    }

    private fun isPublicIpv6(b: ByteArray): Boolean {
        // :: (unspecified) and ::1 (loopback)
        var allZeroPrefix = true
        for (i in 0 until 15) {
            if (b[i].toInt() != 0) {
                allZeroPrefix = false
                break
            }
        }
        if (allZeroPrefix && (b[15].toInt() == 0 || b[15].toInt() == 1)) return false
        // IPv4-mapped ::ffff:a.b.c.d
        val isV4Mapped = (0..9).all { b[it].toInt() == 0 } &&
            (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF
        if (isV4Mapped) return isPublicIpv4(byteArrayOf(b[12], b[13], b[14], b[15]))
        // IPv4-compatible ::a.b.c.d (deprecated)
        if ((0..11).all { b[it].toInt() == 0 }) return false
        val first = b[0].toInt() and 0xFF
        val second = b[1].toInt() and 0xFF
        if (first and 0xFE == 0xFC) return false             // fc00::/7 ULA
        if (first == 0xFE && (second and 0xC0) == 0x80) return false // fe80::/10 link-local
        if (first == 0xFE && (second and 0xC0) == 0xC0) return false // fec0::/10 site-local
        if (first == 0xFF) return false                      // ff00::/8 multicast
        // 2001:db8::/32 documentation
        if (first == 0x20 && second == 0x01 && (b[2].toInt() and 0xFF) == 0x0D && (b[3].toInt() and 0xFF) == 0xB8) {
            return false
        }
        // Only allow global unicast 2000::/3
        return (first and 0xE0) == 0x20
    }

    /** 仅识别字面量 IPv4/IPv6（绝不触发 DNS）。 */
    private fun parseIpLiteral(host: String): ByteArray? {
        if (isIpv4Literal(host)) {
            val parts = host.split('.')
            val out = ByteArray(4)
            for (i in 0 until 4) out[i] = parts[i].toInt().toByte()
            return out
        }
        if (host.contains(':')) {
            return try {
                InetAddress.getByName(host).address
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    private fun isIpv4Literal(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return false
            val v = p.toIntOrNull() ?: return false
            if (v !in 0..255) return false
        }
        return true
    }
}
