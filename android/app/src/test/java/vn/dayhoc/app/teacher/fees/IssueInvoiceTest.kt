package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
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
import vn.dayhoc.app.core.network.ApiError

private val TOTAL_CHANGED = ApiError.Http(
    "CONFLICT_STALE", 409, details = JsonObject(mapOf("reason" to JsonPrimitive("total_changed"), "totalAmount" to JsonPrimitive(1_440_000))),
)

/** Bản nháp thường của kỳ; tổng = max(0, Σ dòng) như server. */
private fun draft(vararg lines: InvoiceLineDto = arrayOf(line("s", "session", 1_600_000))) =
    replacementInvoice(*lines).copy(periodId = "p1", replacesInvoiceId = null)

/** Khoản thu tháng 1 vừa đúng bằng 2 buổi tháng 12 sửa thành vắng có phép. */
private fun adjustedToZero(issuable: Boolean?) =
    draft(line("s", "session", 400_000), line("a", "prev_adjustment", -400_000)).copy(issuable = issuable)

/** Chốt từng hóa đơn nháp (Đợt 2, mục G): luật. */
class IssueInvoiceRulesTest {
    @Test
    fun `nut chot o nhap thuong theo ba ca`() {
        assertTrue(showIssue(draft()))
        assertTrue(showIssue(draft(line("s", "session", 700_000), line("c", "carry_over", -700_000))))
        // Không phát sinh: không nút, kể cả khi có dòng nợ kỳ trước (server trả tổng 0).
        assertFalse(showIssue(draft(line("s", "session", 0))))
        assertFalse(showIssue(draft(line("c", "carry_over", 300_000)).copy(totalAmount = 0)))
        assertFalse(showIssue(draft().copy(status = "issued")))
        assertFalse(showIssue(draft().copy(periodId = null)))
        // Hóa đơn thay thế giữ nút khóa kèm lý do.
        assertTrue(showIssue(replacementInvoice(line("s", "session", 0))))
    }

    @Test
    fun `co issuable thi theo server, server cu thieu thi xet cac dong`() {
        assertEquals(IssueMode.Settle, issueMode(adjustedToZero(true)))
        assertTrue(showIssue(adjustedToZero(true)))
        assertFalse(showIssue(adjustedToZero(true).copy(status = "paid")))
        assertEquals(IssueMode.Blocked, issueMode(adjustedToZero(false)))
        assertEquals(IssueMode.Blocked, issueMode(adjustedToZero(null)))
        // Bù trừ hết nhưng còn nợ kỳ trước: vẫn phải thu.
        val debt = draft(line("s", "session", 400_000), line("a", "prev_adjustment", -400_000), line("c", "carry_over", 300_000))
        assertEquals(IssueMode.Send, issueMode(debt.copy(issuable = true)))
        assertEquals(IssueMode.Blocked, issueMode(draft().copy(issuable = false)))
        assertEquals(IssueMode.Send, issueMode(draft()))
    }

    @Test
    fun `doc issuable o hoa don va danh sach ky, thieu thi null`() {
        val json = Json { ignoreUnknownKeys = true }
        fun invoice(extra: String) = json.decodeFromString(
            InvoiceDto.serializer(),
            """{"id":"i0","periodMonth":"2027-01-01","status":"draft","studentName":"Học viên Một","totalAmount":0,"dueDate":"2027-02-05"$extra}""",
        ).issuable
        fun summary(extra: String) = json.decodeFromString(
            InvoiceSummaryDto.serializer(),
            """{"id":"i0","status":"draft","studentId":"s0","studentName":"Học viên Một","totalAmount":0$extra}""",
        ).issuable
        assertEquals(listOf(true, false, null), listOf(""","issuable":true""", ""","issuable":false""", "").map(::invoice))
        assertEquals(listOf(true, false, null), listOf(""","issuable":true""", ""","issuable":false""", "").map(::summary))
    }

