package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.GradeRef
import vn.dayhoc.app.core.notifications.NotificationTarget

/** L11: danh sách con lưu trên máy để vào được tab Con khi mất mạng; mở con, đầu điểm của tin "có điểm mới". */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFamilyTest {
    private val api = FakeParentApi()
    private val json = MemoryJsonCache()
    private val now = Instant.parse("2026-12-16T12:00:00Z")
    private val cache = FamilyCache(json) { now }
    private val ref = GradeRef("c1", "Toán 9A", "g1")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ParentViewModel(api, MutableStateFlow(null), { now }, VN, cache)
    private fun kids(vararg ids: String) { api.students = { FamilyStudentListDto(ids.map { child(it) }) } }
    private fun gradeOf(id: String) = NotificationTarget.Child(listOf(id), "Con $id", grade = ref)

    @Test
    fun `L11 mo app khi mat mang van vao duoc tab Con, co mang lai thi tai lai`() = runTest {
        kids("a", "b")
        vm(); advanceUntilIdle()
        api.students = { throw ApiError.Network }
        api.attendance = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        assertEquals(listOf("a", "b"), vm.state.value.children.map { it.id })
        assertEquals("a", vm.state.value.selectedId)
        assertTrue(vm.state.value.offline && vm.state.value.weekFailed)
        kids("a", "b")
        api.attendance = { week(it) }
        vm.refreshChildren(); advanceUntilIdle()
        assertFalse(vm.state.value.offline || vm.state.value.weekFailed)
        assertEquals(7, vm.state.value.week!!.days.size)
    }

    @Test
    fun `chua co ban luu, hoac may chu tu choi, thi khong vao bang ban luu`() = runTest {
        api.students = { throw ApiError.Network }
        assertEquals(ParentPhase.Failed, vm().also { advanceUntilIdle() }.state.value.phase)
        kids("a")
        vm(); advanceUntilIdle()
        cache.saveGrades("u1", "a", FamilyGradesDto(listOf(gradeClass("c1"))))
        // 403: bỏ hết bản lưu của người này.
        api.students = { throw ApiError.Http("FORBIDDEN", 403) }
        assertEquals(ParentPhase.Failed, vm().also { advanceUntilIdle() }.state.value.phase)
        assertNull(cache.children())
        assertNull(cache.grades("a"))
    }

    @Test
    fun `A11 con khong con trong danh sach thi xoa diem da luu cua con do`() = runTest {
        kids("a", "b")
        val vm = vm()
        advanceUntilIdle()
        for (id in listOf("a", "b")) cache.saveGrades("u1", id, FamilyGradesDto(listOf(gradeClass("c-$id"))))
        kids("b")
        vm.refreshChildren(); advanceUntilIdle()
        assertNull(cache.grades("a"))
        assertEquals("c-b", cache.grades("b")!!.data.classes.single().classId)
        assertEquals(listOf("b"), cache.children()!!.map { it.id })
    }

    @Test
    fun `mang cham qua 5 giay thi hien ban luu, ban moi ve khong nhay tuan dang xem`() = runTest {
        kids("a", "b")
        vm(); advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        val slow = object : ParentApi by api {
            override suspend fun students(): FamilyStudentListDto {
                gate.await()
                return FamilyStudentListDto(listOf(child("a"), child("b"), child("c")))
            }
        }
        val vm = ParentViewModel(slow, MutableStateFlow(null), { now }, VN, cache)
        advanceTimeBy(ApiError.CACHE_WAIT_MS - 1)
        assertEquals(ParentPhase.Loading, vm.state.value.phase)
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        vm.select("b"); advanceUntilIdle()
        val weeks = api.calls.count { it == "attendance:b" }
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(3, vm.state.value.children.size)
        assertEquals("b", vm.state.value.selectedId)
        assertEquals(weeks, api.calls.count { it == "attendance:b" })
    }

    @Test
    fun `L17 tin co diem moi chon dung con roi moi mo diem, mot lan`() = runTest {
        kids("a", "b")
        val vm = vm()
        advanceUntilIdle()
        vm.openChild(gradeOf("b"))
        assertNull(vm.state.value.openGrade)
        advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
        assertEquals(ref, vm.state.value.openGrade)
        vm.gradeOpened()
        vm.refreshChildren(); advanceUntilIdle()
        assertNull(vm.state.value.openGrade)
    }

    @Test
    fun `A11 tin cua con da bi go thi bao, khong mo diem`() = runTest {
        kids("a")
        val vm = vm()
        advanceUntilIdle()
        vm.openChild(gradeOf("x")); advanceUntilIdle()
        assertNull(vm.state.value.openGrade)
        assertEquals(Gone.Child("Con x"), vm.state.value.gone)
        assertEquals("a", vm.state.value.selectedId)
    }

    @Test
    fun `cham tin luc mat mang, con co trong ban luu thi mo, con moi them thi cho co mang`() = runTest {
        kids("a", "b")
        vm(); advanceUntilIdle()
        api.students = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        vm.openChild(gradeOf("b")); advanceUntilIdle()
        assertEquals(ref, vm.state.value.openGrade)
        vm.gradeOpened()
        vm.openChild(gradeOf("moi")); advanceUntilIdle()
        assertNull(vm.state.value.openGrade)
        assertNull("chưa chắc con đã bị gỡ", vm.state.value.gone)
        kids("a", "b", "moi")
        vm.refreshChildren(); advanceUntilIdle()
        assertEquals("moi", vm.state.value.selectedId)
        assertEquals(ref, vm.state.value.openGrade)
    }
}
