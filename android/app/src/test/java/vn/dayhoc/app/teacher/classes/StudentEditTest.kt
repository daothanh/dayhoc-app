package vn.dayhoc.app.teacher.classes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

private val MOM = GuardianDto("g1", "Trần Thị Mẫu", "mother", "0900000003", "me@example.com", "activated")
private val DAD = GuardianDto("g2", "Trần Văn Mẫu", "father", "0900000004", null, "invited", LatestInviteDto("i2", "2026-12-15T09:00:00+07:00"))

private fun student(guardians: List<GuardianDto> = listOf(MOM, DAD), classes: List<Pair<String, Boolean>> = emptyList(), statuses: List<String> = emptyList()) =
    StudentProfileDto(
        id = "s1", fullName = "Trần Bình", dob = "2012-05-12", school = "THCS Mẫu", schoolClass = "9A", status = "active", guardians = guardians,
        enrollments = statuses.mapIndexed { i, st -> StudentProfileEnrollmentDto("e$i", "c$i", "Lớp $i", "Toán", "offline", st, "2026-12-01") },
        receivables = StudentReceivableHistoryDto(
            "s1", "Trần Bình", 0, 0, 0, dunningEnabled = classes.any { it.second },
            enrollments = classes.mapIndexed { i, (name, on) -> ReceivableEnrollmentDto("e${i + 1}", "c${i + 1}", name, on) },
        ),
    )

private fun StudentEdit.guardian(i: Int, change: (GuardianEdit) -> GuardianEdit) = copy(guardians = guardians.mapIndexed { k, g -> if (k == i) change(g) else g })

private fun errors(vararg paths: String) = buildJsonObject { paths.forEach { p -> put(p, buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("Sai $p")) }) } }

class StudentEditRulesTest {
    private val base = student()
    private val edit = studentEditOf(base)

    @Test
    fun `sua mot phu huynh van gui du nguoi thu hai, trong thi gui null`() {
        val e = edit.copy(school = "  ", fullName = " Trần Bình ").guardian(0) { it.copy(fullName = "Trần Thị A") }
        val body = studentPatch(base, e, withGuardians = false)
        assertEquals(
            Json.parseToJsonElement(
                """{"fullName":"Trần Bình","dob":"2012-05-12","school":null,"schoolClass":"9A","note":null,"guardians":[
                {"id":"g1","fullName":"Trần Thị A","relation":"mother","phone":"0900000003","email":"me@example.com"},
                {"id":"g2","fullName":"Trần Văn Mẫu","relation":"father","phone":"0900000004","email":null}]}""",
            ),
            body,
        )
    }

    @Test
    fun `phu huynh khong doi thi khong gui danh sach, tru khi lan truoc da gui`() {
        val e = edit.copy(note = "Kèm hình")
        assertFalse("guardians" in studentPatch(base, e, withGuardians = false))
        assertEquals(2, studentPatch(base, e, withGuardians = true)["guardians"]!!.jsonArray.size)
    }

    @Test
    fun `go va them, nguoi moi khong co id`() {
        val e = edit.copy(guardians = listOf(edit.guardians[0].copy(removed = true), edit.guardians[1], GuardianEdit(5, fullName = "Cô Ba", phone = "+84 912.345-678")))
        val sent = studentPatch(base, e, false)["guardians"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, sent.size)
        assertEquals("\"g2\"", sent[0]["id"].toString())
        assertFalse("id" in sent[1])
        assertEquals("\"0912345678\"", sent[1]["phone"].toString())
        assertEquals("\"guardian\"", sent[1]["relation"].toString())
        assertEquals(JsonNull, sent[1]["email"])
    }

    @Test
    fun `chi khac cach viet so thi giu nguyen, khong lam chet link`() {
        val intl = student(listOf(DAD.copy(phone = "+84900000004")))
        val g = studentEditOf(intl).guardians[0]
        assertFalse(losesInvite(g))
        assertFalse(losesInvite(g.copy(phone = "0900 000 004")))
        assertEquals("+84900000004", phoneOf(g.copy(phone = "(0900) 000-004")))
        assertTrue(losesInvite(g.copy(phone = "0900000014")))
        assertTrue(losesInvite(g.copy(phone = "")))
        assertTrue(losesInvite(g.copy(email = "a@b.vn")))
        assertFalse(losesInvite(g.copy(phone = "1", removed = true)))
        // Người đã kích hoạt: không có link nào để mất.
        assertFalse(losesInvite(edit.guardians[0].copy(phone = "0911111111")))
    }

