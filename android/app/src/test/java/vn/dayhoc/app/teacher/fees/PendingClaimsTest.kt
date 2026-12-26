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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

private fun row(n: Int) = PendingClaimDto("c$n", "i$n", 100_000L * n, "2026-12-05T01:05:00Z", "2026-10-01", "Học viên $n")

/** Mới trước như server: c[n]…c1. */
private fun rows(n: Int) = (n downTo 1).map(::row)

/** T11: mục "Phụ huynh báo đã chuyển". iOS dùng cùng ca. */
class PendingClaimRulesTest {
    @Test
    fun `gio bao theo mui gio tenant, khac nam nay thi them nam`() {
        assertEquals("08:05 05/12", claimedAt("2026-12-05T01:05:00Z", LocalDate.of(2026, 12, 7), VN))
        assertEquals("08:05 05/12/2026", claimedAt("2026-12-05T01:05:00Z", LocalDate.of(2027, 1, 2), VN))
        // 23:30 31/12 UTC = 06:30 01/01 giờ Việt Nam.
        assertEquals("06:30 01/01", claimedAt("2026-12-31T23:30:00Z", LocalDate.of(2027, 1, 2), VN))
        assertNull(claimedAt("sai", LocalDate.of(2027, 1, 2), VN))
    }

    @Test
    fun `tren ba dong thi gop`() {
        assertEquals(3, visibleClaims(rows(3), expanded = false).size)
        assertEquals(listOf("c5", "c4", "c3"), visibleClaims(rows(5), expanded = false).map { it.id })
        assertEquals(5, visibleClaims(rows(5), expanded = true).size)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PendingClaimsViewModelTest {
    private val api = FakeTransferClaimApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open() = PendingClaimsViewModel(api).also {
        it.refresh()
        advanceUntilIdle()
    }

    private fun ids(vm: PendingClaimsViewModel) = vm.state.value.items?.map { it.id }

    @Test
    fun `khong co lan nao, hai lan, bao lau nhat len truoc`() = runTest {
        assertEquals(emptyList<String>(), ids(open()))
        api.pending = rows(2)
        assertEquals(listOf("c1", "c2"), ids(open()))
    }

    @Test
    fun `101 lan bao thi tai du trang`() = runTest {
        api.pending = rows(101)
        val vm = open()
        assertEquals(listOf(1, 2), api.pendingPages)
        assertEquals((1..101).map { "c$it" }, ids(vm))
    }

    @Test
    fun `danh sach doi giua hai trang thi tai lai tu dau dung mot lan`() = runTest {
        api.pending = rows(101)
        // Báo thêm lúc đang tải: trang 2 trùng một dòng và thiếu dòng mới nhất.
        api.afterPage = { if (api.pendingPages.size == 1) api.pending = rows(102) }
        assertEquals((1..102).map { "c$it" }, ids(open()))
        assertEquals(listOf(1, 2, 1, 2), api.pendingPages)

        // Đổi liên tục thì dừng ở lần hai.
        api.pendingPages.clear()
        var n = 102
        api.afterPage = { api.pending = rows(++n) }
        open()
        assertEquals(listOf(1, 2, 1, 2), api.pendingPages)
    }

    @Test
    fun `tai loi thi bao trong muc, thu lai duoc`() = runTest {
        api.fail = ApiError.Network
        val vm = open()
        assertTrue(vm.state.value.failed)
        api.fail = null
        api.pending = rows(1)
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertEquals(listOf("c1"), ids(vm))
    }

    @Test
    fun `lam moi loi thi giu danh sach va bao mot lan`() = runTest {
        api.pending = rows(2)
        val vm = open()
        api.fail = ApiError.Timeout
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, vm.state.value.items?.size)
        assertFalse(vm.state.value.failed)
        assertTrue(vm.state.value.refreshError)
        vm.refreshErrorShown()
        assertFalse(vm.state.value.refreshError)
    }

    @Test
    fun `luot tai cu ve muon khong ghi de so moi`() = runTest {
        api.pending = rows(2)
        val vm = open()
        val old = CompletableDeferred<Unit>()
        api.gate = old
        vm.refresh()
        advanceUntilIdle()
        api.gate = null
        api.pending = rows(1)
        vm.refresh()
        advanceUntilIdle()
        old.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("c1"), ids(vm))
    }
}
