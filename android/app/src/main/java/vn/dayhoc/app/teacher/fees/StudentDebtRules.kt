package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// Luật của màn Công nợ của học sinh (T11d).

/** Trần số bản ghi server trả về; chạm trần thì màn ghi rõ "gần nhất". */
const val DEBT_INVOICES_MAX = 24
const val DEBT_PAYMENTS_MAX = 50
const val DEBT_REMINDERS_MAX = 50

/** Hóa đơn còn nợ, gồm cả đang chờ xác nhận chuyển khoản; trạng thái lạ coi như đã phát hành. */
fun isOpenInvoice(inv: ReceivableInvoiceDto): Boolean = inv.remainingAmount > 0 &&
    when (rowStatus(inv.status)) {
        InvoiceStatus.Issued, InvoiceStatus.PartiallyPaid, InvoiceStatus.PendingConfirmation -> true
        InvoiceStatus.Draft, InvoiceStatus.Paid, InvoiceStatus.Void -> false
    }

/** Chip của thẻ nợ ròng. */
sealed interface NetChip {
    data class ByDue(val due: DueState) : NetChip
    data object StillOpen : NetChip
    data object Settled : NetChip
}

/** `null` = không chip: chưa từng có hóa đơn, hoặc còn nợ mà chưa rõ hạn. */
fun netChip(d: StudentReceivableHistoryDto, today: LocalDate): NetChip? = when {
    d.outstandingAmount > 0 -> dueState(d.oldestDueDate, d.overdueDays, today)?.let(NetChip::ByDue)
    hasOpenDebt(d) -> NetChip.StillOpen
    d.invoices.isEmpty() -> null
    else -> NetChip.Settled
}

/** Xét cả tổng của server: hóa đơn còn nợ có thể nằm ngoài [DEBT_INVOICES_MAX] hóa đơn trả về. */
private fun hasOpenDebt(d: StudentReceivableHistoryDto): Boolean = d.invoiceOutstandingAmount > 0 || d.invoices.any(::isOpenInvoice)

fun neverInvoiced(d: StudentReceivableHistoryDto): Boolean = d.invoices.isEmpty() && d.ledgerBalanceAmount == 0L && d.outstandingAmount == 0L

/** [Original]: nợ chỉ ở sổ. [Carried]: kèm câu giải thích vì hóa đơn bên dưới có hạn khác. */
enum class DueNoteKind { Plain, Original, Carried }

data class DueNote(val kind: DueNoteKind, val date: LocalDate)

fun dueNote(d: StudentReceivableHistoryDto): DueNote? {
    if (d.outstandingAmount <= 0) return null
    val date = parseDay(d.oldestDueDate) ?: return null
    val open = d.invoices.filter(::isOpenInvoice)
    return DueNote(
        when {
            open.isEmpty() -> DueNoteKind.Original
            open.any { parseDay(it.dueDate) == date } -> DueNoteKind.Plain
            d.ledgerBalanceAmount > 0 -> DueNoteKind.Original
            else -> DueNoteKind.Carried
        },
        date,
    )
}

/** Chú thích số dư sổ: nợ cũ ([DebtNextInvoice], [DebtNoClass]) hoặc trả thừa; `Open` = trả thừa mà vẫn còn hóa đơn mở, nợ ròng 0. */
enum class LedgerNote { DebtNextInvoice, DebtNoClass, CreditNextInvoice, CreditNoClass, CreditNextInvoiceOpen, CreditNoClassOpen }

fun ledgerNote(d: StudentReceivableHistoryDto): LedgerNote? {
    val hasClass = d.enrollments.isNotEmpty()
    val open = d.outstandingAmount == 0L && hasOpenDebt(d)
    return when {
        d.ledgerBalanceAmount == 0L -> null
        d.ledgerBalanceAmount > 0 -> if (hasClass) LedgerNote.DebtNextInvoice else LedgerNote.DebtNoClass
        open -> if (hasClass) LedgerNote.CreditNextInvoiceOpen else LedgerNote.CreditNoClassOpen
        else -> if (hasClass) LedgerNote.CreditNextInvoice else LedgerNote.CreditNoClass
    }
}

/** Nhắc nợ tự động chỉ chạy khi cả tenant và học viên cùng bật; `null` = server cũ không trả công tắc của tenant, ẩn dòng. */
fun autoDunning(d: StudentReceivableHistoryDto): Boolean? = d.tenantDunningEnabled?.let { it && d.dunningEnabled }

fun sentReminders(d: StudentReceivableHistoryDto): List<ReceivableReminderDto> = d.reminders.filter { it.status == "sent" }
