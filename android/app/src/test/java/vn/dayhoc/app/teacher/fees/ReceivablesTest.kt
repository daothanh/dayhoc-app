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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

private val TODAY = LocalDate.of(2026, 12, 7)

/** T11: luật và ViewModel với API giả. iOS dùng cùng ca. */
class ReceivablesRulesTest {
    @Test
    fun `L3 tinh trang han`() {
        assertEquals(DueState.Overdue(2), dueState("2026-12-05", 2, TODAY))
        assertEquals(DueState.Today, dueState("2026-12-07", 0, TODAY))
        assertEquals(DueState.Due(LocalDate.of(2027, 1, 5)), dueState("2027-01-05", 0, TODAY))
    }

    @Test
    fun `chua ro han thi khong bao gi, khong coi la chua qua han`() {
        assertNull(dueState(null, 0, TODAY))
        assertNull(dueState("không phải ngày", 0, TODAY))
        assertEquals(DueState.Overdue(3), dueState(null, 3, TODAY))
    }

    @Test
    fun `han cua hoa don tinh so ngay qua han tu han`() {
        assertEquals(DueState.Overdue(37), invoiceDue("2026-10-31", TODAY))
        assertEquals(DueState.Today, invoiceDue("2026-12-07", TODAY))
        assertEquals(DueState.Due(LocalDate.of(2027, 1, 5)), invoiceDue("2027-01-05", TODAY))
        assertNull(invoiceDue("la", TODAY))
    }

    @Test
    fun `AC2 AC5 so cua the tong va chip lay tu summary`() {
        val s = ReceivablesSummaryDto(600, listOf(AgingBucketDto("0-30", 3, 300), AgingBucketDto("over-60", 1, 300)), OverdueDebtDto(2, 400))
        assertEquals(listOf(300L, 0L, 300L), listOf(DebtChip.UpTo30, DebtChip.UpTo60, DebtChip.Over60).map { bucketAmount(s, it) })
        assertEquals(listOf(4, 2, 3, 0, 1), DebtChip.entries.map { debtorCount(s, it) })
        assertNull(debtorCount(s.copy(overdue = null), DebtChip.Overdue))
    }

