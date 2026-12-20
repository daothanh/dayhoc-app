package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.RuleDto
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.onboarding.minutesOf
import vn.dayhoc.app.teacher.onboarding.parseVnd
import vn.dayhoc.app.teacher.onboarding.rowsValid

/**
 * Nội dung form [T06c] Tạo lớp (ba khối Thông tin · Lịch · Học phí); sửa lớp tách ba màn theo [ClassSection].
 * Figma luôn chọn sẵn một kiểu học phí; [amount] trống = lớp chưa có học phí (khối Học phí để trống được).
 */
data class ClassFields(
    val name: String = "",
    val subject: String = "",
    val grade: Int? = null,
    val online: Boolean = false,
    val location: String = "",
    val capacity: String = "",
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val rows: List<ScheduleRow> = emptyList(),
    val feeType: String = FeeTypes.PER_SESSION,
    val amount: String = "",
    val chargeExcused: Boolean = true,
    val chargeUnexcused: Boolean = true,
    val deductCancelled: Boolean = false,
    val installments: Int = 1,
)

/** Lỗi theo trường, theo thứ tự trên màn (nút lưu cuộn tới lỗi đầu tiên). */
enum class FormError { Name, Subject, Grade, Location, Capacity, StartDate, EndDate, Rows, Amount, CourseNeedsSchedule }

/** Ba màn sửa lớp tách từ form (Figma J02 Thông tin, J03 Lịch học, J05 Học phí). */
enum class ClassSection { Info, Schedule, Fee }

val FormError.section: ClassSection
    get() = when (this) {
        FormError.Rows -> ClassSection.Schedule
        FormError.Amount, FormError.CourseNeedsSchedule -> ClassSection.Fee
        else -> ClassSection.Info
    }

/** Lỗi của một màn sửa ([section] `null` = form tạo lớp đủ ba khối): màn này không chặn lưu vì lỗi nằm ở màn khác. */
fun formErrors(f: ClassFields, section: ClassSection?): List<FormError> =
    formErrors(f).filter { section == null || it.section == section }

fun formErrors(f: ClassFields): List<FormError> = buildList {
    if (f.name.isBlank()) add(FormError.Name)
    if (f.subject.isBlank()) add(FormError.Subject)
    if (f.grade == null) add(FormError.Grade)
    if (!f.online && f.location.isBlank()) add(FormError.Location)
    if (f.capacity.isNotBlank() && f.capacity.toIntOrNull() !in 1..500) add(FormError.Capacity)
    if (f.startDate == null) add(FormError.StartDate)
    if (f.startDate != null && f.endDate != null && f.endDate < f.startDate) add(FormError.EndDate)
    if (f.rows.isNotEmpty() && !rowsValid(f.rows)) add(FormError.Rows)
    if (f.amount.isNotBlank() && parseVnd(f.amount) !in 1L..1_000_000_000L) add(FormError.Amount)
    // Server tính tổng buổi của khóa từ ngày kết thúc và lịch (US-1.2).
    if (f.feeType == FeeTypes.COURSE && f.amount.isNotBlank() && (f.endDate == null || f.rows.isEmpty())) {
        add(FormError.CourseNeedsSchedule)
    }
}

fun fieldsOf(d: ClassDetailDto, nextKey: () -> Int) = ClassFields(
    name = d.name,
    subject = d.subject,
    grade = d.grade,
    online = d.mode == "online",
    location = d.location.orEmpty(),
    capacity = d.capacity?.toString().orEmpty(),
    startDate = LocalDate.parse(d.startDate),
    endDate = d.endDate?.let(LocalDate::parse),
    rows = d.scheduleRules.sortedWith(compareBy({ it.weekday }, { minutesOf(it.startTime) }))
        .map { ScheduleRow(nextKey(), it.weekday, it.startTime, it.durationMin) },
    feeType = d.feeType ?: FeeTypes.PER_SESSION,
    amount = d.feeAmount?.toString().orEmpty(),
    chargeExcused = d.feeRules?.chargeExcused ?: true,
    chargeUnexcused = d.feeRules?.chargeUnexcused ?: true,
    deductCancelled = d.feeRules?.deductCancelled ?: false,
    installments = d.feeRules?.installments ?: 1,
)

fun rulesOf(f: ClassFields): List<RuleDto> =
    f.rows.mapNotNull { r -> r.weekday?.let { RuleDto(it, r.start, r.duration) } }
        .sortedWith(compareBy({ it.weekday }, { minutesOf(it.startTime) }))

