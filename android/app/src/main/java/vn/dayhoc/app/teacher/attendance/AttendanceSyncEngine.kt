package vn.dayhoc.app.teacher.attendance

import java.io.IOException
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.neverLeftDevice

sealed interface SyncEvent {
    /** Lô đã gửi xong (applied/duplicate/stale): T03 tải lại. [rejected] = số học sinh server không ghi được (từng phần tử). */
    data class Synced(val sessionId: String, val rejected: Int = 0) : SyncEvent

    /** Lô bị xóa vì lỗi không còn ý nghĩa (buổi đã hủy, quá hạn sửa, không thấy buổi); [code] theo `error_codes.json`. */
    data class Dropped(val sessionId: String, val code: String) : SyncEvent
}

/** Chủ hiện tại không phải chủ của lô định ghi: T04 báo lỗi chủ dữ liệu. */
class OwnerMismatchException : IllegalStateException("Chủ dữ liệu đã đổi")

enum class FlushResult {
    /** Không còn lô chờ gửi (lô lỗi vĩnh viễn không tính). */
    Done,

    /** Còn lô chưa gửi được (mất mạng, 5xx, lỗi bất ngờ): hẹn thử lại. */
    Retry,
}

/** Kết quả của một lô trong lần flush, để T04 biết lô vừa lưu đi tới đâu. */
sealed interface BatchOutcome {
    data class Synced(val result: SyncResultDto, val followUp: AttendanceFollowUp? = null) : BatchOutcome

    /** Còn trong outbox: [network] = mất mạng/hết giờ; ngược lại là lỗi server (5xx…). */
    data class Kept(val network: Boolean) : BatchOutcome

    /** Server từ chối vĩnh viễn, lô giữ lại với trạng thái `failed`. */
    data class Failed(val code: String) : BatchOutcome

    /** Lô bị xóa (buổi đã hủy, quá hạn sửa, không thấy buổi); [result] có khi server trả 200 kèm phần tử `rejected`. */
    data class Deleted(val code: String, val result: SyncResultDto? = null) : BatchOutcome
}

/** Kết quả "Hoàn tác" (A08). */
sealed interface CancelResult {
    /** Lô chưa từng gửi đã được bỏ khỏi outbox. */
    data class Cancelled(val batch: OutboxBatch) : CancelResult

    /** Lô đã (có thể) tới server, đã lỗi hoặc không còn trong outbox: không hoàn tác. */
    data object AlreadySent : CancelResult

    /** Chưa có chủ hoặc lô của chủ khác: không đụng. */
    data object OwnerMismatch : CancelResult
}

/** [outcomes] theo `Idempotency-Key`. */
data class FlushReport(val result: FlushResult, val outcomes: Map<String, BatchOutcome> = emptyMap())

/**
 * Gửi outbox theo thứ tự tạo, dùng đúng `Idempotency-Key` và body đã lưu nên gửi trùng không tạo bản ghi trùng
 * (US-3.5 AC2). Một lần flush chạy tại một thời điểm; lần gọi đến lúc đang bận xếp hàng chờ rồi chạy lại (đọc lại outbox),
 * nên lô vừa vào outbox không bao giờ bị bỏ sót. Lô lỗi chặn các lô sau của cùng buổi, không chặn buổi khác.
 * Chỉ gửi lô của chủ hiện tại ([owner]).
 */
