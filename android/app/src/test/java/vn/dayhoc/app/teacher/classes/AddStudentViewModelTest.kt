package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.AddedStudent
import vn.dayhoc.app.teacher.onboarding.EnrollBlock
import vn.dayhoc.app.teacher.onboarding.EnrollmentDto
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.StudentCandidate
import vn.dayhoc.app.teacher.onboarding.earliestJoin
import vn.dayhoc.app.teacher.plan.plan

@OptIn(ExperimentalCoroutinesApi::class)
class AddStudentViewModelTest {
    private val api = FakeOnboardingApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `them hai hoc sinh lien tiep vao dung lop`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")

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
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.addDrafts(listOf("Lê Chi" to "+84 912 345 678", "Lê Chi" to "0912345678", "  " to "0900000000", "Trần Bình" to null))

        assertEquals(listOf("Lê Chi" to "0912345678", "Trần Bình" to null), vm.state.value.drafts.map { it.name to it.phone })
    }

    @Test
    fun `luu lan luot, dung o em trung ten roi chay tiep`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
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
    fun `het han muc goi mo hop thoai va mo khoa form`() = runTest {
        api.enrollError = ApiError.Http(ApiError.PLAN_LIMIT_EXCEEDED, 402)
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertNotNull(vm.gate.state.value.dialog)
        assertNull(vm.state.value.snack)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    @Test
    fun `lop chi xem thi server tu choi ghi danh, bao che do chi xem`() = runTest {
        api.enrollError = ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402)
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertEquals(R.string.class_settings_read_only, vm.state.value.snack?.res)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    private val message = "Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."

    private fun joinedOnError(text: String = message) =
        ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("joinedOn" to JsonArray(listOf(JsonPrimitive(text))))))

    /** Ngày 27/12/2026, em có sẵn vừa bị server chặn vì tháng 12 đã gửi hóa đơn. */
    private fun TestScope.blockedVm(): AddStudentViewModel {
        val vm = AddStudentViewModel(api, plan(), "c7") { LocalDate.of(2026, 12, 27) }
        api.enrollError = joinedOnError()
        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.adder.pickExisting(StudentCandidate("s9", "Lê Chi"))
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `ngay som nhat chi lay khi cau cua server khop cach tinh cua app`() {
        val today = LocalDate.of(2026, 12, 27)
        assertEquals(LocalDate.of(2027, 1, 1), earliestJoin(message, today))
        assertEquals(LocalDate.of(2026, 12, 1), earliestJoin("Tháng 11 đã gửi hóa đơn. Chọn từ 01/12.", LocalDate.of(2026, 11, 30)))
        // Máy đã sang tháng khác, ngày lệch, hoặc câu khác: không đoán.
        assertNull(earliestJoin(message, LocalDate.of(2027, 1, 1)))
        assertNull(earliestJoin("Tháng 12 đã gửi hóa đơn. Chọn từ 01/02.", today))
        assertNull(earliestJoin("Tổng hóa đơn tháng 12 vượt giới hạn cho phép.", today))
    }

    @Test
    fun `thang da gui hoa don thi hoi, dong y thi gui lai voi ngay do va khoa moi`() = runTest {
        val vm = blockedVm()
        assertEquals(EnrollBlock(message, LocalDate.of(2027, 1, 1)), vm.state.value.form.blocked)
        assertNull(vm.state.value.snack)
        assertFalse(vm.state.value.form.busy)

        api.enrollError = null
        vm.adder.joinLater()
        vm.adder.joinLater()
        advanceUntilIdle()

        assertEquals(listOf(null, "2027-01-01"), api.enrollRequests.map { it.second.joinedOn })
        assertEquals(2, api.enrollRequests.map { it.first }.toSet().size)
        assertEquals(Snack(R.string.student_joins_from, args = listOf("Lê Chi", "01/01")), vm.state.value.snack)
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
        assertNull(vm.state.value.form.blocked)
    }

    @Test
    fun `de sau thi giu phan da nhap va them duoc em khac`() = runTest {
        val vm = blockedVm()
        vm.adder.dismissBlocked()
        assertNull(vm.state.value.form.blocked)
        assertEquals("Lê Chi" to "0912345678", vm.state.value.form.run { name to phone })
        assertTrue(vm.adder.idle)
        assertEquals(1, api.enrollRequests.size)
    }

    /** Hồ sơ mới vừa tạo thì bị chặn ngày vào lớp, giáo viên chọn "Để sau". */
    private fun TestScope.createdThenLater(): AddStudentViewModel {
        val vm = AddStudentViewModel(api, plan(), "c7") { LocalDate.of(2026, 12, 27) }
        api.enrollError = joinedOnError()
        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        vm.adder.dismissBlocked()
        api.enrollError = null
        return vm
    }

    @Test
    fun `de sau o hop ngay roi luu lai cung ten va so thi chi ghi danh, khong tao trung`() = runTest {
        val vm = createdThenLater()
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        val id = api.studentCalls.single().id
        assertEquals(listOf(id, id), api.enrollRequests.map { it.second.studentId })
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
    }

    @Test
    fun `de sau o hop ngay roi doi ten hoac so thi la em khac`() = runTest {
        for (edit in listOf<(AddStudentViewModel) -> Unit>({ it.adder.update(phone = "0912345679") }, { it.adder.update(name = "Lê Chi B") })) {
            api.studentCalls.clear()
            api.enrollRequests.clear()
            val vm = createdThenLater()
            edit(vm)
            vm.adder.add("Phụ huynh của Lê Chi")
            advanceUntilIdle()
            assertEquals(2, api.studentCalls.map { it.id }.distinct().size)
            assertEquals(2, api.enrollRequests.map { it.second.studentId }.distinct().size)
        }
    }

    @Test
    fun `gui lai van bi chan thi chi hien cau server, khong hoi lai`() = runTest {
        val vm = blockedVm()
        api.enrollError = joinedOnError("Tháng 12 đã gửi hóa đơn. Chọn từ 01/01.")
        vm.adder.joinLater()
        advanceUntilIdle()
        assertEquals(EnrollBlock(message, null), vm.state.value.form.blocked)
        vm.adder.joinLater()
        advanceUntilIdle()
        assertEquals(2, api.enrollRequests.size)
    }

    @Test
    fun `mat mang khi gui lai thi thu lai giu ngay va khoa`() = runTest {
        val vm = blockedVm()
        api.enrollError = ApiError.Network
        vm.adder.joinLater()
        advanceUntilIdle()
        assertTrue(vm.state.value.form.enrollFailed)
        api.enrollError = null
        vm.adder.retryEnroll()
        advanceUntilIdle()
        assertEquals("2027-01-01", api.enrollRequests.last().second.joinedOn)
        assertEquals(api.enrollRequests[1], api.enrollRequests[2])
    }

    @Test
    fun `em da ghi danh tu truoc voi ngay tuong lai cung bao ngay vao lop, em ke tiep khong mang ngay cu`() = runTest {
        val vm = blockedVm()
        api.enrollError = null
        vm.adder.joinLater()
        advanceUntilIdle()
        vm.snackShown()
        vm.adder.pickExisting(StudentCandidate("s8", "Trần Bình"))
        advanceUntilIdle()
        assertNull(api.enrollRequests.last().second.joinedOn)
        assertNull(vm.state.value.snack)

        api.enrollResult = EnrollmentDto("2027-01-01")
        vm.adder.pickExisting(StudentCandidate("s9", "Lê Chi"))
        advanceUntilIdle()
        assertEquals(listOf("Lê Chi", "01/01"), vm.state.value.snack?.args)
    }
}
