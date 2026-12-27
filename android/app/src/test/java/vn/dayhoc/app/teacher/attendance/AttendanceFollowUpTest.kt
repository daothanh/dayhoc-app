package vn.dayhoc.app.teacher.attendance

import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.localdb.CachedJson
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.resourceStr

private val ME = OWNER.copy(tenantId = "t1")

private class MemoryCache : JsonCache {
    val map = mutableMapOf<Triple<String, String, String>, String>()
    override fun userId() = ME.userId
    override suspend fun cached(kind: String, userId: String, tenantId: String) = map[Triple(kind, userId, tenantId)]?.let { CachedJson(it, 0) }
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) { map[Triple(kind, userId, tenantId)] = json }
    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceFollowUpTest {
    private fun texts(vararg s: FeeShift, notSaved: List<String> = emptyList()) = followUpTexts(AttendanceFollowUp("b1", "2026-11-30", s.toList(), notSaved), resourceStr)

    @Test
    fun `cau bao lech hoc phi`() {
        assertEquals("Đã lưu. Lê Chi: sẽ trừ vào hóa đơn tháng 12.", texts(FeeShift("s1", "Lê Chi", -200_000, "2026-12")).single().title)
        assertEquals("Đã lưu. Lê Chi: sẽ cộng vào hóa đơn tháng 12.", texts(FeeShift("s1", "Lê Chi", 200_000, "2026-12")).single().title)
        val minus = texts(FeeShift("s1", "Lê Chi", -200_000)).single()
        assertEquals("Đã lưu. Học phí Lê Chi lệch 200.000 đ", minus.title)
        assertEquals("Buổi 30/11 đã nằm trong hóa đơn đã gửi, nay ít hơn 200.000 đ. Em không còn kỳ sau để trừ. Hãy tự xử lý với phụ huynh.", minus.body)
        assertTrue("nay nhiều hơn 200.000 đ. Em không còn kỳ sau để cộng." in texts(FeeShift("s1", "Lê Chi", 200_000)).single().body)
        val many = texts(FeeShift("s1", "Lê Chi", -200_000), FeeShift("s2", "Trần Bình", 100_000, "2026-12")).single()
        assertEquals("Đã lưu. Học phí 2 em bị lệch", many.title)
        assertEquals("Lê Chi: nay ít hơn 200.000 đ, không còn kỳ sau để trừ.\nTrần Bình: sẽ cộng 100.000 đ vào hóa đơn tháng 12.\nHãy tự xử lý với phụ huynh.", many.body)
    }

    @Test
    fun `em khong ghi duoc neu truoc phan tien`() {
        val list = texts(FeeShift("s1", "Lê Chi", -200_000), notSaved = listOf("Trần Bình"))
        assertEquals("Chưa lưu điểm danh của Trần Bình buổi 30/11", list.first().title)
        assertEquals(2, list.size)
        assertFalse(AttendanceFollowUp("b1", "2026-11-30", listOf(FeeShift("s1", "Lê Chi", -1, "2026-12")), listOf("Trần Bình")).brief)
    }

    @Test
    fun `server cu khong co adjustments`() {
        val r = Json { ignoreUnknownKeys = true }.decodeFromString(SyncResultDto.serializer(), """{"sessionId":"b1","sessionStatus":"taught","results":[]}""")
        assertNull(followUpOf("2026-11-30", r) { "x" })
    }

    @Test
    fun `gui nen thi bao ten em, T04 tu bao lo cua no`() = runTest {
        val api = FakeAttendanceApi()
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val roster = InMemoryRoster()
        val saved = Json.encodeToString(SessionAttendanceDto.serializer(), attendanceDto(listOf(item("s1", "Lê Chi"))))
        roster.map["sess-1"] = saved
        val engine = AttendanceSyncEngine(api, outbox, roster) { OWNER }
        val events = mutableListOf<SyncEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { engine.events.collect { events += it } }
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req).copy(adjustments = listOf(AttendanceAdjustmentDto("s1", -200_000))) }
        engine.flush()
        assertEquals(SyncEvent.FollowUp(OWNER, AttendanceFollowUp("sess-1", "2026-11-09", listOf(FeeShift("s1", "Lê Chi", -200_000)))), events.last())
        events.clear()
        roster.map["sess-1"] = saved
        outbox.enqueue(batch("k2"))
        engine.flush(own = "k2")
        assertEquals(listOf<SyncEvent>(SyncEvent.Synced("sess-1")), events)
        job.cancel()
    }

    @Test
    fun `luu toi khi Da hieu, theo dung chu`() = runTest {
        val cache = MemoryCache()
        val owner = MutableStateFlow<OutboxOwner?>(ME)
        val item = AttendanceFollowUp("b1", "2026-11-30", listOf(FeeShift("s1", "Lê Chi", -200_000)))
        FollowUpStore(cache, owner).add(ME, item)
        // Mở lại app vẫn còn.
        val store = FollowUpStore(cache, owner)
        store.add(ME, item)
        assertEquals(listOf(item), store.items.first())
        owner.value = OutboxOwner(ME.userId, "t2")
        assertTrue(store.items.first().isEmpty())
        owner.value = ME
        store.done(item)
        assertTrue(store.items.first().isEmpty())
    }

    @Test
    fun `diem danh cua mot em con tren may`() = runTest {
        val limited = batch("k2", "sess-2", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT)
        val outbox = InMemoryOutbox(listOf(batch("k1"), limited, batch("k3", "sess-3", owner = OutboxOwner("u9", "t1"))))
        val roster = InMemoryRoster()
        roster.map["sess-1"] = Json.encodeToString(SessionAttendanceDto.serializer(), attendanceDto(listOf(item("s1", "Lê Chi"))))
        val api = FakeAttendanceApi()
        val pending = OutboxPendingAttendance(outbox, roster, AttendanceSyncEngine(api, outbox, roster) { OWNER }) { OWNER }
        assertEquals(
            setOf(WaitingSession("sess-1", "Toán 9A", LocalDate.parse("2026-11-09")), WaitingSession("sess-2", planLimited = true)),
            pending.of("s1").toSet(),
        )
        assertTrue(pending.of("s2").isEmpty())
        pending.send()
        assertEquals(listOf("k1"), api.syncCalls.map { it.first })
        assertEquals(listOf("sess-2"), pending.of("s1").map { it.sessionId })
        // Chỉ bỏ lô vượt gói của chính mình.
        pending.discard(setOf("sess-2", "sess-3"))
        assertEquals(listOf("k3"), outbox.all().map { it.idempotencyKey })
    }
}
