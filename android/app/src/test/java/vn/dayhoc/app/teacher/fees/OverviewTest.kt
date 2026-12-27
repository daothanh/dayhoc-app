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
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.designsystem.nearest
import vn.dayhoc.app.core.network.ApiError

/** T12, T12b: luật và ViewModel với API giả, cùng ca với `OverviewTests` bên iOS. */
class OverviewRulesTest {
    private fun kỳ(status: String = "drafting", draft: Int = 0, issued: Int = 0, void: Int = 0) =
        period(status, draft, issued).copy(voidCount = void)

    @Test
    fun `AC-6 nhan Phai thu theo ky`() {
        // a, b: không có kỳ; server cũ bỏ qua tham số month thì kỳ khác tháng cũng coi như không có.
        assertEquals(Billed.None, billedOf("2026-11", 0, emptyList()))
        assertEquals(Billed.None, billedOf("2026-10", 0, listOf(kỳ(draft = 3))))
        // c, d
        assertEquals(Billed.Unsent("p1"), billedOf("2026-11", 0, listOf(kỳ(draft = 3))))
        assertEquals(Billed.Amount(2_000_000, "p1", hasDrafts = true), billedOf("2026-11", 2_000_000, listOf(kỳ(draft = 3, issued = 2))))
        // e, f
        assertEquals(Billed.Amount(0, "p1"), billedOf("2026-11", 0, listOf(kỳ(issued = 2))))
        assertEquals(Billed.Amount(0, "p1"), billedOf("2026-11", 0, listOf(kỳ("closed", void = 1))))
        // g: không đoán nhãn, không chạm được.
        assertEquals(Billed.Amount(5, null), billedOf("2026-11", 5, null))
        // h: kỳ đã chốt còn nháp 0 đ.
        assertEquals(Billed.Amount(7, "p1"), billedOf("2026-11", 7, listOf(kỳ("closed", draft = 1, issued = 2))))
        assertEquals(Billed.Amount(0, "p1"), billedOf("2026-11", 0, listOf(kỳ("closed", draft = 1))))
        // Kỳ không có hóa đơn nào, kể cả đã chốt.
        assertEquals(Billed.None, billedOf("2026-11", 0, listOf(kỳ())))
        assertEquals(Billed.None, billedOf("2026-11", 0, listOf(kỳ("closed"))))
    }

    @Test
    fun `thang va chuyen can`() {
        assertEquals("2025-12", shiftMonth("2026-01", -1))
        assertEquals("2027-01", shiftMonth("2026-12", 1))
        assertEquals("9/2026", monthLabel("2026-09"))
        assertEquals("92", percentText(92.0))
        assertEquals("90,5", percentText(90.5))
        assertEquals("0", percentText(0.0))
    }

    @Test
    fun `cot bieu do cao theo so lon nhat, tien nho van thay, 0 dong khong co cot`() {
        assertEquals(listOf(0f, 1f, 0.5f, 0f), barFractions(listOf(0, 200, 100, -5)))
        assertEquals(listOf(0f, 0f), barFractions(listOf(0, 0)))
    }

    @Test
    fun `cham chon cot gan nhat, re ra ngoai giu cot ngoai cung`() {
        assertEquals(listOf(0, 0, 6, 11, 11), listOf(-9f, 0f, 60f, 119f, 500f).map { nearest(it, 120, 12) })
    }

