package vn.dayhoc.app.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DayHocLinks
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.otp.OtpForm
import vn.dayhoc.app.core.session.Roles

/** [T16] Xóa tài khoản (Figma M04…M09). Xóa xong thì gốc điều hướng tự về Đăng nhập. */
@Composable
fun DeleteAccountScreen(
    vm: DeleteAccountViewModel,
    /** Đang mở không gian Giáo viên: M05 dẫn thẳng tới danh sách lớp, không thì mở không gian đó trước. */
    inTeacherSpace: Boolean,
    onClose: () -> Unit,
    onOpenClasses: suspend () -> Unit,
    /** M09 hết phiên: bỏ phiên, giữ dữ liệu trên máy, về Đăng nhập. */
    onSignInAgain: suspend () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val otp by vm.otp.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    val leave: (suspend () -> Unit) -> Unit = { action ->
        if (!leaving) {
            leaving = true
            scope.launch {
                action()
                leaving = false
            }
        }
    }
    val step = state.step
    val expired = step is DeleteStep.Unconfirmed && !step.signedIn
    val back: () -> Unit = {
        when {
            expired -> leave(onSignInAgain)
            !vm.back() -> onClose()
        }
    }
    BackHandler(onBack = back)

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(if (step == DeleteStep.Code) R.string.delete_confirm_title else R.string.delete_account),
                onBack = if (expired) null else back,
                backDescription = stringResource(R.string.back),
            )
        },
        bottomBar = {
            when (step) {
                DeleteStep.Warning -> WarningActions(state, vm::proceed, vm::retry, onClose)
                DeleteStep.Code -> DhBottomActionBar(Modifier.imePadding()) {
                    Text(
                        stringResource(R.string.delete_final_note),
                        Modifier.fillMaxWidth().padding(bottom = Dimens.spacingControl),
                        style = TeachHubText.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    DhPrimaryButton(
                        stringResource(R.string.delete_account),
                        vm::delete,
                        enabled = otp.canSubmit,
                        loading = state.deleting,
                        loadingText = stringResource(R.string.delete_running),
                    )
                }
                else -> Unit
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(if (step == DeleteStep.Code) Dimens.spacingPage else Dimens.spacingContent),
        ) {
            when (step) {
                DeleteStep.Warning -> Warning(state)
                is DeleteStep.Unsynced -> DhEmptyState(
                    title = stringResource(R.string.delete_unsynced_title, step.count),
                    description = if (state.unsendable > 0) stringResource(R.string.delete_unsendable, state.unsendable) else stringResource(R.string.delete_unsynced_body),
                    actionText = stringResource(if (state.unsendable > 0) R.string.role_continue else R.string.delete_sync_now),
                    onAction = { if (state.unsendable > 0) vm.continueWithoutUnsendable() else vm.syncNow() },
                    illustration = DhIllustrationType.Pending,
                    loading = state.checking,
                    loadingText = stringResource(if (state.unsendable > 0) R.string.delete_checking else R.string.delete_syncing),
                    error = if (state.syncFailed) stringResource(R.string.delete_sync_failed) else null,
                )
                is DeleteStep.ActiveClasses -> DhEmptyState(
                    title = step.count?.let { stringResource(R.string.delete_classes_title, it) } ?: stringResource(R.string.delete_classes_title_unknown),
                    description = stringResource(R.string.delete_classes_body),
                    actionText = stringResource(if (inTeacherSpace) R.string.delete_open_classes else R.string.delete_open_teacher_space),
                    onAction = { leave(onOpenClasses) },
                    illustration = DhIllustrationType.Notebook,
                    loading = leaving,
                )
                DeleteStep.HasStaff -> DhEmptyState(
                    title = stringResource(R.string.delete_staff_title),
                    description = stringResource(R.string.delete_staff_body),
                    actionText = stringResource(R.string.delete_open_site),
                    // Máy không có trình duyệt thì bỏ qua, không làm sập app.
                    onAction = { runCatching { uri.openUri(DayHocLinks.HOME) } },
                    illustration = DhIllustrationType.Notebook,
                )
                DeleteStep.Code -> {
                    OtpForm(stringResource(R.string.delete_code_heading), otp, busy = state.deleting, onCodeChange = vm::onCodeChange, onSendCode = vm::resendCode)
                    if (state.rejected) ErrorText(stringResource(R.string.delete_rejected))
                }
                is DeleteStep.Unconfirmed -> DhEmptyState(
                    title = stringResource(R.string.delete_unknown_title),
                    description = stringResource(
                        when {
                            step.signedIn -> R.string.delete_unknown_body
                            state.roles?.isEmpty() == true -> R.string.delete_unknown_expired_body_no_role
                            else -> R.string.delete_unknown_expired_body
                        },
                    ),
                    actionText = stringResource(if (step.signedIn) R.string.delete_recheck else R.string.delete_sign_in_again),
                    onAction = { if (step.signedIn) vm.recheck() else leave(onSignInAgain) },
                    illustration = DhIllustrationType.Error,
                    loading = state.checking || leaving,
                    loadingText = if (step.signedIn) stringResource(R.string.delete_checking) else null,
                    error = when {
                        state.unsendable > 0 -> stringResource(R.string.delete_unsendable_recheck, state.unsendable)
                        state.syncFailed -> stringResource(R.string.delete_sync_failed)
                        else -> null
                    },
                )
            }
        }
    }

    state.drop?.let { d ->
        DhConfirmDialog(
            title = stringResource(R.string.delete_drop_title, d.count),
            body = stringResource(if (d.awaitingUpgrade) R.string.delete_drop_body_upgrade else R.string.delete_drop_body, d.count),
            dismissText = stringResource(R.string.delete_drop_keep),
            onDismiss = vm::keepAttendance,
            confirmText = stringResource(R.string.delete_drop_confirm, d.count),
            onConfirm = vm::dropAttendance,
        )
    }
}

