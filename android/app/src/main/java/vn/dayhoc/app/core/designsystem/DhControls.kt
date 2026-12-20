package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * Công tắc của DS (Figma Toggle): bật = rãnh lime, núm mực; tắt = rãnh surface viền outline, núm mực.
 * [onCheckedChange] `null` khi hàng bao ngoài lo thao tác (`toggleable(role = Role.Switch)`), để TalkBack đọc một nút.
 */
@Composable
fun DhSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = c.primary,
            checkedThumbColor = c.onPrimary,
            checkedBorderColor = Color.Transparent,
            uncheckedTrackColor = c.surface,
            uncheckedThumbColor = c.onSurface,
            uncheckedBorderColor = c.outline,
        ),
    )
}

/** Ô tick của DS: tick = nền lime, dấu mực; chưa tick = viền outline. Dùng `onCheckedChange = null` trong hàng `toggleable(role = Role.Checkbox)`. */
@Composable
fun DhCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = CheckboxDefaults.colors(checkedColor = c.primary, checkmarkColor = c.onPrimary, uncheckedColor = c.outline),
    )
}

/** Vòng xoay chờ của DS, màu mực (lime trên nền sáng không đọc được). [small] = 24, dùng trong hàng danh sách. */
@Composable
fun DhSpinner(modifier: Modifier = Modifier, small: Boolean = false) {
    CircularProgressIndicator(
        modifier.then(if (small) Modifier.size(24.dp) else Modifier),
        color = MaterialTheme.colorScheme.onSurface,
        strokeWidth = if (small) 2.dp else 4.dp,
    )
}

/** Hộp thoại của DS (Figma I13, I19, J07): nền surface, bo [Dimens.dialogRadius], nội dung xếp dọc cách [Dimens.spacingContent]. */
@Composable
fun DhDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(Dimens.dialogRadius), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(Dimens.spacingPageLarge), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent), content = content)
        }
    }
}

/** Hộp thoại xác nhận: tiêu đề H3, nội dung, hai nút ngang nhau (phụ bên trái để thoát, chính bên phải để làm). */
@Composable
fun DhConfirmDialog(
    title: String,
    body: String,
    dismissText: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
) {
    DhDialog(onDismiss) {
        Text(title, style = TeachHubText.h3)
        Text(body, style = TeachHubText.body)
        DhDialogButtons(dismissText, onDismiss, confirmText, onConfirm)
    }
}

/** Hai nút cuối hộp thoại: [dismissText] (phụ) và [confirmText] (chính), chia đôi chiều ngang. */
@Composable
fun DhDialogButtons(dismissText: String, onDismiss: () -> Unit, confirmText: String, onConfirm: () -> Unit, confirmEnabled: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent), modifier = Modifier.padding(top = Dimens.spacingInline)) {
        DhSecondaryButton(dismissText, onDismiss, Modifier.weight(1f))
        DhPrimaryButton(confirmText, onConfirm, Modifier.weight(1f), enabled = confirmEnabled)
    }
}

/** Nhóm List Row trong một khung bo [Dimens.cardRadius] viền outlineVariant (Figma I17, I18: các khối của tab Cài đặt). */
@Composable
fun DhListGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.cardRadius)
    Column(modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.5.dp, c.outlineVariant, shape), content = content)
}
