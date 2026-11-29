package vn.dayhoc.app.teacher.schedule

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import vn.dayhoc.app.teacher.today.TodaySession

/** Thứ Hai của tuần chứa [date] (tuần Việt Nam bắt đầu Thứ Hai). */
fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

fun weekDays(start: LocalDate): List<LocalDate> = (0L..6L).map(start::plusDays)

private val DM = DateTimeFormatter.ofPattern("dd/MM")
private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** "09/11 – 15/11/2026". */
fun weekLabel(start: LocalDate): String = "${DM.format(start)} – ${DMY.format(start.plusDays(6))}"

fun weekdayShort(d: DayOfWeek) = if (d == DayOfWeek.SUNDAY) "CN" else "T${d.value + 1}"

fun dayOf(s: TodaySession, zone: ZoneId): LocalDate = s.start.atZone(zone).toLocalDate()

/** Số chấm dưới ô ngày: buổi chưa hủy, tối đa 3. */
fun dotsByDay(sessions: List<TodaySession>, zone: ZoneId): Map<LocalDate, Int> =
    sessions.filter { it.status != "cancelled" }.groupingBy { dayOf(it, zone) }.eachCount().mapValues { minOf(it.value, 3) }

/**
 * Buổi trùng giờ (chỉ cảnh báo, không chặn): mã buổi → tên lớp của buổi bắt đầu sớm hơn mà nó chồng lên.
 * Buổi đã hủy không tính.
 */
fun conflicts(sessions: List<TodaySession>): Map<String, String> {
    val live = sessions.filter { it.status != "cancelled" }.sortedBy { it.start }
    return buildMap {
        live.forEachIndexed { i, s ->
            live.take(i).lastOrNull { it.end > s.start }?.let { put(s.id, it.className) }
        }
    }
}

/** `startsAt` mới: ISO 8601 có offset và luôn có giây (hợp đồng bắt buộc), vd "2026-12-18T18:00:00+07:00". */
fun startsAtIso(date: LocalDate, time: LocalTime, zone: ZoneId): String =
    DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(date.atTime(time).atZone(zone).toOffsetDateTime())

/** Server từ chối giờ ở quá khứ (422): chặn sẵn ở app. */
fun isFuture(date: LocalDate, time: LocalTime, zone: ZoneId, now: Instant): Boolean = date.atTime(time).atZone(zone).toInstant() > now

/** Dời / hủy chỉ cho buổi `planned` chưa có lô điểm danh chờ; tạo buổi bù chỉ cho buổi đã hủy. */
data class ChangeActions(val reschedule: Boolean, val makeup: Boolean, val cancel: Boolean)

fun changeActions(s: TodaySession): ChangeActions {
    val planned = s.status == "planned" && !s.pending
    return ChangeActions(reschedule = planned, makeup = s.status == "cancelled", cancel = planned)
}
