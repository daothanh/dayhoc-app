package vn.dayhoc.app.teacher.schedule

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.attendance.AttendanceApi
import vn.dayhoc.app.teacher.attendance.AttendanceSyncEngine
import vn.dayhoc.app.teacher.attendance.AttendanceViewModel
import vn.dayhoc.app.teacher.attendance.FakeConnectivity
import vn.dayhoc.app.teacher.attendance.FixedDevice
import vn.dayhoc.app.teacher.attendance.InMemoryOutbox
import vn.dayhoc.app.teacher.attendance.FakeAttendanceApi
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.RosterCache
import vn.dayhoc.app.teacher.attendance.attendanceDto
import vn.dayhoc.app.teacher.attendance.item
import vn.dayhoc.app.teacher.fees.OverdueDebtDto
import vn.dayhoc.app.teacher.fees.ReceivablesDto
import vn.dayhoc.app.teacher.fees.ReceivablesSummaryDto
import vn.dayhoc.app.teacher.onboarding.OnboardingDto
import vn.dayhoc.app.teacher.today.AttendanceInfo
import vn.dayhoc.app.teacher.today.AttendanceSummary
import vn.dayhoc.app.teacher.today.ClassInfoDto
import vn.dayhoc.app.teacher.today.ClassInfoPage
import vn.dayhoc.app.teacher.today.NotificationInfo
import vn.dayhoc.app.teacher.today.SessionDto
import vn.dayhoc.app.teacher.today.SessionKind
import vn.dayhoc.app.teacher.today.SessionList
import vn.dayhoc.app.teacher.today.TodayApi
import vn.dayhoc.app.teacher.today.TodayViewModel
import vn.dayhoc.app.teacher.today.formatUpdatedAt

private val VN = ZoneId.of("Asia/Ho_Chi_Minh")
private val A = OutboxOwner("u1", "t1")

