package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.SavedStateHandle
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.network.ApiError

/** T10, T10b: luật (cùng ca với `FeesTests` bên iOS) và ViewModel với API giả. */
class FeesRulesTest {
    @Test
    fun `nut chot va gui theo trang thai ky`() {
        assertEquals(3, issueCount(period()))
        assertTrue(canIssue(period(), sending = false))
        assertFalse(canIssue(period(), sending = true))
        assertEquals(0, issueCount(period(draftCount = 0)))
        assertFalse(canIssue(period(draftCount = 0), sending = false))
        assertEquals(0, issueCount(period(status = "closed", draftCount = 2)))
        assertFalse(canIssue(period(status = "closed", draftCount = 2), sending = false))
        assertEquals(0, issueCount(null))
        assertFalse(canIssue(null, sending = false))
    }

    @Test
    fun `tong va so hoa don theo trang thai ky`() {
        assertEquals(3_000_000L, periodTotal(period()))
        assertEquals(3, periodInvoiceCount(period()))
        // Đang soạn mà đã chốt một phần: cộng cả hóa đơn đã phát hành.
        assertEquals(5_000_000L, periodTotal(period(draftCount = 3, issuedCount = 2)))
        assertEquals(5, periodInvoiceCount(period(draftCount = 3, issuedCount = 2)))
        assertEquals(7_000_000L, periodTotal(period(status = "closed", draftCount = 0, issuedCount = 7)))
        assertEquals(7, periodInvoiceCount(period(status = "closed", draftCount = 0, issuedCount = 7)))
    }

    @Test
    fun `chip loc sang tham so status, trang thai la coi nhu da gui`() {
        assertNull(chipStatus(FeeChip.All))
        assertEquals("draft", chipStatus(FeeChip.Draft))
        assertEquals("issued", chipStatus(FeeChip.Unpaid))
        assertEquals("partially_paid", chipStatus(FeeChip.PartiallyPaid))
        assertEquals("paid", chipStatus(FeeChip.Paid))
        assertEquals(InvoiceStatus.Draft, rowStatus("draft"))
        assertEquals(InvoiceStatus.Paid, rowStatus("paid"))
        assertEquals(InvoiceStatus.Issued, rowStatus("something_new"))
    }

