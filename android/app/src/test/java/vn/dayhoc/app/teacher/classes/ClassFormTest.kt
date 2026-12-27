package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.RuleDto
import vn.dayhoc.app.teacher.onboarding.RulesRequest
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.plan.plan

private val START = LocalDate.of(2026, 12, 1)

private fun valid() = ClassFields(
    name = "Toán 9A", subject = "Toán", grade = 9, location = "12 Trần Phú", startDate = START,
    rows = listOf(ScheduleRow(0, 1, "17:30", 90)),
)

// Cùng ca với ClassFormTests bên iOS.
class ClassFormRulesTest {
    @Test
    fun `loi theo truong theo thu tu tren man`() {
        assertEquals(
            listOf(FormError.Name, FormError.Subject, FormError.Grade, FormError.StartDate),
            formErrors(ClassFields()),
        )
        assertEquals(emptyList<FormError>(), formErrors(valid()))
        assertEquals(emptyList<FormError>(), formErrors(valid().copy(online = true, location = "")))
        // Lớp tại chỗ không bắt buộc địa điểm (quyết định PO).
        assertEquals(emptyList<FormError>(), formErrors(valid().copy(location = " ")))
        assertEquals(listOf(FormError.EndDate), formErrors(valid().copy(endDate = START.minusDays(1))))
        assertEquals(listOf(FormError.Capacity), formErrors(valid().copy(capacity = "0")))
        assertEquals(listOf(FormError.Rows), formErrors(valid().copy(rows = listOf(ScheduleRow(0, null)))))
        assertEquals(emptyList<FormError>(), formErrors(valid().copy(rows = emptyList())))
        assertEquals(listOf(FormError.Amount), formErrors(valid().copy(feeType = FeeTypes.MONTHLY, amount = "0")))
        // Để trống số tiền = chưa có học phí, kể cả Trọn khóa.
        assertEquals(emptyList<FormError>(), formErrors(valid().copy(feeType = FeeTypes.COURSE, amount = "")))
        assertEquals(
            listOf(FormError.CourseNeedsSchedule),
            formErrors(valid().copy(feeType = FeeTypes.COURSE, amount = "3000000")),
        )
    }

    @Test
    fun `man sua chi chan luu boi loi cua khoi minh`() {
        val bad = ClassFields(rows = listOf(ScheduleRow(0, null)), feeType = FeeTypes.MONTHLY, amount = "0")
        assertEquals(
            listOf(FormError.Name, FormError.Subject, FormError.Grade, FormError.StartDate),
            formErrors(bad, ClassSection.Info),
        )
        assertEquals(listOf(FormError.Rows), formErrors(bad, ClassSection.Schedule))
        assertEquals(listOf(FormError.Amount), formErrors(bad, ClassSection.Fee))
        assertEquals(formErrors(bad), formErrors(bad, null))
        // Trọn khóa thiếu ngày kết thúc thuộc khối Học phí (server cũng kiểm khi sửa ngày ở J02).
        assertEquals(
            listOf(FormError.CourseNeedsSchedule),
            formErrors(valid().copy(feeType = FeeTypes.COURSE, amount = "3000000"), ClassSection.Fee),
        )
    }

    @Test
    fun `tao lop bo truong trong, sua chi gui truong doi va gui null khi xoa`() {
        val body = createBody("id1", valid().copy(name = " Toán 9A "))
        assertEquals(JsonPrimitive("Toán 9A"), body["name"])
        assertEquals(JsonPrimitive("offline"), body["mode"])
        assertFalse("capacity" in body)
        assertFalse("endDate" in body)
        assertFalse("location" in createBody("id1", valid().copy(location = " ")))

        val old = valid().copy(capacity = "20")
        assertNull(infoPatch(old, old))
        val patch = infoPatch(old, old.copy(capacity = "", online = true))!!
        assertEquals(setOf("capacity", "mode"), patch.keys)
        assertEquals(JsonNull, patch["capacity"])
        assertEquals(JsonNull, infoPatch(old, old.copy(location = ""))!!["location"])
    }