/** M04: chỉ hiện hậu quả của vai trò đang có. */
@Composable
private fun Warning(state: DeleteAccountUiState) {
    val colors = MaterialTheme.colorScheme
    Text(stringResource(R.string.delete_title), Modifier.semantics { heading() }, style = TeachHubText.h1, color = colors.onSurface)
    state.email?.let { Text(stringResource(R.string.delete_lead, it), style = TeachHubText.body, color = colors.onSurface) }
    val roles = state.roles
    if (roles == null) {
        if (!state.failed) DhSkeletonCard()
        return
    }
    Roles.ALL.filter { it in roles }.forEach { role ->
        val (title, points) = consequences(role)
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            DhSectionLabel(stringResource(title))
            DhListGroup {
                Column(Modifier.padding(Dimens.spacingContent), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                    points.forEach { Point(stringResource(it)) }
                }
            }
        }
        if (role == Roles.TEACHER) {
            DhInfoBanner(stringResource(R.string.delete_money_title), stringResource(R.string.delete_money_body), warning = true)
        }
    }
}

@Composable
private fun Point(text: String) {
    val color = MaterialTheme.colorScheme.onSurface
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        Text("•", Modifier.clearAndSetSemantics {}, style = TeachHubText.body, color = color)
        Text(text, style = TeachHubText.body, color = color)
    }
}

/** Nhãn khối và các hậu quả khi mất vai trò [role] (Figma M04; Học sinh theo Q1). */
internal fun consequences(role: String): Pair<Int, List<Int>> = when (role) {
    Roles.TEACHER -> R.string.delete_as_teacher to
        listOf(R.string.delete_teacher_records, R.string.delete_teacher_people, R.string.delete_teacher_payout, R.string.delete_teacher_kept)
    Roles.PARENT -> R.string.delete_as_parent to listOf(R.string.delete_parent_links, R.string.delete_parent_kept)
    else -> R.string.delete_as_student to listOf(R.string.delete_student)
}

@Composable
private fun WarningActions(state: DeleteAccountUiState, onProceed: () -> Unit, onRetry: () -> Unit, onKeep: () -> Unit) {
    DhBottomActionBar {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            if (state.failed) {
                ErrorText(stringResource(if (state.failure == DeleteFailure.Network) R.string.delete_needs_network else R.string.delete_check_failed))
                DhPrimaryButton(stringResource(R.string.retry), onRetry)
            } else {
                DhPrimaryButton(
                    stringResource(R.string.role_continue),
                    onProceed,
                    enabled = state.roles != null,
                    loading = state.checking,
                    loadingText = stringResource(R.string.delete_checking),
                )
            }
            DhSecondaryButton(stringResource(R.string.delete_keep), onKeep, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ErrorText(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = TeachHubText.caption,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
