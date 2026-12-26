package vn.dayhoc.app.teacher.schedule

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.AttStatus
import vn.dayhoc.app.teacher.attendance.AttendanceApi
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.RosterCache
import vn.dayhoc.app.teacher.attendance.SessionAttendanceDto
import vn.dayhoc.app.teacher.today.ClassInfoDto
import vn.dayhoc.app.teacher.today.SessionDto
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.toSession

/** Nội dung bản lưu: chỉ buổi và lớp, không có số tiền. [from], [to]: ngày theo múi giờ tenant, gồm cả hai đầu. */
@Serializable
data class ScheduleSnapshot(val from: String, val to: String, val sessions: List<SessionDto>, val classes: List<ClassInfoDto>)

/** Lịch lưu trên máy của lần tải gần nhất, lúc [at]. */
data class SavedSchedule(val from: LocalDate, val to: LocalDate, val at: Instant, val sessions: List<TodaySession>)

/**
 * Lịch 7 ngày trước đến 7 ngày sau và danh sách học sinh các buổi hôm nay, ngày mai, lưu để mở khi mất mạng (D2, D3).
 * Gắn với người dùng và tenant đang mở; lỗi đọc, ghi, tải đều bỏ qua, bản cũ giữ nguyên.
 */
class OfflineSchedule(
    private val api: ScheduleApi,
    private val attendance: AttendanceApi,
    private val cache: JsonCache,
    private val roster: RosterCache,
    private val owner: suspend () -> OutboxOwner?,
    /** Vừa vào app bằng vai trò đã lưu: mạng đã được chờ rồi, không chờ đủ lần nữa. */
    private val alreadyWaited: () -> Boolean,
) {
    private val rosterAt = ConcurrentHashMap<String, Instant>()

    /** Chờ mạng chừng này rồi hiện bản lưu. */
    val waitMs: Long get() = if (alreadyWaited()) 500 else ApiError.CACHE_WAIT_MS

    /** Tải trước, gọi khi đang có mạng. */
    suspend fun refresh(clock: Clock) {
        quietly {
            val me = owner() ?: return
            val today = LocalDate.now(clock)
            val from = today.minusDays(DAYS).toString()
            val to = today.plusDays(DAYS).toString()
            val sessions = apiCall { api.sessions(from, to) }.items
            val classes = apiCall { api.classes() }.items
            cache.cache(CACHE_KIND, me.userId, me.tenantId, JSON.encodeToString(ScheduleSnapshot.serializer(), ScheduleSnapshot(from, to, sessions, classes)))
            val soon = sessions.filter { s ->
                val day = toInstantOrNull(s.startsAt)?.atZone(clock.zone)?.toLocalDate()
                s.status != "cancelled" && (day == today || day == today.plusDays(1))
            }
            for (s in soon) {
                val recent = rosterAt[s.id]?.plusSeconds(ROSTER_FRESH_SEC)?.isAfter(clock.instant()) == true
                // Khác trạng thái: danh sách tải trước lúc điểm danh được đồng bộ.
                if (recent && savedRoster(s.id, me)?.sessionStatus == s.status) continue
                val dto = try {
                    apiCall { attendance.get(s.id) }
                } catch (e: ApiError) {
                    if (e.allowsCache) return
                    continue
                }
                if (owner() != me) return
                roster.put(s.id, me, JSON.encodeToString(SessionAttendanceDto.serializer(), dto))
                rosterAt[s.id] = clock.instant()
            }
        }
    }

    suspend fun load(now: Instant): SavedSchedule? = quietly {
        val me = owner() ?: return null
        val entry = cache.cached(CACHE_KIND, me.userId, me.tenantId) ?: return null
        val saved = JSON.decodeFromString(ScheduleSnapshot.serializer(), entry.json)
        val classes = saved.classes.associateBy { it.id }
        SavedSchedule(
            LocalDate.parse(saved.from), LocalDate.parse(saved.to), Instant.ofEpochMilli(entry.cachedAt),
            saved.sessions.mapNotNull { it.toSession(classes[it.classId], now) },
        )
    }

    /** Buổi chưa có danh sách học sinh trên máy thì cần mạng; buổi đã điểm danh thì đếm số có mặt từ danh sách đó. */
    suspend fun withRosters(sessions: List<TodaySession>): List<TodaySession> {
        val me = owner()
        return sessions.map { s ->
            if (s.status == "cancelled") return@map s
            val list = me?.let { savedRoster(s.id, it) }
            when {
                list == null -> s.copy(needsNetwork = true)
                s.status == "taught" && s.attended == null && list.items.any { it.status != null } -> s.copy(
                    needsNetwork = false,
                    attended = list.items.count { it.status == AttStatus.Present.wire || it.status == AttStatus.Late.wire },
                    total = list.items.size,
                )
                else -> s.copy(needsNetwork = false)
            }
        }
    }

    private suspend fun savedRoster(sessionId: String, me: OutboxOwner): SessionAttendanceDto? =
        quietly { roster.get(sessionId, me)?.let { JSON.decodeFromString(SessionAttendanceDto.serializer(), it) } }

    private inline fun <T> quietly(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val CACHE_KIND = "schedule"
        const val DAYS = 7L

        /** Danh sách vừa tải thì không tải lại mỗi lần Hôm nay làm mới. */
        const val ROSTER_FRESH_SEC = 600L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
