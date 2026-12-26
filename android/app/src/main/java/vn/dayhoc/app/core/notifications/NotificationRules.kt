package vn.dayhoc.app.core.notifications

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import vn.dayhoc.app.core.format.formatShortDay
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.session.Roles

/** Loại thông báo app biết hiển thị; `type` khác thì bỏ qua im lặng (luật hợp đồng). */
enum class NotificationKind {
    AbsenceReported, PaymentClaim, BillingReady, TaxThreshold, SubscriptionExpiring, SubscriptionActivated,
    StudentAbsent, AbsentCorrection, ScheduleChanged,
    InvoiceIssued, PaymentRecorded, PaymentReminder, PaymentClaimRejected, ScheduleRulesChanged,
}

/**
 * Một dòng thông báo đã đọc xong payload. Chuỗi hiển thị nằm ở resources: màn chọn chuỗi theo [kind],
 * điền [titleArgs] vào tiêu đề và [subtitleArgs] vào phụ đề (xem NotificationsScreen).
 * [reason] = lý do vắng thô (sick|family|other) của AbsenceReported; [avatarName] rỗng thì hiện "DH".
 * Một vai trò chỉ nhận loại của mình (server lọc theo vai trò đang mở) nên một bộ ánh xạ dùng chung cho mọi vai trò.
 */
data class NotificationItem(
    val id: String,
    val kind: NotificationKind,
    val titleArgs: List<String>,
    val subtitleArgs: List<String>,
    val reason: String?,
    val avatarName: String?,
    val time: String,
    val day: LocalDate,
    val unread: Boolean,
    /** Hóa đơn liên quan (invoice_issued, payment_recorded, payment_reminder, payment_claim_rejected): chạm dòng mở P03. */
    val invoiceId: String? = null,
    /** Chỉ [NotificationKind.PaymentClaim]: giáo viên chạm dòng thì mở T11c. */
    val claim: ClaimTarget? = null,
)

data class ClaimTarget(val claimId: String, val invoiceId: String)

data class NotificationGroup(val day: LocalDate, val items: List<NotificationItem>)

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private val DM = DateTimeFormatter.ofPattern("dd/MM")

/** "2026-11-20" → "20/11"; sai định dạng thì `null`. */
private fun dayMonth(date: String?): String? = try {
    date?.let { DM.format(LocalDate.parse(it)) }
} catch (e: DateTimeParseException) {
    null
}

/** "2026-10-01" → 10. */
private fun monthOf(date: String?): Int? = date?.split("-")?.getOrNull(1)?.toIntOrNull()

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

