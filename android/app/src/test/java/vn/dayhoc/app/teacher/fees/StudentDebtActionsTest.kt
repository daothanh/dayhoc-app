package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto

private fun rejected(code: String, vararg details: Pair<String, String>) =
    ApiError.Http(code, 409, JsonObject(details.associate { (k, v) -> k to JsonPrimitive(v) }))

/** T11e Hủy khoản thu, T11f Gửi lời nhắc: luật. iOS dùng cùng ca. */
class StudentDebtActionRulesTest {
    @Test
    fun `L20 chi nhac hoa don da phat hanh con no`() {
        assertTrue(listOf("issued", "partially_paid").all { canRemind(debtInvoice("i", it)) })
        assertFalse(listOf("pending_confirmation", "paid", "void", "draft", "something_new").any { canRemind(debtInvoice("i", it)) })
        assertFalse(canRemind(debtInvoice("i", remaining = 0)))
    }

    @Test
    fun `L18 phan thua bi rut la phan giam di, khong phai toan bo`() {
        fun inv(paid: Long) = debtInvoice("i").copy(paidAmount = paid)
        assertEquals(0L, overpaidRemoved(inv(1_000_000), 1_000_000))
        assertEquals(300_000L, overpaidRemoved(inv(1_300_000), 1_300_000))
        assertEquals(200_000L, overpaidRemoved(inv(1_300_000), 200_000))
        assertEquals(0L, overpaidRemoved(inv(500_000), 200_000))
    }

    @Test
    fun `AC16 moi ly do tu choi nhac co cau rieng`() {
        fun reason(r: String) = remindRejection(rejected("INVOICE_NOT_REMINDABLE", "reason" to r))
        assertEquals(RemindRejection.TooSoon("2026-12-08T15:30:00+07:00"), remindRejection(rejected("REMINDER_TOO_SOON", "retryAfter" to "2026-12-08T15:30:00+07:00")))
        assertEquals(RemindRejection.TooSoon(null), remindRejection(rejected("REMINDER_TOO_SOON")))
        assertEquals(RemindRejection.NoParentAccount, reason("no_parent_account"))
        assertEquals(RemindRejection.StudentLeft, reason("student_left"))
        assertEquals(RemindRejection.ClassDunningDisabled, reason("class_dunning_disabled"))
        assertEquals(RemindRejection.Settled, reason("settled"))
        assertEquals(RemindRejection.Other, reason("ly_do_moi"))
        listOf("paid" to InvoiceStatus.Paid, "void" to InvoiceStatus.Void, "pending_confirmation" to InvoiceStatus.PendingConfirmation).forEach { (wire, status) ->
            assertEquals(RemindRejection.Changed(status), remindRejection(rejected("INVOICE_NOT_REMINDABLE", "reason" to "status", "status" to wire)))
        }
        assertEquals(RemindRejection.Other, remindRejection(rejected("INVOICE_NOT_REMINDABLE", "reason" to "status", "status" to "la")))
    }

