package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.RuleDto
import vn.dayhoc.app.teacher.onboarding.RulesRequest
import vn.dayhoc.app.teacher.plan.plan

private val START = LocalDate.of(2026, 12, 1)
private val WRITES = setOf("info", "rules", "rules:dry", "fee", "fee:dry")

private fun detail(firstAttendedOn: String? = null) = ClassDetailDto(
    "c1", "Toán 9A", "Toán", 9, "offline", location = "12 Trần Phú", startDate = "2026-12-01",
    feeType = FeeTypes.PER_SESSION, feeAmount = 200000,
    scheduleRules = listOf(ClassRuleDto(1, "17:30", 90)),
    firstAttendedOn = firstAttendedOn,
)

private val FEE_CHANGE = FeeChangeDto(
    FeeSnapshotDto(FeeTypes.PER_SESSION, 200000, FeeRulesDto()),
    FeeSnapshotDto(FeeTypes.MONTHLY, 800000, FeeRulesDto()),
    appliesFromPeriod = "2027-01",
    overrideCount = 3,
)

// Xem trước tác động khi sửa lịch (J03→J04), học phí (J05→J06), khóa ngày bắt đầu (J02). Cùng ca với iOS.
@OptIn(ExperimentalCoroutinesApi::class)
class ClassImpactViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun FakeClassesApi.writes() = calls.filter { it in WRITES }

    @Test
    fun `sua lich chay thu, mo sheet J04, xac nhan gui that cung lich`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(); impact = ScheduleImpactDto(6, 0, 0, 2, "2026-12-16", 18) }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Schedule) { START }
        advanceUntilIdle()
        vm.updateRow(0) { it.copy(start = "18:00") }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("rules:dry"), api.writes())
        val rules = listOf(RuleDto(1, "18:00", 90))
        assertEquals(RulesRequest(rules, dryRun = true), api.bodies.last())
        assertNull(api.writeKeys.last()) // chạy thử không gửi Idempotency-Key
        assertEquals(6, vm.state.value.schedulePreview!!.sessionsChanged)
        assertNull(vm.state.value.done)

        // Lần thật mất mạng: bấm lại dùng lại khóa, không chạy thử lại.
        var fail = true
        api.fail = { if (it == "rules" && fail) ApiError.Network else null }
        vm.confirmSchedule()
        advanceUntilIdle()
        assertNull(vm.state.value.schedulePreview)
        assertNull(vm.state.value.done)
        fail = false
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("rules:dry", "rules", "rules"), api.writes())
        assertEquals(RulesRequest(rules), api.bodies.last())
        val (k1, k2) = api.writeKeys.takeLast(2)
        assertNotNull(k1)
        assertEquals(k1, k2)
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `lich khong doi buoi nao thi luu thang`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(); impact = ScheduleImpactDto(sessionsKept = 3) }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Schedule) { START }
        advanceUntilIdle()
        vm.updateRow(0) { it.copy(duration = 120) }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("rules:dry", "rules"), api.writes())
        assertNull(vm.state.value.schedulePreview)
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `dong sheet J04 thi khong ghi gi`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(); impact = ScheduleImpactDto(sessionsRemoved = 2, firstAffectedOn = "2026-12-16") }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Schedule) { START }
        advanceUntilIdle()
        vm.removeRow(0)
        vm.save()
        advanceUntilIdle()
        vm.dismissPreview()
        advanceUntilIdle()
        assertEquals(listOf("rules:dry"), api.writes())
        assertNull(vm.state.value.schedulePreview)
        assertFalse(vm.state.value.saving)
    }

    @Test
    fun `sua hoc phi chay thu, mo J06, mac dinh giu gia rieng`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(); feeChange = FEE_CHANGE }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        vm.update { it.copy(feeType = FeeTypes.MONTHLY, amount = "800000") }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("fee:dry"), api.writes())
        assertEquals(
            """{"feeType":"monthly","feeAmount":800000,"feeRules":{"deductCancelled":false},"dryRun":true}""",
            api.bodies.last().toString(),
        )
        assertNull(api.writeKeys.last())
        assertEquals(FEE_CHANGE, vm.state.value.feePreview)
        assertFalse(vm.state.value.clearOverrides)

        vm.confirmFee()
        advanceUntilIdle()
        assertEquals(listOf("fee:dry", "fee"), api.writes())
        assertEquals("""{"feeType":"monthly","feeAmount":800000,"feeRules":{"deductCancelled":false}}""", api.bodies.last().toString())
        assertNotNull(api.writeKeys.last())
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `chon bo gia rieng thi gui feeOverrides clear`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(); feeChange = FEE_CHANGE }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        vm.update { it.copy(amount = "250000") }
        vm.save()
        advanceUntilIdle()
        vm.setClearOverrides(true)
        vm.confirmFee()
        advanceUntilIdle()
        assertEquals(listOf("fee:dry", "fee"), api.writes())
        assertEquals(
            """{"feeType":"per_session","feeAmount":250000,"feeRules":{"chargeExcused":true,"chargeUnexcused":true},"feeOverrides":"clear"}""",
            api.bodies.last().toString(),
        )
    }

    @Test
    fun `server khong tra feeChange thi luu thang`() = runTest {
        val api = FakeClassesApi().apply { detail = detail() }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Fee) { START }
        advanceUntilIdle()
        vm.update { it.copy(amount = "250000") }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("fee:dry", "fee"), api.writes())
        assertNull(vm.state.value.feePreview)
        assertEquals(ClassFormDone.Saved, vm.state.value.done)
    }

    @Test
    fun `tao lop khong chay thu`() = runTest {
        val api = FakeClassesApi().apply { impact = ScheduleImpactDto(sessionsAdded = 8, firstAffectedOn = "2026-12-01"); feeChange = FEE_CHANGE }
        val vm = ClassFormViewModel(api, plan(), null) { START }
        advanceUntilIdle()
        vm.update { it.copy(name = "Toán 9A", subject = "Toán", grade = 9, location = "12 Trần Phú", amount = "150000", rows = it.rows.map { r -> r.copy(weekday = 1) }) }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("rules", "fee"), api.writes())
        assertEquals(ClassFormDone.Created, vm.state.value.done)
    }

    @Test
    fun `lop da diem danh thi khoa ngay bat dau`() = runTest {
        val api = FakeClassesApi().apply { detail = detail(firstAttendedOn = "2026-12-03") }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Info) { START }
        advanceUntilIdle()
        assertTrue(vm.state.value.startLocked)

        api.detail = detail()
        val open = ClassFormViewModel(api, plan(), "c1", ClassSection.Info) { START }
        advanceUntilIdle()
        assertFalse(open.state.value.startLocked)
    }

    @Test
    fun `409 CLASS_HAS_ATTENDANCE khoa o va tra ngay cu`() = runTest {
        val api = FakeClassesApi().apply { detail = detail() }
        api.fail = { if (it == "info") ApiError.Http(ApiError.CLASS_HAS_ATTENDANCE, 409) else null }
        val vm = ClassFormViewModel(api, plan(), "c1", ClassSection.Info) { START }
        advanceUntilIdle()
        vm.update { it.copy(startDate = START.plusDays(7)) }
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.startLocked)
        assertEquals(START, s.fields.startDate)
        assertEquals(R.string.class_form_start_locked, s.snack!!.res)
        assertNull(s.done)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClassReadOnlyViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `lop chi doc khong goi ghi, bao snackbar, luu tru van duoc`() = runTest {
        val api = FakeClassesApi().apply {
            detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "offline", startDate = "2026-12-01", readOnly = true, readOnlyReason = "plan_limit")
            roster = RosterDto(listOf(RosterItemDto("s1", "Lê Chi", "active", "not_invited", listOf(RosterGuardianDto("g1", "PH", "not_invited")))))
        }
        val vm = ClassDetailViewModel(api, "c1")
        advanceUntilIdle()
        vm.invite(vm.state.value.rows.single())
        vm.setWeeklyDigest(false)
        vm.setReminder(30)
        vm.setNotice(ParentNotice.Invoice, false)
        advanceUntilIdle()
        assertTrue(api.calls.none { it.startsWith("invite") || it in setOf("digest", "reminder", "notify") })
        assertEquals(R.string.class_settings_read_only, vm.state.value.snack!!.res)
        assertTrue(vm.state.value.detail!!.weeklyDigest)

        vm.archive()
        advanceUntilIdle()
        assertTrue("archive" in api.calls)
    }
}
