package vn.dayhoc.app.core.format

import java.math.BigDecimal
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

/** Số lẻ kiểu Việt, bỏ số 0 thừa: 10.0 → "10", 8.25 → "8,25". */
fun formatDecimal(n: Double): String = BigDecimal.valueOf(n).stripTrailingZeros().toPlainString().replace('.', ',')

/** "6.800.000 đ". */
fun formatVnd(amount: Long): String = amount.toString().reversed().chunked(3).joinToString(".").reversed() + " đ"

private val DECIMALS = Regex("[.,][0-9]{1,2}[^0-9]*$")
private val LEADING_ZEROS = Regex("^0+(?=[0-9])")

/** Chữ số của ô tiền, kể cả khi dán "500.000,00 đ". Giữ dư một chữ số so với [max] để số quá dài vẫn vượt trần, không bị cắt thành số hợp lệ. */
fun amountDigits(text: String, max: Long): String =
    text.replace(DECIMALS, "").filter { it in '0'..'9' }.replace(LEADING_ZEROS, "").take(max.toString().length + 1)

/** Như [amountDigits], cho ô không có câu lỗi quá trần: số vượt [max] thì không nhận, giữ [old]. */
fun amountInput(text: String, old: String, max: Long): String =
    amountDigits(text, max).let { if ((it.toLongOrNull() ?: 0) > max) old else it }

/** Đếm ngược "4:59". */
fun mmss(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

private val EMAIL = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

fun isValidEmail(email: String) = EMAIL.matches(email.trim())
