package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.network.ApiError

// Luật của màn Chi tiết hóa đơn giáo viên (T10a), cùng ca kiểm thử với `InvoiceDetailRulesTests` bên iOS.

/** Loại dòng hóa đơn (`InvoiceLineKind`); giá trị lạ → [Other], hiện như dòng thường. */
enum class LineKind(val wire: String) {
    Session("session"), Monthly("monthly"), CourseInstallment("course_installment"), CarryOver("carry_over"),
    PrevAdjustment("prev_adjustment"), Discount("discount"), Surcharge("surcharge"), ManualAdjustment("manual_adjustment"), Other("");

    companion object {
        fun fromWire(s: String): LineKind = entries.firstOrNull { it.wire == s && it != Other } ?: Other
    }
}

/** Lý do buổi không tính tiền (`SessionNotChargedReason`). */
enum class NotCharged(val wire: String) {
    Excused("excused_not_charged"), Unexcused("unexcused_not_charged"), Cancelled("cancelled"), Makeup("makeup"), NotMarked("not_marked");

    companion object {
        fun fromWire(s: String?): NotCharged? = entries.firstOrNull { it.wire == s }
    }
}

/** Lý do không tính của dòng buổi; `null` với dòng có tính tiền hoặc không phải dòng buổi. */
fun notCharged(line: InvoiceLineDto): NotCharged? =
    if (LineKind.fromWire(line.kind) == LineKind.Session && !line.charged) NotCharged.fromWire(line.notChargedReason) else null

/** Ba khối của T10a: TỪNG BUỔI, KHÁC (dòng gốc theo tháng/khóa, nợ kỳ trước), ĐIỀU CHỈNH. Giữ thứ tự server trong mỗi khối. */
data class LineGroups(val sessions: List<InvoiceLineDto>, val other: List<InvoiceLineDto>, val adjustments: List<InvoiceLineDto>)

private val ADJUSTMENT_KINDS = setOf(LineKind.Discount, LineKind.Surcharge, LineKind.ManualAdjustment, LineKind.PrevAdjustment)

fun groupLines(lines: List<InvoiceLineDto>): LineGroups {
    val kinds = lines.map { LineKind.fromWire(it.kind) }
    return LineGroups(
        sessions = lines.filterIndexed { i, _ -> kinds[i] == LineKind.Session },
        other = lines.filterIndexed { i, _ -> kinds[i] != LineKind.Session && kinds[i] !in ADJUSTMENT_KINDS },
        adjustments = lines.filterIndexed { i, _ -> kinds[i] in ADJUSTMENT_KINDS },
    )
}

/** Số buổi hiện trước khi bấm "Xem N buổi khác". */
const val SESSIONS_PREVIEW = 5

fun visibleSessions(sessions: List<InvoiceLineDto>, expanded: Boolean): List<InvoiceLineDto> =
    if (expanded) sessions else sessions.take(SESSIONS_PREVIEW)

/** N của "Xem N buổi khác"; 0 = không có nút. */
fun hiddenSessions(sessions: List<InvoiceLineDto>, expanded: Boolean): Int = if (expanded) 0 else (sessions.size - SESSIONS_PREVIEW).coerceAtLeast(0)

/**
 * Nhãn thay cho `description` của dòng: Điều chỉnh kỳ trước, Đợt x/y. `null` = tiêu đề là `description`.
 * Dòng có nhãn đưa `description` xuống phụ đề ([lineSubtitleParts]).
 */
enum class LineLabel { PrevAdjustment, Installment }

fun lineLabel(line: InvoiceLineDto, inv: InvoiceDto): LineLabel? = when (LineKind.fromWire(line.kind)) {
    LineKind.PrevAdjustment -> LineLabel.PrevAdjustment
    LineKind.CourseInstallment -> if (inv.installmentNo != null && inv.installmentCount != null) LineLabel.Installment else null
    else -> null
}

/** Phụ đề dòng không phải buổi: mô tả (khi tiêu đề là nhãn), lớp, lý do điều chỉnh; nối bằng " · ". */
fun lineSubtitleParts(line: InvoiceLineDto, inv: InvoiceDto): List<String> = listOfNotNull(
    line.description.takeIf { lineLabel(line, inv) != null },
    line.className,
    line.adjustmentReason,
).filter { it.isNotBlank() }

