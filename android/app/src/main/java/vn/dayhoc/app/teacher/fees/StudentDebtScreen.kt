package vn.dayhoc.app.teacher.fees

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.InvoiceBadgeChip
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.invoiceBadge
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

/**
 * [T11d] Công nợ của học sinh: nợ ròng, hóa đơn, khoản thu, lời nhắc; chạm hóa đơn mở T10a. Ghi thu (T11a), hủy khoản thu (T11e), gửi lời nhắc (T11f).
 * Hóa đơn còn lần ghi chưa rõ kết quả: chỉ gửi lại, hoặc đối chiếu ở mục Khoản thu (L16b).
 * [name] lấy từ nơi mở, hiện trên thanh đầu khi đang tải. Tải lại mỗi lần hiện ra, kể cả quay về từ T10a.
 */
@Composable
fun StudentDebtScreen(
    vm: StudentDebtViewModel,
    name: String,
    zone: ZoneId,
    onBack: () -> Unit,
    onOpenInvoice: (String) -> Unit,
    onOpenClaim: (invoiceId: String) -> Unit,
    claimDone: MutableStateFlow<ClaimDone?>,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    val snackbar = remember { SnackbarHostState() }
    ClaimDoneEffect(claimDone, snackbar)
    val refreshFailed = stringResource(R.string.today_refresh_failed)
    LaunchedEffect(s.refreshError) {
        if (!s.refreshError) return@LaunchedEffect
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(refreshFailed)
        vm.refreshErrorShown()
    }
    val debt = s.debt
    UnsavedChanges.Report(
        // Lần ghi thu chưa rõ kết quả đã lưu trên máy, rời màn không mất.
        unsaved = s.voiding != null && s.voidReason.isNotBlank() || s.record?.let { s.attemptFor(it.invoice.id) == null } == true,
        saving = s.dunning.busy || s.sending || s.record?.sending == true || s.resending != null,
        prompt = if (s.voiding != null && s.writeError?.unsure == true) DiscardPrompt.Sent else DiscardPrompt.Form,
    )
    // Đang đổi nhắc nợ từng lớp: rời màn sẽ bỏ dở các lớp sau.
    BackHandler(enabled = s.dunning.busy) {}
    val scope = rememberCoroutineScope()
    val noticeText = when (val n = s.notice) {
        null -> null
        is DebtNotice.PaymentVoided -> stringResource(R.string.debt_void_done, formatVnd(n.amount))
        DebtNotice.PaymentGone -> stringResource(R.string.debt_void_gone)
        DebtNotice.ReminderSent -> stringResource(R.string.debt_remind_done, debt?.studentName ?: name)
        DebtNotice.InvoiceGone -> stringResource(R.string.fees_write_not_found)
        is DebtNotice.PaymentRecorded -> stringResource(R.string.record_done, formatVnd(n.amount))
        DebtNotice.RecordedThenVoided -> stringResource(R.string.record_done_voided)
        is DebtNotice.NotRecorded -> stringResource(
            when (n.why) {
                RecordBlock.ClaimPending -> R.string.record_blocked_claim
                RecordBlock.Paid -> R.string.record_blocked_paid
                RecordBlock.Void -> R.string.record_blocked_void
                RecordBlock.Carried -> R.string.record_blocked_carried
                null -> R.string.record_error_generic
            },
        )
        is DebtNotice.AttemptSeen -> stringResource(R.string.unsure_seen_done, formatVnd(n.amount))
        is DebtNotice.AttemptDiscarded -> stringResource(R.string.unsure_discard_done, formatVnd(n.amount))
        DebtNotice.ResendOffline -> stringResource(R.string.unsure_still)
        is DebtNotice.DunningChanged -> stringResource(if (n.on) R.string.debt_dunning_on_done else R.string.debt_dunning_off_done, debt?.studentName ?: name)
        DebtNotice.DunningFailed -> stringResource(R.string.debt_dunning_failed)
        DebtNotice.StoreFailed -> stringResource(R.string.unsure_store_failed)
    }
    LaunchedEffect(s.notice) {
        if (noticeText == null) return@LaunchedEffect
        // Snackbar chạy ở scope của màn: noticeShown() đổi khóa sẽ hủy effect này.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(noticeText)
        }
        vm.noticeShown()
    }
    s.voiding?.let { VoidPaymentDialog(it, s, autoReminds = debt != null && autoDunning(debt) == true, vm) }
    s.reminding?.let { RemindDialog(it, debt?.studentName ?: name, s, zone, vm) }
    // Tăng một = cuộn tới mục Khoản thu.
    var toPayments by remember { mutableIntStateOf(0) }
    if (debt != null) {
        s.record?.let {
            RecordPaymentSheet(it, debt, s, zone, vm, onViewPayments = {
                vm.dismissRecord()
                toPayments++
            })
        }
    }
    s.discarding?.let { DiscardDialog(it, vm) }
    s.rejection?.let { r ->
        DhDialog(vm::dismissRejection, buttons = { DhPrimaryButton(stringResource(R.string.debt_remind_close), vm::dismissRejection) }) {
            DialogTitle(stringResource(R.string.debt_remind_rejected))
            Text(rejectionText(r, debt?.studentName ?: name, zone), style = TeachHubText.body)
        }
    }
    Scaffold(
        topBar = {
            DhAppBar(
                title = debt?.studentName ?: name,
                subtitle = debt?.let { d -> classText(d.enrollments.map { it.className }) },
                onBack = { if (!s.dunning.busy) onBack() },
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                debt != null -> DebtBody(debt, s, zone, onOpenInvoice, onOpenClaim, vm, toPayments) { toPayments++ }
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.debt_not_found),
                    description = null,
                    actionText = stringResource(R.string.back),
                    onAction = onBack,
                    illustration = DhIllustrationType.Wallet,
                )
                s.failed -> DhEmptyState(
                    title = stringResource(R.string.debt_load_failed),
                    description = stringResource(R.string.debts_check_network),
                    actionText = stringResource(R.string.retry),
                    onAction = vm::refresh,
                    illustration = DhIllustrationType.Wallet,
                )
                else -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    repeat(3) { DhSkeletonCard() }
                }
            }
        }
    }
}

