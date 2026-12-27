package vn.dayhoc.app.teacher.plan

import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.resourceStr
import vn.dayhoc.app.teacher.onboarding.Snack

private val VN = ZoneId.of("Asia/Ho_Chi_Minh")

private fun http(code: String, status: Int) = ApiError.Http(code, status)

class PlanRulesTest {
    @Test
    fun `moi trang thai theo server, ngay gio theo mui gio tenant`() {
        val free = planView(freePlan(classes = 2, students = 14), VN)
        assertEquals(PlanKind.Free, free.kind)
        assertTrue(free.canTry)
        assertFalse(planView(freePlan(trial = false), VN).canTry)
        val trial = planView(trialPlan(9), VN)
        assertEquals(PlanKind.Trial, trial.kind)
        assertEquals(LocalDateTime.of(2027, 1, 5, 14, 15), trial.endsAt?.toLocalDateTime())
        assertEquals(LocalDateTime.of(2027, 1, 5, 2, 15), planView(trialPlan(), ZoneId.of("America/New_York")).endsAt?.toLocalDateTime())
        assertEquals(PlanKind.Pro, planView(PlanUsageDto(PlanDto("pro", "active")), VN).kind)
        val expired = planView(expiredPlan(), VN)
        assertEquals(PlanKind.Expired, expired.kind)
        assertEquals(2, expired.readOnlyClasses)
    }

    @Test
    fun `sap het tinh tu 7 ngay cua server, het han thi khong con sap het`() {
        assertFalse(planView(trialPlan(8), VN).soon)
        assertTrue(planView(trialPlan(7), VN).soon)
        assertTrue(planView(trialPlan(0), VN).soon)
        assertFalse(planView(expiredPlan(), VN).soon)
    }

    @Test
    fun `gia tri la hoac thieu truong khong lam crash`() {
        assertEquals(PlanKind.Pro, planView(PlanUsageDto(PlanDto("pro", "paused", "hôm nào đó")), VN).kind)
        assertNull(planView(PlanUsageDto(PlanDto("pro", "paused", "hôm nào đó")), VN).endsAt)
        assertEquals(PlanKind.Free, planView(PlanUsageDto(PlanDto("vip", "???")), VN).kind)
        assertEquals(PlanUsageDto(PlanDto()), Json.decodeFromString<PlanUsageDto>("""{"plan":{}}"""))
    }

    @Test
    fun `so vuot lay tu chi tiet 402`() {
        assertEquals(PlanLimit(LimitKind.Class, 3, 3, over = 1), planLimit(limit402(3, 3), LimitKind.Class))
        // Hết hạn còn 5 lớp: muốn tạo thêm thì lưu trữ 3; sau khi lưu trữ một lớp thì còn 2.
        assertEquals(3, planLimit(limit402(3, 5), LimitKind.Class).over)
        assertEquals(2, planLimit(limit402(3, 4), LimitKind.Class).over)
        // Còn 3 em chưa lưu, tính cả em đang ở form.
        assertEquals(PlanLimit(LimitKind.Student, 20, 20, over = 3, count = 3), planLimit(limit402(20, 20), LimitKind.Student, unsaved = 3))
        assertEquals(2, planLimit(limit402(20, 19), LimitKind.Student, unsaved = 3).over)
    }

    private fun text(limit: PlanLimit, usage: PlanUsageDto?) = limitText(limit, usage, resourceStr)

    @Test
    fun `chu hop thoai tao lop`() {
        val one = PlanLimit(LimitKind.Class, 3, 3, 1)
        val t = text(one, freePlan())
        assertEquals("Gói Miễn phí mở tối đa 3 lớp", t.title)
        assertEquals(listOf("Bạn đang mở 3 lớp, lớp này vượt 1 lớp.", "Dùng thử Pro để mở không giới hạn lớp và học sinh. Lớp bạn vừa nhập sẽ tự lưu."), t.body)
        val used = text(PlanLimit(LimitKind.Class, 3, 5, 3), expiredPlan())
        assertEquals("Pro đã hết hạn, chỉ mở được 3 lớp", used.title)
        assertEquals("Bạn đang có 5 lớp. Muốn tạo lớp mới, cần lưu trữ 3 lớp trước.", used.body.first())
        assertTrue(used.archive)
        // Chưa kiểm tra được quyền thử: giữ tiêu đề và tình trạng.
        assertEquals(listOf("Bạn đang mở 3 lớp, lớp này vượt 1 lớp."), text(one, null).body)
    }

