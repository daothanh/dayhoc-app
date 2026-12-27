package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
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
fun DhCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = CheckboxDefaults.colors(checkedColor = c.primary, checkmarkColor = c.onPrimary, uncheckedColor = c.outline),
    )
}

/** Vòng xoay chờ của DS, màu mực (lime trên nền sáng không đọc được). [small] = 24, dùng trong hàng danh sách. */
@Composable
fun DhSpinner(modifier: Modifier = Modifier, small: Boolean = false, color: Color = MaterialTheme.colorScheme.onSurface) {
    CircularProgressIndicator(
        modifier.then(if (small) Modifier.size(24.dp) else Modifier),
        color = color,
        strokeWidth = if (small) 2.dp else 4.dp,
    )
}

/**
 * Hộp thoại của DS (Figma I13, I19, J07): nền surface, bo [Dimens.dialogRadius], nội dung xếp dọc cách [Dimens.spacingContent].
 * Không vừa màn thì [content] cuộn, [buttons] ghim đáy dưới một đường kẻ.
 */
@Composable
fun DhDialog(onDismiss: () -> Unit, buttons: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.imePadding(), shape = RoundedCornerShape(Dimens.dialogRadius), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(Dimens.spacingPageLarge), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                    content = content,
                )
                // Int.MAX_VALUE: chưa đo lần nào.
                if (scroll.maxValue in 1 until Int.MAX_VALUE) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                buttons()
            }
        }
    }
}

/** Hộp thoại xác nhận: tiêu đề H3, nội dung (rỗng thì bỏ), hai nút ngang nhau (phụ bên trái để thoát, chính bên phải để làm). */
@Composable
fun DhConfirmDialog(
    title: String,
    body: String,
    dismissText: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
) {
    DhDialog(onDismiss, buttons = { DhDialogButtons(dismissText, onDismiss, confirmText, onConfirm) }) {
        Text(title, style = TeachHubText.h3)
        if (body.isNotEmpty()) Text(body, style = TeachHubText.body)
    }
}

/** Từ cỡ chữ này hai nút hộp thoại, hai ô cạnh nhau của form xếp dọc, nút của [DhInfoBanner] xuống dưới chữ. */
internal const val STACKED_BUTTONS_FONT_SCALE = 1.3f

@Composable
internal fun stackedText(): Boolean = LocalDensity.current.fontScale >= STACKED_BUTTONS_FONT_SCALE

/**
 * Hai nút cuối hộp thoại: [dismissText] (phụ) và [confirmText] (chính), chia đôi chiều ngang.
 * Chữ lớn hoặc có nhãn không vừa một dòng trong nửa hàng thì xếp dọc, nút chính ở trên.
 * [loading]: đang gửi, khóa cả hai và hiện [loadingText]; nhãn này cũng được đo từ đầu để bấm gửi không làm đổi bố cục.
 */
@Composable
fun DhDialogButtons(
    dismissText: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    loading: Boolean = false,
    loadingText: String = confirmText,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    fun width(text: String): Dp = with(density) { measurer.measure(text, TeachHubText.button, softWrap = false).size.width.toDp() }
    // Lề và vòng xoay theo DhPrimaryButton, DhSecondaryButton.
    val spinner = 20.dp + Dimens.spacingControl
    val widest = maxOf(
        width(dismissText) + Dimens.spacingPage * 2,
        maxOf(width(confirmText), if (loadingText == confirmText) 0.dp else width(loadingText) + spinner) + 48.dp,
    )
    BoxWithConstraints(Modifier.padding(top = Dimens.spacingInline)) {
        if (density.fontScale >= STACKED_BUTTONS_FONT_SCALE || widest > (maxWidth - Dimens.spacingContent) / 2) {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                DhPrimaryButton(confirmText, onConfirm, loading = loading, loadingText = loadingText)
                DhSecondaryButton(dismissText, onDismiss, Modifier.fillMaxWidth(), enabled = !loading)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                DhSecondaryButton(dismissText, onDismiss, Modifier.weight(1f), enabled = !loading)
                DhPrimaryButton(confirmText, onConfirm, Modifier.weight(1f), loading = loading, loadingText = loadingText)
            }
        }
    }
}

/** Nhóm List Row trong một khung bo [Dimens.cardRadius] viền outlineVariant (Figma I17, I18: các khối của tab Cài đặt). */
@Composable
fun DhListGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.cardRadius)
    Column(modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.5.dp, c.outlineVariant, shape), content = content)
}