    @Test
    fun `server cu thieu truong moi van doc duoc`() {
        val json = Json { ignoreUnknownKeys = true }
        val r = json.decodeFromString<ReceivablesDto>(
            """{"items":[{"studentId":"s","studentName":"Học viên","outstandingAmount":5,"agingBucket":"la"}],"total":1,"page":1,"summary":{"totalAmount":5,"buckets":[]}}""",
        )
        assertNull(r.summary.overdue)
        assertNull(r.items.single().oldestDueDate)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReceivablesViewModelTest {
    private val api = FakeReceivablesApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.loaded() = ReceivablesViewModel(api).also {
        it.refresh()
        advanceUntilIdle()
    }

    @Test
    fun `AC1 mac dinh so no giam dan`() = runTest {
        val s = loaded().state.value
        assertEquals(listOf(listOf(1, "amount", "desc", null, null)), api.calls)
        assertEquals(listOf("s1", "s2", "s3"), s.rows.map { it.studentId })
        assertEquals(300_000L, s.summary?.totalAmount)
        assertFalse(s.updating)
    }

    @Test
    fun `AC3 chip gui dung tham so, the tong khong doi, so dem bang dong o Hom nay`() = runTest {
        val vm = loaded()
        val summary = vm.state.value.summary
        vm.select(DebtChip.Overdue)
        assertTrue(vm.state.value.listLoading)
        assertTrue(vm.state.value.rows.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(1, "amount", "desc", null, "true"), api.calls.last())
        assertEquals(summary, vm.state.value.summary)
        assertEquals(summary!!.overdue!!.studentCount, vm.state.value.total)
        vm.select(DebtChip.UpTo60)
        advanceUntilIdle()
        assertEquals(listOf(1, "amount", "desc", "31-60", null), api.calls.last())
        assertEquals(listOf("s1"), vm.state.value.rows.map { it.studentId })
    }

    @Test
    fun `AC4 sap xep dung chieu, giu chip, chon lai muc cu thi khong tai`() = runTest {
        val vm = loaded()
        vm.select(DebtChip.Overdue)
        vm.sortBy(DebtSort.Overdue)
        advanceUntilIdle()
        assertEquals(listOf(1, "overdueDays", "desc", null, "true"), api.calls.last())
        vm.sortBy(DebtSort.Name)
        advanceUntilIdle()
        assertEquals(listOf(1, "studentName", "asc", null, "true"), api.calls.last())
        val n = api.calls.size
        vm.sortBy(DebtSort.Name)
        vm.select(DebtChip.Overdue)
        advanceUntilIdle()
        assertEquals(n, api.calls.size)
    }

    @Test
    fun `AC5 dat chip truoc khi mo muc thi chi tai mot lan`() = runTest {
        val vm = ReceivablesViewModel(api)
        vm.preselect(DebtChip.Overdue)
        advanceUntilIdle()
        assertTrue(api.calls.isEmpty())
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(listOf(1, "amount", "desc", null, "true")), api.calls)
        assertEquals(DebtChip.Overdue, vm.state.value.chip)
    }

    @Test
    fun `AC22 nhieu hon mot trang, tai them, quay ve thi giu du so trang`() = runTest {
        api.debtors = (1..250).map { debtor(it, days = 1) }
        val vm = loaded()
        assertEquals(100, vm.state.value.rows.size)
        assertEquals(250, debtorCount(vm.state.value.summary!!, DebtChip.Overdue))
        assertTrue(vm.state.value.hasMore)
        vm.loadMore()
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(200, vm.state.value.rows.size)
        assertEquals(listOf(1, 2), api.calls.map { it[0] })

        vm.refresh()
        assertEquals(200, vm.state.value.rows.size)
        advanceUntilIdle()
        assertEquals(200, vm.state.value.rows.size)
        assertEquals(listOf(1, 2, 1, 2), api.calls.map { it[0] })
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(250, vm.state.value.rows.size)
        assertFalse(vm.state.value.hasMore)

        // Danh sách ngắn lại trong lúc đi xem: dừng ở trang cuối thật.
        api.debtors = api.debtors.take(3)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(3, vm.state.value.rows.size)
        assertEquals(1, vm.state.value.page)
    }

    @Test
    fun `tai them loi thi giu dong cu, thu lai duoc`() = runTest {
        api.debtors = (1..150).map { debtor(it) }
        val vm = loaded()
        api.fail = ApiError.Network
        vm.loadMore()
        advanceUntilIdle()
        assertTrue(vm.state.value.loadMoreFailed)
        assertEquals(100, vm.state.value.rows.size)
        api.fail = null
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(150, vm.state.value.rows.size)
        assertFalse(vm.state.value.loadMoreFailed)
    }

    @Test
    fun `AC17 khong ai no`() = runTest {
        api.debtors = emptyList()
        val s = loaded().state.value
        assertEquals(0L, s.summary?.totalAmount)
        assertFalse(s.failed)
    }

    @Test
    fun `AC18 lan dau loi thi hien loi, thu lai duoc`() = runTest {
        listOf(ApiError.Network, ApiError.Http("RATE_LIMITED", 429), ApiError.Http("", 503), ApiError.InvalidResponse).forEach { error ->
            api.fail = error
            val vm = loaded()
            assertTrue(vm.state.value.failed)
            assertFalse(vm.state.value.refreshError)
            api.fail = null
            vm.refresh()
            advanceUntilIdle()
            assertFalse(vm.state.value.failed)
            assertEquals(3, vm.state.value.rows.size)
        }
    }

    @Test
    fun `AC18 doi chip loi thi giu the, bao loi danh sach, khong bao rong`() = runTest {
        val vm = loaded()
        api.fail = ApiError.Network
        vm.select(DebtChip.Over60)
        advanceUntilIdle()
        assertTrue(vm.state.value.listFailed)
        assertFalse(vm.state.value.refreshError)
        assertEquals(300_000L, vm.state.value.summary?.totalAmount)
        api.fail = null
        vm.refresh()
        assertTrue(vm.state.value.listLoading)
        advanceUntilIdle()
        assertFalse(vm.state.value.listFailed)
        assertFalse(vm.state.value.listLoading)
    }

    @Test
    fun `lam moi loi khi da co du lieu thi giu so cu`() = runTest {
        val vm = loaded()
        api.fail = ApiError.Timeout
        vm.pull()
        assertTrue(vm.state.value.refreshing)
        advanceUntilIdle()
        assertTrue(vm.state.value.refreshError)
        assertFalse(vm.state.value.refreshing)
        assertEquals(3, vm.state.value.rows.size)
        vm.refreshErrorShown()
        assertFalse(vm.state.value.refreshError)
    }

    @Test
    fun `phan hoi cu ve muon khong de ket qua moi`() = runTest {
        val vm = ReceivablesViewModel(api)
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.refresh()
        advanceUntilIdle()
        // Học viên 1 vừa hết nợ rồi quay lại mục Công nợ.
        api.gate = null
        api.debtors = api.debtors.drop(1)
        vm.refresh()
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("s2", "s3"), vm.state.value.rows.map { it.studentId })

        api.debtors = (1..150).map { debtor(it, days = if (it == 150) 1 else 0) }
        vm.refresh()
        advanceUntilIdle()
        val more = CompletableDeferred<Unit>()
        api.gate = more
        vm.loadMore()
        advanceUntilIdle()
        api.gate = null
        vm.select(DebtChip.Overdue)
        more.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("s150"), vm.state.value.rows.map { it.studentId })
        assertFalse(vm.state.value.loadingMore)
    }
}
