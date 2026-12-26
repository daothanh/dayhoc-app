package vn.dayhoc.app.teacher.payout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.billing.bankShortName

internal val VCB = BankDto("970436", "Vietcombank", "Ngân hàng TMCP Ngoại Thương Việt Nam", true)
internal val TCB = BankDto("970407", "Techcombank", "Ngân hàng TMCP Kỹ Thương Việt Nam", true)
internal val OLD = BankDto("970400", "Ngân hàng cũ", "Không nhận VietQR", false)
internal val PRIMARY = PayoutAccountDto("a1", "970436", "******6789", "NGUYEN THI LAN", isPrimary = true)
internal val SECOND = PayoutAccountDto("a2", "970407", "******1111", "NGUYEN THI LAN")
internal val THIRD = PayoutAccountDto("a3", "970407", "******2222", "NGUYEN THI LAN")

class PayoutRulesTest {
    private val filled = PayoutForm("970436", "0123456789", "NGUYEN THI LAN")
    private val untouched = PayoutForm("970436", "", "NGUYEN THI LAN")

    @Test
    fun `so tai khoan chi bo khoang trang, ky tu la phai bao loi chu khong tu bo`() {
        assertEquals("0123456789", cleanAccountNo(" 0123 456\u00A0789\n"))
        assertEquals("012-345678", cleanAccountNo("012-345678"))
        assertFalse(isAccountNoValid("012-345678"))
        assertFalse(isAccountNoValid("12345"))
        assertTrue(isAccountNoValid("123456"))
        assertTrue(isAccountNoValid("1".repeat(19)))
        assertFalse(isAccountNoValid("1".repeat(20)))
        // Chữ số của bộ chữ khác không phải 0-9.
        assertFalse(isAccountNoValid("١٢٣٤٥٦"))
    }

    @Test
    fun `ten chu tai khoan viet hoa, bo dau, gop khoang trang, toi da 50`() {
        assertEquals("NGUYEN THI DAO", cleanAccountName("  Nguyễn  thị Đào "))
        assertEquals("NGUYEN", cleanAccountName("Nguye\u0302\u0303n"))
        assertEquals(50, cleanAccountName("a".repeat(80)).length)
        assertEquals("NGUYỄN đào".length, "NGUYỄN đào".map(::plainUpper).size)
        assertEquals("NGUYEN DAO", "NGUYỄN đào".map(::plainUpper).joinToString(""))
        assertEquals('ß', plainUpper('ß'))
    }

    @Test
    fun `doi ngan hang thi xoa so cu, chon lai dung ngan hang thi giu`() {
        assertEquals("", pickBank(filled, "970407").accountNo)
        assertEquals(filled, pickBank(filled, "970436"))
        assertEquals("123456", pickBank(PayoutForm(accountNo = "123456"), "970436").accountNo)
    }

    @Test
    fun `them moi thieu gi bao nay, theo thu tu tren man`() {
        assertEquals(listOf(PayoutField.Bank, PayoutField.Number, PayoutField.Name), invalidFields(PayoutForm(accountName = " "), null))
        assertTrue(invalidFields(filled, null).isEmpty())
    }

    @Test
    fun `sua thi de trong la giu so cu, doi ngan hang thi phai nhap lai`() {
        assertTrue(invalidFields(untouched, PRIMARY).isEmpty())
        assertEquals(listOf(PayoutField.Number), invalidFields(untouched.copy(accountNo = "12"), PRIMARY))
        assertEquals(listOf(PayoutField.Number), invalidFields(pickBank(untouched, "970407"), PRIMARY))
        assertFalse(isDirty(untouched, PRIMARY))
        assertFalse(isDirty(untouched.copy(accountName = "Nguyễn Thị Lan"), PRIMARY))
        assertTrue(isDirty(untouched.copy(accountName = "LE LAN"), PRIMARY))
        assertFalse(changesTarget(untouched.copy(accountName = "LE LAN"), PRIMARY))
        assertTrue(changesTarget(untouched.copy(accountNo = "1"), PRIMARY))
        assertTrue(changesTarget(pickBank(untouched, "970407"), PRIMARY))
    }

    @Test
    fun `chi doi ten thi chi gui ten, doi so hoac ngan hang thi gui du bo da xem lai`() {
        assertEquals(UpdatePayoutRequest(accountName = "LE LAN"), editBody(untouched.copy(accountName = "Lê Lan "), PRIMARY, null))
        assertEquals(UpdatePayoutRequest("970436", "123456", "NGUYEN THI LAN", otpCode = "000000"), editBody(untouched.copy(accountNo = "123456"), PRIMARY, "000000"))
        assertEquals(
            UpdatePayoutRequest("970407", "123456", "NGUYEN THI LAN", otpCode = "000000"),
            editBody(untouched.copy(bankBin = "970407", accountNo = "123456"), PRIMARY, "000000"),
        )
    }

    @Test
    fun `so hien du, tach nhom 4, TalkBack doc tung so`() {
        assertEquals("0123 4567 89", groupAccountNo("0123456789"))
        assertEquals("0 1 2", spellDigits("012"))
        assertEquals("6789", last4("******6789"))
    }

    @Test
    fun `tim ngan hang khong dau, chi hien ngan hang nhan VietQR`() {
        val all = listOf(VCB, TCB, OLD)
        assertEquals(listOf(VCB, TCB), searchBanks(all, " "))
        assertEquals(listOf(TCB), searchBanks(all, "ky thuong"))
        assertEquals(listOf(VCB), searchBanks(all, "VIETCOM"))
        assertTrue(searchBanks(all, "không nhận").isEmpty())
        // Tra tên để hiện thì dùng cả danh mục.
        assertEquals("Ngân hàng cũ", bankShortName(all, "970400"))
        assertNull(bankShortName(all, "111111"))
        assertNull(bankShortName(null, "970436"))
    }

    @Test
    fun `tai khoan len thay la dong ke tiep, chi khi xoa tai khoan chinh`() {
        assertEquals(SECOND, successorOf(listOf(PRIMARY, SECOND, THIRD), "a1"))
        assertNull(successorOf(listOf(PRIMARY, SECOND), "a2"))
        assertNull(successorOf(listOf(PRIMARY), "a1"))
    }

    @Test
    fun `so tai khoan va ma khong lo khi in ra log`() {
        val state = PayoutUiState(form = filled, op = PayoutOp.Add("x"))
        val texts = listOf(state, CreatePayoutRequest("i", "970436", "0123456789", "A", "654321"), UpdatePayoutRequest(accountNo = "0123456789", otpCode = "654321"), DeletePayoutRequest("654321"))
        texts.forEach { assertFalse(it.toString(), "0123456789" in it.toString() || "654321" in it.toString()) }
    }
}
