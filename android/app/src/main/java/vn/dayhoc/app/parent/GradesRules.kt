package vn.dayhoc.app.parent

import java.time.LocalDate

/** Con đã rời lớp hoặc lớp đã lưu trữ. Trạng thái lạ coi như đang học. */
val FamilyGradeClassDto.old get() = status == "left" || status == "archived"

/** Khối Điểm ở tab Con: lớp cũ xếp sau, lớp cũ không có gì thì ẩn. */
fun gradeClasses(classes: List<FamilyGradeClassDto>): List<FamilyGradeClassDto> =
    classes.filterNot { it.old && it.items.isEmpty() }.sortedBy { it.old }

/** Ngày của bài gần nhất không sau [today]. */
fun latestGradeDay(items: List<FamilyGradeDto>, today: LocalDate): LocalDate? =
    items.mapNotNull { gradeDay(it) }.filterNot { it.isAfter(today) }.maxOrNull()

fun gradeDay(g: FamilyGradeDto): LocalDate? = runCatching { LocalDate.parse(g.date) }.getOrNull()

/** [ItemGone]: đầu điểm của tin đã bị xóa. [ClassGone]: lớp không còn dòng nào để xem. */
enum class OpenedGrade { Found, ItemGone, ClassGone }

/** Lớp [classId] và đầu điểm [itemId] (`null` = không mở từ tin) còn không; `null` = chưa có bản mới từ máy chủ nên chưa biết. */
fun openedGrade(s: FamilyGradesUiState, classId: String, itemId: String?): OpenedGrade? {
    val classes = s.classes?.takeUnless { s.loading || s.offline || s.stale } ?: return null
    val items = classes.firstOrNull { it.classId == classId }?.items.orEmpty()
    return when {
        items.isEmpty() -> OpenedGrade.ClassGone
        itemId != null && items.none { it.id == itemId } -> OpenedGrade.ItemGone
        else -> OpenedGrade.Found
    }
}
