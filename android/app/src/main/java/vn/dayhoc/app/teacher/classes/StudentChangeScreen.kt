package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.teacher.onboarding.DAY_MONTH
import vn.dayhoc.app.teacher.onboarding.DateDialog
import vn.dayhoc.app.teacher.plan.PlanGateState
import vn.dayhoc.app.teacher.plan.PlanLimitDialog
import vn.dayhoc.app.teacher.plan.PlanNoteLine
import vn.dayhoc.app.teacher.plan.SaveNote
import vn.dayhoc.app.teacher.plan.SaveSubject

private val Live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** [T07h] cho nghỉ hẳn, tạm nghỉ, rời lớp (W07–W10), [T07i] học lại (W14) và [T07d] chuyển lớp (W18, W19). */
@Composable
fun StudentChangeScreen(viewModel: StudentChangeViewModel, online: StateFlow<Boolean>, onClose: () -> Unit, onDone: (EditResult) -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val plan by viewModel.gate.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val str = rememberStr()
    LaunchedEffect(s.result) { s.result?.let(onDone) }

    var leaving by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { if (!s.saving && s.result == null) if (s.unsaved) leaving = true else onClose() }
    UnsavedChanges.Report(s.unsaved, saving = s.saving, if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form)
    BackHandler(enabled = s.saving || s.unsaved) { close() }
    if (leaving) {
        if (s.unsure) {
            DhConfirmDialog(
                stringResource(R.string.student_edit_leave_title),
                stringResource(R.string.student_edit_leave_body),
                stringResource(R.string.student_edit_leave_stay),
                { leaving = false },
                stringResource(R.string.student_edit_leave_confirm),
                {
                    leaving = false
                    onDone(EditResult.Unknown)
                },
            )
        } else {
            DiscardDialog(onKeep = { leaving = false }) {
                leaving = false
                onClose()
            }
        }
    }

    val noClass = s.classes?.all { it.studying } == true
    Scaffold(
        topBar = { DhAppBar(title = titleText(s), onBack = close, backDescription = stringResource(R.string.class_form_close), backIcon = R.drawable.ic_close) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            if (!hasNetwork) DhOfflineBanner(stringResource(R.string.today_offline_title), stringResource(R.string.student_edit_offline))
            val scroll = rememberScrollState()
            // Banner điểm danh chờ gửi ở trên cùng: đưa về đó, kể cả khi vừa bấm nút ở dưới.
            LaunchedEffect(s.waiting) { if (s.waiting.isNotEmpty()) scroll.animateScrollTo(0) }
            Column(
                Modifier.weight(1f).verticalScroll(scroll).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                val p = s.profile
                when {
                    s.loadFailed -> DhEmptyState(
                        title = stringResource(R.string.change_load_failed),
                        description = null,
                        actionText = stringResource(R.string.retry),
                        onAction = viewModel::load,
                    )
                    p == null -> repeat(3) { DhSkeletonRow() }
                    noClass -> DhEmptyState(stringResource(R.string.change_no_class_title), stringResource(R.string.change_no_class_body), null, {})
                    else -> Form(s, p, hasNetwork, viewModel, str)
                }
            }
            if (!s.loadFailed && !noClass) {
                DhBottomActionBar {
                    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                        Problem(s, plan)
                        DhPrimaryButton(
                            if (plan.note == SaveNote.Unsure) stringResource(R.string.retry) else buttonText(s), viewModel::submit,
                            enabled = s.canSubmit && hasNetwork, loading = (s.saving && !s.confirming) || plan.opening, loadingText = stringResource(if (s.saving) R.string.onboarding_saving else R.string.status_return),
                        )
                    }
                }
            }
        }
    }
    if (s.confirming) ConfirmDialog(s, viewModel, str)
    PlanLimitDialog(viewModel.gate)
}

@Composable
private fun titleText(s: StudentChangeUiState): String = when {
    s.profile == null -> stringResource(R.string.status_section)
    s.kind == ChangeKind.LEAVE -> stringResource(R.string.change_title_leave, s.name)
    s.kind == ChangeKind.PAUSE -> stringResource(R.string.change_title_pause, s.name)
    s.kind == ChangeKind.LEAVE_CLASS -> stringResource(R.string.change_title_leave_class, s.name, s.leavingName.orEmpty())
    s.kind == ChangeKind.TRANSFER -> stringResource(R.string.change_title_transfer, s.name)
    else -> stringResource(R.string.change_title_return, s.name)
}