/** Dòng tiền ở thẻ tổng: bản nháp, đã hủy chỉ có Tổng (server trả còn nợ 0); đã phát hành thêm Đã trả, Còn nợ, Chuyển kỳ sau (khi có). */
enum class MoneyRow { Total, Paid, Remaining, Carried }

fun moneyRows(inv: InvoiceDto): List<Pair<MoneyRow, Long>> = when (InvoiceStatus.fromWire(inv.status)) {
    InvoiceStatus.Draft, InvoiceStatus.Void -> listOf(MoneyRow.Total to inv.totalAmount)
    else -> listOfNotNull(
        MoneyRow.Total to inv.totalAmount,
        MoneyRow.Paid to inv.paidAmount,
        MoneyRow.Remaining to inv.remainingAmount,
        (MoneyRow.Carried to inv.carriedAmount).takeIf { inv.carriedAmount > 0 },
    )
}

/** Trần dòng điều chỉnh của server, tính chung giảm trừ tay và phụ thu. */
const val MAX_ADJUSTMENTS = 20

fun adjustmentCount(inv: InvoiceDto): Int = inv.lines.count {
    val k = LineKind.fromWire(it.kind)
    k == LineKind.ManualAdjustment || k == LineKind.Surcharge
}

fun isDraft(inv: InvoiceDto): Boolean = InvoiceStatus.fromWire(inv.status) == InvoiceStatus.Draft

/** Học viên để mở Công nợ từ T10a; `null` = bản nháp hoặc server cũ, ẩn dòng. */
fun debtStudentId(inv: InvoiceDto): String? = inv.studentId?.takeIf { !isDraft(inv) }

/** Nút [+ Giảm trừ] [+ Phụ thu] hiện ở bản nháp. */
fun showAdjust(inv: InvoiceDto): Boolean = isDraft(inv)

/** Bản nháp đã đủ [MAX_ADJUSTMENTS] dòng: nút tắt kèm "Đã đạt tối đa 20 điều chỉnh". */
fun adjustLimitReached(inv: InvoiceDto): Boolean = isDraft(inv) && adjustmentCount(inv) >= MAX_ADJUSTMENTS

fun canAdjust(inv: InvoiceDto): Boolean = showAdjust(inv) && !adjustLimitReached(inv)

/** "Hủy hóa đơn" trong menu: ẩn, bật, hoặc tắt kèm "Hủy các khoản thu trước" (hủy ở T11d). */
enum class VoidAction { Hidden, Enabled, PaymentsFirst }

/**
 * Server chỉ hủy hóa đơn `issued` chưa có khoản thu, chưa chuyển nợ sang kỳ sau và không mang dòng nợ kỳ trước.
 * Bản nháp, đã hủy, đã trả đủ, chờ xác nhận chưa có khoản thu, có chuyển kỳ → ẩn; đã có khoản thu → tắt.
 */
fun voidAction(inv: InvoiceDto): VoidAction {
    val status = InvoiceStatus.fromWire(inv.status)
    return when {
        status == InvoiceStatus.Draft || status == InvoiceStatus.Void || status == InvoiceStatus.Paid -> VoidAction.Hidden
        inv.carriedAmount > 0 || inv.lines.any { LineKind.fromWire(it.kind) == LineKind.CarryOver } -> VoidAction.Hidden
        inv.paidAmount > 0 -> VoidAction.PaymentsFirst
        status == InvoiceStatus.Issued -> VoidAction.Enabled
        else -> VoidAction.Hidden
    }
}

/** Giảm trừ → `manual_adjustment` số âm; Phụ thu → `surcharge` số dương. */
enum class AdjustType(val kind: String) { Discount("manual_adjustment"), Surcharge("surcharge") }

const val DESCRIPTION_MAX = 200
const val REASON_MAX = 300
const val ADJUST_AMOUNT_MAX = 1_000_000_000L

enum class AdjustField { Amount, Description, Reason }

enum class FieldProblem { Required, TooLong, Invalid }

/** Ô chữ bắt buộc: trống (sau khi bỏ khoảng trắng) hoặc dài quá [max] ký tự UTF-16 (cùng cách đếm với server). */
fun textProblem(s: String, max: Int): FieldProblem? = when {
    s.isBlank() -> FieldProblem.Required
    s.trim().length > max -> FieldProblem.TooLong
    else -> null
}

