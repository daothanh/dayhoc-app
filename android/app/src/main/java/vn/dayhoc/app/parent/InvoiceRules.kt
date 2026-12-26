package vn.dayhoc.app.parent

import java.time.LocalDate
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.parseDay

/** Trạng thái còn chuyển khoản được (chờ xác nhận vẫn giữ thông tin chuyển khoản, Figma C09). */
fun isPayable(status: InvoiceStatus?) =
    status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid || status == InvoiceStatus.PendingConfirmation

/** Hiện khối chuyển khoản (tài khoản, số tiền, nội dung): trạng thái còn trả được và còn nợ. */
fun showPaySection(invoice: FamilyInvoiceDto): Boolean = isPayable(InvoiceStatus.fromWire(invoice.status)) && invoice.remainingAmount > 0

/**
 * Chuỗi VietQR để vẽ. Chỉ khi còn nợ và số tiền trong mã đúng bằng số còn nợ, kể cả đã trả một phần.
 * Server cũ không trả `qrAmount`: mã ghi tổng tiền nên chỉ hiện khi chưa trả đồng nào.
 * `null` khi lệch số, chờ xác nhận (tránh chuyển hai lần), hết nợ, đã hủy hoặc server không dựng được mã.
 */
fun qrToShow(invoice: FamilyInvoiceDto): String? {
    val status = InvoiceStatus.fromWire(invoice.status)
    val amountMatches = invoice.remainingAmount > 0 && invoice.remainingAmount == (invoice.qrAmount ?: invoice.totalAmount)
    return invoice.qrPayload?.takeIf { it.isNotBlank() && amountMatches && (status == InvoiceStatus.Issued || status == InvoiceStatus.PartiallyPaid) }
}

/** Đã thanh toán đủ mà không thu đồng nào (số dư trả hết): không có "đã xác nhận 0 đ". */
fun settledWithoutPayment(invoice: FamilyInvoiceDto): Boolean = InvoiceStatus.fromWire(invoice.status) == InvoiceStatus.Paid && invoice.paidAmount == 0L

/** Ngày thu của biên nhận chưa hủy mới nhất (chip "Đã thanh toán dd/MM"). */
fun lastPaidOn(invoice: FamilyInvoiceDto): LocalDate? = invoice.payments.filter { it.voidedAt == null }.mapNotNull { parseDay(it.paidOn) }.maxOrNull()

/** Trường sao chép được ở P03. */
enum class CopyField { Account, Amount, Note }

/** Giá trị đưa vào clipboard: số tiền là chữ số thuần (app ngân hàng không nhận dấu chấm), số tài khoản, nội dung CK. */
fun copyValue(invoice: FamilyInvoiceDto, field: CopyField): String? = when (field) {
    CopyField.Account -> invoice.payout?.accountNo
    CopyField.Amount -> invoice.remainingAmount.toString()
    CopyField.Note -> invoice.transferNote
}
