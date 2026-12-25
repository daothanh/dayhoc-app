package vn.dayhoc.app.teacher.fees

import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.network.ApiError

// Luật của tab Học phí giáo viên (T10, T10b), cùng ca kiểm thử với `FeesRulesTests` bên iOS.

/** Chip lọc danh sách hóa đơn của kỳ → tham số `status` của `GET billing-periods/{id}`. */
enum class FeeChip(val status: InvoiceStatus?) {
    All(null), Draft(InvoiceStatus.Draft), Unpaid(InvoiceStatus.Issued), PartiallyPaid(InvoiceStatus.PartiallyPaid), Paid(InvoiceStatus.Paid)
}

fun chipStatus(chip: FeeChip): String? = chip.status?.wire

/** Kỳ còn bản nháp có tiền chưa chốt. */
fun isDrafting(p: BillingPeriodDto): Boolean = p.status == "drafting"

/** "Tổng phải thu" của thẻ kỳ: đang soạn = bản nháp + đã phát hành (có thể đã chốt một phần), đã chốt = đã phát hành. */
fun periodTotal(p: BillingPeriodDto): Long = if (isDrafting(p)) p.draftTotalAmount + p.issuedTotalAmount else p.issuedTotalAmount

/** Số "Hóa đơn" của thẻ kỳ, cùng cách chọn với [periodTotal]. */
fun periodInvoiceCount(p: BillingPeriodDto): Int = if (isDrafting(p)) p.draftCount + p.issuedCount else p.issuedCount

/** N của nút "Chốt & gửi N hóa đơn"; 0 = nút không có số. */
fun issueCount(p: BillingPeriodDto?): Int = if (p != null && isDrafting(p)) p.draftCount else 0

/** Nút "Chốt & gửi" bật khi kỳ đang soạn, còn bản nháp và không đang gửi. */
fun canIssue(p: BillingPeriodDto?, sending: Boolean): Boolean = !sending && issueCount(p) > 0

/** Trạng thái một dòng hóa đơn; giá trị lạ coi như đã phát hành (contract). */
fun rowStatus(wire: String): InvoiceStatus = InvoiceStatus.fromWire(wire) ?: InvoiceStatus.Issued

/** Lỗi "Chốt & gửi" → thông báo cho giáo viên. [IssueError.Network]: mất mạng, hết giờ, 5xx — chưa rõ server đã nhận chưa. */
enum class IssueError { Network, PayoutMissing, Stale, InProgress, RateLimited, NotFound, Generic }

fun issueError(e: ApiError): IssueError = when {
    e == ApiError.Network || e == ApiError.Timeout -> IssueError.Network
    e !is ApiError.Http -> IssueError.Generic
    e.code == "PAYOUT_ACCOUNT_MISSING" -> IssueError.PayoutMissing
    e.code == ApiError.CONFLICT_STALE -> IssueError.Stale
    e.code == ApiError.IDEMPOTENCY_IN_PROGRESS -> IssueError.InProgress
    e.code == ApiError.RATE_LIMITED || e.httpStatus == 429 -> IssueError.RateLimited
    e.httpStatus == 404 -> IssueError.NotFound
    e.httpStatus >= 500 -> IssueError.Network
    else -> IssueError.Generic
}

enum class SkipReason { ZeroAmount, NotDraft, Mixed }

/** Banner sau khi chốt mà có hóa đơn bị bỏ qua: [names] tối đa vài tên, [more] số tên còn lại. */
data class SkippedSummary(val count: Int, val names: List<String>, val more: Int, val reason: SkipReason)

fun skippedSummary(skipped: List<IssueSkippedDto>, maxNames: Int = 3): SkippedSummary? {
    if (skipped.isEmpty()) return null
    val reasons = skipped.map { it.reason }.toSet()
    val reason = when (reasons) {
        setOf("ZERO_AMOUNT") -> SkipReason.ZeroAmount
        setOf("NOT_DRAFT") -> SkipReason.NotDraft
        else -> SkipReason.Mixed
    }
    val names = skipped.map { it.studentName }.take(maxNames)
    return SkippedSummary(skipped.size, names, skipped.size - names.size, reason)
}
