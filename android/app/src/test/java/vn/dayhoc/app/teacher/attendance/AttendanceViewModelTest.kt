package vn.dayhoc.app.teacher.attendance

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceViewModelTest {
    private val vnZone: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
    private var now = Instant.parse("2026-11-09T10:45:00.123Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = vnZone
        override fun withZone(z: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }
    private val api = FakeAttendanceApi()
    private val outbox = InMemoryOutbox()
    private val roster = InMemoryRoster()
    private val net = FakeConnectivity()
    private val notices = mutableListOf<AttendanceNotice>()
    private var enqueued = 0
    private var seq = 0
    private var owner: OutboxOwner? = OWNER
    private val engine: AttendanceSyncEngine = AttendanceSyncEngine(api, outbox, roster) { OWNER }

    private val students = listOf(item("s1", "Nguyễn An"), item("s2", "Lê Chi"), item("s3", "Phạm Dũng"))

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.vm(dto: SessionAttendanceDto = attendanceDto(students)): AttendanceViewModel {
        api.attendance = { dto }
        return AttendanceViewModel(
            "sess-1", api, outbox, roster, FixedDevice(), engine, net, { owner }, { notices += it }, { enqueued++ }, clock, { "id-${++seq}" },
        ).also { advanceUntilIdle() }
    }

    @Test
    fun `tai xong thi mac dinh moi hoc sinh co mat va nut Luu diem danh`() = runTest {
        val vm = vm()
        val s = vm.state.value
        assertFalse(s.loading)
        assertEquals(listOf(AttStatus.Present, AttStatus.Present, AttStatus.Present), s.rows.map { it.status })
        assertEquals(SaveLabel.Save, s.label)
        assertFalse(s.dirty)
        assertTrue(s.canSave)
        assertEquals(Counts(3, 0, 0), s.counts)
    }

    @Test
    fun `dong da co trang thai thi dung trang thai do va chua doi thi khong dirty`() = runTest {
        val vm = vm(attendanceDto(listOf(item("s1", "An", "late"), item("s2", "Chi", "unexcused")), status = "taught"))
        assertEquals(listOf(AttStatus.Late, AttStatus.Unexcused), vm.state.value.rows.map { it.status })
        assertTrue(vm.state.value.editMode)
        assertFalse(vm.state.value.dirty)
        assertFalse(vm.state.value.canSave)
    }

    @Test
    fun `doi trang thai cap nhat chip, bo dem, nhan nut va hang tu thu sau 300ms`() = runTest {
        val vm = vm()
        vm.toggle("s2")
        assertEquals("s2", vm.state.value.expandedId)
        vm.select("s2", AttStatus.Unexcused)
        assertEquals(Counts(2, 1, 0), vm.state.value.counts)
        assertEquals(SaveLabel.Notify(1), vm.state.value.label)
        assertEquals("s2", vm.state.value.expandedId)
        advanceTimeBy(299)
        assertEquals("s2", vm.state.value.expandedId)
        advanceTimeBy(2)
        assertNull(vm.state.value.expandedId)
    }

    @Test
    fun `chi mot hang mo cung luc`() = runTest {
        val vm = vm()
        vm.toggle("s1")
        vm.toggle("s2")
        assertEquals("s2", vm.state.value.expandedId)
    }

    @Test
    fun `luu online lan dau gui moi hoc sinh, markSessionTaught, deviceId, khoa idempotency, ve T03 kem thong bao`() = runTest {
        val vm = vm()
        vm.select("s2", AttStatus.Excused)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req, parents = 1) }
        vm.save()
        advanceUntilIdle()

        val (key, req) = api.syncCalls.single()
        assertEquals("device-1", req.deviceId)
        assertEquals("sess-1", req.sessionId)
        assertTrue(req.markSessionTaught)
        assertEquals("2026-11-09T17:45:00.123+07:00", req.deviceTime)
        assertEquals(listOf("s1", "s2", "s3"), req.mutations.map { it.studentId })
        assertEquals(listOf("present", "excused", "present"), req.mutations.map { it.status })
        assertEquals(3, req.mutations.map { it.clientMutationId }.toSet().size)
        assertTrue(key.isNotEmpty())
        assertEquals(listOf<AttendanceNotice>(AttendanceNotice.Saved(1)), notices)
        assertTrue(vm.state.value.done)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `che do sua chi gui hoc sinh doi`() = runTest {
        val vm = vm(attendanceDto(listOf(item("s1", "An", "present"), item("s2", "Chi", "present"), item("s3", "Dũng", "late")), status = "taught"))
        vm.select("s2", AttStatus.Unexcused)
        assertTrue(vm.state.value.canSave)
        assertEquals(SaveLabel.SaveChanges, vm.state.value.label)
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("s2"), api.syncCalls.single().second.mutations.map { it.studentId })
    }

    @Test
    fun `loi 5xx hien loi co thu lai va thu lai giu nguyen khoa va clientMutationId`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        var fail = true
        api.syncHandler = { _, req -> if (fail) throw ApiError.Http("INTERNAL_ERROR", 500) else FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveError(null, retry = true), vm.state.value.error)
        assertFalse(vm.state.value.saving)
        assertFalse(vm.state.value.done)

        fail = false
        vm.save()
        advanceUntilIdle()
        assertEquals(2, api.syncCalls.size)
        assertEquals(api.syncCalls[0].first, api.syncCalls[1].first)
        assertEquals(api.syncCalls[0].second.mutations, api.syncCalls[1].second.mutations)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `doi trang thai sau loi thi lo moi, khoa moi`() = runTest {
        val vm = vm()
        api.syncHandler = { _, _ -> throw ApiError.Http("INTERNAL_ERROR", 500) }
        vm.save()
        advanceUntilIdle()
        vm.select("s1", AttStatus.Late)
        vm.save()
        advanceUntilIdle()
        assertTrue(api.syncCalls[0].first != api.syncCalls[1].first)
    }

    @Test
    fun `cua so sua dong thi chi xem, ap cac muc da applied, lo bi xoa`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        vm.select("s2", AttStatus.Excused)
        api.syncHandler = { _, req ->
            FakeAttendanceApi.okResult(req, results = req.mutations.map {
                if (it.studentId == "s2") MutationResultDto(it.clientMutationId, it.studentId, "rejected", "ATTENDANCE_EDIT_WINDOW_CLOSED")
                else MutationResultDto(it.clientMutationId, it.studentId, "applied")
            })
        }
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(SaveError("ATTENDANCE_EDIT_WINDOW_CLOSED", retry = false), s.error)
        assertEquals(ReadOnly.Expired, s.readOnly)
        assertEquals(AttStatus.Late, s.rows.first { it.studentId == "s1" }.original)
        assertFalse(s.canSave)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `buoi da huy thi chi xem va khong thu lai`() = runTest {
        val vm = vm()
        api.syncHandler = { _, _ -> throw ApiError.Http("SESSION_CANCELLED", 409) }
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveError("SESSION_CANCELLED", retry = false), vm.state.value.error)
        assertEquals(ReadOnly.Cancelled, vm.state.value.readOnly)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `loi 422 giu lo failed trong outbox, hien loi, Gui lai la gui lai cung lo`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        api.syncHandler = { _, _ -> throw ApiError.Http("VALIDATION_FAILED", 422) }
        vm.save()
        advanceUntilIdle()
        assertEquals("VALIDATION_FAILED", vm.state.value.failedCode)
        assertEquals(OutboxState.Failed, outbox.all().single().state)
        assertTrue(vm.state.value.canSave)

        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertEquals(api.syncCalls[0].first, api.syncCalls[1].first)
        assertEquals(api.syncCalls[0].second, api.syncCalls[1].second)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `lop chi doc - lo giu failed READONLY_PLAN_LIMIT, khoa sua, khong dong man, Gui lai sau nang cap thi duoc ap`() = runTest {
        var upgraded = false
        api.syncHandler = readOnlyUntilUpgrade { upgraded }
        val vm = vm()
        vm.select("s1", AttStatus.Unexcused)
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ApiError.READONLY_PLAN_LIMIT, s.failedCode)
        assertEquals(ReadOnly.PlanLimit, s.readOnly)
        assertEquals(SaveError(ApiError.READONLY_PLAN_LIMIT, retry = false), s.error)
        assertFalse(s.done)
        assertTrue(notices.isEmpty())
        assertEquals(ApiError.READONLY_PLAN_LIMIT, outbox.all().single().errorCode)

        upgraded = true
        vm.resend()
        advanceUntilIdle()
        assertEquals(2, api.syncCalls.size)
        assertTrue(api.syncCalls[0].first != api.syncCalls[1].first)
        assertEquals(api.syncCalls[0].second.mutations, api.syncCalls[1].second.mutations)
        assertTrue(vm.state.value.done)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `canEdit false khi con han sua la lop chi doc, qua han la het han`() = runTest {
        val plan = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00"))
        assertEquals(ReadOnly.PlanLimit, plan.state.value.readOnly)
        assertFalse(plan.state.value.canSave)
        val expired = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-08T23:59:59+07:00"))
        assertEquals(ReadOnly.Expired, expired.state.value.readOnly)
        val unknown = vm(attendanceDto(students, canEdit = false))
        assertEquals(ReadOnly.Expired, unknown.state.value.readOnly)
    }

    @Test
    fun `mo lai buoi co lo chi doc ma server da cho sua thi tu gui lai`() = runTest {
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT))
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        val vm = vm()
        assertEquals(1, api.syncCalls.size)
        assertTrue(api.syncCalls.single().first != "kr")
        assertTrue(vm.state.value.done)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `mo lai buoi co lo chi doc khi lop van chi doc thi khong tu gui, man hien lai sau khi co Pro thi mo khoa va tu gui`() = runTest {
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT))
        val vm = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00"))
        assertTrue(api.syncCalls.isEmpty())
        assertEquals(ReadOnly.PlanLimit, vm.state.value.readOnly)
        assertEquals(ApiError.READONLY_PLAN_LIMIT, vm.state.value.failedCode)
        vm.shown()
        advanceUntilIdle()
        assertEquals(ReadOnly.PlanLimit, vm.state.value.readOnly)
        api.attendance = { attendanceDto(students) }
        vm.shown()
        advanceUntilIdle()
        assertNull(vm.state.value.readOnly)
        assertEquals(1, api.syncCalls.size)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `mat mang, ban chup con cho sua ma co lo bi tu choi vi goi thi van khoa toi khi server cho sua`() = runTest {
        vm()
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT))
        api.attendance = { throw ApiError.Network }
        val vm = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertEquals(ReadOnly.PlanLimit, vm.state.value.readOnly)
        assertFalse(vm.state.value.canSave)
        assertEquals(listOf("kr"), outbox.all().map { it.idempotencyKey })
        api.attendance = { attendanceDto(students) }
        vm.shown()
        advanceUntilIdle()
        assertNull(vm.state.value.readOnly)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `gui lai luc mat mang roi mo tu ban chup van khoa, co mang thi gui cung khoa`() = runTest {
        vm() // Bản chụp cũ còn cho sửa.
        val limited = ApiError.READONLY_PLAN_LIMIT
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = limited))
        api.attendance = { throw ApiError.Network }
        api.syncHandler = { _, _ -> throw ApiError.Network }
        fun open() = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        val first = open()
        advanceUntilIdle()
        first.resend()
        advanceUntilIdle()

        val kept = outbox.all().single()
        assertEquals(OutboxState.Pending, kept.state)
        assertEquals(limited, kept.errorCode)
        assertFalse(first.state.value.done)
        val reopened = open()
        advanceUntilIdle()
        assertEquals(ReadOnly.PlanLimit, reopened.state.value.readOnly)
        assertEquals(limited, reopened.state.value.failedCode)
        assertFalse(reopened.state.value.canSave)
        val rows = reopened.state.value.rows
        reopened.select("s1", AttStatus.Late)
        assertEquals(rows, reopened.state.value.rows)

        api.attendance = { attendanceDto(students) }
        api.syncHandler = { _, request -> FakeAttendanceApi.okResult(request) }
        reopened.shown()
        advanceUntilIdle()
        assertEquals(listOf(kept.idempotencyKey, kept.idempotencyKey), api.syncCalls.map { it.first })
        assertNull(reopened.state.value.readOnly)
        assertNull(reopened.state.value.failedCode)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `bo diem danh chi doc - xoa lo loi cua buoi va chu hien tai, tai lai ban server`() = runTest {
        val ro = ApiError.READONLY_PLAN_LIMIT
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = ro))
        outbox.enqueue(batch("kr2", "sess-1", state = OutboxState.Failed, errorCode = ro))
        outbox.enqueue(batch("other", "sess-2", state = OutboxState.Failed, errorCode = ro))
        outbox.enqueue(batch("foreign", "sess-1", owner = OutboxOwner("u2", "t1"), state = OutboxState.Failed, errorCode = ro))
        val vm = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00"))
        assertEquals(ro, vm.state.value.failedCode)
        val gets = api.getCalls.size
        vm.discardFailed()
        advanceUntilIdle()
        assertEquals(listOf("other", "foreign"), outbox.all().map { it.idempotencyKey })
        val s = vm.state.value
        assertNull(s.failedCode)
        assertNull(s.error)
        assertEquals(ReadOnly.PlanLimit, s.readOnly)
        assertEquals(gets + 1, api.getCalls.size)
        assertTrue(api.syncCalls.isEmpty())
        assertFalse(s.done)
    }

    @Test
    fun `bo diem danh chi doc loi thi giu lo va bao`() = runTest {
        outbox.enqueue(batch("kr", "sess-1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT))
        val vm = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00"))
        outbox.failOnAll = true
        vm.discardFailed()
        advanceUntilIdle()
        outbox.failOnAll = false
        assertEquals(listOf("kr"), outbox.all().map { it.idempotencyKey })
        val s = vm.state.value
        assertEquals(SaveError(AttendanceViewModel.DISCARD_FAILED, retry = false), s.error)
        assertEquals(ApiError.READONLY_PLAN_LIMIT, s.failedCode)
        assertFalse(s.saving)
    }

    @Test
    fun `mo lai buoi co lo failed - hien gia tri lo, original giu cua server, nut Gui lai`() = runTest {
        outbox.enqueue(batch("kf", "sess-1", state = OutboxState.Failed, errorCode = "FORBIDDEN"))
        val vm = vm()
        val s = vm.state.value
        assertEquals("FORBIDDEN", s.failedCode)
        assertEquals(AttStatus.Unexcused, s.rows.first { it.studentId == "s1" }.status)
        assertEquals(null, s.rows.first { it.studentId == "s1" }.original)
        assertFalse(s.editMode)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.resend()
        advanceUntilIdle()
        assertEquals("kf", api.syncCalls.single().first)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `ket qua stale ap gia tri server, o lai man hinh va bao`() = runTest {
        val vm = vm()
        vm.select("s2", AttStatus.Unexcused)
        api.syncHandler = { _, req ->
            FakeAttendanceApi.okResult(req, results = req.mutations.map {
                if (it.studentId == "s2") MutationResultDto(it.clientMutationId, it.studentId, "stale", current = CurrentDto("late", "Đến muộn", "2026-11-09T17:50:00+07:00", "Cô Lan"))
                else MutationResultDto(it.clientMutationId, it.studentId, "applied")
            })
        }
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(AttStatus.Late, s.rows.first { it.studentId == "s2" }.status)
        assertTrue(s.staleNotice)
        assertFalse(s.done)
        assertTrue(s.editMode)
        assertFalse(s.dirty)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `mat mang luc luu vao outbox, ve T03, bao da luu tren may`() = runTest {
        val vm = vm()
        vm.select("s2", AttStatus.Unexcused)
        api.syncHandler = { _, _ -> throw java.net.UnknownHostException("api") }
        vm.save()
        advanceUntilIdle()

        val batch = outbox.all().single()
        assertEquals("sess-1", batch.sessionId)
        assertTrue(batch.markSessionTaught)
        assertEquals(listOf("present", "unexcused", "present"), batch.mutations.map { it.status })
        assertEquals(listOf<AttendanceNotice>(AttendanceNotice.SavedLocal("sess-1", batch.idempotencyKey)), notices)
        assertEquals(1, enqueued)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `dang ngoai tuyen thi nhan Luu tren may va khong goi API`() = runTest {
        val vm = vm()
        net.set(false)
        advanceUntilIdle()
        assertTrue(vm.state.value.offline)
        assertEquals(SaveLabel.SaveLocal, vm.state.value.label)
        vm.save()
        advanceUntilIdle()
        assertTrue(api.syncCalls.isEmpty())
        assertEquals(1, outbox.all().size)
        assertEquals(listOf<AttendanceNotice>(AttendanceNotice.SavedLocal("sess-1", outbox.all().single().idempotencyKey)), notices)
    }

    @Test
    fun `gui lai lo da luu giu dung khoa va clientMutationId da dung luc luu`() = runTest {
        val vm = vm()
        net.set(false)
        advanceUntilIdle()
        vm.select("s1", AttStatus.Excused)
        vm.save()
        advanceUntilIdle()
        val stored = outbox.all().single()
        assertEquals(3, stored.mutations.size)
        assertEquals(setOf("id-2", "id-3", "id-4"), stored.mutations.map { it.clientMutationId }.toSet())
        assertEquals("id-1", stored.idempotencyKey)
    }

    @Test
    fun `phat lai khi dong ho da doi thi body giong het, ke ca deviceTime va clientUpdatedAt`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        api.syncHandler = { _, _ -> throw ApiError.Http("SERVICE_UNAVAILABLE", 503) }
        vm.save()
        advanceUntilIdle()
        now = now.plusSeconds(120)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertEquals(api.syncCalls[0].first, api.syncCalls[1].first)
        assertEquals(api.syncCalls[0].second, api.syncCalls[1].second)
        assertEquals("2026-11-09T17:45:00.123+07:00", api.syncCalls[1].second.deviceTime)
    }

    @Test
    fun `chua xac dinh chu thi khong luu, bao loi co Thu lai, co chu roi luu duoc`() = runTest {
        owner = null
        val vm = vm()
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveError(AttendanceViewModel.OWNER_MISSING, retry = true), vm.state.value.error)
        assertTrue(api.syncCalls.isEmpty())
        assertTrue(outbox.all().isEmpty())
        owner = OWNER
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `lop khong co hoc sinh thi khong luu`() = runTest {
        assertFalse(vm(attendanceDto(emptyList())).state.value.canSave)
    }

    @Test
    fun `phan tu rejected ma khac thi lo van xong va bao ten hoc sinh`() = runTest {
        val vm = vm()
        api.syncHandler = { _, req ->
            FakeAttendanceApi.okResult(req, results = req.mutations.map {
                if (it.studentId == "s3") MutationResultDto(it.clientMutationId, it.studentId, "rejected", "NOT_FOUND") else MutationResultDto(it.clientMutationId, it.studentId, "applied")
            })
        }
        vm.save()
        advanceUntilIdle()
        // Phải đọc tên em không ghi được rồi mới rời màn.
        assertEquals(AttendanceFollowUp("sess-1", "2026-11-09", notSaved = listOf("Phạm Dũng")), vm.state.value.followUp)
        assertFalse(vm.state.value.done)
        assertTrue(notices.isEmpty())
        vm.followUpRead()
        vm.followUpRead()
        advanceUntilIdle()
        assertEquals(listOf<AttendanceNotice>(AttendanceNotice.Saved(0)), notices)
        assertTrue(vm.state.value.done)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `chu cua engine khac chu cua lo thi bao OWNER_MISSING va khong ghi outbox`() = runTest {
        val other = AttendanceSyncEngine(api, outbox, roster) { OutboxOwner("u2", "t1") }
        val vm2 = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), other, net, { OWNER }, { notices += it }, { enqueued++ }, clock, { "x-${++seq}" })
        api.attendance = { attendanceDto(students) }
        advanceUntilIdle()
        vm2.save()
        advanceUntilIdle()
        assertEquals(SaveError(AttendanceViewModel.OWNER_MISSING, retry = true), vm2.state.value.error)
        assertTrue(outbox.all().isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `thong bao hoc sinh bi tu choi chi hien mot lan - su kien Synced cua chinh lo T04 mang rejected = 0`() = runTest {
        val events = mutableListOf<SyncEvent>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            engine.events.collect { events += it }
        }
        val vm = vm()
        api.syncHandler = { _, req ->
            FakeAttendanceApi.okResult(req, results = req.mutations.map {
                if (it.studentId == "s3") MutationResultDto(it.clientMutationId, it.studentId, "rejected", "NOT_FOUND") else MutationResultDto(it.clientMutationId, it.studentId, "applied")
            })
        }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf<SyncEvent>(SyncEvent.Synced("sess-1", 0)), events)
        job.cancel()
    }

    @Test
    fun `doc outbox loi luc tai thi loadFailed, khong cho luu`() = runTest {
        outbox.failOnAll = true
        val vm = vm()
        assertTrue(vm.state.value.loadFailed)
        assertFalse(vm.state.value.canSave)
    }

    @Test
    fun `han sua so theo thoi diem editableUntil cua server, khong theo ngay cua may`() = runTest {
        vm()
        // App không tự tính 7 ngày: so thời điểm với `editableUntil` (server tính theo giờ tenant, +07:00 = 16:59:59Z).
        // Máy ở UTC lúc 17:30Z vẫn thấy là ngày 9 nhưng đã quá hạn.
        val dto = attendanceDto(students).copy(editableUntil = "2026-11-09T23:59:59+07:00")
        roster.map["sess-1"] = kotlinx.serialization.json.Json.encodeToString(SessionAttendanceDto.serializer(), dto)
        api.attendance = { throw ApiError.Network }
        val utc = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(z: ZoneId?): Clock = this
            override fun instant(): Instant = now
        }
        fun open() = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, utc).also { advanceUntilIdle() }
        now = Instant.parse("2026-11-09T16:59:59Z")
        assertEquals(null, open().state.value.readOnly)
        now = Instant.parse("2026-11-09T17:30:00Z")
        assertEquals(ReadOnly.Expired, open().state.value.readOnly)
    }

    /** Buổi ngày 09/11 đã tải lúc [savedAt], server trả `canEdit = false`; mở khi mất mạng lúc [at]. */
    private suspend fun TestScope.openSaved(savedAt: String?, at: String, status: String = "planned"): AttendanceUiState {
        val dto = attendanceDto(students, status = status, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00").copy(serverTime = savedAt)
        roster.map["sess-1"] = kotlinx.serialization.json.Json.encodeToString(SessionAttendanceDto.serializer(), dto)
        api.attendance = { throw ApiError.Network }
        now = Instant.parse(at)
        return AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock).also { advanceUntilIdle() }.state.value
    }

    @Test
    fun `D1-28 danh sach tai truoc ngay hoc thi den ngay sua duoc, tinh theo ngay tenant`() = runTest {
        val before = "2026-11-08T20:00:00+07:00"
        val open = openSaved(before, "2026-11-08T17:00:00Z") // 00:00 ngày 09 giờ tenant
        assertEquals(null, open.readOnly)
        assertTrue(open.canSave)
        assertEquals(null, openSaved(before, "2026-11-16T16:59:59Z").readOnly)
        assertEquals(ReadOnly.NotYet, openSaved(before, "2026-11-08T16:59:59Z").readOnly)
        assertEquals(ReadOnly.Expired, openSaved(before, "2026-11-16T17:00:00Z").readOnly)
        assertEquals(ReadOnly.Cancelled, openSaved(before, "2026-11-09T10:00:00Z", status = "cancelled").readOnly)
        // Bản chụp của bản app cũ chưa có giờ server.
        assertEquals(null, openSaved(null, "2026-11-09T10:00:00Z").readOnly)
    }

    @Test
    fun `luc luu da trong han ma server khong cho sua thi van khoa vi goi`() = runTest {
        assertEquals(ReadOnly.PlanLimit, openSaved("2026-11-09T00:00:00+07:00", "2026-11-10T10:00:00Z").readOnly)
    }

    @Test
    fun `co mang mo buoi chua toi ngay thi khong moi nang cap`() = runTest {
        now = Instant.parse("2026-11-08T10:00:00Z")
        val vm = vm(attendanceDto(students, canEdit = false, editableUntil = "2026-11-16T23:59:59+07:00"))
        assertEquals(ReadOnly.NotYet, vm.state.value.readOnly)
    }

    @Test
    fun `mo tu ban chup da qua han sua thi chi xem`() = runTest {
        vm()
        val dto = attendanceDto(students).copy(editableUntil = "2026-11-09T23:59:59+07:00")
        roster.map["sess-1"] = kotlinx.serialization.json.Json.encodeToString(SessionAttendanceDto.serializer(), dto)
        api.attendance = { throw ApiError.Network }
        now = Instant.parse("2026-11-10T01:00:00Z")
        val vm2 = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertEquals(ReadOnly.Expired, vm2.state.value.readOnly)
    }

    @Test
    fun `bo thay doi xoa moi lo cua man ke ca lo bi thay, loi xoa thi o lai va bao`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        api.syncHandler = { _, _ -> throw ApiError.Http("SERVICE_UNAVAILABLE", 503) }
        vm.save()
        advanceUntilIdle()
        vm.select("s2", AttStatus.Late) // lô cũ bị thay
        assertEquals(1, outbox.all().size)
        vm.askDiscard()
        vm.discard()
        advanceUntilIdle()
        assertTrue(outbox.all().isEmpty())
        assertTrue(vm.state.value.done)

        val failing = object : OutboxStore by outbox {
            override suspend fun remove(idempotencyKey: String) = error("lỗi đĩa")
        }
        val vm3 = AttendanceViewModel("sess-1", api, failing, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock, { "z-${++seq}" })
        advanceUntilIdle()
        vm3.select("s1", AttStatus.Late)
        api.syncHandler = { _, _ -> throw ApiError.Http("SERVICE_UNAVAILABLE", 503) }
        vm3.save()
        advanceUntilIdle()
        vm3.askDiscard()
        vm3.discard()
        advanceUntilIdle()
        assertEquals(SaveError(AttendanceViewModel.DISCARD_FAILED, retry = false), vm3.state.value.error)
        assertFalse(vm3.state.value.done)
    }

    @Test
    fun `dang luu thi khong hoi bo thay doi va khong bo`() = runTest {
        val vm = vm()
        vm.select("s1", AttStatus.Late)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        api.syncHandler = { _, req -> gate.await(); FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.saving)
        vm.askDiscard()
        vm.discard()
        assertFalse(vm.state.value.confirmDiscard)
        assertFalse(vm.state.value.done)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `back khi co thay doi hoi bo thay doi, o lai hoac bo`() = runTest {
        val vm = vm()
        assertFalse(vm.state.value.dirty)
        vm.select("s1", AttStatus.Late)
        assertTrue(vm.state.value.dirty)
        vm.askDiscard()
        assertTrue(vm.state.value.confirmDiscard)
        vm.stay()
        assertFalse(vm.state.value.confirmDiscard)
        assertFalse(vm.state.value.done)
        vm.askDiscard()
        vm.discard()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertTrue(api.syncCalls.isEmpty())
    }

    @Test
    fun `buoi qua 7 ngay hoac da huy chi xem, khong luu va khong mo hang`() = runTest {
        val expired = vm(attendanceDto(students, status = "taught", canEdit = false))
        assertEquals(ReadOnly.Expired, expired.state.value.readOnly)
        expired.toggle("s1")
        assertNull(expired.state.value.expandedId)
        assertFalse(expired.state.value.canSave)

        val cancelled = vm(attendanceDto(students, status = "cancelled", canEdit = false))
        assertEquals(ReadOnly.Cancelled, cancelled.state.value.readOnly)
    }

    @Test
    fun `server loi hoac im lang qua 5 giay thi mo bang ban chup`() = runTest {
        vm()
        listOf<() -> SessionAttendanceDto>({ throw ApiError.Http("INTERNAL_ERROR", 500) }, { throw ApiError.Timeout }).forEach { reply ->
            api.attendance = reply
            val vm = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
            advanceUntilIdle()
            assertEquals(3, vm.state.value.rows.size)
        }
        val silent = object : AttendanceApi by api {
            override suspend fun get(sessionId: String): SessionAttendanceDto = kotlinx.coroutines.awaitCancellation()
        }
        val vm = AttendanceViewModel("sess-1", silent, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertEquals(3, vm.state.value.rows.size)

        api.attendance = { throw ApiError.Http("NOT_FOUND", 404) }
        val gone = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertTrue(gone.state.value.loadFailed)
        assertTrue(gone.state.value.notFound)
    }

    @Test
    fun `tai loi mang thi mo bang ban chup, khong co ban chup thi bao loi`() = runTest {
        val first = vm()
        assertTrue(roster.map.containsKey("sess-1"))
        assertFalse(first.state.value.loadFailed)

        api.attendance = { throw ApiError.Network }
        val offline = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertEquals(3, offline.state.value.rows.size)
        assertFalse(offline.state.value.loadFailed)

        roster.map.clear()
        val none = AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), engine, net, { OWNER }, {}, {}, clock)
        advanceUntilIdle()
        assertTrue(none.state.value.loadFailed)
        assertFalse(none.state.value.notFound)
    }

    @Test
    fun `lo dang cho trong outbox - original la gia tri lo, editMode, khong dirty`() = runTest {
        outbox.enqueue(batch("k", "sess-1"))
        val vm = vm()
        val row = vm.state.value.rows.first { it.studentId == "s1" }
        assertEquals(AttStatus.Unexcused, row.status)
        assertEquals(AttStatus.Unexcused, row.original)
        assertTrue(vm.state.value.editMode)
        assertFalse(vm.state.value.dirty)
    }

    // --- Ghi chú từng học sinh (#18, Figma A28) ---

    private fun noteBatch(key: String, note: String?, state: OutboxState) = batch(key, state = state, errorCode = if (state == OutboxState.Failed) "FORBIDDEN" else null)
        .let { b -> b.copy(mutations = b.mutations.map { it.copy(note = note) }) }

    @Test
    fun `che do sua chi doi ghi chu thi dirty va gui mot mutation kem ghi chu da cat khoang trang`() = runTest {
        val vm = vm(attendanceDto(listOf(item("s1", "An", "present"), item("s2", "Chi", "late", note = "Muộn 5 phút")), status = "taught"))
        assertFalse(vm.state.value.dirty)
        vm.editNote("s2", "  Muộn 15 phút  ")
        assertTrue(vm.state.value.dirty)
        assertTrue(vm.state.value.canSave)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        val m = api.syncCalls.single().second.mutations.single()
        assertEquals("s2", m.studentId)
        assertEquals("late", m.status)
        assertEquals("Muộn 15 phút", m.note)
    }

    @Test
    fun `ghi chu rong hoac chi khoang trang gui null, chi them khoang trang thi khong dirty`() = runTest {
        val vm = vm(attendanceDto(listOf(item("s1", "An", "present", note = "Ốm")), status = "taught"))
        vm.editNote("s1", " Ốm ")
        assertFalse(vm.state.value.dirty)
        vm.editNote("s1", "   ")
        assertTrue(vm.state.value.dirty)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertNull(api.syncCalls.single().second.mutations.single().note)
    }

    @Test
    fun `ghi chu toi da 500 ky tu`() = runTest {
        val vm = vm()
        vm.editNote("s1", "a".repeat(NOTE_MAX + 20))
        assertEquals(NOTE_MAX, vm.state.value.rows.first().note!!.length)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertEquals(NOTE_MAX, api.syncCalls.single().second.mutations.first { it.studentId == "s1" }.note!!.length)
    }

    @Test
    fun `go ghi chu khong bi thu hang sau khi chon trang thai`() = runTest {
        val vm = vm()
        vm.toggle("s1")
        vm.select("s1", AttStatus.Late)
        advanceTimeBy(100)
        vm.editNote("s1", "Đến muộn")
        advanceTimeBy(1_000)
        assertEquals("s1", vm.state.value.expandedId)
    }

    @Test
    fun `lop chi doc thi khong sua ghi chu`() = runTest {
        val vm = vm(attendanceDto(students, status = "cancelled"))
        vm.editNote("s1", "x")
        assertNull(vm.state.value.rows.first().note)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun `doi ghi chu sau loi thi bo lo cu, lo moi khoa moi`() = runTest {
        val vm = vm()
        api.syncHandler = { _, _ -> throw ApiError.Http("INTERNAL_ERROR", 500) }
        vm.save()
        advanceUntilIdle()
        vm.editNote("s1", "Ốm")
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertTrue(api.syncCalls[0].first != api.syncCalls[1].first)
        assertEquals("Ốm", api.syncCalls[1].second.mutations.first { it.studentId == "s1" }.note)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `luu ngoai tuyen giu ghi chu trong outbox`() = runTest {
        net.set(false)
        val vm = vm()
        vm.editNote("s2", "Quên vở")
        vm.save()
        advanceUntilIdle()
        assertEquals("Quên vở", outbox.all().single().mutations.first { it.studentId == "s2" }.note)
    }

    @Test
    fun `lo dang cho co ghi chu - hien ghi chu, coi nhu da luu, khong dirty`() = runTest {
        outbox.enqueue(noteBatch("k", "Đến muộn", OutboxState.Pending))
        val vm = vm()
        val row = vm.state.value.rows.first { it.studentId == "s1" }
        assertEquals("Đến muộn", row.note)
        assertEquals("Đến muộn", row.originalNote)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun `lo loi co ghi chu - hien ghi chu, originalNote giu cua server, Gui lai gui ghi chu`() = runTest {
        outbox.enqueue(noteBatch("kf", "Đến muộn", OutboxState.Failed))
        val vm = vm(attendanceDto(listOf(item("s1", "An", note = "cũ"), item("s2", "Chi"))))
        val row = vm.state.value.rows.first { it.studentId == "s1" }
        assertEquals("Đến muộn", row.note)
        assertEquals("cũ", row.originalNote)
        assertTrue(row.changed)
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.resend()
        advanceUntilIdle()
        assertEquals("Đến muộn", api.syncCalls.single().second.mutations.single().note)
    }
    private fun TestScope.vmUndo(undoKey: String, dto: SessionAttendanceDto = attendanceDto(students)): AttendanceViewModel {
        api.attendance = { dto }
        return AttendanceViewModel(
            "sess-1", api, outbox, roster, FixedDevice(), engine, net, { owner }, { notices += it }, { enqueued++ }, clock, { "id-${++seq}" },
            undoKey = undoKey,
        ).also { advanceUntilIdle() }
    }

    /** Lưu ngoại tuyến: An "Vắng KP", ghi chú cho Dũng; trả khóa "Hoàn tác" của toast. */
    private fun TestScope.saveOfflineForUndo(): String {
        val first = vm()
        net.set(false)
        advanceUntilIdle()
        first.select("s2", AttStatus.Unexcused)
        first.toggle("s3")
        first.editNote("s3", "Đi muộn 10 phút")
        first.save()
        advanceUntilIdle()
        return (notices.single() as AttendanceNotice.SavedLocal).undoKey!!
    }

    @Test
    fun `luu online server nhan thi thong bao Saved, khong co Hoan tac`() = runTest {
        val vm = vm()
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        vm.save()
        advanceUntilIdle()
        assertTrue(notices.none { it is AttendanceNotice.SavedLocal })
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `het gio khi gui thi van luu tren may nhung khong co Hoan tac`() = runTest {
        val vm = vm()
        api.syncHandler = { _, _ -> throw ApiError.Timeout }
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf<AttendanceNotice>(AttendanceNotice.SavedLocal("sess-1", null)), notices)
        assertEquals(1, outbox.all().size)
    }

    @Test
    fun `hoan tac mo lai T04, tai xong moi bo lo, hien lai trang thai, ghi chu chua luu va luu lai lap lo moi`() = runTest {
        val key = saveOfflineForUndo()
        assertEquals(1, outbox.all().size)

        val vm = vmUndo(key)
        assertTrue(outbox.all().isEmpty())
        val s = vm.state.value
        assertEquals(listOf(AttStatus.Present, AttStatus.Unexcused, AttStatus.Present), s.rows.map { it.status })
        assertEquals("Đi muộn 10 phút", s.rows.first { it.studentId == "s3" }.note)
        assertTrue(s.dirty)
        assertFalse(s.editMode)
        assertTrue(s.canSave)
        assertNull(s.error)

        vm.save()
        advanceUntilIdle()
        val again = outbox.all().single()
        assertTrue(again.idempotencyKey != key)
        // Lần đầu (buổi chưa dạy): lại gửi mọi học sinh.
        assertEquals(listOf("present", "unexcused", "present"), again.mutations.map { it.status })
        assertEquals("Đi muộn 10 phút", again.mutations.first { it.studentId == "s3" }.note)
    }

    @Test
    fun `hoan tac ma tai T04 loi thi khong bo lo, lo van cho gui`() = runTest {
        val key = saveOfflineForUndo()
        api.attendance = { throw ApiError.Http("FORBIDDEN", 403) }
        val vm = AttendanceViewModel(
            "sess-1", api, outbox, roster, FixedDevice(), engine, net, { owner }, { notices += it }, { enqueued++ }, clock, { "id-${++seq}" },
            undoKey = key,
        ).also { advanceUntilIdle() }
        assertTrue(vm.state.value.loadFailed)
        assertEquals(key, outbox.all().single().idempotencyKey)
    }

    @Test
    fun `hoan tac khi lo da gui thi bao khong hoan tac duoc va hien ban server`() = runTest {
        val key = saveOfflineForUndo()
        // Đồng bộ nền vừa gửi xong lô.
        net.set(true)
        engine.flush()
        val vm = vmUndo(key, attendanceDto(students))
        assertEquals(AttendanceViewModel.UNDO_SENT, vm.state.value.error?.code)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun `hoan tac lo sua cua buoi da day thi luu lai chi gui hoc sinh doi`() = runTest {
        val dto = attendanceDto(listOf(item("s1", "An", "present"), item("s2", "Chi", "present")), status = "taught")
        outbox.enqueue(
            OutboxBatch(
                "k-edit", "sess-1", OWNER, "device-1", "2026-11-09T17:40:00.000+07:00",
                listOf(OutboxMutation("m1", "s2", "late", "Kẹt xe", "2026-11-09T17:40:00.000+07:00")), true, 1,
            ),
        )
        val vm = vmUndo("k-edit", dto)
        assertTrue(vm.state.value.editMode)
        assertTrue(vm.state.value.dirty)
        net.set(false)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        val m = outbox.all().single().mutations.single()
        assertEquals("s2" to "late", m.studentId to m.status)
        assertEquals("Kẹt xe", m.note)
        assertTrue(m.clientMutationId != "m1")
    }

    private fun shifted(month: String?) {
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req).copy(adjustments = listOf(AttendanceAdjustmentDto("s3", -200_000, month))) }
    }

    @Test
    fun `em da nghi con ky sau thi chi bao thoang qua`() = runTest {
        val vm = vm()
        shifted("2026-12")
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertEquals("2026-12", (notices.single() as AttendanceNotice.Saved).followUp!!.shifts.single().month)
    }

    @Test
    fun `em da nghi khong con ky sau thi hien hop roi moi dong`() = runTest {
        val vm = vm()
        shifted(null)
        vm.save()
        advanceUntilIdle()
        assertFalse(vm.state.value.done)
        assertFalse(vm.state.value.canSave)
        assertEquals(FeeShift("s3", "Phạm Dũng", -200_000), vm.state.value.followUp!!.byHand.single())
        vm.followUpRead()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
    }

    /** Hộp T04 và thẻ Hôm nay dùng chung một việc đã lưu. */
    private fun TestScope.stored(store: FollowUpStore): AttendanceViewModel {
        api.attendance = { attendanceDto(students) }
        val e = AttendanceSyncEngine(api, outbox, roster, record = store::add) { OWNER }
        return AttendanceViewModel("sess-1", api, outbox, roster, FixedDevice(), e, net, { OWNER }, { notices += it }, {}, clock, { "id-${++seq}" }, onFollowUpRead = store::done).also { advanceUntilIdle() }
    }

    @Test
    fun `hop chua doc ma app bi tat thi con the, doc xong thi khong con the`() = runTest {
        val store = FollowUpStore(MemoryCache(), kotlinx.coroutines.flow.MutableStateFlow(OWNER))
        val vm = stored(store)
        shifted(null)
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf(vm.state.value.followUp), store.items.first())
        vm.followUpRead()
        advanceUntilIdle()
        assertTrue(store.items.first().isEmpty())
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `sua lai o T04 bu het the chua doc thi khong hien hop, bao thoang qua thi khong de lai the`() = runTest {
        val store = FollowUpStore(MemoryCache(), kotlinx.coroutines.flow.MutableStateFlow(OWNER))
        store.add(OWNER, "k0", AttendanceFollowUp("sess-1", "2026-11-09", listOf(FeeShift("s3", "Phạm Dũng", 200_000))))
        val vm = stored(store)
        shifted(null)
        vm.save()
        advanceUntilIdle()
        assertNull(vm.state.value.followUp)
        assertTrue(vm.state.value.done)
        assertTrue(store.items.first().isEmpty())
        val again = stored(store)
        shifted("2026-12")
        again.save()
        advanceUntilIdle()
        assertTrue(again.state.value.done)
        assertTrue(store.items.first().isEmpty())
    }

    @Test
    fun `lo nen bo ban chup luc T04 dang mo thi luu ngoai mang van co ngay va ten lop`() = runTest {
        val vm = vm()
        roster.map.clear()
        net.set(false)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        val pending = OutboxPendingAttendance(outbox, roster, engine) { OWNER }
        assertEquals("Toán 9A", pending.of("s1").single().className)
    }
}
