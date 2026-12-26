package vn.dayhoc.app.parent

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import java.time.ZoneId
import vn.dayhoc.app.R
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * [P05c] Thẻ lời mời (Figma M19, M20), phủ kín lên màn đang mở trong một cửa sổ riêng: màn, sheet và form bên dưới giữ nguyên tới khi
 * nhận xong. "Kết nối" khi bên dưới còn nội dung chưa lưu thì hỏi trước bằng hộp thoại của chính màn đó.
 */
@Composable
fun InviteDialog(flow: InviteFlow, state: InviteUiState, email: String?, emailFailed: Boolean, onRetryEmail: () -> Unit) {
    LaunchedEffect(state.id) { flow.load() }
    var askDiscard by remember(state.id) { mutableStateOf(false) }
    var discardAgreed by remember(state.id) { mutableStateOf(false) }
    Dialog(
        onDismissRequest = if (state.phase == InvitePhase.Consent) flow::declineConsent else flow::close,
        DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Cửa sổ riêng không theo màu biểu tượng thanh hệ thống của MainActivity.
        val view = LocalView.current
        val light = !isSystemInDarkTheme()
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            with(WindowCompat.getInsetsController(window, view)) {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        InviteContent(flow, state, email, emailFailed, onRetryEmail) {
            if (UnsavedChanges.prompt != null && !discardAgreed) askDiscard = true else flow.connect()
        }
    }
    val prompt = UnsavedChanges.prompt
    if (askDiscard && prompt != null) {
        DhConfirmDialog(
            title = stringResource(prompt.title),
            body = stringResource(prompt.body),
            dismissText = stringResource(prompt.stay),
            // Ở lại: về màn đó, chưa nhận lời mời.
            onDismiss = flow::close,
            confirmText = stringResource(prompt.discard),
            onConfirm = {
                askDiscard = false
                discardAgreed = true
                flow.connect()
            },
        )
    }
}

@Composable
private fun InviteContent(
    flow: InviteFlow,
    state: InviteUiState,
    /** `null` = chưa biết đang đăng nhập bằng tài khoản nào: chưa cho kết nối, máy có thể dùng chung. */
    email: String?,
    emailFailed: Boolean,
    onRetryEmail: () -> Unit,
    onConnect: () -> Unit,
) {
    val consent = state.phase == InvitePhase.Consent
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.invite_title),
                onBack = if (consent) flow::declineConsent else flow::close,
                backDescription = stringResource(if (consent) R.string.back else R.string.parent_invite_close),
                backIcon = if (consent) R.drawable.ic_arrow_back else R.drawable.ic_close,
            )
        },
        bottomBar = {
            if (state.phase == InvitePhase.Loading || state.phase == InvitePhase.Card) {
                Actions(state, canConnect = email != null, onLater = flow::close, onConnect)
            }
        },
    ) { padding ->
        val content = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
        when (state.phase) {
            InvitePhase.Consent -> Column(content) {
                ConsentContent(state.termsVersion, state.connecting, state.consentError, flow::agree)
            }
            InvitePhase.Invalid -> Column(content.verticalScroll(rememberScrollState())) {
                DhEmptyState(
                    title = stringResource(R.string.invite_invalid_title),
                    description = stringResource(R.string.invite_invalid_body),
                    actionText = stringResource(R.string.parent_invite_close),
                    onAction = flow::close,
                    illustration = DhIllustrationType.Error,
                )
            }
            InvitePhase.Failed -> Column(content.verticalScroll(rememberScrollState())) {
                DhEmptyState(
                    title = stringResource(R.string.invite_failed_title),
                    description = stringResource(
                        when (state.previewError) {
                            PreviewError.RateLimited -> R.string.invite_rate_limited
                            PreviewError.Generic -> R.string.invite_failed_generic
                            else -> R.string.invite_failed_offline
                        },
                    ),
                    actionText = stringResource(R.string.retry),
                    onAction = flow::load,
                    illustration = DhIllustrationType.Student,
                    loading = state.loading,
                )
            }
            else -> Column(
                content.verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                if (state.preview == null) Skeleton() else Card(state.preview, email, emailFailed, onRetryEmail)
            }
        }
    }
}

@Composable
private fun Card(preview: InvitePreviewDto, email: String?, emailFailed: Boolean, onRetryEmail: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    DhCard {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
        ) {
            DhAvatar(preview.teacherName, size = 56.dp)
            Text(stringResource(R.string.invite_from), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            Text(preview.teacherName, Modifier.semantics { heading() }, style = TeachHubText.h1, color = colors.onSurface, textAlign = TextAlign.Center)
            Text(stringResource(R.string.invite_body, preview.studentGivenName), style = TeachHubText.body, color = colors.onSurface, textAlign = TextAlign.Center)
        }
    }
    val expiry = formatInviteExpiry(preview.expiresAt, ZoneId.systemDefault())
    DhListGroup {
        if (expiry != null) {
            DhListRow(stringResource(R.string.invite_expiry), trailing = { Text(expiry, style = TeachHubText.bodyBold, color = colors.onSurface) })
        }
        val failed = email == null && emailFailed
        DhListRow(
            stringResource(R.string.invite_signed_in),
            subtitle = email ?: stringResource(if (failed) R.string.invite_account_failed else R.string.loading),
            trailing = if (failed) ({ DhTextButton(stringResource(R.string.retry), onRetryEmail) }) else null,
        )
    }
    Text(stringResource(R.string.invite_wrong_account), style = TeachHubText.caption, color = colors.onSurfaceVariant)
}

@Composable
private fun Skeleton() {
    DhCard {
        DhSkeletonBar(56.dp, 56.dp, Modifier.align(Alignment.CenterHorizontally), radius = 28.dp)
        DhSkeletonBar(80.dp, 9.dp, Modifier.align(Alignment.CenterHorizontally))
        DhSkeletonBar(180.dp, 20.dp, Modifier.align(Alignment.CenterHorizontally))
        DhSkeletonBar(220.dp, 12.dp, Modifier.align(Alignment.CenterHorizontally))
    }
    DhSkeletonRow()
}

@Composable
private fun Actions(state: InviteUiState, canConnect: Boolean, onLater: () -> Unit, onConnect: () -> Unit) = DhBottomActionBar {
    DhPrimaryButton(
        stringResource(R.string.invite_connect),
        onConnect,
        enabled = canConnect && state.phase == InvitePhase.Card,
        // Màn bên dưới đang gửi dữ liệu: chờ xong mới biết còn gì chưa lưu để hỏi.
        loading = state.connecting || UnsavedChanges.saving,
        loadingText = stringResource(if (state.connecting) R.string.invite_connecting else R.string.invite_wait_saving),
    )
    state.error?.let {
        Text(
            stringResource(
                when (it) {
                    ConnectError.NotConnected -> R.string.invite_not_connected
                    ConnectError.Unsure -> R.string.invite_unsure
                    ConnectError.RateLimited -> R.string.invite_rate_limited
                    ConnectError.NotOpened -> R.string.invite_not_opened
                },
            ),
            Modifier.fillMaxWidth().padding(top = Dimens.spacingControl).semantics { liveRegion = LiveRegionMode.Polite },
            style = TeachHubText.caption,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
    }
    Spacer(Modifier.height(Dimens.spacingControl))
    DhSecondaryButton(stringResource(R.string.invite_later), onLater, Modifier.fillMaxWidth(), enabled = !state.connecting)
}