/** Số tiền nhập (chỉ chữ số) → VND; trống hoặc quá dài → `null`. */
fun parseAmount(digits: String): Long? = digits.filter(Char::isDigit).takeIf { it.isNotEmpty() && it.length <= 12 }?.toLong()

fun adjustProblems(amount: String, description: String, reason: String): Map<AdjustField, FieldProblem> {
    val value = parseAmount(amount)
    return buildMap {
        when {
            value == null || value == 0L -> put(AdjustField.Amount, FieldProblem.Required)
            value > ADJUST_AMOUNT_MAX -> put(AdjustField.Amount, FieldProblem.TooLong)
        }
        textProblem(description, DESCRIPTION_MAX)?.let { put(AdjustField.Description, it) }
        textProblem(reason, REASON_MAX)?.let { put(AdjustField.Reason, it) }
    }
}

/** Body của `POST invoices/{id}/adjustments`; gọi sau khi [adjustProblems] rỗng. */
fun adjustmentRequest(type: AdjustType, amount: Long, description: String, reason: String) = AdjustmentRequest(
    amount = if (type == AdjustType.Discount) -amount else amount,
    description = description.trim(),
    adjustmentReason = reason.trim(),
    kind = type.kind,
)

/**
 * Lỗi ghi (điều chỉnh, hủy) → thông báo. [Network]: mất mạng, hết giờ, 5xx, 2xx không đọc được — chưa rõ server đã nhận chưa.
 * Từ [NewerPeriod] tới [AlreadyVoid]: `details.reason` khi server từ chối hủy ([voidError]), hóa đơn giữ nguyên.
 */
enum class InvoiceWriteError {
    Network, Immutable, Stale, Validation, InProgress, RateLimited, NotFound, Generic,
    NewerPeriod, NothingToBill, OverLimit, NotIssued, CarryOver, AlreadyVoid;

    /** Server có thể đã làm lệnh vừa gửi. */
    val unsure: Boolean get() = this == Network || this == InProgress
}

fun invoiceWriteError(e: ApiError): InvoiceWriteError = when {
    e !is ApiError.Http -> InvoiceWriteError.Network
    e.code == "INVOICE_IMMUTABLE" -> InvoiceWriteError.Immutable
    e.code == ApiError.CONFLICT_STALE -> InvoiceWriteError.Stale
    e.code == ApiError.IDEMPOTENCY_IN_PROGRESS -> InvoiceWriteError.InProgress
    e.code == ApiError.VALIDATION_FAILED -> InvoiceWriteError.Validation
    e.code == ApiError.RATE_LIMITED || e.httpStatus == 429 -> InvoiceWriteError.RateLimited
    e.httpStatus == 404 -> InvoiceWriteError.NotFound
    e.httpStatus >= 500 -> InvoiceWriteError.Network
    else -> InvoiceWriteError.Generic
}

/** Lỗi theo trường của 422 → ô của sheet điều chỉnh. Chữ của server không hiện (có thể tiếng Anh); trường lạ bỏ qua. */
fun adjustFieldErrors(e: ApiError): Map<AdjustField, FieldProblem> {
    val http = e as? ApiError.Http ?: return emptyMap()
    return http.errors.keys.mapNotNull {
        when (it) {
            "amount" -> AdjustField.Amount
            "description" -> AdjustField.Description
            "adjustmentReason" -> AdjustField.Reason
            else -> null
        }
    }.associateWith { FieldProblem.Invalid }
}

// Hủy kèm hóa đơn thay thế (backend#239). A = hóa đơn đã hủy, B = hóa đơn thay thế.

/** Hai cách hủy, không chọn sẵn. */
enum class VoidChoice { Replace, VoidOnly }

fun voidRequest(choice: VoidChoice, reason: String) = VoidRequest(reason.trim(), createReplacementDraft = choice == VoidChoice.Replace)

/** Lỗi của lệnh hủy. `reason` thiếu hoặc lạ → [InvoiceWriteError.Stale] (câu chung). */
fun voidError(e: ApiError): InvoiceWriteError = when {
    e is ApiError.Http && e.code == ApiError.CONFLICT_STALE -> when (e.detailString("reason")) {
        "newer_period" -> InvoiceWriteError.NewerPeriod
        "nothing_to_bill" -> InvoiceWriteError.NothingToBill
        "over_limit" -> InvoiceWriteError.OverLimit
        "not_issued" -> InvoiceWriteError.NotIssued
        "carry_over" -> InvoiceWriteError.CarryOver
        "already_void" -> InvoiceWriteError.AlreadyVoid
        else -> InvoiceWriteError.Stale
    }
    else -> invoiceWriteError(e)
}

