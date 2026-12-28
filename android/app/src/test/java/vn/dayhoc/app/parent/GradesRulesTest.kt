package vn.dayhoc.app.parent

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.dayhoc.app.core.format.formatAverage
import vn.dayhoc.app.core.format.savedAtText

fun grade(id: String, date: String = "2026-11-05", score: Double? = 8.0, comment: String? = null) =
    FamilyGradeDto(id, "Bài $id", "test", date, 10.0, 1.0, score, comment)

fun gradeClass(id: String, status: String = "current", average: Double? = 7.0, items: List<FamilyGradeDto> = listOf(grade("g-$id"))) =
    FamilyGradeClassDto(id, "Lớp $id", status, average, items)

class GradesRulesTest {
    private val today = LocalDate.of(2026, 11, 12)

    /** L17, Q1: lớp cũ xếp sau, lớp cũ không có gì thì ẩn; lớp đang học chưa có điểm vẫn hiện. */
    @Test
    fun `lop cu xep sau, lop cu trong thi an`() {
        val list = listOf(
            gradeClass("cu", "archived"), gradeClass("trong", "left", null, emptyList()), gradeClass("a"),
            gradeClass("moi", average = null, items = emptyList()), gradeClass("roi", "left"), gradeClass("la", "paused_v9"),
        )
        assertEquals(listOf("a", "moi", "la", "cu", "roi"), gradeClasses(list).map { it.classId })
    }

    @Test
    fun `ngay bai gan nhat khong sau hom nay`() {
        val items = listOf(grade("1", "2026-11-20"), grade("2", "2026-11-05"), grade("3", "2026-10-31"), grade("4", "hỏng"))
        assertEquals(LocalDate.of(2026, 11, 5), latestGradeDay(items, today))
        assertEquals(today, latestGradeDay(listOf(grade("1", "2026-11-12")), today))
        assertNull(latestGradeDay(listOf(grade("1", "2026-11-20")), today))
        assertNull(latestGradeDay(emptyList(), today))
    }

    /** A5: app chỉ hiện số của máy chủ, luôn một số lẻ. */
    @Test
    fun `A5 trung binh mot so le, dau phay`() {
        assertEquals("7,0", formatAverage(7.0))
        assertEquals("6,3", formatAverage(6.3))
        assertEquals("10,0", formatAverage(10.0))
        assertEquals("0,0", formatAverage(0.0))
    }

    @Test
    fun `gio cua ban luu theo mui gio`() = assertEquals("19:40, 12/11", savedAtText(Instant.parse("2026-11-12T12:40:00Z"), VN))

    /** A12: chỉ kết luận điểm đã xóa khi vừa có bản mới từ máy chủ. */
    @Test
    fun `A12 dau diem mo tu tin con, da xoa, lop het dong`() {
        val fresh = FamilyGradesUiState("a", listOf(gradeClass("c1", items = listOf(grade("g1"))), gradeClass("c2", items = emptyList())))
        assertEquals(OpenedGrade.Found, openedGrade(fresh, "c1", "g1"))
        assertEquals(OpenedGrade.Found, openedGrade(fresh, "c1", null))
        assertEquals(OpenedGrade.ItemGone, openedGrade(fresh, "c1", "x"))
        assertEquals(OpenedGrade.ClassGone, openedGrade(fresh, "c2", "g1"))
        assertEquals(OpenedGrade.ClassGone, openedGrade(fresh, "c9", null))
        for (old in listOf(fresh.copy(loading = true), fresh.copy(offline = true), fresh.copy(stale = true), FamilyGradesUiState("a"))) {
            assertNull(openedGrade(old, "c1", "x"))
            assertNull(openedGrade(old, "c9", "g1"))
        }
    }
}
