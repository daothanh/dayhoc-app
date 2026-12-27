package vn.dayhoc.app.teacher.plan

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
import vn.dayhoc.app.teacher.classes.AddStudentViewModel
import vn.dayhoc.app.teacher.classes.PickedContact
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassFormViewModel
import vn.dayhoc.app.teacher.classes.FakeClassesApi
import vn.dayhoc.app.teacher.classes.ImportPlanDto
import vn.dayhoc.app.teacher.classes.StudentImportRequest
import vn.dayhoc.app.teacher.classes.StudentImportViewModel
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.onboarding.Snack

/** Các form chạm giới hạn gói: bật thử rồi tự lưu, để sau, lỗi giữa chừng. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlanFormsTest {
    private val planApi = FakePlanApi()
    private val classes = FakeClassesApi()
    private val students = FakeOnboardingApi()

    private val pro get() = planApi.usage.plan.code == "pro"

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    // ───────────── Tạo lớp ─────────────

    /** [then]: lỗi của các lệnh khi đã có Pro. */
    private fun TestScope.newClass(then: (String) -> Exception? = { null }): ClassFormViewModel {
        classes.fail = { if (it == "create" && !pro) limit402(3, 3) else then(it) }
        val vm = ClassFormViewModel(classes, plan(planApi), null) { LocalDate.of(2026, 12, 27) }
        advanceUntilIdle()
        vm.update { it.copy(name = "Toán 9", subject = "Toán", grade = 9, online = true, rows = listOf(ScheduleRow(0, 1)), feeType = FeeTypes.MONTHLY, amount = "500000") }
        assertTrue(vm.save())
        advanceUntilIdle()
        return vm
    }

    private fun writes(name: String) = classes.calls.count { it == name }

    @Test
    fun `tao lop vuot goi, bat thu roi tu luu du ba lenh`() = runTest {
        val vm = newClass()
        assertEquals(PlanLimit(LimitKind.Class, 3, 3, 1), vm.gate.state.value.dialog?.limit)
        assertFalse(vm.state.value.saving)
        assertNull(vm.state.value.snack)
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(listOf("create", "create", "rules", "fee"), classes.calls.filter { it != "list:active" })
        assertEquals(ClassFormDone.CreatedWithPro, vm.state.value.done)
    }

    @Test
    fun `de sau giu nguyen form, bam lai mo lai hop thoai`() = runTest {
        val vm = newClass()
        vm.gate.dismiss()
        assertEquals(SaveNote.Later, vm.gate.state.value.note)
        assertEquals("Toán 9", vm.state.value.fields.name)
        assertTrue(vm.hasUnsavedChanges())
        vm.save()
        advanceUntilIdle()
        assertNotNull(vm.gate.state.value.dialog)
        assertTrue(planApi.trialKeys.isEmpty())
    }

    @Test
    fun `luu mat phan hoi thi gui lai cung khoa, khong tao hai lop`() = runTest {
        var lost = true
        val vm = newClass { if (it == "create" && lost) ApiError.Timeout else null }
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(SaveNote.Unsure, vm.gate.state.value.note)
        lost = false
        vm.save()
        advanceUntilIdle()
        assertEquals(ClassFormDone.CreatedWithPro, vm.state.value.done)
        // Khóa bật thử, khóa lưu riêng nhau; hai lần lưu sau khi có Pro cùng khóa và cùng id.
        assertEquals(1, classes.createKeys.drop(1).distinct().size)
        assertEquals(1, classes.bodies.filterIsInstance<JsonObject>().filter { "startDate" in it }.drop(1).map { it["id"] }.distinct().size)
        assertFalse(planApi.trialKeys.single() in classes.createKeys)
    }

    @Test
    fun `lop da tao ma lich bi tu choi thi noi ro va chi gui phan con thieu`() = runTest {
        var reject = true
        val error = ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("rules" to JsonArray(listOf(JsonPrimitive("Trùng giờ."))))))
        val vm = newClass { if (it == "rules" && reject) error else null }
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(SaveNote.ClassPartly(Snack(text = "Trùng giờ.")), vm.gate.state.value.note)
        reject = false
        vm.save()
        advanceUntilIdle()
        assertEquals(2, writes("create"))
        assertEquals(ClassFormDone.CreatedWithPro, vm.state.value.done)
    }

    @Test
    fun `noi dung bi tu choi thi giu form, sua thi mat dong bao`() = runTest {
        val vm = newClass { if (it == "create") ApiError.Http(ApiError.VALIDATION_FAILED, 422) else null }
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(SaveNote.Rejected(Snack(R.string.onboarding_error_validation)), vm.gate.state.value.note)
        assertNull(vm.state.value.snack)
        vm.update { it.copy(name = "Toán 9B") }
        assertNull(vm.gate.state.value.note)
    }

    @Test
    fun `server dang xu ly lan truoc thi tu gui lai cung khoa`() = runTest {
        var busy = 2
        val vm = newClass { if (it == "create" && busy-- > 0) ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409) else null }
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(ClassFormDone.CreatedWithPro, vm.state.value.done)
        assertEquals(1, classes.createKeys.drop(1).distinct().size)
    }

    // ───────────── Thêm học sinh ─────────────

    private fun adder() = AddStudentViewModel(students, plan(planApi), "c1")

    private fun TestScope.one(vm: AddStudentViewModel): AddStudentViewModel {
        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `them mot em vuot goi, bat thu roi tu luu em do`() = runTest {
        students.createStudentError = limit402(20, 20)
        planApi.beforeTrial = { students.createStudentError = null }
        val vm = one(adder())
        assertEquals(PlanLimit(LimitKind.Student, 20, 20, 1), vm.gate.state.value.dialog?.limit)
        assertEquals("Lê Chi", vm.state.value.form.name)
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
        assertEquals(Snack(R.string.plan_saved_student), vm.state.value.snack)
        assertEquals(PlanGateState(), vm.gate.state.value)
    }

    @Test
    fun `vuot goi luc vao lop thi khong tao em lan hai`() = runTest {
        students.enrollError = limit402(20, 20)
        planApi.beforeTrial = { students.enrollError = null }
        val vm = one(adder())
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(1, students.studentCalls.size)
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
    }

    private fun TestScope.three(vm: AddStudentViewModel): AddStudentViewModel {
        vm.addDrafts(listOf(PickedContact("An", emptyList()), PickedContact("Bình", emptyList()), PickedContact("Chi", emptyList())))
        vm.saveAll { it }
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `nhieu em, so vuot tinh theo so em chua luu, bat thu luu het`() = runTest {
        students.createStudentError = limit402(20, 20)
        planApi.beforeTrial = { students.createStudentError = null }
        val vm = three(adder())
        assertEquals(PlanLimit(LimitKind.Student, 20, 20, 3, 3), vm.gate.state.value.dialog?.limit)
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(listOf("An", "Bình", "Chi"), vm.state.value.form.added.map { it.name })
        assertEquals(Snack(R.string.plan_saved_student), vm.state.value.snack)
        assertFalse(vm.state.value.savingAll)
    }

    @Test
    fun `nhieu em, dung giua chung roi de sau`() = runTest {
        val vm = adder()
        students.failStudent = { if (it.fullName == "Bình") limit402(20, 20) else null }
        three(vm)
        assertEquals(2, vm.gate.state.value.dialog?.limit?.over)
        vm.gate.dismiss()
        assertEquals(1, vm.state.value.savedCount)
        assertEquals(2, vm.state.value.pendingCount)
        assertEquals(SaveNote.Later, vm.gate.state.value.note)
        assertFalse(vm.state.value.savingAll)
    }

    @Test
    fun `dang tu luu gap trung ten thi noi da luu may em, hoi roi luu tiep`() = runTest {
        students.failStudent = {
            when {
                !pro -> limit402(20, 20)
                it.fullName == "Bình" && it.confirmNew != true -> ApiError.Http(ApiError.STUDENT_POSSIBLE_DUPLICATE, 409)
                else -> null
            }
        }
        val vm = three(adder())
        vm.gate.primary()
        advanceUntilIdle()
        assertNotNull(vm.state.value.form.duplicates)
        assertEquals(SaveNote.Partly, vm.gate.state.value.note)
        assertEquals(1, vm.state.value.savedCount)
        assertEquals(2, vm.state.value.pendingCount)
        vm.adder.confirmNew()
        advanceUntilIdle()
        assertNull(vm.state.value.snack)
        vm.saveAll { it }
        advanceUntilIdle()
        assertEquals(3, vm.state.value.savedCount)
        assertEquals(Snack(R.string.plan_saved_student), vm.state.value.snack)
    }

    @Test
    fun `da tao ho so ma vuot goi luc vao lop, de sau roi luu lai thi chi ghi danh`() = runTest {
        students.enrollError = limit402(20, 20)
        val vm = one(adder())
        vm.gate.dismiss()
        assertEquals("Lê Chi", vm.state.value.form.name)
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        assertNotNull(vm.gate.state.value.dialog)
        vm.gate.dismiss()
        students.enrollError = null
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        val id = students.studentCalls.single().id
        assertEquals(listOf(id, id, id), students.enrollRequests.map { it.second.studentId })
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
    }

    @Test
    fun `de sau roi doi ten hoac so thi la em khac`() = runTest {
        students.enrollError = limit402(20, 20)
        val vm = one(adder())
        vm.gate.dismiss()
        students.enrollError = null
        vm.adder.update(phone = "0912345679")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        assertEquals(2, students.studentCalls.size)
        assertEquals(2, students.enrollRequests.map { it.second.studentId }.distinct().size)
    }

    /** Hôm nay bị chặn, giáo viên đồng ý vào lớp từ 01/01, rồi gặp 402. */
    private fun TestScope.joinLaterOverLimit(): AddStudentViewModel {
        students.enrollError = ApiError.Http(
            ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("joinedOn" to JsonArray(listOf(JsonPrimitive("Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."))))),
        )
        val vm = one(AddStudentViewModel(students, plan(planApi), "c1") { LocalDate.of(2026, 12, 27) })
        students.enrollError = limit402(20, 20)
        vm.adder.joinLater()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `de sau van giu ngay vao lop da dong y`() = runTest {
        val vm = joinLaterOverLimit()
        vm.gate.dismiss()
        students.enrollError = null
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        assertEquals(1, students.studentCalls.size)
        assertEquals("2027-01-01", students.enrollRequests.last().second.joinedOn)
    }

    @Test
    fun `vua bat Pro va em vao lop tu ngay sau thi noi ca hai`() = runTest {
        planApi.beforeTrial = { students.enrollError = null }
        val vm = joinLaterOverLimit()
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(Snack(R.string.plan_saved_student_from, args = listOf("Lê Chi", "01/01")), vm.state.value.snack)
    }

    @Test
    fun `em cuoi cung vuot goi roi de sau thi nut van la luu em do`() = runTest {
        val vm = adder()
        students.failStudent = { if (it.fullName == "Chi") limit402(20, 20) else null }
        three(vm)
        vm.gate.dismiss()
        assertTrue(vm.state.value.drafts.isEmpty())
        assertTrue(vm.state.value.fromContacts)
        assertEquals(1, vm.state.value.pendingCount)
        students.failStudent = { null }
        vm.saveAll { it }
        advanceUntilIdle()
        assertEquals(3, vm.state.value.savedCount)
        assertFalse(vm.state.value.fromContacts)
    }

    @Test
    fun `em go tay vuot goi thi khong phai em tu danh ba`() = runTest {
        students.createStudentError = limit402(20, 20)
        assertFalse(one(adder()).state.value.fromContacts)
    }

    @Test
    fun `xoa ten em khong co so sau khi de sau thi co the chon lai lien he`() = runTest {
        students.createStudentError = limit402(20, 20)
        val vm = adder()
        vm.addDrafts(listOf(PickedContact("Chi", emptyList())))
        vm.saveAll { it }
        advanceUntilIdle()
        vm.gate.dismiss()
        vm.adder.update(name = "")
        assertFalse(vm.state.value.fromContacts)
        vm.adder.update(name = "Lê Chi")
        assertFalse(vm.state.value.fromContacts)
        vm.adder.update(name = "")
        vm.addDrafts(listOf(PickedContact("Chi", emptyList())))
        assertTrue(vm.state.value.fromContacts)
        assertEquals(1, vm.state.value.pendingCount)
    }

    @Test
    fun `chua nhap ten thi luu danh ba khong ghi de so dang go`() = runTest {
        val vm = adder()
        vm.adder.update(phone = "1")
        vm.addDrafts(listOf(PickedContact("Chi", emptyList())))
        vm.saveAll { it }
        advanceUntilIdle()
        assertEquals("1", vm.state.value.form.phone)
        assertTrue(vm.state.value.form.nameError)
        assertEquals(listOf("Chi"), vm.state.value.drafts.map { it.name })
        assertTrue(students.studentCalls.isEmpty())
    }

    // ───────────── Nhập danh sách ─────────────

    private val csv = "Họ tên,SĐT phụ huynh\nLê Chi,0912345678\nTrần Bình,\n".toByteArray()

    private fun TestScope.import(exceeds: Boolean = true): StudentImportViewModel {
        val base = classes.importResult
        classes.importResult = { req -> base(req).copy(plan = ImportPlanDto(20, 19, 2, exceeds)) }
        val vm = StudentImportViewModel(classes, plan(planApi), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        advanceUntilIdle()
        vm.commit()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `nhap vuot goi thi hoi ma khong goi server, bat thu roi tu nhap dung danh sach`() = runTest {
        val vm = import()
        assertEquals(PlanLimit(LimitKind.Import, 20, 19, 1, 2), vm.gate.state.value.dialog?.limit)
        assertEquals(0, writes("import:commit"))
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(1, writes("import:commit"))
        assertEquals(listOf("Lê Chi", "Trần Bình"), (classes.bodies.last() as StudentImportRequest).rows.map { it.fullName })
        assertNotNull(vm.state.value.done)
        assertEquals(Snack(R.string.plan_saved_import), vm.state.value.snack)
    }

    @Test
    fun `nhap vuot goi, may khac da bat Pro thi nhap luon`() = runTest {
        planApi.usage = trialPlan()
        val vm = import()
        assertNull(vm.gate.state.value.dialog)
        assertNotNull(vm.state.value.done)
    }

    @Test
    fun `goi het cho sau buoc kiem tra thi server tu choi va hoi`() = runTest {
        classes.fail = { if (it == "import:commit" && !pro) limit402(20, 19, 2) else null }
        val vm = import(exceeds = false)
        assertEquals(PlanLimit(LimitKind.Import, 20, 19, 1, 2), vm.gate.state.value.dialog?.limit)
        vm.gate.dismiss()
        assertEquals(2, vm.state.value.valid.size)
        assertEquals(SaveNote.Later, vm.gate.state.value.note)
        assertNull(vm.state.value.done)
    }
}