@Composable
private fun DebtBody(
    d: StudentReceivableHistoryDto,
    s: StudentDebtUiState,
    zone: ZoneId,
    onOpenInvoice: (String) -> Unit,
    onOpenClaim: (invoiceId: String) -> Unit,
    vm: StudentDebtViewModel,
    toPayments: Int,
    onViewPayments: () -> Unit,
) {
    val today = LocalDate.now(zone)
    val (open, other) = d.invoices.partition(::isOpenInvoice)
    val scroll = rememberScrollState()
    var paymentsTop by remember { mutableIntStateOf(0) }
    val paymentsFocus = remember { FocusRequester() }
    LaunchedEffect(toPayments) {
        if (toPayments == 0) return@LaunchedEffect
        paymentsFocus.requestFocus()
        scroll.animateScrollTo(paymentsTop)
    }
    val card: @Composable (ReceivableInvoiceDto) -> Unit = { inv ->
        InvoiceCard(
            inv, today, s, vm,
            onViewPayments = onViewPayments,
            onOpenClaim = { onOpenClaim(inv.id) },
            onClick = { onOpenInvoice(inv.id) },
        )
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        if (s.attemptsUnread) {
            DhInfoBanner(
                stringResource(R.string.unsure_unread_title),
                stringResource(R.string.unsure_unread_body),
                actionText = stringResource(R.string.retry),
                onAction = vm::refresh,
                warning = true,
                actionEnabled = !s.loading,
            )
        }
        NetCard(d, today, s.dunning, vm)
        if (open.isNotEmpty()) {
            Section(stringResource(R.string.debt_section_open, open.size))
            open.forEach { card(it) }
        }
        Section(
            stringResource(R.string.debt_section_payments),
            Modifier.onGloballyPositioned { paymentsTop = it.positionInParent().y.toInt() }.focusRequester(paymentsFocus).focusable(),
        )
        s.attempts.forEach { a -> ReconcileCard(a, listed = d.invoices.any { it.id == a.mark.invoiceId }, s, zone, vm) }
        if (d.payments.isEmpty()) Caption(stringResource(R.string.debt_no_payments)) else DhListGroup { d.payments.forEach { PaymentRow(it) { vm.askVoid(it) } } }
        if (d.payments.size >= DEBT_PAYMENTS_MAX) Caption(stringResource(R.string.debt_payments_cap, DEBT_PAYMENTS_MAX))
        if (other.isNotEmpty()) {
            Section(stringResource(R.string.debt_section_other))
            val (unsure, settled) = other.partition { s.attemptFor(it.id) != null }
            unsure.forEach { card(it) }
            if (settled.isNotEmpty()) DhListGroup { settled.forEach { OtherInvoiceRow(it) { onOpenInvoice(it.id) } } }
        }
        if (d.invoices.size >= DEBT_INVOICES_MAX) Caption(stringResource(R.string.debt_invoices_cap, DEBT_INVOICES_MAX))
        val reminders = sentReminders(d)
        Section(stringResource(R.string.debt_section_reminders))
        if (reminders.isEmpty()) Caption(stringResource(R.string.debt_no_reminders)) else DhListGroup { reminders.forEach { ReminderRow(it, zone) } }
        if (d.reminders.size >= DEBT_REMINDERS_MAX) Caption(stringResource(R.string.debt_reminders_cap, DEBT_REMINDERS_MAX))
    }
}

