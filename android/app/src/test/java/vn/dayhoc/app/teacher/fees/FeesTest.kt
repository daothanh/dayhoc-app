package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
        assertEquals(1_000_000L, periodTotal(period(status = "closed", issuedCount = 7)))
        assertEquals(7, periodInvoiceCount(period(status = "closed", issuedCount = 7)))
    }

    @Test
    fun `chip loc sang tham so status, trang thai la coi nhu da gui`() {
        assertNull(chipStatus(FeeChip.All))
        assertEquals("draft", chipStatus(FeeChip.Draft))
        assertEquals("issued", chipStatus(FeeChip.Unpaid))
        assertEquals("paid", chipStatus(FeeChip.Paid))
        assertEquals(InvoiceStatus.Draft, rowStatus("draft"))
        assertEquals(InvoiceStatus.Paid, rowStatus("paid"))
        assertEquals(InvoiceStatus.Issued, rowStatus("something_new"))
    }

    @Test
    fun `loi chot va gui`() {
        assertEquals(IssueError.Network, issueError(ApiError.Network))
        assertEquals(IssueError.Network, issueError(ApiError.Timeout))
        assertEquals(IssueError.PayoutMissing, issueError(ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)))
        assertEquals(IssueError.Stale, issueError(ApiError.Http("CONFLICT_STALE", 409)))
        assertEquals(IssueError.InProgress, issueError(ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)))
        assertEquals(IssueError.RateLimited, issueError(ApiError.Http("RATE_LIMITED", 429)))
        assertEquals(IssueError.NotFound, issueError(ApiError.Http("NOT_FOUND", 404)))
        assertEquals(IssueError.Generic, issueError(ApiError.Http("IDEMPOTENCY_KEY_REUSED", 422)))
        assertEquals(IssueError.Generic, issueError(ApiError.InvalidResponse))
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
    fun `chua co ky nao thi trang thai trong, nut tat`() = runTest {
        api.periods = emptyList()
        val vm = loaded()
        advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertNull(vm.state.value.period)
        assertTrue(api.detailCalls.isEmpty())
        vm.askIssue()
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
        assertTrue(vm.state.value.confirming)
        vm.issue()
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.confirming)
        assertFalse(s.sending)
        assertEquals(FeesNotice.Sent(3), s.notice)
        assertNull(s.skipped)
        assertEquals(listOf(IssueRequest(null)), api.issueBodies)
        assertEquals(2, api.periodsCalls)
    }

    @Test
    fun `hoa don bi bo qua thi hien banner`() = runTest {
        api.issueQueue += IssueResultDto(2, listOf(IssueSkippedDto("x", "Học viên X", "ZERO_AMOUNT")), 2_000_000)
        val vm = loaded()
        advanceUntilIdle()
        vm.issue()
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(2), vm.state.value.notice)
        assertEquals(SkippedSummary(1, listOf("Học viên X"), 0, SkipReason.ZeroAmount), vm.state.value.skipped)
    }

    @Test
    fun `thieu tai khoan nhan tien thi bao loi, khong tai lai`() = runTest {
        api.issueQueue += ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)
        val vm = loaded()
        advanceUntilIdle()
        vm.issue()
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.PayoutMissing), vm.state.value.notice)
        assertFalse(vm.state.value.sending)
        assertEquals(1, api.periodsCalls)
    }

    @Test
    fun `mat mang thi thu lai giu nguyen khoa`() = runTest {
        api.issueQueue += ApiError.Network
        val vm = loaded()
        advanceUntilIdle()
        vm.issue()
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.Network), vm.state.value.notice)
        vm.noticeShown()
        vm.issue()
        advanceUntilIdle()
        assertEquals(FeesNotice.Sent(3), vm.state.value.notice)
        assertEquals(2, api.issueKeys.size)
        assertEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun `CONFLICT_STALE thi tai lai va lan sau dung khoa moi`() = runTest {
        api.issueQueue += ApiError.Http("CONFLICT_STALE", 409)
        val vm = loaded()
        advanceUntilIdle()
        vm.issue()
        advanceUntilIdle()
        assertEquals(FeesNotice.Failed(IssueError.Stale), vm.state.value.notice)
        assertEquals(2, api.periodsCalls)
        vm.issue()
        advanceUntilIdle()
        assertEquals(2, api.issueKeys.size)
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
    }
}
