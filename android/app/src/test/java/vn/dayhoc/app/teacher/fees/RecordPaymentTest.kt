package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto

private val DAY = LocalDate.of(2026, 12, 7)

private fun refused(code: String, status: Int = 409, vararg details: Pair<String, Any>) = ApiError.Http(
    code, status, JsonObject(details.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }),
)

private fun invalid(vararg fields: String) =
    ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(fields.associateWith { JsonArray(listOf(JsonPrimitive("sai"))) }))

private val IN_PROGRESS = ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)

/** T11a và dấu "chưa rõ kết quả": luật. iOS dùng cùng ca. */
class RecordPaymentRulesTest {
    private val inv = debtInvoice("i1", remaining = 1_200_000, total = 1_200_000)
    private val alone = debt(net = 1_200_000, invoices = listOf(inv))
    private fun part(typed: String, i: ReceivableInvoiceDto = inv) = RecordForm(i, DAY, full = false, typed = typed)

    @Test
    fun `L11 L12 chi hoa don da phat hanh con no moi ghi thu duoc`() {
        assertTrue(listOf("issued", "partially_paid").all { canRecord(debtInvoice("i", it)) })
        assertFalse(listOf("pending_confirmation", "paid", "void", "draft", "la").any { canRecord(debtInvoice("i", it)) })
        assertFalse(canRecord(debtInvoice("i", remaining = 0)))
    }

    @Test
    fun `L13 L14 cau duoi o so tien`() {
        assertEquals(AmountNote.Full, amountNote(RecordForm(inv, DAY), alone))
        assertEquals(1_200_000L, RecordForm(inv, DAY).amount)
        assertNull(amountNote(part(""), alone))
        assertEquals(AmountNote.Required, amountNote(part("").copy(missing = true), alone))
        assertEquals(AmountNote.Short(700_000), amountNote(part("500000"), alone))
        assertEquals(AmountNote.Exact, amountNote(part("1200000"), alone))
        assertEquals(AmountNote.Over(300_000), amountNote(part("1500000"), alone))
        assertEquals(AmountNote.TooLarge, amountNote(part("100000000001"), alone))
        assertEquals(AmountNote.Over(PAYMENT_AMOUNT_MAX - 1_200_000), amountNote(part("100000000000"), alone))
        assertEquals(AmountNote.Invalid, amountNote(part("500000").copy(rejected = setOf(RecordField.Amount)), alone))
    }

    @Test
    fun `L14a L14b cam thu thua, uu tien da chuyen no, dung ca khi hoa don kia ngoai 24`() {
        val other = alone.copy(invoiceOutstandingAmount = 1_200_001)
        assertEquals(AmountNote.OtherOpen, amountNote(part("1200001"), other))
        assertEquals(AmountNote.Exact, amountNote(part("1200000"), other))
        assertEquals(AmountNote.CarriedMax(1_200_000), amountNote(part("1200001", inv.copy(carriedAmount = 1)), other))
        assertTrue(AmountNote.OtherOpen.blocks && AmountNote.CarriedMax(1).blocks && AmountNote.TooLarge.blocks && AmountNote.Required.blocks)
        assertFalse(AmountNote.Over(1).blocks || AmountNote.Short(1).blocks)
    }

    @Test
    fun `banner toi da mot, so no vua doi gop voi phan thua`() {
        assertNull(recordBanner(part("500000"), alone))
        assertEquals(RecordBanner.Over(300_000), recordBanner(part("1500000"), alone))
        val less = inv.copy(remainingAmount = 700_000)
        val now = debt(net = 700_000, invoices = listOf(less))
        assertEquals(RecordBanner.Changed(1_200_000, 700_000, null), recordBanner(rebase(part("500000"), less), now))
        assertEquals(RecordBanner.Changed(1_200_000, 700_000, 300_000), recordBanner(rebase(part("1000000"), less), now))
        assertEquals(700_000L, rebase(RecordForm(inv, DAY), less).amount)
        assertEquals("1000000", rebase(part("1000000"), less).typed)
        // Tải lại do bị từ chối mà số không đổi: vẫn nói là chưa ghi.
        assertEquals(RecordBanner.Changed(null, 1_200_000, null), recordBanner(rebase(part("5").copy(reload = Reload.Loading), inv), alone))
        assertEquals(RecordBanner.ReloadFailed, recordBanner(part("5").copy(reload = Reload.Failed), alone))
        assertEquals(RecordBanner.ClaimPending, recordBanner(part("1500000").copy(claimPending = true, reload = Reload.Failed), alone))
        assertNull(recordBanner(rebase(part("5"), inv), alone))
    }

