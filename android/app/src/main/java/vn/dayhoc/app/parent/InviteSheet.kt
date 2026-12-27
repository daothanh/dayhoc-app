package vn.dayhoc.app.parent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * [P05a] Sheet "Dán link hoặc nhập mã mời" (Figma B18, lỗi B28, tạm khóa B29). Một ô nhập; "Tiếp tục" theo [canSubmitInvite],
 * đang gửi thì "Đang kiểm tra…". Bị khóa thì banner đếm ngược, ô và nút tắt tới hết giờ.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteSheet(state: ParentUiState, onRedeem: (String) -> Unit, onClearError: () -> Unit, onDismiss: () -> Unit) {
    // Không rememberSaveable: ô này có thể chứa mã mời.
    var text by remember { mutableStateOf("") }
    var remaining by remember { mutableLongStateOf(0L) }
    // Mở hay đóng sheet đều bắt đầu sạch, không mang lỗi của lần trước.
    DisposableEffect(Unit) {
        onClearError()
        onDispose { onClearError() }
    }
    LaunchedEffect(state.lockedUntil) {
        val until = state.lockedUntil
        if (until == null) {
            remaining = 0
            return@LaunchedEffect
        }
        do {
            // Làm tròn lên: không hiện 14:59 ngay lúc đầu, không mở khóa sớm.
            remaining = (Duration.between(Instant.now(), until).toMillis().coerceAtLeast(0) + 999) / 1000
            delay(1_000)
        } while (remaining > 0)
    }
    val locked = remaining > 0
    val error = state.inviteError?.let {
        stringResource(
            when (it) {
                InviteError.Format -> R.string.parent_invite_format
                InviteError.Invalid -> R.string.parent_invite_invalid
                InviteError.Network -> R.string.error_network
                InviteError.Generic -> R.string.parent_invite_generic
            },
        )
    }
    val ready = canSubmitInvite(text) && !locked
    val submit = { if (ready) onRedeem(text) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().imePadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.parent_invite_title), Modifier.weight(1f), style = TeachHubText.h3, color = MaterialTheme.colorScheme.onSurface)
                DhIconButton(R.drawable.ic_close, stringResource(R.string.parent_invite_close), onDismiss)
            }
            if (locked) {
                DhInfoBanner(
                    title = stringResource(R.string.parent_invite_locked_title),
                    description = stringResource(R.string.parent_invite_locked_body, formatCountdown(remaining)),
                    warning = true,
                )
            }
            DhTextField(
                value = text,
                onValueChange = {
                    text = it
                    if (state.inviteError != null) onClearError()
                },
                label = stringResource(R.string.parent_invite_label),
                supportingText = error ?: stringResource(R.string.parent_invite_hint),
                isError = error != null,
                enabled = !locked && !state.redeeming,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            DhPrimaryButton(
                stringResource(R.string.parent_invite_continue),
                submit,
                enabled = ready,
                loading = state.redeeming,
                loadingText = stringResource(R.string.parent_invite_checking),
            )
        }
    }
}
