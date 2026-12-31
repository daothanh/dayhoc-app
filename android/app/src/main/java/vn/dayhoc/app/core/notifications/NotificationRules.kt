package vn.dayhoc.app.core.notifications

import androidx.annotation.StringRes
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatShortDay
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.session.Roles

/** Loại thông báo app biết hiển thị; `type` khác hoặc payload hỏng thì là [Unknown], vẫn hiện một dòng (server đếm nó vào số chưa đọc). */
enum class NotificationKind {
    AbsenceReported, PaymentClaim, BillingReady, TaxThreshold, SubscriptionExpiring, SubscriptionActivated,
    StudentAbsent, AbsentCorrection, ScheduleChanged,
    InvoiceIssued, PaymentRecorded, PaymentReminder, PaymentClaimRejected, ScheduleRulesChanged,
    SessionReminder, WeeklyDigest, ClassTransferred, ClassTransferCancelled, GradePosted, Unknown,
}

/** Màn mở khi chạm thông báo (push và trong app). */
sealed interface NotificationTarget {
    // Giáo viên.
    data class Claim(val claimId: String, val invoiceId: String) : NotificationTarget

    /** [periodId] `null` = kỳ mới nhất. */
    data class Period(val periodId: String?) : NotificationTarget
    data class Attendance(val sessionId: String) : NotificationTarget
    data object Plan : NotificationTarget

    /** Màn Tuân thủ & thuế của [year]. */
    data class Tax(val year: Int) : NotificationTarget

    // Phụ huynh.
    data class Invoice(val invoiceId: String, val studentId: String?) : NotificationTarget

    /**
     * [studentIds] rỗng = server không nói em nào: giữ em đang chọn. [name] chỉ để báo khi không còn xem được.
     * [day] = ngày của buổi đổi lịch: mở tuần có ngày này; `null` = tuần này. [grade]: mở tiếp điểm của em ở lớp đó.
     */
    data class Child(val studentIds: List<String>, val name: String?, val day: LocalDate? = null, val grade: GradeRef? = null) : NotificationTarget
}

/** Đầu điểm của tin "có điểm mới"; [itemId] `null` = chỉ biết lớp. */
data class GradeRef(val classId: String, val className: String, val itemId: String?)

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
    /** `null` = chạm chỉ đánh dấu đã đọc. */
    val target: NotificationTarget? = null,
)

/** Phụ đề tin báo vắng: [format] nhận nhãn [label] và giờ. */
data class AbsenceReasonRes(@StringRes val label: Int, @StringRes val format: Int)

/** Lý do trống hoặc lạ → `null` (chỉ hiện giờ). */
fun absenceReasonRes(code: String?): AbsenceReasonRes? = when (code) {
    // Nhãn "Lý do cá nhân" đã có chữ "Lý do".
    "sick" -> AbsenceReasonRes(R.string.attendance_reason_sick, R.string.notif_absence_reason_plain)
    "family" -> AbsenceReasonRes(R.string.attendance_reason_family, R.string.notif_absence_reason)
    "other" -> AbsenceReasonRes(R.string.attendance_reason_other, R.string.notif_absence_reason)
    else -> null
}

data class NotificationGroup(val day: LocalDate, val items: List<NotificationItem>)

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } }.orEmpty()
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

/** `null` chỉ khi `createdAt` sai định dạng. Payload là dữ liệu ngoài: loại lạ, thiếu trường hay sai kiểu thì thành [NotificationKind.Unknown]. */
fun toNotificationItem(dto: NotificationDto, zone: ZoneId): NotificationItem? {
    val at = toInstantOrNull(dto.createdAt)?.atZone(zone) ?: return null
    val p = dto.payload as? JsonObject ?: JsonObject(emptyMap())
    return knownItem(dto, p, at, zone) ?: NotificationItem(
        dto.id, NotificationKind.Unknown, listOfNotNull(p.str("title")), listOfNotNull(p.str("body")), null, null,
        formatTime(at.toInstant(), zone), at.toLocalDate(), dto.readAt == null,
    )
}

