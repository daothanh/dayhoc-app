package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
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

/** Giờ gửi các lời nhắc tay của một hóa đơn; so hai lần tải để biết có lời nhắc mới. */
fun manualReminderTimes(d: StudentReceivableHistoryDto, invoiceId: String): Set<String> =
    sentReminders(d).filter { it.invoiceId == invoiceId && it.kind == "manual" }.map { it.sentAt ?: it.scheduledFor }.toSet()

// Hủy khoản thu (T11e) và gửi lời nhắc (T11f).

/** Phần trả thừa bị rút khỏi số dư khi hủy khoản [amount] của [inv]: phần giảm đi, không phải toàn bộ phần thừa. */
fun overpaidRemoved(inv: ReceivableInvoiceDto, amount: Long): Long {
    val over = inv.paidAmount - inv.totalAmount
    return over.coerceAtLeast(0) - (over - amount).coerceAtLeast(0)
}

/** Trạng thái lạ thì không nhắc: có thể là trạng thái phụ huynh không còn phải trả. */
fun canRemind(inv: ReceivableInvoiceDto): Boolean =
    inv.remainingAmount > 0 && InvoiceStatus.fromWire(inv.status).let { it == InvoiceStatus.Issued || it == InvoiceStatus.PartiallyPaid }

/** Server từ chối nhắc, không gửi gì. */
sealed interface RemindRejection {
    /** Mỗi hóa đơn một lời nhắc tay trong 24 giờ; [until] ISO, `null` khi server không cho biết. */
    data class TooSoon(val until: String?) : RemindRejection
    data object NoParentAccount : RemindRejection
    data object StudentLeft : RemindRejection
    data object ClassDunningDisabled : RemindRejection
    data object Settled : RemindRejection
    /** [status]: đã thu đủ, đã hủy hoặc chờ xác nhận chuyển khoản. */
    data class Changed(val status: InvoiceStatus) : RemindRejection
    data object Other : RemindRejection
}

/** `null` = lỗi khác, xem [invoiceWriteError]. */
fun remindRejection(e: ApiError): RemindRejection? = when ((e as? ApiError.Http)?.code) {
    "REMINDER_TOO_SOON" -> RemindRejection.TooSoon(e.detailString("retryAfter"))
    "INVOICE_NOT_REMINDABLE" -> when (e.detailString("reason")) {
        "no_parent_account" -> RemindRejection.NoParentAccount
        "student_left" -> RemindRejection.StudentLeft
        "class_dunning_disabled" -> RemindRejection.ClassDunningDisabled
        "settled" -> RemindRejection.Settled
        "status" -> when (val status = e.detailString("status")?.let(InvoiceStatus::fromWire)) {
            InvoiceStatus.Paid, InvoiceStatus.Void, InvoiceStatus.PendingConfirmation -> RemindRejection.Changed(status)
            else -> RemindRejection.Other
        }
        else -> RemindRejection.Other
    }
    else -> null
}

/** Lần bật/tắt nhắc nợ vừa gửi. [gone]: lớp trả 409, 404 (em vừa rời lớp). [clean]: mọi lớp còn lại đều báo đã lưu. */
data class DunningChange(val on: Boolean, val targets: Set<String>, val gone: Set<String> = emptySet(), val clean: Boolean = true)

sealed interface DunningOutcome {
    data object Done : DunningOutcome
    data object Failed : DunningOutcome

    /** Còn lớp chưa theo. */
    data class Partial(val classes: List<ReceivableEnrollmentDto>) : DunningOutcome
}

/** Kết luận theo trạng thái server sau khi tải lại, không theo từng phản hồi. */
fun dunningOutcome(change: DunningChange, d: StudentReceivableHistoryDto): DunningOutcome {
    val left = d.enrollments.filter { it.dunningEnabled != change.on && it.enrollmentId !in change.gone }
    return when {
        left.isEmpty() -> if (d.enrollments.isEmpty() || d.dunningEnabled == change.on) DunningOutcome.Done else DunningOutcome.Failed
        left.map { it.enrollmentId }.containsAll(change.targets - change.gone) -> DunningOutcome.Failed
        else -> DunningOutcome.Partial(left)
    }
}