/** Thẻ nợ ròng: số nợ, chip, dòng chênh khi có số dư sổ, hạn, nhắc tự động. */
@Composable
private fun NetCard(d: StudentReceivableHistoryDto, today: LocalDate, dunning: DunningSwitch, vm: StudentDebtViewModel) {
    DhCard {
        Caption(stringResource(R.string.fees_invoice_remaining))
        Text(formatVnd(d.outstandingAmount), style = TeachHubText.h1, color = MaterialTheme.colorScheme.onSurface)
        when (val chip = netChip(d, today)) {
            null -> Unit
            is NetChip.ByDue -> DhChip(
                dueText(chip.due),
                style = when (chip.due) {
                    is DueState.Overdue -> DhChipStyle.DangerFilled
                    DueState.Today -> DhChipStyle.Warning
                    is DueState.Due -> DhChipStyle.Outline
                },
            )
            NetChip.StillOpen -> DhChip(stringResource(R.string.debt_chip_still_open), style = DhChipStyle.Warning)
            NetChip.Settled -> DhChip(stringResource(R.string.debt_chip_settled), style = DhChipStyle.Success)
        }
        if (neverInvoiced(d)) Caption(stringResource(R.string.debt_never_invoiced))
        val ledger = d.ledgerBalanceAmount
        if (ledger != 0L) {
            MoneyLine(stringResource(R.string.debt_on_invoices), formatVnd(d.invoiceOutstandingAmount))
            MoneyLine(stringResource(if (ledger > 0) R.string.debt_ledger_debt else R.string.debt_ledger_credit), signedVnd(ledger))
        }
        val note: @Composable () -> Unit = { ledgerNote(d)?.let { Caption(stringResource(ledgerNoteRes(it))) } }
        // Nợ cũ: câu giải thích đứng ngay dưới dòng chênh; trả thừa: sau dòng hạn (mẫu TR11, TR12).
        if (ledger > 0) note()
        dueNote(d)?.let { due ->
            val res = when (due.kind) {
                DueNoteKind.Plain -> R.string.debts_due_on
                DueNoteKind.Original -> R.string.debt_due_original
                DueNoteKind.Carried -> R.string.debt_due_carried
            }
            Caption(stringResource(res, DMY.format(due.date)))
        }
        if (ledger < 0) note()
        // Server cũ không cho biết công tắc chung thì bỏ dòng này.
        if (d.tenantDunningEnabled != null) DunningRow(d, dunning, vm)
    }
}