    @Test
    fun `loi tung o theo thu tu tren man, bo qua nguoi se go`() {
        assertEquals(emptyList<EditField>(), editErrors(edit))
        val e = edit.copy(fullName = " ", guardians = listOf(edit.guardians[0].copy(removed = true, fullName = ""), GuardianEdit(7, phone = "0900 00", email = "sai")))
        assertEquals(listOf(EditField("fullName"), EditField("fullName", 7), EditField("phone", 7), EditField("email", 7)), editErrors(e))
        // Chữ không có số nào: báo lỗi, không âm thầm xóa số.
        assertEquals(listOf(EditField("phone", 7)), editErrors(edit.copy(guardians = listOf(GuardianEdit(7, fullName = "A", phone = "chưa có")))))
        assertEquals(listOf(EditField("phone", 0)), editErrors(edit.guardian(0) { it.copy(phone = "abc") }))
    }

    @Test
    fun `loi 422 ve dung o theo danh sach da gui`() {
        val e = edit.guardian(0) { it.copy(removed = true) }
        assertEquals(mapOf(EditField("email", 1) to "Sai guardians.0.email", EditField("school") to "Sai school"), serverFieldErrors(errors("guardians.0.email", "school", "guardians.9.phone", "khac"), e.kept))
        assertTrue(guardiansStale(errors("guardians.1.id")))
        assertFalse(guardiansStale(errors("guardians.1.phone")))
    }

    @Test
    fun `an Sua khi em chi con lop luu tru`() {
        assertTrue(canEditProfile(student()))
        assertTrue(canEditProfile(student(statuses = listOf("archived", "active"))))
        assertFalse(canEditProfile(student(statuses = listOf("archived", "archived"))))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentEditViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeClassesApi().apply { profile = student() }
    private fun vm(p: StudentProfileDto = api.profile!!) = StudentEditViewModel(api, p)
    private fun StudentEditViewModel.note(v: String) = update(EditField("note")) { it.copy(note = v) }
    private val StudentEditViewModel.s get() = state.value
    private fun sent(i: Int) = api.bodies[i] as JsonObject

    @Test
    fun `chua doi gi thi khong luu duoc`() = runTest {
        val vm = vm()
        assertFalse(vm.s.canSave)
        vm.save()
        advanceUntilIdle()
        assertEquals(0, api.calls.size)
        vm.note("a")
        assertTrue(vm.s.canSave)
        vm.note("")
        assertFalse(vm.s.canSave)
    }

    @Test
    fun `bam luu hai lan chi gui mot, xong bao nguoi can moi lai`() = runTest {
        val vm = vm()
        vm.updateGuardian(1, "phone") { it.copy(phone = "0900000014") }
        vm.save()
        vm.save()
        assertTrue(vm.s.saving)
        vm.note("đang gửi thì khóa")
        advanceUntilIdle()
        assertEquals(listOf("student"), api.calls)
        assertEquals("", vm.s.edit.note)
        assertEquals(EditResult.Saved(listOf("Trần Văn Mẫu")), vm.s.result)
        assertEquals(listOf("g1", "g2"), api.profile!!.guardians.map { it.id })
        assertEquals("activated", api.profile!!.guardians[0].inviteStatus)
    }

    @Test
    fun `o sai thi khong gui va tro toi o dau tien, 422 cung vay`() = runTest {
        val vm = vm()
        vm.updateGuardian(1, "email") { it.copy(email = "sai") }
        assertEquals(emptyList<EditField>(), vm.s.errors)
        vm.save()
        advanceUntilIdle()
        assertEquals(0, api.calls.size)
        assertEquals(EditField("email", 1), vm.s.focus)
        assertEquals(listOf(EditField("email", 1)), vm.s.errors)

        vm.focused()
        vm.updateGuardian(1, "email") { it.copy(email = "bố@example.com") }
        api.fail = { ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = errors("guardians.1.email")) }
        vm.save()
        advanceUntilIdle()
        assertEquals(EditField("email", 1), vm.s.focus)
        assertNull(vm.s.problem)
        assertFalse(vm.s.unsure)
        vm.updateGuardian(1, "email") { it.copy(email = "bo@example.com") }
        assertEquals(emptyMap<EditField, String>(), vm.s.serverErrors)
    }

