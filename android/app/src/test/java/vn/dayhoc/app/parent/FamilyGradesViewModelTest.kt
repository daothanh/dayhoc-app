package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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

@OptIn(ExperimentalCoroutinesApi::class)
class FamilyGradesViewModelTest {
    private val api = FakeParentApi()
    private val json = MemoryJsonCache()
    private var now = Instant.parse("2026-11-12T12:40:00Z")
    private val cache = FamilyCache(json) { now }
    private val errors = mutableListOf<ApiError>()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = FamilyGradesViewModel(api, cache, errors::add) { now }
    private fun answer(vararg classes: FamilyGradeClassDto): suspend (String) -> FamilyGradesDto = { FamilyGradesDto(classes.toList()) }
    private fun ids(vm: FamilyGradesViewModel) = vm.state.value.classes?.map { it.classId }

    @Test
    fun `A5 tai xong hien dung so may chu tra`() = runTest {
        api.grades = answer(gradeClass("c1", average = 6.3))
        val vm = vm()
        vm.show("a")
        assertTrue(vm.state.value.loading)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("a", s.studentId)
        assertEquals(6.3, s.classes!!.single().average!!, 0.0)
        assertEquals(now, s.loadedAt)
        assertFalse(s.loading || s.failed || s.offline || s.stale)
    }

    @Test
    fun `khong co lop nao thi danh sach rong, khong phai loi`() = runTest {
        api.grades = answer()
        val vm = vm()
        vm.show("a"); advanceUntilIdle()
        assertEquals(emptyList<String>(), ids(vm))
        assertFalse(vm.state.value.failed)
    }

    @Test
    fun `loi may chu, mat mang khi chua co ban luu roi thu lai duoc`() = runTest {
        val vm = vm()
        api.grades = { throw ApiError.Http("INTERNAL", 500) }
        vm.show("a"); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertFalse(vm.state.value.offline)
        api.grades = { throw ApiError.Network }
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.failed && vm.state.value.offline)
        api.grades = answer(gradeClass("c1"))
        vm.refresh(); advanceUntilIdle()
        assertEquals(listOf("c1"), ids(vm))
        assertFalse(vm.state.value.failed || vm.state.value.offline)
    }

    /** L11, H04: app mới mở, mất mạng, có bản lưu. */
    @Test
    fun `L11 mat mang thi xem ban luu kem gio tai`() = runTest {
        api.grades = answer(gradeClass("c1", "archived", 8.2, listOf(grade("g1", comment = "Tốt"))))
        vm().also { it.show("a") }
        advanceUntilIdle()
        val saved = now
        now = now.plusSeconds(3600)
        api.grades = { throw ApiError.Network }
        val vm = vm()
        vm.show("a"); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Tốt", s.classes!!.single().items.single().comment)
        assertEquals(saved, s.loadedAt)
        assertTrue(s.offline)
        assertFalse(s.failed || s.stale || s.loading)
        // Máy chủ lỗi: vẫn xem được, nói chưa làm mới được chứ không nói mất mạng.
        api.grades = { throw ApiError.Http("X", 503) }
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.stale)
        assertFalse(vm.state.value.offline)
        // Con khác chưa có bản lưu: không mượn bản của con này.
        api.grades = { throw ApiError.Network }
        vm.show("b"); advanceUntilIdle()
        assertNull(vm.state.value.classes)
        assertTrue(vm.state.value.failed)
    }

    @Test
    fun `mang cham qua 5 giay thi xem ban luu, ban moi ve thi thay`() = runTest {
        api.grades = answer(gradeClass("cu"))
        vm().also { it.show("a") }
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        api.grades = { gate.await(); FamilyGradesDto(listOf(gradeClass("moi"))) }
        val vm = vm()
        vm.show("a"); runCurrent()
        assertNull(vm.state.value.classes)
        advanceTimeBy(ApiError.CACHE_WAIT_MS + 1)
        assertEquals(listOf("cu"), ids(vm))
        assertTrue(vm.state.value.stale && vm.state.value.loading)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("moi"), ids(vm))
        assertFalse(vm.state.value.stale)
    }

    /** A8: kết quả muộn của con này không hiện ở con kia. */
    @Test
    fun `A8 doi con thi ket qua muon cua con cu bi bo`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.grades = { id ->
            // Lời gọi không hủy được: vẫn trả về sau khi đã đổi con.
            if (id == "a") kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            FamilyGradesDto(listOf(gradeClass("lop-$id")))
        }
        val vm = vm()
        vm.show("a"); runCurrent()
        vm.show("b")
        assertNull("bỏ ngay điểm của con cũ", vm.state.value.classes)
        advanceUntilIdle()
        assertEquals(listOf("lop-b"), ids(vm))
        gate.complete(Unit); advanceUntilIdle()
        assertEquals("b", vm.state.value.studentId)
        assertEquals(listOf("lop-b"), ids(vm))
    }

    @Test
    fun `goi hai lan lien tiep thi chi lay lan sau`() = runTest {
        var n = 0
        val first = CompletableDeferred<Unit>()
        api.grades = {
            val turn = ++n
            if (turn == 1) first.await()
            FamilyGradesDto(listOf(gradeClass("lan$turn")))
        }
        val vm = vm()
        vm.show("a"); runCurrent()
        vm.refresh(); advanceUntilIdle()
        first.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("lan2"), ids(vm))
    }

    /** A11: máy chủ từ chối con đó thì bỏ cả điểm đang hiện lẫn bản lưu. */
    @Test
    fun `A11 bi 404 hoac 403 thi xoa ban luu cua con do, giu con khac`() = runTest {
        for (code in listOf(404, 403)) {
            errors.clear()
            api.grades = { id -> FamilyGradesDto(listOf(gradeClass("lop-$id"))) }
            val vm = vm()
            vm.show("b"); advanceUntilIdle()
            vm.show("a"); advanceUntilIdle()
            assertEquals(listOf("lop-a"), cache.grades("a")!!.data.classes.map { it.classId })
            api.grades = { throw ApiError.Http("X", code) }
            vm.refresh(); advanceUntilIdle()
            assertNull(vm.state.value.classes)
            assertTrue(vm.state.value.gone)
            assertNull(cache.grades("a"))
            assertEquals(listOf("lop-b"), cache.grades("b")!!.data.classes.map { it.classId })
            assertEquals(code, (errors.single() as ApiError.Http).httpStatus)
            // Mất mạng sau đó cũng không thấy lại.
            api.grades = { throw ApiError.Network }
            vm.refresh(); advanceUntilIdle()
            assertNull(vm.state.value.classes)
        }
    }

    @Test
    fun `ban luu tach theo nguoi dung, chua dang nhap thi khong ghi`() = runTest {
        api.grades = answer(gradeClass("c1"))
        vm().also { it.show("a") }
        advanceUntilIdle()
        json.user = "u2"
        assertNull(cache.grades("a"))
        json.user = null
        json.entries.clear()
        vm().also { it.show("a") }
        advanceUntilIdle()
        assertTrue(json.entries.isEmpty())
    }

    @Test
    fun `ban luu hong thi coi nhu chua co`() = runTest {
        api.grades = answer(gradeClass("c1"))
        vm().also { it.show("a") }
        advanceUntilIdle()
        json.entries.replaceAll { _, v -> v.copy(json = "{hỏng") }
        api.grades = { throw ApiError.Network }
        val vm = vm()
        vm.show("a"); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
    }
}
