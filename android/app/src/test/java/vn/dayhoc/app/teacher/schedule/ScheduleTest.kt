package vn.dayhoc.app.teacher.schedule

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.today.ClassInfoDto
import vn.dayhoc.app.teacher.today.ClassInfoPage
import vn.dayhoc.app.teacher.today.SessionDto
import vn.dayhoc.app.teacher.today.SessionKind
import vn.dayhoc.app.teacher.today.SessionList
import vn.dayhoc.app.teacher.today.TodaySession

private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

private fun session(id: String, name: String, start: String, end: String, status: String = "planned", pending: Boolean = false) =
    TodaySession(
        id = id, className = name, start = Instant.parse(start), end = Instant.parse(end), kind = SessionKind.Upcoming,
        enrolled = null, location = null, attended = null, total = null, status = status, pending = pending,
    )

class ScheduleRulesTest {
    @Test
    fun `tuan bat dau thu Hai, nhan tuan`() {
        assertEquals(LocalDate.of(2026, 11, 9), weekStart(LocalDate.of(2026, 11, 11)))
        assertEquals(LocalDate.of(2026, 11, 9), weekStart(LocalDate.of(2026, 11, 15)))
        assertEquals("09/11 – 15/11/2026", weekLabel(LocalDate.of(2026, 11, 9)))
        assertEquals("28/12 – 03/01/2027", weekLabel(LocalDate.of(2026, 12, 28)))
    }

    @Test
    fun `trung gio bo qua buoi da huy, ghi ten buoi som hon`() {
        val a = session("a", "Toán 9A", "2026-11-11T10:30:00Z", "2026-11-11T12:00:00Z")
        val b = session("b", "Lý 8", "2026-11-11T11:30:00Z", "2026-11-11T13:00:00Z")
        val c = session("c", "Hóa", "2026-11-11T13:00:00Z", "2026-11-11T14:00:00Z")
        val x = session("x", "Sử", "2026-11-11T11:00:00Z", "2026-11-11T12:00:00Z", status = "cancelled")
        assertEquals(mapOf("b" to "Toán 9A"), conflicts(listOf(c, x, b, a)))
    }

    @Test
    fun `cham theo ngay toi da 3, khong tinh buoi huy`() {
        val day = (1..4).map { session("s$it", "L$it", "2026-11-11T0$it:00:00Z", "2026-11-11T0$it:30:00Z") } +
            session("x", "X", "2026-11-12T01:00:00Z", "2026-11-12T02:00:00Z", status = "cancelled")
        assertEquals(mapOf(LocalDate.of(2026, 11, 11) to 3), dotsByDay(day, zone))
    }

    @Test
    fun `startsAt luon co giay va offset, chan gio qua khu`() {
        assertEquals("2026-12-18T18:00:00+07:00", startsAtIso(LocalDate.of(2026, 12, 18), LocalTime.of(18, 0), zone))
        val now = Instant.parse("2026-12-18T10:00:00Z") // 17:00 VN
        assertFalse(isFuture(LocalDate.of(2026, 12, 18), LocalTime.of(16, 59), zone, now))
        assertTrue(isFuture(LocalDate.of(2026, 12, 18), LocalTime.of(18, 0), zone, now))
    }

