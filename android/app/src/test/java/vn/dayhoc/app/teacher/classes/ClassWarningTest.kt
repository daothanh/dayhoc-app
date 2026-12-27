package vn.dayhoc.app.teacher.classes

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
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.plan.plan

/** Thông tư 29: hỏi sau khi tạo lớp (V16) và khi mở lớp (W21). */
@OptIn(ExperimentalCoroutinesApi::class)
class ClassWarningTest {
    private val api = FakeClassesApi()
    private val warned = ClassDetailDto("c1", "Toán 4", "Toán", 4, "offline", startDate = "2026-12-01", warnings = listOf(ClassWarningDto(TT29, false)))

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.create(): ClassFormViewModel {
        val vm = ClassFormViewModel(api, plan(), null)
        advanceUntilIdle()
        vm.update { f -> f.copy(name = "Toán 4", subject = "Toán", grade = 4, feeType = FeeTypes.PER_SESSION, amount = "150000", rows = f.rows.map { it.copy(weekday = 1) }) }
        vm.save()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `chi hoi khi server noi ro la chua xac nhan`() {
        assertTrue(needsAcknowledge(listOf(ClassWarningDto(TT29, false))))
        assertFalse(needsAcknowledge(listOf(ClassWarningDto(TT29, true))))
        assertFalse("server cũ", needsAcknowledge(listOf(ClassWarningDto(TT29))))
        assertFalse("mã lạ", needsAcknowledge(listOf(ClassWarningDto("X", false))))
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString<ClassDetailDto>("""{"id":"c","name":"a","subject":"b","grade":4,"mode":"offline","startDate":"2026-12-01","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","message":"m"}]}""")
        assertFalse(needsAcknowledge(old.warnings))
    }

    @Test
    fun `tao lop hoi sau khi luu xong lich va hoc phi, da hieu thi vao lop`() = runTest {
        api.detail = warned
        val vm = create()
        assertEquals(listOf("list:active", "create", "rules", "fee"), api.calls)
        assertEquals("Toán 4", vm.warning.prompt.value?.className)
        assertNull(vm.state.value.done)
        assertFalse(vm.state.value.saving)
        vm.warning.acknowledge()
        vm.warning.acknowledge()
        vm.warning.answer(WarningAnswer.Later)
        assertTrue("đang gửi thì khóa", vm.warning.prompt.value!!.saving)
        advanceUntilIdle()
        assertEquals(1, api.ackKeys.size)
        assertNull(vm.warning.prompt.value)
        assertFalse(vm.state.value.created!!.edit)
        assertFalse(vm.hasUnsavedChanges())
    }

    @Test
    fun `xac nhan loi mang thi con hop, thu lai cung khoa, van dong duoc`() = runTest {
        api.detail = warned
        val vm = create()
        api.fail = { if (it == "ack") ApiError.Network else null }
        vm.warning.acknowledge()
        advanceUntilIdle()
        assertTrue(vm.warning.prompt.value!!.failed)
        vm.warning.acknowledge()
        advanceUntilIdle()
        assertEquals(1, api.ackKeys.distinct().size)
        vm.warning.answer(WarningAnswer.Later)
        assertNotNull(vm.state.value.created)
    }

    @Test
    fun `lop khong bi canh bao thi nhu cu`() = runTest {
        val vm = create()
        assertNull(vm.warning.prompt.value)
        assertEquals(ClassFormDone.Created, vm.state.value.done)
    }

    @Test
    fun `mo lop hoi mot lan moi lan mo, doi khoi hoac chon Sua lop thi hoi lai`() = runTest {
        api.detail = warned
        val vm = ClassDetailViewModel(api, "c1")
        advanceUntilIdle()
        assertFalse(vm.warning.prompt.value!!.created)
        vm.warning.answer(WarningAnswer.Later)
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.warning.prompt.value)
        api.detail = warned.copy(grade = 5)
        vm.refresh()
        advanceUntilIdle()
        vm.warning.answer(WarningAnswer.Edit)
        assertTrue(vm.state.value.editInfo)
        vm.editInfoShown()
        vm.refresh()
        advanceUntilIdle()
        assertNotNull("chọn Sửa lớp mà chưa sửa", vm.warning.prompt.value)
        vm.warning.answer(WarningAnswer.Later)
        assertTrue(api.ackKeys.isEmpty())
        // Mở lần sau hỏi lại; đã xác nhận thì thôi.
        val again = ClassDetailViewModel(api, "c1")
        advanceUntilIdle()
        again.warning.acknowledge()
        advanceUntilIdle()
        val done = ClassDetailViewModel(api, "c1")
        advanceUntilIdle()
        assertNull(done.warning.prompt.value)
    }

    @Test
    fun `chi doc, luu tru, vua hoi o man tao thi khong hoi`() = runTest {
        for (d in listOf(warned.copy(readOnly = true), warned.copy(status = "archived"))) {
            api.detail = d
            val vm = ClassDetailViewModel(api, "c1")
            advanceUntilIdle()
            assertNull(vm.warning.prompt.value)
        }
        api.detail = warned
        val vm = ClassDetailViewModel(api, "c1", warned = true)
        advanceUntilIdle()
        assertNull(vm.warning.prompt.value)
    }

    @Test
    fun `lop vua duoc sua o may khac nen het canh bao thi coi nhu xong`() = runTest {
        api.detail = warned
        val vm = ClassDetailViewModel(api, "c1")
        advanceUntilIdle()
        api.fail = { if (it == "ack") ApiError.Http(ApiError.VALIDATION_FAILED, 422) else null }
        vm.warning.acknowledge()
        advanceUntilIdle()
        assertNull(vm.warning.prompt.value)
    }
}
