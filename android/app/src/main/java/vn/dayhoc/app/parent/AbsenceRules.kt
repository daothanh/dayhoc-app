package vn.dayhoc.app.parent

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

/** Lý do báo vắng theo contract (`AbsenceReason`). */
enum class AbsenceReason(val wire: String) {
    Sick("sick"),
    Family("family"),
    Other("other"),
    ;

    companion object {
        fun fromWire(w: String) = entries.firstOrNull { it.wire == w }
    }
}

/** AC4: dòng học phí dưới form theo lớp của buổi đang chọn; [chargeExcused] `null` (backend cũ, không thấy lớp) = câu chung. */
fun absenceFeeNotice(chargeExcused: Boolean?): Int = when (chargeExcused) {
    true -> R.string.absence_fee_charged
    false -> R.string.absence_fee_free
    null -> R.string.absence_fee_notice
}

/** Ghi chú tối đa (contract `CreateAbsenceRequest.note.maxLength`), đếm theo UTF-16 như backend (`String.length`). */
const val ABSENCE_NOTE_MAX = 300

/**
 * Cắt còn ≤ 300 đơn vị UTF-16, không cắt đôi cặp surrogate (emoji).
 * shortcut: emoji ghép bằng ZWJ có thể còn nửa cụm ở cuối; dùng BreakIterator nếu người dùng gặp.
 */
fun truncateNote(note: String): String {
    if (note.length <= ABSENCE_NOTE_MAX) return note
    val cut = if (Character.isHighSurrogate(note[ABSENCE_NOTE_MAX - 1])) ABSENCE_NOTE_MAX - 1 else ABSENCE_NOTE_MAX
    return note.substring(0, cut)
}

/** Một buổi trong danh sách chọn của P04; [reported] = đã có báo vắng đang hiệu lực ("Đã báo vắng", không chọn được). */
data class AbsenceOption(
    val sessionId: String,
    val classId: String,
    val className: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val reported: Boolean,
)

/** Buổi còn báo vắng được: chưa hủy, chưa diễn ra (`planned`), chưa bắt đầu so với [now]. Chưa tính đã báo. */
fun isUpcoming(s: FamilySessionDto, now: Instant): Boolean =
    s.sessionStatus == "planned" && runCatching { OffsetDateTime.parse(s.startsAt).toInstant().isAfter(now) }.getOrDefault(false)

/** Chọn được = còn báo vắng được và chưa báo. */
fun bookable(s: FamilySessionDto, now: Instant, reported: Set<String>): Boolean = isUpcoming(s, now) && s.sessionId !in reported

/**
 * Gộp các tuần (tuần này, tuần sau), bỏ buổi trùng, giữ buổi sắp tới, sắp theo giờ bắt đầu; giờ đổi sang [zone].
 * shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác.
 */
fun absenceOptions(weeks: List<FamilyWeekDto>, reported: Set<String>, now: Instant, zone: ZoneId): List<AbsenceOption> =
    weeks.flatMap { it.sessions }
        .distinctBy { it.sessionId }
        .filter { isUpcoming(it, now) }
        .mapNotNull { s ->
            val start = runCatching { OffsetDateTime.parse(s.startsAt).atZoneSameInstant(zone) }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { OffsetDateTime.parse(s.endsAt).atZoneSameInstant(zone) }.getOrNull() ?: return@mapNotNull null
            AbsenceOption(s.sessionId, s.classId, s.className, start, end, s.sessionId in reported)
        }
        .sortedBy { it.start }

/** Buổi chọn sẵn: [preferred] nếu còn chọn được, không thì buổi chọn được gần nhất (có thể sang tuần sau). */
fun nextBookable(options: List<AbsenceOption>, preferred: String? = null): AbsenceOption? =
    options.firstOrNull { it.sessionId == preferred && !it.reported } ?: options.firstOrNull { !it.reported }

/** Gửi được khi đã chọn buổi chưa báo, có lý do, ghi chú ≤ 300 và (lý do Khác) có ghi chú. */
fun canSubmit(option: AbsenceOption?, reason: AbsenceReason?, note: String): Boolean =
    option != null && !option.reported && reason != null && note.length <= ABSENCE_NOTE_MAX &&
        (reason != AbsenceReason.Other || note.isNotBlank())

/** Lỗi khi gửi hoặc hủy báo vắng, màn đổi sang câu tiếng Việt. */
enum class AbsenceError { Started, Cancelled, NotFound, RateLimited, Invalid, Network, Generic }

fun absenceError(e: ApiError): AbsenceError = when {
    e == ApiError.Network || e == ApiError.Timeout -> AbsenceError.Network
    e !is ApiError.Http -> AbsenceError.Generic
    e.code == ABSENCE_SESSION_STARTED -> AbsenceError.Started
    e.code == "SESSION_CANCELLED" -> AbsenceError.Cancelled
    e.httpStatus == 404 -> AbsenceError.NotFound
    e.code == ApiError.RATE_LIMITED -> AbsenceError.RateLimited
    e.code == ApiError.VALIDATION_FAILED -> AbsenceError.Invalid
    else -> AbsenceError.Generic
}

/** Lỗi này nghĩa là danh sách buổi / báo vắng đã cũ: tải lại. */
fun AbsenceError.needsRefresh() = this == AbsenceError.Started || this == AbsenceError.Cancelled || this == AbsenceError.NotFound

const val ABSENCE_SESSION_STARTED = "ABSENCE_SESSION_STARTED"

private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val DM = DateTimeFormatter.ofPattern("dd/MM")

/** "T6 13/11 · 17:30–19:00 · Toán 9A". */
fun formatOption(o: AbsenceOption): String =
    "${weekdayShort(o.start.dayOfWeek)} ${DM.format(o.start)} · ${HM.format(o.start)}–${HM.format(o.end)} · ${o.className}"

/** "T6 13/11". */
fun formatDay(t: ZonedDateTime): String = "${weekdayShort(t.dayOfWeek)} ${DM.format(t)}"

/** Giờ có offset của báo vắng → múi giờ [zone]; sai định dạng thì `null`. */
fun zoned(iso: String, zone: ZoneId): ZonedDateTime? = runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(zone) }.getOrNull()

/** "18:02 15/12". */
fun formatTimeDay(t: ZonedDateTime): String = "${HM.format(t)} ${DM.format(t)}"