    @Test
    fun `thao tac theo trang thai buoi`() {
        val base = session("a", "A", "2026-11-11T10:30:00Z", "2026-11-11T12:00:00Z")
        assertEquals(ChangeActions(reschedule = true, makeup = false, cancel = true), changeActions(base))
        assertEquals(ChangeActions(false, false, false), changeActions(base.copy(status = "taught")))
        assertEquals(ChangeActions(false, false, false), changeActions(base.copy(pending = true)))
        assertEquals(ChangeActions(false, true, false), changeActions(base.copy(status = "cancelled")))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModelTest {
    // Thứ Tư 11/11/2026 09:00 giờ VN.
    private val clock = Clock.fixed(Instant.parse("2026-11-11T02:00:00Z"), zone)
    private val api = FakeScheduleApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `tai tuan hien tai, doi tuan thi tai tuan moi`() = runTest {
        val vm = ScheduleViewModel(api, clock)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf("2026-11-09" to "2026-11-15"), api.calls)
        assertEquals(listOf("s1", "s2"), s.sessions!!.map { it.id })
        assertEquals(18, s.sessions!!.first().enrolled)
        assertEquals(listOf(false, true), s.sessions!!.map { it.isMakeup })
        vm.shiftWeek(1)
        assertEquals(null, vm.state.value.sessions)
        advanceUntilIdle()
        assertEquals("2026-11-16" to "2026-11-22", api.calls.last())
        assertEquals(LocalDate.of(2026, 11, 18), vm.state.value.selected)
        // Chọn ngày cùng tuần: không tải lại.
        vm.select(LocalDate.of(2026, 11, 20))
        advanceUntilIdle()
        assertEquals(2, api.calls.size)
    }

    @Test
    fun `tai lan dau loi thi failed, lop loi van hien buoi`() = runTest {
        api.classesError = ApiError.Network
        val vm = ScheduleViewModel(api, clock)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(null, vm.state.value.sessions!!.first().enrolled)
        api.sessionsError = ApiError.Network
        vm.shiftWeek(-1)
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
    }

    @Test
    fun `doi buoi giu khoa khi thu lai, xong thi bao va tai lai`() = runTest {
        val vm = ScheduleViewModel(api, clock)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value.sessions!!.first()
        api.rescheduleError = ApiError.Network
        var done = 0
        vm.reschedule(s, "2026-11-12T17:30:00+07:00", makeup = false) { done++ }
        advanceUntilIdle()
        assertEquals(ScheduleNotice.Failed(ApiError.Network), vm.state.value.notice)
        vm.noticeShown()
        api.rescheduleError = null
        vm.reschedule(s, "2026-11-12T17:30:00+07:00", makeup = false) { done++ }
        advanceUntilIdle()
        assertEquals(1, done)
        assertEquals(ScheduleNotice.Rescheduled, vm.state.value.notice)
        assertEquals(1, api.keys.toSet().size)
        assertEquals(2, api.calls.size)
    }

    @Test
    fun `huy va tao buoi bu goi dung endpoint`() = runTest {
        val vm = ScheduleViewModel(api, clock)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value.sessions!!.first()
        vm.cancel(s) {}
        advanceUntilIdle()
        assertEquals(ScheduleNotice.Cancelled, vm.state.value.notice)
        vm.reschedule(s, "2026-11-13T17:30:00+07:00", makeup = true) {}
        advanceUntilIdle()
        assertEquals(ScheduleNotice.MadeUp, vm.state.value.notice)
        assertEquals(listOf("cancel:s1", "makeup:s1"), api.ops)
    }
}

private class FakeScheduleApi : ScheduleApi {
    var sessionsError: ApiError? = null
    var classesError: ApiError? = null
    var rescheduleError: ApiError? = null
    val calls = mutableListOf<Pair<String, String>>()
    val keys = mutableListOf<String>()
    val ops = mutableListOf<String>()

    override suspend fun sessions(from: String, to: String): SessionList {
        sessionsError?.let { throw it }
        calls += from to to
        return SessionList(
            listOf(
                SessionDto("s2", "c2", "Lý 8", "2026-11-11T18:30:00+07:00", "2026-11-11T20:00:00+07:00", "planned", isMakeup = true),
                SessionDto("s1", "c1", "Toán 9A", "2026-11-11T17:30:00+07:00", "2026-11-11T19:00:00+07:00", "planned"),
            ),
        )
    }

    override suspend fun classes(status: String, pageSize: Int): ClassInfoPage {
        classesError?.let { throw it }
        return ClassInfoPage(listOf(ClassInfoDto("c1", "Toán 9A", enrolledCount = 18)))
    }

    override suspend fun reschedule(id: String, key: String, body: StartsAtRequest): SessionDto {
        keys += key
        rescheduleError?.let { throw it }
        ops += "reschedule:$id"
        return SessionDto(id, "c1", "Toán 9A", body.startsAt, body.startsAt, "planned")
    }

    override suspend fun cancel(id: String, key: String, body: CancelRequest): SessionDto {
        ops += "cancel:$id"
        return SessionDto(id, "c1", "Toán 9A", "2026-11-11T17:30:00+07:00", "2026-11-11T19:00:00+07:00", "cancelled")
    }

    override suspend fun makeup(id: String, key: String, body: StartsAtRequest): SessionDto {
        ops += "makeup:$id"
        return SessionDto("m1", "c1", "Toán 9A", body.startsAt, body.startsAt, "planned")
    }
}
