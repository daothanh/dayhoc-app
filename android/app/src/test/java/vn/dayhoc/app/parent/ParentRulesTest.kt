package vn.dayhoc.app.parent

import java.time.DayOfWeek
import java.time.Instant
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParentRulesTest {
    @Test
    fun `em mo theo thong bao`() {
        val kids = listOf(child("a"), child("b"), child("c"))
        // Server cũ không nói em nào: giữ em đang chọn.
        assertEquals("b", childToOpen(emptyList(), kids, "b"))
        assertEquals("a", childToOpen(emptyList(), kids, "x"))
        assertEquals("c", childToOpen(listOf("c"), kids, "a"))
        // Nhiều em: em đang chọn nếu có trong danh sách, không thì em đầu tiên còn xem được.
        assertEquals("c", childToOpen(listOf("b", "c"), kids, "c"))
        assertEquals("b", childToOpen(listOf("x", "b", "c"), kids, "a"))
        assertNull(childToOpen(listOf("x"), kids, "a"))
        assertNull(childToOpen(listOf("x"), kids, "x"))
        assertNull(childToOpen(emptyList(), emptyList(), null))
    }

    private val now = Instant.parse("2026-12-17T12:00:00Z") // T5 17/12 19:00 giờ VN

    @Test
    fun `gom buoi vao 7 o tu Thu Hai, ngay theo offset server`() {
        val w = weekView(
            week(
                "a",
                listOf(
                    session(14, attendance = "present"),
                    session(15, attendance = "unexcused"),
                    session(16, attendance = "excused"),
                    session(17, status = "planned", hour = 20), // 20:00 > 19:00: sắp tới
                    session(17, status = "planned", hour = 8), // đã qua, chưa điểm danh
                    session(18, status = "cancelled"),
                    session(19, attendance = "late"),
                ),
                FamilySummaryDto(present = 1, late = 1, excused = 1, unexcused = 1, notRecorded = 1, upcoming = 1),
            ),
            now,
            VN,
        )
        assertEquals(
            listOf(DayMark.Present, DayMark.Absent, DayMark.Excused, DayMark.NotRecorded, DayMark.Cancelled, DayMark.Late, DayMark.None),
            w.days.map { it.mark },
        )
        assertEquals(DayOfWeek.MONDAY, w.days.first().date.dayOfWeek)
        assertEquals(2 to 4, w.attended to w.recorded)
        assertEquals(OffsetDateTime.parse("2026-12-17T20:00:00+07:00").toInstant(), w.next!!.toInstant())
        assertEquals("T5 17/12 · 20:00", formatNext(w.next!!))
    }

    @Test
    fun `gio UTC doi sang mui gio, buoi 06h sang Thu Hai khong roi sang Chu Nhat truoc`() {
        // 06:00 T2 14/12 giờ VN = 23:00Z ngày 13/12.
        val early = session(14, attendance = "present", hour = 6)
        assertEquals("2026-12-13T23:00:00Z", early.startsAt)
        val w = weekView(week("a", listOf(early)), now, VN)
        assertEquals(DayMark.Present, w.days[0].mark)
        assertEquals(List(6) { DayMark.None }, w.days.drop(1).map { it.mark })

        val next = weekView(week("a", listOf(session(18, status = "planned", hour = 6))), now, VN).next!!
        assertEquals("T6 18/12 · 06:00", formatNext(next))
    }

    @Test
    fun `mot ngay nhieu buoi thi vang uu tien`() {
        val w = weekView(week("a", listOf(session(15, attendance = "present", hour = 8), session(15, attendance = "unexcused"))), now, VN)
        assertEquals(DayMark.Absent, w.days[1].mark)
    }

    @Test
    fun `tuan trong va gio sai dinh dang bi bo qua`() {
        val bad = session(15).copy(startsAt = "khong-phai-gio")
        val w = weekView(week("a", listOf(bad)), now, VN)
        assertEquals(List(7) { DayMark.None }, w.days.map { it.mark })
        assertNull(w.next)
        assertEquals(0, w.recorded)
    }

    @Test
    fun `dong lop cua con`() {
        assertEquals("Toán 9A · Cô Lan", classLine(child("a")))
        assertEquals("", classLine(FamilyStudentDto("x", "X")))
        assertEquals("CN", weekdayShort(DayOfWeek.SUNDAY))
    }
}