private fun info(f: ClassFields): Map<String, Any?> = linkedMapOf(
    "name" to f.name.trim(),
    "subject" to f.subject.trim(),
    "grade" to f.grade,
    "mode" to if (f.online) "online" else "offline",
    "location" to f.location.trim().ifEmpty { null },
    "capacity" to f.capacity.toIntOrNull(),
    "startDate" to f.startDate?.toString(),
    "endDate" to f.endDate?.toString(),
)

private fun JsonObjectBuilder.putAny(k: String, v: Any?) {
    when (v) {
        null -> put(k, JsonNull)
        is String -> put(k, v)
        is Int -> put(k, v)
        else -> error("kiểu không hỗ trợ: $k")
    }
}

/** Body `POST /classes` (bỏ trường trống: tạo lớp không cần gửi `null`). */
fun createBody(id: String, f: ClassFields): JsonObject = buildJsonObject {
    put("id", id)
    info(f).forEach { (k, v) -> if (v != null) putAny(k, v) }
}

/** Body `PATCH /classes/{id}` chỉ các trường thông tin đã đổi; không đổi gì thì `null`. Xóa trường thì gửi `null`. */
fun infoPatch(old: ClassFields, new: ClassFields): JsonObject? {
    val a = info(old)
    val changed = info(new).filter { (k, v) -> a[k] != v }
    if (changed.isEmpty()) return null
    return buildJsonObject { changed.forEach { (k, v) -> putAny(k, v) } }
}

private data class Fee(val type: String?, val amount: Long?, val excused: Boolean, val unexcused: Boolean, val deduct: Boolean, val installments: Int)

/** Chỉ so các quy tắc thuộc kiểu học phí đang chọn (công tắc của kiểu khác không gửi). */
private fun fee(f: ClassFields) = when {
    f.amount.isBlank() -> Fee(null, null, true, true, false, 1)
    f.feeType == FeeTypes.PER_SESSION -> Fee(f.feeType, parseVnd(f.amount), f.chargeExcused, f.chargeUnexcused, false, 1)
    f.feeType == FeeTypes.MONTHLY -> Fee(f.feeType, parseVnd(f.amount), true, true, f.deductCancelled, 1)
    else -> Fee(f.feeType, parseVnd(f.amount), true, true, false, f.installments)
}

/** Body `PATCH /classes/{id}` cho học phí; không đổi thì `null`. Xóa số tiền = bỏ học phí: `feeType`, `feeAmount` cùng `null`. */
fun feePatch(old: ClassFields, new: ClassFields): JsonObject? {
    val n = fee(new)
    if (fee(old) == n) return null
    return buildJsonObject {
        if (n.type == null) {
            put("feeType", JsonNull)
            put("feeAmount", JsonNull)
            return@buildJsonObject
        }
        put("feeType", n.type)
        put("feeAmount", n.amount)
        putJsonObject("feeRules") {
            when (n.type) {
                FeeTypes.PER_SESSION -> {
                    put("chargeExcused", n.excused)
                    put("chargeUnexcused", n.unexcused)
                }
                FeeTypes.MONTHLY -> put("deductCancelled", n.deduct)
                else -> put("installments", n.installments)
            }
        }
    }
}

/** Buổi đang soạn [mine] chồng giờ với buổi [theirs] của lớp [name]. */
data class Clash(val name: String, val mine: RuleDto, val theirs: ClassRuleDto)

/** Lớp khác (đang mở) đầu tiên có buổi chồng giờ với lịch đang soạn: cảnh báo, không chặn lưu (Figma I08). */
fun clashWith(rows: List<ScheduleRow>, others: List<ClassDto>, selfId: String?): Clash? {
    for (o in others) {
        if (o.id == selfId) continue
        for (r in rows) {
            val day = r.weekday ?: continue
            val s = minutesOf(r.start)
            val hit = o.scheduleRules.firstOrNull { x ->
                if (x.weekday != day) return@firstOrNull false
                val xs = runCatching { minutesOf(x.startTime) }.getOrNull() ?: return@firstOrNull false
                s < xs + x.durationMin && xs < s + r.duration
            }
            if (hit != null) return Clash(o.name, RuleDto(day, r.start, r.duration), hit)
        }
    }
    return null
}

/** Số buổi theo lịch từ [start] tới hết [end] (banner xem trước "16 buổi đến hết 24/01/2027"). Server còn trừ ngày lễ. */
fun sessionCount(rules: List<RuleDto>, start: LocalDate, end: LocalDate): Int {
    if (end < start) return 0
    var n = 0
    var d = start
    while (d <= end) {
        n += rules.count { it.weekday == d.dayOfWeek.value }
        d = d.plusDays(1)
    }
    return n
}