    @Test
    fun `L15 ngay thu som nhat theo mui gio tenant`() {
        assertEquals(LocalDate.of(2026, 12, 1), firstPayDay(inv.copy(issuedAt = "2026-11-30T18:00:00Z"), VN))
        assertNull(firstPayDay(inv, VN))
        assertNull(firstPayDay(inv.copy(issuedAt = "hỏng"), VN))
    }

    @Test
    fun `body gui di co so dang thay va ngay cu the, bo ghi chu trong`() {
        assertEquals(
            """{"amount":500000,"method":"bank_transfer","paidOn":"2026-12-07","expectedRemainingAmount":1200000}""",
            encodeBody(recordRequest(part("500000").copy(note = "  "))),
        )
        val raw = """{"amount":1,"method":"cash","paidOn":"2026-12-07","note":"a","expectedRemainingAmount":2,"moi":true}"""
        assertEquals(raw, wireBody(PaymentAttempt("i1", "s1", null, "k", raw, 0)).toString())
    }

    @Test
    fun `L16b chi 4xx co ma moi la dut khoat`() {
        val unknown = listOf(ApiError.Network, ApiError.Timeout, ApiError.InvalidResponse, ApiError.Http("INTERNAL", 500), ApiError.Http("", 503), ApiError.Http("", 403), ApiError.Http("", 409), IN_PROGRESS)
        unknown.forEach { assertNull("$it", recordRejection(it)) }
        assertEquals(RecordRejection.Stale, recordRejection(refused("CONFLICT_STALE", 409, "reason" to "remaining_changed")))
        assertEquals(RecordRejection.Stale, recordRejection(refused("CONFLICT_STALE")))
        assertEquals(RecordRejection.Blocked(RecordBlock.ClaimPending), recordRejection(refused("CONFLICT_STALE", 409, "reason" to "claim_pending")))
        listOf("paid" to RecordBlock.Paid, "void" to RecordBlock.Void, "partially_paid" to RecordBlock.Carried, "issued" to RecordBlock.Carried, "la" to null).forEach { (status, why) ->
            assertEquals(RecordRejection.Blocked(why), recordRejection(refused("INVOICE_NOT_PAYABLE", 409, "status" to status)))
        }
        assertEquals(RecordRejection.Gone, recordRejection(refused("NOT_FOUND", 404)))
        assertEquals(RecordRejection.Fields(setOf(RecordField.PaidOn)), recordRejection(invalid("paidOn", "la")))
        assertEquals(RecordRejection.Failed(RecordError.Generic), recordRejection(invalid("expectedRemainingAmount")))
        assertEquals(RecordRejection.Failed(RecordError.RateLimited), recordRejection(refused("RATE_LIMITED", 429)))
        assertEquals(RecordRejection.Failed(RecordError.Generic), recordRejection(refused("IDEMPOTENCY_KEY_REUSED", 422)))
    }

