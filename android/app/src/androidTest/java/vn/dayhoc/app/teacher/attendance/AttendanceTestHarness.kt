package vn.dayhoc.app.teacher.attendance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.ConnectivityMonitor
import vn.dayhoc.app.teacher.fees.ReceivablesDto
import vn.dayhoc.app.teacher.onboarding.OnboardingDto
import vn.dayhoc.app.teacher.schedule.CancelRequest
import vn.dayhoc.app.teacher.schedule.ScheduleApi
import vn.dayhoc.app.teacher.schedule.ScheduleContent
import vn.dayhoc.app.teacher.schedule.ScheduleViewModel
import vn.dayhoc.app.teacher.schedule.StartsAtRequest
import vn.dayhoc.app.teacher.today.AttendanceInfo
import vn.dayhoc.app.teacher.today.ClassInfoDto
import vn.dayhoc.app.teacher.today.ClassInfoPage
import vn.dayhoc.app.teacher.today.NotificationInfo
import vn.dayhoc.app.teacher.today.SessionDto
import vn.dayhoc.app.teacher.today.SessionList
import vn.dayhoc.app.teacher.today.TodayApi
import vn.dayhoc.app.teacher.today.TodayContent
import vn.dayhoc.app.teacher.today.TodayViewModel
import vn.dayhoc.app.teacher.today.outboxSessionsOf

/*
 * Khung E2E điểm danh lớp chỉ đọc: NavHost nhỏ nối Hôm nay / Lịch → Điểm danh như AppRoot, ViewModel và
 * AttendanceSyncEngine thật trên outbox trong bộ nhớ và API giả. Fake chép tối thiểu từ test đơn vị (AttendanceFakes.kt)
 * vì androidTest không thấy source set `test`.
 */

internal const val SESSION_ID = "sess-1"
internal const val CLASS_NAME = "Toán 9A"
internal val OWNER = OutboxOwner("u1", "t1")
private val ZONE: ZoneId = ZoneId.systemDefault()
private val ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME

// Buổi đang dạy (bắt đầu 30 phút trước): thẻ Hôm nay có nút "Điểm danh", còn trong hạn sửa.
/** Bắt đầu 30 phút trước, nhưng luôn trong hôm nay: chạy test lúc 0h–0h30 thì buổi không rơi về hôm qua. */
private val START = ZonedDateTime.now(ZONE).withNano(0).let { maxOf(it.minusMinutes(30), it.toLocalDate().atStartOfDay(ZONE)) }

internal fun failedBatch(code: String) = OutboxBatch(
    "k-$code", SESSION_ID, OWNER, "device-1", START.format(ISO),
    listOf(OutboxMutation("m-$code", "s1", "unexcused", null, START.format(ISO))), true, 1, 0, OutboxState.Failed, code,
)

/** GET điểm danh của server. [canEdit] = false mà còn hạn sửa: lớp chỉ đọc vì vượt gói. */
internal fun attendanceDto(
    canEdit: Boolean,
    items: List<AttendanceItemDto> = listOf(AttendanceItemDto("s1", "Nguyễn Văn An"), AttendanceItemDto("s2", "Trần Thị Bình")),
) = SessionAttendanceDto(
    SESSION_ID, "c1", CLASS_NAME, START.toLocalDate().toString(), START.format(ISO), "planned", canEdit,
    START.plusDays(7).format(ISO), items,
)

internal class InMemoryOutbox(initial: List<OutboxBatch>) : OutboxStore {
    private val state = MutableStateFlow(initial)
    var failRemove = false
    override val batches: Flow<List<OutboxBatch>> = state
    override suspend fun enqueue(batch: OutboxBatch) { state.value = state.value.filter { it.idempotencyKey != batch.idempotencyKey } + batch }
    override suspend fun all(): List<OutboxBatch> = state.value
    override suspend fun remove(idempotencyKey: String) {
        if (failRemove) error("outbox hỏng")
        state.value = state.value.filter { it.idempotencyKey != idempotencyKey }
    }
    override suspend fun addAttempt(idempotencyKey: String) = update(idempotencyKey) { it.copy(attempts = it.attempts + 1) }
    override suspend fun markFailed(idempotencyKey: String, code: String) =
        update(idempotencyKey) { it.copy(state = OutboxState.Failed, errorCode = code) }
    override suspend fun retryFailed(sessionId: String) {
        state.value = state.value.map {
            if (it.sessionId == sessionId && it.state == OutboxState.Failed && it.errorCode !in setOf("CORRUPT", ApiError.READONLY_PLAN_LIMIT)) {
                it.copy(state = OutboxState.Pending, errorCode = null, attempts = 0)
            } else it
        }
    }

    private fun update(key: String, f: (OutboxBatch) -> OutboxBatch) {
        state.value = state.value.map { if (it.idempotencyKey == key) f(it) else it }
    }
}

private class InMemoryRoster : RosterCache {
    val map = mutableMapOf<String, String>()
    override suspend fun get(sessionId: String, owner: OutboxOwner) = map[sessionId]
    override suspend fun put(sessionId: String, owner: OutboxOwner, json: String) { map[sessionId] = json }
    override suspend fun removeRoster(sessionId: String) { map.remove(sessionId) }
}

private object Device : DeviceIdProvider {
    override suspend fun get() = "device-1"
}

private class Connectivity(on: Boolean) : ConnectivityMonitor {
    override val online: StateFlow<Boolean> = MutableStateFlow(on).asStateFlow()
}

