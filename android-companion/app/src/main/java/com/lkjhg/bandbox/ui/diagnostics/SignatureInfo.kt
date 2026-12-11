package com.lkjhg.bandbox.ui.diagnostics

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * 签名核验结果。
 *
 * @param packageName 应用包名（运行期取自 [Context.getPackageName]，等于 BuildConfig.APPLICATION_ID）
 * @param sha256Hex 首张签名证书字节的 SHA-256 十六进制（小写，64 字符）；读取失败为空串
 * @param debugBuild 当前是否为可调试构建（ApplicationInfo.FLAG_DEBUGGABLE）
 */
data class SignatureInfo(
    val packageName: String,
    val sha256Hex: String,
    val debugBuild: Boolean,
) {
    val hasFingerprint: Boolean get() = sha256Hex.isNotEmpty()

    companion object {

        /**
         * 读取当前应用的包名与首张签名证书的 SHA-256 指纹。
         *
         * API 28+ 用 [PackageManager.GET_SIGNING_CERTIFICATES] + SigningInfo（支持多签名者，
         * 取第一张）；旧版本退回已废弃的 [PackageManager.GET_SIGNATURES]。任何异常都不抛出，
         * 指纹留空由 UI 显示占位。
         */
        fun from(context: Context): SignatureInfo {
            val packageName = context.packageName
            val debugBuild =
                (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return SignatureInfo(
                packageName = packageName,
                sha256Hex = readSha256Hex(context, packageName),
                debugBuild = debugBuild,
            )
        }

        private fun readSha256Hex(context: Context, packageName: String): String = try {
            val pm = context.packageManager
            val firstCertificate: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signing = info.signingInfo
                when {
                    signing == null -> null
                    signing.hasMultipleSigners() ->
                        signing.apkContentsSigners.firstOrNull()?.toByteArray()
                    else -> signing.signingCertificateHistory.firstOrNull()?.toByteArray()
                }
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                info.signatures?.firstOrNull()?.toByteArray()
            }
            firstCertificate?.let { sha256Hex(it) }.orEmpty()
        } catch (_: Exception) {
            ""
        }

        /**
         * 对任意字节做 SHA-256，输出 64 位小写十六进制字符串。纯 JDK，可直接单测。
         */
        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }
    }
}
