package vn.dayhoc.app.parent

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.util.Locale
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * [P04] Báo vắng (Figma C11, C12 bản web, chuyển sang màn native): chọn buổi, lý do, ghi chú; [P04a] sau khi gửi (C14).
 * Đóng khi đã nhập thì hỏi (C13). "Xem quy định" của C11 chưa làm: chưa có API quy định học phí cho phụ huynh (teachhub-backend#233).
 */
@Composable
fun AbsenceScreen(vm: AbsenceViewModel, studentName: String, onClose: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var discard by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { if (s.hasInput && !s.sending) discard = true else if (!s.sending) onClose() }
    UnsavedChanges.Report(s.hasInput, saving = s.sending, DiscardPrompt.Absence)
    BackHandler(enabled = s.hasInput || s.sending) { close() }
    LaunchedEffect(s.consentRequired) { if (s.consentRequired) onClose() }

    val errorText = s.error?.let { stringResource(errorRes(it)) }
    val retry = stringResource(R.string.retry)
    LaunchedEffect(s.error) {
        val e = s.error ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(
            errorText.orEmpty(),
            actionLabel = if (e == AbsenceError.Network) retry else null,
            duration = if (e == AbsenceError.Network) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        vm.errorShown()
        if (result == SnackbarResult.ActionPerformed) vm.submit()
    }

    if (discard) {
        DhConfirmDialog(
            title = stringResource(R.string.absence_discard_title),
            body = stringResource(R.string.absence_discard_body),
            dismissText = stringResource(R.string.absence_discard_stay),
            onDismiss = { discard = false },
            confirmText = stringResource(R.string.absence_discard_confirm),
            onConfirm = {
                discard = false
                onClose()
            },
        )
    }

    val form = s.phase == AbsencePhase.Form && s.options.isNotEmpty()
    Scaffold(
        topBar = {
            if (s.phase != AbsencePhase.Done) {
                DhAppBar(
                    title = stringResource(R.string.absence_title, studentName),
                    onBack = close,
                    backDescription = stringResource(R.string.absence_close),
                    backIcon = R.drawable.ic_close,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (form) {
                DhBottomActionBar {
                    DhPrimaryButton(
                        text = stringResource(R.string.absence_send),
                        onClick = vm::submit,
                        enabled = s.canSubmit,
                        loading = s.sending,
                        loadingText = stringResource(R.string.absence_sending),
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (s.offline && s.phase != AbsencePhase.Done) {
                DhOfflineBanner(stringResource(R.string.absence_offline_title), stringResource(R.string.absence_offline_body))
            }
            when {
                s.phase == AbsencePhase.Loading -> Column(
                    Modifier.padding(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    DhSkeletonText()
                    DhSkeletonCard()
                }
                s.phase == AbsencePhase.Failed -> DhEmptyState(
                    title = stringResource(R.string.absence_load_failed),
                    description = null,
                    actionText = stringResource(R.string.retry),
                    onAction = { vm.load() },
                )
                s.phase == AbsencePhase.Done -> Done(s, vm.zone, onClose)
                s.options.isEmpty() -> DhEmptyState(
                    title = stringResource(R.string.absence_empty_title),
                    description = stringResource(R.string.absence_empty_body),
                    actionText = null,
                    onAction = {},
                )
                else -> Form(s, vm)
            }
        }
    }
}

@Composable
private fun Form(s: AbsenceUiState, vm: AbsenceViewModel) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Section(stringResource(R.string.absence_section_session))
        DhListGroup(Modifier.selectableGroup()) {
            s.options.forEachIndexed { i, o ->
                val label = formatOption(o)
                val selected = o.sessionId == s.selectedId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .selectable(selected, enabled = !o.reported, role = Role.RadioButton) { vm.select(o.sessionId) }
                        .padding(horizontal = Dimens.spacingContent, vertical = Dimens.spacingControl)
                        .alpha(if (o.reported) 0.38f else 1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    DhRadio(selected)
                    Text(
                        if (o.reported) stringResource(R.string.absence_reported_suffix, label) else label,
                        style = TeachHubText.body,
                        color = colors.onSurface,
                    )
                }
                if (i < s.options.lastIndex) HorizontalDivider(color = colors.surfaceContainerLow)
            }
        }
        Section(stringResource(R.string.absence_section_reason))
        val reasons = AbsenceReason.entries
        DhSegmented(
            options = reasons.map { stringResource(reasonRes(it)) },
            selectedIndex = s.reason?.let(reasons::indexOf) ?: -1,
            onSelect = { vm.setReason(reasons[it]) },
            wrap = true,
        )
        Text(
            stringResource(if (s.reason == AbsenceReason.Other) R.string.absence_note_label_required else R.string.absence_note_label),
            style = TeachHubText.label,
            color = colors.onSurface,
        )
        DhTextField(
            value = s.note,
            onValueChange = vm::setNote,
            label = null,
            modifier = Modifier.fillMaxWidth(),
            placeholder = stringResource(R.string.absence_note_placeholder),
            supportingText = stringResource(R.string.absence_note_count, s.note.length, ABSENCE_NOTE_MAX),
            maxLines = 4,
        )
        Text(stringResource(s.feeNotice), style = TeachHubText.caption, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun Section(text: String) =
    Text(text.uppercase(Locale.ROOT), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Done(s: AbsenceUiState, zone: ZoneId, onClose: () -> Unit) {
    val day = s.done?.let { zoned(it.sessionStartsAt, zone) }?.let(::formatDay)
        ?: s.selected?.start?.let(::formatDay).orEmpty()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        DhEmptyState(
            title = stringResource(R.string.absence_done_title, day),
            description = stringResource(R.string.absence_done_body_generic),
            actionText = stringResource(R.string.absence_done_back),
            onAction = onClose,
        )
    }
}

fun reasonRes(r: AbsenceReason) = when (r) {
    AbsenceReason.Sick -> R.string.absence_reason_sick
    AbsenceReason.Family -> R.string.absence_reason_family
    AbsenceReason.Other -> R.string.absence_reason_other
}

fun errorRes(e: AbsenceError) = when (e) {
    AbsenceError.Network -> R.string.absence_error_network
    AbsenceError.Started -> R.string.absence_error_started
    AbsenceError.Cancelled -> R.string.absence_error_cancelled
    AbsenceError.NotFound -> R.string.absence_error_not_found
    AbsenceError.RateLimited -> R.string.absence_error_rate_limited
    AbsenceError.Invalid -> R.string.absence_error_invalid
    AbsenceError.Generic -> R.string.absence_error_generic
}
