package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
import vn.dayhoc.app.teacher.classes.DunningSwitch

/** V23: công tắc nhắc nợ của một em ở T11d. */
@OptIn(ExperimentalCoroutinesApi::class)
class StudentDebtDunningTest {
    private val api = FakeReceivablesApi()
    private val online = MutableStateFlow(true)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        val d = debt(classes = listOf("Toán 9A", "Lý 9"))
        api.debt = d.copy(enrollments = d.enrollments.map { it.copy(dunningEnabled = true) })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = StudentDebtViewModel(api, "s1", MemoryAttempts(), { OWNER }, TestClock(), online).also { it.refresh() }

    @Test
    fun `tat goi lan luot tung lop, bam hai lan chi gui mot luot`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.setDunning(false)
        vm.setDunning(false)
        assertTrue(vm.state.value.dunning.busy)
        advanceUntilIdle()
        assertEquals(listOf("e-Toán 9A" to false, "e-Lý 9" to false), api.dunningCalls)
        assertEquals(DebtNotice.DunningChanged(false), vm.state.value.notice)
        assertEquals(DunningSwitch(), vm.state.value.dunning)
        assertFalse(vm.state.value.debt!!.dunningEnabled)
    }

    @Test
    fun `mot lop loi thi neu lop do, thu lai chi goi lop loi`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.dunningErrors["e-Lý 9"] = ApiError.Http("INTERNAL", 500)
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(listOf("Lý 9"), vm.state.value.dunning.unsaved.map { it.className })
        assertTrue("công tắc theo server", vm.state.value.debt!!.dunningEnabled)
        assertNull(vm.state.value.notice)
        api.dunningErrors.clear()
        api.dunningCalls.clear()
        vm.setDunning(vm.state.value.dunning.on)
        advanceUntilIdle()
        assertEquals(listOf("e-Lý 9" to false), api.dunningCalls)
        assertEquals(DebtNotice.DunningChanged(false), vm.state.value.notice)
        assertTrue(vm.state.value.dunning.unsaved.isEmpty())
    }

    @Test
    fun `mat mang thi dung, tai lai roi moi noi`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.dunningErrors["e-Toán 9A"] = ApiError.Network
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(listOf("e-Toán 9A" to false), api.dunningCalls)
        assertEquals(DebtNotice.DunningFailed, vm.state.value.notice)
        assertFalse(vm.state.value.dunning.busy)
    }

    @Test
    fun `tai lai cung loi thi khoa toi khi tai duoc`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.dunningErrors["e-Lý 9"] = ApiError.Timeout
        vm.setDunning(false)
        api.fail = ApiError.Network
        advanceUntilIdle()
        assertTrue(vm.state.value.dunning.unknown)
        assertFalse("không báo hai lần", vm.state.value.refreshError)
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(2, api.dunningCalls.size)
        // Mất phản hồi nhưng server đã lưu: tải lại thấy đủ thì là xong.
        api.debt = api.debt.copy(dunningEnabled = false, enrollments = api.debt.enrollments.map { it.copy(dunningEnabled = false) })
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals(DunningSwitch(), vm.state.value.dunning)
        assertEquals(DebtNotice.DunningChanged(false), vm.state.value.notice)
    }

    @Test
    fun `moi lop da luu ma tai lai loi thi van la xong`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.setDunning(false)
        api.fail = ApiError.Network
        advanceUntilIdle()
        assertEquals(DebtNotice.DunningChanged(false), vm.state.value.notice)
        assertFalse(vm.state.value.debt!!.dunningEnabled)
        assertFalse(vm.state.value.dunning.busy)
    }

    @Test
    fun `em vua roi mot lop thi bo lop do khoi ket qua`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.dunningErrors["e-Lý 9"] = ApiError.Http(ApiError.CONFLICT_STALE, 409)
        api.dunningGate = CompletableDeferred()
        vm.setDunning(false)
        testScheduler.runCurrent()
        api.debt = api.debt.copy(enrollments = api.debt.enrollments.filter { it.className != "Lý 9" })
        api.dunningGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(DebtNotice.DunningChanged(false), vm.state.value.notice)
        assertTrue(vm.state.value.dunning.unsaved.isEmpty())
    }

    /** Lớp lưu trữ trả 409 mà vẫn còn trong danh sách: không nói là đã tắt khi server vẫn nhắc. */
    @Test
    fun `lop 409 van con bat thi khong bao da tat`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.dunningErrors["e-Lý 9"] = ApiError.Http(ApiError.CONFLICT_STALE, 409)
        vm.setDunning(false)
        advanceUntilIdle()
        assertTrue(vm.state.value.debt!!.dunningEnabled)
        assertEquals(DebtNotice.DunningFailed, vm.state.value.notice)
    }

    @Test
    fun `luot tai cu ve muon khong tra cong tac ve nhu truoc`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.refresh()
        testScheduler.runCurrent()
        api.gate = null
        vm.setDunning(false)
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.debt!!.dunningEnabled)
    }

    @Test
    fun `mat mang san thi khong gui`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        online.value = false
        vm.setDunning(false)
        advanceUntilIdle()
        assertTrue(api.dunningCalls.isEmpty())
    }

    @Test
    fun `dang cho chuyen lop thi khoa cong tac, khong hoi duoc thi giu nhu cu`() = runTest {
        var on: () -> String? = { "2026-12-28" }
        val vm = StudentDebtViewModel(api, "s1", MemoryAttempts(), { OWNER }, TestClock(), online, transferOn = { on() })
        vm.refresh()
        advanceUntilIdle()
        assertEquals("2026-12-28", vm.state.value.transferOn)
        vm.setDunning(false)
        advanceUntilIdle()
        assertTrue(api.dunningCalls.isEmpty())
        on = { throw ApiError.Network }
        vm.refresh()
        advanceUntilIdle()
        assertEquals("2026-12-28", vm.state.value.transferOn)
        on = { null }
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.state.value.transferOn)
    }
}