/** V23: công tắc nhắc nợ của em, áp cho mọi lớp đang học. */
@Composable
private fun DunningRow(d: StudentReceivableHistoryDto, dunning: DunningSwitch, vm: StudentDebtViewModel) {
    val online by vm.online.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val title = stringResource(R.string.debt_auto_dunning)
    if (d.enrollments.isEmpty()) {
        MoneyLine(title, stringResource(if (d.dunningEnabled) R.string.debt_auto_dunning_on else R.string.debt_auto_dunning_off))
        Caption(stringResource(R.string.debt_dunning_no_class))
        return
    }
    val spoken = stringResource(R.string.debt_dunning_spoken, d.studentName)
    val enabled = online && !dunning.busy && !dunning.unknown
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(d.dunningEnabled, enabled = enabled, role = Role.Switch, onValueChange = vm::setDunning)
            .defaultMinSize(minHeight = 48.dp)
            .semantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.clearAndSetSemantics {}, style = TeachHubText.body, color = colors.onSurface)
            Text(stringResource(R.string.debt_dunning_scope, d.studentName), Modifier.clearAndSetSemantics {}, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        if (dunning.busy) DhSpinner(small = true) else DhSwitch(d.dunningEnabled, null, enabled = enabled)
    }
    if (d.tenantDunningEnabled == false) Caption(stringResource(R.string.debt_dunning_tenant_off))
    val polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (dunning.unknown) {
        DhInfoBanner(
            stringResource(R.string.debt_dunning_unknown), null, polite,
            actionText = stringResource(R.string.debt_dunning_reload), onAction = vm::refresh, warning = true,
        )
    } else if (dunning.unsaved.isNotEmpty() && !dunning.busy) {
        val classes = dunning.unsaved.joinToString(", ") { it.className }
        DhInfoBanner(
            stringResource(if (dunning.on) R.string.debt_dunning_partial_on else R.string.debt_dunning_partial_off),
            if (dunning.on) stringResource(R.string.debt_dunning_partial_on_body, classes) else stringResource(R.string.debt_dunning_partial_off_body, classes, d.studentName),
            polite,
            actionText = stringResource(R.string.retry), onAction = { vm.setDunning(dunning.on) }, warning = true, actionEnabled = online,
        )
    }
}

private fun ledgerNoteRes(n: LedgerNote): Int = when (n) {
    LedgerNote.DebtNextInvoice -> R.string.debt_ledger_debt_next
    LedgerNote.DebtNoClass -> R.string.debt_ledger_debt_no_class
    LedgerNote.CreditNextInvoice -> R.string.debt_ledger_credit_next
    LedgerNote.CreditNoClass -> R.string.debt_ledger_credit_no_class
    LedgerNote.CreditNextInvoiceOpen -> R.string.debt_ledger_credit_next_open
    LedgerNote.CreditNoClassOpen -> R.string.debt_ledger_credit_no_class_open
}

@Composable
private fun InvoiceCard(inv: ReceivableInvoiceDto, today: LocalDate, s: StudentDebtUiState, vm: StudentDebtViewModel, onViewPayments: () -> Unit, onOpenClaim: () -> Unit, onClick: () -> Unit) {
    val status = rowStatus(inv.status)
    val unsure = s.attemptFor(inv.id)
    DhCard(onClick = onClick, onClickLabel = stringResource(R.string.debt_open_invoice)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.debt_invoice_title, periodLabel(inv.periodMonth)),
                Modifier.weight(1f),
                style = TeachHubText.bodyBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            DhChevron()
        }
        if (status == InvoiceStatus.PendingConfirmation) {
            DhChip(stringResource(R.string.fees_status_pending), style = DhChipStyle.Dashed)
        } else {
            invoiceBadge(status, inv.dueDate, inv.remainingAmount, today)?.let { InvoiceBadgeChip(it, inv.dueDate) }
        }
        MoneyLine(stringResource(R.string.fees_invoice_remaining), formatVnd(inv.remainingAmount))
        val paid = if (inv.paidAmount > 0) {
            stringResource(R.string.debt_paid_of, formatVnd(inv.paidAmount), formatVnd(inv.totalAmount))
        } else {
            stringResource(R.string.fees_status_issued)
        }
        Caption(listOfNotNull(inv.code, paid).joinToString(" · "))
        if (unsure != null) {
            UnsureActions(unsure, s, vm, onViewPayments)
            return@DhCard
        }
        if (canRecord(inv) && !s.attemptsUnread) {
            DhPrimaryButton(stringResource(R.string.record_action), { vm.askRecord(inv) })
            DhSecondaryButton(stringResource(R.string.debt_remind), { vm.askRemind(inv) }, Modifier.fillMaxWidth())
        }
        if (status == InvoiceStatus.PendingConfirmation) {
            PendingClaimEntry(onOpenClaim)
        }
    }
}

