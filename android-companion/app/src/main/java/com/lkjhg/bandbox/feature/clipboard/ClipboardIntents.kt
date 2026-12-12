package com.lkjhg.bandbox.feature.clipboard

import android.content.Intent

/**
 * 分享入口（ACTION_SEND text/plain）的文本提取与首行摘要。
 *
 * [fromIntent] 是唯一接触 [Intent] 的适配层，其余函数都是纯 JVM，可脱离 Robolectric 单测。
 */
object ClipboardIntents {

    const val ACTION_SEND = "android.intent.action.SEND"
    const val MIME_TEXT_PLAIN = "text/plain"

    /** 首行摘要默认长度（对齐笔记本标题上限 NoteProtocol.MAX_TITLE_LEN = 24）。 */
    const val FIRST_LINE_MAX = 24

    /**
     * 提取分享文本。
     *
     * @param action Intent action，必须等于 [ACTION_SEND]
     * @param mimeType 声明类型；null 视为未声明（仍要求有文本），非 text/plain 一律拒绝
     * @param extraText EXTRA_TEXT 内容；trim 后为空则返回 null
     */
    fun extractShareText(action: String?, mimeType: String?, extraText: CharSequence?): String? {
        if (action != ACTION_SEND) return null
        if (mimeType != null && mimeType != MIME_TEXT_PLAIN) return null
        val text = extraText?.toString() ?: return null
        return if (text.trim().isEmpty()) null else text
    }

    /** 从 [Intent] 取三个原始字段后交给纯函数，逻辑保持可测。 */
    fun fromIntent(intent: Intent?): String? {
        if (intent == null) return null
        return extractShareText(
            action = intent.action,
            mimeType = intent.type,
            extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT),
        )
    }

    /**
     * 首行摘要：CRLF / CR 归一为 LF，跳过开头的空行，取首个非空行并去掉首尾空白。
     * 超长按 UTF-16 代码单元截断到 [maxLen]。
     */
    fun firstLine(text: String?, maxLen: Int = FIRST_LINE_MAX): String {
        val normalized = (text ?: "").replace(Regex("\r\n?"), "\n")
        val line = normalized.split('\n').firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val limit = if (maxLen <= 0) FIRST_LINE_MAX else maxLen
        return if (line.length <= limit) line else line.take(limit)
    }
}
