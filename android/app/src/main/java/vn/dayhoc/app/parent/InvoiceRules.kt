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
enum class InvoiceBadge { Due, Partial, Overdue, Carried, Pending, Paid, Void }

/** Ngày `YYYY-MM-DD`; sai định dạng thì `null`. */
fun parseDay(s: String?): LocalDate? = try {
    s?.let(LocalDate::parse)
} catch (e: DateTimeParseException) {
    null
}

/** "2026-11-01" → "11/2026". */
fun periodLabel(periodMonth: String): String = parseDay(periodMonth)?.let { "%02d/%d".format(it.monthValue, it.year) } ?: periodMonth

/** Còn nợ (chưa trả hoặc trả một phần, [remaining] > 0) và đã qua hạn theo ngày máy. Chờ xác nhận, đã chuyển hết sang kỳ sau thì không. */
fun isOverdue(status: InvoiceStatus?, dueDate: String, remaining: Long, today: LocalDate): Boolean {
    val due = parseDay(dueDate) ?: return false
    return (status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid) && remaining > 0 && today.isAfter(due)
}

/** `null` khi trạng thái lạ: không hiện chip. Còn nợ 0 mà chưa `paid` (nợ đã chuyển sang kỳ sau) → [InvoiceBadge.Carried]. */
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
    null -> null
}

/** Trạng thái còn chuyển khoản được (chờ xác nhận vẫn giữ thông tin chuyển khoản, Figma C09). */
fun isPayable(status: InvoiceStatus?) =
    status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid || status == InvoiceStatus.PendingConfirmation

/** Hiện khối chuyển khoản (tài khoản, số tiền, nội dung): trạng thái còn trả được và còn nợ. */
fun showPaySection(invoice: FamilyInvoiceDto): Boolean = isPayable(InvoiceStatus.fromWire(invoice.status)) && invoice.remainingAmount > 0

/**
 * Chuỗi VietQR để vẽ. Chỉ khi chưa trả đồng nào (còn nợ = tổng) và chưa báo chuyển khoản: mã ghi tổng tiền lúc phát hành.
 * `null` khi đã trả một phần, chờ xác nhận, đã thu đủ (contract: client ẩn), đã hủy (server không gửi) hoặc rỗng.
 * shortcut: QR theo tổng tiền nên ẩn khi trả một phần; hiện lại khi backend dựng VietQR theo số còn nợ (daothanh/teachhub-backend#236).
 */
fun qrToShow(invoice: FamilyInvoiceDto): String? {
    val status = InvoiceStatus.fromWire(invoice.status)
    val unpaid = invoice.remainingAmount > 0 && invoice.remainingAmount == invoice.totalAmount
    return invoice.qrPayload?.takeIf { it.isNotBlank() && unpaid && (status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid) }
}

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