    @Test
    fun `loi chot va gui`() {
        assertEquals(IssueError.Network, issueError(ApiError.Network))
        assertEquals(IssueError.Network, issueError(ApiError.Timeout))
        assertEquals(IssueError.Network, issueError(ApiError.Http("", 503)))
        assertEquals(IssueError.PayoutMissing, issueError(ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)))
        assertEquals(IssueError.Stale, issueError(ApiError.Http("CONFLICT_STALE", 409)))
        assertEquals(IssueError.InProgress, issueError(ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)))
        assertEquals(IssueError.RateLimited, issueError(ApiError.Http("RATE_LIMITED", 429)))
        assertEquals(IssueError.NotFound, issueError(ApiError.Http("NOT_FOUND", 404)))
        assertEquals(IssueError.Generic, issueError(ApiError.Http("IDEMPOTENCY_KEY_REUSED", 422)))
        // 2xx không giải mã được: server có thể đã chốt.
        assertEquals(IssueError.Network, issueError(ApiError.InvalidResponse))
    }

    @Test
    fun `tom tat hoa don bi bo qua`() {
        assertNull(skippedSummary(emptyList()))
        val zero = skippedSummary(listOf(IssueSkippedDto("a", "Học viên A", "ZERO_AMOUNT"), IssueSkippedDto("b", "Học viên B", "ZERO_AMOUNT")))
        assertEquals(SkippedSummary(2, listOf("Học viên A", "Học viên B"), 0, SkipReason.ZeroAmount), zero)
        assertEquals(SkipReason.NotDraft, skippedSummary(listOf(IssueSkippedDto("a", "Học viên A", "NOT_DRAFT")))?.reason)
        val mixed = skippedSummary(
            listOf("ZERO_AMOUNT", "NOT_DRAFT", "ZERO_AMOUNT", "ZERO_AMOUNT", "ZERO_AMOUNT").mapIndexed { i, r -> IssueSkippedDto("$i", "Học viên $i", r) },
        )
        assertEquals(SkippedSummary(5, listOf("Học viên 0", "Học viên 1", "Học viên 2"), 2, SkipReason.Mixed), mixed)
    }

    @Test
    fun `body chot luon co invoiceIds ke ca null`() {
        assertEquals("""{"invoiceIds":null}""", Json { ignoreUnknownKeys = true }.encodeToString(IssueRequest.serializer(), IssueRequest(null)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FeesViewModelTest {
    private val api = FakeFeesApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun loaded(): FeesViewModel = FeesViewModel(api).also { it.refresh() }

    private fun TestScope.confirmIssue(vm: FeesViewModel) {
        vm.askIssue()
        advanceUntilIdle()
        vm.issue()
    }

    @Test
    fun `tai ky moi nhat va hoa don, phan trang`() = runTest {
        api.invoiceTotal = 25
        val vm = loaded()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("p1", s.period?.id)
        assertEquals(20, s.invoices.size)
        assertTrue(s.hasMore)
        assertFalse(s.loading)
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(25, vm.state.value.invoices.size)
        assertFalse(vm.state.value.hasMore)
        assertEquals(listOf(1 to null, 2 to null), api.detailCalls)
    }

    @Test
    fun `mo dung ky cua thong bao, ky khong con thi ky moi nhat, tu mo tab thi ve ky moi nhat`() = runTest {
        api.periods = listOf(period(), period().copy(id = "p0"))
        val vm = loaded()
        advanceUntilIdle()
        vm.showPeriod("p0")
        assertTrue("không để lại số của kỳ khác", vm.state.value.loading)
        advanceUntilIdle()
        assertEquals("p0", vm.state.value.period?.id)
        vm.refresh()
        advanceUntilIdle()
        assertEquals("p0", vm.state.value.period?.id)
        vm.showPeriod(null)
        advanceUntilIdle()
        assertEquals("p1", vm.state.value.period?.id)
        vm.showPeriod("da-mat")
        advanceUntilIdle()
        assertEquals("p1", vm.state.value.period?.id)
    }

    @Test
    fun `mo ky cu hon 12 ky gan nhat, co duong ve ky moi nhat`() = runTest {
        api.olderPeriods = listOf(period().copy(id = "cu", periodMonth = "2025-03-01"))
        val vm = loaded()
        advanceUntilIdle()
        assertFalse(vm.state.value.older)
        vm.showPeriod("cu")
        advanceUntilIdle()
        assertEquals("2025-03-01", vm.state.value.period?.periodMonth)
        assertTrue(vm.state.value.older)
        vm.showPeriod(null)
        advanceUntilIdle()
        assertEquals("p1", vm.state.value.period?.id)
        assertFalse(vm.state.value.older)

        // Lỗi mạng khi lấy kỳ cũ: báo lỗi, không lặng lẽ hiện kỳ khác để chốt nhầm.
        api.failTotals = ApiError.Network
        vm.showPeriod("cu")
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.period)
    }

    @Test
    fun `he thong tat app roi mo lai thi van dung ky dang xem`() = runTest {
        api.olderPeriods = listOf(period().copy(id = "cu", periodMonth = "2025-03-01"))
        val saved = SavedStateHandle()
        FeesViewModel(api, saved).showPeriod("cu")
        advanceUntilIdle()
        val restored = FeesViewModel(api, saved).also { it.refresh() }
        advanceUntilIdle()
        assertEquals("cu", restored.state.value.period?.id)
        assertTrue(restored.state.value.older)
    }

    @Test
    fun `chua co ky nao thi trang thai trong, nut tat`() = runTest {
        api.periods = emptyList()
        val vm = loaded()
        advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertNull(vm.state.value.period)
        assertTrue(api.detailCalls.isEmpty())
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
    }

    @Test
    fun `tai lan dau loi thi hien loi, chon chip gui status`() = runTest {
        api.failPeriods = ApiError.Network
        val vm = loaded()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        api.failPeriods = null
        vm.refresh()
        advanceUntilIdle()
        vm.select(FeeChip.Draft)
        advanceUntilIdle()
        assertEquals(1 to "draft", api.detailCalls.last())
        assertEquals(FeeChip.Draft, vm.state.value.chip)
    }

    @Test
    fun `chot va gui thanh cong thi bao so hoa don va tai lai`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        vm.askIssue()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirming)
        vm.issue()
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.confirming)
        assertFalse(s.sending)
        assertEquals(FeesNotice.Sent(3), s.notice)
        assertTrue(s.skipped.isEmpty())
        assertEquals(listOf(IssueRequest(null)), api.issueBodies)
        // Hộp thoại đọc số tính lại của đúng kỳ, chốt xong tải lại danh sách kỳ.
        assertEquals(listOf("p1"), api.totalsCalls)
        assertEquals(2, api.periodsCalls)
    }

    @Test
    fun `hoa don bi bo qua thi hien banner`() = runTest {
        api.issueQueue += IssueResultDto(2, listOf(IssueSkippedDto("x", "Học viên X", "ZERO_AMOUNT")), 2_000_000)
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(2), vm.state.value.notice)
        assertEquals(SkippedSummary(1, listOf("Học viên X"), 0, SkipReason.ZeroAmount), skippedSummary(vm.state.value.skipped))
    }

    @Test
    fun `thieu tai khoan nhan tien thi bao loi, khong tai lai`() = runTest {
        api.issueQueue += ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.PayoutMissing), vm.state.value.notice)
        assertFalse(vm.state.value.sending)
        assertEquals(1, api.periodsCalls)
    }

    @Test
    fun `thieu tai khoan, di them roi quay lai thi tai lai du so trang da mo, chot lai dung khoa moi`() = runTest {
        api.invoiceTotal = 25
        api.issueQueue += ApiError.Network
        api.issueQueue += ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        val periodsCalls = api.periodsCalls
        vm.noticeShown()
        // Màn Học phí hiện lại: số mới, đủ các trang đã mở (giữ vị trí cuộn), không tự chốt.
        api.periods = listOf(period(draftCount = 4))
        vm.refresh()
        assertEquals(25, vm.state.value.invoices.size)
        advanceUntilIdle()
        assertEquals(4, vm.state.value.period?.draftCount)
        assertEquals(25, vm.state.value.invoices.size)
        assertFalse(vm.state.value.hasMore)
        assertEquals(periodsCalls + 1, api.periodsCalls)
        assertEquals(2, api.issueKeys.size)
        // Số liệu đổi nên lần chốt sau là lệnh khác: trả lại số cũ để kiểm khóa theo lời từ chối.
        api.periods = listOf(period())
        vm.refresh()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(3), vm.state.value.notice)
        // Mất mạng giữ khóa; bị từ chối hẳn thì khóa mới.
        assertEquals(api.issueKeys[0], api.issueKeys[1])
        assertNotEquals(api.issueKeys[1], api.issueKeys[2])
    }

    @Test
    fun `tai lai khi da mo nhieu trang, danh sach ngan di hoac sang ky moi thi tai tu trang dau`() = runTest {
        api.invoiceTotal = 45
        val vm = loaded()
        advanceUntilIdle()
        repeat(2) {
            vm.loadMore()
            advanceUntilIdle()
        }
        assertEquals(45, vm.state.value.invoices.size)
        api.invoiceTotal = 15
        api.detailCalls.clear()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(15, vm.state.value.invoices.size)
        assertEquals(listOf(1 to null), api.detailCalls)

        api.invoiceTotal = 45
        vm.refresh()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        api.periods = listOf(period().copy(id = "p2"), period())
        vm.refresh()
        advanceUntilIdle()
        assertEquals("p2", vm.state.value.period?.id)
        assertEquals(20, vm.state.value.invoices.size)
        assertTrue(vm.state.value.hasMore)
    }

    @Test
    fun `trang ke tai loi hoac dang tai do, roi man roi quay lai thi tai ca trang do`() = runTest {
        api.invoiceTotal = 45
        val vm = loaded()
        advanceUntilIdle()
        api.failDetail = ApiError.Network
        vm.loadMore()
        advanceUntilIdle()
        assertTrue(vm.state.value.loadMoreFailed)
        // Quay lại khi vẫn mất mạng: còn nút Thử lại ở cuối danh sách.
        vm.refresh()
        advanceUntilIdle()
        assertEquals(20, vm.state.value.invoices.size)
        assertTrue(vm.state.value.loadMoreFailed)
        api.failDetail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals(40, vm.state.value.invoices.size)
        assertEquals(2, vm.state.value.page)
        assertFalse(vm.state.value.loadMoreFailed)

        api.detailGate = CompletableDeferred()
        vm.loadMore()
        testScheduler.runCurrent()
        assertTrue(vm.state.value.loadingMore)
        vm.refresh()
        api.detailGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(45, vm.state.value.invoices.size)
        assertFalse(vm.state.value.loadingMore)
    }

    @Test
    fun `quay lai sau khi duyet chuyen khoan thi luot tai bi thay van gom trang dang loi`() = runTest {
        api.invoiceTotal = 45
        val vm = loaded()
        advanceUntilIdle()
        api.failDetail = ApiError.Network
        vm.loadMore()
        advanceUntilIdle()
        api.failDetail = null
        // Tab hiện lại tự tải, rồi hóa đơn vừa đổi buộc tải lại ngay khi lượt đầu còn bay.
        api.detailGate = CompletableDeferred()
        vm.refresh()
        testScheduler.runCurrent()
        api.detailGate!!.complete(Unit)
        vm.markChanged(listOf(detailInvoice(status = "issued")))
        advanceUntilIdle()
        assertEquals(40, vm.state.value.invoices.size)
        assertEquals("i0", vm.state.value.highlightId)
        assertFalse(vm.state.value.loadingMore)
        // Đổi chip thì về trang đầu.
        vm.select(FeeChip.Draft)
        advanceUntilIdle()
        assertEquals(20, vm.state.value.invoices.size)
    }

    @Test
    fun `mat mang thi thu lai giu nguyen khoa`() = runTest {
        api.issueQueue += ApiError.Network
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.Network), vm.state.value.notice)
        // Chưa rõ đã gửi chưa: tải lại kỳ ngầm.
        assertEquals(2, api.periodsCalls)
        vm.noticeShown()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(3), vm.state.value.notice)
        assertEquals(2, api.issueKeys.size)
        assertEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun `2xx khong giai ma duoc thi nhu loi mang, tai lai va giu khoa`() = runTest {
        api.issueQueue += ApiError.InvalidResponse
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.Network), vm.state.value.notice)
        assertEquals(2, api.periodsCalls)
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun `CONFLICT_STALE thi tai lai va lan sau dung khoa moi`() = runTest {
        api.issueQueue += ApiError.Http("CONFLICT_STALE", 409)
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.Stale), vm.state.value.notice)
        assertEquals(2, api.periodsCalls)
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(2, api.issueKeys.size)
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun `IDEMPOTENCY_IN_PROGRESS thi thu lai giu nguyen khoa`() = runTest {
        api.issueQueue += ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)
        val vm = loaded()
        advanceUntilIdle()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.InProgress), vm.state.value.notice)
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun `dang soan ma da chot mot phan thi the ky cong ca hoa don da gui`() = runTest {
        api.periods = listOf(period(draftCount = 2, issuedCount = 4))
        val vm = loaded()
        advanceUntilIdle()
        val p = vm.state.value.period!!
        assertEquals(6, periodInvoiceCount(p))
        assertEquals(6_000_000L, periodTotal(p))
        assertEquals(2, issueCount(p))
    }

    @Test
    fun `mo hop thoai thi tai lai ky va dung so N moi`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        api.periods = listOf(period(draftCount = 5))
        vm.askIssue()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirming)
        assertEquals(5, issueCount(vm.state.value.period))
        assertEquals(5_000_000L, vm.state.value.period?.draftTotalAmount)
    }

    @Test
    fun `mo hop thoai ma het ban nhap thi bao va khong mo`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        api.periods = listOf(period(status = "closed", draftCount = 0, issuedCount = 3))
        vm.askIssue()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertEquals(FeesNotice.NothingToIssue, vm.state.value.notice)
        assertEquals(0, issueCount(vm.state.value.period))
    }

    @Test
    fun `chot xong thi nut tat cho toi khi tai lai xong`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        api.periodsGate = CompletableDeferred()
        confirmIssue(vm)
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(3), vm.state.value.notice)
        assertFalse(canIssue(vm.state.value.period, vm.state.value.sending))
        api.periodsGate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `doi chip khi request cu dang bay thi chi giu ket qua chip moi`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        api.detailGate = CompletableDeferred()
        vm.select(FeeChip.Draft)
        advanceUntilIdle()
        vm.select(FeeChip.Paid)
        api.detailGate!!.complete(Unit)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(FeeChip.Paid, s.chip)
        assertTrue(s.invoices.isNotEmpty())
        assertTrue(s.invoices.all { it.status == "paid" })
        assertFalse(s.listLoading)
    }

    @Test
    fun `tai them roi doi chip thi bo trang dang tai`() = runTest {
        api.invoiceTotal = 25
        val vm = loaded()
        advanceUntilIdle()
        api.detailGate = CompletableDeferred()
        vm.loadMore()
        advanceUntilIdle()
        vm.select(FeeChip.Draft)
        api.detailGate!!.complete(Unit)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(1, s.page)
        assertEquals(20, s.invoices.size)
        assertFalse(s.loadingMore)
        assertEquals(1 to "draft", api.detailCalls.last())
    }

    @Test
    fun `doi chip loi thi hien loi danh sach, khong phai rong`() = runTest {
        val vm = loaded()
        advanceUntilIdle()
        api.failDetail = ApiError.Network
        vm.select(FeeChip.Paid)
        advanceUntilIdle()
        assertTrue(vm.state.value.listFailed)
        assertFalse(vm.state.value.refreshError)
        api.failDetail = null
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.listFailed)
        assertEquals(3, vm.state.value.invoices.size)
    }

    @Test
    fun `tai them loi thi hien Thu lai o cuoi danh sach`() = runTest {
        api.invoiceTotal = 25
        val vm = loaded()
        advanceUntilIdle()
        api.failDetail = ApiError.Network
        vm.loadMore()
        advanceUntilIdle()
        assertTrue(vm.state.value.loadMoreFailed)
        api.failDetail = null
        vm.loadMore()
        advanceUntilIdle()
        assertFalse(vm.state.value.loadMoreFailed)
        assertEquals(25, vm.state.value.invoices.size)
    }
}
