package vn.dayhoc.app.core.format

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

// Định dạng dùng chung giữa các vai trò (giáo viên, phụ huynh).

fun toInstant(iso: String): Instant = OffsetDateTime.parse(iso).toInstant()

/** Chuỗi giờ sai định dạng thì `null`: buổi đó bị bỏ qua thay vì làm sập màn. */
fun toInstantOrNull(iso: String): Instant? = try {
    toInstant(iso)
} catch (e: DateTimeParseException) {
    null
}

private val HHMM = DateTimeFormatter.ofPattern("HH:mm")
private val DM = DateTimeFormatter.ofPattern("dd/MM")

fun formatTime(at: Instant, zone: ZoneId): String = HHMM.format(at.atZone(zone))

private fun weekdayShort(d: DayOfWeek) = if (d == DayOfWeek.SUNDAY) "CN" else "T${d.value + 1}"

/** "T2 16/11" cho dòng "Buổi tiếp theo". */
fun formatShortDay(date: LocalDate) = "${weekdayShort(date.dayOfWeek)} ${DM.format(date)}"

/** "6.800.000 đ". */
fun formatVnd(amount: Long): String = amount.toString().reversed().chunked(3).joinToString(".").reversed() + " đ"

/** Đếm ngược "4:59". */
fun mmss(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
