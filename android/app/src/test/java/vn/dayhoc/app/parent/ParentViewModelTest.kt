package vn.dayhoc.app.parent

import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.NotificationTarget

/** NA-11a: P01a, tab Con (0/1/≥2 con), đổi con, lỗi và Thử lại, 403 CONSENT_REQUIRED ở mọi lời gọi gia đình. */
@OptIn(ExperimentalCoroutinesApi::class)
class ParentViewModelTest {
    private val api = FakeParentApi()
    private val selected = MutableStateFlow<String?>(null)
    private val now = Instant.parse("2026-12-16T12:00:00Z")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ParentViewModel(api, selected, { now }, VN)

    @Test
    fun `khong co con thi Ready rong, khong goi diem danh`() = runTest {
        val vm = vm()
        assertEquals(ParentPhase.Loading, vm.state.value.phase)
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        assertTrue(vm.state.value.children.isEmpty())
        assertNull(vm.state.value.selected)
        assertEquals(listOf("students"), api.familyCalls)
    }

    @Test
    fun `mot con thi chon san va tai tuan`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.attendance = { week(it, listOf(session(15, attendance = "present")), FamilySummaryDto(present = 1)) }
        val vm = vm()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("a", s.selectedId)
        assertEquals("a", selected.value)
        assertEquals(DayMark.Present, s.week!!.days[1].mark)
        assertEquals(1 to 1, s.week!!.attended to s.week!!.recorded)
        assertFalse(s.weekLoading)
    }

    @Test
    fun `con dang nghi thi khong hoi lich va bao vang, doi sang con dang hoc thi co`() = runTest {
        selected.value = "a"
        api.students = { FamilyStudentListDto(listOf(child("a").copy(status = "paused", statusEffectiveOn = "2026-12-27"), child("b"), child("c").copy(classes = emptyList(), status = "left", teacherName = "Cô Lan"))) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals("a", vm.state.value.selectedId)
        assertFalse(vm.state.value.weekLoading)
        assertFalse(vm.state.value.weekFailed)
        assertNull(vm.state.value.week)
        assertFalse(api.calls.any { it.startsWith("attendance") || it.startsWith("absences") })
        assertEquals("Cô Lan", classLine(vm.state.value.children[2]))
        vm.select("b")
        advanceUntilIdle()
        assertEquals(listOf("students", "attendance:b"), api.familyCalls)
        // Đổi lại em đang nghỉ khi tuần của em kia chưa về: không hiện nhầm.
        vm.select("c")
        advanceUntilIdle()
        assertNull(vm.state.value.week)
    }

    @Test
    fun `hai con nho con da chon trong phien va doi con tai lai tuan`() = runTest {
        selected.value = "b"
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
        assertEquals("b", vm.state.value.week!!.let { "b" })

        vm.select("a")
        assertNull(vm.state.value.week)
        advanceUntilIdle()
        assertEquals("a", vm.state.value.selectedId)
        assertEquals("a", selected.value)
        assertEquals(listOf("students", "attendance:b", "attendance:a"), api.familyCalls)

        vm.select("khong-co")
        assertEquals("a", vm.state.value.selectedId)
    }

    @Test
    fun `mo em cua thong bao, em vua duoc them thi tai lai moi thay`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        val vm = vm()
        // Chạm push lúc đang tải lần đầu cũng không mất.
        vm.openChild(NotificationTarget.Child(listOf("a"), "Con a"))
        advanceUntilIdle()
        assertEquals("a", vm.state.value.selectedId)
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        vm.openChild(NotificationTarget.Child(listOf("b"), "Con b"))
        advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
        assertEquals("b", selected.value)
        assertNull(vm.state.value.gone)
        // Tin không nói em nào: giữ em đang chọn, tải lại tuần.
        vm.openChild(NotificationTarget.Child(emptyList(), null))
        advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
        assertEquals("attendance:b", api.familyCalls.last())
    }

    @Test
    fun `em khong con xem duoc thi bao mot lan, mat mang thi khong bao`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        val vm = vm()
        advanceUntilIdle()
        val target = NotificationTarget.Child(listOf("x"), "Trần Bình")
        api.students = { throw ApiError.Network }
        vm.openChild(target)
        advanceUntilIdle()
        assertEquals(ParentPhase.Failed, vm.state.value.phase)
        assertNull(vm.state.value.gone)
        // Thử lại vẫn nhớ tin vừa chạm.
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        vm.load()
        advanceUntilIdle()
        assertEquals(Gone.Child("Trần Bình"), vm.state.value.gone)
        assertEquals("a", vm.state.value.selectedId)
        vm.goneShown()
        vm.load()
        advanceUntilIdle()
        assertNull(vm.state.value.gone)
    }

    @Test
    fun `may khac go lien ket thi tai lai danh sach con, khong nhay man`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val vm = vm()
        advanceUntilIdle()
        // Em đang xem còn đó: giữ tuần, không tải lại tuần, không về skeleton.
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        vm.refreshChildren()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        advanceUntilIdle()
        assertEquals(listOf("a"), vm.state.value.children.map { it.id })
        assertEquals(listOf("students", "attendance:a", "students"), api.familyCalls)
        // Mất mạng, server lỗi: giữ danh sách cũ.
        for (e in listOf(ApiError.Network, ApiError.Http("X", 500))) {
            api.students = { throw e }
            vm.refreshChildren(); advanceUntilIdle()
            assertEquals(ParentPhase.Ready, vm.state.value.phase)
            assertEquals(listOf("a"), vm.state.value.children.map { it.id })
            assertNotNull(vm.state.value.week)
        }
        // Em đang xem bị gỡ: sang em còn lại và tải tuần của em đó.
        api.students = { FamilyStudentListDto(listOf(child("b"))) }
        vm.refreshChildren(); advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
        assertEquals("b", selected.value)
        assertEquals("attendance:b", api.familyCalls.last())
        assertEquals("báo em vừa bị gỡ", Gone.Child("Con a"), vm.state.value.gone)
        vm.goneShown()
        // Em đang xem chuyển sang nghỉ rồi học lại: thẻ tuần theo kịp.
        api.students = { FamilyStudentListDto(listOf(child("b").copy(status = "paused"))) }
        vm.refreshChildren(); advanceUntilIdle()
        assertNull(vm.state.value.week)
        api.students = { FamilyStudentListDto(listOf(child("b"))) }
        vm.refreshChildren(); advanceUntilIdle()
        assertNotNull(vm.state.value.week)
        assertNull(vm.state.value.gone)
        // Gỡ hết: P05.
        api.students = { FamilyStudentListDto(emptyList()) }
        vm.refreshChildren(); advanceUntilIdle()
        assertNull(vm.state.value.selected)
        assertNull(vm.state.value.week)
        assertEquals(Gone.Child("Con b"), vm.state.value.gone)
        // Điều khoản đổi bản: P01a như mọi lời gọi gia đình.
        api.students = { throw ApiError.Http(ParentApi.CONSENT_REQUIRED, 403) }
        vm.refreshChildren(); advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
    }

    @Test
    fun `dang tai lai danh sach con ma cham thong bao thi van mo dung em`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val vm = vm()
        advanceUntilIdle()
        vm.refreshChildren()
        vm.openChild(NotificationTarget.Child(listOf("b"), "Con b"))
        advanceUntilIdle()
        assertEquals("b", vm.state.value.selectedId)
    }

    /** now = thứ Tư 16/12/2026. */
    @Test
    fun `tin doi lich mo dung tuan co buoi, ve tuan nay duoc`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val vm = vm()
        advanceUntilIdle()
        val day = LocalDate.of(2026, 12, 28)
        vm.openChild(NotificationTarget.Child(listOf("b"), null, day))
        advanceUntilIdle()
        assertEquals(day, vm.state.value.weekDay)
        assertEquals("attendance:b:2026-12-28", api.familyCalls.last())
        vm.retryWeek(); advanceUntilIdle()
        assertEquals("Thử lại đúng tuần đó", "attendance:b:2026-12-28", api.familyCalls.last())
        vm.showThisWeek()
        assertNull(vm.state.value.week)
        advanceUntilIdle()
        assertNull(vm.state.value.weekDay)
        assertEquals("attendance:b", api.familyCalls.last())
        // Đổi con, hoặc tin khác không có ngày: về tuần này.
        vm.openChild(NotificationTarget.Child(listOf("b"), null, day)); advanceUntilIdle()
        vm.select("a"); advanceUntilIdle()
        assertEquals("attendance:a", api.familyCalls.last())
        vm.openChild(NotificationTarget.Child(emptyList(), null, day)); advanceUntilIdle()
        vm.openChild(NotificationTarget.Child(emptyList(), null)); advanceUntilIdle()
        assertNull(vm.state.value.weekDay)
        // Buổi trong tuần này (Chủ nhật 20/12): như cũ.
        vm.openChild(NotificationTarget.Child(emptyList(), null, LocalDate.of(2026, 12, 20))); advanceUntilIdle()
        assertNull(vm.state.value.weekDay)
        assertEquals("attendance:a", api.familyCalls.last())
        // Em không còn xem được: em khác hiện tuần này.
        vm.openChild(NotificationTarget.Child(listOf("x"), null, day)); advanceUntilIdle()
        assertNull(vm.state.value.weekDay)
    }

    @Test
    fun `loc hoc phi chi giu khi con em do va con chip de bo loc`() {
        val two = listOf(child("a"), child("b"))
        assertEquals("b", invoiceFilter("b", two))
        assertNull(invoiceFilter("x", two))
        assertNull(invoiceFilter("a", listOf(child("a"))))
        assertNull(invoiceFilter(null, two))
    }

    @Test
    fun `nhan tuan khac vat qua nam`() = assertEquals("28/12 – 03/01", weekRange(LocalDate.of(2027, 1, 3)))

    @Test
    fun `con da nho khong con trong danh sach thi chon con dau`() = runTest {
        selected.value = "x"
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals("a", vm.state.value.selectedId)
    }

    @Test
    fun `chua dong y thi P01a, dong y thanh cong thi tai lai con`() = runTest {
        var consented = false
        api.students = { if (consented) FamilyStudentListDto(listOf(child("a"))) else throw consentRequired("2026-12-01") }
        api.accept = { consented = true; ConsentDto("c1", it.termsVersion) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
        assertEquals("2026-12-01", vm.state.value.termsVersion)

        vm.accept()
        assertTrue(vm.state.value.accepting)
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        assertEquals("a", vm.state.value.selectedId)
        assertFalse(vm.state.value.accepting)
        assertEquals(listOf("students", "accept", "students", "attendance:a"), api.familyCalls)
    }

    @Test
    fun `loi CONSENT_REQUIRED thieu phien ban thi hoi consents status`() = runTest {
        api.students = { throw consentRequired(version = null) }
        api.status = { ConsentStatusDto("2027-01-01") }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
        assertEquals("2027-01-01", vm.state.value.termsVersion)
    }

    @Test
    fun `dong y loi mang giu khoa idempotency khi thu lai, loi khac doi khoa`() = runTest {
        api.students = { throw consentRequired() }
        api.accept = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        vm.accept()
        advanceUntilIdle()
        assertEquals(ConsentError.Network, vm.state.value.consentError)
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
        vm.accept()
        advanceUntilIdle()
        assertEquals(1, api.consentKeys.distinct().size)

        api.accept = { throw ApiError.Http("RATE_LIMITED", 429) }
        vm.accept()
        advanceUntilIdle()
        assertEquals(ConsentError.Generic, vm.state.value.consentError)
        // 429 không cho biết lần trước đã ghi chưa: vẫn khóa cũ. 422 là từ chối hẳn: lần sau khóa mới.
        api.accept = { throw ApiError.Http(ApiError.VALIDATION_FAILED, 422) }
        vm.accept()
        advanceUntilIdle()
        assertEquals(1, api.consentKeys.distinct().size)
        vm.accept()
        advanceUntilIdle()
        assertEquals(2, api.consentKeys.distinct().size)
    }

    @Test
    fun `dieu khoan doi ban thi lay ban moi va bao Stale`() = runTest {
        api.students = { throw consentRequired("v1") }
        api.accept = { throw ApiError.Http(ApiError.CONFLICT_STALE, 409) }
        api.status = { ConsentStatusDto("v2") }
        val vm = vm()
        advanceUntilIdle()
        vm.accept()
        advanceUntilIdle()
        assertEquals(ConsentError.Stale, vm.state.value.consentError)
        assertEquals("v2", vm.state.value.termsVersion)
    }

    @Test
    fun `tai con loi mang thi Failed ngoai tuyen, Thu lai thanh cong`() = runTest {
        var fail = true
        api.students = { if (fail) throw ApiError.Network else FamilyStudentListDto(listOf(child("a"))) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Failed, vm.state.value.phase)
        assertTrue(vm.state.value.offline)

        // "Thử lại" giữ màn, nút quay (Figma M23).
        vm.load()
        assertEquals(ParentPhase.Failed, vm.state.value.phase)
        assertTrue(vm.state.value.retrying)
        advanceUntilIdle()
        assertFalse(vm.state.value.retrying)

        fail = false
        vm.load()
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        assertFalse(vm.state.value.offline)
        assertFalse(vm.state.value.retrying)
    }

    @Test
    fun `tai con loi server thi Failed khong ngoai tuyen`() = runTest {
        api.students = { throw ApiError.Http("INTERNAL", 500) }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Failed, vm.state.value.phase)
        assertFalse(vm.state.value.offline)
    }

    @Test
    fun `tai tuan loi thi weekFailed, Thu lai tai lai`() = runTest {
        var fail = true
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.attendance = { if (fail) throw ApiError.Timeout else week(it) }
        val vm = vm()
        advanceUntilIdle()
        assertTrue(vm.state.value.weekFailed)
        assertTrue(vm.state.value.offline)
        assertEquals(ParentPhase.Ready, vm.state.value.phase)

        fail = false
        vm.retryWeek()
        advanceUntilIdle()
        assertFalse(vm.state.value.weekFailed)
        assertEquals(7, vm.state.value.week!!.days.size)
    }

    @Test
    fun `CONSENT_REQUIRED khi tai tuan cung ve P01a`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.attendance = { throw consentRequired("v3") }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
        assertEquals("v3", vm.state.value.termsVersion)
    }

    @Test
    fun `tai bao vang cua con dang xem va huy 204 thi bo khoi danh sach`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        var list = listOf(absence("s1"), absence("s2"))
        api.absenceList = { list }
        api.cancel = { id -> list = list.filterNot { it.id == id } }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(listOf("ab-s1", "ab-s2"), vm.state.value.absences.map { it.id })

        vm.cancelAbsence("ab-s1")
        assertEquals("ab-s1", vm.state.value.cancelling)
        advanceUntilIdle()
        assertEquals(listOf("ab-s2"), vm.state.value.absences.map { it.id })
        assertNull(vm.state.value.cancelling)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `huy 409 buoi da bat dau thi bao va tai lai`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.absenceList = { listOf(absence("s1")) }
        api.cancel = { throw ApiError.Http("ABSENCE_SESSION_STARTED", 409) }
        val vm = vm()
        advanceUntilIdle()
        api.calls.clear()
        vm.cancelAbsence("ab-s1")
        advanceUntilIdle()
        assertEquals(AbsenceError.Started, vm.state.value.notice)
        assertEquals(listOf("cancel:ab-s1", "absences:a"), api.calls)
        vm.noticeShown()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `refreshAbsences lay danh sach moi, CONSENT_REQUIRED ve P01a`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        var list = emptyList<AbsenceDto>()
        api.absenceList = { list }
        val vm = vm()
        advanceUntilIdle()
        list = listOf(absence("s9"))
        vm.refreshAbsences()
        advanceUntilIdle()
        assertEquals(listOf("ab-s9"), vm.state.value.absences.map { it.id })

        api.absenceList = { throw consentRequired("v9") }
        vm.refreshAbsences()
        advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
    }

    @Test
    fun `danh sach dang tai cu khong lam hien lai bao vang vua huy`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.absenceList = { listOf(absence("s1"), absence("s2")) }
        val vm = vm()
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        api.absenceGate = gate
        vm.refreshAbsences()
        runCurrent() // lần tải đang chờ mạng, sẽ trả danh sách cũ còn ab-s1
        vm.cancelAbsence("ab-s1")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("ab-s2"), vm.state.value.absences.map { it.id })
    }

    @Test
    fun `doi con nhanh khi bao vang cua con cu cham thi tuan con moi van tai xong`() = runTest {
        api.students = { FamilyStudentListDto(listOf(child("a"), child("b"))) }
        val gate = CompletableDeferred<Unit>()
        api.absenceGate = gate
        api.absenceList = { id -> listOf(absence("s-$id")) }
        val vm = vm()
        runCurrent()
        vm.select("b")
        api.absenceGate = null
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("b", s.selectedId)
        assertFalse(s.weekLoading)
        assertEquals("b", s.week?.let { "b" })
        assertEquals(listOf("ab-s-b"), s.absences.map { it.id })
    }
}
