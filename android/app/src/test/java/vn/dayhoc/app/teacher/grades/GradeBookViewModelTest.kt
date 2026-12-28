package vn.dayhoc.app.teacher.grades

import java.net.UnknownHostException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import vn.dayhoc.app.R
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.teacher.attendance.OutboxOwner

private val T0 = Instant.parse("2026-11-12T12:40:00Z")

@OptIn(ExperimentalCoroutinesApi::class)
class GradeBookViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeGradesApi(listOf(gradeItem("g2"), gradeItem("g1")))
    private val cache = MemoryJsonCache().apply { now = T0.toEpochMilli() }

    private fun book(classId: String = "c1", tenant: String = "t1") = GradeBookViewModel(api, classId, cache, { OutboxOwner("u1", tenant) }) { T0 }

    @Test
    fun `tai xong giu thu tu cua may chu`() = runTest {
        val vm = book()
        assertNull(vm.state.value.items)
        assertTrue(vm.state.value.loading)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf("g2", "g1"), vm.state.value.items!!.map { it.id })
        assertFalse(vm.state.value.loading || vm.state.value.failed || vm.state.value.offline || vm.state.value.stale)
    }

    @Test
    fun `lop chua co dau diem la danh sach rong, khong phai loi`() = runTest {
        api.items = emptyList()
        val vm = book()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(emptyList<GradeItemDto>(), vm.state.value.items)
        assertFalse(vm.state.value.failed)
    }

    @Test
    fun `mat mang co ban luu thi xem ban luu kem gio tai, chi cua dung lop va dung vai tro`() = runTest {
        book().refresh()
        advanceUntilIdle()
        api.onList = { throw UnknownHostException() }
        val again = book()
        again.refresh()
        advanceUntilIdle()
        val s = again.state.value
        assertEquals(listOf("g2", "g1"), s.items!!.map { it.id })
        assertTrue(s.offline)
        assertEquals(T0, s.loadedAt)

        listOf(book(classId = "c2"), book(tenant = "t2")).forEach { other ->
            other.refresh()
            advanceUntilIdle()
            assertNull(other.state.value.items)
            assertTrue(other.state.value.failed && other.state.value.offline)
        }
    }

    @Test
    fun `mat mang khi dang xem thi giu danh sach, co mang lai thi tai moi`() = runTest {
        val vm = book()
        vm.refresh()
        advanceUntilIdle()
        api.onList = { throw UnknownHostException() }
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.offline)
        assertEquals(2, vm.state.value.items!!.size)
        api.onList = {}
        api.items = listOf(gradeItem("g3"))
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.offline)
        assertEquals("g3", vm.state.value.items!!.single().id)
    }

    @Test
    fun `may chu loi chua co ban luu thi bao loi, co ban luu thi hien ban cu`() = runTest {
        api.onList = { throw httpError(500, "INTERNAL_ERROR") }
        val vm = book()
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertFalse(vm.state.value.offline)
        api.onList = {}
        vm.refresh()
        advanceUntilIdle()
        api.onList = { throw httpError(503, "SERVICE_UNAVAILABLE") }
        val again = book()
        again.refresh()
        advanceUntilIdle()
        assertTrue(again.state.value.stale)
        assertFalse(again.state.value.offline || again.state.value.failed)
    }

    @Test
    fun `bi tu choi thi khong hien ban luu`() = runTest {
        book().refresh()
        advanceUntilIdle()
        api.onList = { throw httpError(404, "NOT_FOUND") }
        val vm = book()
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.items)
    }

    @Test
    fun `mang cham qua 5 giay thi hien ban luu trong luc cho`() = runTest {
        book().refresh()
        advanceUntilIdle()
        api.onList = { awaitCancellation() }
        val vm = book()
        vm.refresh()
        advanceTimeBy(4_900)
        assertNull(vm.state.value.items)
        advanceTimeBy(200)
        assertEquals(2, vm.state.value.items!!.size)
        assertTrue(vm.state.value.stale && vm.state.value.loading)
        // Cho lượt đang chờ dừng hẳn.
        api.onList = {}
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.stale)
    }

    @Test
    fun `ket qua tai truoc khi luu dau diem khong ghi de ban moi`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.onList = { gate.await() }
        val vm = book()
        vm.refresh()
        advanceTimeBy(10)
        api.onList = {}
        api.items = listOf(gradeItem("moi"))
        vm.refresh()
        advanceUntilIdle()
        api.items = listOf(gradeItem("cu"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("moi", vm.state.value.items!!.single().id)
        assertEquals(2, api.listCalls)
    }

    @Test
    fun `dong form thi bao mot lan va con sau khi tai lai`() = runTest {
        val vm = book()
        vm.formClosed(GradeFormDone.Saved)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(R.string.grade_form_saved, vm.state.value.snack!!.res)
        vm.snackShown()
        assertNull(vm.state.value.snack)
        vm.formClosed(GradeFormDone.Deleted)
        assertEquals(R.string.grade_form_deleted, vm.state.value.snack!!.res)
    }
}
