package vn.dayhoc.app.core.billing

import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.Serializable
import vn.dayhoc.app.core.format.formatVnd

/** Trạng thái hóa đơn (`InvoiceStatus` của contract), dùng chung cho giáo viên và phụ huynh. */
enum class InvoiceStatus(val wire: String) {
    Draft("draft"), Issued("issued"), PendingConfirmation("pending_confirmation"), PartiallyPaid("partially_paid"), Paid("paid"), Void("void");

    companion object {
        fun fromWire(s: String): InvoiceStatus? = entries.firstOrNull { it.wire == s }
    }
}

/** Chip trạng thái của hóa đơn (P03, Figma C07/C09/C10): màn chọn chuỗi và màu theo giá trị. */
enum class InvoiceBadge { Due, Partial, Overdue, Carried, Pending, Paid, Void }

/** Ngày `YYYY-MM-DD`; sai định dạng thì `null`. */
fun parseDay(s: String?): LocalDate? = try {
    s?.let(LocalDate::parse)
} catch (e: DateTimeParseException) {
    null
}

private val ISO_DAY = Regex("""\b\d{4}-(\d{2})-(\d{2})\b""")

/**
 * Mô tả dòng hóa đơn để hiện: dòng buổi server ghi "Buổi 2026-12-19 (không tính)" → "Buổi 19/12 (không tính)".
 * Dòng khác giữ nguyên vì mô tả có thể do giáo viên gõ.
 * shortcut: sửa trong chuỗi vì `FamilyInvoiceLine` chưa có `sessionDate`; có thì định dạng theo trường đó.
 */
fun lineDescription(kind: String, description: String): String =
    if (kind == "session") ISO_DAY.replace(description, "$2/$1") else description

/** "2026-11-01" → "11/2026". */
fun periodLabel(periodMonth: String): String = parseDay(periodMonth)?.let { "%02d/%d".format(it.monthValue, it.year) } ?: periodMonth

/** Còn nợ (chưa trả hoặc trả một phần, [remaining] > 0) và đã qua hạn theo ngày máy. Chờ xác nhận, đã chuyển hết sang kỳ sau thì không. */
fun isOverdue(status: InvoiceStatus?, dueDate: String, remaining: Long, today: LocalDate): Boolean {
    val due = parseDay(dueDate) ?: return false
    return (status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid) && remaining > 0 && today.isAfter(due)
}

/** `null` khi bản nháp hoặc trạng thái lạ: không hiện chip. Còn nợ 0 mà chưa `paid` (nợ đã chuyển sang kỳ sau) → [InvoiceBadge.Carried]. */
fun invoiceBadge(status: InvoiceStatus?, dueDate: String, remaining: Long, today: LocalDate): InvoiceBadge? = when (status) {
    InvoiceStatus.Issued, InvoiceStatus.PartiallyPaid -> when {
        remaining <= 0 -> InvoiceBadge.Carried
        isOverdue(status, dueDate, remaining, today) -> InvoiceBadge.Overdue
        status == InvoiceStatus.Issued -> InvoiceBadge.Due
        else -> InvoiceBadge.Partial
    }
    InvoiceStatus.PendingConfirmation -> InvoiceBadge.Pending
    InvoiceStatus.Paid -> InvoiceBadge.Paid
    InvoiceStatus.Void -> InvoiceBadge.Void
    InvoiceStatus.Draft, null -> null
}

/** Số tiền dòng hóa đơn (có dấu): âm → "− 100.000 đ", còn lại như [formatVnd]. */
fun signedVnd(amount: Long): String = if (amount < 0) "− ${formatVnd(-amount)}" else formatVnd(amount)

/** [bankName] `null`: hóa đơn cũ hoặc BIN không có trong bảng của server, xem [payoutBankName]. */
@Serializable
data class PayoutDto(val bankBin: String, val bankName: String? = null, val accountNo: String, val accountName: String)

/** Tên ngân hàng nhận: server trả, thiếu (hóa đơn cũ) thì tra danh mục theo BIN; `null` thì hiện "Mã ngân hàng {BIN}". */
fun payoutBankName(p: PayoutDto, banks: List<BankDto>?): String? = p.bankName?.takeIf { it.isNotBlank() } ?: bankShortName(banks, p.bankBin)