class AttendanceSyncEngine(
    private val api: AttendanceApi,
    private val outbox: OutboxStore,
    private val roster: RosterCache,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Lưu việc cần báo sau khi buổi đã ghi, trả bản đã gộp với việc chưa đọc của cùng buổi; `key` = khóa lô, mỗi khóa chỉ cộng một lần; `null` = không còn gì phải báo. */
    private val record: suspend (OutboxOwner, key: String, AttendanceFollowUp) -> AttendanceFollowUp? = { _, _, f -> f },
    private val owner: () -> OutboxOwner?,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Khóa lô đã đưa cho `api.sync` mà có thể đã tới server (hết giờ, lỗi server, 200 rồi lỗi CSDL…): không cho
     * "Hoàn tác". Chỉ trong bộ nhớ: tiến trình chết thì toast 5 giây cũng mất.
     */
    private val attempted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Lô chưa từng được gửi (hay chỉ lỗi không kết nối được): T03 mới hiện "Hoàn tác". */
    fun neverAttempted(idempotencyKey: String): Boolean = idempotencyKey !in attempted
    private val _events = MutableSharedFlow<SyncEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<SyncEvent> = _events.asSharedFlow()

    /** [own]: khóa lô mà T04 vừa lưu và đang chờ kết quả; thông báo "bỏ lô" của lô đó do T04 tự hiện. */
    suspend fun flush(own: String? = null): FlushReport = mutex.withLock { flushLocked(own) }

    /**
     * Gửi mọi lô của [userId] ở mọi tenant, kể cả khi đang ở vai trò không gắn chủ (trước khi xóa tài khoản).
     * Người dùng chủ động bấm nên lô hết lượt thử cũng gửi lại, đúng khóa và nội dung cũ.
     * [currentUser] = người đang đăng nhập: đổi người giữa chừng thì dừng, token không còn là của [userId].
     * Trả các buổi có lô bị bỏ (buổi đã hủy, quá hạn sửa, không thấy buổi).
     */
    suspend fun flushAllOf(userId: String, currentUser: () -> String?): Set<String> = mutex.withLock {
        val batches = outbox.all()
        val sessions = batches.associate { it.idempotencyKey to it.sessionId }
        if (currentUser() == userId) {
            batches.filter { it.owner.userId == userId && it.state == OutboxState.Failed && isResendable(it.errorCode) }
                .forEach { outbox.enqueue(it.copy(state = OutboxState.Pending, errorCode = null, attempts = 0)) }
        }
        flushLocked(null, { currentUser() == userId }) { it.userId == userId }
            .outcomes.filterValues { it is BatchOutcome.Deleted }.keys.mapNotNull(sessions::get).toSet()
    }

    /** Ghi outbox rồi gửi trong cùng một lần giữ khóa: không lần flush nào (hay đăng xuất) chen vào giữa. */
    suspend fun enqueueAndFlush(batch: OutboxBatch): FlushReport = mutex.withLock {
        checkOwner(batch)
        outbox.enqueue(batch)
        flushLocked(batch.idempotencyKey)
    }

    /** Chỉ ghi outbox (ngoại tuyến), vẫn trong khóa của engine. */
    suspend fun enqueue(batch: OutboxBatch) = mutex.withLock {
        checkOwner(batch)
        outbox.enqueue(batch)
    }

    /** Chủ đã đổi hoặc mất (đăng xuất, hết phiên, đổi tài khoản) từ lúc lập lô: không ghi lô của chủ khác vào outbox. */
    private fun checkOwner(batch: OutboxBatch) {
        if (owner() != batch.owner) throw OwnerMismatchException()
    }

    /** "Gửi lại": lô lỗi của buổi về chờ gửi; trả các lô đang chờ của buổi (lô T04 sẽ theo dõi là lô cuối). */
    suspend fun retryFailed(sessionId: String): List<OutboxBatch> = mutex.withLock {
        rearmReadOnly { it.sessionId == sessionId }
        outbox.retryFailed(sessionId)
        outbox.all().filter { it.sessionId == sessionId && it.state == OutboxState.Pending }
    }

    /**
     * Lớp hết chỉ đọc (đã nâng cấp): lô `READONLY_PLAN_LIMIT` của chủ hiện tại về chờ gửi rồi gửi. Không có lô nào thì
     * không gọi mạng. Lớp vẫn chỉ đọc thì server lại từ chối và lô lại `failed` (không lặp: chỉ chạy khi được gọi).
     */
    suspend fun resumeReadOnly(): FlushReport = mutex.withLock {
        val sessions = rearmReadOnly { true }
        if (sessions.isEmpty()) {
            val me = owner() ?: return@withLock FlushReport(FlushResult.Done)
            val waiting = outbox.all().any { it.owner == me && it.state == OutboxState.Pending && it.errorCode == ApiError.READONLY_PLAN_LIMIT }
            if (!waiting) return@withLock FlushReport(FlushResult.Done)
        }
        sessions.forEach { outbox.retryFailed(it) }
        flushLocked(null)
    }

    /**
     * Server lưu phản hồi 200 theo `Idempotency-Key` và phát lại y nguyên, nên lô bị từ chối `READONLY_PLAN_LIMIT` gửi lại
     * cùng khóa vẫn bị từ chối: thay bằng lô cùng nội dung, khóa mới và `deviceTime` lúc gửi lại (giữ `clientMutationId`,
     * `clientUpdatedAt`: phần server đã nhận ra `duplicate`, LWW theo giờ sửa gốc). Ghi lô mới trước rồi mới xóa lô cũ:
     * dừng giữa chừng thì gửi trùng (ra `duplicate`), không mất. Trả các buổi đã đổi.
     */
    private suspend fun rearmReadOnly(match: (OutboxBatch) -> Boolean): Set<String> {
        val me = owner() ?: return emptySet()
        val hit = outbox.all().filter { it.owner == me && it.state == OutboxState.Failed && it.errorCode == ApiError.READONLY_PLAN_LIMIT && match(it) }
        for (b in hit) {
            // Giữ dấu chỉ đọc khi đang chờ gửi lại, kể cả khi mở màn bằng bản chụp cũ.
            outbox.enqueue(b.copy(idempotencyKey = newId(), deviceTime = formatIso(clock.instant(), clock.zone), state = OutboxState.Pending, attempts = 0))
            outbox.remove(b.idempotencyKey)
        }
        return hit.mapTo(HashSet()) { it.sessionId }
    }

    /**
     * "Hoàn tác" (A08): bỏ lô [idempotencyKey] chỉ khi còn chờ, của chủ hiện tại và chưa từng gửi. Lô đang gửi thì chờ
     * lần flush đó xong rồi mới xét, nên lô đã (có thể) lên server không bao giờ bị bỏ.
     */
    suspend fun cancelPending(idempotencyKey: String): CancelResult = mutex.withLock {
        val me = owner() ?: return@withLock CancelResult.OwnerMismatch
        val b = outbox.all().firstOrNull { it.idempotencyKey == idempotencyKey }
        when {
            b == null || b.state != OutboxState.Pending || idempotencyKey in attempted -> CancelResult.AlreadySent
            b.owner != me -> CancelResult.OwnerMismatch
            else -> {
                outbox.remove(b.idempotencyKey)
                CancelResult.Cancelled(b)
            }
        }
    }

    /** Chạy [block] khi không có flush nào đang chạy và chặn flush mới trong lúc đó (đăng xuất xóa CSDL). */
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    private suspend fun flushLocked(own: String?): FlushReport {
        // Chưa có chủ (chưa gắn, hết phiên, đã đăng xuất): không đụng CSDL, không gửi gì.
        val me = owner() ?: return FlushReport(FlushResult.Done)
        return flushLocked(own, { owner() == me }) { it == me }
    }

    private suspend fun flushLocked(own: String?, stillValid: () -> Boolean, mine: (OutboxOwner) -> Boolean): FlushReport {
        val outcomes = HashMap<String, BatchOutcome>()
        try {
            val batches = outbox.all().filter { mine(it.owner) }
            val blocked = batches.filter { it.state == OutboxState.Failed }.map { it.sessionId }.toMutableSet()
            var retry = false
            for (b in batches) {
                if (b.state != OutboxState.Pending || b.sessionId in blocked) continue
                // Trước mỗi lần gửi: chủ không đổi và lô còn trong outbox (T04 có thể đã bỏ nó).
                if (!stillValid()) return FlushReport(FlushResult.Done, outcomes)
                if (outbox.all().none { it.idempotencyKey == b.idempotencyKey }) continue
                attempted += b.idempotencyKey
                var unsent = false
                try {
                    val result = apiCall {
                        try {
                            api.sync(b.idempotencyKey, b.request())
                        } catch (e: IOException) {
                            unsent = neverLeftDevice(e)
                            throw e
                        }
                    }
                    when (val v = verdictOf(result.results)) {
                        BatchVerdict.Done -> {
                            val saved = savedRoster(b)
                            // Lỗi DB sau 200 không tính lần thử và giữ lô pending: gửi lại cùng khóa sẽ ra `duplicate`.
                            // Ghi việc cần báo trước khi xóa lô: dừng giữa chừng thì gửi lại, khóa đã cộng không cộng nữa.
                            val followUp = followUpOf(b, saved, result)
                            val shown = followUp?.let { record(b.owner, b.idempotencyKey, it) }
                            releaseRoster(b, saved, result)
                            outbox.remove(b.idempotencyKey)
                            outcomes[b.idempotencyKey] = BatchOutcome.Synced(result, shown)
                            // Lô của chính T04 thì T04 tự báo; thẻ ở Hôm nay nêu tên thì không báo thêm "n học sinh không ghi được".
                            val rejected = if (b.idempotencyKey == own || followUp?.notSaved?.isNotEmpty() == true) 0 else rejectedStudentIds(result.results).size
                            _events.emit(SyncEvent.Synced(b.sessionId, rejected))
                        }
                        is BatchVerdict.Rejected -> terminal(b, v.code, result, own, outcomes, blocked)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiError) {
                    // Chỉ lỗi chắc chắn chưa rời máy mới cho "Hoàn tác" lại; đứt giữa chừng, hết giờ… vẫn coi như đã gửi.
                    if (unsent) attempted -= b.idempotencyKey
                    when (val d = decideOnError(e, b.attempts)) {
                        is ErrorDecision.Drop -> terminal(b, d.code, null, own, outcomes, blocked)
                        is ErrorDecision.Keep -> {
                            if (d.countAttempt) outbox.addAttempt(b.idempotencyKey)
                            retry = true
                            outcomes[b.idempotencyKey] = BatchOutcome.Kept(network = !d.countAttempt)
                            // Mất mạng/401/429: mọi lô sau cũng sẽ lỗi, dừng và hẹn lại; lỗi server thì chỉ chặn buổi này.
                            if (!d.countAttempt) return FlushReport(FlushResult.Retry, outcomes)
                            blocked += b.sessionId
                        }
                    }
                }
            }
            return FlushReport(if (retry) FlushResult.Retry else FlushResult.Done, outcomes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Đọc/ghi outbox hay giải mã lỗi bất ngờ: không làm sập tiến trình, hẹn thử lại.
            return FlushReport(FlushResult.Retry, outcomes)
        }
    }

    /** Tên học sinh và ngày buổi; `null` = máy không còn bản chụp. */
    private suspend fun savedRoster(b: OutboxBatch): SessionAttendanceDto? = try {
        roster.get(b.sessionId, b.owner)?.let { json.decodeFromString(SessionAttendanceDto.serializer(), it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun followUpOf(b: OutboxBatch, saved: SessionAttendanceDto?, result: SyncResultDto) =
        saved?.let { r -> followUpOf(r.sessionDate, result) { id -> r.items.firstOrNull { it.studentId == id }?.fullName } }

    /** Buổi còn lô khác thì giữ bản chụp (lô sau cần tên em, ngày buổi) và ghi vào đó phần lô [b] đã lên server. */
    private suspend fun releaseRoster(b: OutboxBatch, saved: SessionAttendanceDto?, result: SyncResultDto?) {
        if (outbox.all().none { it.sessionId == b.sessionId && it.idempotencyKey != b.idempotencyKey }) return roster.removeRoster(b.sessionId)
        val byId = result?.results?.associateBy { it.clientMutationId } ?: return
        val marks = b.mutations.mapNotNull { m ->
            when (byId[m.clientMutationId]?.result) {
                "applied", "duplicate" -> CurrentDto(m.status, m.note)
                "stale" -> byId.getValue(m.clientMutationId).current
                else -> null
            }?.let { m.studentId to it }
        }.toMap()
        if (saved != null) roster.put(b.sessionId, b.owner, json.encodeToString(SessionAttendanceDto.serializer(), saved.withMarks(marks)))
    }

    private suspend fun terminal(
        b: OutboxBatch,
        code: String,
        result: SyncResultDto?,
        own: String?,
        outcomes: MutableMap<String, BatchOutcome>,
        blocked: MutableSet<String>,
    ) {
        if (isDeletableError(code)) {
            releaseRoster(b, savedRoster(b), result)
            outbox.remove(b.idempotencyKey)
            outcomes[b.idempotencyKey] = BatchOutcome.Deleted(code, result)
            if (b.idempotencyKey != own) _events.emit(SyncEvent.Dropped(b.sessionId, code))
        } else {
            val keptCode = b.errorCode?.takeIf { it == ApiError.READONLY_PLAN_LIMIT } ?: code
            outbox.markFailed(b.idempotencyKey, keptCode)
            outcomes[b.idempotencyKey] = BatchOutcome.Failed(keptCode)
            blocked += b.sessionId
        }
    }
}