/** Banner và lối xử lý thay nút ghi thu và nhắc khi hóa đơn còn lần ghi chưa rõ (TR62, TR64, TR65). */
@Composable
private fun UnsureActions(a: UnsureAttempt, s: StudentDebtUiState, vm: StudentDebtViewModel, onViewPayments: () -> Unit) {
    val problem = a.problem
    val refused = problem?.refused == true
    DhInfoBanner(
        if (refused) stringResource(R.string.unsure_refused_title) else stringResource(R.string.unsure_card_title, formatVnd(a.body.amount)),
        when {
            refused -> "${problemReason(problem)} ${stringResource(R.string.unsure_refused_check)}"
            !a.resendable -> stringResource(R.string.unsure_expired)
            problem != null -> problemReason(problem)
            else -> stringResource(R.string.unsure_card_body)
        },
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        warning = true,
    )
    val sending = s.resending == a.mark.invoiceId
    val resend = { vm.resend(a.mark.invoiceId) }
    if (a.resendable && !refused) {
        ResendButton(sending, resend)
        return
    }
    DhPrimaryButton(stringResource(R.string.unsure_view_payments), onViewPayments, loading = sending, loadingText = stringResource(R.string.unsure_resending))
    if (a.resendable) DhTextButton(stringResource(R.string.unsure_resend), resend, Modifier.fillMaxWidth(), enabled = !sending)
}

/** Khối đối chiếu đầu mục Khoản thu, mỗi lần ghi chưa rõ một khối. [listed] = hóa đơn có thẻ riêng ở trên. */
@Composable
private fun ReconcileCard(a: UnsureAttempt, listed: Boolean, s: StudentDebtUiState, zone: ZoneId, vm: StudentDebtViewModel) {
    val id = a.mark.invoiceId
    DhCard {
        if (!listed) {
            a.problem?.let { Text(problemReason(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TeachHubText.body) }
            if (a.resendable) ResendButton(s.resending == id) { vm.resend(id) }
        }
        Text(
            stringResource(R.string.unsure_question, formatVnd(a.body.amount), a.mark.invoiceCode.orEmpty()),
            style = TeachHubText.bodyBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        when {
            s.loading -> Caption(stringResource(R.string.unsure_loading))
            s.fresh -> Caption(stringResource(R.string.unsure_detail, methodText(a.body.method).orEmpty(), day(a.body.paidOn, DMY).orEmpty(), sentAt(a, zone)))
            else -> {
                Caption(stringResource(R.string.unsure_not_loaded))
                DhTextButton(stringResource(R.string.retry), vm::refresh, Modifier.fillMaxWidth())
            }
        }
        DhSecondaryButton(stringResource(R.string.unsure_seen), { vm.markSeen(id) }, Modifier.fillMaxWidth(), enabled = s.canReconcile)
        DhSecondaryButton(stringResource(R.string.unsure_discard), { vm.askDiscard(id) }, Modifier.fillMaxWidth(), enabled = s.canReconcile)
    }
}

/** TR67. */
@Composable
private fun DiscardDialog(a: UnsureAttempt, vm: StudentDebtViewModel) = DhDialog(vm::dismissDiscard, buttons = {
    DhDialogButtons(stringResource(R.string.back), vm::dismissDiscard, stringResource(R.string.unsure_discard_confirm), vm::confirmDiscard)
}) {
    DialogTitle(stringResource(R.string.unsure_discard_title, formatVnd(a.body.amount)))
    Text(stringResource(R.string.unsure_discard_body, a.mark.invoiceCode.orEmpty()), style = TeachHubText.body)
    Text(stringResource(R.string.unsure_discard_warning), style = TeachHubText.body)
}

@Composable
private fun OtherInvoiceRow(inv: ReceivableInvoiceDto, onClick: () -> Unit) {
    val status = stringResource(
        when (rowStatus(inv.status)) {
            InvoiceStatus.Paid -> R.string.fees_status_paid
            InvoiceStatus.Void -> R.string.fees_status_void
            // Hết còn nợ mà chưa trả đủ: phần còn lại đã sang hóa đơn kỳ sau.
            else -> R.string.invoice_badge_carried
        },
    )
    DhListRow(
        title = stringResource(R.string.debt_invoice_title, periodLabel(inv.periodMonth)),
        subtitle = listOfNotNull(inv.code, status).joinToString(" · "),
        onClick = onClick,
        trailing = {
            Amount(inv.totalAmount)
            DhChevron()
        },
    )
}

@Composable
private fun PaymentRow(p: ReceivablePaymentDto, onVoid: () -> Unit) {
    val method = methodText(p.method)
    val voided = p.voidedAt != null
    DhListRow(
        title = formatVnd(p.amount),
        subtitle = listOfNotNull(
            listOfNotNull(method, day(p.paidOn, DMY), p.invoiceCode).joinToString(" · "),
            p.note?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.debt_payment_note, it) },
            p.voidReason?.takeIf { voided && it.isNotBlank() }?.let { stringResource(R.string.debt_payment_void_reason, it) },
        ).joinToString("\n"),
        trailing = { if (voided) DhChip(stringResource(R.string.fees_status_void), style = DhChipStyle.Filled) else PaymentMenu(onVoid) },
    )
}

