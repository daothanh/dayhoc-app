package vn.dayhoc.app.teacher.attendance

import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

internal class MemoryCache : JsonCache {
    val map = mutableMapOf<Triple<String, String, String>, String>()
    override fun userId() = ME.userId
    override suspend fun cached(kind: String, userId: String, tenantId: String) = map[Triple(kind, userId, tenantId)]?.let { CachedJson(it, 0) }
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) { map[Triple(kind, userId, tenantId)] = json }
    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) = Unit
}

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

    private val api = FakeAttendanceApi()
    private val outbox = InMemoryOutbox()
    private val roster = InMemoryRoster()
    private val store = FollowUpStore(MemoryCache(), MutableStateFlow(OWNER))
    private val engine = AttendanceSyncEngine(api, outbox, roster, record = store::add) { OWNER }
    private val pending = OutboxPendingAttendance(outbox, roster, engine) { OWNER }

    /** Buổi có hai lô chờ của em s1: sửa thành vắng rồi sửa lại có mặt khi mất mạng. */
    private suspend fun twoBatches() {
        roster.map["sess-1"] = Json.encodeToString(SessionAttendanceDto.serializer(), attendanceDto(listOf(item("s1", "Lê Chi", "present"))))
        listOf("k1" to "unexcused", "k2" to "present").forEach { (k, status) ->
            val b = batch(k)
            outbox.enqueue(b.copy(mutations = listOf(b.mutations.first().copy(clientMutationId = "m-$k", studentId = "s1", status = status))))
        }
    }

    private fun answer(key: String, req: SyncRequestDto, second: Long = 200_000, month: String? = null) =
        FakeAttendanceApi.okResult(req).copy(adjustments = listOf(AttendanceAdjustmentDto("s1", if (key == "k1") -200_000 else second, month)))

    @Test
    fun `gui nen thi luu the co ten em`() = runTest {
        twoBatches()
        outbox.remove("k2")
        api.syncHandler = ::answer
        engine.flush()
        assertEquals(listOf(AttendanceFollowUp("sess-1", "2026-11-09", listOf(FeeShift("s1", "Lê Chi", -200_000)))), store.items.first())
        assertTrue(roster.map.isEmpty())
    }

    @Test
    fun `hai lo cung buoi bu het nhau thi khong con the, xong het moi bo ban chup`() = runTest {
        twoBatches()
        api.syncHandler = ::answer
        engine.flush()
        assertTrue(store.items.first().isEmpty())
        assertTrue(roster.map.isEmpty())
    }

    @Test
    fun `hai lo cung buoi bu mot phan thi the ghi tong`() = runTest {
        twoBatches()
        api.syncHandler = { k, r -> answer(k, r, second = 50_000) }
        engine.flush()
        assertEquals(listOf(FeeShift("s1", "Lê Chi", -150_000)), store.items.first().single().shifts)
    }

    @Test
    fun `da doc the cua lo dau roi thi lo sau bao phan moi, khac thang thi khong bu`() = runTest {
        val first = AttendanceFollowUp("sess-1", "2026-11-09", listOf(FeeShift("s1", "Lê Chi", -200_000)))
        store.add(OWNER, "k1", first)
        store.done(first)
        val back = first.copy(shifts = listOf(FeeShift("s1", "Lê Chi", 200_000)))
        assertEquals(back, store.add(OWNER, "k2", back))
        val later = first.copy(shifts = listOf(FeeShift("s1", "Lê Chi", -200_000, "2026-12")))
        assertEquals(2, store.add(OWNER, "k3", later)!!.shifts.size)
    }

    @Test
    fun `lo sau mat mang hoac bi giu thi con ngay va ten lop, ban chup theo lo da gui`() = runTest {
        twoBatches()
        api.syncHandler = { k, r -> if (k == "k2") throw ApiError.Network else answer(k, r) }
        engine.flush()
        assertEquals(-200_000L, store.items.first().single().shifts.single().amount)
        assertEquals(WaitingSession("sess-1", "Toán 9A", LocalDate.parse("2026-11-09")), pending.of("s1").single())
        assertEquals("unexcused", Json.decodeFromString(SessionAttendanceDto.serializer(), roster.map.getValue("sess-1")).items.single().status)
        api.syncHandler = { _, r -> FakeAttendanceApi.okResult(r, results = r.mutations.map { MutationResultDto(it.clientMutationId, it.studentId, "rejected", ApiError.READONLY_PLAN_LIMIT) }) }
        engine.flush()
        assertEquals(LocalDate.parse("2026-11-09"), pending.of("s1").single().date)
        assertEquals(-200_000L, store.items.first().single().shifts.single().amount)
    }

    /** Thẻ đã ghi mà xóa lô lỗi: gửi lại cùng khóa, server trả y như cũ. */
    @Test
    fun `xoa lo loi roi gui lai thi khong mat va khong cong hai lan`() = runTest {
        twoBatches()
        outbox.remove("k2")
        api.syncHandler = ::answer
        outbox.failRemove = true
        assertEquals(FlushResult.Retry, engine.flush().result)
        assertEquals(-200_000L, store.items.first().single().shifts.single().amount)
        val saved = Json.encodeToString(SessionAttendanceDto.serializer(), attendanceDto(listOf(item("s1", "Lê Chi"))))
        roster.map["sess-1"] = saved
        engine.flush()
        assertEquals(-200_000L, store.items.first().single().shifts.single().amount)
        // Đã đọc thẻ rồi mới gửi lại được: không hiện lại.
        store.done(store.items.first().single())
        roster.map["sess-1"] = saved
        outbox.failRemove = false
        engine.flush()
        assertTrue(store.items.first().isEmpty())
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `the da ve 0 thi gui lai lo cu khong lam the hien lai`() = runTest {
        val a = AttendanceFollowUp("sess-1", "2026-11-09", listOf(FeeShift("s1", "Lê Chi", -200_000)))
        store.add(OWNER, "k1", a)
        val b = a.copy(shifts = listOf(FeeShift("s1", "Lê Chi", 200_000)))
        assertNull(store.add(OWNER, "k2", b))
        assertNull(store.add(OWNER, "k2", b))
        assertNull(store.add(OWNER, "k1", a))
        assertTrue(store.items.first().isEmpty())
    }

    @Test
    fun `du lieu may dang cu thi bo qua, van ghi tiep duoc`() = runTest {
        val cache = MemoryCache()
        val old = FollowUpStore(cache, MutableStateFlow(OWNER))
        cache.cache("attendance_follow_ups", OWNER.userId, OWNER.tenantId, """[{"sessionId":"b0","sessionDate":"2026-11-01"}]""")
        old.items.first()
        val item = AttendanceFollowUp("b1", "2026-11-30", listOf(FeeShift("s1", "Lê Chi", -200_000)))
        old.add(OWNER, "k1", item)
        assertTrue(item in old.items.first())
    }

    @Test
    fun `tieu de dem so em, khong dem so dong`() {
        val list = texts(FeeShift("s1", "Lê Chi", -200_000), FeeShift("s1", "Lê Chi", 200_000, "2026-12"), FeeShift("s2", "Trần Bình", 100_000))
        assertEquals("Đã lưu. Học phí 2 em bị lệch", list.single().title)
    }

    @Test
    fun `lo sau bi bo thi giu so cua lo dau`() = runTest {
        twoBatches()
        api.syncHandler = { k, r -> if (k == "k2") throw ApiError.Http("SESSION_CANCELLED", 409) else answer(k, r) }
        engine.flush()
        assertEquals(-200_000L, store.items.first().single().shifts.single().amount)
        assertTrue(roster.map.isEmpty())
    }

    @Test
    fun `luu toi khi Da hieu, theo dung chu`() = runTest {
        val cache = MemoryCache()
        val owner = MutableStateFlow<OutboxOwner?>(ME)
        val item = AttendanceFollowUp("b1", "2026-11-30", listOf(FeeShift("s1", "Lê Chi", -200_000)))
        FollowUpStore(cache, owner).add(ME, "k1", item)
        // Mở lại app vẫn còn.
        val store = FollowUpStore(cache, owner)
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
