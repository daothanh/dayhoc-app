package vn.dayhoc.app.parent

import java.time.Instant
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

/** P04 (cùng ca với `AbsenceModelTests` bên iOS): tải hai tuần, gửi 201/200, giữ khóa khi thử lại, lỗi 409/404/429/403, ngoại tuyến. */
@OptIn(ExperimentalCoroutinesApi::class)
class AbsenceViewModelTest {
    private val api = FakeParentApi()
    private val online = FakeOnline()
    private val now = Instant.parse("2026-12-16T12:00:00Z")

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        api.attendanceWeek = { id, w ->
            if (w == null) {
                week(id, listOf(session(17, status = "planned"), session(18, status = "planned")))
            } else {
                FamilyWeekDto(id, "2026-12-21", "2026-12-27", FamilySummaryDto(), listOf(session(22, status = "planned")))
            }
        }
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(preferred: String? = null) = AbsenceViewModel(api, "a", preferred, online, { now }, VN)

    private fun AbsenceViewModel.fill(reason: AbsenceReason = AbsenceReason.Sick, note: String = "") {
        setReason(reason)
        setNote(note)
    }

    @Test
    fun `tai bao vang, tuan nay va tuan sau, chon san buoi gan nhat chua bao`() = runTest {
        api.absenceList = { listOf(absence("s1718")) }
        val vm = vm()
        assertEquals(AbsencePhase.Loading, vm.state.value.phase)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(AbsencePhase.Form, s.phase)
        assertEquals(listOf("absences:a", "attendance:a", "attendance:a:2026-12-21"), api.calls - "students")
        assertTrue("students" in api.calls)
        assertEquals(listOf("s1718", "s1818", "s2218"), s.options.map { it.sessionId })
        assertEquals("s1818", s.selectedId)
        assertFalse(s.canSubmit)
        assertFalse(s.hasInput)

        vm.select("s1718") // đã báo: không chọn được
        assertEquals("s1818", vm.state.value.selectedId)
    }

    @Test
    fun `dong hoc phi theo lop cua buoi dang chon, doi buoi khac lop thi doi theo`() = runTest {
        api.attendanceWeek = { id, w ->
            if (w == null) week(id, listOf(session(17, status = "planned"), session(18, status = "planned").copy(classId = "k2"), session(19, status = "planned").copy(classId = "k3")))
            else week(id)
        }
        api.students = {
            FamilyStudentListDto(listOf(FamilyStudentDto("a", "An", listOf(
                FamilyClassDto("k1", "Toán 9A", "Cô Lan", chargeExcused = true),
                FamilyClassDto("k2", "Lý 8", "Cô Lan", chargeExcused = false),
                FamilyClassDto("k3", "Văn 7", "Cô Lan"), // backend cũ: thiếu trường
            ))))
        }
        val vm = vm()
        advanceUntilIdle()
        assertEquals("s1718", vm.state.value.selectedId)
        assertEquals(R.string.absence_fee_charged, vm.state.value.feeNotice)
        vm.select("s1818")
        assertEquals(R.string.absence_fee_free, vm.state.value.feeNotice)
        vm.select("s1918")
        assertEquals(R.string.absence_fee_notice, vm.state.value.feeNotice)
    }

    @Test
    fun `khong tai duoc danh sach con hoac khong thay lop thi cau chung`() = runTest {
        api.students = { throw ApiError.Network }
        val failed = vm()
        advanceUntilIdle()
        assertEquals(AbsencePhase.Form, failed.state.value.phase)
        assertEquals(R.string.absence_fee_notice, failed.state.value.feeNotice)

        api.students = { FamilyStudentListDto(listOf(FamilyStudentDto("a", "An", listOf(FamilyClassDto("other", "Lý 8", "Cô Lan", chargeExcused = true))))) }
        val missing = vm()
        advanceUntilIdle()
        assertEquals(R.string.absence_fee_notice, missing.state.value.feeNotice)
    }

    @Test
    fun `tai lai ma danh sach con loi thi giu dong hoc phi cu`() = runTest {
        api.students = { FamilyStudentListDto(listOf(FamilyStudentDto("a", "An", listOf(FamilyClassDto("k1", "Toán 9A", "Cô Lan", chargeExcused = false))))) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(R.string.absence_fee_free, vm.state.value.feeNotice)
        api.students = { throw ApiError.Network }
        vm.load(keepSelection = true)
        advanceUntilIdle()
        assertEquals(R.string.absence_fee_free, vm.state.value.feeNotice)
    }

    @Test
    fun `buoi chon san tu route duoc giu`() = runTest {
        val vm = vm(preferred = "s2218")
        advanceUntilIdle()
        assertEquals("s2218", vm.state.value.selectedId)
    }

    @Test
    fun `khong con buoi thi Form rong, loi tai thi Failed va Thu lai`() = runTest {
        api.attendanceWeek = { id, _ -> week(id) }
        val empty = vm()
        advanceUntilIdle()
        assertTrue(empty.state.value.options.isEmpty())

        var fail = true
        api.absenceList = { if (fail) throw ApiError.Network else emptyList() }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(AbsencePhase.Failed, vm.state.value.phase)
        fail = false
        vm.load()
        advanceUntilIdle()
        assertEquals(AbsencePhase.Form, vm.state.value.phase)
    }

    @Test
    fun `gui 201 thi Done, body du truong, ghi chu rong khong gui`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.fill()
        assertTrue(vm.state.value.canSubmit)
        assertTrue(vm.state.value.hasInput)
        vm.submit()
        assertTrue(vm.state.value.sending)
        advanceUntilIdle()
        assertEquals(AbsencePhase.Done, vm.state.value.phase)
        assertEquals(AbsenceRequestBody("s1718", "a", "sick", null), api.reportBodies.single())
        assertFalse(vm.state.value.hasInput)
    }