    @Test
    fun `hoc phi chi gui khi doi, quy tac theo kieu, bo hoc phi gui null`() {
        val base = valid()
        assertNull(feePatch(base, base.copy(chargeExcused = false))) // chưa nhập số tiền: chưa có học phí, công tắc không tính
        assertNull(feePatch(base, base.copy(feeType = FeeTypes.MONTHLY)))
        val per = feePatch(base, base.copy(feeType = FeeTypes.PER_SESSION, amount = "200000", chargeExcused = false))!!
        assertEquals(JsonPrimitive(200000L), per["feeAmount"])
        assertEquals(setOf("chargeExcused", "chargeUnexcused"), per["feeRules"]!!.jsonObject.keys)
        val withFee = base.copy(feeType = FeeTypes.MONTHLY, amount = "800000")
        assertNull(feePatch(withFee, withFee.copy(chargeExcused = false)))
        assertEquals(setOf("deductCancelled"), feePatch(base, withFee)!!["feeRules"]!!.jsonObject.keys)
        val clear = feePatch(withFee, withFee.copy(amount = ""))!!
        assertEquals(JsonNull, clear["feeType"])
        assertEquals(JsonNull, clear["feeAmount"])
    }

    @Test
    fun `dem so buoi tu ngay bat dau toi het ngay ket thuc`() {
        val rules = listOf(RuleDto(1, "17:30", 90), RuleDto(3, "18:00", 90))
        // 30/11/2026 là thứ Hai; tới hết 24/01/2027 có 8 tuần trọn: 16 buổi (như Figma I06).
        assertEquals(16, sessionCount(rules, LocalDate.of(2026, 11, 30), LocalDate.of(2027, 1, 24)))
        assertEquals(0, sessionCount(rules, START, START.minusDays(1)))
    }

    @Test
    fun `trung gio voi lop khac, bo qua chinh lop dang sua`() {
        val other = ClassDto("o1", "Lý 8", "Lý", 8, "offline", scheduleRules = listOf(ClassRuleDto(1, "18:30", 60)))
        val rows = listOf(ScheduleRow(0, 1, "17:30", 90))
        val c = clashWith(rows, listOf(other), null)!!
        assertEquals("Lý 8", c.name)
        assertEquals(RuleDto(1, "17:30", 90), c.mine)
        assertEquals("18:30", c.theirs.startTime)
        assertNull(clashWith(rows, listOf(other), "o1"))
        assertNull(clashWith(listOf(ScheduleRow(0, 1, "17:30", 60)), listOf(other), null)) // 18:30 chạm mép, không chồng
        assertNull(clashWith(listOf(ScheduleRow(0, 2, "18:30", 60)), listOf(other), null))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClassFormViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun fill(vm: ClassFormViewModel, f: (ClassFields) -> ClassFields = { it }) =
        vm.update { f(valid().copy(rows = it.rows.map { r -> r.copy(weekday = 1) })) }

    @Test
    fun `form loi thi khong goi API`() = runTest {
        val api = FakeClassesApi()
        val vm = ClassFormViewModel(api, plan(), null) { START }
        advanceUntilIdle()
        assertFalse(vm.save())
        advanceUntilIdle()
        assertEquals(listOf("list:active"), api.calls)
        assertTrue(FormError.Name in vm.state.value.errors)
    }

    @Test
    fun `tao lop goi tao, lich, hoc phi theo thu tu`() = runTest {
        val api = FakeClassesApi()
        val vm = ClassFormViewModel(api, plan(), null) { START }
        advanceUntilIdle()
        fill(vm) { it.copy(feeType = FeeTypes.PER_SESSION, amount = "150000") }
        assertTrue(vm.save())
        advanceUntilIdle()
        assertEquals(listOf("list:active", "create", "rules", "fee"), api.calls)
        assertEquals(RulesRequest(listOf(RuleDto(1, "17:30", 90))), api.bodies[1])
        assertEquals(ClassFormDone.Created, vm.state.value.done)
    }

    @Test
    fun `loi giua chung thi bam lai chay tiep, khong tao lop lan hai`() = runTest {
        val api = FakeClassesApi()
        var rulesFail = true
        api.fail = { if (it == "rules" && rulesFail) ApiError.Network else null }
        val vm = ClassFormViewModel(api, plan(), null) { START }
        advanceUntilIdle()
        fill(vm)
        vm.save()
        advanceUntilIdle()
        assertNull(vm.state.value.done)
        assertTrue(vm.state.value.snack != null)

        rulesFail = false
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("list:active", "create", "rules", "rules"), api.calls)
        assertEquals(ClassFormDone.Created, vm.state.value.done)
    }

