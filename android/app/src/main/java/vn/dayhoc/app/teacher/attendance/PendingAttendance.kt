package vn.dayhoc.app.teacher.attendance

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.network.ApiError

/** Buổi còn điểm danh của một em lưu trên máy, chưa lên server. [date], [className] `null` = máy không còn bản chụp của buổi. */
data class WaitingSession(
    val sessionId: String,
    val className: String? = null,
    val date: LocalDate? = null,
    /** Lớp chỉ đọc vì vượt gói: gửi lại vẫn bị từ chối, chỉ bỏ được. */
    val planLimited: Boolean = false,
) {
    /** Không rõ ngày thì coi như chặn: cho nghỉ rồi thì điểm danh này không ghi được nữa. */
    fun blocks(effectiveOn: LocalDate) = date == null || !date.isBefore(effectiveOn)
}

/** Điểm danh chưa gửi trên máy này, cho màn đổi trạng thái học của em (C9). */
interface PendingAttendance {
    suspend fun of(studentId: String): List<WaitingSession>

    /** Gửi hết phần còn chờ; gọi lại [of] để biết còn gì. */
    suspend fun send()

    /** Bỏ điểm danh bị từ chối vì vượt gói của các buổi này. */
    suspend fun discard(sessionIds: Set<String>)
}

class OutboxPendingAttendance(
    private val outbox: OutboxStore,
    private val roster: RosterCache,
    private val engine: AttendanceSyncEngine,
    private val owner: () -> OutboxOwner?,
) : PendingAttendance {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun mine() = owner()?.let { me -> outbox.all().filter { it.owner == me } }.orEmpty()

    override suspend fun of(studentId: String): List<WaitingSession> {
        val me = owner() ?: return emptyList()
        return mine().filter { b -> b.mutations.any { it.studentId == studentId } }.groupBy { it.sessionId }.map { (id, batches) ->
            val saved = try {
                roster.get(id, me)?.let { json.decodeFromString(SessionAttendanceDto.serializer(), it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            WaitingSession(id, saved?.className, saved?.sessionDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }, batches.any(::planLimited))
        }.sortedBy { it.date }
    }

    override suspend fun send() {
        // Giáo viên chủ động gửi nên lô đã lỗi cũng thử lại; lô vượt gói thì để giáo viên quyết.
        mine().filter { it.state == OutboxState.Failed && !planLimited(it) }.map { it.sessionId }.distinct().forEach { engine.retryFailed(it) }
        engine.flush()
    }

    override suspend fun discard(sessionIds: Set<String>) = engine.exclusive {
        mine().filter { it.sessionId in sessionIds && planLimited(it) }.forEach { outbox.remove(it.idempotencyKey) }
    }

    private fun planLimited(b: OutboxBatch) = b.state == OutboxState.Failed && b.errorCode == ApiError.READONLY_PLAN_LIMIT
}