    @Test
    fun `go nguoi da kich hoat phai hoi, Xem lai thi chua gui`() = runTest {
        val vm = vm()
        vm.removeGuardian(0)
        assertEquals(0, api.calls.size)
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.s.confirming)
        assertEquals(0, api.calls.size)
        vm.dismissConfirm()
        vm.save()
        assertTrue(vm.s.confirming)
        vm.confirmRemove()
        advanceUntilIdle()
        assertEquals(listOf("g2"), api.profile!!.guardians.map { it.id })
        assertEquals(EditResult.Saved(emptyList()), vm.s.result)
    }

    @Test
    fun `hoan tac tra lai noi dung da nhap, du hai nguoi thi khong hoan tac duoc`() = runTest {
        val vm = vm()
        vm.addGuardian()
        assertEquals(2, vm.s.edit.guardians.size)
        vm.updateGuardian(1, "fullName") { it.copy(fullName = "Bố Bình") }
        vm.removeGuardian(1)
        vm.addGuardian()
        val added = vm.s.edit.guardians.last().key
        vm.undoRemove(1)
        assertTrue(vm.s.edit.guardians[1].removed)
        vm.removeGuardian(added)
        vm.undoRemove(1)
        assertEquals("Bố Bình", vm.s.edit.guardians[1].fullName)
        assertEquals(2, vm.s.edit.kept.size)
    }

    @Test
    fun `mat phan hoi giu khoa, sua noi dung thi khoa moi va gui ca phu huynh`() = runTest {
        api.failAfter = { ApiError.Timeout }
        val vm = vm()
        vm.updateGuardian(1, "phone") { it.copy(phone = "0900000014") }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveProblem.Unsure, vm.s.problem)
        assertTrue(vm.s.unsure)
        vm.save()
        advanceUntilIdle()
        assertEquals(api.studentKeys[0], api.studentKeys[1])

        // Trả số về như cũ: server có thể đang giữ số mới nên vẫn lưu được và vẫn gửi cả danh sách.
        api.failAfter = { null }
        vm.updateGuardian(1, "phone") { it.copy(phone = "0900000004") }
        assertFalse(vm.s.dirty)
        assertTrue(vm.s.canSave)
        vm.save()
        advanceUntilIdle()
        assertNotEquals(api.studentKeys[1], api.studentKeys[2])
        assertTrue("guardians" in sent(2))
        assertEquals("0900000004", api.profile!!.guardians[1].phone)
        // Lần chưa rõ có thể đã làm hết hiệu lực link cũ: vẫn nhắc mời lại.
        assertEquals(EditResult.Saved(listOf("Trần Văn Mẫu")), vm.s.result)
    }

    @Test
    fun `loi chac chan, 429 va 404`() = runTest {
        val vm = vm()
        vm.note("a")
        api.fail = { ApiError.Http(ApiError.RATE_LIMITED, 429) }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveProblem.RateLimited, vm.s.problem)
        assertFalse(vm.s.unsure)
        api.fail = { ApiError.Http("FORBIDDEN", 403) }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveProblem.Generic, vm.s.problem)
        assertEquals("a", vm.s.edit.note)
        api.fail = { ApiError.Http("NOT_FOUND", 404) }
        vm.save()
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, vm.s.result)
    }

    @Test
    fun `phu huynh vua doi o may khac thi tai lai, giu thong tin hoc sinh`() = runTest {
        val vm = vm()
        vm.note("giữ")
        vm.updateGuardian(0, "fullName") { it.copy(fullName = "X") }
        api.fail = { if (it == "student") ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = errors("guardians.0.id")) else null }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveProblem.GuardiansStale, vm.s.problem)
        assertFalse(vm.s.canSave)

        api.profile = student(listOf(DAD))
        api.fail = { ApiError.Network }
        vm.reloadGuardians()
        advanceUntilIdle()
        assertEquals(SaveProblem.GuardiansStale, vm.s.problem)
        api.fail = { null }
        vm.reloadGuardians()
        advanceUntilIdle()
        assertNull(vm.s.problem)
        assertEquals("giữ", vm.s.edit.note)
        assertEquals(listOf("g2"), vm.s.edit.guardians.map { it.original!!.id })
        vm.save()
        advanceUntilIdle()
        assertFalse("guardians" in api.bodies.last() as JsonObject)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentProfileActionsTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeClassesApi().apply { profile = student(classes = listOf("Toán 9A" to true, "Lý 9" to true)) }
    private val StudentProfileViewModel.s get() = state.value

    @Test
    fun `Sua tai lai truoc khi mo form, loi thi o lai`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.fail = { ApiError.Network }
        vm.openEdit()
        assertTrue(vm.s.opening)
        advanceUntilIdle()
        assertFalse(vm.s.editReady)
        assertEquals(R.string.student_edit_open_failed, vm.s.snack!!.res)

        api.fail = { null }
        api.profile = student(listOf(MOM))
        vm.openEdit()
        advanceUntilIdle()
        assertTrue(vm.s.editReady)
        assertEquals(1, vm.s.profile!!.guardians.size)
    }

    @Test
    fun `luu xong tai lai, tai lai loi thi khong hien ho so cu`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        vm.edited(EditResult.Saved(listOf("Trần Văn Mẫu")))
        assertNull(vm.s.profile)
        advanceUntilIdle()
        assertEquals(R.string.student_edit_done_reinvite, vm.s.snack!!.res)
        assertEquals(listOf("Trần Văn Mẫu"), vm.s.snack!!.args)
        assertEquals("Trần Bình", vm.s.profile!!.fullName)

        api.fail = { ApiError.Network }
        vm.edited(EditResult.Unknown)
        advanceUntilIdle()
        assertTrue(vm.s.failed)
        assertNull(vm.s.profile)
        api.fail = { ApiError.Http("NOT_FOUND", 404) }
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.notFound)
    }

    @Test
    fun `moi mat phan hoi roi doi so thi moi lai bang khoa moi`() = runTest {
        api.profile = student(listOf(DAD.copy(inviteStatus = "not_invited", latestInvite = null)))
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.fail = { if (it.startsWith("invite")) ApiError.Timeout else null }
        vm.invite(vm.s.profile!!.guardians[0])
        advanceUntilIdle()
        api.fail = { null }
        vm.edited(EditResult.Saved(emptyList()))
        advanceUntilIdle()
        vm.invite(vm.s.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(2, api.inviteKeys.distinct().size)
    }

    @Test
    fun `tat nhac no goi moi lop, bam hai lan chi mot luot`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        vm.setDunning(false)
        vm.setDunning(true)
        advanceUntilIdle()
        assertEquals(listOf("profile:s1", "list:active", "dunning:e1:false", "dunning:e2:false"), api.calls)
        assertFalse(vm.s.profile!!.receivables.dunningEnabled)
        assertEquals(R.string.student_dunning_done_off, vm.s.snack!!.res)
        assertEquals(DunningSwitch(), vm.s.dunning)
    }

    @Test
    fun `mot lop loi thi bao chua tat het, thu lai chi goi lop loi`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.fail = { if (it.startsWith("dunning:e2")) ApiError.Http("", 500) else null }
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(listOf("Lý 9"), vm.s.dunning.unsaved.map { it.className })
        assertTrue(vm.s.profile!!.receivables.dunningEnabled)
        assertNull(vm.s.snack)
        api.fail = { null }
        api.calls.clear()
        vm.setDunning(vm.s.dunning.on)
        advanceUntilIdle()
        assertEquals(listOf("dunning:e2:false"), api.calls)
        assertEquals(DunningSwitch(), vm.s.dunning)
        assertEquals(R.string.student_dunning_done_off, vm.s.snack!!.res)
    }

    @Test
    fun `mat phan hoi nhung da vao thi bao xong, moi lop loi thi bao chua doi`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.failAfter = { if (it == "dunning:e2:false") ApiError.Timeout else null }
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(R.string.student_dunning_done_off, vm.s.snack!!.res)
        api.failAfter = { null }
        api.fail = { if (it.startsWith("dunning")) ApiError.Http("", 500) else null }
        vm.setDunning(true)
        advanceUntilIdle()
        assertEquals(R.string.student_dunning_failed, vm.s.snack!!.res)
        assertFalse(vm.s.dunning.busy)
        assertTrue(vm.s.dunning.unsaved.isEmpty())
        assertFalse(vm.s.profile!!.receivables.dunningEnabled)
    }

    @Test
    fun `tai lai cung loi thi chua ro va khoa cong tac toi khi tai lai duoc`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.fail = { ApiError.Network }
        vm.setDunning(false)
        advanceUntilIdle()
        assertTrue(vm.s.dunning.unknown)
        api.calls.clear()
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), api.calls)
        api.fail = { null }
        api.profile = api.profile!!.let { it.copy(receivables = it.receivables.withDunning(setOf("e1"), false)) }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf("Lý 9"), vm.s.dunning.unsaved.map { it.className })
    }

    @Test
    fun `lop em vua roi thi bo khoi ket qua, 429 thi dung`() = runTest {
        val vm = StudentProfileViewModel(api, "s1")
        advanceUntilIdle()
        api.fail = {
            if (it == "dunning:e1:false") {
                api.profile = student(classes = listOf("Lý 9" to true)).let { p -> p.copy(receivables = p.receivables.copy(enrollments = listOf(ReceivableEnrollmentDto("e2", "c2", "Lý 9", true)))) }
                ApiError.Http(ApiError.CONFLICT_STALE, 409)
            } else null
        }
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(R.string.student_dunning_done_off, vm.s.snack!!.res)

        api.profile = student(classes = listOf("Toán 9A" to true, "Lý 9" to true))
        vm.refresh()
        advanceUntilIdle()
        api.calls.clear()
        api.fail = { if (it.startsWith("dunning")) ApiError.Http(ApiError.RATE_LIMITED, 429) else null }
        vm.setDunning(false)
        advanceUntilIdle()
        assertEquals(listOf("dunning:e1:false", "profile:s1"), api.calls)
    }
}