private fun knownItem(dto: NotificationDto, p: JsonObject, at: ZonedDateTime, zone: ZoneId): NotificationItem? {
    val time = formatTime(at.toInstant(), zone)
    fun item(
        kind: NotificationKind,
        title: List<String> = emptyList(),
        sub: List<String> = emptyList(),
        reason: String? = null,
        name: String? = null,
        target: NotificationTarget? = null,
    ) = NotificationItem(dto.id, kind, title, sub, reason, name, time, at.toLocalDate(), dto.readAt == null, target)

    fun child(day: LocalDate? = null, grade: GradeRef? = null) =
        NotificationTarget.Child(p.str("studentId")?.let(::listOf) ?: p.strings("studentIds"), p.str("studentName"), day, grade)
    fun invoice() = p.str("invoiceId")?.let { NotificationTarget.Invoice(it, p.str("studentId")) }
    fun attendance() = p.str("sessionId")?.let(NotificationTarget::Attendance)
    fun dayTime(key: String) = p.str(key)?.let(::toInstantOrNull)?.let { "${formatShortDay(it.atZone(zone).toLocalDate())} ${formatTime(it, zone)}" }

    fun sessionDay() = p.str("sessionStartsAt")?.let(::toInstantOrNull)?.atZone(zone)?.toLocalDate()?.let(::formatShortDay)

    /** Ngày theo giờ của lớp (độ lệch server gửi), như server chia tuần; không theo múi giờ máy. */
    fun sessionDate() = p.str("sessionStartsAt")?.takeIf { toInstantOrNull(it) != null }?.let { OffsetDateTime.parse(it).toLocalDate() }

    return when (dto.type) {
        "student_absence_reported" -> {
            val name = p.str("studentName") ?: return null
            val day = sessionDay() ?: return null
            p.str("className") ?: return null
            item(NotificationKind.AbsenceReported, listOf(name, day), reason = p.str("reason"), name = name, target = attendance())
        }
        "payment_claim_created" -> {
            val claimId = p.str("claimId") ?: return null
            item(NotificationKind.PaymentClaim, target = NotificationTarget.Claim(claimId, p.str("invoiceId") ?: return null))
        }
        "billing_ready" -> {
            val month = monthOf(p.str("periodMonth")) ?: return null
            val count = p.int("draftCount") ?: return null
            val total = p.long("draftTotalAmount") ?: return null
            item(NotificationKind.BillingReady, listOf(month.toString()), listOf(count.toString(), formatVnd(total)), target = NotificationTarget.Period(p.str("periodId")))
        }
        "tax_threshold_alert" -> {
            val year = p.int("fiscalYear") ?: return null
            val milestone = when (p.str("milestone")) {
                "400m" -> "400"
                "800m" -> "800"
                else -> return null
            }
            item(NotificationKind.TaxThreshold, listOf(year.toString(), milestone), target = NotificationTarget.Tax(year))
        }
        "subscription_expiring" -> item(NotificationKind.SubscriptionExpiring, listOf((p.int("offsetDays") ?: return null).toString()), target = NotificationTarget.Plan)
        "subscription_activated" -> item(NotificationKind.SubscriptionActivated, target = NotificationTarget.Plan)
        "session_reminder" ->
            item(NotificationKind.SessionReminder, listOf(p.str("className") ?: return null), listOfNotNull(dayTime("startsAt")), target = attendance())
        "student_absent" -> {
            val name = p.str("studentName") ?: return null
            item(NotificationKind.StudentAbsent, listOf(name, p.str("className") ?: return null), name = name, target = child())
        }
        "student_absent_correction" -> {
            val name = p.str("studentName") ?: return null
            item(NotificationKind.AbsentCorrection, listOf(name), name = name, target = child())
        }
        "schedule_changed" -> {
            val cls = p.str("className") ?: return null
            // Loại đổi lạ hoặc thiếu giờ buổi: chỉ hiện tiêu đề chung.
            val session = dayTime("sessionStartsAt")
            val change = p.str("change")?.takeIf { it in SCHEDULE_CHANGES }
            val sub = if (session != null && change != null) listOf(change, session) else emptyList()
            item(NotificationKind.ScheduleChanged, listOf(cls), sub, target = child(sessionDate()))
        }
        "schedule_rules_changed" -> {
            val cls = p.str("className") ?: return null
            item(NotificationKind.ScheduleRulesChanged, listOf(cls, dayMonth(p.str("firstAffectedOn")) ?: return null), target = child())
        }
        "weekly_digest" -> {
            val name = p.str("studentName") ?: return null
            val present = p.int("sessionsPresent")
            val total = p.int("sessionsTotal")
            item(
                NotificationKind.WeeklyDigest, listOf(name),
                if (present != null && total != null) listOf(present.toString(), total.toString()) else emptyList(),
                name = name, target = child(),
            )
        }
        "class_transferred" -> {
            val name = p.str("studentName") ?: return null
            val from = p.str("fromClassName")
            if (p.bool("cancelled")) {
                item(NotificationKind.ClassTransferCancelled, listOf(name), listOfNotNull(from), name = name, target = child())
            } else {
                val day = dayMonth(p.str("effectiveOn"))
                item(
                    NotificationKind.ClassTransferred, listOf(name, p.str("toClassName") ?: return null),
                    if (day != null && from != null) listOf(day, from) else emptyList(),
                    name = name, target = child(),
                )
            }
        }
        "grade_posted" -> {
            val name = p.str("studentName") ?: return null
            val cls = p.str("className") ?: return null
            // Không biết em nào thì không được mở điểm của em đang chọn.
            val grade = p.str("classId")?.takeIf { p.str("studentId") != null }?.let { GradeRef(it, cls, p.str("gradeItemId")) }
            item(NotificationKind.GradePosted, listOf(name, cls), listOfNotNull(p.str("gradeItemName")), name = name, target = child(grade = grade))
        }
        "invoice_issued" -> {
            p.str("invoiceId") ?: return null
            val name = p.str("studentName") ?: return null
            val month = monthOf(p.str("periodMonth")) ?: return null
            val total = p.long("totalAmount") ?: return null
            val due = dayMonth(p.str("dueDate")) ?: return null
            item(NotificationKind.InvoiceIssued, listOf(month.toString(), name), listOf(formatVnd(total), due), name = name, target = invoice())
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
            item(NotificationKind.PaymentRecorded, listOf(formatVnd(amount), name), sub, name = name, target = invoice())
        }
        "payment_reminder" -> {
            p.str("invoiceId") ?: return null
            val name = p.str("studentName") ?: return null
            val remaining = p.long("remainingAmount") ?: return null
            val due = dayMonth(p.str("dueDate")) ?: return null
            item(NotificationKind.PaymentReminder, listOf(name), listOf(formatVnd(remaining), due), name = name, target = invoice())
        }
        "payment_claim_rejected" -> {
            p.str("claimId") ?: return null
            p.str("invoiceId") ?: return null
            // Lý do giáo viên nhập (chuỗi tự do), hiện nguyên văn ở phụ đề.
            item(NotificationKind.PaymentClaimRejected, sub = listOfNotNull(p.str("reason")), target = invoice())
        }
        else -> null
    }
}

private val SCHEDULE_CHANGES = setOf("rescheduled", "cancelled", "makeup")

private val TEACHER_TYPES = setOf(
    "student_absence_reported", "payment_claim_created", "billing_ready", "tax_threshold_alert", "subscription_expiring", "subscription_activated",
    // Cũng gửi cho học sinh: khi có không gian học sinh thì phải biết push thuộc vai trò nào.
    "session_reminder",
)
private val PARENT_TYPES = setOf(
    "student_absent", "student_absent_correction", "schedule_changed", "schedule_rules_changed",
    "invoice_issued", "payment_recorded", "payment_reminder", "payment_claim_rejected",
    "weekly_digest", "class_transferred",
    // 4C gửi cả cho học sinh: khi đó phải đọc `role` trong push.
    "grade_posted",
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
