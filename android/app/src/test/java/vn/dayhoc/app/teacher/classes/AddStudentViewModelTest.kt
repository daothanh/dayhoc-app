package vn.dayhoc.app.teacher.classes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.AddedStudent
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi

@OptIn(ExperimentalCoroutinesApi::class)
class AddStudentViewModelTest {
    private val api = FakeOnboardingApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `them hai hoc sinh lien tiep vao dung lop`() = runTest {
        val vm = AddStudentViewModel(api, "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        vm.adder.update(name = "Trần Bình", phone = "0912345678")
        vm.adder.add("Phụ huynh của Trần Bình")
        advanceUntilIdle()

        assertEquals(listOf("c7", "c7"), api.enrollCalls.map { it.first })
        assertEquals(listOf(AddedStudent("Lê Chi", null), AddedStudent("Trần Bình", "0912345678")), vm.state.value.form.added)
        assertFalse(vm.state.value.form.busy)
    }

    @Test
    fun `lien he thanh nhap, so duoc chuan hoa, bo trung`() = runTest {
        val vm = AddStudentViewModel(api, "c7")

        vm.addDrafts(listOf("Lê Chi" to "+84 912 345 678", "Lê Chi" to "0912345678", "  " to "0900000000", "Trần Bình" to null))

        assertEquals(listOf("Lê Chi" to "0912345678", "Trần Bình" to null), vm.state.value.drafts.map { it.name to it.phone })
    }

    @Test
    fun `luu lan luot, dung o em trung ten roi chay tiep`() = runTest {
        val vm = AddStudentViewModel(api, "c7")
        vm.addDrafts(listOf("Lê Chi" to null, "Trần Bình" to "0912345678", "Phạm Dũng" to null))
        api.createStudentError = ApiError.Http(ApiError.STUDENT_POSSIBLE_DUPLICATE, 422)

        vm.saveAll { "Phụ huynh của $it" }
        advanceUntilIdle()

        // Dừng ở em đầu: em đó nằm trong form để sửa, hai nháp còn lại chờ.
        assertEquals("Lê Chi", vm.state.value.form.name)
        assertEquals(listOf("Trần Bình", "Phạm Dũng"), vm.state.value.drafts.map { it.name })
        assertFalse(vm.state.value.savingAll)

        api.createStudentError = null
        vm.adder.dismissDuplicates()
        vm.saveAll { "Phụ huynh của $it" }
        advanceUntilIdle()

        assertEquals(listOf("Lê Chi", "Trần Bình", "Phạm Dũng"), vm.state.value.form.added.map { it.name })
        assertEquals("Phụ huynh của Trần Bình", api.studentCalls.last { it.fullName == "Trần Bình" }.guardians?.single()?.fullName)
        assertEquals(3, api.enrollCalls.size)
        assertTrue(vm.state.value.drafts.isEmpty())
    }

    @Test
    fun `het han muc goi bao loi va mo khoa form`() = runTest {
        api.enrollError = ApiError.Http(ApiError.PLAN_LIMIT_EXCEEDED, 402)
        val vm = AddStudentViewModel(api, "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertEquals(R.string.students_error_limit, vm.state.value.snack?.res)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    @Test
    fun `lop chi xem thi server tu choi ghi danh, bao che do chi xem`() = runTest {
        api.enrollError = ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402)
        val vm = AddStudentViewModel(api, "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertEquals(R.string.class_settings_read_only, vm.state.value.snack?.res)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    @Test
    fun `thang da gui hoa don thi bao dung ngay som nhat server cho`() = runTest {
        val message = "Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."
        api.enrollError = ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("joinedOn" to JsonArray(listOf(JsonPrimitive(message))))))
        val vm = AddStudentViewModel(api, "c7")
        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        assertEquals(message, vm.state.value.snack!!.text)
    }
}
