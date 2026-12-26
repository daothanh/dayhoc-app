package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

private fun old(id: String, month: String, replacements: Int, status: String = "closed") =
    period(status = status, draftCount = replacements, issuedCount = 5).copy(id = id, periodMonth = month, replacementDraftCount = replacements)

private fun draft(id: String, name: String, total: Long, replaces: String? = "a-$id") =
    InvoiceSummaryDto(id, null, "draft", "s-$id", name, total, replacesInvoiceId = replaces)

/** Hóa đơn thay thế trên T10 (backend#239): luật. */
class FeesReplacementRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `P5 P7 banner xet ky cu va ky moi nhat da chot, khong xet ky dang soan`() {
        val newest = period()
        assertNull(replacementBanner(emptyList()))
        assertNull(replacementBanner(listOf(newest, old("p0", "2026-10-01", 0))))
        assertNull(replacementBanner(listOf(newest.copy(replacementDraftCount = 2))))
        assertEquals(ReplacementBanner(1, "p1", "2026-11-01"), replacementBanner(listOf(newest.copy(status = "closed", replacementDraftCount = 1))))
        // Không xét trạng thái của kỳ cũ.
        assertEquals(ReplacementBanner(1, "p0", "2026-10-01"), replacementBanner(listOf(newest, old("p0", "2026-10-01", 1, status = "drafting"))))
    }

    @Test
    fun `P5 nhieu ky thi cong so, mo ky cu nhat truoc`() {
        val periods = listOf(period(status = "closed").copy(replacementDraftCount = 1), old("p0", "2026-10-01", 2), old("p9", "2026-09-01", 1), old("p8", "2026-08-01", 0))
        assertEquals(ReplacementBanner(4, "p9", "2026-09-01"), replacementBanner(periods))
        assertEquals("p9", replacementBanner(listOf(periods[0].copy(status = "drafting")) + periods.drop(1))?.periodId)
        assertEquals(3, replacementBanner(listOf(periods[0].copy(status = "drafting")) + periods.drop(1))?.count)
    }

    @Test
    fun `P7 bo khoi banner bi bo qua theo id, dieu chinh chi bo hoa don thay the`() {
        val skipped = listOf(IssueSkippedDto("i0", "Học viên Một", "ZERO_AMOUNT"), IssueSkippedDto("i1", "Học viên Một", "ZERO_AMOUNT"))
        assertEquals(skipped, dropSkipped(skipped, detailInvoice()))
        assertEquals(listOf("i1"), dropSkipped(skipped, replacementInvoice()).map { it.invoiceId })
        assertEquals(listOf("i1"), dropSkipped(skipped, detailInvoice(status = "issued")).map { it.invoiceId })
        assertEquals(listOf("i1"), dropSkipped(skipped, detailInvoice(status = "void")).map { it.invoiceId })
        assertEquals(skipped, dropSkipped(skipped, replacementInvoice().copy(id = "khac")))
    }

    @Test
    fun `server cu khong co truong moi thi coi la 0 va null`() {
        val fields = """"id":"p1","periodMonth":"2026-12-01","closeDate":"2026-12-31","dueDate":"2027-01-10","status":"closed","draftCount":1,
            "issuedCount":2,"voidCount":0,"draftTotalAmount":0,"issuedTotalAmount":5,"invoices":{"items":[],"total":0,"page":1,"pageSize":1}"""
        assertEquals(0, json.decodeFromString(BillingPeriodDto.serializer(), "{$fields}").replacementDraftCount)
        assertEquals(1, json.decodeFromString(BillingPeriodDto.serializer(), """{$fields,"replacementDraftCount":1}""").replacementDraftCount)
        val row = """{"id":"i","status":"draft","studentId":"s","studentName":"Học viên Một","totalAmount":1}"""
        assertNull(json.decodeFromString(InvoiceSummaryDto.serializer(), row).replacesInvoiceId)
    }
}