    @Test
    fun `chi nhan total_changed cua CONFLICT_STALE`() {
        assertTrue(totalChanged(TOTAL_CHANGED))
        assertFalse(totalChanged(ApiError.Http("CONFLICT_STALE", 409)))
        assertFalse(totalChanged(ApiError.Http("VALIDATION_FAILED", 422, details = TOTAL_CHANGED.details)))
        assertFalse(totalChanged(ApiError.Network))
    }

    @Test
    fun `body gui kem so da xac nhan ke ca 0 dong, chot ca ky thi khong co`() {
        fun body(r: IssueRequest) = Json.encodeToString(IssueRequest.serializer(), r)
        assertEquals("""{"invoiceIds":["i0"],"expectedTotalAmount":1600000}""", body(IssueRequest(listOf("i0"), 1_600_000)))
        assertEquals("""{"invoiceIds":["i0"],"expectedTotalAmount":0}""", body(IssueRequest(listOf("i0"), 0)))
        assertEquals("""{"invoiceIds":null}""", body(IssueRequest(null)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class IssueInvoiceViewModelTest {
    private val api = FakeFeesApi()
    private val changed = mutableListOf<InvoiceDto>()
    private val online = MutableStateFlow(true)

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(inv: InvoiceDto = draft()): InvoiceDetailViewModel {
        api.detail = inv
        return InvoiceDetailViewModel(api, "i0", online = online) { changed += it }.also { advanceUntilIdle() }
    }

    private fun TestScope.confirm(vm: InvoiceDetailViewModel, result: Any, after: () -> Unit = {}) {
        vm.askIssue()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingIssue)
        api.issueQueue += result
        after()
        vm.issue()
        vm.issue()
        advanceUntilIdle()
    }

    @Test
    fun `chot dung mot nhap kem so da xac nhan, bam dup gui mot lan, bao T10`() = runTest {
        val vm = open()
        assertTrue(vm.state.value.canIssue)
        confirm(vm, IssueResultDto(1, emptyList(), 1_600_000)) { api.detail = draft().copy(status = "issued") }
        assertEquals(listOf("p1"), api.issuePeriods)
        assertEquals(listOf(IssueRequest(listOf("i0"), 1_600_000)), api.issueBodies)
        assertEquals(InvoiceNotice.IssueSent, vm.state.value.notice)
        assertEquals("issued", vm.state.value.invoice?.status)
        assertEquals(listOf("issued"), changed.map { it.status })
    }

    @Test
    fun `0 dong do so du thi chot voi so 0`() = runTest {
        val vm = open(draft(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        confirm(vm, IssueResultDto(1, emptyList(), 0)) { api.failInvoice = ApiError.Network }
        assertEquals(listOf(IssueRequest(listOf("i0"), 0)), api.issueBodies)
        assertEquals(InvoiceNotice.IssueSettled, vm.state.value.notice)
        assertEquals("paid", vm.state.value.invoice?.status)
    }

    @Test
    fun `0 dong do dieu chinh ky truoc, server cho chot thi chot voi so 0`() = runTest {
        val vm = open(adjustedToZero(true))
        assertTrue(vm.state.value.canIssue)
        confirm(vm, IssueResultDto(1, emptyList(), 0)) { api.detail = adjustedToZero(false).copy(status = "paid") }
        assertEquals(listOf(IssueRequest(listOf("i0"), 0)), api.issueBodies)
        assertEquals(InvoiceNotice.IssueSettled, vm.state.value.notice)
        assertFalse(vm.state.value.canIssue)
    }

    @Test
    fun `cham chot ma da chot o noi khac thi chi bao, khong coi la so vua doi`() = runTest {
        val vm = open()
        api.detail = draft(line("s", "session", 1_440_000)).copy(status = "issued", issuable = false)
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
        assertEquals(InvoiceNotice.IssueNotDraft, vm.state.value.notice)
        assertNull(vm.state.value.changedFrom)
    }

    @Test
    fun `0 dong ma chua co tai khoan nhan tien thi bao thieu tai khoan, van la nhap, chot lai voi khoa moi`() = runTest {
        val vm = open(draft(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        confirm(vm, ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422))
        assertEquals(InvoiceNotice.IssueFailed(IssueError.PayoutMissing), vm.state.value.notice)
        assertEquals("draft", vm.state.value.invoice?.status)
        assertTrue(vm.state.value.canIssue)
        confirm(vm, IssueResultDto(1, emptyList(), 0))
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
        assertEquals(InvoiceNotice.IssueSettled, vm.state.value.notice)
    }

    @Test
    fun `khong phat sinh thi khong chot, server tra ZERO_AMOUNT thi tai lai`() = runTest {
        val vm = open(draft(line("s", "session", 0)))
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
        val other = open()
        confirm(other, IssueResultDto(0, listOf(IssueSkippedDto("i0", "Học viên Một", "ZERO_AMOUNT")), 0)) { api.detail = draft(line("s", "session", 0)) }
        assertEquals(InvoiceNotice.IssueZeroAmount, other.state.value.notice)
        assertFalse(showIssue(other.state.value.invoice!!))
    }

    @Test
    fun `so vua doi thi khong chot, hien so moi, xac nhan lai voi khoa moi`() = runTest {
        val vm = open()
        confirm(vm, TOTAL_CHANGED) { api.detail = draft(line("s", "session", 1_440_000)) }
        var s = vm.state.value
        assertEquals(1, api.issueBodies.size)
        assertFalse(s.confirmingIssue)
        assertFalse(s.issuing)
        assertNull(s.notice)
        assertTrue(s.totalChanged)
        assertEquals(1_600_000L, s.changedFrom)
        assertEquals(1_440_000L, s.invoice?.totalAmount)
        assertTrue(s.canIssue)
        confirm(vm, IssueResultDto(1, emptyList(), 1_440_000)) { api.detail = draft(line("s", "session", 1_440_000)).copy(status = "issued") }
        s = vm.state.value
        assertEquals(1_440_000L, api.issueBodies[1].expectedTotalAmount)
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
        assertFalse(s.totalChanged)
        assertEquals(InvoiceNotice.IssueSent, s.notice)
    }

    @Test
    fun `so vua doi ma tai lai loi thi khoa nut, thu lai thi hien so moi`() = runTest {
        val vm = open()
        confirm(vm, TOTAL_CHANGED) { api.failInvoice = ApiError.Network }
        assertTrue(vm.state.value.newTotalFailed)
        assertFalse(vm.state.value.canIssue)
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
        vm.loadNewTotal()
        vm.loadNewTotal()
        advanceUntilIdle()
        assertTrue(vm.state.value.newTotalFailed)
        api.failInvoice = null
        api.detail = draft(line("s", "session", 1_440_000))
        vm.loadNewTotal()
        advanceUntilIdle()
        assertFalse(vm.state.value.newTotalFailed)
        assertEquals(1_600_000L, vm.state.value.changedFrom)
        assertTrue(vm.state.value.canIssue)
    }

    @Test
    fun `so moi theo ba ca, da chot o noi khac thi bao`() = runTest {
        val settle = open()
        confirm(settle, TOTAL_CHANGED) { api.detail = draft(line("s", "session", 700_000), line("c", "carry_over", -700_000)) }
        assertEquals(IssueMode.Settle, issueMode(settle.state.value.invoice!!))
        assertTrue(settle.state.value.canIssue)
        val blocked = open()
        confirm(blocked, TOTAL_CHANGED) { api.detail = draft(line("s", "session", 0)) }
        assertTrue(blocked.state.value.totalChanged)
        assertFalse(blocked.state.value.canIssue)
        val sent = open()
        confirm(sent, TOTAL_CHANGED) { api.detail = draft().copy(status = "issued") }
        assertEquals(InvoiceNotice.IssueNotDraft, sent.state.value.notice)
        // Tải lại vẫn đúng số cũ: không có số mới để so.
        val same = open()
        confirm(same, TOTAL_CHANGED)
        assertFalse(same.state.value.totalChanged)
        assertEquals(InvoiceNotice.IssueFailed(IssueError.Stale), same.state.value.notice)
    }

    @Test
    fun `cham chot ma so vua thanh 0 thi khong mo hop, nho so cu`() = runTest {
        val vm = open()
        api.detail = draft(line("s", "session", 0))
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingIssue)
        assertEquals(1_600_000L, vm.state.value.changedFrom)
    }

    @Test
    fun `mat phan hoi roi gui lai cung khoa, bi tu choi han thi khoa moi`() = runTest {
        val vm = open()
        confirm(vm, ApiError.Timeout)
        assertEquals(InvoiceNotice.IssueUnknown(settle = false), vm.state.value.notice)
        confirm(vm, ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422))
        assertEquals(api.issueKeys[0], api.issueKeys[1])
        assertEquals(InvoiceNotice.IssueFailed(IssueError.PayoutMissing), vm.state.value.notice)
        confirm(vm, IssueResultDto(1, emptyList(), 1_600_000))
        assertNotEquals(api.issueKeys[1], api.issueKeys[2])
        assertEquals(InvoiceNotice.IssueSent, vm.state.value.notice)
    }

    @Test
    fun `mat phan hoi nhung da chot thi tai lai thay, bao T10`() = runTest {
        val vm = open()
        confirm(vm, ApiError.Network) { api.detail = draft().copy(status = "issued") }
        assertEquals("issued", vm.state.value.invoice?.status)
        assertEquals(1, changed.size)
        assertFalse(vm.state.value.canIssue)
    }

    @Test
    fun `tu them giam tru sau khi so vua doi thi het bao so vua doi`() = runTest {
        val vm = open()
        confirm(vm, TOTAL_CHANGED) { api.detail = draft(line("s", "session", 1_440_000)) }
        assertTrue(vm.state.value.totalChanged)
        vm.openAdjust(AdjustType.Discount)
        vm.setAmount("40000")
        vm.setDescription("Giảm")
        vm.setReason("Học bổng")
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(1_400_000L, vm.state.value.invoice?.totalAmount)
        assertNull(vm.state.value.changedFrom)
        assertFalse(vm.state.value.totalChanged)
    }

    @Test
    fun `hop xac nhan dang mo thi tai lai khong doi so trong hop`() = runTest {
        val vm = open()
        // Lượt tải cũ còn bay khi chạm chốt cũng không được đè số trong hộp.
        val gate = CompletableDeferred<Unit>()
        api.invoiceGate = gate
        vm.reload()
        testScheduler.runCurrent()
        api.invoiceGate = null
        vm.askIssue()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingIssue)
        api.detail = draft(line("s", "session", 1_440_000))
        val calls = api.detailCallsById
        vm.reload()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(calls, api.detailCallsById)
        assertEquals(1_600_000L, vm.state.value.invoice?.totalAmount)
        api.issueQueue += TOTAL_CHANGED
        vm.issue()
        advanceUntilIdle()
        assertEquals(1_600_000L, api.issueBodies.single().expectedTotalAmount)
    }

    @Test
    fun `mat mang thi khoa nut, co lai thi mo`() = runTest {
        online.value = false
        val vm = open()
        assertTrue(vm.state.value.offline)
        assertFalse(vm.state.value.canIssue)
        online.value = true
        advanceUntilIdle()
        assertTrue(vm.state.value.canIssue)
    }

    @Test
    fun `dang tai so moi thi khoa nut va khong mo dieu chinh`() = runTest {
        val vm = open()
        val gate = CompletableDeferred<Unit>()
        confirm(vm, TOTAL_CHANGED) {
            api.detail = draft(line("s", "session", 1_440_000))
            api.invoiceGate = gate
        }
        assertTrue(vm.state.value.checkingIssue)
        assertFalse(vm.state.value.canIssue)
        vm.openAdjust(AdjustType.Discount)
        assertNull(vm.state.value.adjusting)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.checkingIssue)
        assertTrue(vm.state.value.totalChanged)
    }
}
