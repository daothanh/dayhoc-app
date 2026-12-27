package vn.dayhoc.app.parent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun `ma 10 ky tu cung nhan, viet lien hay chia nhom`() {
        val want = InviteInput.Code("7K3QZ9XM4W")
        for (raw in listOf("7K3QZ9XM4W", " 7k3qz-9xm4w\n", "7K3QZ 9XM4W", "7K3 QZ9 XM4W", "Hoặc nhập mã 7k3qz9xm4w trong ứng dụng.")) {
            assertEquals(raw, want, parseInviteInput(raw))
        }
        assertNull(parseInviteInput("7K3QZ9XM4U"))
        assertNull(parseInviteInput("7K3QZ9XM4WA"))
        assertNull(parseInviteInput("mã 7K3QZ9XM hoặc 7K3QZ9XM4W"))
        // Chữ không dấu đứng cạnh mã 8 ký tự: gộp lại vừa đủ 10 nhưng không phải mã.
        for (raw in listOf("Ma 7K3QZ9XM", "Ma moi 7K3QZ9XM", "7K3QZ9XM nha", "Ma\u00a07K3QZ9XM")) assertEquals(raw, InviteInput.Code("7K3QZ9XM"), parseInviteInput(raw))
        assertNull(parseInviteInput("Ma 7K3Q-Z9XM"))
        assertNull(parseInviteInput("Ma 7K3Q Z9XM"))
    }

    @Test
    fun `ma 10 ky tu go tach nhom cuoi ngan thi khong bi cat con 8`() {
        val want = InviteInput.Code("7K3QZ9XM4W")
        for (raw in listOf("7K3QZ9XM-4W", "7K3QZ9XM 4W", "7K3QZ9XM 4 W", "7K 3Q Z9 XM 4W")) assertEquals(raw, want, parseInviteInput(raw))
        // Gõ dở, hoặc nhóm cuối nằm trong câu: không gửi 8 ký tự đầu.
        for (raw in listOf("7K3QZ9XM 4", "7K3QZ9XM-4", "Ma 7K3QZ9XM 4W", "mã 7K3QZ9XM-4W trong ứng dụng")) assertNull(raw, parseInviteInput(raw))
        assertFalse(canSubmitInvite("7K3QZ9XM 4"))
        assertFalse(canSubmitInvite("7K3QZ9XM-4"))
        assertTrue(canSubmitInvite("7K3QZ9XM-4W"))
    }

    @Test
    fun `nut Tiep tuc bat o dung 8 hoac 10 ky tu, link va tin nhan van gui duoc`() {
        for (on in listOf(
            "7K3QZ9XM", "7k3q-z9xm", "7K3QZ9XM4W", "7K3QZ 9XM4W", "Ma moi 7K3QZ9XM",
            // Đủ độ dài mà sai ký tự, link mất mã: vẫn bấm được để đọc lỗi.
            "7K3QZ9XU", "https://dayhoc.app/i/#t=abc", "https://dayhoc.app/i/",
        )) assertTrue(on, canSubmitInvite(on))
        for (off in listOf("", "  ", "7K3Q", "7K3QZ9X", "7K3QZ9XM4", "7K3Q-Z9XM-4", "7K3QZ9XM4WA")) assertFalse(off, canSubmitInvite(off))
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
    fun `link mo app chi nhan dung scheme, host, duong dan`() {
        assertEquals(InviteLink("q3Zp8mT1_x-V0k"), parseInviteLink("https://dayhoc.app/i/#t=q3Zp8mT1_x-V0k"))
        assertEquals(InviteLink("abc"), parseInviteLink("https://dayhoc.app/i/?utm_source=zalo#x=1&t=abc&y=2"))
        for (other in listOf(
            null,
            "",
            "http://dayhoc.app/i/#t=abc",
            "dayhoc://dayhoc.app/i/#t=abc",
            "https://evil.app/i/#t=abc",
            "https://dayhoc.app.evil.com/i/#t=abc",
            "https://dayhoc.app@evil.com/i/#t=abc",
            "https://x@dayhoc.app/i/#t=abc",
            "https://dayhoc.app:8443/i/#t=abc",
            "https://dayhoc.app/i#t=abc",
            "https://dayhoc.app/i/x#t=abc",
            "https://dayhoc.app/terms#t=abc",
            "https://evil.app/#https://dayhoc.app/i/#t=abc",
        )) assertNull(other, parseInviteLink(other))
    }

    @Test
    fun `link cua DayHoc nhung mat ma hoac ma hong thi van nhan de bao khong dung duoc`() {
        for (broken in listOf("", "#", "#t=", "?t=abc", "#t=a%20b", "#t=" + "a".repeat(129))) {
            assertEquals(broken, InviteLink(null), parseInviteLink("https://dayhoc.app/i/$broken"))
        }
    }

    @Test
    fun `link dai hon 2048 ky tu thi bo qua`() {
        val base = "https://dayhoc.app/i/?x=#t=abc"
        val longest = base.replace("x=", "x=" + "a".repeat(2048 - base.length))
        assertEquals(InviteLink("abc"), parseInviteLink(longest))
        assertNull(parseInviteLink(longest.replace("x=", "x=a")))
    }

    @Test
    fun `ma moi khong lo khi in ra`() {
        assertEquals("InviteLink", parseInviteLink("https://dayhoc.app/i/#t=bimat").toString())
    }

    @Test
    fun `han ket noi theo mui gio may, ngay sai dinh dang thi an`() {
        assertEquals("17:30, 16/11/2026", formatInviteExpiry("2026-11-16T10:30:00.000Z", VN))
        assertNull(formatInviteExpiry("hôm qua", VN))
    }

    @Test
    fun `dan nguyen tin nhan moi cua giao vien`() {
        val share = "Mời anh/chị theo dõi việc học của Nguyễn Minh Anh trên DayHoc: https://dayhoc.app/i#t=q3Zp8mT1_x-V0k\n" +
            "Hoặc nhập mã 7K3QZ9XM trong ứng dụng (mã dùng trong 48 giờ, link hết hạn sau 7 ngày)."
        // Có link thì link thắng, token dừng ở hết ký tự base64url.
        assertEquals(InviteInput.Token("q3Zp8mT1_x-V0k"), parseInviteInput(share))
        assertEquals(InviteInput.Code("7K3QZ9XM"), parseInviteInput("Hoặc nhập mã 7k3qz9xm trong ứng dụng (mã dùng trong 48 giờ)."))
        // Hai mã trong câu: không đoán.
        assertNull(parseInviteInput("mã 7K3QZ9XM hoặc AAAABBBB"))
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
