package vn.dayhoc.app.teacher.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.core.format.toInstant
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.OutboxBatch
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.OutboxState
import vn.dayhoc.app.teacher.attendance.isResendable
import vn.dayhoc.app.teacher.fees.OverdueDebtDto
import vn.dayhoc.app.teacher.onboarding.OnboardingStep
import vn.dayhoc.app.teacher.schedule.OfflineSchedule

/**
 * Buổi có lô điểm danh trong outbox: [pending] = mọi lô (chờ và lỗi), [failed] = buổi có lô ngừng tự gửi,
 * [stalled] = phần của [failed] mà mọi lô lỗi đều gửi lại được ([isResendable]), [awaitingUpgrade] = buổi mà mọi lô lỗi đều do lớp chỉ đọc vì vượt gói (không nằm trong [failed]).
 */
data class OutboxSessions(
    val pending: Set<String> = emptySet(),
    val failed: Set<String> = emptySet(),
    val awaitingUpgrade: Set<String> = emptySet(),
    val stalled: Set<String> = emptySet(),
) {
    /** Buổi server từ chối (lô lỗi chặn các lô sau của cùng buổi). */
    val refused: Set<String> get() = failed - stalled + awaitingUpgrade

    /** Buổi còn gửi được. */
    val waiting: Set<String> get() = pending - refused
}

/** Phân loại lô của [owner] theo buổi cho chip ở T03/T05. */
fun outboxSessionsOf(batches: List<OutboxBatch>, owner: OutboxOwner?): OutboxSessions = outboxSessionsOf(batches.filter { it.owner == owner })

/** Phân loại [mine] theo buổi, không xét chủ (xóa tài khoản, đăng xuất: lô của một người ở mọi tenant). */
fun outboxSessionsOf(mine: List<OutboxBatch>): OutboxSessions {
    val failedBy = mine.filter { it.state == OutboxState.Failed }.groupBy({ it.sessionId }, { it.errorCode })
    val upgrade = failedBy.filterValues { codes -> codes.all { it == ApiError.READONLY_PLAN_LIMIT } }.keys
    return OutboxSessions(mine.map { it.sessionId }.toSet(), failedBy.keys - upgrade, upgrade, failedBy.filterValues { it.all(::isResendable) }.keys)
}

/** Buổi gần nhất sau hôm nay, dùng cho mô tả Empty. */
data class NextSession(val className: String, val day: LocalDate, val time: String)

data class TodayData(
    val date: LocalDate,
    val sessions: List<TodaySession>,
    val next: NextSession?,
    val setupSteps: List<OnboardingStep>,
    /** `null` khi không lấy được công nợ: ẩn cả section "Cần xử lý". */
    val overdue: OverdueDebtDto?,
    val unread: Int,
    /** Lúc tải dữ liệu này từ server. */
    val updatedAt: Instant,
)

data class TodayUiState(
    val data: TodayData? = null,
    /** Lần tải đầu, chưa có dữ liệu: hiện skeleton. */
    val loading: Boolean = true,
    /** Tải lại khi đã có dữ liệu (kéo xuống, quay lại màn). */
    val refreshing: Boolean = false,
    /** Làm mới lỗi không do mạng khi đã có dữ liệu (5xx, sai định dạng): màn báo một lần rồi gọi [TodayViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
    /** Lần tải đầu lỗi: hiện trạng thái lỗi + Thử lại. */
    val failed: Boolean = false,
    /** Mất mạng, đang hiện dữ liệu cũ hoặc đã lưu: banner ngoại tuyến. */
    val offline: Boolean = false,
    /** Như [offline] nhưng có mạng mà server lỗi hoặc trả lời chậm. */
    val stale: Boolean = false,
    /** Cùng [failed]: mất mạng mà máy chưa lưu gì. */
    val nothingSaved: Boolean = false,
    /** Mã buổi có lô điểm danh trong outbox, chờ hoặc lỗi (đọc từ outbox, không đợi mạng). */
    val pending: Set<String> = emptySet(),
    /** Trong [pending]: buổi có lô bị server từ chối vĩnh viễn. */
    val syncFailed: Set<String> = emptySet(),
    /** Trong [pending]: buổi chỉ có lô giữ lại vì lớp chỉ đọc, chờ nâng cấp. */
    val awaitingUpgrade: Set<String> = emptySet(),
) {
    val syncing get() = loading || refreshing

    /** Đang hiện dữ liệu cũ: không có số nợ, không dời, hủy, tạo buổi (D4). */
    val usingSaved get() = offline || stale
}

/**
 * [T03] Hôm nay của giáo viên. Sessions và classes là bắt buộc; onboarding, receivables, notifications
 * và attendance lỗi thì phần đó ẩn hoặc rơi về chip không số. Không tải được thì hiện bản lưu của [offline].
 */