    @Test
    fun `gia tri la cua server van doc duoc`() {
        val json = Json { ignoreUnknownKeys = true }
        val e = json.decodeFromString<RevenueEntryDto>(
            """{"id":"e1","kind":"refund","paymentId":"p","invoiceId":"i","invoiceCode":null,"studentId":"s","studentName":"Học viên Một","method":"momo","entryDate":"2026-11-28","amount":5,"new":1}""",
        )
        assertFalse(e.reversal)
        assertTrue(e.copy(kind = "reversal").reversal)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OverviewViewModelTest {
    private val api = FakeReportsApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val OverviewViewModel.s get() = state.value

    private fun TestScope.vm() = OverviewViewModel(api).also {
        it.refresh()
        advanceUntilIdle()
    }

    @Test
    fun `AC-7 thang dau la thang server tra, khong tien qua thang do`() = runTest {
        val vm = OverviewViewModel(api)
        assertNull(vm.s.month)
        assertFalse(vm.s.canGoBack)
        val gate = CompletableDeferred<Unit>().also { api.gates[null] = it }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf("overview:null", "class:null", "chart:null"), api.calls)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("2031-05", vm.s.month)
        assertEquals("period:2031-05", api.calls.last())
        assertFalse(vm.s.canGoForward)
        vm.next()
        advanceUntilIdle()
        assertEquals("2031-05", vm.s.month)

        vm.previous()
        advanceUntilIdle()
        assertEquals("2031-04", vm.s.month)
        assertTrue(vm.s.canGoForward)
        vm.next()
        assertFalse(vm.s.canGoForward)
    }

    @Test
    fun `qua nua dem cuoi thang, lam moi thi thang dang xem giu nguyen, tien duoc them mot thang`() = runTest {
        val vm = vm()
        api.now = "2031-06"
        vm.refresh()
        advanceUntilIdle()
        assertEquals("2031-05", vm.s.month)
        assertTrue(vm.s.canGoForward)
        assertEquals(api.collected("2031-05"), vm.s.numbers.data!!.collected)
    }

    @Test
    fun `sang thang giua ba lenh dau thi moi khoi van cung mot thang`() = runTest {
        api.classNow = "2031-06"
        val gate = CompletableDeferred<Unit>().also { api.gates[null] = it }
        val vm = vm()
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue("class:null" in api.calls)
        assertEquals("2031-05", vm.s.month)
        assertEquals("class:2031-05", api.calls.last { it.startsWith("class") })
        assertEquals("Lớp 2031-05", vm.s.classes.data!!.first().className)
    }

    @Test
    fun `AC-3 doi thang chi doi so theo thang, cong no va bieu do giu nguyen`() = runTest {
        val vm = vm()
        vm.pick("2031-01")
        val chart = vm.s.chart.data
        vm.previous()
        assertNull(vm.s.picked)
        assertNull(vm.s.numbers.data)
        assertNull(vm.s.classes.data)
        assertEquals(NowNumbers(9_150_000, 46), vm.s.now)
        advanceUntilIdle()
        assertEquals(NowNumbers(9_150_000, 46), vm.s.now)
        assertEquals(api.collected("2031-04"), vm.s.numbers.data!!.collected)
        assertEquals(chart, vm.s.chart.data)
        assertEquals(1, api.calls.count { it.startsWith("chart") })
    }

    @Test
    fun `AC-8 chuyen nhanh ba thang, tra loi cu ve muon thi bo`() = runTest {
        val vm = vm()
        val april = CompletableDeferred<Unit>().also { api.gates["2031-04"] = it }
        val march = CompletableDeferred<Unit>().also { api.gates["2031-03"] = it }
        vm.previous()
        advanceUntilIdle()
        vm.previous()
        advanceUntilIdle()
        vm.previous()
        advanceUntilIdle()
        assertEquals("2031-02", vm.s.month)
        march.complete(Unit)
        april.complete(Unit)
        advanceUntilIdle()
        assertEquals(api.collected("2031-02"), vm.s.numbers.data!!.collected)
        assertEquals("Lớp 2031-02", vm.s.classes.data!!.first().className)
    }

    @Test
    fun `AC-9 loi mot khoi thi khoi kia van hien, thu lai chi tai khoi loi`() = runTest {
        api.fail = { if (it.startsWith("class")) ApiError.Http("X", 500) else null }
        val vm = vm()
        assertTrue(vm.s.classes.failed)
        assertNotNull(vm.s.numbers.data)
        assertNotNull(vm.s.chart.data)
        assertFalse(vm.s.dead)
        assertFalse(vm.s.refreshError)
        api.fail = { null }
        api.calls.clear()
        vm.retryClasses()
        advanceUntilIdle()
        assertEquals(listOf("class:2031-05"), api.calls)
        assertFalse(vm.s.classes.failed)

        api.fail = { if (it.startsWith("overview") || it.startsWith("chart")) ApiError.Http("X", 500) else null }
        val other = vm()
        assertEquals("2031-05", other.s.month)
        assertTrue(other.s.numbers.failed)
        assertNull(other.s.now)
        api.fail = { null }
        api.calls.clear()
        other.retryNumbers()
        advanceUntilIdle()
        assertEquals(setOf("overview:2031-05", "period:2031-05"), api.calls.toSet())
        other.retryChart()
        advanceUntilIdle()
        assertEquals("chart:null", api.calls.last())
    }

    @Test
    fun `AC-6g lenh lay ky loi thi van co so, khong bao loi`() = runTest {
        api.fail = { if (it.startsWith("period")) ApiError.Http("X", 500) else null }
        val vm = vm()
        assertEquals(Billed.Amount(api.billed("2031-05"), null), vm.s.numbers.data!!.billed)
        assertFalse(vm.s.refreshError)
    }

    @Test
    fun `AC-6b hasData false van hien lop 0 dong kem chuyen can`() = runTest {
        val json = Json { ignoreUnknownKeys = true }
        val report = json.decodeFromString<MonthOverviewDto>(
            """{"month":"2031-05","billedAmount":0,"collectedAmount":0,"outstandingAmount":0,"activeStudentCount":3,"hasData":false}""",
        )
        val rows = json.decodeFromString<RevenueByClassDto>(
            """{"month":"2031-05","collectedAmount":0,"items":[{"classId":"c1","className":"Lớp Mẫu","archived":false,"collectedAmount":0,"attendancePercent":90.5}]}""",
        ).items
        api.classes = rows
        val vm = OverviewViewModel(object : ReportsApi by api {
            override suspend fun monthOverview(month: String?) = report
        })
        vm.refresh()
        advanceUntilIdle()
        assertEquals(rows, vm.s.classes.data)
        assertEquals(MonthNumbers(Billed.None, 0), vm.s.numbers.data)
    }

    @Test
    fun `cho ca lenh lay ky roi moi hien Phai thu`() = runTest {
        val gate = CompletableDeferred<Unit>().also { api.periodGate = it }
        val vm = vm()
        assertNull(vm.s.numbers.data)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(Billed.None, vm.s.numbers.data!!.billed)
    }

    @Test
    fun `mat mang chua co so nao, hoac server loi ca ba`() = runTest {
        api.fail = { ApiError.Network }
        val vm = vm()
        assertTrue(vm.s.dead)
        assertTrue(vm.s.offline)
        api.fail = { ApiError.Http("X", 503) }
        vm.refresh()
        assertFalse(vm.s.dead)
        advanceUntilIdle()
        assertTrue(vm.s.dead)
        assertFalse(vm.s.offline)
        api.fail = { null }
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.dead)
        assertEquals("2031-05", vm.s.month)
    }

