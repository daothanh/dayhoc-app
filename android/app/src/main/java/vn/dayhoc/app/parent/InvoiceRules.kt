package vn.dayhoc.app.parent

import java.time.LocalDate
import java.time.format.DateTimeParseException
import vn.dayhoc.app.core.format.formatVnd

enum class InvoiceStatus(val wire: String) {
    Issued("issued"), PendingConfirmation("pending_confirmation"), PartiallyPaid("partially_paid"), Paid("paid"), Void("void");

    companion object {
        fun fromWire(s: String): InvoiceStatus? = entries.firstOrNull { it.wire == s }
    }
}

/** Chip trạng thái của hóa đơn (P03, Figma C07/C09/C10): màn chọn chuỗi và màu theo giá trị. */
enum class InvoiceBadge { Due, Partial, Overdue, Pending, Paid, Void }

/** Ngày `YYYY-MM-DD`; sai định dạng thì `null`. */
fun parseDay(s: String?): LocalDate? = try {
    s?.let(LocalDate::parse)
} catch (e: DateTimeParseException) {
    null
}

/** "2026-11-01" → "11/2026". */
fun periodLabel(periodMonth: String): String = parseDay(periodMonth)?.let { "%02d/%d".format(it.monthValue, it.year) } ?: periodMonth

/** Còn phải trả (chưa trả hoặc trả một phần) và đã qua hạn theo ngày máy. Chờ xác nhận thì không tính quá hạn. */
fun isOverdue(status: InvoiceStatus?, dueDate: String, today: LocalDate): Boolean {
    val due = parseDay(dueDate) ?: return false
    return (status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid) && today.isAfter(due)
}

/** `null` khi trạng thái lạ: không hiện chip. */
fun invoiceBadge(status: InvoiceStatus?, dueDate: String, today: LocalDate): InvoiceBadge? = when (status) {
    InvoiceStatus.Issued -> if (isOverdue(status, dueDate, today)) InvoiceBadge.Overdue else InvoiceBadge.Due
    InvoiceStatus.PartiallyPaid -> if (isOverdue(status, dueDate, today)) InvoiceBadge.Overdue else InvoiceBadge.Partial
    InvoiceStatus.PendingConfirmation -> InvoiceBadge.Pending
    InvoiceStatus.Paid -> InvoiceBadge.Paid
    InvoiceStatus.Void -> InvoiceBadge.Void
    null -> null
}

/** Còn chuyển khoản được: hiện khối VietQR và tài khoản nhận (chờ xác nhận vẫn hiện như Figma C09). */
fun isPayable(status: InvoiceStatus?) =
    status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid || status == InvoiceStatus.PendingConfirmation

/** Chuỗi VietQR để vẽ; `null` khi đã hủy (server không gửi), đã thu đủ (contract: client ẩn) hoặc rỗng. */
fun qrToShow(invoice: FamilyInvoiceDto): String? =
    invoice.qrPayload?.takeIf { it.isNotBlank() && isPayable(InvoiceStatus.fromWire(invoice.status)) }

/** Ngày thu của biên nhận chưa hủy mới nhất (chip "Đã thanh toán dd/MM"). */
fun lastPaidOn(invoice: FamilyInvoiceDto): LocalDate? = invoice.payments.filter { it.voidedAt == null }.mapNotNull { parseDay(it.paidOn) }.maxOrNull()

/** Số tiền dòng hóa đơn (có dấu): âm → "− 100.000 đ", còn lại như [formatVnd]. */
fun signedVnd(amount: Long): String = if (amount < 0) "− ${formatVnd(-amount)}" else formatVnd(amount)

/** Ngân hàng nhận: tên tra từ BIN, thiếu thì hiện BIN. */
fun bankLabel(p: PayoutDto): String = p.bankName?.takeIf { it.isNotBlank() } ?: p.bankBin

/** Trường sao chép được ở P03. */
enum class CopyField { Account, Amount, Note }

/** Giá trị đưa vào clipboard: số tiền là chữ số thuần (app ngân hàng không nhận dấu chấm), số tài khoản, nội dung CK. */
fun copyValue(invoice: FamilyInvoiceDto, field: CopyField): String? = when (field) {
    CopyField.Account -> invoice.payout?.accountNo
    CopyField.Amount -> invoice.remainingAmount.toString()
    CopyField.Note -> invoice.transferNote
}
