package vn.dayhoc.app.teacher.classes

import androidx.annotation.StringRes
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.teacher.onboarding.FeeTypes

/** [T07] Nhãn trạng thái học; khớp enum backend `active` | `paused` | `left`. */
@StringRes
fun studentStatusRes(wire: String): Int = when (wire) {
    "paused" -> R.string.student_status_paused
    "left" -> R.string.student_status_left
    else -> R.string.student_status_active
}

/** [T07] Quan hệ của phụ huynh; khớp enum backend `father` | `mother` | `guardian`. */
@StringRes
fun guardianRelationRes(relation: String): Int = when (relation) {
    "father" -> R.string.student_relation_father
    "mother" -> R.string.student_relation_mother
    else -> R.string.student_relation_guardian
}

/** Lời mời sống 7 ngày (server): ngày tạo = hạn − 7 ngày, API không trả ngày tạo. */
private const val INVITE_DAYS = 7L

/** [T07] Số ngày từ lúc mời (= hạn − 7 ngày); `null` = phụ huynh không có lời mời hiệu lực. */
fun invitedDaysAgo(g: GuardianDto, now: Instant): Long? = daysSinceInvite(g.latestInvite, now)

fun daysSinceInvite(invite: LatestInviteDto?, now: Instant): Long? =
    invite
        ?.let { runCatching { OffsetDateTime.parse(it.expiresAt).toInstant() }.getOrNull() }
        ?.let { exp -> Duration.between(exp.minus(Duration.ofDays(INVITE_DAYS)), now).toDays().coerceIn(0, INVITE_DAYS) }

/** [T07] Học phí hiển thị của một ghi danh: [overridden] = mức riêng, ngược lại mức của lớp. */
data class FeeLine(val amount: Long, val feeType: String, val overridden: Boolean)

/** Mức riêng ghi đè mức lớp; chưa đặt gì thì `null`. */
fun feeLine(e: StudentProfileEnrollmentDto): FeeLine? {
    val override = e.feeOverrideAmount
    return when {
        override != null -> FeeLine(override, e.feeType ?: FeeTypes.PER_SESSION, true)
        e.classFeeAmount != null -> FeeLine(e.classFeeAmount, e.feeType ?: FeeTypes.PER_SESSION, false)
        else -> null
    }
}

/** Đơn vị của mức học phí theo cách thu; mặc định theo buổi khi chưa rõ. */
@StringRes
fun feeUnitRes(feeType: String): Int = when (feeType) {
    FeeTypes.MONTHLY -> R.string.student_fee_unit_monthly
    FeeTypes.COURSE -> R.string.student_fee_unit_course
    else -> R.string.student_fee_unit_per_session
}

/** Kết luận sau khi bật/tắt nhắc nợ cho cả em, theo trạng thái server. */
sealed interface DunningProblem {
    val on: Boolean

    /** Có lỗi mà tải lại cũng lỗi: chưa biết đã đổi chưa. */
    data class Unknown(override val on: Boolean) : DunningProblem

    data class Partial(override val on: Boolean, val left: List<ReceivableEnrollmentDto>) : DunningProblem
}

/** Lớp đang học chưa về [on]. */
fun dunningLeft(p: StudentProfileDto, on: Boolean) = p.receivables.enrollments.filter { it.dunningEnabled != on }

/** Em được nhắc khi còn ít nhất một lớp đang học bật nhắc. */
fun dunningOn(p: StudentProfileDto) = p.receivables.enrollments.let { e -> if (e.isEmpty()) p.receivables.dunningEnabled else e.any { it.dunningEnabled } }

fun withDunning(p: StudentProfileDto, ids: Set<String>, on: Boolean) = p.copy(
    receivables = p.receivables.copy(enrollments = p.receivables.enrollments.map { if (it.enrollmentId in ids) it.copy(dunningEnabled = on) else it }),
)

private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/**
 * Ngày dd/MM/yyyy; nhận cả chuỗi ngày học (`2026-12-01`) lẫn thời điểm ISO (server trả UTC `…Z`: đổi sang [zone]
 * trước, kẻo 01:30 sáng giờ VN hiện thành hôm trước); sai định dạng thì giữ nguyên.
 */
fun formatDay(iso: String, zone: ZoneId = ZoneId.systemDefault()): String =
    runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(zone).format(DAY) }
        .recoverCatching { LocalDate.parse(iso).format(DAY) }
        .getOrElse { iso }