    @Test
    fun `loi khac khong phai tu choi nhac`() {
        listOf(ApiError.Network, ApiError.Http("NOT_FOUND", 404), ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)).forEach { assertNull(remindRejection(it)) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentDebtActionsViewModelTest {
    private val api = FakeReceivablesApi().apply { debt = debt(invoices = listOf(debtInvoice("i1", "partially_paid", remaining = 800_000))).copy(payments = listOf(debtPayment("p1"))) }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.loaded() = StudentDebtViewModel(api, "s1").also {
        it.refresh()
        advanceUntilIdle()
    }

    private fun StudentDebtViewModel.payment(id: String = "p1") = state.value.debt!!.payments.first { it.id == id }
    private fun StudentDebtViewModel.askVoid(reason: String) {
        askVoid(payment())
        setVoidReason(reason)
    }
    private fun StudentDebtViewModel.askRemind() = askRemind(state.value.debt!!.invoices.first())

    @Test
    fun `AC14 thieu hoac qua dai ly do thi khong gui`() = runTest {
        val vm = loaded()
        vm.askVoid("  ")
        vm.confirmVoid()
        assertEquals(FieldProblem.Required, vm.state.value.voidProblem)
        vm.setVoidReason("a".repeat(301))
        assertNull(vm.state.value.voidProblem)
        vm.confirmVoid()
        assertEquals(FieldProblem.TooLong, vm.state.value.voidProblem)
        advanceUntilIdle()
        assertTrue(api.voidCalls.isEmpty())
    }

    @Test
    fun `AC14 AC11 huy thanh cong thi dong hop, bao so tien, tai lai, bam hai lan chi gui mot`() = runTest {
        val vm = loaded()
        vm.askVoid(" Ghi nhầm ")
        vm.confirmVoid()
        vm.confirmVoid()
        vm.dismissVoid()
        assertNotNull(vm.state.value.voiding)
        advanceUntilIdle()
        assertEquals(listOf("p1" to "Ghi nhầm"), api.voidCalls.map { it.first to it.third })
        assertNull(vm.state.value.voiding)
        assertFalse(vm.state.value.sending)
        assertEquals(DebtNotice.PaymentVoided(200_000), vm.state.value.notice)
        assertEquals("Ghi nhầm", vm.payment().voidReason)
        assertEquals(2, api.debtCalls.size)
        vm.noticeShown()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `may khac da huy truoc thi server tra 200, man hien ly do ban dau`() = runTest {
        val vm = loaded()
        vm.askVoid("Lý do của tôi")
        api.debt = api.debt.copy(payments = listOf(debtPayment("p1").copy(voidedAt = "2026-12-06T09:00:00+07:00", voidReason = "Lý do máy kia")))
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(DebtNotice.PaymentVoided(200_000), vm.state.value.notice)
        assertEquals("Lý do máy kia", vm.payment().voidReason)
    }

    @Test
    fun `da huy ma mat phan hoi thi tai lai thay da huy, dong hop va bao dung`() = runTest {
        val vm = loaded()
        api.loseReply = true
        vm.askVoid("Ghi nhầm")
        vm.confirmVoid()
        advanceUntilIdle()
        assertNull(vm.state.value.voiding)
        assertNull(vm.state.value.writeError)
        assertEquals(DebtNotice.PaymentVoided(200_000), vm.state.value.notice)
    }

    @Test
    fun `mat mang thi giu hop, ly do, khoa va tai lai`() = runTest {
        val vm = loaded()
        api.writeErrors += listOf(ApiError.Network, ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409), ApiError.Http("RATE_LIMITED", 429), ApiError.Http("", 502))
        vm.askVoid("Ghi nhầm")
        listOf(InvoiceWriteError.Network, InvoiceWriteError.InProgress, InvoiceWriteError.RateLimited, InvoiceWriteError.Network).forEach {
            vm.confirmVoid()
            assertNull(vm.state.value.writeError)
            advanceUntilIdle()
            assertEquals(it, vm.state.value.writeError)
            assertEquals("Ghi nhầm", vm.state.value.voidReason)
            assertNull(vm.state.value.notice)
        }
        assertEquals(3, api.debtCalls.size)
        // Đóng rồi mở lại cùng lý do: vẫn là lần gửi cũ.
        vm.dismissVoid()
        vm.askVoid("Ghi nhầm")
        assertNull(vm.state.value.writeError)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(5, api.voidCalls.size)
        assertEquals(1, api.voidCalls.map { it.second }.toSet().size)
        assertNull(vm.state.value.voiding)
    }

    @Test
    fun `huy 404, 422 va loi khac`() = runTest {
        val vm = loaded()
        api.writeErrors += ApiError.Http("VALIDATION_FAILED", 422)
        vm.askVoid("Ghi nhầm")
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(FieldProblem.Invalid, vm.state.value.voidProblem)
        assertNotNull(vm.state.value.voiding)
        api.writeErrors += ApiError.Http("FORBIDDEN", 403)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.Generic, vm.state.value.writeError)
        api.writeErrors += ApiError.Http("NOT_FOUND", 404)
        vm.confirmVoid()
        advanceUntilIdle()
        assertNull(vm.state.value.voiding)
        assertEquals(DebtNotice.PaymentGone, vm.state.value.notice)
        assertEquals(2, api.debtCalls.size)
    }

    @Test
    fun `huy xong ma tai lai loi thi van bao da huy va bao chua lam moi duoc`() = runTest {
        val vm = loaded()
        vm.askVoid("Ghi nhầm")
        api.fail = ApiError.Network
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(DebtNotice.PaymentVoided(200_000), vm.state.value.notice)
        assertTrue(vm.state.value.refreshError)
    }

    @Test
    fun `khoan thu cua hoa don ngoai 24 thi tai hoa don, ket qua muon khong de hop khac`() = runTest {
        api.debt = api.debt.copy(payments = listOf(debtPayment("p1", 1_300_000, "old"), debtPayment("p2")))
        api.invoices["old"] = detailInvoice().copy(id = "old", totalAmount = 1_000_000, paidAmount = 1_300_000)
        val vm = loaded()
        vm.askVoid(vm.payment("p1"))
        assertNull(vm.state.value.voidInvoice)
        advanceUntilIdle()
        assertEquals(300_000L, overpaidRemoved(vm.state.value.voidInvoice!!, 1_300_000))
        vm.dismissVoid()
        vm.askVoid(vm.payment("p1"))
        vm.dismissVoid()
        vm.askVoid(vm.payment("p2"))
        advanceUntilIdle()
        assertEquals("i1", vm.state.value.voidInvoice?.id)
    }

    @Test
    fun `khong tai duoc hoa don cu thi van huy duoc`() = runTest {
        api.debt = api.debt.copy(payments = listOf(debtPayment("p1", invoice = "old")))
        val vm = loaded()
        vm.askVoid("Ghi nhầm")
        advanceUntilIdle()
        assertNull(vm.state.value.voidInvoice)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(DebtNotice.PaymentVoided(200_000), vm.state.value.notice)
    }

    @Test
    fun `khoan da huy, hoa don khong nhac duoc thi khong mo hop`() = runTest {
        api.debt = api.debt.copy(payments = listOf(debtPayment("p1").copy(voidedAt = "2026-12-06T09:00:00+07:00")), invoices = listOf(debtInvoice("i1", "pending_confirmation")))
        val vm = loaded()
        vm.askVoid(vm.payment())
        assertNull(vm.state.value.voiding)
        vm.askRemind()
        assertNull(vm.state.value.reminding)
    }

    @Test
    fun `AC15 AC26 nhac thanh cong khi nhac tu dong tat, bam hai lan chi gui mot`() = runTest {
        api.debt = api.debt.copy(tenantDunningEnabled = false)
        val vm = loaded()
        vm.askRemind()
        vm.confirmRemind()
        vm.confirmRemind()
        vm.dismissRemind()
        assertNotNull(vm.state.value.reminding)
        advanceUntilIdle()
        assertEquals(1, api.remindCalls.size)
        assertNull(vm.state.value.reminding)
        assertEquals(DebtNotice.ReminderSent, vm.state.value.notice)
        assertEquals("manual", sentReminders(vm.state.value.debt!!).first().kind)
    }

    @Test
    fun `nhac mat phan hoi, tai lai cung loi thi giu hop va khoa, thu lai khong gui hai lan`() = runTest {
        val vm = loaded()
        api.loseReply = true
        api.fail = ApiError.Network
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertNotNull(vm.state.value.reminding)
        api.fail = null
        vm.confirmRemind()
        advanceUntilIdle()
        assertEquals(1, api.remindCalls.toSet().size)
        assertEquals(1, vm.state.value.debt!!.reminders.size)
        assertEquals(DebtNotice.ReminderSent, vm.state.value.notice)
    }

    @Test
    fun `nhac mat phan hoi ma tai lai thay loi nhac moi thi dong hop, lan nhac sau la khoa moi`() = runTest {
        // Lời nhắc tay từ hôm trước không được nhầm là lần vừa gửi.
        api.debt = api.debt.copy(reminders = listOf(ReceivableReminderDto("i1", "TH-i1", 0, "2026-12-05T09:00:00+07:00", "sent", "2026-12-05T09:00:00+07:00", "manual")))
        val vm = loaded()
        api.writeErrors += ApiError.Network
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertNotNull(vm.state.value.reminding)
        api.loseReply = true
        vm.confirmRemind()
        advanceUntilIdle()
        assertNull(vm.state.value.reminding)
        assertNull(vm.state.value.writeError)
        assertEquals(DebtNotice.ReminderSent, vm.state.value.notice)
        // Hôm sau nhắc tiếp mà màn vẫn mở.
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertEquals(api.remindCalls[0], api.remindCalls[1])
        assertEquals(3, api.remindCalls.size)
        assertEquals(2, api.remindCalls.toSet().size)
    }

    @Test
    fun `da huy ma mat phan hoi va GET cung loi, dong hop thi tai lai va thay da huy`() = runTest {
        val vm = loaded()
        api.loseReply = true
        api.fail = ApiError.Network
        vm.askVoid("Ghi nhầm")
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertNull(vm.payment().voidedAt)
        api.fail = null
        vm.dismissVoid()
        assertNull(vm.state.value.voiding)
        assertNull(vm.state.value.writeError)
        advanceUntilIdle()
        assertEquals("Ghi nhầm", vm.payment().voidReason)
    }

    @Test
    fun `server dang xu ly thi dong hop cung tai lai, chua gui thi khong`() = runTest {
        val vm = loaded()
        api.writeErrors += listOf(ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409), ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409))
        vm.askVoid("Ghi nhầm")
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(1, api.debtCalls.size)
        vm.dismissVoid()
        advanceUntilIdle()
        assertEquals(2, api.debtCalls.size)
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        vm.dismissRemind()
        advanceUntilIdle()
        assertEquals(3, api.debtCalls.size)
        vm.askVoid("Ghi nhầm")
        vm.dismissVoid()
        vm.askRemind()
        vm.dismissRemind()
        advanceUntilIdle()
        assertEquals(3, api.debtCalls.size)
    }

    @Test
    fun `AC16 bi tu choi thi doi sang hop ly do va tai lai, gui lai sau la khoa moi`() = runTest {
        val vm = loaded()
        api.writeErrors += rejected("INVOICE_NOT_REMINDABLE", "reason" to "no_parent_account")
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertNull(vm.state.value.reminding)
        assertEquals(RemindRejection.NoParentAccount, vm.state.value.rejection)
        assertEquals(2, api.debtCalls.size)
        vm.dismissRejection()
        assertNull(vm.state.value.rejection)
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertEquals(2, api.remindCalls.map { it.second }.toSet().size)
    }

    @Test
    fun `nhac 404 thi dong, tai lai, loi khac thi giu hop`() = runTest {
        val vm = loaded()
        api.writeErrors += listOf(ApiError.Http("FORBIDDEN", 403), ApiError.Http("NOT_FOUND", 404))
        vm.askRemind()
        vm.confirmRemind()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.Generic, vm.state.value.writeError)
        assertNotNull(vm.state.value.reminding)
        vm.confirmRemind()
        advanceUntilIdle()
        assertNull(vm.state.value.reminding)
        assertEquals(DebtNotice.InvoiceGone, vm.state.value.notice)
        assertEquals(2, api.debtCalls.size)
    }

    @Test
    fun `GET bay tu truoc lan huy ve muon khong de so moi`() = runTest {
        val vm = loaded()
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.refresh()
        advanceUntilIdle()
        api.gate = null
        vm.askVoid("Ghi nhầm")
        vm.confirmVoid()
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals("Ghi nhầm", vm.payment().voidReason)
    }
}