@Composable
private fun PaymentMenu(onVoid: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        DhIconButton(R.drawable.ic_dots_three, stringResource(R.string.fees_invoice_more), { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.debt_void_action), style = TeachHubText.body) },
                onClick = {
                    open = false
                    onVoid()
                },
            )
        }
    }
}

/** [T11e] Hủy khoản thu: nói số tiền và hậu quả, lý do bắt buộc. Lỗi hiện ngay trong hộp, đang gửi thì khóa cả hộp. */
@Composable
private fun VoidPaymentDialog(p: ReceivablePaymentDto, s: StudentDebtUiState, autoReminds: Boolean, vm: StudentDebtViewModel) {
    val reasonFocus = remember { FocusRequester() }
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(s.writeError) { if (s.writeError != null) errorView.bringIntoView() }
    DhDialog(vm::dismissVoid, buttons = {
        DhDialogButtons(
            stringResource(R.string.debt_void_keep),
            vm::dismissVoid,
            stringResource(R.string.debt_void_action),
            {
                vm.confirmVoid()
                if (vm.state.value.voidProblem != null) reasonFocus.requestFocus()
            },
            loading = s.sending,
            loadingText = stringResource(R.string.fees_void_sending),
        )
    }) {
        DialogTitle(stringResource(R.string.debt_void_title, formatVnd(p.amount)))
        val inv = s.voidInvoice
        val removed = inv?.let { overpaidRemoved(it, p.amount) }
        val code = inv?.code ?: p.invoiceCode.orEmpty()
        val effect = when {
            inv == null -> stringResource(R.string.debt_void_effect_unknown, code)
            removed == 0L -> stringResource(R.string.debt_void_effect, code, periodLabel(inv.periodMonth))
            else -> stringResource(R.string.debt_void_effect_over, code, periodLabel(inv.periodMonth))
        }
        Text(effect, style = TeachHubText.body)
        if (removed != null && removed > 0) Text(stringResource(R.string.debt_void_overpaid, formatVnd(removed)), style = TeachHubText.body)
        Text(stringResource(if (autoReminds) R.string.debt_void_parent_reminded else R.string.debt_void_parent), style = TeachHubText.body)
        Text(stringResource(R.string.debt_void_final), style = TeachHubText.body)
        DhTextField(
            value = s.voidReason,
            onValueChange = vm::setVoidReason,
            label = stringResource(R.string.fees_void_reason),
            placeholder = stringResource(R.string.debt_void_reason_hint),
            supportingText = problemText(s.voidProblem, null, REASON_MAX),
            isError = s.voidProblem != null,
            enabled = !s.sending,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().focusRequester(reasonFocus),
        )
        s.writeError?.let { ErrorText(stringResource(debtWriteErrorRes(it, R.string.debt_void_network, R.string.debt_void_failed)), Modifier.bringIntoViewRequester(errorView)) }
    }
}

