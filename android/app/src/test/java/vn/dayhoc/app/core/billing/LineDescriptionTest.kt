package vn.dayhoc.app.core.billing

import org.junit.Assert.assertEquals
import org.junit.Test

class LineDescriptionTest {
    @Test
    fun `dong buoi doi ngay ISO sang ngay thang, giu phan chu con lai`() {
        assertEquals("Buổi 19/12", lineDescription("session", "Buổi 2026-12-19"))
        assertEquals("Buổi 05/01 (không tính)", lineDescription("session", "Buổi 2027-01-05 (không tính)"))
        assertEquals("Buổi 19/12 (chưa điểm danh, không tính)", lineDescription("session", "Buổi 2026-12-19 (chưa điểm danh, không tính)"))
    }

    @Test
    fun `dong buoi khong co ngay thi giu nguyen`() {
        assertEquals("12 buổi", lineDescription("session", "12 buổi"))
        assertEquals("Buổi 19/12", lineDescription("session", "Buổi 19/12"))
    }

    @Test
    fun `dong khac va loai la giu nguyen mo ta giao vien go`() {
        assertEquals("Bù buổi 2026-12-19", lineDescription("discount", "Bù buổi 2026-12-19"))
        assertEquals("Bù buổi 2026-12-19", lineDescription("loai_moi", "Bù buổi 2026-12-19"))
    }
}
