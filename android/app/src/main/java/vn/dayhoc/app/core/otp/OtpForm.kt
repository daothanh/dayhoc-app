package vn.dayhoc.app.core.otp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhOtpField
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.mmss

private val Polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** Nội dung màn nhập mã (Figma M08), chưa gồm App Bar và nút gửi. [title]: việc cần mã, vd "Nhập mã để xóa tài khoản". [busy]: đang gửi lệnh, khóa mọi thao tác. */
@Composable
fun OtpForm(
    title: String,
    state: OtpUiState,
    busy: Boolean,
    onCodeChange: (String) -> Unit,
    onSendCode: () -> Unit,
    /** Dòng dưới tiêu đề: thứ sẽ bị đổi. */
    subtitle: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val locked = state.lockedFor > 0
    val minutes = waitMinutes(state.resendIn)
    // Chờ lâu (chạm giới hạn gửi) thì nói số phút; còn dưới một phút thì chỉ đếm ngược.
    val limited = state.error == OtpError.SendLimited && state.resendIn > OtpEntry.RESEND_AFTER_SEC
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingPage)) {
        Text(title, Modifier.semantics { heading() }, style = TeachHubText.h1, color = colors.onSurface)
        subtitle()
        val email = state.email
        when {
            state.sending -> Note(stringResource(R.string.login_sending))
            state.sentHere && email != null -> Note(stringResource(R.string.otp_sent_to, email))
        }
        DhOtpField(
            code = state.code,
            length = OtpEntry.CODE_LENGTH,
            locked = !state.inputEnabled && !state.codeRejected,
            error = state.codeRejected,
            enabled = state.inputEnabled && !busy,
            onValueChange = onCodeChange,
            onDone = { keyboard?.hide() },
        )
        if (locked) {
            DhInfoBanner(stringResource(R.string.otp_locked_title), stringResource(R.string.otp_locked_action_body), Polite, warning = true)
        }
        val error = when (val e = state.error) {
            is OtpError.Wrong -> stringResource(R.string.otp_invalid_attempts, e.attemptsLeft)
            OtpError.Expired -> stringResource(R.string.otp_expired)
            OtpError.TooMany -> stringResource(R.string.otp_too_many)
            OtpError.SendFailed -> stringResource(R.string.otp_send_failed)
            OtpError.SendLimited -> if (limited) stringResource(R.string.otp_send_limited, minutes) else null
            null -> null
        }
        if (error != null) Text(error, Polite.fillMaxWidth(), style = TeachHubText.caption, color = colors.error, textAlign = TextAlign.Center)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                state.sending || state.error == OtpError.TooMany || limited -> Unit
                locked -> Countdown(stringResource(R.string.otp_retry_in, mmss(state.lockedFor)))
                state.resendIn > 0 -> Countdown(stringResource(R.string.otp_resend_in, mmss(state.resendIn)))
                else -> DhTextButton(
                    stringResource(
                        when (state.error) {
                            OtpError.Expired -> R.string.otp_send_new
                            OtpError.SendFailed -> R.string.retry
                            else -> R.string.login_resend
                        },
                    ),
                    onSendCode,
                    // Hết giờ thì đọc một lần; từng giây đếm ngược không đọc.
                    Polite,
                    enabled = !busy,
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Countdown(text: String) = Text(text, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
