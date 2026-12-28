package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Ô nhập: viền outline, khi lỗi viền và chữ phụ dùng màu error. */
@Composable
fun DhTextField(
    value: String,
    onValueChange: (String) -> Unit,
    /** `null` = không có nhãn nổi trong ô (form dạng nhãn đặt trên ô, Figma I05). */
    label: String?,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    readOnly: Boolean = false,
    trailingIcon: (@Composable () -> Unit)? = null,
    suffix: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    /** > 1: ô nhiều dòng (ghi chú), cao tới [maxLines] dòng rồi cuộn trong ô. */
    maxLines: Int = 1,
    /**
     * Ô thấp 48 trong danh sách (điểm, nhận xét), lề ngang 12; con trỏ về cuối khi ô được chọn. Không có nhãn nổi, chữ phụ, icon,
     * hậu tố, [visualTransformation].
     */
    compact: Boolean = false,
) {
    if (compact) {
        CompactField(value, onValueChange, modifier, placeholder, isError, enabled, readOnly, keyboardOptions, keyboardActions, maxLines)
        return
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        trailingIcon = trailingIcon,
        leadingIcon = leadingIcon,
        visualTransformation = visualTransformation,
        suffix = suffix?.let { { Text(it) } },
        singleLine = maxLines == 1,
        maxLines = maxLines,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(Dimens.fieldRadius),
        colors = fieldColors(),
    )
}

@Composable
private fun fieldColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
        unfocusedBorderColor = colors.outline,
        focusedBorderColor = colors.secondary,
        focusedLabelColor = colors.secondary,
        cursorColor = colors.secondary,
        errorBorderColor = colors.error,
        errorLabelColor = colors.error,
        errorSupportingTextColor = colors.error,
        errorCursorColor = colors.error,
    )
}

/** `OutlinedTextField` luôn cao ít nhất 56 nên ô thấp phải dựng từ `BasicTextField` với cùng khung và màu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    placeholder: String?,
    isError: Boolean,
    enabled: Boolean,
    readOnly: Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    maxLines: Int,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    // Như BasicTextField(String): chữ theo [value], chỉ con trỏ là của ô.
    val shown = field.copy(text = value)
    SideEffect { if (shown.selection != field.selection || shown.composition != field.composition) field = shown }
    var last by remember(value) { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = shown,
        onValueChange = {
            field = it
            val changed = it.text != last
            last = it.text
            if (changed) onValueChange(it.text)
        },
        modifier = modifier
            .onFocusChanged {
                if (it.isFocused && !focused) field = field.copy(text = value, selection = TextRange(value.length))
                focused = it.isFocused
            }
            .defaultMinSize(minHeight = 48.dp),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = TeachHubText.body.copy(color = colors.onSurface),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = maxLines == 1,
        maxLines = maxLines,
        interactionSource = source,
        cursorBrush = SolidColor(if (isError) colors.error else colors.secondary),
        decorationBox = { inner ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value,
                innerTextField = inner,
                enabled = enabled,
                singleLine = maxLines == 1,
                visualTransformation = VisualTransformation.None,
                interactionSource = source,
                isError = isError,
                placeholder = placeholder?.let { { Text(it, style = TeachHubText.body) } },
                colors = fieldColors(),
                contentPadding = PaddingValues(horizontal = Dimens.spacingContent, vertical = Dimens.spacingControl),
                container = {
                    OutlinedTextFieldDefaults.Container(enabled, isError, source, colors = fieldColors(), shape = RoundedCornerShape(Dimens.fieldRadius))
                },
            )
        },
    )
}