/** "Nghỉ hẳn từ 27/12"; chưa chọn lớp hoặc chưa có ngày dùng được thì bỏ ngày. */
@Composable
private fun buttonText(s: StudentChangeUiState): String {
    val on = s.date?.takeIf { s.dateBlock == null && (s.classes == null || s.classId != null) }?.let(DAY_MONTH::format)
    return when (s.kind) {
        ChangeKind.LEAVE -> if (on == null) stringResource(R.string.status_leave) else stringResource(R.string.change_leave_from, on)
        ChangeKind.PAUSE -> if (on == null) stringResource(R.string.status_pause) else stringResource(R.string.change_pause_from, on)
        ChangeKind.LEAVE_CLASS -> if (on == null) stringResource(R.string.change_confirm_leave_class_action) else stringResource(R.string.change_leave_class_from_button, on)
        ChangeKind.TRANSFER -> if (on == null) stringResource(R.string.change_confirm_transfer_action) else stringResource(R.string.change_transfer_from_button, on)
        else -> if (on == null) stringResource(R.string.status_return) else stringResource(R.string.change_return_from, on)
    }
}

/** Lỗi ngay trên nút. */
@Composable
private fun Problem(s: StudentChangeUiState, plan: PlanGateState) {
    if (s.lockedClass != null) {
        DhInfoBanner(stringResource(R.string.change_return_locked, s.lockedClass, s.name), null, Live, warning = true)
        return
    }
    if (plan.note != null) return PlanNoteLine(plan.note, SaveSubject.Return, buttonText(s))
    val text = when (val p = s.problem) {
        null -> return
        ChangeProblem.Conflict -> return DhInfoBanner(stringResource(R.string.change_conflict, s.name), stringResource(R.string.change_conflict_body), Live, warning = true)
        ChangeProblem.Unsure -> stringResource(R.string.fee_override_unsure)
        ChangeProblem.RateLimited -> stringResource(R.string.invite_rate_limited)
        ChangeProblem.PlanLimit -> stringResource(R.string.plan_limit_over)
        ChangeProblem.ReadOnlyClass -> stringResource(R.string.class_settings_read_only)
        is ChangeProblem.ClassChanged -> stringResource(R.string.change_class_changed, p.name)
        ChangeProblem.SaveFailed -> stringResource(R.string.fee_override_save_failed)
        is ChangeProblem.Rejected -> p.message
    }
    DhInfoBanner(text, null, Live, warning = true)
}