/** `sync` mặc định: server từ chối mọi mục vì lớp chỉ đọc. */
internal class FakeAttendanceApi : AttendanceApi {
    @Volatile var attendance = attendanceDto(canEdit = true)
    var syncHandler: (SyncRequestDto) -> SyncResultDto = { req ->
        SyncResultDto(req.sessionId, "planned", req.mutations.map { MutationResultDto(it.clientMutationId, it.studentId, "rejected", ApiError.READONLY_PLAN_LIMIT) }, 0)
    }
    @Volatile var getCalls = 0
    /** `true`: GET điểm danh bị từ chối (mở T04 không tải được; lỗi mạng hay 5xx thì T04 mở bằng bản chụp). */
    @Volatile var getFails = false
    @Volatile var syncCalls = 0

    override suspend fun get(sessionId: String): SessionAttendanceDto {
        getCalls++
        if (getFails) throw ApiError.Http("FORBIDDEN", 403)
        return attendance
    }
    override suspend fun sync(key: String, body: SyncRequestDto): SyncResultDto { syncCalls++; return syncHandler(body) }
    override suspend fun classDetail(classId: String) = ClassDetailDto()

    /** Trang lịch sử sửa theo cursor. */
    var historyPages: (String?) -> AttendanceHistoryDto = { AttendanceHistoryDto() }
    val historyCursors = mutableListOf<String?>()

    override suspend fun history(sessionId: String, cursor: String?, limit: Int): AttendanceHistoryDto {
        historyCursors += cursor
        return historyPages(cursor)
    }
}

/** Server cho Hôm nay và Lịch: một buổi `planned` của lớp [CLASS_NAME] hôm nay. */
private fun sessionList() =
    SessionList(listOf(SessionDto(SESSION_ID, "c1", CLASS_NAME, START.format(ISO), START.plusMinutes(90).format(ISO), "planned")))

private fun classPage() = ClassInfoPage(listOf(ClassInfoDto("c1", CLASS_NAME, enrolledCount = 2)))

private object FakeTodayApi : TodayApi {
    override suspend fun sessions(from: String, to: String) = sessionList()
    override suspend fun classes(status: String, pageSize: Int) = classPage()
    override suspend fun onboarding(): OnboardingDto = throw ApiError.Network
    override suspend fun receivables(pageSize: Int): ReceivablesDto = throw ApiError.Network
    override suspend fun notifications(membershipId: String?, limit: Int) = NotificationInfo()
    override suspend fun attendance(sessionId: String): AttendanceInfo = throw ApiError.Network
}

private object FakeScheduleApi : ScheduleApi {
    override suspend fun sessions(from: String, to: String) = sessionList()
    override suspend fun classes(status: String, pageSize: Int) = classPage()
    override suspend fun reschedule(id: String, key: String, body: StartsAtRequest): SessionDto = error("không dùng")
    override suspend fun cancel(id: String, key: String, body: CancelRequest): SessionDto = error("không dùng")
    override suspend fun makeup(id: String, key: String, body: StartsAtRequest): SessionDto = error("không dùng")
}

/** [online] = false: T04 lưu trên máy, Hôm nay hiện toast "Hoàn tác" như TeacherSpace. */
internal class AttendanceEnv(vararg seed: OutboxBatch, online: Boolean = true) {
    val outbox = InMemoryOutbox(seed.toList())
    val api = FakeAttendanceApi()
    private val roster = InMemoryRoster()
    private val connectivity = Connectivity(online)
    val engine = AttendanceSyncEngine(api, outbox, roster) { OWNER }
    private val outboxSessions = outbox.batches.map { outboxSessionsOf(it, OWNER) }
    private val notice = MutableStateFlow<AttendanceNotice?>(null)
    private var undoKey: String? = null

    /** Thẻ ở Hôm nay của các buổi gửi nền. */
    val followUps = MutableStateFlow<List<AttendanceFollowUp>>(emptyList())
    val openedDebts = mutableListOf<AttendanceFollowUp>()
    var openedPlan = 0

    /** [start]: "today" hoặc "schedule"; chạm thẻ buổi hoặc nút "Điểm danh" mở màn điểm danh. */
    @Composable
    fun Harness(start: String) = TeachHubTheme {
        val nav = rememberNavController()
        NavHost(nav, startDestination = start) {
            composable("today") {
                val vm = viewModel { TodayViewModel(FakeTodayApi, outboxSessions = outboxSessions) }
                LaunchedEffect(Unit) { vm.refresh() }
                val s by vm.state.collectAsStateWithLifecycle()
                val snackbar = remember { SnackbarHostState() }
                AttendanceNoticeEffect(notice, snackbar) { _, _, key ->
                    undoKey = key
                    nav.navigate("attendance")
                }
                Box {
                    val cards by followUps.collectAsStateWithLifecycle()
                    TodayContent(
                        s, ZONE, vm::refresh, {}, { nav.navigate("attendance") }, { nav.navigate("attendance") }, {}, {},
                        followUps = cards, onFollowUpRead = { f -> followUps.value -= f }, onFollowUpDebts = { openedDebts += it },
                    )
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                }
            }
            composable("schedule") {
                val vm = viewModel { ScheduleViewModel(FakeScheduleApi, outboxSessions = outboxSessions) }
                LaunchedEffect(Unit) { vm.refresh() }
                val s by vm.state.collectAsStateWithLifecycle()
                ScheduleContent(s, ZONE, vm::select, vm::shiftWeek, vm::refresh) { nav.navigate("attendance") }
            }
            composable("attendance") {
                val vm = viewModel {
                    AttendanceViewModel(
                        SESSION_ID, api, outbox, roster, Device, engine, connectivity, { OWNER }, { notice.value = it }, {},
                        undoKey = undoKey.also { undoKey = null },
                    )
                }
                AttendanceScreen(vm, null, ZONE, onOpenDebts = { openedDebts += it }, onOpenPlan = { openedPlan++ }, onClose = { nav.popBackStack() })
            }
        }
    }
}
