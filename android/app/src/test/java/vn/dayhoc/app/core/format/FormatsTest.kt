package vn.dayhoc.app.core.format

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatsTest {
    @Test
    fun `dinh dang ngay ngan va tien`() {
        assertEquals("T2 16/11", formatShortDay(LocalDate.of(2026, 11, 16)))
        assertEquals("CN 15/11", formatShortDay(LocalDate.of(2026, 11, 15)))
        assertEquals("6.800.000 đ", formatVnd(6_800_000))
        assertEquals("950 đ", formatVnd(950))
        assertEquals("1.000 đ", formatVnd(1000))
    }
}