    @Test
    fun `mat mang sau khi co so thi giu so va bao mot lan`() = runTest {
        val vm = vm()
        val before = vm.s
        api.fail = { ApiError.Network }
        vm.pull()
        assertTrue(vm.s.refreshing)
        advanceUntilIdle()
        assertFalse(vm.s.refreshing)
        assertTrue(vm.s.refreshError)
        assertEquals(before.numbers.data, vm.s.numbers.data)
        assertEquals(before.classes.data, vm.s.classes.data)
        assertEquals(before.chart.data, vm.s.chart.data)
        assertFalse(vm.s.numbers.failed)
        vm.refreshErrorShown()
        assertFalse(vm.s.refreshError)
    }

    @Test
    fun `lam moi lai thi xoa bao loi cu, loi lan nua van bao`() = runTest {
        val vm = vm()
        api.fail = { ApiError.Network }
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.refreshError)
        api.fail = { null }
        vm.refresh()
        assertFalse(vm.s.refreshError)
        advanceUntilIdle()
        assertFalse(vm.s.refreshError)
        api.fail = { ApiError.Network }
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.refreshError)
    }

    @Test
    fun `doi thang luc mat mang chi mat hai o theo thang va Theo lop`() = runTest {
        val vm = vm()
        api.fail = { ApiError.Network }
        vm.previous()
        advanceUntilIdle()
        assertTrue(vm.s.numbers.failed)
        assertTrue(vm.s.classes.failed)
        assertNotNull(vm.s.now)
        assertNotNull(vm.s.chart.data)
        assertFalse(vm.s.dead)
        assertFalse(vm.s.refreshError)
    }

    @Test
    fun `doi thang giua luc keo lam moi thi vong xoay van tat`() = runTest {
        val vm = vm()
        val gate = CompletableDeferred<Unit>().also { api.gates["2031-05"] = it }
        vm.pull()
        advanceUntilIdle()
        vm.previous()
        advanceUntilIdle()
        assertFalse(vm.s.refreshing)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(api.collected("2031-04"), vm.s.numbers.data!!.collected)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RevenueListViewModelTest {
    private var total = 45
    private var amount = 45_000L
    private var shift = 0
    private var fail: ApiError? = null
    private val pages = mutableListOf<Int>()
    /** Chạy trước khi trả mỗi trang. */
    private var onPage: () -> Unit = {}

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = RevenueListViewModel { page ->
        pages += page
        onPage()
        fail?.let { throw it }
        val from = (page - 1) * ReportsApi.PAGE_SIZE - shift
        RevenueEntryPage((from until minOf(from + ReportsApi.PAGE_SIZE, total)).filter { it >= -shift }.map { entry("e$it") }, total, page, amount)
    }

    private val RevenueListViewModel.s get() = state.value

    @Test
    fun `tai trang dau, xem them, bam hai lan chi mot`() = runTest {
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(20, vm.s.entries.size)
        assertEquals(45, vm.s.total)
        assertEquals(45_000L, vm.s.totalAmount)
        assertTrue(vm.s.hasMore)
        vm.more()
        vm.more()
        advanceUntilIdle()
        vm.more()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), pages)
        assertEquals(45, vm.s.entries.size)
        assertFalse(vm.s.hasMore)
        // Mở hóa đơn rồi quay về: tải lại đủ ba trang để giữ chỗ đang đọc.
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 1, 2, 3), pages)
        assertEquals(45, vm.s.entries.size)
    }

    @Test
    fun `may khac vua ghi thu thi tai lai tu dau, khong trung khong sot`() = runTest {
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        shift = 1
        total = 45
        amount = 46_000
        vm.more()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 2), pages)
        assertEquals("e-1", vm.s.entries.first().id)
        assertEquals(40, vm.s.entries.map { it.id }.toSet().size)
        assertEquals(46_000L, vm.s.totalAmount)
        assertFalse(vm.s.loadingMore)
    }

    @Test
    fun `loi trang dau, loi trang sau, lam moi loi`() = runTest {
        fail = ApiError.Network
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ApiError.Network, vm.s.error)
        assertNull(vm.s.totalAmount)
        fail = null
        vm.refresh()
        assertNull(vm.s.error)
        advanceUntilIdle()
        fail = ApiError.Http("X", 500)
        vm.more()
        advanceUntilIdle()
        assertTrue(vm.s.moreFailed)
        assertEquals(20, vm.s.entries.size)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.refreshError)
        assertNull(vm.s.error)
        assertEquals(20, vm.s.entries.size)
        fail = null
        vm.more()
        advanceUntilIdle()
        assertEquals(40, vm.s.entries.size)
        assertFalse(vm.s.moreFailed)
    }

    @Test
    fun `lam moi lai thi xoa bao loi cu, loi lan nua van bao`() = runTest {
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        repeat(2) {
            fail = ApiError.Network
            vm.refresh()
            assertFalse(vm.s.refreshError)
            advanceUntilIdle()
            assertTrue(vm.s.refreshError)
        }
        fail = null
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.refreshError)
    }

    @Test
    fun `dang tai lai nhieu trang ma so doi thi doc lai tu dau, toi da mot lan`() = runTest {
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        vm.more()
        advanceUntilIdle()
        pages.clear()
        onPage = { if (pages.size == 2) { shift = 1; amount += 1_000 } }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 2), pages)
        assertEquals("e-1", vm.s.entries.first().id)
        assertEquals(40, vm.s.entries.size)

        // Số đổi liên tục thì vẫn dừng.
        pages.clear()
        onPage = { amount += 1_000 }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 2), pages)
        assertEquals(amount, vm.s.totalAmount)
    }

    @Test
    fun `thang khong co khoan thu`() = runTest {
        total = 0
        amount = 0
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(0L, vm.s.totalAmount)
        assertTrue(vm.s.entries.isEmpty())
        assertFalse(vm.s.hasMore)
    }
}
