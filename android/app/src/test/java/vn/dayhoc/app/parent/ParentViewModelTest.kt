package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import vn.dayhoc.app.core.network.ApiError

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
        assertEquals(listOf("students"), api.calls)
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
        assertEquals(listOf("students", "attendance:b", "attendance:a"), api.calls)

        vm.select("khong-co")
        assertEquals("a", vm.state.value.selectedId)
    }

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
        assertEquals(listOf("students", "accept", "students", "attendance:a"), api.calls)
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

        fail = false
        vm.load()
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, vm.state.value.phase)
        assertFalse(vm.state.value.offline)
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
}
