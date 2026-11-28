package vn.dayhoc.app.teacher.notifications

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import vn.dayhoc.app.teacher.today.formatShortDay
import vn.dayhoc.app.teacher.today.formatTime
import vn.dayhoc.app.teacher.today.formatVnd
import vn.dayhoc.app.teacher.today.toInstantOrNull

/** Loại thông báo app biết hiển thị; `type` khác thì bỏ qua im lặng (luật hợp đồng). */
enum class NotificationKind {
    AbsenceReported, PaymentClaim, BillingReady, TaxThreshold, SubscriptionExpiring, SubscriptionActivated,
    StudentAbsent, AbsentCorrection, ScheduleChanged,
}

/**
 * Một dòng thông báo đã đọc xong payload. Chuỗi hiển thị nằm ở resources: màn chọn chuỗi theo [kind],
 * điền [titleArgs] vào tiêu đề và [subtitleArgs] vào phụ đề (xem NotificationsScreen).
 * [reason] = lý do vắng thô (sick|family|other) của AbsenceReported; [avatarName] rỗng thì hiện "DH".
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
)

data class NotificationGroup(val day: LocalDate, val items: List<NotificationItem>)

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

/** `null` khi type lạ, `createdAt` sai định dạng hoặc thiếu trường bắt buộc của payload: dòng đó bị bỏ. */
fun toNotificationItem(dto: NotificationDto, zone: ZoneId): NotificationItem? {
    val at = toInstantOrNull(dto.createdAt)?.atZone(zone) ?: return null
    val time = formatTime(at.toInstant(), zone)
    val p = dto.payload
    fun item(kind: NotificationKind, title: List<String> = emptyList(), sub: List<String> = emptyList(), reason: String? = null, name: String? = null) =
        NotificationItem(dto.id, kind, title, sub, reason, name, time, at.toLocalDate(), dto.readAt == null)

    fun sessionDay() = p.str("sessionStartsAt")?.let(::toInstantOrNull)?.atZone(zone)?.toLocalDate()?.let(::formatShortDay)

    return when (dto.type) {
        "student_absence_reported" -> {
            val name = p.str("studentName") ?: return null
            val day = sessionDay() ?: return null
            p.str("className") ?: return null
            item(NotificationKind.AbsenceReported, listOf(name, day), reason = p.str("reason"), name = name)
        }
        "payment_claim_created" -> {
            p.str("claimId") ?: return null
            p.str("invoiceId") ?: return null
            item(NotificationKind.PaymentClaim)
        }
        "billing_ready" -> {
            val month = p.str("periodMonth")?.split("-")?.getOrNull(1)?.toIntOrNull() ?: return null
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
        "schedule_changed" -> item(NotificationKind.ScheduleChanged, listOf(p.str("className") ?: return null))
        else -> null
    }
}

/** Gom theo ngày (múi giờ máy), giữ thứ tự mới → cũ của server. */
fun groupByDay(items: List<NotificationItem>): List<NotificationGroup> =
    items.fold(mutableListOf<NotificationGroup>()) { acc, it ->
        val last = acc.lastOrNull()
        if (last?.day == it.day) acc[acc.lastIndex] = last.copy(items = last.items + it) else acc += NotificationGroup(it.day, listOf(it))
        acc
    }