    @Test
    fun `gui lai bi tu choi co ly do rieng`() {
        val body = recordRequest(part("500000"))
        assertNull(resendProblem(ApiError.Network, body))
        assertEquals(ResendProblem.InProgress, resendProblem(IN_PROGRESS, body))
        assertEquals(ResendProblem.RateLimited, resendProblem(refused("RATE_LIMITED", 429), body))
        assertEquals(ResendProblem.RemainingChanged(1_200_000, 3_000_000_000), resendProblem(refused("CONFLICT_STALE", 409, "reason" to "remaining_changed", "remainingAmount" to 3_000_000_000), body))
        assertEquals(ResendProblem.RemainingChanged(1_200_000, null), resendProblem(refused("CONFLICT_STALE"), body))
        assertEquals(ResendProblem.Blocked(RecordBlock.Void), resendProblem(refused("INVOICE_NOT_PAYABLE", 409, "status" to "void"), body))
        assertEquals(ResendProblem.Gone, resendProblem(refused("NOT_FOUND", 404), body))
        assertEquals(ResendProblem.Other, resendProblem(refused("IDEMPOTENCY_KEY_REUSED", 422), body))
        assertFalse(ResendProblem.InProgress.refused || ResendProblem.RateLimited.refused)
        assertTrue(ResendProblem.Other.refused)
    }

