package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults

/**
 * 统一输入框：Miuix TextField（HyperOS 超椭圆输入底 + 柔和微边框 + 浮动标签）。
 *
 * 内部使用 [TextFieldValue] 与 [TextFieldCursorSync] 本地同步维护光标、选区与 IME 组合态，
 * 避免 `value: String` 经 `StateFlow` 异步回写或同帧重组时将光标重置到 0 或丢字。
 */
@Composable
fun BandBoxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: String = "",
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    textStyle: TextStyle = BandBoxTheme.typography.body,
    cornerRadius: Dp = 16.dp,
    insideMargin: DpSize = DpSize(16.dp, 13.dp),
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    val hasLabel = label.isNotBlank()
    val effectiveLabel = if (hasLabel) label else placeholder

    val sync = remember { TextFieldCursorSync(value) }
    var fieldValue by remember { mutableStateOf(sync.fieldValue) }
    sync.syncExternal(value)?.let { updated ->
        fieldValue = updated
    }

    @Suppress("DEPRECATION")
    TextField(
        value = fieldValue,
        onValueChange = { next ->
            val emitted = sync.onLocalChange(next)
            fieldValue = sync.fieldValue
            if (emitted != null) {
                onValueChange(emitted)
            }
        },
        modifier = modifier,
        insideMargin = insideMargin,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = palette.surfaceSubtle,
            labelColor = palette.textSecondary,
            borderColor = palette.brandPrimary,
        ),
        cornerRadius = cornerRadius,
        label = effectiveLabel,
        useLabelAsPlaceholder = !hasLabel && placeholder.isNotBlank(),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions.copy(
            imeAction = if (singleLine && keyboardOptions.imeAction == ImeAction.Default) {
                ImeAction.Done
            } else {
                keyboardOptions.imeAction
            },
        ),
        keyboardActions = keyboardActions,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else maxLines,
        minLines = if (singleLine) 1 else minLines,
    )
}

/**
 * 本地 [TextFieldValue] 与外部 `String` 状态之间的无损同步器：
 * - 本地编辑直接更新 [fieldValue]，完整保留光标位置、选区及 IME composing 区间；
 * - 记录尚未回显的发出文本，忽略快速输入期间到达的旧回显，防止光标回跳或丢字；
 * - 对真正的外部更新（粘贴、提交后清空、大小写规整等）按语义放置光标。
 */
internal class TextFieldCursorSync(initialValue: String) {

    var fieldValue: TextFieldValue = TextFieldValue(
        text = initialValue,
        selection = TextRange(initialValue.length),
    )
        private set

    private var lastExternalValue: String = initialValue
    private val pendingValues = ArrayDeque<String>()

    /** 处理来自输入法/键盘的本地编辑。返回需通知外部的新文本，未变则返回 null。 */
    fun onLocalChange(next: TextFieldValue): String? {
        val prevText = fieldValue.text
        fieldValue = next
        if (next.text == prevText) return null
        if (pendingValues.size >= MAX_PENDING) pendingValues.removeFirst()
        pendingValues.addLast(next.text)
        return next.text
    }

    /** 同步外部传入的 `value`。若触发了本地 [fieldValue] 更新则返回新值，否则返回 null。 */
    fun syncExternal(value: String): TextFieldValue? {
        if (value == lastExternalValue) return null
        lastExternalValue = value
        if (value == fieldValue.text) {
            pendingValues.clear()
            return null
        }
        val staleIndex = pendingValues.indexOf(value)
        if (staleIndex >= 0) {
            repeat(staleIndex + 1) { pendingValues.removeFirst() }
            return null
        }
        pendingValues.clear()
        val selection = when {
            value.isEmpty() -> TextRange.Zero
            value.equals(fieldValue.text, ignoreCase = true) -> TextRange(
                fieldValue.selection.start.coerceIn(0, value.length),
                fieldValue.selection.end.coerceIn(0, value.length),
            )
            else -> TextRange(value.length)
        }
        val updated = TextFieldValue(text = value, selection = selection)
        fieldValue = updated
        return updated
    }

    private companion object {
        const val MAX_PENDING = 32
    }
}
