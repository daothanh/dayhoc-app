package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import java.time.ZoneId
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// Luật của màn xử lý báo chuyển khoản (T11c). Luật tiền dùng chung với ghi thu tay: RecordPaymentRules.

const val CLAIM_CONFIRMED = "confirmed"
const val CLAIM_REJECTED = "rejected"

private fun isPending(c: ClaimDto) = c.status != CLAIM_CONFIRMED && c.status != CLAIM_REJECTED

/** Không có [claimId] (vào từ T10a, T11d): lần đang chờ, không còn thì lần mới nhất. `null` = không tìm thấy. */
fun pickClaim(claims: List<ClaimDto>, claimId: String?): ClaimDto? =
    if (claimId != null) claims.firstOrNull { it.id == claimId } else claims.firstOrNull(::isPending) ?: claims.firstOrNull()

/** Hóa đơn như màn công nợ thấy; ưu tiên bản trong [debt] để số còn nợ khớp tổng nợ khi xét L14a. */
fun claimBill(inv: InvoiceDto, debt: StudentReceivableHistoryDto?): ReceivableInvoiceDto = debt?.invoices?.firstOrNull { it.id == inv.id }
    ?: ReceivableInvoiceDto(inv.id, inv.code, inv.periodMonth, inv.status, inv.totalAmount, inv.paidAmount, inv.remainingAmount, inv.dueDate, inv.carriedAmount, inv.issuedAt)

/**
 * Lần báo còn chờ mà hóa đơn hết nợ thì chỉ còn đóng lần báo: [Settled] đã thu đủ (D17), [Carried] nợ đã sang hóa đơn kỳ sau.
 * [InvoiceVoid]: không xử lý được (D18).
 */
enum class ClaimMode {
    Open, Settled, Carried, InvoiceVoid, Confirmed, Rejected;

    val closable: Boolean get() = this == Settled || this == Carried
}

fun claimMode(claim: ClaimDto, bill: ReceivableInvoiceDto): ClaimMode = when {
    claim.status == CLAIM_CONFIRMED -> ClaimMode.Confirmed
    claim.status == CLAIM_REJECTED -> ClaimMode.Rejected
    InvoiceStatus.fromWire(bill.status) == InvoiceStatus.Void -> ClaimMode.InvoiceVoid
    bill.remainingAmount == 0L -> if (bill.carriedAmount > 0) ClaimMode.Carried else ClaimMode.Settled
    else -> ClaimMode.Open
}

/** Số điền sẵn: nhỏ hơn giữa khai và còn nợ (D8). */
private fun prefill(claim: ClaimDto, bill: ReceivableInvoiceDto): String = minOf(claim.amount, bill.remainingAmount).takeIf { it > 0 }?.toString().orEmpty()

/** D8: số điền sẵn; ngày phụ huynh báo, trong khoảng cho phép. */
fun claimForm(claim: ClaimDto, bill: ReceivableInvoiceDto, today: LocalDate, zone: ZoneId): RecordForm {
    val claimedOn = toInstantOrNull(claim.createdAt)?.atZone(zone)?.toLocalDate() ?: today
    return RecordForm(
        bill,
        paidOn = maxOf(claimedOn, firstPayDay(bill, zone) ?: claimedOn).coerceAtMost(today),
        full = false,
        typed = prefill(claim, bill),
    )
}

/** Số mới của hóa đơn về: ô còn nguyên số điền sẵn thì điền lại, giáo viên đã sửa thì giữ. */
fun rebaseClaim(f: RecordForm, claim: ClaimDto, bill: ReceivableInvoiceDto): RecordForm {
    val next = rebase(f, bill)
    val typed = prefill(claim, bill)
    if (f.typed != prefill(claim, f.invoice) || f.typed == typed) return next
    return next.copy(typed = typed, missing = false, rejected = f.rejected - RecordField.Amount)
}

/** Banner trên nút xác nhận. */
sealed interface ClaimBanner {
    data class Record(val banner: RecordBanner) : ClaimBanner
    /** L14a: ghi [amount] ở đây, phần còn lại ở hóa đơn khác. */
    data class SplitOther(val amount: Long) : ClaimBanner
    /** L14b: phần còn lại ở hóa đơn kỳ sau. */
    data class SplitCarried(val amount: Long) : ClaimBanner
    /** Khai thừa, được phép ghi thừa, ô còn đúng số nợ. */
    data class Overclaimed(val claimed: Long, val excess: Long) : ClaimBanner
}

/** Khai thừa thì báo ngay, kể cả khi ô còn số điền sẵn: xét luật tiền cho cả số trong ô và số phụ huynh khai. */
fun claimBanner(form: RecordForm, debt: StudentReceivableHistoryDto, claimed: Long): ClaimBanner? {
    recordBanner(form, debt)?.let { return ClaimBanner.Record(it) }
    val onClaimed = amountNote(form.copy(typed = claimed.toString(), rejected = emptySet()), debt)
    val notes = listOf(amountNote(form, debt), onClaimed)
    val remaining = form.invoice.remainingAmount
    return when {
        notes.any { it is AmountNote.CarriedMax } -> ClaimBanner.SplitCarried(remaining)
        AmountNote.OtherOpen in notes -> ClaimBanner.SplitOther(remaining)
        onClaimed is AmountNote.Over && form.amount == remaining -> ClaimBanner.Overclaimed(claimed, onClaimed.excess)
        else -> null
    }
}
