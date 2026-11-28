package vn.dayhoc.app.teacher.classes

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.teacher.attendance.repeatLabel

private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** Một thẻ lớp của [T06L]; chữ "Khối", "Tại chỗ"… ghép ở màn để theo tài nguyên chuỗi. */
data class ClassCard(
    val id: String,
    val name: String,
    val subject: String,
    val grade: Int,
    val online: Boolean,
    /** "T2-T4-T6 · 17:30–19:00"; các buổi khác giờ thì chỉ có thứ; chưa có lịch thì `null`. */
    val schedule: String?,
    val enrolled: Int,
    val capacity: Int?,
) {
    /** Lớp đầy: tag sĩ số tông Warning. */
    val full: Boolean get() = capacity != null && enrolled >= capacity
}

fun toClassCard(d: ClassDto) = ClassCard(
    id = d.id,
    name = d.name,
    subject = d.subject,
    grade = d.grade,
    online = d.mode == "online",
    schedule = scheduleLine(d.scheduleRules),
    enrolled = d.enrolledCount,
    capacity = d.capacity,
)

fun scheduleLine(rules: List<ClassRuleDto>): String? {
    val days = repeatLabel(rules.map { it.weekday }) ?: return null
    val slot = rules.map { it.startTime to it.durationMin }.distinct().singleOrNull() ?: return days
    val start = runCatching { LocalTime.parse(slot.first, HM) }.getOrNull() ?: return days
    return "$days · ${HM.format(start)}–${HM.format(start.plusMinutes(slot.second.toLong()))}"
}
