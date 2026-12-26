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

    @Test
    fun `o tien nhan so dan vao, bo phan le, khong cat so qua dai thanh so hop le`() {
        val max = 1_000_000_000L
        listOf("500.000,00", "500,000.00", "500000.0", "500.000,00 đ", "500.000đ", "500,000", " 0500 000 ").forEach { assertEquals(it, "500000", amountDigits(it, max)) }
        assertEquals("1000000000", amountDigits("1.000.000.000", max))
        assertEquals("10000000000", amountDigits("100000000000000000000", max))
        listOf("0", "000").forEach { assertEquals("0", amountDigits(it, max)) }
        listOf("", "đ", "٣").forEach { assertEquals(it, "", amountDigits(it, max)) }
    }
}
