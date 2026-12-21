package vn.dayhoc.app.teacher.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.today.OutboxSessions
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.classify
import vn.dayhoc.app.teacher.today.toInstantOrNull

/** Kết quả đổi lịch, màn báo một lần rồi gọi [ScheduleViewModel.noticeShown]. */
sealed interface ScheduleNotice {
    data object Rescheduled : ScheduleNotice
    data object MadeUp : ScheduleNotice
    data object Cancelled : ScheduleNotice
    data class Failed(val error: ApiError) : ScheduleNotice
}

data class ScheduleUiState(
    val selected: LocalDate,
    val week: LocalDate = weekStart(selected),
    /** Buổi của [week], xếp theo giờ bắt đầu; `null` khi chưa tải xong tuần này. */
    val sessions: List<TodaySession>? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    /** Tải lại lỗi mạng khi đang có dữ liệu: giữ dữ liệu cũ, hiện banner ngoại tuyến. */
    val offline: Boolean = false,
    /** Đang gửi dời / hủy / tạo buổi bù. */
    val busy: Boolean = false,
    val notice: ScheduleNotice? = null,
    val pending: Set<String> = emptySet(),
    val syncFailed: Set<String> = emptySet(),
    val awaitingUpgrade: Set<String> = emptySet(),
)

/** [T05] Lịch của giáo viên: một tuần mỗi lần tải; dời, hủy, tạo buổi bù (US-2.2). */
class ScheduleViewModel(
    private val api: ScheduleApi,
    private val clock: Clock = Clock.systemDefaultZone(),
    outboxSessions: Flow<OutboxSessions> = flowOf(OutboxSessions()),
) : ViewModel() {
    // shortcut: dùng múi giờ máy thay cho múi giờ tenant, đổi khi membership có timezone
    private val _state = MutableStateFlow(ScheduleUiState(selected = LocalDate.now(clock)))
    val state: StateFlow<ScheduleUiState> = _state.asStateFlow()
    private val keys = IdempotencyKeys()
    private var job: Job? = null

    init {
        viewModelScope.launch { outboxSessions.collect { o -> _state.update { it.copy(pending = o.pending, syncFailed = o.failed, awaitingUpgrade = o.awaitingUpgrade) } } }
    }

    /** Chạm ô ngày; sang tuần khác thì tải tuần đó. */
    fun select(date: LocalDate) {
        val week = weekStart(date)
        val changed = week != _state.value.week
        _state.update { if (changed) it.copy(selected = date, week = week, sessions = null, failed = false, offline = false) else it.copy(selected = date) }
        if (changed) load(force = true)
    }

    fun shiftWeek(weeks: Long) = select(_state.value.selected.plusWeeks(weeks))

    fun refresh() = load(force = false)

    private fun load(force: Boolean) {
        if (job?.isActive == true) {
            if (!force) return
            job?.cancel()
        }
        val week = _state.value.week
        _state.update { it.copy(loading = true, failed = false) }
        job = viewModelScope.launch {
            try {
                val list = fetch(week)
                _state.update { if (it.week == week) it.copy(sessions = list, loading = false, offline = false) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val network = e == ApiError.Network || e == ApiError.Timeout
                _state.update { s ->
                    when {
                        s.week != week -> s
                        s.sessions == null -> s.copy(loading = false, failed = true)
                        else -> s.copy(loading = false, offline = network)
                    }
                }
            }
        }
    }

    private suspend fun fetch(week: LocalDate): List<TodaySession> = coroutineScope {
        val sessions = async { apiCall { api.sessions(week.toString(), week.plusDays(6).toString()) }.items }
        // Sĩ số, địa điểm chỉ để hiển thị: lỗi thì bỏ.
        val classes = async { soft { api.classes() }?.items.orEmpty().associateBy { it.id } }
        val now = clock.instant()
        val byClass = classes.await()
        sessions.await().mapNotNull { dto ->
            val start = toInstantOrNull(dto.startsAt) ?: return@mapNotNull null
            val end = toInstantOrNull(dto.endsAt) ?: return@mapNotNull null
            val cls = byClass[dto.classId]
            TodaySession(
                id = dto.id,
                classId = dto.classId,
                className = dto.className,
                start = start,
                end = end,
                kind = classify(dto.status, start, end, now),
                enrolled = cls?.enrolledCount,
                location = cls?.location?.takeIf { it.isNotBlank() },
                attended = null,
                total = null,
                status = dto.status,
                isMakeup = dto.isMakeup,
            )
        }.sortedBy { it.start }
    }

    /** Dời buổi (hoặc tạo buổi bù cho buổi đã hủy khi [makeup]) sang [startsAt]; xong thì [onDone] và tải lại tuần. */
    fun reschedule(s: TodaySession, startsAt: String, makeup: Boolean, onDone: () -> Unit) =
        change(if (makeup) ScheduleNotice.MadeUp else ScheduleNotice.Rescheduled, onDone) {
            val body = StartsAtRequest(startsAt)
            if (makeup) keys.run("makeup:${s.id}", body) { apiCall { api.makeup(s.id, it, body) } }
            else keys.run("reschedule:${s.id}", body) { apiCall { api.reschedule(s.id, it, body) } }
        }

    fun cancel(s: TodaySession, onDone: () -> Unit) =
        change(ScheduleNotice.Cancelled, onDone) { keys.run("cancel:${s.id}", Unit) { apiCall { api.cancel(s.id, it) } } }

    private fun change(ok: ScheduleNotice, onDone: () -> Unit, call: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                call()
                _state.update { it.copy(busy = false, notice = ok) }
                onDone()
                load(force = true)
            } catch (e: ApiError) {
                _state.update { it.copy(busy = false, notice = ScheduleNotice.Failed(e)) }
            }
        }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    private suspend fun <T> soft(block: suspend () -> T): T? = try {
        apiCall(block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