    @Test
    fun `47 gio tinh tu lan gui dau, dong ho lui thi khong cho gui`() {
        assertTrue(canResend(1_000, 1_000))
        assertTrue(canResend(0, RESEND_WINDOW_MS - 1))
        assertFalse(canResend(0, RESEND_WINDOW_MS))
        assertFalse(canResend(1_000, 999))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RecordPaymentViewModelTest {
    private val api = FakeReceivablesApi().apply { debt = debt(net = 1_200_000, invoices = listOf(debtInvoice("i1", remaining = 1_200_000, total = 1_200_000))) }
    private val store = MemoryAttempts()
    private val clock = TestClock()
    private var owner: OutboxOwner? = OWNER

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Gọi lần nữa = mở lại app: ViewModel mới, CSDL và server cũ. */
    private fun TestScope.loaded() = debtViewModel(api, store, clock) { owner }.also {
        it.refresh()
        advanceUntilIdle()
    }

    private val StudentDebtViewModel.s get() = state.value
    private fun StudentDebtViewModel.open() = askRecord(s.debt!!.invoices.first())
    private fun StudentDebtViewModel.part(amount: String) {
        open()
        setFull(false)
        setAmount(amount)
    }

    private fun recorded() = api.debt.payments.map { it.amount }
    private val keys get() = api.recordCalls.map { it.second }.toSet()

    /** Gửi 500.000 đ rồi mất phản hồi, server [saved] hay chưa. */
    private fun TestScope.lost(saved: Boolean): StudentDebtViewModel {
        val vm = loaded()
        if (saved) api.loseReply = true else api.writeErrors += ApiError.Timeout
        vm.part("500000")
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(1, store.rows.size)
        return vm
    }

    @Test
    fun `AC7 ghi du thi dong sheet, bao so tien, tai lai, khong con dau`() = runTest {
        val vm = loaded()
        vm.open()
        assertEquals(DAY, vm.s.record!!.paidOn)
        vm.submitRecord()
        advanceUntilIdle()
        assertNull(vm.s.record)
        assertEquals(DebtNotice.PaymentRecorded(1_200_000), vm.s.notice)
        assertEquals("paid", vm.s.debt!!.invoices.first().status)
        assertEquals(0L, vm.s.debt!!.outstandingAmount)
        assertTrue(store.rows.isEmpty() && vm.s.attempts.isEmpty())
    }

    @Test
    fun `AC8 ghi mot phan bang tien mat, co ghi chu`() = runTest {
        val vm = loaded()
        vm.part("0500.000")
        vm.setMethod(PayMethod.Cash)
        vm.setNote(" Mẹ trả ")
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals("""{"amount":500000,"method":"cash","paidOn":"2026-12-07","note":"Mẹ trả","expectedRemainingAmount":1200000}""", api.recordCalls.single().third.toString())
        assertEquals(700_000L, vm.s.debt!!.invoices.first().remainingAmount)
    }

    @Test
    fun `AC10 o trong thi bao loi, khong luu dau, khong gui`() = runTest {
        val vm = loaded()
        vm.part("0")
        vm.submitRecord()
        assertTrue(vm.s.record!!.missing)
        vm.setAmount("5")
        assertFalse(vm.s.record!!.missing)
        vm.setNote("a".repeat(301))
        vm.submitRecord()
        advanceUntilIdle()
        assertTrue(api.recordCalls.isEmpty() && store.rows.isEmpty())
    }

    @Test
    fun `AC10 ngay ngoai khoang thi khong nhan`() = runTest {
        api.debt = api.debt.copy(invoices = api.debt.invoices.map { it.copy(issuedAt = "2026-12-01T09:00:00+07:00") })
        val vm = loaded()
        vm.open()
        listOf(DAY.plusDays(1), LocalDate.of(2026, 11, 30)).forEach {
            vm.setPaidOn(it)
            assertEquals(DAY, vm.s.record!!.paidOn)
        }
        vm.setPaidOn(LocalDate.of(2026, 12, 1))
        assertEquals(LocalDate.of(2026, 12, 1), vm.s.record!!.paidOn)
    }

    @Test
    fun `AC23 AC25 cam thu thua thi khong gui`() = runTest {
        api.debt = api.debt.copy(invoiceOutstandingAmount = 1_500_000)
        val vm = loaded()
        vm.part("1300000")
        vm.submitRecord()
        advanceUntilIdle()
        assertTrue(api.recordCalls.isEmpty())
        assertNotNull(vm.s.record)
    }

    @Test
    fun `AC11 bam hai lan chi gui mot, dang gui thi khong sua, khong dong duoc`() = runTest {
        val vm = loaded()
        vm.part("500000")
        vm.submitRecord()
        vm.submitRecord()
        vm.setAmount("9")
        vm.dismissRecord()
        assertEquals("500000", vm.s.record!!.typed)
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        assertEquals(listOf(500_000L), recorded())
    }

    @Test
    fun `dau co tren may truoc khi gui, dung chu`() = runTest {
        val vm = loaded()
        api.writeGate = CompletableDeferred()
        vm.part("500000")
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(OWNER, store.rows.single().first)
        assertEquals(api.recordCalls.single().second, store.rows.single().second.idempotencyKey)
        assertEquals(api.recordCalls.single().third.toString(), store.rows.single().second.bodyJson)
        assertTrue(vm.s.record!!.sending)
    }

    @Test
    fun `khong ghi duoc dau, hoac chua biet chu, thi khong gui`() = runTest {
        val vm = loaded()
        store.addError = IOException("đầy")
        vm.part("500000")
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(RecordError.NotSaved, vm.s.record!!.error)
        assertEquals("500000", vm.s.record!!.typed)
        store.addError = null
        owner = null
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(RecordError.NotSaved, vm.s.record!!.error)
        assertTrue(api.recordCalls.isEmpty())
    }

    @Test
    fun `khong doc duoc dau thi khong cho ghi, khong cho nhac, thu lai duoc`() = runTest {
        store.readError = IOException("Keystore")
        val vm = loaded()
        assertTrue(vm.s.attemptsUnread)
        assertNotNull(vm.s.debt)
        vm.open()
        vm.askRemind(vm.s.debt!!.invoices.first())
        assertNull(vm.s.record)
        assertNull(vm.s.reminding)
        store.readError = null
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.attemptsUnread)
        vm.open()
        assertNotNull(vm.s.record)
    }

    @Test
    fun `AC31 mat phan hoi ma da ghi, gui lai ngay tai sheet thi chi co mot khoan`() = runTest {
        val vm = lost(saved = true)
        assertFalse(vm.s.record!!.sending)
        assertNotNull(vm.s.attemptFor("i1"))
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        vm.resend("i1")
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(2, api.recordCalls.size)
        assertEquals(1, keys.size)
        assertEquals(api.recordCalls[0].third, api.recordCalls[1].third)
        assertEquals(listOf(500_000L), recorded())
        assertNull(vm.s.record)
        assertEquals(DebtNotice.PaymentRecorded(500_000), vm.s.notice)
        assertTrue(store.rows.isEmpty() && vm.s.attempts.isEmpty())
    }

    @Test
    fun `AC31 app bi tat giua luc gui, mo lai thi khong nhan khoan moi, gui lai dung khoa cu`() = runTest {
        val first = loaded()
        api.writeGate = CompletableDeferred()
        first.part("500000")
        first.submitRecord()
        advanceUntilIdle()
        // Tiến trình chết trong lúc server vẫn ghi.
        first.viewModelScope.cancel()
        advanceUntilIdle()
        api.writeGate = null
        api.land(0)
        val vm = loaded()
        vm.open()
        assertNull(vm.s.record)
        vm.askRemind(vm.s.debt!!.invoices.first())
        assertNull(vm.s.reminding)
        assertTrue(vm.s.attemptFor("i1")!!.resendable)
        assertEquals(500_000L, vm.s.attemptFor("i1")!!.body.amount)
        assertTrue(vm.s.canReconcile)
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(1, keys.size)
        assertEquals(api.recordCalls[0].third.toString(), api.recordCalls[1].third.toString())
        assertEquals(listOf(500_000L), recorded())
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `AC32 server chua ghi, mo lai app gui lai thi co dung mot khoan`() = runTest {
        lost(saved = false)
        val vm = loaded()
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(listOf(500_000L), recorded())
        assertEquals(1, keys.size)
        assertEquals(DebtNotice.PaymentRecorded(500_000), vm.s.notice)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `AC32 doi chieu roi bo lan ghi thi nhap moi duoc bang khoa moi`() = runTest {
        lost(saved = false)
        val vm = loaded()
        vm.askDiscard("i1")
        assertEquals(1, store.rows.size)
        vm.dismissDiscard()
        vm.confirmDiscard()
        advanceUntilIdle()
        assertEquals(1, store.rows.size)
        vm.askDiscard("i1")
        vm.confirmDiscard()
        advanceUntilIdle()
        assertEquals(DebtNotice.AttemptDiscarded(500_000), vm.s.notice)
        assertTrue(store.rows.isEmpty())
        assertEquals(1, api.recordCalls.size)
        vm.part("500000")
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(2, keys.size)
        assertEquals(listOf(500_000L), recorded())
    }

    @Test
    fun `da thay khoan nay thi chi xoa dau, khong gui gi`() = runTest {
        lost(saved = true)
        val vm = loaded()
        vm.markSeen("i1")
        advanceUntilIdle()
        assertEquals(DebtNotice.AttemptSeen(500_000), vm.s.notice)
        assertTrue(store.rows.isEmpty() && vm.s.attempts.isEmpty())
        assertEquals(1, api.recordCalls.size)
    }

    @Test
    fun `chi doi chieu duoc khi khoan thu da tai moi`() = runTest {
        val vm = lost(saved = false)
        assertFalse(vm.s.canReconcile)
        api.fail = ApiError.Network
        vm.dismissRecord()
        assertTrue(vm.s.loading)
        assertFalse(vm.s.canReconcile)
        advanceUntilIdle()
        assertFalse(vm.s.loading)
        vm.markSeen("i1")
        vm.askDiscard("i1")
        advanceUntilIdle()
        assertNull(vm.s.discarding)
        assertEquals(1, store.rows.size)
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.canReconcile)
    }

    @Test
    fun `luot tai bat dau truoc khi mat phan hoi khong duoc dung de doi chieu`() = runTest {
        val vm = loaded()
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.part("500000")
        vm.refresh()
        advanceUntilIdle()
        api.gate = null
        api.loseReply = true
        vm.submitRecord()
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.s.canReconcile)
        assertFalse(vm.s.loading)
    }

    @Test
    fun `xoa dau hong thi dau con va bao, khong noi la da xong`() = runTest {
        lost(saved = true)
        val vm = loaded()
        store.removeError = IOException("đầy")
        vm.markSeen("i1")
        advanceUntilIdle()
        assertEquals(DebtNotice.StoreFailed, vm.s.notice)
        assertNotNull(vm.s.attemptFor("i1"))
    }

    @Test
    fun `AC33 qua 47 gio thi khong gui, van doi chieu duoc`() = runTest {
        val vm = lost(saved = false)
        clock.advance(Duration.ofHours(47))
        // Màn mở từ trước nên còn hiện nút: bấm mới biết đã quá giờ.
        assertTrue(vm.s.attemptFor("i1")!!.resendable)
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        assertFalse(vm.s.attemptFor("i1")!!.resendable)
        assertNull(vm.s.resending)
        vm.dismissRecord()
        advanceUntilIdle()
        vm.askDiscard("i1")
        vm.confirmDiscard()
        advanceUntilIdle()
        vm.open()
        assertNotNull(vm.s.record)
    }

    @Test
    fun `AC34 gui lai bi tu choi thi giu dau, dong sheet, co ly do, van gui lai duoc`() = runTest {
        val vm = lost(saved = false)
        api.pay("i1", "may-khac", 500_000)
        vm.resend("i1")
        advanceUntilIdle()
        assertNull(vm.s.record)
        assertEquals(ResendProblem.RemainingChanged(1_200_000, 700_000), vm.s.attemptFor("i1")!!.problem)
        assertEquals(1, store.rows.size)
        assertTrue(vm.s.canReconcile)
        vm.open()
        assertNull(vm.s.record)
        // Mở lại màn thì quên lý do.
        assertNull(loaded().s.attemptFor("i1")!!.problem)
    }

    @Test
    fun `gui lai gap 429, dang xu ly, mat mang thi o lai sheet`() = runTest {
        val vm = lost(saved = false)
        listOf(refused("RATE_LIMITED", 429) to ResendProblem.RateLimited, IN_PROGRESS to ResendProblem.InProgress, ApiError.Network to null).forEach { (e, problem) ->
            api.writeErrors += e
            vm.resend("i1")
            advanceUntilIdle()
            assertNotNull(vm.s.record)
            assertEquals(problem, vm.s.attemptFor("i1")!!.problem)
        }
        assertEquals(1, keys.size)
        vm.dismissRecord()
        advanceUntilIdle()
        api.writeErrors += ApiError.Network
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(DebtNotice.ResendOffline, vm.s.notice)
    }

    @Test
    fun `gui lai moi biet lan truoc da vao nhung da bi huy`() = runTest {
        val vm = lost(saved = true)
        api.debt = api.debt.copy(payments = api.debt.payments.map { it.copy(voidedAt = "2026-12-07T09:05:00+07:00") })
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(DebtNotice.RecordedThenVoided, vm.s.notice)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `gui lai thanh cong ma tai lai loi thi van bao da ghi`() = runTest {
        val vm = lost(saved = true)
        api.fail = ApiError.Network
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(DebtNotice.PaymentRecorded(500_000), vm.s.notice)
        assertTrue(vm.s.refreshError)
    }

    @Test
    fun `AC12 so no vua doi thi khong ghi, xoa dau, theo so moi roi ghi lai duoc`() = runTest {
        val vm = loaded()
        vm.open()
        api.pay("i1", "may-khac", 500_000)
        vm.submitRecord()
        advanceUntilIdle()
        val form = vm.s.record!!
        assertEquals(700_000L, form.amount)
        assertEquals(RecordBanner.Changed(1_200_000, 700_000, null), recordBanner(form, vm.s.debt!!))
        assertTrue(store.rows.isEmpty())
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(listOf(700_000L, 500_000L), recorded())
        assertEquals(2, keys.size)
    }

    @Test
    fun `so no vua doi ma chua tai duoc so moi thi nut thanh Tai lai, khong gui`() = runTest {
        val vm = loaded()
        vm.part("300000")
        api.pay("i1", "may-khac", 500_000)
        api.fail = ApiError.Network
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(Reload.Failed, vm.s.record!!.reload)
        assertFalse(vm.s.refreshError)
        api.fail = null
        vm.submitRecord()
        assertEquals(Reload.Loading, vm.s.record!!.reload)
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        assertEquals("300000", vm.s.record!!.typed)
        assertEquals(700_000L, vm.s.record!!.invoice.remainingAmount)
    }

    @Test
    fun `so no vua doi, tai lai thay da thu du thi dong va noi ly do`() = runTest {
        val vm = loaded()
        vm.open()
        api.pay("i1", "may-khac", 1_200_000)
        vm.submitRecord()
        advanceUntilIdle()
        assertNull(vm.s.record)
        assertEquals(DebtNotice.NotRecorded(RecordBlock.Paid), vm.s.notice)
    }

    @Test
    fun `lan gui dau bi tu choi thi xoa dau va bao dung cho`() = runTest {
        val vm = loaded()
        listOf(
            refused("CONFLICT_STALE", 409, "reason" to "claim_pending") to DebtNotice.NotRecorded(RecordBlock.ClaimPending),
            refused("INVOICE_NOT_PAYABLE", 409, "status" to "void") to DebtNotice.NotRecorded(RecordBlock.Void),
            refused("NOT_FOUND", 404) to DebtNotice.InvoiceGone,
        ).forEach { (e, notice) ->
            api.writeErrors += e
            vm.open()
            vm.submitRecord()
            advanceUntilIdle()
            assertNull(vm.s.record)
            assertEquals(notice, vm.s.notice)
            assertTrue(store.rows.isEmpty())
        }
        vm.open()
        api.writeErrors += listOf(refused("RATE_LIMITED", 429), invalid("paidOn"), refused("FORBIDDEN", 403))
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(RecordError.RateLimited, vm.s.record!!.error)
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(setOf(RecordField.PaidOn), vm.s.record!!.rejected)
        vm.setPaidOn(DAY.minusDays(1))
        vm.submitRecord()
        advanceUntilIdle()
        assertEquals(RecordError.Generic, vm.s.record!!.error)
        assertTrue(store.rows.isEmpty())
        assertEquals(6, keys.size)
    }

    @Test
    fun `AC34 doi tai khoan hoac tenant thi khong thay dau, khong gui duoc, quay lai thi con`() = runTest {
        val old = lost(saved = false)
        owner = OutboxOwner("u2", "t1")
        old.resend("i1")
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        assertTrue(old.s.attempts.isEmpty())
        assertTrue(loaded().s.attempts.isEmpty())
        owner = OutboxOwner("u1", "t2")
        assertTrue(loaded().s.attempts.isEmpty())
        owner = OWNER
        assertNotNull(loaded().s.attemptFor("i1"))
    }

    @Test
    fun `dan so tien co phan le thi dung so, qua dai thi bao qua tran va khong gui`() = runTest {
        val vm = loaded()
        vm.part("500.000,00")
        assertEquals(500_000L, vm.s.record!!.amount)
        listOf("1000000000000", "9".repeat(30)).forEach {
            vm.setAmount(it)
            assertEquals(AmountNote.TooLarge, amountNote(vm.s.record!!, vm.s.debt!!))
        }
        vm.submitRecord()
        advanceUntilIdle()
        assertTrue(api.recordCalls.isEmpty() && store.rows.isEmpty())
    }

    @Test
    fun `da ghi ma xoa dau hong thi van bao da ghi, dau con, gui lai khong thu hai lan`() = runTest {
        val vm = loaded()
        store.removeError = IOException("đầy")
        vm.part("500000")
        vm.submitRecord()
        advanceUntilIdle()
        assertNull(vm.s.record)
        assertEquals(DebtNotice.PaymentRecorded(500_000), vm.s.notice)
        assertNotNull(vm.s.attemptFor("i1"))
        vm.open()
        assertNull(vm.s.record)
        store.removeError = null
        vm.resend("i1")
        advanceUntilIdle()
        assertEquals(1, keys.size)
        assertEquals(listOf(500_000L), recorded())
        assertTrue(store.rows.isEmpty() && vm.s.attempts.isEmpty())
    }

    @Test
    fun `hai hoa don cung co dau thi xu ly tung cai, khong dung cai kia`() = runTest {
        api.debt = debt(net = 1_700_000, invoices = listOf(debtInvoice("i1", remaining = 1_200_000, total = 1_200_000), debtInvoice("i2", remaining = 500_000)))
        val vm = loaded()
        listOf("i1" to "300000", "i2" to "200000").forEach { (id, amount) ->
            api.writeErrors += ApiError.Timeout
            vm.askRecord(vm.s.debt!!.invoices.first { it.id == id })
            vm.setFull(false)
            vm.setAmount(amount)
            vm.submitRecord()
            advanceUntilIdle()
            vm.dismissRecord()
            advanceUntilIdle()
        }
        assertEquals(listOf("i1", "i2"), vm.s.attempts.map { it.mark.invoiceId })
        vm.resend("i2")
        advanceUntilIdle()
        assertEquals(api.recordCalls[1], api.recordCalls[2])
        assertEquals(listOf(200_000L), recorded())
        assertEquals(listOf("i1"), vm.s.attempts.map { it.mark.invoiceId })
        vm.askDiscard("i1")
        vm.confirmDiscard()
        advanceUntilIdle()
        assertTrue(store.rows.isEmpty())
        assertEquals(3, api.recordCalls.size)
    }

    @Test
    fun `hai man cung ghi mot hoa don thi man sau khong gui, thay dau cua man truoc`() = runTest {
        val a = loaded()
        val b = loaded()
        a.part("500000")
        b.part("400000")
        api.writeGate = CompletableDeferred()
        a.submitRecord()
        advanceUntilIdle()
        b.submitRecord()
        advanceUntilIdle()
        assertEquals(1, api.recordCalls.size)
        assertEquals(RecordError.NotSaved, b.s.record!!.error)
        assertEquals(500_000L, b.s.attemptFor("i1")!!.body.amount)
        api.writeGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(500_000L), recorded())
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `dong sheet khi chua gui thi khong tai lai, khong de lai gi`() = runTest {
        val vm = loaded()
        vm.part("500000")
        vm.dismissRecord()
        advanceUntilIdle()
        assertEquals(1, api.debtCalls.size)
        vm.open()
        assertEquals("", vm.s.record!!.typed)
        assertNotEquals(true, vm.s.record!!.sending)
    }

    @Test
    fun `tai lai thay hoa don cho xac nhan chuyen khoan thi giu ban nhap, khoa ghi va hien ly do`() = runTest {
        val vm = loaded()
        vm.part("500000")
        vm.setNote("Mẹ chuyển trước")
        api.debt = api.debt.copy(invoices = api.debt.invoices.map { it.copy(status = "pending_confirmation") })
        vm.refresh()
        advanceUntilIdle()
        val locked = vm.s.record!!
        assertTrue(locked.claimPending)
        assertEquals("500000", locked.typed)
        assertEquals("Mẹ chuyển trước", locked.note)
        assertNull(vm.s.notice)
        assertEquals(RecordBanner.ClaimPending, recordBanner(locked, vm.s.debt!!))
        vm.submitRecord()
        advanceUntilIdle()
        assertTrue(api.recordCalls.isEmpty() && store.rows.isEmpty())

        api.debt = api.debt.copy(invoices = api.debt.invoices.map { it.copy(status = "issued") })
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.record!!.claimPending)
        assertEquals("500000", vm.s.record!!.typed)
        assertEquals("Mẹ chuyển trước", vm.s.record!!.note)
    }
}
