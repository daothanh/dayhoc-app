package vn.dayhoc.app.teacher.attendance

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.neverLeftDevice

/** Quy tắc giữ/xóa/failed nằm trong fixtures (`flush_rules.json`); đây là các ca về khóa, thứ tự và lỗi bất ngờ. */
@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceSyncEngineTest {
    private val api = FakeAttendanceApi()
    private val roster = InMemoryRoster()
    private var owner: OutboxOwner? = OWNER

    private fun engine(outbox: OutboxStore) = AttendanceSyncEngine(api, outbox, roster) { owner }

    @Test
    fun `dung khoa, body va moc gio da luu khi phat lai`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val e = engine(outbox)
        api.syncHandler = { _, _ -> throw ApiError.Network }
        e.flush()
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        e.flush()
        assertEquals(2, api.syncCalls.size)
        assertEquals(api.syncCalls[0], api.syncCalls[1])
        assertEquals("2026-11-09T17:40:00.000+07:00", api.syncCalls[1].second.deviceTime)
        assertEquals("m-k1", api.syncCalls[1].second.mutations.single().clientMutationId)
    }

    @Test
    fun `lan goi den luc ban thi cho roi chay lai, lo moi vao trong luc do van duoc gui`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val gate = CompletableDeferred<Unit>()
        api.syncHandler = { key, req -> if (key == "k1") gate.await(); FakeAttendanceApi.okResult(req) }
        val e = engine(outbox)
        val first = async { e.flush() }
        advanceUntilIdle()
        outbox.enqueue(batch("k2", "sess-2"))
        val second = async { e.flush() }
        advanceUntilIdle()
        gate.complete(Unit)
        assertEquals(FlushResult.Done, first.await().result)
        assertEquals(FlushResult.Done, second.await().result)
        assertEquals(listOf("k1", "k2"), api.syncCalls.map { it.first })
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `enqueueAndFlush ghi outbox roi gui trong mot lan giu khoa va tra ket qua cua lo`() = runTest {
        val outbox = InMemoryOutbox()
        val report = engine(outbox).enqueueAndFlush(batch("k1"))
        assertTrue(report.outcomes["k1"] is BatchOutcome.Synced)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `enqueue va enqueueAndFlush nem OwnerMismatch khi chu khac chu cua lo, khong ghi outbox`() = runTest {
        val outbox = InMemoryOutbox()
        owner = OutboxOwner("u2", "t1")
        val e = engine(outbox)
        try { e.enqueueAndFlush(batch("k1")); error("phải ném") } catch (_: OwnerMismatchException) {}
        try { e.enqueue(batch("k2")); error("phải ném") } catch (_: OwnerMismatchException) {}
        owner = null
        try { e.enqueue(batch("k3")); error("phải ném") } catch (_: OwnerMismatchException) {}
        assertTrue(outbox.all().isEmpty())
        assertTrue(api.syncCalls.isEmpty())
    }

    @Test
    fun `flushAllOf gui lo cua mot nguoi o moi tenant, khong dung lo cua nguoi khac, khong can gan chu`() = runTest {
        val outbox = InMemoryOutbox(
            listOf(
                batch("k1", "s1"),
                batch("k2", "s2", owner = OutboxOwner("u1", "t2")),
                batch("k3", "s3", owner = OutboxOwner("u2", "t1")),
            ),
        )
        owner = null
        engine(outbox).flushAllOf("u1") { "u1" }
        assertEquals(listOf("k1", "k2"), api.syncCalls.map { it.first })
        assertEquals(listOf("k3"), outbox.all().map { it.idempotencyKey })
    }

    @Test
    fun `flushAllOf tra cac buoi bi bo vi da huy hoac qua han`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", "s1"), batch("k2", "s1"), batch("k3", "s2"), batch("k4", "s3")))
        api.syncHandler = { _, req ->
            when (req.sessionId) {
                "s1" -> throw ApiError.Http("SESSION_CANCELLED", 409)
                "s2" -> throw ApiError.Http("VALIDATION_FAILED", 422)
                else -> FakeAttendanceApi.okResult(req)
            }
        }
        assertEquals(setOf("s1"), engine(outbox).flushAllOf("u1") { "u1" })
    }

    @Test
    fun `flushAllOf gui lai lo het luot thu voi dung khoa va noi dung cu, khong gui lai lo bi tu choi that`() = runTest {
        val outbox = InMemoryOutbox(
            listOf(
                batch("k1", "s1", attempts = 9),
                batch("k2", "s2", state = OutboxState.Failed, errorCode = "HTTP_403"),
                batch("k3", "s3", state = OutboxState.Failed, errorCode = "FORBIDDEN"),
                batch("k4", "s4", state = OutboxState.Failed, errorCode = "MAX_ATTEMPTS", owner = OutboxOwner("u2", "t1")),
            ),
        )
        val e = engine(outbox)
        api.syncHandler = { _, _ -> throw ApiError.Http("INTERNAL", 500) }
        e.flush()
        assertEquals("MAX_ATTEMPTS", outbox.all().first { it.idempotencyKey == "k1" }.errorCode)

        // Server vẫn lỗi: gửi thật một lần, lô về chờ gửi và đếm lại từ đầu.
        e.flushAllOf("u1") { "u1" }
        assertEquals(listOf("k1", "k1", "k2"), api.syncCalls.map { it.first }.sorted())
        outbox.all().filter { it.idempotencyKey in setOf("k1", "k2") }.forEach { assertEquals(OutboxState.Pending to 1, it.state to it.attempts) }

        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        e.flushAllOf("u1") { "u1" }
        assertEquals(1, api.syncCalls.filter { it.first == "k1" }.toSet().size)
        assertEquals(listOf("k3", "k4"), outbox.all().map { it.idempotencyKey }.sorted())
        assertTrue(outbox.all().all { it.state == OutboxState.Failed })
    }

    @Test
    fun `flushAllOf doi nguoi roi thi khong dong toi lo het luot thu`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = "MAX_ATTEMPTS")))
        engine(outbox).flushAllOf("u1") { "u2" }
        assertTrue(api.syncCalls.isEmpty())
        assertEquals(OutboxState.Failed, outbox.all().single().state)
    }

    @Test
    fun `flushAllOf dung khi nguoi dang nhap da doi`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", "s1"), batch("k2", "s2")))
        var current: String? = "u1"
        api.syncHandler = { _, req -> current = "u2"; FakeAttendanceApi.okResult(req) }
        engine(outbox).flushAllOf("u1") { current }
        assertEquals(listOf("k1"), api.syncCalls.map { it.first })
        assertEquals(listOf("k2"), outbox.all().map { it.idempotencyKey })
    }

    private var seq = 0
    private fun clockAt(iso: String) = java.time.Clock.fixed(java.time.Instant.parse(iso), java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
    private fun readOnlyEngine(outbox: OutboxStore) =
        AttendanceSyncEngine(api, outbox, roster, clockAt("2026-11-10T03:00:00Z"), { "new-${++seq}" }) { owner }

    @Test
    fun `lop chi doc - giu lo failed kem ma, khong tu gui lai, buoi khac van gui`() = runTest {
        val ro = readOnlyUntilUpgrade { false }
        api.syncHandler = { key, req -> if (req.sessionId == "sess-2") FakeAttendanceApi.okResult(req) else ro(key, req) }
        val outbox = InMemoryOutbox(listOf(batch("k1"), batch("k2", "sess-2")))
        val e = readOnlyEngine(outbox)
        val report = e.flush()
        assertEquals(FlushResult.Done, report.result)
        assertEquals(BatchOutcome.Failed(ApiError.READONLY_PLAN_LIMIT), report.outcomes["k1"])
        assertEquals(listOf("k1"), outbox.all().map { it.idempotencyKey })
        assertEquals(ApiError.READONLY_PLAN_LIMIT, outbox.all().single().errorCode)
        // Lần flush sau (worker, có mạng lại…) không gửi lại lô failed.
        e.flush()
        assertEquals(listOf("k1", "k2"), api.syncCalls.map { it.first })
    }

    @Test
    fun `nang cap roi thi resumeReadOnly gui lai bang khoa moi, giu clientMutationId, lo duoc ap`() = runTest {
        var upgraded = false
        api.syncHandler = readOnlyUntilUpgrade { upgraded }
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val e = readOnlyEngine(outbox)
        e.flush()
        // Lớp vẫn chỉ đọc: gửi lại bị từ chối, lô lại failed (không lặp).
        e.resumeReadOnly()
        assertEquals(ApiError.READONLY_PLAN_LIMIT, outbox.all().single().errorCode)
        upgraded = true
        assertEquals(FlushResult.Done, e.resumeReadOnly().result)
        assertTrue(outbox.all().isEmpty())
        assertEquals(listOf("k1", "new-1", "new-2"), api.syncCalls.map { it.first })
        val last = api.syncCalls.last().second
        assertEquals("m-k1", last.mutations.single().clientMutationId)
        assertEquals("2026-11-09T17:40:00.000+07:00", last.mutations.single().clientUpdatedAt)
        assertEquals("2026-11-10T10:00:00.000+07:00", last.deviceTime)
    }

    @Test
    fun `lo gui lai sau chi doc nhan 422 thi luu ma loi moi`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT)))
        val e = readOnlyEngine(outbox)
        api.syncHandler = { _, _ -> throw ApiError.Http(ApiError.VALIDATION_FAILED, 422) }

        val report = e.resumeReadOnly()
        assertEquals(BatchOutcome.Failed(ApiError.VALIDATION_FAILED), report.outcomes["new-1"])
        assertEquals(ApiError.VALIDATION_FAILED, outbox.all().single().errorCode)
        e.resumeReadOnly()
        assertEquals(listOf("new-1"), api.syncCalls.map { it.first })
    }

    @Test
    fun `lo gui lai sau chi doc het luot thu thi luu MAX_ATTEMPTS`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT)))
        val e = readOnlyEngine(outbox)
        api.syncHandler = { _, _ -> throw ApiError.Http(ApiError.SERVICE_UNAVAILABLE, 503) }

        e.resumeReadOnly()
        repeat(MAX_ATTEMPTS - 2) { e.flush() }
        val report = e.flush()
        assertEquals(BatchOutcome.Failed("MAX_ATTEMPTS"), report.outcomes["new-1"])
        assertEquals("MAX_ATTEMPTS", outbox.all().single().errorCode)
        e.resumeReadOnly()
        assertEquals(List(MAX_ATTEMPTS) { "new-1" }, api.syncCalls.map { it.first })
    }

    @Test
    fun `resumeReadOnly khong co lo chi doc thi khong goi mang, khong dung lo loi khac`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = "FORBIDDEN")))
        readOnlyEngine(outbox).resumeReadOnly()
        assertTrue(api.syncCalls.isEmpty())
        assertEquals(listOf("k1" to OutboxState.Failed), outbox.all().map { it.idempotencyKey to it.state })
    }

    @Test
    fun `retryFailed cua engine doi khoa lo chi doc, giu khoa lo loi khac`() = runTest {
        val outbox = InMemoryOutbox(listOf(
            batch("k1", state = OutboxState.Failed, errorCode = ApiError.READONLY_PLAN_LIMIT),
            batch("k2", "sess-2", state = OutboxState.Failed, errorCode = "FORBIDDEN"),
        ))
        val e = readOnlyEngine(outbox)
        assertEquals(listOf("new-1"), e.retryFailed("sess-1").map { it.idempotencyKey })
        assertEquals(ApiError.READONLY_PLAN_LIMIT, e.retryFailed("sess-1").single().errorCode)
        assertEquals("new-1", outbox.all().first { it.sessionId == "sess-1" }.idempotencyKey)
        assertEquals(listOf("k2"), e.retryFailed("sess-2").map { it.idempotencyKey })
    }

    @Test
    fun `retryFailed khong dua lo CORRUPT ve pending`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = "CORRUPT"), batch("k2", state = OutboxState.Failed, errorCode = "FORBIDDEN")))
        outbox.retryFailed("sess-1")
        assertEquals(listOf(OutboxState.Failed, OutboxState.Pending), outbox.all().map { it.state })
    }

    @Test
    fun `chu doi hoac mat truoc khi gui thi khong gui`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        owner = null
        assertEquals(FlushResult.Done, engine(outbox).flush().result)
        assertTrue(api.syncCalls.isEmpty())
        assertEquals(1, outbox.all().size)
    }

    @Test
    fun `lo bi bo khoi outbox truoc luc gui thi bo qua`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1"), batch("k2", "sess-2")))
        val gate = CompletableDeferred<Unit>()
        api.syncHandler = { key, req -> if (key == "k1") { outbox.remove("k2"); gate.complete(Unit) }; FakeAttendanceApi.okResult(req) }
        engine(outbox).flush()
        assertEquals(listOf("k1"), api.syncCalls.map { it.first })
    }

    @Test
    fun `loi doc outbox thi Retry, khong sap`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        outbox.failOnAll = true
        assertEquals(FlushResult.Retry, engine(outbox).flush().result)
    }

    @Test
    fun `loi DB sau 200 khong tinh lan thu va giu lo pending`() = runTest {
        val outbox = object : OutboxStore by InMemoryOutbox(listOf(batch("k1"))) {
            override suspend fun remove(idempotencyKey: String) = error("đĩa đầy")
        }
        assertEquals(FlushResult.Retry, engine(outbox).flush().result)
        val left = outbox.all().single()
        assertEquals(0, left.attempts)
        assertEquals(OutboxState.Pending, left.state)
    }

    @Test
    fun `dong outbox giai ma hong la failed CORRUPT thi bi bo qua khong chan buoi khac`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1", state = OutboxState.Failed, errorCode = "CORRUPT"), batch("k2", "sess-2")))
        assertEquals(FlushResult.Done, engine(outbox).flush().result)
        assertEquals(listOf("k2"), api.syncCalls.map { it.first })
        assertEquals("CORRUPT", outbox.all().single().errorCode)
    }

    @Test
    fun `exclusive doi lan gui dang chay xong`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val gate = CompletableDeferred<Unit>()
        api.syncHandler = { _, req -> gate.await(); FakeAttendanceApi.okResult(req) }
        val e = engine(outbox)
        val flush = async { e.flush() }
        advanceUntilIdle()
        var wiped = false
        val wipe = async { e.exclusive { wiped = true } }
        advanceUntilIdle()
        assertTrue(!wiped)
        gate.complete(Unit)
        flush.await()
        wipe.await()
        assertTrue(wiped)
    }
    @Test
    fun `cancelPending bo lo chua tung gui cua chu hien tai va tra lo do`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1"), batch("k2")))
        val e = engine(outbox)
        assertTrue(e.neverAttempted("k2"))
        assertEquals("k2", (e.cancelPending("k2") as CancelResult.Cancelled).batch.idempotencyKey)
        assertEquals(listOf("k1"), outbox.all().map { it.idempotencyKey })
    }

    @Test
    fun `cancelPending khong dung lo loi, lo khong con, lo cua chu khac va khi khong co chu`() = runTest {
        val other = OutboxOwner("u2", "t1")
        val outbox = InMemoryOutbox(listOf(batch("f", state = OutboxState.Failed, errorCode = "X"), batch("o", owner = other)))
        val e = engine(outbox)
        assertEquals(CancelResult.AlreadySent, e.cancelPending("f"))
        assertEquals(CancelResult.AlreadySent, e.cancelPending("gone"))
        assertEquals(CancelResult.OwnerMismatch, e.cancelPending("o"))
        owner = null
        outbox.enqueue(batch("k1"))
        assertEquals(CancelResult.OwnerMismatch, e.cancelPending("k1"))
        assertEquals(3, outbox.all().size)
    }

    @Test
    fun `cancelPending luc lo dang gui thi cho gui xong va khong hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        val gate = CompletableDeferred<Unit>()
        api.syncHandler = { _, req -> gate.await(); FakeAttendanceApi.okResult(req) }
        val e = engine(outbox)
        val flush = async { e.flush() }
        advanceUntilIdle()
        val cancel = async { e.cancelPending("k1") }
        advanceUntilIdle()
        assertTrue(!cancel.isCompleted)
        gate.complete(Unit)
        flush.await()
        assertEquals(CancelResult.AlreadySent, cancel.await())
        assertEquals(1, api.syncCalls.size)
    }

    @Test
    fun `khong ket noi duoc thi lo coi nhu chua gui, hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        api.syncHandler = { _, _ -> throw java.net.ConnectException("refused") }
        val e = engine(outbox)
        e.flush()
        assertTrue(e.neverAttempted("k1"))
        assertTrue(e.cancelPending("k1") is CancelResult.Cancelled)
        assertTrue(outbox.all().isEmpty())
    }

    @Test
    fun `het gio khi gui thi lo van cho nhung khong hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        api.syncHandler = { _, _ -> throw ApiError.Timeout }
        val e = engine(outbox)
        e.flush()
        assertEquals(OutboxState.Pending, outbox.all().single().state)
        assertTrue(!e.neverAttempted("k1"))
        assertEquals(CancelResult.AlreadySent, e.cancelPending("k1"))
        assertEquals(1, outbox.all().size)
    }

    @Test
    fun `server nhan roi loi CSDL thi lo van cho nhung khong hoan tac duoc`() = runTest {
        val failing = object : OutboxStore by InMemoryOutbox(listOf(batch("k1"))) {
            override suspend fun remove(idempotencyKey: String) = error("CSDL hỏng")
        }
        api.syncHandler = { _, req -> FakeAttendanceApi.okResult(req) }
        val e = engine(failing)
        e.flush()
        assertEquals(1, failing.all().size)
        assertEquals(CancelResult.AlreadySent, e.cancelPending("k1"))
    }

    @Test
    fun `chi ghi outbox ngoai tuyen thi hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox()
        val e = engine(outbox)
        e.enqueue(batch("k1"))
        assertTrue(e.neverAttempted("k1"))
        assertTrue(e.cancelPending("k1") is CancelResult.Cancelled)
    }
    @Test
    fun `khong phan giai duoc ten may chu thi hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        api.syncHandler = { _, _ -> throw java.net.UnknownHostException("api") }
        val e = engine(outbox)
        e.flush()
        assertTrue(e.cancelPending("k1") is CancelResult.Cancelled)
    }

    @Test
    fun `dut ket noi giua chung thi lo van cho nhung khong hoan tac duoc`() = runTest {
        val outbox = InMemoryOutbox(listOf(batch("k1")))
        api.syncHandler = { _, _ -> throw java.net.SocketException("Connection reset") }
        val e = engine(outbox)
        e.flush()
        assertEquals(OutboxState.Pending, outbox.all().single().state)
        assertEquals(CancelResult.AlreadySent, e.cancelPending("k1"))
    }

    @Test
    fun `nhan dien loi chua roi may qua chuoi nguyen nhan`() {
        assertTrue(neverLeftDevice(java.io.IOException("wrap", java.net.NoRouteToHostException())))
        assertTrue(!neverLeftDevice(java.io.EOFException()))
        assertTrue(!neverLeftDevice(java.net.SocketTimeoutException()))
        assertTrue(!neverLeftDevice(javax.net.ssl.SSLException("after handshake")))
    }
}
