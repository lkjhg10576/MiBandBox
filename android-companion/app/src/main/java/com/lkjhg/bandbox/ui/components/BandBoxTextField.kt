package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults

/**
 * 统一输入框：Miuix TextField（HyperOS 圆角输入底 + 浮动标签）。
 *
 * - [label] 非空时作为标题并在有内容后上浮；[placeholder] 非空且无 label 时作占位文案。
 * - Miuix 旧版 value/onValueChange 重载仍受支持，用于保持与现有 ViewModel 状态同步；
 *   新代码可直接用 Miuix 的 rememberTextFieldState。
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
    insideMargin: DpSize = DpSize(16.dp, 12.dp),
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    val hasLabel = label.isNotBlank()
    val effectiveLabel = if (hasLabel) label else placeholder
    @Suppress("DEPRECATION")
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        insideMargin = insideMargin,
        colors = TextFieldDefaults.textFieldColors(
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