    @Test
    fun `gui 200 ban da co cung la thanh cong, ghi chu Khac duoc trim`() = runTest {
        api.report = { absence(it.sessionId, id = "existing") }
        val vm = vm()
        advanceUntilIdle()
        vm.fill(AbsenceReason.Other, "  Đi khám  ")
        vm.submit()
        advanceUntilIdle()
        assertEquals(AbsencePhase.Done, vm.state.value.phase)
        assertEquals("existing", vm.state.value.done?.id)
        assertEquals("Đi khám", api.reportBodies.single().note)
    }

    @Test
    fun `loi mang giu khoa khi thu lai, loi khac doi khoa`() = runTest {
        api.report = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        vm.fill()
        vm.submit()
        advanceUntilIdle()
        assertEquals(AbsenceError.Network, vm.state.value.error)
        assertEquals(AbsencePhase.Form, vm.state.value.phase)
        vm.errorShown()
        api.report = { throw ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409) }
        vm.submit()
        advanceUntilIdle()
        api.report = { throw ApiError.Http("INTERNAL", 503) }
        vm.submit()
        advanceUntilIdle()
        assertEquals(1, api.reportKeys.distinct().size)

        api.report = { throw ApiError.Http(ApiError.RATE_LIMITED, 429) }
        vm.submit()
        advanceUntilIdle()
        assertEquals(AbsenceError.RateLimited, vm.state.value.error)
        // 429 không cho biết lần trước đã ghi chưa: vẫn khóa cũ. 422 là từ chối hẳn: lần sau khóa mới.
        api.report = { throw ApiError.Http(ApiError.VALIDATION_FAILED, 422) }
        vm.submit()
        advanceUntilIdle()
        assertEquals(1, api.reportKeys.distinct().size)
        api.report = { absence(it.sessionId) }
        vm.submit()
        advanceUntilIdle()
        assertEquals(2, api.reportKeys.distinct().size)
        assertEquals(AbsencePhase.Done, vm.state.value.phase)
    }

    @Test
    fun `409 da bat dau, buoi huy, 404 thi bao va tai lai danh sach`() = runTest {
        for ((err, expected) in listOf(
            ApiError.Http("ABSENCE_SESSION_STARTED", 409) to AbsenceError.Started,
            ApiError.Http("SESSION_CANCELLED", 409) to AbsenceError.Cancelled,
            ApiError.Http("NOT_FOUND", 404) to AbsenceError.NotFound,
        )) {
            api.calls.clear()
            api.report = { throw err }
            val vm = vm()
            advanceUntilIdle()
            vm.fill()
            vm.submit()
            advanceUntilIdle()
            assertEquals(expected, vm.state.value.error)
            assertEquals(AbsencePhase.Form, vm.state.value.phase)
            assertEquals(2, api.calls.count { it == "absences:a" })
            // Tải lại giữ lý do đã chọn.
            assertEquals(AbsenceReason.Sick, vm.state.value.reason)
        }
    }

    @Test
    fun `403 CONSENT_REQUIRED thi dong man`() = runTest {
        api.report = { throw consentRequired() }
        val vm = vm()
        advanceUntilIdle()
        vm.fill()
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.consentRequired)

        api.absenceList = { throw consentRequired() }
        val vm2 = vm()
        advanceUntilIdle()
        assertTrue(vm2.state.value.consentRequired)
    }

    @Test
    fun `ngoai tuyen thi khong gui duoc`() = runTest {
        online.online.value = false
        val vm = vm()
        advanceUntilIdle()
        vm.fill()
        assertTrue(vm.state.value.offline)
        assertFalse(vm.state.value.canSubmit)
        vm.submit()
        advanceUntilIdle()
        assertTrue(api.reportBodies.isEmpty())
        online.online.value = true
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `ghi chu cat o 300 ky tu`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.setNote("a".repeat(400))
        assertEquals(ABSENCE_NOTE_MAX, vm.state.value.note.length)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `doi ly do sau loi mang thi khoa moi, giu nguyen body thi giu khoa`() = runTest {
        api.report = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        vm.fill(AbsenceReason.Sick)
        vm.submit()
        advanceUntilIdle()
        vm.submit()
        advanceUntilIdle()
        assertEquals(1, api.reportKeys.distinct().size)
        vm.setReason(AbsenceReason.Family)
        vm.submit()
        advanceUntilIdle()
        assertEquals(2, api.reportKeys.distinct().size)
        vm.setNote("thêm ghi chú")
        vm.submit()
        advanceUntilIdle()
        assertEquals(3, api.reportKeys.distinct().size)
    }

    @Test
    fun `ghi chu dem UTF-16 va khong cat doi emoji`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.setNote("a".repeat(299) + "😀")
        assertEquals("a".repeat(299), vm.state.value.note)
        vm.setNote("a".repeat(298) + "😀")
        assertEquals(ABSENCE_NOTE_MAX, vm.state.value.note.length)
        vm.fill(AbsenceReason.Sick, "a".repeat(298) + "😀")
        assertTrue(vm.state.value.canSubmit)
    }
}