/** [T11f] Gửi lời nhắc cho một hóa đơn. */
@Composable
private fun RemindDialog(inv: ReceivableInvoiceDto, studentName: String, s: StudentDebtUiState, zone: ZoneId, vm: StudentDebtViewModel) {
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(s.writeError) { if (s.writeError != null) errorView.bringIntoView() }
    DhDialog(vm::dismissRemind, buttons = {
        DhDialogButtons(
            stringResource(R.string.cancel),
            vm::dismissRemind,
            stringResource(R.string.debt_remind_confirm),
            vm::confirmRemind,
            loading = s.sending,
            loadingText = stringResource(R.string.debt_remind_sending),
        )
    }) {
        DialogTitle(stringResource(R.string.debt_remind_title, studentName))
        val due = when (val d = invoiceDue(inv.dueDate, LocalDate.now(zone))) {
            null -> ""
            is DueState.Overdue -> stringResource(R.string.debt_remind_overdue, d.days)
            DueState.Today -> stringResource(R.string.debt_remind_due_today)
            is DueState.Due -> stringResource(R.string.debt_remind_due, DM.format(d.date))
        }
        val amount = formatVnd(inv.remainingAmount)
        Text(stringResource(R.string.debt_remind_body, periodLabel(inv.periodMonth), inv.code.orEmpty(), amount, due), style = TeachHubText.body)
        Text(stringResource(R.string.debt_remind_quiet), style = TeachHubText.body)
        s.writeError?.let { ErrorText(stringResource(debtWriteErrorRes(it, R.string.debt_remind_network, R.string.debt_remind_failed)), Modifier.bringIntoViewRequester(errorView)) }
    }
}

private fun debtWriteErrorRes(e: InvoiceWriteError, network: Int, failed: Int): Int = when (e) {
    InvoiceWriteError.Network -> network
    InvoiceWriteError.InProgress -> R.string.fees_error_in_progress
    InvoiceWriteError.RateLimited -> R.string.fees_error_rate
    else -> failed
}

@Composable
private fun rejectionText(r: RemindRejection, studentName: String, zone: ZoneId): String = when (r) {
    is RemindRejection.TooSoon -> r.until?.let { stringResource(R.string.debt_remind_too_soon, timeDay(it, zone)) } ?: stringResource(R.string.debt_remind_too_soon_unknown)
    RemindRejection.NoParentAccount -> stringResource(R.string.debt_remind_no_parent, studentName)
    RemindRejection.StudentLeft -> stringResource(R.string.debt_remind_left, studentName)
    RemindRejection.ClassDunningDisabled -> stringResource(R.string.debt_remind_class_off)
    RemindRejection.Settled -> stringResource(R.string.debt_remind_settled)
    is RemindRejection.Changed -> stringResource(
        when (r.status) {
            InvoiceStatus.Paid -> R.string.debt_remind_changed_paid
            InvoiceStatus.Void -> R.string.debt_remind_changed_void
            else -> R.string.debt_remind_changed_pending
        },
    )
    RemindRejection.Other -> stringResource(R.string.debt_remind_other)
}

@Composable
private fun ReminderRow(r: ReceivableReminderDto, zone: ZoneId) {
    val kind = stringResource(if (r.kind == "manual") R.string.debt_reminder_manual else R.string.debt_reminder_auto)
    val offset = when {
        r.offsetDays > 0 -> stringResource(R.string.debt_reminder_overdue, r.offsetDays)
        r.offsetDays < 0 -> stringResource(R.string.debt_reminder_before, abs(r.offsetDays))
        else -> stringResource(R.string.debt_reminder_due)
    }
    DhListRow(
        title = "$kind · ${timeDay(r.sentAt ?: r.scheduledFor, zone)}",
        subtitle = listOfNotNull(r.invoiceCode, offset).joinToString(" · "),
    )
}