@Composable
private fun Form(s: StudentChangeUiState, p: StudentProfileDto, online: Boolean, vm: StudentChangeViewModel, str: Str) {
    val enabled = !s.locked
    if (s.waiting.isNotEmpty()) WaitingBanner(s, online, vm, str)
    val transfer = s.kind == ChangeKind.TRANSFER
    if (transfer) Text(stringResource(R.string.change_transfer_now, s.name, s.leavingName.orEmpty()), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    s.classes?.let { list ->
        ClassPicker(stringResource(if (transfer) R.string.change_pick_class_transfer else R.string.change_pick_class), list, s.classId, enabled, vm::pickClass) {
            if (transfer) transferClassText(it, s.discounts.isNotEmpty(), str) else returnClassText(it, str)
        }
    }
    if (s.classes != null && s.classId == null) {
        Muted(stringResource(R.string.change_pick_class_hint))
        return
    }
    if (s.overLimit) {
        if (s.classes == null) Muted(stringResource(R.string.plan_limit_return_wait))
        return
    }
    DateField(s, enabled, vm, str)
    if (s.asksDiscounts) KeepDiscounts(s, enabled, vm, str)
    if (s.kind != ChangeKind.RETURN && !transfer) ReasonField(s, enabled, vm)
    Column(Live, verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) { Impact(s, p, vm, str) }
}

/** Chuyển lớp: mang giảm trừ sang lớp mới (D4). */
@Composable
private fun KeepDiscounts(s: StudentChangeUiState, enabled: Boolean, vm: StudentChangeViewModel, str: Str) {
    DhListGroup {
        SwitchListRow(stringResource(R.string.change_keep_discounts), discountNames(s.discounts, s.leaving?.feeType, str), s.keepDiscounts, vm::setKeepDiscounts, enabled)
    }
    val cap = s.date?.takeIf { s.keepDiscounts }?.let { discountCap(s.discounts, it, str) } ?: return
    Text(cap, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun WaitingBanner(s: StudentChangeUiState, online: Boolean, vm: StudentChangeViewModel, str: Str) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val planLimited = s.waiting.all { it.planLimited }
    DhInfoBanner(
        stringResource(R.string.change_waiting_title, s.name),
        waitingText(s.kind, s.waiting, str),
        Live,
        actionText = stringResource(if (s.sending) R.string.change_waiting_sending else if (planLimited) R.string.attendance_discard_kept else R.string.change_waiting_send),
        onAction = { if (planLimited) asking = true else vm.sendWaiting() },
        warning = true,
        actionEnabled = !s.locked && (online || planLimited),
    )
    if (s.sendFailed && !planLimited) Text(stringResource(R.string.change_waiting_failed), Live, style = TeachHubText.caption, color = MaterialTheme.colorScheme.error)
    if (asking) {
        DhConfirmDialog(
            stringResource(R.string.attendance_discard_kept_title),
            stringResource(R.string.attendance_discard_kept_body),
            stringResource(R.string.attendance_discard_stay),
            { asking = false },
            stringResource(R.string.attendance_discard_kept),
            {
                asking = false
                vm.discardWaiting()
            },
        )
    }
}

@Composable
private fun DateField(s: StudentChangeUiState, enabled: Boolean, vm: StudentChangeViewModel, str: Str) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(
        when (s.kind) {
            ChangeKind.PAUSE -> R.string.change_date_pause
            ChangeKind.RETURN -> R.string.change_date_return
            ChangeKind.TRANSFER -> R.string.change_date_transfer
            else -> R.string.change_date_leave
        },
    )
    val problem = s.dateBlock?.takeIf { it.kind != null || it.message != null || s.date.isAfter(it.latestOn) }?.let { blockText(it, s.date, s.picked?.name, str) }
    val value = s.date?.let { formatDay(it.toString()) }.orEmpty()
    val focus = remember { FocusRequester() }
    val field = remember { BringIntoViewRequester() }
    // Ngày bị chặn: đưa cả ô ngày lẫn lý do vào màn, ô ngày nhận focus.
    LaunchedEffect(s.dateBlock) {
        if (s.dateBlock != null) {
            focus.requestFocus()
            field.bringIntoView()
        }
    }
    FormField(label, Modifier.fillMaxWidth().bringIntoViewRequester(field).then(Live), required = true, error = problem, helper = if (problem != null) null else dateHelper(s.kind, s.earliestOn, s.latestOn, str)) {
        SelectInput(
            value, null, isError = problem != null, onClick = { picking = true }, leadingIcon = R.drawable.ic_calendar_blank, enabled = enabled && s.date != null,
            modifier = Modifier.focusRequester(focus).focusable().semantics {
                contentDescription = "$label, $value"
                if (problem != null) error(problem)
            },
        )
    }
    if (s.dateMoved && s.date != null) Text(stringResource(R.string.change_date_moved, DAY_MONTH.format(s.date)), Live, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (picking) {
        val min = s.earliestOn?.let(LocalDate::parse)
        val max = s.latestOn?.let(LocalDate::parse)
        // Chưa có ngày nào hợp lệ thì để chọn tự do, server nói lý do.
        val open = min != null && max != null && min > max
        DateDialog(s.date, { picking = false }, minDate = min.takeUnless { open }, maxDate = max.takeUnless { open }, onPick = vm::setDate)
    }
}

private fun LocalDate?.isAfter(iso: String?) = this != null && iso != null && this > LocalDate.parse(iso)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReasonField(s: StudentChangeUiState, enabled: Boolean, vm: StudentChangeViewModel) {
    val label = stringResource(R.string.change_reason)
    if (!s.reasonRequired) {
        FormField(label, Modifier.fillMaxWidth()) { ReasonText(s.reasonText, vm::setReasonText, stringResource(R.string.change_reason_optional), null, enabled) }
        return
    }
    var picking by rememberSaveable { mutableStateOf(false) }
    val problem = if (s.showErrors && s.reason == null) stringResource(R.string.change_reason_pick) else null
    val value = s.reason?.let { stringResource(it.label) }.orEmpty()
    FormField(label, Modifier.fillMaxWidth().then(Live), required = true, error = problem) {
        SelectInput(
            value, stringResource(R.string.change_reason_pick), isError = problem != null, onClick = { picking = true }, enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = "$label, $value"
                if (problem != null) error(problem)
            },
        )
    }
    if (s.reason == LeaveReason.Other) {
        val missing = if (s.showErrors && s.reasonText.isBlank()) stringResource(R.string.change_reason_detail_error) else null
        val focus = remember { FocusRequester() }
        LaunchedEffect(missing) { if (missing != null) focus.requestFocus() }
        FormField(stringResource(R.string.change_reason_detail), Modifier.fillMaxWidth(), required = true, error = missing) {
            ReasonText(s.reasonText, vm::setReasonText, null, missing, enabled, Modifier.focusRequester(focus))
        }
    }
    if (picking) {
        ModalBottomSheet(onDismissRequest = { picking = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(
                Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                SheetHeader(label) { picking = false }
                DhListGroup(Modifier.selectableGroup()) {
                    LeaveReason.entries.forEachIndexed { i, r ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
                        RadioRow(stringResource(r.label), null, s.reason == r, true) {
                            vm.setReason(r)
                            picking = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasonText(value: String, onChange: (String) -> Unit, placeholder: String?, problem: String?, enabled: Boolean, modifier: Modifier = Modifier) = DhTextField(
    value = value,
    onValueChange = onChange,
    label = null,
    placeholder = placeholder,
    isError = problem != null,
    enabled = enabled,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    maxLines = 3,
    modifier = modifier.fillMaxWidth().semantics { if (problem != null) error(problem) },
)

@Composable
private fun ClassPicker(label: String, classes: List<ReturnClass>, picked: String?, enabled: Boolean, onPick: (String) -> Unit, subtitle: (ReturnClass) -> String?) {
    DhSectionLabel(label)
    DhListGroup(Modifier.selectableGroup()) {
        classes.forEachIndexed { i, c ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
            RadioRow(c.name, subtitle(c), c.classId == picked, enabled && c.open) { onPick(c.classId) }
        }
    }
}

/** Chạm cả hàng; hàng khóa vẫn đọc được lý do ở phụ đề. */
@Composable
private fun RadioRow(title: String, subtitle: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(Dimens.spacingContent),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingPage),
    ) {
        DhRadio(selected)
        Column(Modifier.weight(1f)) {
            Text(title, style = TeachHubText.body, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            if (subtitle != null) Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
    }
}

/** Khối "KHI…": số của server, hoặc vì sao chưa có. */
@Composable
private fun ColumnScope.Impact(s: StudentChangeUiState, p: StudentProfileDto, vm: StudentChangeViewModel, str: Str) {
    DhSectionLabel(
        stringResource(
            when (s.kind) {
                ChangeKind.PAUSE -> R.string.change_when_pause
                ChangeKind.LEAVE_CLASS -> R.string.change_when_leave_class
                ChangeKind.RETURN -> R.string.change_when_return
                ChangeKind.TRANSFER -> R.string.change_when_transfer
                else -> R.string.change_when_leave
            },
            s.name,
        ),
    )
    val i = s.impact
    when {
        s.previewing -> repeat(3) { DhSkeletonRow() }
        s.dateBlock != null -> Muted(stringResource(R.string.change_wait_date))
        s.previewFailed -> {
            Muted(stringResource(R.string.change_impact_failed))
            Box { DhTextButton(stringResource(R.string.retry), vm::retryPreview, enabled = !s.locked) }
        }
        s.waiting.isNotEmpty() -> Muted(stringResource(R.string.change_wait_attendance))
        i != null -> {
            val rows = impactRows(s.kind, p, s.enrollmentId, s.picked?.name, i, str)
            if (rows.isNotEmpty()) DhListGroup { rows.forEach { ImpactLine(it) } }
            impactNotes(s.kind, p, s.enrollmentId, LocalDate.parse(i.effectiveOn), s.picked, s.missing, str, today = LocalDate.parse(i.latestOn).minusDays(1)).forEach {
                Text(it, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ImpactLine(row: ImpactRow) {
    val stacked = stackedText()
    val money: (@Composable () -> Unit)? = row.amount?.let { { Text(signedVnd(it), style = TeachHubText.bodyBold) } }
    DhListRow(row.title, Modifier.semantics(mergeDescendants = true) {}, subtitle = row.subtitle, below = money.takeIf { stacked }, trailing = money.takeUnless { stacked })
}

@Composable
private fun Muted(text: String) = Text(text, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Hộp W09, W19: số vừa tính lại. */
@Composable
private fun ConfirmDialog(s: StudentChangeUiState, vm: StudentChangeViewModel, str: Str) {
    val p = s.profile ?: return
    val i = s.impact ?: return
    val (title, action) = when (s.kind) {
        ChangeKind.TRANSFER -> stringResource(R.string.change_confirm_transfer_title, s.name, s.picked?.name.orEmpty()) to R.string.change_confirm_transfer_action
        ChangeKind.LEAVE_CLASS -> stringResource(R.string.change_confirm_leave_class_title, s.name, s.leavingName.orEmpty()) to R.string.change_confirm_leave_class_action
        else -> stringResource(R.string.change_confirm_leave_title, s.name) to R.string.status_leave
    }
    DhDialog(vm::dismissConfirm, buttons = {
        DhDialogButtons(
            stringResource(R.string.change_review), vm::dismissConfirm,
            stringResource(action), vm::confirm,
            loading = s.saving, loadingText = stringResource(R.string.onboarding_saving),
        )
    }) {
        Text(title, style = TeachHubText.h3)
        Text(confirmBody(s.kind, p, s.enrollmentId, i, str, s.picked, s.keepDiscounts), style = TeachHubText.body)
    }
}
