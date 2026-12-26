package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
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
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

/**
 * [T11d] Công nợ của học sinh: nợ ròng, hóa đơn, khoản thu, lời nhắc; chạm hóa đơn mở T10a. Chỉ xem.
 * [name] lấy từ nơi mở, hiện trên thanh đầu khi đang tải. Tải lại mỗi lần hiện ra, kể cả quay về từ T10a.
 */
@Composable
fun StudentDebtScreen(vm: StudentDebtViewModel, name: String, zone: ZoneId, onBack: () -> Unit, onOpenInvoice: (String) -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    val snackbar = remember { SnackbarHostState() }
    val refreshFailed = stringResource(R.string.today_refresh_failed)
    LaunchedEffect(s.refreshError) {
        if (!s.refreshError) return@LaunchedEffect
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(refreshFailed)
        vm.refreshErrorShown()
    }
    val debt = s.debt
    Scaffold(
        topBar = {
            DhAppBar(
                title = debt?.studentName ?: name,
                subtitle = debt?.let { d -> classText(d.enrollments.map { it.className }) },
                onBack = onBack,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                debt != null -> DebtBody(debt, zone, onOpenInvoice)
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
private fun DebtBody(d: StudentReceivableHistoryDto, zone: ZoneId, onOpenInvoice: (String) -> Unit) {
    val today = LocalDate.now(zone)
    val (open, other) = d.invoices.partition(::isOpenInvoice)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        NetCard(d, today)
        if (open.isNotEmpty()) {
            Section(stringResource(R.string.debt_section_open, open.size))
            open.forEach { OpenInvoiceCard(it, today) { onOpenInvoice(it.id) } }
        }
        Section(stringResource(R.string.debt_section_payments))
        if (d.payments.isEmpty()) Caption(stringResource(R.string.debt_no_payments)) else DhListGroup { d.payments.forEach { PaymentRow(it) } }
        if (d.payments.size >= DEBT_PAYMENTS_MAX) Caption(stringResource(R.string.debt_payments_cap, DEBT_PAYMENTS_MAX))
        if (other.isNotEmpty()) {
            Section(stringResource(R.string.debt_section_other))
            DhListGroup { other.forEach { OtherInvoiceRow(it) { onOpenInvoice(it.id) } } }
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
private fun NetCard(d: StudentReceivableHistoryDto, today: LocalDate) {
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
        autoDunning(d)?.let { on ->
            MoneyLine(stringResource(R.string.debt_auto_dunning), stringResource(if (on) R.string.debt_auto_dunning_on else R.string.debt_auto_dunning_off))
        }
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
private fun OpenInvoiceCard(inv: ReceivableInvoiceDto, today: LocalDate, onClick: () -> Unit) {
    val status = rowStatus(inv.status)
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
    }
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
private fun PaymentRow(p: ReceivablePaymentDto) {
    val method = when (p.method) {
        "bank_transfer" -> stringResource(R.string.debt_method_transfer)
        "cash" -> stringResource(R.string.debt_method_cash)
        else -> null
    }
    val voided = p.voidedAt != null
    DhListRow(
        title = formatVnd(p.amount),
        subtitle = listOfNotNull(
            listOfNotNull(method, day(p.paidOn, DMY), p.invoiceCode).joinToString(" · "),
            p.note?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.debt_payment_note, it) },
            p.voidReason?.takeIf { voided && it.isNotBlank() }?.let { stringResource(R.string.debt_payment_void_reason, it) },
        ).joinToString("\n"),
        trailing = if (voided) ({ DhChip(stringResource(R.string.fees_status_void), style = DhChipStyle.Filled) }) else null,
    )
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
