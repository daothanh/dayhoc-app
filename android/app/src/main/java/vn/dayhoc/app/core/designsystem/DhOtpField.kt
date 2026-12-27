package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * Hàng ô mã (Figma B02): một [BasicTextField] trong suốt phủ lên hàng ô để nhận gõ và dán mã,
 * còn các ô chỉ vẽ ký tự nên không cần ô nhập riêng. TalkBack đọc cả hàng là một ô nhập "Mã 6 số".
 * Đủ số thì làm gì, phím Done làm gì ([onDone]) do màn quyết định.
 */
@Composable
fun DhOtpField(
    code: String,
    length: Int,
    locked: Boolean,
    error: Boolean,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val label = stringResource(R.string.otp_field_label)
    // Figma B02: ô đầu ở trạng thái Focus kèm con trỏ, nên xin focus và mở bàn phím ngay khi vào màn.
    // Chờ hết khung hình đầu để cây focus sẵn sàng, nếu không yêu cầu focus sẽ bị bỏ qua.
    LaunchedEffect(enabled) {
        if (enabled) {
            withFrameNanos { }
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            repeat(length) { index ->
                val char = code.getOrNull(index)
                val cellState = when {
                    locked -> DhOtpCellState.Locked
                    error -> DhOtpCellState.Error
                    char != null -> DhOtpCellState.Filled
                    focused && index == code.length -> DhOtpCellState.Focus
                    else -> DhOtpCellState.Empty
                }
                DhOtpCell(char = char, state = cellState)
            }
        }
        // Ô nhập trong suốt phủ lên hàng ô để nhận gõ và dán mã; bản thân nó không vẽ gì.
        BasicTextField(
            value = code,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Color.Transparent),
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier
                .matchParentSize()
                .focusRequester(focusRequester)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = label
                    contentType = ContentType.SmsOtpCode
                },
        )
    }
}
