package vn.dayhoc.app.core.otp

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

/** A7 và bảng "màn nhập mã" của dot1-ui.md. */
@OptIn(ExperimentalCoroutinesApi::class)
class OtpEntryTest {
    private val sent = mutableListOf<String>()
    private var sendError: ApiError? = null
    private var emailError: ApiError? = null

    private fun case(block: suspend TestScope.(OtpEntry) -> Unit) = runTest {
        block(
            OtpEntry(
                backgroundScope,
                { emailError?.let { throw it }; "lan@example.com" },
                { sent += it; sendError?.let { e -> throw e } },
                { currentTime },
            ),
        )
    }

    private fun limited(sec: Int?) = ApiError.Http("RATE_LIMITED", 429, retryAfterSec = sec)
    private val OtpEntry.now get() = state.value

    @Test
    fun `gui ma, dem nguoc 60 giay roi cho gui lai`() = case { otp ->
        otp.open()
        assertTrue(otp.now.sending)
        assertFalse(otp.now.inputEnabled)
        runCurrent()
        assertEquals("lan@example.com", otp.now.email)
        assertTrue(otp.now.inputEnabled)
        assertEquals(60, otp.now.resendIn)

        otp.sendCode()
        runCurrent()
        assertEquals(1, sent.size)

        advanceTimeBy(59_001)
        assertEquals(1, otp.now.resendIn)
        advanceTimeBy(1_000)
        assertEquals(0, otp.now.resendIn)
        otp.sendCode()
        runCurrent()
        assertEquals(2, sent.size)
    }

    @Test
    fun `bam gui hai lan chi gui mot ma`() = case { otp ->
        otp.sendCode()
        otp.sendCode()
        runCurrent()
        assertEquals(1, sent.size)
    }

    @Test
    fun `chi nhan 6 chu so, du 6 so moi gui duoc`() = case { otp ->
        otp.onCodeChange("1")
        assertEquals("", otp.now.code)
        otp.open()
        runCurrent()
        otp.onCodeChange("12a34 5")
        assertEquals("12345", otp.now.code)
        assertFalse(otp.now.canSubmit)
        otp.onCodeChange("1234567")
        assertEquals("123456", otp.now.code)
        assertTrue(otp.now.canSubmit)
    }

    @Test
    fun `sai ma thi tat nut cho toi khi sua ma`() = case { otp ->
        otp.open()
        runCurrent()
        otp.onCodeChange("123456")
        otp.rejected(3)
        assertEquals(OtpError.Wrong(3), otp.now.error)
        assertEquals("123456", otp.now.code)
        assertFalse(otp.now.canSubmit)
        otp.onCodeChange("123456")
        assertFalse(otp.now.canSubmit)
        otp.onCodeChange("12345")
        assertNull(otp.now.error)
        otp.onCodeChange("123457")
        assertTrue(otp.now.canSubmit)
    }

    @Test
    fun `het han thi xin ma moi, ma moi van bi vay thi bao qua so lan`() = case { otp ->
        otp.open()
        runCurrent()
        otp.rejected(null)
        assertEquals(OtpError.Expired, otp.now.error)
        advanceTimeBy(61_000)
        otp.sendCode()
        runCurrent()
        assertNull(otp.now.error)
        otp.rejected(null)
        assertEquals(OtpError.TooMany, otp.now.error)
        assertFalse(otp.now.inputEnabled)
    }

    @Test
    fun `hai ma deu het han that thi khong bao qua so lan`() = case { otp ->
        otp.open()
        runCurrent()
        advanceTimeBy(301_000)
        otp.rejected(null)
        otp.sendCode()
        runCurrent()
        advanceTimeBy(301_000)
        otp.rejected(null)
        assertEquals(OtpError.Expired, otp.now.error)
    }

    @Test
    fun `nhap lai cung ma da het han khong bao qua so lan`() = case { otp ->
        otp.open()
        runCurrent()
        otp.rejected(null)
        otp.rejected(null)
        assertEquals(OtpError.Expired, otp.now.error)
    }