/** Lỗi báo ngay trong hộp thoại hủy: thử lại cùng nội dung, hoặc đổi sang "Chỉ hủy". Lỗi khác đóng hộp thoại. */
fun keepsVoidDialog(e: InvoiceWriteError): Boolean = when (e) {
    InvoiceWriteError.Network, InvoiceWriteError.InProgress, InvoiceWriteError.RateLimited,
    InvoiceWriteError.NewerPeriod, InvoiceWriteError.NothingToBill, InvoiceWriteError.OverLimit,
    -> true
    else -> false
}

/** Điểm danh chỉ sửa được tới hết ngày thứ 7 sau buổi (luật của server). */
private const val ATTENDANCE_EDIT_DAYS = 7L

/** Có dòng buổi mà [today] (múi giờ trung tâm) không còn sửa điểm danh được. */
fun hasLockedSession(inv: InvoiceDto, today: LocalDate): Boolean = inv.lines.any { l ->
    LineKind.fromWire(l.kind) == LineKind.Session && parseDay(l.sessionDate)?.let { today.isAfter(it.plusDays(ATTENDANCE_EDIT_DAYS)) } == true
}

/** Phát sinh: tổng các dòng ngoài `carry_over`. */
fun incurred(inv: InvoiceDto): Long = inv.lines.filter { LineKind.fromWire(it.kind) != LineKind.CarryOver }.sumOf { it.amount }

/** [Send]: còn phải thu, gửi kèm VietQR. [Settle]: 0 đ do số dư hoặc điều chỉnh kỳ trước, chốt thành đã thanh toán. [Blocked]: không có gì để chốt. */
enum class IssueMode { Send, Settle, Blocked }

/** Chốt được hay không theo `issuable` của server; server cũ không trả thì phát sinh 0 đ là không chốt được. */
fun issueMode(inv: InvoiceDto): IssueMode = when {
    !(inv.issuable ?: (incurred(inv) != 0L)) -> IssueMode.Blocked
    inv.totalAmount > 0 -> IssueMode.Send
    else -> IssueMode.Settle
}

/** Nút chốt riêng ở bản nháp, không xét trạng thái kỳ. Không có phát sinh: nháp thường không có nút, hóa đơn thay thế có nút khóa. */
fun showIssue(inv: InvoiceDto): Boolean =
    isDraft(inv) && inv.periodId != null && (inv.replacesInvoiceId != null || issueMode(inv) != IssueMode.Blocked)

/** Server không chốt vì tổng tính lại khác `expectedTotalAmount`. */
fun totalChanged(e: ApiError): Boolean = e is ApiError.Http && e.code == ApiError.CONFLICT_STALE && e.detailString("reason") == "total_changed"

/** Dòng tay của [original] chưa có ở [replacement]: khớp theo loại và số tiền, mỗi dòng chỉ khớp một lần. */
fun missingAdjustments(original: InvoiceDto, replacement: InvoiceDto): List<InvoiceLineDto> {
    val manual = setOf(LineKind.ManualAdjustment.wire, LineKind.Surcharge.wire)
    val added = replacement.lines.filter { it.kind in manual }.map { it.kind to it.amount }.toMutableList()
    return original.lines.filter { it.kind in manual && !added.remove(it.kind to it.amount) }
}

fun duePassed(dueDate: String, today: LocalDate): Boolean = parseDay(dueDate)?.let(today::isAfter) == true

enum class IssueOutcome { Sent, Settled, ZeroAmount, NotDraft, Failed }

/** Kết quả chốt một hóa đơn: xét `skipped` trước khi báo thành công. */
fun issueOutcome(r: IssueResultDto): IssueOutcome = when {
    r.skipped.any { it.reason == "ZERO_AMOUNT" } -> IssueOutcome.ZeroAmount
    r.skipped.any { it.reason == "NOT_DRAFT" } -> IssueOutcome.NotDraft
    r.issuedCount != 1 -> IssueOutcome.Failed
    r.totalAmount == 0L -> IssueOutcome.Settled
    else -> IssueOutcome.Sent
}
