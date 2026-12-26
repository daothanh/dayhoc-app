package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

private fun refused(reason: String?) =
    ApiError.Http("CONFLICT_STALE", 409, details = JsonObject(if (reason == null) emptyMap() else mapOf("reason" to JsonPrimitive(reason))))

/** Hủy kèm hóa đơn thay thế (backend#239): luật. */
class InvoiceReplacementRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `P1 body huy co co hoac khong co co`() {
        fun body(c: VoidChoice) = json.encodeToString(VoidRequest.serializer(), voidRequest(c, " Sai số buổi "))
        assertEquals("""{"reason":"Sai số buổi","createReplacementDraft":true}""", body(VoidChoice.Replace))
        assertEquals("""{"reason":"Sai số buổi"}""", body(VoidChoice.VoidOnly))
    }

    @Test
    fun `P1 sau ly do tu choi, ly do la hoac thieu dung cau chung`() {
        val expected = mapOf(
            "newer_period" to InvoiceWriteError.NewerPeriod,
            "nothing_to_bill" to InvoiceWriteError.NothingToBill,
            "over_limit" to InvoiceWriteError.OverLimit,
            "not_issued" to InvoiceWriteError.NotIssued,
            "carry_over" to InvoiceWriteError.CarryOver,
            "already_void" to InvoiceWriteError.AlreadyVoid,
            "something_new" to InvoiceWriteError.Stale,
            null to InvoiceWriteError.Stale,
        )
        expected.forEach { (reason, error) -> assertEquals(reason, error, voidError(refused(reason))) }
        assertEquals(
            setOf(InvoiceWriteError.NewerPeriod, InvoiceWriteError.NothingToBill, InvoiceWriteError.OverLimit),
            expected.values.filter(::keepsVoidDialog).toSet(),
        )
        assertEquals(InvoiceWriteError.Network, voidError(ApiError.InvalidResponse))
        assertEquals(InvoiceWriteError.InProgress, voidError(ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)))
    }

    @Test
    fun `P1 moi ly do mot cau rieng, ly do la dung cau chung`() {
        val expected = mapOf(
            "newer_period" to R.string.fees_void_newer_period,
            "nothing_to_bill" to R.string.fees_void_nothing_to_bill,
            "over_limit" to R.string.fees_void_over_limit,
            "not_issued" to R.string.fees_void_not_issued,
            "carry_over" to R.string.fees_void_carry_over,
            "already_void" to R.string.fees_void_already,
            "something_new" to R.string.fees_write_stale,
            null to R.string.fees_write_stale,
        )
        expected.forEach { (reason, res) -> assertEquals(reason, res, writeErrorRes(voidError(refused(reason)), voiding = true)) }
        assertEquals(7, expected.values.toSet().size)
    }

    @Test
    fun `server cu khong tra truong moi thi mac dinh null`() {
        val old = """{"invoice":{"id":"a","periodMonth":"2026-12-01","status":"void","studentName":"Học viên Một","totalAmount":1,"dueDate":"2027-01-10"}}"""
        val r = json.decodeFromString(VoidResultDto.serializer(), old)
        assertNull(r.replacementInvoiceId)
        assertNull(r.invoice.periodId)
        assertNull(r.invoice.replacesInvoiceId)
        assertNull(r.invoice.replacementInvoiceId)
    }

    @Test
    fun `buoi qua 7 ngay`() {
        val inv = detailInvoice(lines = listOf(line("s", "session", 1, date = "2026-12-10"), line("m", "monthly", 1)))
        assertFalse(hasLockedSession(inv, LocalDate.of(2026, 12, 17)))
        assertTrue(hasLockedSession(inv, LocalDate.of(2026, 12, 18)))
        assertFalse(hasLockedSession(detailInvoice(lines = listOf(line("m", "monthly", 1, date = "2026-01-01"))), LocalDate.of(2026, 12, 18)))
    }

    @Test
    fun `P3 ba loai theo phat sinh va tong`() {
        assertEquals(IssueMode.Send, issueMode(replacementInvoice()))
        val covered = replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -1_000_000))
        assertEquals(0L, covered.totalAmount)
        assertEquals(700_000L, incurred(covered))
        assertEquals(IssueMode.Settle, issueMode(covered))
        val negative = replacementInvoice(line("s", "session", 100_000), line("p", "prev_adjustment", -150_000))
        assertEquals(-50_000L, incurred(negative))
        assertEquals(IssueMode.Settle, issueMode(negative))
        assertEquals(IssueMode.Blocked, issueMode(replacementInvoice(line("s", "session", 100_000), line("p", "prev_adjustment", -100_000))))
        // Chỉ có nợ kỳ trước: tổng > 0 nhưng server vẫn trả ZERO_AMOUNT.
        assertEquals(IssueMode.Blocked, issueMode(replacementInvoice(line("c", "carry_over", 300_000))))
    }

    @Test
    fun `P3 khoan chua them lai khop tung dong theo loai va so tien`() {
        val a = originalInvoice(listOf(line("d", "manual_adjustment", -50_000), line("u", "surcharge", 30_000), line("p", "prev_adjustment", -10_000), line("x", "discount", -5_000)))
        fun missing(vararg l: InvoiceLineDto) = missingAdjustments(a, replacementInvoice(*l)).map { it.id }
        assertEquals(listOf("d", "u"), missing())
        assertEquals(listOf("d", "u"), missing(line("1", "manual_adjustment", -100_000)))
        assertEquals(listOf("u"), missing(line("1", "manual_adjustment", -50_000)))
        assertEquals(emptyList<String>(), missing(line("1", "manual_adjustment", -50_000), line("2", "surcharge", 30_000)))
        // Hai dòng giống nhau ở hóa đơn cũ cần hai dòng ở hóa đơn thay thế.
        val twice = originalInvoice(listOf(line("d1", "manual_adjustment", -50_000), line("d2", "manual_adjustment", -50_000)))
        assertEquals(1, missingAdjustments(twice, replacementInvoice(line("1", "manual_adjustment", -50_000))).size)
    }

    @Test
    fun `P4 nut chot rieng chi o hoa don thay the con nhap`() {
        val b = replacementInvoice()
        assertTrue(showIssue(b))
        assertFalse(showIssue(b.copy(status = "issued")))
        assertFalse(showIssue(b.copy(replacesInvoiceId = null)))
        assertFalse(showIssue(b.copy(periodId = null)))
    }

    @Test
    fun `P6 han dong da qua`() {
        assertFalse(duePassed("2027-01-10", LocalDate.of(2027, 1, 10)))
        assertTrue(duePassed("2027-01-10", LocalDate.of(2027, 1, 11)))
        assertFalse(duePassed("sai", LocalDate.of(2027, 1, 11)))
    }

    @Test
    fun `P3 xet skipped truoc khi bao thanh cong`() {
        fun skip(reason: String) = listOf(IssueSkippedDto("i0", "Học viên Một", reason))
        assertEquals(IssueOutcome.Sent, issueOutcome(IssueResultDto(1, emptyList(), 700_000)))
        assertEquals(IssueOutcome.Settled, issueOutcome(IssueResultDto(1, emptyList(), 0)))
        assertEquals(IssueOutcome.ZeroAmount, issueOutcome(IssueResultDto(0, skip("ZERO_AMOUNT"), 0)))
        assertEquals(IssueOutcome.NotDraft, issueOutcome(IssueResultDto(0, skip("NOT_DRAFT"), 0)))
        assertEquals(IssueOutcome.Failed, issueOutcome(IssueResultDto(0, skip("something_new"), 0)))
        assertEquals(IssueOutcome.Failed, issueOutcome(IssueResultDto(0, emptyList(), 0)))
        assertEquals(IssueError.Network, issueError(ApiError.InvalidResponse))
        assertEquals(IssueError.PayoutMissing, issueError(ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceReplacementViewModelTest {
    private val api = FakeFeesApi()
    private val changed = mutableListOf<String>()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(replaced: Boolean = false) = InvoiceDetailViewModel(api, "i0", replaced) { changed += it.id }

    private fun TestScope.voiding(choice: VoidChoice? = VoidChoice.Replace, reason: String = "Sai số buổi"): InvoiceDetailViewModel {
        api.detail = detailInvoice(status = "issued")
        val vm = vm()
        advanceUntilIdle()
        vm.askVoid()
        choice?.let(vm::chooseVoid)
        vm.setVoidReason(reason)
        return vm
    }

    private fun TestScope.replacement(b: InvoiceDto = replacementInvoice(), a: InvoiceDto = originalInvoice()): InvoiceDetailViewModel {
        api.detail = b
        api.others["a0"] = a
        return vm().also { advanceUntilIdle() }
    }

    private fun TestScope.openIssue(vm: InvoiceDetailViewModel) {
        vm.askIssue()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingIssue)
    }

    // Hủy

    @Test
    fun `P1 chua chon cach huy hoac thieu ly do thi khong gui`() = runTest {
        val vm = voiding(choice = null, reason = " ")
        vm.confirmVoid()
        assertTrue(vm.state.value.voidChoiceMissing)
        assertEquals(FieldProblem.Required, vm.state.value.voidProblem)
        vm.chooseVoid(VoidChoice.VoidOnly)
        assertFalse(vm.state.value.voidChoiceMissing)
        vm.confirmVoid()
        advanceUntilIdle()
        assertTrue(api.voidBodies.isEmpty())
    }

    @Test
    fun `P2 huy kem tao lai thi mo hoa don thay the mot lan`() = runTest {
        val vm = voiding()
        vm.confirmVoid()
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(listOf(VoidRequest("Sai số buổi", createReplacementDraft = true)), api.voidBodies)
        assertEquals("b1", vm.state.value.openReplacement)
        assertNull(vm.state.value.notice)
        assertFalse(vm.state.value.confirmingVoid)
        assertEquals(listOf("i0"), changed)
        vm.replacementOpened()
        assertNull(vm.state.value.openReplacement)
    }

    @Test
    fun `mo hoa don thay the sau khi huy, chi nhac xem lai khi con nhap va chi mot lan`() = runTest {
        api.others["a0"] = originalInvoice()
        api.detail = replacementInvoice()
        val draft = vm(replaced = true)
        assertNull(draft.state.value.notice)
        advanceUntilIdle()
        assertEquals(InvoiceNotice.Replaced, draft.state.value.notice)
        draft.noticeShown()
        draft.load()
        advanceUntilIdle()
        assertNull(draft.state.value.notice)
        // Tiến trình bị thu hồi rồi mở lại từ route cũ, hóa đơn đã gửi.
        api.detail = replacementInvoice().copy(status = "issued")
        val sent = vm(replaced = true)
        advanceUntilIdle()
        assertEquals("issued", sent.state.value.invoice?.status)
        assertNull(sent.state.value.notice)
    }

    @Test
    fun `chi huy thi o lai, khong co hoa don thay the`() = runTest {
        val vm = voiding(VoidChoice.VoidOnly)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(listOf(VoidRequest("Sai số buổi")), api.voidBodies)
        assertNull(vm.state.value.openReplacement)
        assertEquals(InvoiceNotice.Voided, vm.state.value.notice)
    }

    @Test
    fun `P2 mat phan hoi roi tai lai thay da huy thi dong hop thoai, co link, bao T10`() = runTest {
        val vm = voiding()
        api.voidQueue += ApiError.Network
        api.detail = detailInvoice(status = "void").copy(replacementInvoiceId = "b1")
        vm.confirmVoid()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("b1", s.invoice?.replacementInvoiceId)
        assertFalse(s.confirmingVoid)
        assertNull(s.openReplacement)
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `P2 thu lai giu khoa, doi lua chon hay ly do thi khoa moi`() = runTest {
        val vm = voiding()
        repeat(4) { api.voidQueue += ApiError.Network }
        fun send() {
            vm.confirmVoid()
            advanceUntilIdle()
        }
        send()
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertEquals(VoidChoice.Replace, vm.state.value.voidChoice)
        send()
        assertEquals(api.voidKeys[0], api.voidKeys[1])
        vm.chooseVoid(VoidChoice.VoidOnly)
        assertNull(vm.state.value.writeError)
        send()
        assertNotEquals(api.voidKeys[1], api.voidKeys[2])
        vm.setVoidReason("Lý do khác")
        send()
        assertNotEquals(api.voidKeys[2], api.voidKeys[3])
    }

    @Test
    fun `mat phan hoi roi chuyen sang chi huy, server tra id san co thi van mo hoa don thay the`() = runTest {
        val vm = voiding()
        api.voidQueue += ApiError.Network
        api.voidQueue += VoidResultDto(detailInvoice(status = "void").copy(replacementInvoiceId = "b1"), "b1")
        vm.confirmVoid()
        advanceUntilIdle()
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals("b1", vm.state.value.openReplacement)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `P1 ba ly do giu hop thoai, doi lua chon thi xoa loi va huy duoc`() = runTest {
        for (reason in listOf("newer_period", "nothing_to_bill", "over_limit")) {
            val vm = voiding()
            api.voidQueue += refused(reason)
            val calls = api.detailCallsById
            vm.confirmVoid()
            advanceUntilIdle()
            assertTrue(reason, vm.state.value.confirmingVoid)
            assertEquals(voidError(refused(reason)), vm.state.value.writeError)
            assertEquals("Sai số buổi", vm.state.value.voidReason)
            assertEquals(calls, api.detailCallsById)
            vm.chooseVoid(VoidChoice.VoidOnly)
            assertNull(vm.state.value.writeError)
            vm.confirmVoid()
            advanceUntilIdle()
            assertEquals(InvoiceNotice.Voided, vm.state.value.notice)
        }
    }

    @Test
    fun `P1 ly do khac va ly do la thi dong hop thoai, bao, tai lai`() = runTest {
        for (reason in listOf("not_issued", "carry_over", "already_void", "something_new", null)) {
            val vm = voiding()
            api.voidQueue += refused(reason)
            val calls = api.detailCallsById
            vm.confirmVoid()
            advanceUntilIdle()
            assertFalse(vm.state.value.confirmingVoid)
            assertEquals(InvoiceNotice.Failed(voidError(refused(reason))), vm.state.value.notice)
            assertEquals(calls + 1, api.detailCallsById)
        }
    }

    @Test
    fun `server cu tra 422 khi gui co thi bao trong hop thoai, khong do cho o ly do, chi huy van duoc`() = runTest {
        val vm = voiding()
        val msg = JsonArray(listOf(JsonPrimitive("x")))
        api.voidQueue += ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf("createReplacementDraft" to msg)))
        vm.confirmVoid()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingVoid)
        assertEquals(InvoiceWriteError.Generic, vm.state.value.writeError)
        assertNull(vm.state.value.voidProblem)
        api.voidQueue += ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf("reason" to msg)))
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(FieldProblem.Invalid, vm.state.value.voidProblem)
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.Voided, vm.state.value.notice)
    }

    // Hóa đơn thay thế

    @Test
    fun `P3 tai hoa don cu thi khoa nut, xong thi so duoc va liet ke khoan tay`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.otherGate = gate
        val vm = replacement(a = originalInvoice(listOf(line("d", "manual_adjustment", -50_000), line("u", "surcharge", 30_000))))
        assertTrue(vm.state.value.originalPending)
        assertFalse(vm.state.value.canIssue)
        vm.askIssue()
        assertFalse(vm.state.value.checkingIssue)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.canIssue)
        assertEquals(780_000L, vm.state.value.original?.totalAmount)
        assertEquals(2, vm.state.value.missing.size)
    }

    @Test
    fun `P3 them khoan khac so tien van nhac, them dung khoan thi het`() = runTest {
        val vm = replacement(a = originalInvoice(listOf(line("d", "manual_adjustment", -50_000))))
        fun discount(amount: String) {
            vm.openAdjust(AdjustType.Discount)
            vm.setAmount(amount)
            vm.setDescription("Giảm")
            vm.setReason("Học bổng")
            vm.saveAdjust()
            advanceUntilIdle()
        }
        discount("100000")
        assertEquals(1, vm.state.value.missing.size)
        discount("50000")
        assertTrue(vm.state.value.missing.isEmpty())
    }

    @Test
    fun `P3 tai hoa don cu loi van chot duoc, thu lai thi so duoc`() = runTest {
        api.failOther = ApiError.Network
        val vm = replacement()
        assertTrue(vm.state.value.originalFailed)
        assertTrue(vm.state.value.canIssue)
        openIssue(vm)
        vm.dismissIssue()
        api.failOther = null
        vm.loadOriginal()
        vm.loadOriginal()
        assertFalse(vm.state.value.canIssue)
        advanceUntilIdle()
        assertEquals("a0", vm.state.value.original?.id)
        assertTrue(vm.state.value.canIssue)
    }

    @Test
    fun `P4 chot rieng gui dung ky va dung hoa don, bam dup chi gui mot lan`() = runTest {
        val vm = replacement()
        vm.askIssue()
        vm.askIssue()
        assertTrue(vm.state.value.checkingIssue)
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingIssue)
        assertTrue(api.issueBodies.isEmpty())
        api.issueQueue += IssueResultDto(1, emptyList(), 700_000)
        vm.issue()
        vm.issue()
        assertTrue(vm.state.value.issuing)
        api.detail = replacementInvoice().copy(status = "issued", code = "TH-25K7Q9")
        advanceUntilIdle()
        assertEquals(listOf("p-old"), api.issuePeriods)
        assertEquals(listOf(IssueRequest(listOf("i0"))), api.issueBodies)
        assertEquals(InvoiceNotice.ReplacementSent, vm.state.value.notice)
        assertEquals("TH-25K7Q9", vm.state.value.invoice?.code)
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `chot xong ma tai lai loi thi khong con ghi ban nhap`() = runTest {
        val vm = replacement()
        openIssue(vm)
        api.issueQueue += IssueResultDto(1, emptyList(), 700_000)
        api.failInvoice = ApiError.Network
        vm.issue()
        advanceUntilIdle()
        assertEquals("issued", vm.state.value.invoice?.status)
        assertFalse(vm.state.value.canIssue)
    }

    @Test
    fun `P3 hoa don 0 dong co phat sinh chot duoc, bao khong phai tra them`() = runTest {
        val vm = replacement(replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        openIssue(vm)
        api.issueQueue += IssueResultDto(1, emptyList(), 0)
        api.failInvoice = ApiError.Network
        vm.issue()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.ReplacementSettled, vm.state.value.notice)
        assertEquals("paid", vm.state.value.invoice?.status)
    }

    @Test
    fun `P3 khong co phat sinh thi khoa nut`() = runTest {
        val vm = replacement(replacementInvoice(line("s", "session", 0)))
        assertFalse(vm.state.value.canIssue)
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
    }

    @Test
    fun `P3 cham chot thi tai lai truoc, mo hop theo so moi`() = runTest {
        val vm = replacement(replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        // Tổng đổi 0 → 200.000 đ: hộp gửi kèm VietQR.
        api.detail = replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -500_000))
        openIssue(vm)
        assertEquals(IssueMode.Send, issueMode(vm.state.value.invoice!!))
        vm.dismissIssue()
        // Phát sinh thành 0: không mở.
        api.detail = replacementInvoice(line("s", "session", 700_000), line("p", "prev_adjustment", -700_000))
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
        assertEquals(IssueMode.Blocked, issueMode(vm.state.value.invoice!!))
        assertNull(vm.state.value.notice)
        vm.issue()
        advanceUntilIdle()
        assertTrue(api.issueBodies.isEmpty())
    }

    @Test
    fun `P3 tai lai loi hoac khong con nhap thi khong mo hop, khong gui`() = runTest {
        val vm = replacement()
        api.failInvoice = ApiError.Network
        vm.askIssue()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.RefreshFailed, vm.state.value.notice)
        assertFalse(vm.state.value.confirmingIssue)
        assertTrue(vm.state.value.canIssue)
        api.failInvoice = null
        api.detail = replacementInvoice().copy(status = "issued")
        vm.askIssue()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.IssueNotDraft, vm.state.value.notice)
        assertFalse(vm.state.value.confirmingIssue)
        assertEquals(listOf("i0"), changed)
        assertTrue(api.issueBodies.isEmpty())
    }

    @Test
    fun `P3 server bo qua thi khong bao thanh cong, tai lai`() = runTest {
        for ((reason, notice) in listOf("ZERO_AMOUNT" to InvoiceNotice.IssueZeroAmount, "NOT_DRAFT" to InvoiceNotice.IssueNotDraft)) {
            val vm = replacement()
            openIssue(vm)
            api.issueQueue += IssueResultDto(0, listOf(IssueSkippedDto("i0", "Học viên Một", reason)), 0)
            val calls = api.detailCallsById
            vm.issue()
            advanceUntilIdle()
            assertEquals(notice, vm.state.value.notice)
            assertEquals(calls + 1, api.detailCallsById)
            assertEquals("draft", vm.state.value.invoice?.status)
        }
        assertTrue(changed.isEmpty())
    }

    @Test
    fun `chot loi mang thi tai lai, giu khoa, them khoan roi chot thi khoa moi`() = runTest {
        val vm = replacement()
        fun send(result: Any) {
            openIssue(vm)
            api.issueQueue += result
            vm.issue()
            advanceUntilIdle()
        }
        val calls = api.detailCallsById
        send(ApiError.Network)
        assertEquals(InvoiceNotice.IssueUnknown(settle = false), vm.state.value.notice)
        assertEquals(calls + 2, api.detailCallsById)
        send(ApiError.InvalidResponse)
        assertEquals(api.issueKeys[0], api.issueKeys[1])
        api.detail = replacementInvoice(line("s", "session", 700_000), line("u", "surcharge", 50_000))
        send(ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422))
        assertNotEquals(api.issueKeys[1], api.issueKeys[2])
        assertEquals(InvoiceNotice.IssueFailed(IssueError.PayoutMissing), vm.state.value.notice)
        assertTrue(vm.state.value.canIssue)
        send(IssueResultDto(1, emptyList(), 750_000))
        assertNotEquals(api.issueKeys[2], api.issueKeys[3])
        assertEquals(InvoiceNotice.ReplacementSent, vm.state.value.notice)
    }

    @Test
    fun `luu dieu chinh mat phan hoi, tai lai thay dong moi thi bao T10`() = runTest {
        val vm = replacement()
        assertTrue(changed.isEmpty())
        api.detail = replacementInvoice(line("s", "session", 700_000), line("u", "surcharge", 50_000))
        vm.load()
        advanceUntilIdle()
        assertEquals(listOf("i0"), changed)
        vm.load()
        advanceUntilIdle()
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `dang mo sheet dieu chinh thi khong chot, luu xong nut chot khong bi treo`() = runTest {
        val vm = replacement()
        vm.openAdjust(AdjustType.Surcharge)
        api.invoiceGate = CompletableDeferred()
        vm.askIssue()
        testScheduler.runCurrent()
        vm.setAmount("50000")
        vm.setDescription("Tài liệu")
        vm.setReason("Phụ thu tài liệu")
        vm.saveAdjust()
        advanceUntilIdle()
        assertFalse(vm.state.value.checkingIssue)
        assertFalse(vm.state.value.confirmingIssue)
        assertNull(vm.state.value.adjusting)
        assertTrue(vm.state.value.canIssue)
    }

    @Test
    fun `dang kiem hoac dang chot thi khong mo dieu chinh`() = runTest {
        val vm = replacement()
        vm.askIssue()
        vm.openAdjust(AdjustType.Discount)
        assertNull(vm.state.value.adjusting)
        advanceUntilIdle()
        vm.issue()
        vm.openAdjust(AdjustType.Discount)
        assertNull(vm.state.value.adjusting)
    }
}
