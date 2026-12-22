package vn.dayhoc.app.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DhNavItemTest {
    @Test
    fun `mac dinh khong co huy hieu`() {
        val item = DhNavItem("Con", 0, 0)
        assertNull(item.badge)
        assertNull(navBadgeText(item.badge))
    }

    @Test
    fun `chu tren huy hieu`() {
        assertNull(navBadgeText(0))
        assertEquals("3", navBadgeText(3))
        assertEquals("99", navBadgeText(99))
        assertEquals("99+", navBadgeText(100))
    }
}