    @Test
    fun `chu hop thoai hoc sinh, nhieu em, hoc lai, nhap danh sach`() {
        assertEquals(
            listOf("Bạn đang có 20 em, thêm em này thì vượt 1 em.", "Dùng thử Pro để nhận không giới hạn học sinh. Em này sẽ tự lưu."),
            text(PlanLimit(LimitKind.Student, 20, 20, 1), freePlan()).body,
        )
        val many = PlanLimit(LimitKind.Student, 20, 20, 3, count = 3)
        assertEquals(
            listOf("Bạn đang có 20 em, còn 3 em chưa lưu, vượt 3 em.", "Dùng thử Pro để nhận không giới hạn học sinh. 3 em còn lại sẽ tự lưu."),
            text(many, freePlan()).body,
        )
        assertEquals(
            "Muốn thêm, hãy cho ít nhất 3 em tạm nghỉ hoặc nghỉ hẳn trong hồ sơ của em. Em nghỉ hẳn sẽ rời mọi lớp.",
            text(many, freePlan(trial = false)).body.last(),
        )
        assertEquals(
            listOf("Bạn đang có 20 em, cho em này học lại thì vượt 1 em.", "Dùng thử Pro để nhận không giới hạn học sinh."),
            text(PlanLimit(LimitKind.ReturnPreview, 20, 20, 1), freePlan()).body,
        )
        assertEquals("Dùng thử Pro để nhận không giới hạn học sinh. Lịch học lại sẽ tự lưu.", text(PlanLimit(LimitKind.Return, 20, 20, 1), freePlan()).body.last())
        val file = PlanLimit(LimitKind.Import, 20, 14, 24, count = 30)
        assertEquals(
            listOf("Bạn đang có 14 em, file có 30 em mới, vượt 24 em. Chưa em nào được lưu.", "Dùng thử Pro để nhận không giới hạn học sinh. Danh sách này sẽ tự nhập."),
            text(file, freePlan()).body,
        )
        assertEquals(
            "Bớt ít nhất 24 em trong file rồi nhập lại, hoặc cho em không còn học tạm nghỉ, nghỉ hẳn. Em nghỉ hẳn sẽ rời mọi lớp.",
            text(file, freePlan(trial = false)).body.last(),
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlanClientTest {
    private val api = FakePlanApi()
    private var pro = 0
    private val client = PlanClient(api) { pro++ }

    @Test
    fun `bat thu thanh cong thi bao de gui lai diem danh cho mo lop`() = runTest {
        assertEquals(TrialResult.Active(trialPlan()), client.startTrial())
        assertEquals(1, pro)
    }

    @Test
    fun `mat phan hoi thi thu lai cung khoa, chi mot lan dung thu`() = runTest {
        api.lost = true
        assertEquals(TrialResult.Failed(TrialProblem.Unsure), client.startTrial())
        assertTrue(client.unsure)
        assertEquals(TrialResult.Active(trialPlan()), client.startTrial())
        assertEquals(1, api.trialKeys.distinct().size)
        assertEquals(1, api.granted)
        assertFalse(client.unsure)
    }

    @Test
    fun `chua gui duoc thi bao khong co mang, tung mat phan hoi thi van la chua ro`() = runTest {
        api.trialErrors += UnknownHostException()
        assertEquals(TrialResult.Failed(TrialProblem.Offline), client.startTrial())
        assertFalse(client.unsure)
        api.trialErrors += listOf(ApiError.Timeout, UnknownHostException())
        client.startTrial()
        assertEquals(TrialResult.Failed(TrialProblem.Unsure), client.startTrial())
    }

    @Test
    fun `dang xu ly thi gui lai cung khoa toi da 3 lan cach 2 giay`() = runTest {
        repeat(4) { api.trialErrors += http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409) }
        var waited = 0
        assertEquals(TrialResult.Failed(TrialProblem.Unsure), client.startTrial { waited++ })
        assertEquals(4, api.trialKeys.size)
        assertEquals(1, api.trialKeys.distinct().size)
        assertEquals(6_000L, currentTime)
        assertEquals(3, waited)
        api.trialErrors += http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409)
        assertEquals(TrialResult.Active(trialPlan()), client.startTrial())
    }

    @Test
    fun `dang xu ly roi mat mang thi la chua ro, giu khoa`() = runTest {
        api.trialErrors += listOf(http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409), UnknownHostException())
        assertEquals(TrialResult.Failed(TrialProblem.Unsure), client.startTrial())
        assertTrue(client.unsure)
        client.startTrial()
        assertEquals(1, api.trialKeys.distinct().size)
        assertEquals(1, api.granted)
    }

    @Test
    fun `may khac vua bat thi tai lai goi, dang Pro moi coi la xong`() = runTest {
        api.usage = trialPlan()
        assertEquals(TrialResult.Active(trialPlan()), client.startTrial())
        assertEquals(1, pro)
        api.usage = freePlan()
        api.trialErrors += http(ApiError.CONFLICT_STALE, 409)
        assertEquals(TrialResult.Stale(freePlan()), client.startTrial())
        api.trialErrors += http(ApiError.CONFLICT_STALE, 409)
        api.usageError = ApiError.Network
        assertEquals(TrialResult.Stale(null), client.startTrial())
        assertEquals(1, pro)
    }