    @Test
    fun `sua lop chi gui phan doi`() = runTest {
        val api = FakeClassesApi()
        api.detail = ClassDetailDto(
            "c1", "Toán 9A", "Toán", 9, "offline", location = "12 Trần Phú", startDate = "2026-12-01",
            feeType = FeeTypes.PER_SESSION, feeAmount = 150000,
            scheduleRules = listOf(ClassRuleDto(1, "17:30", 90)),
        )
        val vm = ClassFormViewModel(api, plan(), "c1") { START }
        advanceUntilIdle()
        assertEquals("Toán 9A", vm.state.value.fields.name)

        vm.save()
        advanceUntilIdle()
        assertEquals(setOf("get", "list:active"), api.calls.toSet()) // không đổi gì: không gửi lệnh ghi
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `sua hoc phi chi goi PATCH hoc phi`() = runTest {
        val api = FakeClassesApi()
        api.detail = ClassDetailDto(
            "c1", "Toán 9A", "Toán", 9, "online", startDate = "2026-12-01",
            scheduleRules = listOf(ClassRuleDto(1, "17:30", 90)),
        )
        val vm = ClassFormViewModel(api, plan(), "c1") { START }
        advanceUntilIdle()
        vm.update { it.copy(feeType = FeeTypes.MONTHLY, amount = "800000") }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("fee"), api.calls.filter { it in setOf("info", "rules", "fee") })
        val body = api.bodies.last() as JsonObject
        assertEquals(JsonPrimitive("monthly"), body["feeType"])
    }

    @Test
    fun `o hoc phi nhan so dan vao, qua tran thi khong nhan, so 0 van bao loi`() = runTest {
        val api = FakeClassesApi().also(::perSessionClass)
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        fun amount() = vm.state.value.fields.amount
        vm.setAmount("500.000,00")
        assertEquals("500000", amount())
        listOf("1000000001", "10000000000", "9".repeat(30)).forEach {
            vm.setAmount(it)
            assertEquals("500000", amount())
        }
        vm.setAmount("1.000.000.000")
        assertEquals("1000000000", amount())
        // Không được hiểu thành ô trống, vì trống = bỏ học phí.
        vm.setAmount("0")
        assertFalse(vm.save())
        assertEquals(listOf(FormError.Amount), vm.state.value.errors)
    }

    private fun perSessionClass(api: FakeClassesApi) {
        api.detail = ClassDetailDto(
            "c1", "Toán 9A", "Toán", 9, "offline", location = "12 Trần Phú", startDate = "2026-12-01",
            feeType = FeeTypes.PER_SESSION, feeAmount = 200000,
            scheduleRules = listOf(ClassRuleDto(1, "17:30", 90)),
        )
    }

    private val writes = setOf("info", "rules", "fee")