    @Test
    fun `tam khoa thi khoa o nhap va dem nguoc, het gio thi mo va xoa ma cu`() = case { otp ->
        otp.open()
        runCurrent()
        otp.onCodeChange("123456")
        otp.locked(900)
        assertEquals(900, otp.now.lockedFor)
        assertFalse(otp.now.inputEnabled)
        assertFalse(otp.now.canSubmit)
        advanceTimeBy(100_000)
        otp.sendCode()
        runCurrent()
        assertEquals(1, sent.size)
        advanceTimeBy(800_001)
        assertEquals(0, otp.now.lockedFor)
        assertEquals("", otp.now.code)
        assertTrue(otp.now.inputEnabled)
    }

    @Test
    fun `cho ngan khi gui nghia la ma vua gui con dung duoc`() = case { otp ->
        otp.open()
        runCurrent()
        otp.close()
        sendError = limited(40)
        otp.open()
        runCurrent()
        assertTrue(otp.now.inputEnabled)
        assertNull(otp.now.error)
        assertEquals(40, otp.now.resendIn)
    }

    @Test
    fun `cho ngan khi chua tung gui duoc thi van cho nhap ma, khong ghi da gui`() = case { otp ->
        sendError = limited(40)
        otp.open()
        runCurrent()
        assertTrue(otp.now.inputEnabled)
        assertFalse(otp.now.sentHere)
        assertNull(otp.now.error)
        assertEquals(40, otp.now.resendIn)
        otp.onCodeChange("123456")
        assertTrue(otp.now.canSubmit)
        sendError = null
        advanceTimeBy(40_001)
        otp.sendCode()
        runCurrent()
        assertTrue(otp.now.sentHere)
    }

    @Test
    fun `bi gioi han roi lui ra vao lai thi van dem tiep, khong gui them`() = case { otp ->
        sendError = limited(1_441)
        otp.open()
        runCurrent()
        otp.close()
        advanceTimeBy(441_000)
        sendError = null
        otp.open()
        runCurrent()
        assertEquals(1, sent.size)
        assertEquals(OtpError.SendLimited, otp.now.error)
        assertEquals(1_000, otp.now.resendIn)
        advanceTimeBy(1_000_001)
        assertNull(otp.now.error)
        otp.sendCode()
        runCurrent()
        assertEquals(2, sent.size)
        assertTrue(otp.now.inputEnabled)
    }

    @Test
    fun `cham gioi han theo gio thi bao so phut va khong cho nhap`() = case { otp ->
        sendError = limited(1_441)
        otp.open()
        runCurrent()
        assertEquals(OtpError.SendLimited, otp.now.error)
        assertEquals(25, waitMinutes(otp.now.resendIn))
        assertFalse(otp.now.inputEnabled)
        advanceTimeBy(1_441_001)
        assertNull(otp.now.error)
        assertEquals(0, otp.now.resendIn)
    }

    @Test
    fun `mat mang khi tai email hoac gui ma thi thu lai duoc ngay`() = case { otp ->
        emailError = ApiError.Network
        otp.open()
        runCurrent()
        assertEquals(OtpError.SendFailed, otp.now.error)
        assertFalse(otp.now.sending)
        assertTrue(sent.isEmpty())

        emailError = null
        sendError = ApiError.Timeout
        otp.sendCode()
        runCurrent()
        assertEquals(OtpError.SendFailed, otp.now.error)

        sendError = null
        otp.sendCode()
        runCurrent()
        assertTrue(otp.now.inputEnabled)
    }

    @Test
    fun `roi man roi mo lai thi bat dau lai, ket qua gui cu khong ghi de`() = case { otp ->
        otp.sendCode()
        otp.close()
        runCurrent()
        assertFalse(otp.now.codeSent)
        assertFalse(otp.now.sending)
    }
}
