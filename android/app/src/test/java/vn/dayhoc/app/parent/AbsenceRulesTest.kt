package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

/** Luật P04 (cùng ca với `AbsenceRulesTests` bên iOS). */
class AbsenceRulesTest {
    private val now = Instant.parse("2026-12-16T12:00:00Z") // T4 16/12 19:00 giờ VN

    private fun planned(day: Int, hour: Int = 18) = session(day, status = "planned", hour = hour)
    private fun nextWeek(vararg s: FamilySessionDto) = FamilyWeekDto("a", "2026-12-21", "2026-12-27", FamilySummaryDto(), s.toList())

    @Test
    fun `bookable chi buoi planned chua bat dau chua bao`() {
        assertTrue(bookable(planned(17), now, emptySet()))
        assertFalse(bookable(planned(16, hour = 18), now, emptySet())) // 18:00 < 19:00: đã bắt đầu
        assertFalse(bookable(session(17, status = "cancelled"), now, emptySet()))
        assertFalse(bookable(session(17, status = "taught"), now, emptySet()))
        assertFalse(bookable(planned(17), now, setOf("s1718")))
        assertFalse(bookable(planned(17).copy(startsAt = "x"), now, emptySet()))
    }

    @Test
    fun `gop hai tuan, bo trung, sap theo gio, danh dau da bao`() {
        val dup = planned(18)
        val options = absenceOptions(
            listOf(week("a", listOf(planned(18), planned(17), session(15, attendance = "present"))), nextWeek(dup, planned(21, hour = 6))),
            reported = setOf("s1718"),
            now = now,
            zone = VN,
        )
        assertEquals(listOf("s1718", "s1818", "s216"), options.map { it.sessionId })
        assertEquals(listOf(true, false, false), options.map { it.reported })
        assertEquals(21, options.last().start.dayOfMonth) // 06:00 T2 21/12 VN = 23:00Z CN 20/12
        assertEquals("T2 21/12 · 06:00–07:30 · Toán 9A", formatOption(options.last()))
    }

    @Test
    fun `nextBookable uu tien buoi chon san, bo buoi da bao, sang tuan sau`() {
        val options = absenceOptions(listOf(week("a", listOf(planned(17))), nextWeek(planned(22))), setOf("s1718"), now, VN)
        assertEquals("s2218", nextBookable(options)?.sessionId)
        assertEquals("s2218", nextBookable(options, preferred = "s1718")?.sessionId)
        assertNull(nextBookable(options.filter { it.reported }))
    }

    @Test
    fun `canSubmit can buoi, ly do, ghi chu khi Khac, toi da 300`() {
        val o = absenceOptions(listOf(week("a", listOf(planned(17)))), emptySet(), now, VN).single()
        assertFalse(canSubmit(null, AbsenceReason.Sick, ""))
        assertFalse(canSubmit(o, null, ""))
        assertTrue(canSubmit(o, AbsenceReason.Sick, ""))
        assertFalse(canSubmit(o, AbsenceReason.Other, "  "))
        assertTrue(canSubmit(o, AbsenceReason.Other, "Đi khám răng"))
        assertTrue(canSubmit(o, AbsenceReason.Family, "a".repeat(ABSENCE_NOTE_MAX)))
        assertFalse(canSubmit(o, AbsenceReason.Family, "a".repeat(ABSENCE_NOTE_MAX + 1)))
        assertFalse(canSubmit(o.copy(reported = true), AbsenceReason.Sick, ""))
    }

    @Test
    fun `ma loi doi sang AbsenceError`() {
        fun http(code: String, status: Int) = ApiError.Http(code, status, JsonObject(emptyMap()))
        assertEquals(AbsenceError.Started, absenceError(http("ABSENCE_SESSION_STARTED", 409)))
        assertEquals(AbsenceError.Cancelled, absenceError(http("SESSION_CANCELLED", 409)))
        assertEquals(AbsenceError.NotFound, absenceError(http("NOT_FOUND", 404)))
        assertEquals(AbsenceError.RateLimited, absenceError(http("RATE_LIMITED", 429)))
        assertEquals(AbsenceError.Invalid, absenceError(http("VALIDATION_FAILED", 422)))
        assertEquals(AbsenceError.Network, absenceError(ApiError.Network))
        assertEquals(AbsenceError.Network, absenceError(ApiError.Timeout))
        assertEquals(AbsenceError.Generic, absenceError(http("INTERNAL", 500)))
        assertTrue(AbsenceError.NotFound.needsRefresh())
        assertFalse(AbsenceError.RateLimited.needsRefresh())
    }

    @Test
    fun `gio co phan le giay va offset deu doc duoc`() {
        assertEquals(zoned("2026-12-15T18:00:00+07:00", VN)?.toInstant(), zoned("2026-12-15T11:00:00.000Z", VN)?.toInstant())
        assertNull(zoned("x", VN))
    }
}