/** `null` khi type lạ, `createdAt` sai định dạng hoặc thiếu trường bắt buộc của payload: dòng đó bị bỏ. */
fun toNotificationItem(dto: NotificationDto, zone: ZoneId): NotificationItem? {
    val at = toInstantOrNull(dto.createdAt)?.atZone(zone) ?: return null
    val time = formatTime(at.toInstant(), zone)
    val p = dto.payload
    fun item(kind: NotificationKind, title: List<String> = emptyList(), sub: List<String> = emptyList(), reason: String? = null, name: String? = null, claim: ClaimTarget? = null) =
        NotificationItem(dto.id, kind, title, sub, reason, name, time, at.toLocalDate(), dto.readAt == null, p.str("invoiceId").takeIf { kind in INVOICE_KINDS }, claim)

    fun sessionDay() = p.str("sessionStartsAt")?.let(::toInstantOrNull)?.atZone(zone)?.toLocalDate()?.let(::formatShortDay)

    return when (dto.type) {
        "student_absence_reported" -> {
            val name = p.str("studentName") ?: return null
            val day = sessionDay() ?: return null
            p.str("className") ?: return null
            item(NotificationKind.AbsenceReported, listOf(name, day), reason = p.str("reason"), name = name)
        }
        "payment_claim_created" -> {
            val claimId = p.str("claimId") ?: return null
            item(NotificationKind.PaymentClaim, claim = ClaimTarget(claimId, p.str("invoiceId") ?: return null))
        }
        "billing_ready" -> {
            val month = monthOf(p.str("periodMonth")) ?: return null
            val count = p.int("draftCount") ?: return null
            val total = p.long("draftTotalAmount") ?: return null
            item(NotificationKind.BillingReady, listOf(month.toString()), listOf(count.toString(), formatVnd(total)))
        }
        "tax_threshold_alert" -> {
            val year = p.int("fiscalYear") ?: return null
            val milestone = when (p.str("milestone")) {
                "400m" -> "400"
                "800m" -> "800"
                else -> return null
            }
            item(NotificationKind.TaxThreshold, listOf(year.toString(), milestone))
        }
        "subscription_expiring" -> item(NotificationKind.SubscriptionExpiring, listOf((p.int("offsetDays") ?: return null).toString()))
        "subscription_activated" -> item(NotificationKind.SubscriptionActivated)
        "student_absent" -> {
            val name = p.str("studentName") ?: return null
            item(NotificationKind.StudentAbsent, listOf(name, p.str("className") ?: return null), name = name)
        }
        "student_absent_correction" -> {
            val name = p.str("studentName") ?: return null
            item(NotificationKind.AbsentCorrection, listOf(name), name = name)
        }
        "schedule_changed" -> {
            val cls = p.str("className") ?: return null
            // Loại đổi lạ hoặc thiếu giờ buổi: chỉ hiện tiêu đề chung.
            val at = p.str("sessionStartsAt")?.let(::toInstantOrNull)?.atZone(zone)
            val change = p.str("change")?.takeIf { it in SCHEDULE_CHANGES }
            val sub = if (at != null && change != null) listOf(change, "${formatShortDay(at.toLocalDate())} ${formatTime(at.toInstant(), zone)}") else emptyList()
            item(NotificationKind.ScheduleChanged, listOf(cls), sub)
        }
        "schedule_rules_changed" -> {
            val cls = p.str("className") ?: return null
            item(NotificationKind.ScheduleRulesChanged, listOf(cls, dayMonth(p.str("firstAffectedOn")) ?: return null))
        }
        "invoice_issued" -> {
            p.str("invoiceId") ?: return null
            val name = p.str("studentName") ?: return null
            val month = monthOf(p.str("periodMonth")) ?: return null
            val total = p.long("totalAmount") ?: return null
            val due = dayMonth(p.str("dueDate")) ?: return null
            item(NotificationKind.InvoiceIssued, listOf(month.toString(), name), listOf(formatVnd(total), due), name = name)
        }
        "payment_recorded" -> {
            p.str("invoiceId") ?: return null
            val name = p.str("studentName") ?: return null
            val amount = p.long("amount") ?: return null
            // Thu đủ: phụ đề "Đã thanh toán đủ"; thu một phần: số còn lại.
            val sub = when (p.str("status")) {
                "paid" -> emptyList()
                "partially_paid" -> listOf(formatVnd(p.long("remainingAmount") ?: return null))
                else -> return null
            }
            item(NotificationKind.PaymentRecorded, listOf(formatVnd(amount), name), sub, name = name)
        }
        "payment_reminder" -> {
            p.str("invoiceId") ?: return null
            val name = p.str("studentName") ?: return null
            val remaining = p.long("remainingAmount") ?: return null
            val due = dayMonth(p.str("dueDate")) ?: return null
            item(NotificationKind.PaymentReminder, listOf(name), listOf(formatVnd(remaining), due), name = name)
        }
        "payment_claim_rejected" -> {
            p.str("claimId") ?: return null
            p.str("invoiceId") ?: return null
            // Lý do giáo viên nhập (chuỗi tự do), hiện nguyên văn ở phụ đề.
            item(NotificationKind.PaymentClaimRejected, sub = listOfNotNull(p.str("reason")))
        }
        else -> null
    }
}

/** Loại của phụ huynh trỏ tới một hóa đơn; `payment_claim_created` (giáo viên) mở lần báo qua [NotificationItem.claim]. */
private val INVOICE_KINDS = setOf(NotificationKind.InvoiceIssued, NotificationKind.PaymentRecorded, NotificationKind.PaymentReminder, NotificationKind.PaymentClaimRejected)

private val SCHEDULE_CHANGES = setOf("rescheduled", "cancelled", "makeup")

private val TEACHER_TYPES = setOf(
    "student_absence_reported", "payment_claim_created", "billing_ready", "tax_threshold_alert", "subscription_expiring", "subscription_activated",
)
private val PARENT_TYPES = setOf(
    "student_absent", "student_absent_correction", "schedule_changed", "schedule_rules_changed",
    "invoice_issued", "payment_recorded", "payment_reminder", "payment_claim_rejected",
)

/** Vai trò nhận loại thông báo [type] (`Roles.*`); loại lạ hoặc thiếu → `null` (không đoán). */
fun notificationRole(type: String?): String? = when (type) {
    in TEACHER_TYPES -> Roles.TEACHER
    in PARENT_TYPES -> Roles.PARENT
    else -> null
}

/** Gom theo ngày (múi giờ máy), giữ thứ tự mới → cũ của server. */
fun groupByDay(items: List<NotificationItem>): List<NotificationGroup> =
    items.fold(mutableListOf<NotificationGroup>()) { acc, it ->
        val last = acc.lastOrNull()
        if (last?.day == it.day) acc[acc.lastIndex] = last.copy(items = last.items + it) else acc += NotificationGroup(it.day, listOf(it))
        acc
    }