    @Test
    fun `man Thong tin lop chi gui PATCH thong tin`() = runTest {
        val api = FakeClassesApi().also(::perSessionClass)
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Info) { START }
        advanceUntilIdle()
        vm.update { it.copy(name = "Toán 9B", capacity = "20") }
        assertTrue(vm.save())
        advanceUntilIdle()
        assertEquals(listOf("info"), api.calls.filter { it in writes })
        assertEquals("""{"name":"Toán 9B","capacity":20}""", api.bodies.last().toString())
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `man Lich hoc chi gui PUT lich`() = runTest {
        val api = FakeClassesApi().also(::perSessionClass)
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Schedule) { START }
        advanceUntilIdle()
        vm.addRow()
        vm.updateRow(1) { it.copy(weekday = 3, start = "18:00") }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("rules"), api.calls.filter { it in writes })
        assertEquals(RulesRequest(listOf(RuleDto(1, "17:30", 90), RuleDto(3, "18:00", 90))), api.bodies.last())
    }

    @Test
    fun `man Hoc phi gui quy tac buoi vang qua PATCH hoc phi`() = runTest {
        val api = FakeClassesApi().also(::perSessionClass)
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        vm.update { it.copy(chargeExcused = false) }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("fee"), api.calls.filter { it in writes })
        assertEquals(
            """{"feeType":"per_session","feeAmount":200000,"feeRules":{"chargeExcused":false,"chargeUnexcused":true}}""",
            api.bodies.last().toString(),
        )
    }

    @Test
    fun `loi o khoi khac khong chan luu man dang sua`() = runTest {
        val api = FakeClassesApi()
        // Dữ liệu cũ có sức chứa sai: màn Học phí vẫn lưu được.
        api.detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "offline", capacity = 0, startDate = "2026-12-01")
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        vm.update { it.copy(feeType = FeeTypes.MONTHLY, amount = "800000") }
        assertTrue(vm.save())
        advanceUntilIdle()
        assertEquals(listOf("fee"), api.calls.filter { it in writes })
        assertTrue(vm.state.value.errors.isEmpty())

        val info = ClassFormViewModel(api, plan(), "c1", ClassSection.Info) { START }
        advanceUntilIdle()
        assertFalse(info.save())
        assertEquals(listOf(FormError.Capacity), info.state.value.errors)
    }

    /** Lần tạo đầu mất mạng (server vẫn tạo), giáo viên sửa form rồi lưu lại → CONFLICT_STALE. */
    private suspend fun kotlinx.coroutines.test.TestScope.staleRetry(api: FakeClassesApi, vm: ClassFormViewModel) {
        var creates = 0
        val getFails = api.fail
        api.fail = { name ->
            when (name) {
                "create" -> if (creates++ == 0) ApiError.Network else ApiError.Http(ApiError.CONFLICT_STALE, 409)
                else -> getFails(name)
            }
        }
        advanceUntilIdle()
        fill(vm) { it.copy(online = true, location = "", capacity = "30", endDate = START.plusMonths(2)) }
        vm.save()
        advanceUntilIdle()
        // Đổi về tại chỗ, bỏ sức chứa và ngày kết thúc: các giá trị trống/mặc định này phải được gửi.
        vm.update { it.copy(online = false, location = "12 Trần Phú", capacity = "", endDate = null) }
        vm.save()
        advanceUntilIdle()
    }

    @Test
    fun `tao lai gap CONFLICT_STALE thi lay ban server lam moc, gui ca truong da xoa`() = runTest {
        val api = FakeClassesApi()
        api.detail = ClassDetailDto(
            "x", "Toán 9A", "Toán", 9, "online", capacity = 30, startDate = "2026-12-01", endDate = "2027-02-01",
        )
        val vm = ClassFormViewModel(api, plan(), null) { START }
        staleRetry(api, vm)

        assertEquals(ClassFormDone.Created, vm.state.value.done)
        val info = api.bodies.filterIsInstance<JsonObject>().last { "mode" in it }
        assertEquals(JsonPrimitive("offline"), info["mode"])
        assertEquals(JsonPrimitive("12 Trần Phú"), info["location"])
        assertEquals(JsonNull, info["capacity"])
        assertEquals(JsonNull, info["endDate"])
        assertFalse("name" in info) // trùng server: không gửi
    }

    @Test
    fun `CONFLICT_STALE ma khong tai duoc lop thi gui lai du thong tin`() = runTest {
        val api = FakeClassesApi()
        api.fail = { if (it == "get") ApiError.Network else null }
        val vm = ClassFormViewModel(api, plan(), null) { START }
        staleRetry(api, vm)

        assertEquals(ClassFormDone.Created, vm.state.value.done)
        val info = api.bodies.filterIsInstance<JsonObject>().last { "mode" in it }
        assertEquals(setOf("name", "subject", "grade", "mode", "location", "capacity", "startDate", "endDate"), info.keys)
        assertEquals(JsonNull, info["capacity"])
        assertEquals(JsonNull, info["endDate"])
    }

    @Test
    fun `ngay server tra sai dinh dang thi bao tai loi, khong crash`() = runTest {
        val api = FakeClassesApi()
        api.detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "online", startDate = "01/12/2026")
        val vm = ClassFormViewModel(api, plan(), "c1") { START }
        advanceUntilIdle()
        assertTrue(vm.state.value.loadFailed)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun `form co thay doi chua luu thi hoi truoc khi dong`() = runTest {
        val api = FakeClassesApi()
        api.detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "online", startDate = "2026-12-01")
        val create = ClassFormViewModel(api, plan(), null) { START }
        val edit = ClassFormViewModel(api, plan(), "c1") { START }
        advanceUntilIdle()
        assertFalse(create.hasUnsavedChanges())
        assertFalse(edit.hasUnsavedChanges())

        create.update { it.copy(name = "Lý 8") }
        edit.update { it.copy(name = "Toán 9B") }
        assertTrue(create.hasUnsavedChanges())
        assertTrue(edit.hasUnsavedChanges())
    }
}