/** Hóa đơn thay thế trên T10 (backend#239): ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
class FeesReplacementViewModelTest {
    private val api = FakeFeesApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.loaded(): FeesViewModel = FeesViewModel(api).also {
        it.refresh()
        advanceUntilIdle()
    }

    /** Kỳ mới nhất đang soạn, kỳ 10/2026 còn một hóa đơn thay thế của Chi. */
    private fun oldPeriodPending() {
        api.periods = listOf(period(), old("p0", "2026-10-01", 1))
        api.drafts["p0"] = listOf(draft("n", "Học viên Nháp", 900_000, replaces = null), draft("b", "Học viên Chi", 50_000))
    }

    @Test
    fun `khong ky nao can banner thi khong goi them`() = runTest {
        api.periods = listOf(period().copy(replacementDraftCount = 1), old("p0", "2026-10-01", 0))
        val vm = loaded()
        assertNull(vm.state.value.replacement)
        assertTrue(api.draftCalls.isEmpty())
        assertEquals(listOf(1 to null), api.detailCalls)
        assertEquals(1, api.periodsCalls)
    }

    @Test
    fun `P5 ky cu con hoa don thay the thi banner co ten, bo qua nhap thuong`() = runTest {
        oldPeriodPending()
        val vm = loaded()
        assertEquals(ReplacementBanner(1, "p0", "2026-10-01", "Học viên Chi"), vm.state.value.replacement)
        assertEquals(listOf<Pair<String, String?>>("p0" to "draft"), api.draftCalls)
        // Tổng > 0: không cần đọc từng hóa đơn.
        assertEquals(0, api.detailCallsById)
        assertEquals("b", vm.openReplacement())
        assertFalse(vm.state.value.openingReplacement)
    }

    @Test
    fun `P5 chi con ban 0 dong thi bo qua ban khong co phat sinh`() = runTest {
        oldPeriodPending()
        api.drafts["p0"] = listOf(draft("an", "Học viên An", 0), draft("chi", "Học viên Chi", 0))
        api.others["an"] = replacementInvoice(line("s", "session", 0)).copy(id = "an")
        api.others["chi"] = replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -700_000)).copy(id = "chi")
        val vm = loaded()
        assertEquals("Học viên Chi", vm.state.value.replacement?.studentName)
        assertEquals("chi", vm.openReplacement())
        // Có bản tổng > 0 thì chọn nó trước, không đọc bản 0 đ.
        api.otherCalls.clear()
        api.drafts["p0"] = api.drafts.getValue("p0") + draft("binh", "Học viên Bình", 50_000)
        assertEquals("binh", vm.openReplacement())
        assertTrue(api.otherCalls.isEmpty())
    }

    @Test
    fun `danh sach co issuable thi chon theo no, khong doc tung hoa don`() = runTest {
        oldPeriodPending()
        api.drafts["p0"] = listOf(draft("an", "Học viên An", 0).copy(issuable = false), draft("chi", "Học viên Chi", 0).copy(issuable = true))
        val vm = loaded()
        assertEquals("Học viên Chi", vm.state.value.replacement?.studentName)
        assertEquals("chi", vm.openReplacement())
        assertEquals(0, api.detailCallsById)
    }

    @Test
    fun `tai ky cu loi thi T10 van hien, banner bo ten, Mo thi bao`() = runTest {
        oldPeriodPending()
        api.failDrafts = ApiError.Network
        val vm = loaded()
        val s = vm.state.value
        assertEquals(3, s.invoices.size)
        assertFalse(s.failed)
        assertFalse(s.refreshError)
        assertEquals(ReplacementBanner(1, "p0", "2026-10-01"), s.replacement)
        assertNull(vm.openReplacement())
        assertEquals(FeesNotice.ReplacementOpenFailed, vm.state.value.notice)
        assertFalse(vm.state.value.openingReplacement)
        api.failDrafts = null
        assertEquals("b", vm.openReplacement())
    }

    @Test
    fun `Mo khi khong con hoa don thay the thi bao va bo banner`() = runTest {
        oldPeriodPending()
        val vm = loaded()
        api.periods = listOf(period(), old("p0", "2026-10-01", 0))
        assertNull(vm.openReplacement())
        advanceUntilIdle()
        assertEquals(FeesNotice.ReplacementGone, vm.state.value.notice)
        assertNull(vm.state.value.replacement)
    }

    @Test
    fun `bam Mo hai lan chi tim mot lan, roi man thi thoi`() = runTest {
        oldPeriodPending()
        val vm = loaded()
        api.draftsGate = CompletableDeferred()
        val calls = api.draftCalls.size
        val first = async { vm.openReplacement() }
        testScheduler.runCurrent()
        assertTrue(vm.state.value.openingReplacement)
        assertNull(vm.openReplacement())
        assertEquals(calls + 1, api.draftCalls.size)
        first.cancel()
        advanceUntilIdle()
        assertFalse(vm.state.value.openingReplacement)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `ten ve muon khong ghi de banner moi, danh sach khong phai cho ten`() = runTest {
        oldPeriodPending()
        val gate = CompletableDeferred<Unit>()
        api.draftsGate = gate
        val vm = loaded()
        assertTrue(vm.state.value.loaded)
        assertNull(vm.state.value.replacement?.studentName)
        api.draftsGate = null
        api.periods = listOf(period(), old("p0", "2026-10-01", 1), old("p9", "2026-09-01", 1))
        api.drafts["p9"] = listOf(draft("d", "Học viên Dung", 50_000))
        vm.refresh()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(ReplacementBanner(2, "p9", "2026-09-01", "Học viên Dung"), vm.state.value.replacement)
    }

    @Test
    fun `P5 hop chot tat ca lay so tu chi tiet ky, khong tu danh sach`() = runTest {
        api.periods = listOf(period())
        val vm = loaded()
        api.totals = period().copy(draftTotalAmount = 2_700_000, replacementDraftCount = 1)
        vm.askIssue()
        advanceUntilIdle()
        assertEquals(2_700_000L, vm.state.value.confirmPeriod?.draftTotalAmount)
        assertEquals(1, vm.state.value.confirmPeriod?.replacementDraftCount)
        // Kéo làm mới lúc hộp thoại đang mở: số trong hộp không về số cũ của danh sách.
        vm.refresh()
        advanceUntilIdle()
        assertEquals(3_000_000L, vm.state.value.period?.draftTotalAmount)
        assertEquals(2_700_000L, vm.state.value.confirmPeriod?.draftTotalAmount)
        vm.issue()
        vm.issue()
        advanceUntilIdle()
        assertEquals(listOf("p1"), api.issuePeriods)
        assertEquals(listOf(IssueRequest(null)), api.issueBodies)
    }

    @Test
    fun `chot tat ca mat phan hoi, ky khong doi thi giu khoa, ky doi thi khoa moi`() = runTest {
        val vm = loaded()
        fun send(totals: BillingPeriodDto, result: Any) {
            api.totals = totals
            api.issueQueue += result
            vm.askIssue()
            advanceUntilIdle()
            vm.issue()
            advanceUntilIdle()
        }
        val before = period(draftCount = 1, issuedCount = 2)
        send(before, ApiError.Network)
        send(before.copy(), ApiError.Network)
        assertEquals(api.issueKeys[0], api.issueKeys[1])
        // Hủy A, B thay thế bằng đúng số tiền: chỉ cần voidCount khác là khóa mới.
        send(before.copy(voidCount = 1), IssueResultDto(1, emptyList(), 1_000_000))
        assertNotEquals(api.issueKeys[1], api.issueKeys[2])
        assertEquals(FeesNotice.Sent(1), vm.state.value.notice)
    }

    @Test
    fun `tinh lai loi thi khong mo hop thoai`() = runTest {
        val vm = loaded()
        api.failTotals = ApiError.Network
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertFalse(vm.state.value.checking)
        assertTrue(vm.state.value.refreshError)
    }

    @Test
    fun `dang tinh lai ma danh sach sang ky moi thi khong mo hop thoai ky cu`() = runTest {
        val vm = loaded()
        api.totalsGate = CompletableDeferred()
        vm.askIssue()
        advanceUntilIdle()
        api.periods = listOf(period().copy(id = "p2", periodMonth = "2026-12-01"), period())
        vm.refresh()
        advanceUntilIdle()
        api.totalsGate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertFalse(vm.state.value.checking)
        assertEquals("p2", vm.state.value.period?.id)
    }

    @Test
    fun `P7 chot tat ca bo qua An va Binh, An them phu thu roi chot rieng thi chi con Binh`() = runTest {
        // Cùng tên: không được lọc theo tên.
        api.issueQueue += IssueResultDto(1, listOf(IssueSkippedDto("an", "Học viên Trùng", "ZERO_AMOUNT"), IssueSkippedDto("binh", "Học viên Trùng", "ZERO_AMOUNT")), 1_000_000)
        val vm = loaded()
        vm.askIssue()
        advanceUntilIdle()
        api.periods = listOf(period(status = "closed", draftCount = 2, issuedCount = 1))
        vm.issue()
        advanceUntilIdle()
        assertEquals(2, vm.state.value.skipped.size)
        assertNull(vm.state.value.replacement)

        // Bình là nháp thường: điều chỉnh xong vẫn chưa gửi.
        vm.markChanged(listOf(detailInvoice().copy(id = "binh")))
        advanceUntilIdle()
        assertEquals(2, vm.state.value.skipped.size)

        val an = replacementInvoice(line("u", "surcharge", 50_000)).copy(id = "an")
        api.periods = listOf(period(status = "closed", draftCount = 2, issuedCount = 1).copy(replacementDraftCount = 1))
        api.drafts["p1"] = listOf(draft("an", "Học viên Trùng", 50_000), draft("binh", "Học viên Trùng", 0, replaces = null))
        vm.markChanged(listOf(an))
        advanceUntilIdle()
        assertEquals(listOf("binh"), vm.state.value.skipped.map { it.invoiceId })
        assertEquals(ReplacementBanner(1, "p1", "2026-11-01", "Học viên Trùng"), vm.state.value.replacement)
        assertEquals("an", vm.openReplacement())

        api.periods = listOf(period(status = "closed", draftCount = 1, issuedCount = 2))
        vm.markChanged(listOf(an.copy(status = "issued")))
        advanceUntilIdle()
        assertNull(vm.state.value.replacement)
        assertEquals("an", vm.state.value.highlightId)
        assertEquals(listOf("binh"), vm.state.value.skipped.map { it.invoiceId })
    }

    @Test
    fun `nhieu hoa don doi truoc khi ve T10 thi bo het, tai lai mot lan`() = runTest {
        api.issueQueue += IssueResultDto(1, listOf(IssueSkippedDto("b1", "Học viên Một", "ZERO_AMOUNT")), 1_000_000)
        val vm = loaded()
        vm.askIssue()
        advanceUntilIdle()
        vm.issue()
        advanceUntilIdle()
        val calls = api.periodsCalls
        // Chốt riêng b1, hủy kèm b2, điều chỉnh b2.
        vm.markChanged(listOf(replacementInvoice().copy(id = "b1", status = "void"), replacementInvoice().copy(id = "b2", replacesInvoiceId = "b1")))
        advanceUntilIdle()
        assertTrue(vm.state.value.skipped.isEmpty())
        assertEquals("b2", vm.state.value.highlightId)
        assertEquals(calls + 1, api.periodsCalls)
    }
}
