package vn.dayhoc.app.parent

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Ô ngày của thẻ chuyên cần (P02 D). Thứ tự = ưu tiên khi một ngày có nhiều buổi: vắng nổi nhất. */
enum class DayMark { Absent, Excused, Late, Present, NotRecorded, Upcoming, Cancelled, None }

data class WeekDay(val date: LocalDate, val mark: DayMark)

/** [attended]/[recorded] = "Có mặt 2/3" (đi muộn tính là có mặt); [next] = giờ bắt đầu buổi tới trong tuần, theo [zone]. */
data class WeekView(val days: List<WeekDay>, val attended: Int, val recorded: Int, val next: ZonedDateTime?)

/**
 * Gom buổi của tuần (Thứ Hai → Chủ Nhật) vào 7 ô. Server gửi giờ UTC (`…Z`): đổi sang [zone] rồi mới lấy ngày.
 * shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác.
 */
fun weekView(dto: FamilyWeekDto, now: Instant, zone: ZoneId): WeekView {
    val start = LocalDate.parse(dto.weekStart)
    val sessions = dto.sessions.mapNotNull { s ->
        val begin = runCatching { OffsetDateTime.parse(s.startsAt).atZoneSameInstant(zone) }.getOrNull() ?: return@mapNotNull null
        val end = runCatching { OffsetDateTime.parse(s.endsAt) }.getOrNull() ?: return@mapNotNull null
        Triple(s, begin, markOf(s, end.toInstant(), now))
    }
    val days = (0L..6L).map { i ->
        val date = start.plusDays(i)
        WeekDay(date, sessions.filter { it.second.toLocalDate() == date }.minOfOrNull { it.third } ?: DayMark.None)
    }
    val sum = dto.summary
    val next = sessions.filter { it.first.sessionStatus != "cancelled" && it.second.toInstant().isAfter(now) }.minByOrNull { it.second }?.second
    return WeekView(days, sum.present + sum.late, sum.present + sum.late + sum.excused + sum.unexcused, next)
}

private fun markOf(s: FamilySessionDto, end: Instant, now: Instant): DayMark = when {
    s.sessionStatus == "cancelled" -> DayMark.Cancelled
    s.attendanceStatus == "present" -> DayMark.Present
    s.attendanceStatus == "late" -> DayMark.Late
    s.attendanceStatus == "excused" -> DayMark.Excused
    s.attendanceStatus == "unexcused" -> DayMark.Absent
    end.isAfter(now) -> DayMark.Upcoming
    else -> DayMark.NotRecorded
}

/** Thứ Hai của tuần có [day]. */
fun weekStart(day: LocalDate): LocalDate = day.with(DayOfWeek.MONDAY)

private val DAY_MONTH = DateTimeFormatter.ofPattern("dd/MM")

/** "28/12 – 03/01": tuần có [day]. */
fun weekRange(day: LocalDate): String = weekStart(day).let { "${DAY_MONTH.format(it)} – ${DAY_MONTH.format(it.plusDays(6))}" }

/** [day] nếu nằm ngoài tuần này, không thì `null` (tuần này). */
fun otherWeek(day: LocalDate?, today: LocalDate): LocalDate? = day?.takeIf { weekStart(it) != weekStart(today) }

/** "Toán 9A · Cô Lan", nhiều lớp nối bằng ", "; em đã nghỉ thì chỉ còn tên giáo viên. */
fun classLine(student: FamilyStudentDto): String =
    if (student.status == "left") student.teacherName.orEmpty() else student.classes.joinToString(", ") { "${it.name} · ${it.teacherName}" }

/** Đang nghỉ thì không có buổi học để xem. Trạng thái lạ coi như đang học. */
val FamilyStudentDto.away get() = status == "paused" || status == "left"

/** Lọc tab Học phí theo em [id]: chỉ khi còn em đó và có chip để bỏ lọc (≥ 2 con). */
fun invoiceFilter(id: String?, children: List<FamilyStudentDto>): String? =
    id.takeIf { children.size > 1 && children.any { c -> c.id == id } }

/** Em phải mở theo thông báo có [ids]: em đang chọn nếu có trong đó (hoặc server không nói em nào), không thì em đầu tiên; `null` = không còn xem được em nào. */
fun childToOpen(ids: List<String>, children: List<FamilyStudentDto>, selected: String?): String? {
    val known = children.map { it.id }
    if (ids.isEmpty()) return selected.takeIf { it in known } ?: known.firstOrNull()
    return selected.takeIf { it in ids && it in known } ?: ids.firstOrNull { it in known }
}

/** "T2" … "T7", "CN". */
fun weekdayShort(d: DayOfWeek): String = if (d == DayOfWeek.SUNDAY) "CN" else "T${d.value + 1}"

private val DAY_TIME = DateTimeFormatter.ofPattern("dd/MM · HH:mm")

/** "T6 13/11 · 17:30" theo múi giờ của [t]. */
fun formatNext(t: ZonedDateTime): String = "${weekdayShort(t.dayOfWeek)} ${DAY_TIME.format(t)}"