/** D2, D3, D4, D6: lưu lịch và danh sách học sinh, Hôm nay và Lịch mở bằng bản lưu. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineScheduleTest {
    private val server = Server()
    private val cache = MemoryJsonCache()
    private val roster = OwnedRoster()
    private var owner: OutboxOwner? = A
    private var openedFromCache = false

    /** Thứ Tư 11/11/2026 17:45 giờ VN. */
    private val wed = Instant.parse("2026-11-11T10:45:00Z")
    private val thu = wed.plusSeconds(86_400)

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun offline() = OfflineSchedule(server, server.attendance, cache, roster, { owner }) { openedFromCache }
    private fun today(at: Instant = wed) = TodayViewModel(server.today, Clock.fixed(at, VN), offline = offline())
    private fun schedule(at: Instant = wed) = ScheduleViewModel(server, Clock.fixed(at, VN), offline = offline())

    private suspend fun save(at: Instant = wed) {
        cache.now = at.toEpochMilli()
        offline().refresh(Clock.fixed(at, VN))
    }

    @Test
    fun `luu 7 ngay truoc toi 7 ngay sau va danh sach cua hom nay, ngay mai`() = runTest {
        save()
        assertEquals("2026-11-04" to "2026-11-18", server.calls.single())
        // Buổi hủy và buổi xa hơn ngày mai không tải.
        assertEquals(listOf("taught", "now", "tomorrow"), server.rosterCalls)
        val saved = offline().load(wed)!!
        assertEquals(LocalDate.of(2026, 11, 4), saved.from)
        assertEquals(LocalDate.of(2026, 11, 18), saved.to)
        assertEquals(wed, saved.at)
        assertEquals(6, saved.sessions.size)
    }

    @Test
    fun `ban luu khong co so tien`() = runTest {
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        val all = cache.entries.values.joinToString { it.json } + roster.map.values.joinToString()
        assertTrue(all.contains("Toán 9A"))
        assertFalse(Regex("amount|debt|fee|overdue|64000000", RegexOption.IGNORE_CASE).containsMatchIn(all))
    }

    @Test
    fun `moi lan lam moi deu tai lai danh sach hom nay va ngay mai`() = runTest {
        val o = offline()
        o.refresh(Clock.fixed(wed, VN))
        o.refresh(Clock.fixed(wed.plusSeconds(1), VN))
        assertEquals(listOf("taught", "now", "tomorrow", "taught", "now", "tomorrow"), server.rosterCalls)
    }

    @Test
    fun `tai truoc cham khong chan Hom nay`() = runTest {
        server.rosterGate = CompletableDeferred()
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.syncing)
        assertEquals(3, vm.state.value.data!!.sessions.size)
    }

    @Test
    fun `dong bo xong khi luot truoc con treo thi tai lai, ket qua cu khong hien`() = runTest {
        val synced = MutableSharedFlow<Unit>()
        val today = TodayViewModel(server.today, Clock.fixed(wed, VN), offline = offline(), reloadOn = synced)
        val schedule = ScheduleViewModel(server, Clock.fixed(wed, VN), offline = offline(), reloadOn = synced)
        val old = CompletableDeferred<Unit>()
        server.gate = old
        today.refresh()
        schedule.refresh()
        runCurrent()

        server.gate = null
        server.taught += "now"
        synced.emit(Unit)
        advanceUntilIdle()
        old.complete(Unit)
        advanceUntilIdle()
        assertEquals(SessionKind.Taught, today.state.value.data!!.sessions.single { it.id == "now" }.kind)
        assertEquals(SessionKind.Taught, schedule.state.value.sessions!!.single { it.id == "now" }.kind)
        // Danh sách lưu sẵn cũng là bản sau khi điểm danh.
        assertTrue(roster.map.getValue("now" to A).contains("\"present\""))
    }

    @Test
    fun `mot buoi loi quyen thi bo qua, mat mang giua chung thi dung, ban cu con nguyen`() = runTest {
        server.rosterError = { if (it == "taught") ApiError.Http("FORBIDDEN", 403) else null }
        save()
        assertEquals(setOf("now", "tomorrow"), roster.map.keys.map { it.first }.toSet())
        server.down = ApiError.Network
        save(thu)
        assertEquals(wed, offline().load(thu)!!.at)
    }

    @Test
    fun `doi chu giua luc tai truoc thi khong ghi danh sach`() = runTest {
        server.onRoster = { owner = OutboxOwner("u2", "t2") }
        save()
        assertTrue(roster.map.isEmpty())
    }

    @Test
    fun `D1-15 mat mang mo Hom nay bang ban luu, khong so no, buoi thieu danh sach can mang`() = runTest {
        save()
        roster.removeRoster("now")
        server.down = ApiError.Network
        val vm = today(wed.plusSeconds(60))
        vm.refresh()
        advanceUntilIdle()

        val s = vm.state.value
        assertTrue(s.offline)
        assertFalse(s.failed)
        val data = s.data!!
        assertEquals(LocalDate.of(2026, 11, 11), data.date)
        assertEquals(wed, data.updatedAt)
        assertNull(data.overdue)
        assertTrue(data.setupSteps.isEmpty())
        val byId = data.sessions.associateBy { it.id }
        assertEquals(setOf("taught", "now", "cancelled"), byId.keys)
        assertEquals(18, byId.getValue("now").enrolled)
        assertTrue(byId.getValue("now").needsNetwork)
        assertFalse(byId.getValue("cancelled").needsNetwork)
        assertEquals(2 to 3, byId.getValue("taught").run { attended to total })
        assertTrue(byId.getValue("now").showsNeedsNetwork)
    }

    @Test
    fun `buoi da day thieu danh sach van hien da diem danh, chi can mang khi cham`() = runTest {
        save()
        roster.removeRoster("taught")
        server.down = ApiError.Network
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        val taught = vm.state.value.data!!.sessions.single { it.id == "taught" }
        assertTrue(taught.needsNetwork)
        assertFalse(taught.showsNeedsNetwork)
    }

    @Test
    fun `D1-28 tai hom truoc, hom sau mat mang van thay va diem danh duoc buoi cua hom sau`() = runTest {
        val before = today(wed)
        before.refresh()
        advanceUntilIdle()
        server.down = ApiError.Network

        val vm = today(thu)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value.data!!.sessions.single()
        assertEquals("tomorrow", s.id)
        assertFalse(s.needsNetwork)
        assertEquals(LocalDate.of(2026, 11, 12), vm.state.value.data!!.date)

        // Hôm trước server trả `canEdit = false` cho buổi này; tới ngày thì điểm danh được.
        assertTrue(roster.map.getValue("tomorrow" to A).contains("\"canEdit\":false"))
        val outbox = InMemoryOutbox()
        val attendance = AttendanceViewModel(
            "tomorrow", server.attendance, outbox, roster, FixedDevice(), AttendanceSyncEngine(server.attendance, outbox, roster) { A },
            FakeConnectivity(), { A }, {}, {}, Clock.fixed(thu, VN),
        )
        advanceUntilIdle()
        assertNull(attendance.state.value.readOnly)
        assertTrue(attendance.state.value.canSave)
    }

    @Test
    fun `dang mo qua nua dem khi mat mang thi doi sang buoi cua ngay moi`() = runTest {
        var at = wed
        val clock = object : Clock() {
            override fun getZone() = VN
            override fun withZone(z: ZoneId?) = this
            override fun instant() = at
        }
        val vm = TodayViewModel(server.today, clock, offline = offline())
        vm.refresh()
        advanceUntilIdle()
        server.down = ApiError.Network
        at = thu
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf("tomorrow"), vm.state.value.data!!.sessions.map { it.id })
    }

    @Test
    fun `dang co du lieu thi mat mang bo so no ngay, co mang lai thi so moi thay`() = runTest {
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(64_000_000L, vm.state.value.data!!.overdue?.totalAmount)
        server.down = ApiError.Network
        vm.reload()
        advanceUntilIdle()
        assertTrue(vm.state.value.usingSaved)
        assertNull(vm.state.value.data!!.overdue)
        assertTrue(vm.state.value.data!!.sessions.none { it.needsNetwork })

        server.down = null
        vm.reload()
        advanceUntilIdle()
        assertFalse(vm.state.value.usingSaved)
        assertEquals(64_000_000L, vm.state.value.data!!.overdue?.totalAmount)
    }

    @Test
    fun `server loi thi bao chua lam moi duoc, khong noi la ngoai tuyen`() = runTest {
        save()
        server.down = ApiError.Http("", 503)
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.stale)
        assertFalse(vm.state.value.offline)
        assertEquals(3, vm.state.value.data!!.sessions.size)
    }

    @Test
    fun `server im lang thi hien ban luu sau 5 giay, vao bang vai tro da luu thi gan nhu ngay, xong thi tu an`() = runTest {
        save()
        listOf(false to 5_000L, true to 500L).forEach { (fromCache, wait) ->
            openedFromCache = fromCache
            val gate = CompletableDeferred<Unit>()
            server.gate = gate
            val vm = today()
            vm.refresh()
            advanceTimeBy(wait - 1)
            runCurrent()
            assertNull(vm.state.value.data)
            advanceTimeBy(2)
            runCurrent()
            assertTrue(vm.state.value.stale)
            assertTrue(vm.state.value.refreshing)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.state.value.usingSaved)
            assertEquals(3, vm.state.value.data!!.unread)
            server.gate = null
        }
    }

    @Test
    fun `chua luu gi thi noi can mang, loi khac thi bao loi thuong`() = runTest {
        server.down = ApiError.Network
        val vm = today()
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed && vm.state.value.nothingSaved)
        server.down = ApiError.Http("FORBIDDEN", 403)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed && !vm.state.value.nothingSaved)
    }

    @Test
    fun `D1-16 nguoi khac hoac tenant khac khong thay`() = runTest {
        save()
        server.down = ApiError.Network
        listOf(OutboxOwner("u2", "t1"), OutboxOwner("u1", "t2"), null).forEach { other ->
            owner = other
            assertNull(offline().load(wed))
            val vm = today()
            vm.refresh()
            advanceUntilIdle()
            assertNull(vm.state.value.data)
        }
    }

    @Test
    fun `ban luu qua 7 ngay thi nhu chua luu gi cho hom nay`() = runTest {
        save()
        server.down = ApiError.Network
        val vm = today(wed.plusSeconds(8 * 86_400))
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.nothingSaved)
    }

    @Test
    fun `Lich mat mang hien ban luu, ngoai khoang thi biet la can mang`() = runTest {
        save()
        server.down = ApiError.Network
        val vm = schedule()
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.offline)
        assertEquals(wed, s.updatedAt)
        assertEquals(listOf("taught", "now", "cancelled", "tomorrow"), s.sessions!!.map { it.id })
        assertTrue(LocalDate.of(2026, 11, 15) in s.savedDays!!)

        vm.shiftWeek(1)
        assertTrue("banner không nháy khi đổi tuần", vm.state.value.offline)
        advanceUntilIdle()
        assertEquals(listOf("next"), vm.state.value.sessions!!.map { it.id })
        assertTrue(vm.state.value.sessions!!.single().needsNetwork)
        assertTrue(LocalDate.of(2026, 11, 18) in vm.state.value.savedDays!!)
        assertFalse(LocalDate.of(2026, 11, 19) in vm.state.value.savedDays!!)

        server.down = null
        vm.reload()
        advanceUntilIdle()
        assertFalse(vm.state.value.usingSaved)
        assertNull(vm.state.value.savedDays)
    }

    @Test
    fun `Lich dang co ca tuan thi mat mang van giu ca tuan`() = runTest {
        val vm = schedule()
        vm.refresh()
        advanceUntilIdle()
        val full = vm.state.value.sessions!!.map { it.id }
        server.down = ApiError.Timeout
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.stale)
        assertNull(vm.state.value.savedDays)
        assertEquals(full, vm.state.value.sessions!!.map { it.id })
    }

    @Test
    fun `Lich chua luu gi`() = runTest {
        server.down = ApiError.Network
        val vm = schedule()
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed && vm.state.value.nothingSaved)
    }

    @Test
    fun `gio cap nhat kem ngay khi khac hom nay`() {
        assertEquals("17:45", formatUpdatedAt(wed, wed.plusSeconds(60), VN))
        assertEquals("17:45, 11/11", formatUpdatedAt(wed, thu, VN))
    }

    private class OwnedRoster : RosterCache {
        val map = mutableMapOf<Pair<String, OutboxOwner>, String>()
        override suspend fun get(sessionId: String, owner: OutboxOwner) = map[sessionId to owner]
        override suspend fun put(sessionId: String, owner: OutboxOwner, json: String) { map[sessionId to owner] = json }
        override suspend fun removeRoster(sessionId: String) { map.keys.removeAll { it.first == sessionId } }
    }

    /** Một server cho cả ba API. */
    private class Server : ScheduleApi {
        var down: ApiError? = null
        var gate: CompletableDeferred<Unit>? = null
        var rosterError: (String) -> ApiError? = { null }
        var onRoster: () -> Unit = {}
        val calls = mutableListOf<Pair<String, String>>()
        val rosterCalls = mutableListOf<String>()

        private fun s(id: String, name: String, day: String, status: String = "planned", hour: String = "17") =
            SessionDto(id, "c1", name, "${day}T$hour:30:00+07:00", "${day}T$hour:59:00+07:00", status)

        val taught = mutableSetOf<String>()
        var rosterGate: CompletableDeferred<Unit>? = null
        private val all get() = planned.map { if (it.id in taught) it.copy(status = "taught") else it }
        private val planned = listOf(
            s("past", "Lý 8", "2026-11-05", "taught"),
            s("taught", "Toán 7", "2026-11-11", "taught", "15"),
            s("now", "Toán 9A", "2026-11-11"),
            s("cancelled", "Sử 6", "2026-11-11", "cancelled", "20"),
            s("tomorrow", "Hóa 9", "2026-11-12"),
            s("next", "Văn 9", "2026-11-18"),
        )

        private suspend fun answer() {
            gate?.await()
            down?.let { throw it }
        }

        override suspend fun sessions(from: String, to: String): SessionList {
            val now = all
            answer()
            calls += from to to
            return SessionList(now.filter { it.startsAt.take(10) in from..to })
        }

        override suspend fun classes(status: String, pageSize: Int): ClassInfoPage {
            answer()
            return ClassInfoPage(listOf(ClassInfoDto("c1", "Toán 9A", enrolledCount = 18)))
        }

        override suspend fun reschedule(id: String, key: String, body: StartsAtRequest) = error("không dùng")
        override suspend fun cancel(id: String, key: String, body: CancelRequest) = error("không dùng")
        override suspend fun makeup(id: String, key: String, body: StartsAtRequest) = error("không dùng")

        val attendance = object : AttendanceApi by FakeAttendanceApi() {
            override suspend fun get(sessionId: String): vn.dayhoc.app.teacher.attendance.SessionAttendanceDto {
                answer()
                rosterGate?.await()
                rosterCalls += sessionId
                rosterError(sessionId)?.let { throw it }
                onRoster()
                val s = all.single { it.id == sessionId }
                val done = s.status == "taught"
                val date = LocalDate.parse(s.startsAt.take(10))
                val now = Instant.parse("2026-11-11T10:45:00Z").atZone(VN).toOffsetDateTime()
                return attendanceDto(
                    listOf(
                        item("s1", "An", if (done) "present" else null),
                        item("s2", "Bình", if (done) "late" else null),
                        item("s3", "Chi", if (done) "excused" else null),
                    ),
                ).copy(
                    sessionId = sessionId, sessionStatus = s.status, sessionDate = "$date", startsAt = s.startsAt,
                    // Như server: buổi tương lai chưa điểm danh được.
                    canEdit = date <= now.toLocalDate(), editableUntil = "${date.plusDays(7)}T23:59:59+07:00", serverTime = "$now",
                )
            }
        }

        val today = object : TodayApi {
            override suspend fun onboarding(): OnboardingDto { answer(); return OnboardingDto(emptyList()) }
            override suspend fun sessions(from: String, to: String) = this@Server.sessions(from, to)
            override suspend fun classes(status: String, pageSize: Int) = this@Server.classes(status, pageSize)
            override suspend fun receivables(pageSize: Int): ReceivablesDto {
                answer()
                return ReceivablesDto(summary = ReceivablesSummaryDto(90_000_000, overdue = OverdueDebtDto(2, 64_000_000)))
            }
            override suspend fun notifications(membershipId: String?, limit: Int): NotificationInfo { answer(); return NotificationInfo(3) }
            override suspend fun attendance(sessionId: String): AttendanceInfo { answer(); return AttendanceInfo(emptyList(), AttendanceSummary()) }
        }
    }
}
