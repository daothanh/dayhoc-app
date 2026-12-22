package vn.dayhoc.app.parent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #45: đọc ô "Dán link hoặc nhập mã mời". */
class InviteRulesTest {
    @Test
    fun `ma 8 ky tu chuan hoa khoang trang, gach, chu thuong`() {
        val want = InviteInput.Code("7K3QZ9XM")
        assertEquals(want, parseInviteInput("7K3QZ9XM"))
        assertEquals(want, parseInviteInput("  7k3q-z9xm \n"))
        assertEquals(want, parseInviteInput("7K3Q Z9XM"))
        // I, L, O hợp lệ: server tự đổi theo Crockford.
        assertEquals(InviteInput.Code("ILO12345"), parseInviteInput("ilo12345"))
    }

    @Test
    fun `link lay token o fragment`() {
        assertEquals(InviteInput.Token("q3Zp8mT1xV0k"), parseInviteInput(" https://dayhoc.app/i#t=q3Zp8mT1xV0k "))
        assertEquals(InviteInput.Token("abc"), parseInviteInput("https://dayhoc.app/i#x=1&t=abc"))
        assertNull(parseInviteInput("https://dayhoc.app/i"))
        assertNull(parseInviteInput("https://dayhoc.app/i?t=abc"))
        assertNull(parseInviteInput("https://dayhoc.app/i#t="))
    }

    @Test
    fun `rac khong goi server`() {
        assertNull(parseInviteInput(""))
        assertNull(parseInviteInput("7K3QZ9X"))
        assertNull(parseInviteInput("7K3QZ9XMA"))
        assertNull(parseInviteInput("7K3QZ9XU")) // U không có trong Crockford
        assertNull(parseInviteInput("xin chào cô"))
    }

    @Test
    fun `dem nguoc mm ss`() {
        assertEquals("14:05", formatCountdown(845))
        assertEquals("00:00", formatCountdown(-3))
    }
}