class TodayViewModel(
    private val api: TodayApi,
    private val clock: Clock = Clock.systemDefaultZone(),
    outboxSessions: Flow<OutboxSessions> = flowOf(OutboxSessions()),
    private val offline: OfflineSchedule? = null,
    /** Mỗi lần phát: dữ liệu trên server vừa đổi (đồng bộ xong điểm danh, vai trò vừa làm mới), tải lại và bỏ lượt đang bay. */
    reloadOn: Flow<Unit> = emptyFlow(),
    /** Vai trò đang mở: chuông đếm tin của đúng vai trò này. */
    private val membershipId: String? = null,
    /** Lỗi khi lấy số chưa đọc ([vn.dayhoc.app.core.session.MembershipStore.onRoleError]). */
    private val onNotificationsError: (ApiError) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var saveJob: Job? = null

    init {
        viewModelScope.launch { outboxSessions.collect { o -> _state.update { it.copy(pending = o.pending, syncFailed = o.failed, awaitingUpgrade = o.awaitingUpgrade) } } }
        viewModelScope.launch { reloadOn.collect { reload() } }
    }

    /** Lần đầu và mọi lần quay lại màn: tải mới; đang tải thì bỏ qua. */
    fun refresh() {
        if (job?.isActive != true) reload()
    }

    /** Mạng hoặc dữ liệu trên server vừa đổi: bỏ lượt đang bay. */
    fun reload() {
        job?.cancel()
        val first = _state.value.data == null
        _state.update { it.copy(loading = first, refreshing = !first, failed = false, nothingSaved = false, refreshError = false) }
        job = viewModelScope.launch {
            val slow = offline?.let {
                launch {
                    delay(it.waitMs)
                    val data = savedData() ?: return@launch
                    _state.update { s -> s.copy(data = data, loading = false, refreshing = true, stale = !s.offline) }
                }
            }
            try {
                val data = fetch()
                slow?.cancel()
                _state.update { TodayUiState(data = data, loading = false, pending = it.pending, syncFailed = it.syncFailed, awaitingUpgrade = it.awaitingUpgrade) }
                saveJob?.cancel()
                saveJob = viewModelScope.launch { offline?.refresh(clock) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                slow?.cancel()
                // Mọi lỗi khác (kể cả sai định dạng) cũng rơi về failed/offline, không làm sập app.
                val network = e == ApiError.Network
                val useSaved = e is ApiError && e.allowsCache
                val data = if (useSaved) savedData() else _state.value.data
                _state.update { s ->
                    when {
                        data == null -> TodayUiState(
                            loading = false, failed = true, nothingSaved = network,
                            pending = s.pending, syncFailed = s.syncFailed, awaitingUpgrade = s.awaitingUpgrade,
                        )
                        useSaved -> s.copy(data = data, loading = false, refreshing = false, offline = network, stale = !network)
                        else -> s.copy(refreshing = false, refreshError = true)
                    }
                }
            }
        }
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }

    /** Dữ liệu hôm nay đang có, không thì bản lưu trên máy; bỏ số nợ và việc thiết lập vì cần mạng. `null` = không có gì cho hôm nay. */
    private suspend fun savedData(): TodayData? {
        val today = LocalDate.now(clock)
        _state.value.data?.takeIf { it.date == today }?.let { data ->
            return data.copy(sessions = offline?.withRosters(data.sessions) ?: data.sessions, setupSteps = emptyList(), overdue = null)
        }
        val saved = offline?.load(clock.instant())?.takeIf { today >= it.from && today <= it.to } ?: return null
        val (now, later) = saved.sessions.filter { dayOf(it) >= today }.partition { dayOf(it) == today }
        val next = later.filter { it.status == "planned" }.minByOrNull { it.start }
        return TodayData(
            date = today,
            sessions = sortSessions(offline.withRosters(now)),
            next = next?.let { NextSession(it.className, dayOf(it), formatTime(it.start, clock.zone)) },
            setupSteps = emptyList(),
            overdue = null,
            unread = 0,
            updatedAt = saved.at,
        )
    }

    private fun dayOf(s: TodaySession) = s.start.atZone(clock.zone).toLocalDate()

    private suspend fun fetch(): TodayData = coroutineScope {
        val today = LocalDate.now(clock)
        val day = today.toString()
        val sessions = async { apiCall { api.sessions(day, day) }.items }
        val classes = async { apiCall { api.classes() }.items.associateBy { it.id } }
        val onboarding = async { soft { api.onboarding() } }
        val receivables = async { soft { api.receivables() } }
        val notifications = async {
            soft {
                try {
                    apiCall { api.notifications(membershipId) }
                } catch (e: ApiError) {
                    onNotificationsError(e)
                    throw e
                }
            }
        }

        val now = clock.instant()
        val dtos = sessions.await()
        val byClass = classes.await()
        // Buổi đã điểm danh: lấy số có mặt / sĩ số; lỗi thì chip không số.
        val attendance = dtos.filter { it.status == "taught" }
            .map { s -> s.id to async { soft { api.attendance(s.id) } } }
            .associate { (id, d) -> id to d }
        val list = dtos.mapNotNull { it.toSession(byClass[it.classId], now, attendance[it.id]?.await()) }
        val next = if (list.isEmpty()) nextSession(today) else null
        TodayData(
            date = today,
            sessions = sortSessions(list),
            next = next,
            setupSteps = onboarding.await()?.let(::skippedSetupSteps).orEmpty(),
            overdue = receivables.await()?.summary?.overdue,
            unread = notifications.await()?.unreadCount ?: _state.value.data?.unread ?: 0,
            updatedAt = now,
        )
    }

    private suspend fun nextSession(today: LocalDate): NextSession? {
        val page = soft { api.sessions(today.plusDays(1).toString(), today.plusDays(14).toString()) } ?: return null
        val s = earliestPlanned(page.items) ?: return null
        val start = toInstant(s.startsAt)
        return NextSession(s.className, start.atZone(clock.zone).toLocalDate(), formatTime(start, clock.zone))
    }

    /** Lỗi API của phần không bắt buộc: bỏ qua, trả `null`. */
    private suspend fun <T> soft(block: suspend () -> T): T? = try {
        apiCall(block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