    @Test
    fun `da dung thu, qua nhanh, loi khac`() = runTest {
        api.usage = freePlan(trial = false)
        assertEquals(TrialResult.Used(freePlan(trial = false)), client.startTrial())
        api.trialErrors += http(ApiError.RATE_LIMITED, 429)
        assertEquals(TrialResult.Failed(TrialProblem.RateLimited), client.startTrial())
        api.trialErrors += http("FORBIDDEN", 403)
        assertEquals(TrialResult.Failed(TrialProblem.Failed), client.startTrial())
        assertFalse(client.unsure)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlanGateTest {
    private val api = FakePlanApi()
    private var saves = 0
    private val limit = PlanLimit(LimitKind.Class, 3, 3, 1)

    private fun TestScope.gate() = PlanGate(plan(api), this)

    @Test
    fun `con thu thi mo hop thoai, bat xong tu luu mot lan`() = runTest {
        val gate = gate()
        assertFalse(gate.open(limit) { saves++ })
        assertTrue(gate.state.value.dialog!!.canTry)
        gate.primary()
        gate.primary()
        advanceUntilIdle()
        assertEquals(1, saves)
        assertEquals(1, api.trialKeys.size)
        assertNull(gate.state.value.dialog)
        assertEquals(SaveNote.Saving, gate.state.value.note)
        assertTrue(gate.saved())
        assertNull(gate.state.value.note)
        // Lần lưu sau là lưu thường.
        assertFalse(gate.saved())
    }

    @Test
    fun `de sau giu dong bao, sua noi dung thi mat`() = runTest {
        val gate = gate()
        gate.open(limit) { saves++ }
        gate.dismiss()
        assertEquals(SaveNote.Later, gate.state.value.note)
        gate.edited()
        assertEquals(PlanGateState(), gate.state.value)
        assertEquals(0, saves)
    }

    @Test
    fun `dang bat thi khong dong duoc, dang cho thi bao dang xu ly`() = runTest {
        val hold = CompletableDeferred<Unit>()
        api.beforeTrial = { hold.await() }
        val gate = gate()
        gate.open(limit) { saves++ }
        gate.primary()
        runCurrent()
        gate.dismiss()
        assertTrue(gate.state.value.dialog!!.busy)
        api.trialErrors += http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409)
        hold.complete(Unit)
        runCurrent()
        assertEquals(TrialProblem.InProgress, gate.state.value.dialog!!.problem)
        advanceUntilIdle()
        assertEquals(1, saves)
    }

    @Test
    fun `mat phan hoi roi de sau, bam luu lai ma da la thu thi tu luu va bao Pro`() = runTest {
        api.lost = true
        val gate = gate()
        gate.open(limit) { saves++ }
        gate.primary()
        advanceUntilIdle()
        assertEquals(TrialProblem.Unsure, gate.state.value.dialog!!.problem)
        gate.dismiss()
        assertEquals(SaveNote.LaterUnsure, gate.state.value.note)
        // Bấm lưu lại và lưu được: tải lại gói mới biết đã bật.
        assertTrue(gate.saved())
    }

    @Test
    fun `luc mo ra da la Pro thi luu lai ngay, khong lap mai`() = runTest {
        api.usage = trialPlan()
        val gate = gate()
        assertTrue(gate.open(limit) { saves++ })
        assertNull(gate.state.value.dialog)
        assertFalse(gate.open(limit) { saves++ })
        assertEquals(limit, gate.state.value.dialog?.limit)
    }

    @Test
    fun `chua kiem tra duoc quyen thu thi thu lai`() = runTest {
        api.usageError = ApiError.Network
        val gate = gate()
        gate.open(limit) { saves++ }
        assertNull(gate.state.value.dialog!!.usage)
        gate.primary()
        advanceUntilIdle()
        assertNull(gate.state.value.dialog!!.usage)
        assertFalse(gate.state.value.dialog!!.busy)
        api.usageError = null
        gate.primary()
        advanceUntilIdle()
        assertTrue(gate.state.value.dialog!!.canTry)
        assertTrue(api.trialKeys.isEmpty())
    }

    @Test
    fun `da dung thu thi doi sang het quyen, ke ca khi tai lai goi loi`() = runTest {
        val gate = gate()
        gate.open(limit) { saves++ }
        api.trialErrors += http(ApiError.TRIAL_ALREADY_USED, 422)
        api.usageError = ApiError.Network
        gate.primary()
        advanceUntilIdle()
        val d = gate.state.value.dialog!!
        assertFalse(d.canTry)
        assertNull(d.problem)
        assertEquals(20, d.usage?.limits?.maxActiveStudents)
        // Nút "Đã hiểu" đóng như Để sau.
        gate.primary()
        assertEquals(SaveNote.Later, gate.state.value.note)
        assertEquals(0, saves)
    }

    @Test
    fun `goi doi ma khong phai Pro thi khong tu luu`() = runTest {
        val gate = gate()
        gate.open(limit) { saves++ }
        api.trialErrors += http(ApiError.CONFLICT_STALE, 409)
        gate.primary()
        advanceUntilIdle()
        assertEquals(TrialProblem.Changed, gate.state.value.dialog?.problem)
        assertEquals(0, saves)
    }

    @Test
    fun `luu sau khi bat Pro bi tu choi hay mat phan hoi`() = runTest {
        val gate = gate()
        val reason = Snack(text = "Ngày kết thúc không được trước ngày bắt đầu.")
        assertFalse(gate.failed(ApiError.Timeout, reason))
        gate.open(limit) { saves++ }
        gate.primary()
        advanceUntilIdle()
        assertTrue(gate.failed(ApiError.Timeout, reason))
        assertEquals(SaveNote.Unsure, gate.state.value.note)
        assertTrue(gate.state.value.lost)
        gate.edited()
        assertTrue(gate.state.value.lost)
        gate.failed(http("VALIDATION_FAILED", 422), reason)
        assertEquals(SaveNote.Rejected(reason), gate.state.value.note)
        assertFalse(gate.state.value.lost)
        gate.failed(http("VALIDATION_FAILED", 422), reason, partly = true)
        assertEquals(SaveNote.ClassPartly(reason), gate.state.value.note)
        // 429 bị chặn trước khi tới lệnh: chắc chắn chưa lưu.
        gate.failed(http(ApiError.RATE_LIMITED, 429), reason)
        assertTrue(gate.state.value.note is SaveNote.Rejected)
        assertTrue(gate.saved())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlanViewModelTest {
    private val api = FakePlanApi()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.vm() = PlanViewModel(plan(api), VN).also { advanceUntilIdle() }

    @Test
    fun `tai goi, mat mang thi bo so cu, thu lai duoc`() = runTest {
        val vm = vm()
        assertEquals(PlanKind.Free, vm.state.value.plan?.kind)
        api.usageError = ApiError.Network
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.state.value.plan)
        assertEquals(PlanLoadError.Offline, vm.state.value.error)
        api.usageError = http("INTERNAL", 500)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(PlanLoadError.Other, vm.state.value.error)
        api.usageError = null
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertEquals(3, vm.state.value.plan?.classes)
    }

    @Test
    fun `bat thu hai lan bam chi mot lenh, xong bao so ngay cua server`() = runTest {
        val vm = vm()
        vm.startTrial()
        vm.startTrial()
        advanceUntilIdle()
        assertEquals(1, api.trialKeys.size)
        assertEquals(PlanKind.Trial, vm.state.value.plan?.kind)
        assertEquals(14, vm.state.value.started)
        vm.startedShown()
        assertNull(vm.state.value.started)
    }

    @Test
    fun `mat phan hoi giu khoa, thu lai mot lan dung thu`() = runTest {
        val vm = vm()
        api.lost = true
        vm.startTrial()
        advanceUntilIdle()
        assertEquals(TrialProblem.Unsure, vm.state.value.problem)
        assertFalse(vm.state.value.starting)
        vm.startTrial()
        advanceUntilIdle()
        assertNull(vm.state.value.problem)
        assertEquals(1, api.granted)
        assertEquals(1, api.trialKeys.distinct().size)
    }

    @Test
    fun `may khac da bat, da dung thu, goi doi ma tai lai loi`() = runTest {
        val vm = vm()
        api.usage = trialPlan(13)
        vm.startTrial()
        advanceUntilIdle()
        assertEquals(PlanKind.Trial, vm.state.value.plan?.kind)

        api.usage = freePlan()
        val used = vm()
        api.usage = freePlan(trial = false)
        used.startTrial()
        advanceUntilIdle()
        assertFalse(used.state.value.plan!!.canTry)
        assertNull(used.state.value.problem)

        api.usage = freePlan()
        val stale = vm()
        api.trialErrors += http(ApiError.CONFLICT_STALE, 409)
        api.usageError = ApiError.Network
        stale.startTrial()
        advanceUntilIdle()
        assertEquals(PlanLoadError.Offline, stale.state.value.error)
    }

    @Test
    fun `dang bat thi khong tai lai, ban tai cu ve muon khong ghi de`() = runTest {
        val vm = vm()
        val calls = api.usageCalls
        vm.startTrial()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(calls, api.usageCalls)
        vm.refresh()
        assertNotEquals(PlanUiState(), vm.state.value)
        advanceUntilIdle()
        assertEquals(PlanKind.Trial, vm.state.value.plan?.kind)
    }
}
