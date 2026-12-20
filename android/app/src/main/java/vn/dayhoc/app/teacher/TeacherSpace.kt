package vn.dayhoc.app.teacher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhBottomNav
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhNavItem
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.push.AskNotificationPermissionOnce
import vn.dayhoc.app.core.push.PushManager
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.RoleSpaceScaffold
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.OnboardingStep
import vn.dayhoc.app.teacher.attendance.AttendanceNotice
import vn.dayhoc.app.teacher.attendance.SessionSheet
import vn.dayhoc.app.teacher.attendance.SyncEvent
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassesContent
import vn.dayhoc.app.teacher.classes.ClassesViewModel
import vn.dayhoc.app.teacher.schedule.CancelSessionDialog
import vn.dayhoc.app.teacher.schedule.ScheduleContent
import vn.dayhoc.app.teacher.schedule.ScheduleNotice
import vn.dayhoc.app.teacher.schedule.ScheduleViewModel
import vn.dayhoc.app.teacher.schedule.SessionChangeScreen
import vn.dayhoc.app.teacher.today.TodayContent
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.TodayViewModel

/**
 * Không gian giáo viên: 5 tab Hôm nay · Lịch · Lớp · Học phí · Thêm (Figma C02 `Teacher`).
 * Hôm nay, Lịch, Lớp đã có nội dung; Học phí chờ làm; tab Thêm có Đăng xuất.
 * Thiết lập lớp học là bắt buộc nên còn bước dở thì tự mở lại.
 */
@Composable
fun TeacherSpace(
    push: PushManager,
    store: MembershipStore,
    onboardingApi: OnboardingApi,
    today: TodayViewModel,
    classes: ClassesViewModel,
    schedule: ScheduleViewModel,
    attendanceNotice: MutableStateFlow<AttendanceNotice?>,
    syncEvents: Flow<SyncEvent>,
    loadRepeat: suspend (classId: String) -> String?,
    onOpenAttendance: (sessionId: String, endsAt: String) -> Unit,
    onOpenNotifications: () -> Unit,
    classNotice: MutableStateFlow<ClassFormDone?>,
    /** `null` = tạo lớp mới. */
    onOpenClassForm: (classId: String?) -> Unit,
    onOpenClass: (classId: String) -> Unit,
    onOpenOnboarding: (OnboardingStep?) -> Unit,
    onSwitched: (MembershipDto) -> Unit,
    onAddRole: () -> Unit,
    onLogout: suspend () -> Unit,
) {
    var canAskPermission by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Lỗi mạng: vào màn chính, lần mở sau kiểm lại.
        val pending = try {
            apiCall { onboardingApi.get() }.current != null
        } catch (e: ApiError) {
            false
        }
        if (pending) onOpenOnboarding(null) else canAskPermission = true
    }
    // Quyền thông báo: sau khi chắc chắn không còn bước thiết lập dở.
    if (canAskPermission) AskNotificationPermissionOnce(push)
    // Đăng ký token FCM (im lặng nếu lỗi hoặc chưa cấu hình Firebase).
    LaunchedEffect(Unit) { push.register() }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var loggingOut by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val items = listOf(
        DhNavItem(stringResource(R.string.nav_today), R.drawable.ic_nav_home_2, R.drawable.ic_nav_home_2_bold),
        DhNavItem(stringResource(R.string.nav_schedule), R.drawable.ic_nav_calendar, R.drawable.ic_nav_calendar_bold),
        DhNavItem(
            stringResource(R.string.nav_classes),
            R.drawable.ic_nav_users_group_rounded,
            R.drawable.ic_nav_users_group_rounded_bold,
        ),
        DhNavItem(stringResource(R.string.nav_fees), R.drawable.ic_nav_wallet, R.drawable.ic_nav_wallet_bold),
        DhNavItem(stringResource(R.string.nav_more), R.drawable.ic_nav_widget, R.drawable.ic_nav_widget_bold),
    )

    val todayState by today.state.collectAsStateWithLifecycle()
    // Chuông có ở mọi tab: quay lại từ màn Thông báo (hoặc từ nền) thì tải lại để chấm đỏ đúng ở cả tab khác Hôm nay.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { today.refresh() }
    LaunchedEffect(tab) {
        if (tab == 0) today.refresh()
        if (tab == 1) schedule.refresh()
        if (tab == 2) classes.refresh()
    }
    val classesState by classes.state.collectAsStateWithLifecycle()
    val scheduleState by schedule.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val comingSoon = stringResource(R.string.coming_soon)
    val showComingSoon: () -> Unit = {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(comingSoon)
        }
    }

    // Buổi đang mở ở sheet T05a; buổi đang dời / tạo bù (T05b, `true` = buổi bù); buổi đang hỏi hủy (T05c).
    var sheet by remember { mutableStateOf<TodaySession?>(null) }
    var changing by remember { mutableStateOf<Pair<TodaySession, Boolean>?>(null) }
    var cancelling by remember { mutableStateOf<TodaySession?>(null) }
    val scheduleNotice = scheduleState.notice
    val scheduleText = scheduleNotice?.let { n ->
        stringResource(
            when (n) {
                ScheduleNotice.Rescheduled -> R.string.schedule_done_rescheduled
                ScheduleNotice.MadeUp -> R.string.schedule_done_madeup
                ScheduleNotice.Cancelled -> R.string.schedule_done_cancelled
                is ScheduleNotice.Failed -> scheduleErrorText(n.error)
            },
        )
    }
    LaunchedEffect(scheduleNotice) {
        if (scheduleNotice == null) return@LaunchedEffect
        if (scheduleNotice !is ScheduleNotice.Failed) today.refresh()
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(scheduleText.orEmpty())
        schedule.noticeShown()
    }

    // T04 đóng hoặc đồng bộ nền bỏ lô: báo một lần rồi xóa (như mã Apple ở màn đăng nhập).
    val notice by attendanceNotice.collectAsStateWithLifecycle()
    val saved = stringResource(R.string.attendance_saved)
    val savedLocal = stringResource(R.string.attendance_saved_local)
    val dropped = stringResource(R.string.attendance_dropped)
    val windowClosed = stringResource(R.string.attendance_error_window_closed)
    val cancelled = stringResource(R.string.attendance_error_cancelled)
    val savedNotified = notice.let { n ->
        when {
            n is AttendanceNotice.Saved && n.rejected.isNotEmpty() ->
                stringResource(R.string.attendance_saved_rejected, n.rejected.joinToString(", "))
            n is AttendanceNotice.Saved && n.parentsToNotify > 0 -> stringResource(R.string.attendance_saved_notified, n.parentsToNotify)
            else -> saved
        }
    }
    val partlyRejected = (notice as? AttendanceNotice.PartlyRejected)?.let { stringResource(R.string.attendance_partly_rejected, it.count) }
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        attendanceNotice.value = null
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(
            when (n) {
                is AttendanceNotice.Saved -> savedNotified
                AttendanceNotice.SavedLocal -> savedLocal
                is AttendanceNotice.PartlyRejected -> partlyRejected.orEmpty()
                is AttendanceNotice.Dropped -> when (n.code) {
                    "ATTENDANCE_EDIT_WINDOW_CLOSED" -> windowClosed
                    "SESSION_CANCELLED" -> cancelled
                    else -> dropped
                }
            },
        )
    }
    // Đồng bộ nền xong một lô: tải lại Hôm nay để thẻ buổi đúng trạng thái server.
    // Có push khi app đang mở: tải lại để chấm đỏ của chuông đúng.
    LaunchedEffect(Unit) { push.bellRefresh.collect { today.refresh() } }
    LaunchedEffect(Unit) {
        syncEvents.collect {
            if (it is SyncEvent.Synced) {
                today.refresh()
                schedule.refresh()
            }
        }
    }

    val refreshFailed = stringResource(R.string.today_refresh_failed)
    val classDone by classNotice.collectAsStateWithLifecycle()
    val classDoneText = classDone?.let {
        stringResource(
            when (it) {
                ClassFormDone.Created -> R.string.class_form_done_created
                ClassFormDone.Saved -> R.string.class_form_done_saved
                ClassFormDone.Archived -> R.string.class_form_done_archived
            },
        )
    }
    LaunchedEffect(classDone) {
        if (classDone == null) return@LaunchedEffect
        classes.refresh()
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(classDoneText.orEmpty())
        classNotice.value = null
    }
    LaunchedEffect(classesState.refreshError) {
        if (classesState.refreshError) {
            snackbar.currentSnackbarData?.dismiss()
            classes.refreshErrorShown()
            snackbar.showSnackbar(refreshFailed)
        }
    }
    LaunchedEffect(todayState.refreshError) {
        if (todayState.refreshError) {
            snackbar.currentSnackbarData?.dismiss()
            today.refreshErrorShown()
            snackbar.showSnackbar(refreshFailed)
        }
    }

    RoleSpaceScaffold(
        store,
        onSwitched,
        onAddRole,
        title = items[tab].label,
        actions = { TeacherAppBarActions(todayState, onOpenNotifications) },
    ) {
        if (tab == 0) {
            TodayContent(
                state = todayState,
                zone = ZoneId.systemDefault(),
                onRefresh = today::refresh,
                onComingSoon = showComingSoon,
                onSession = { sheet = it },
                onAttendance = { onOpenAttendance(it.id, it.end.toString()) },
                onOpenSchedule = { tab = 1 },
                onContinueSetup = onOpenOnboarding,
            )
        } else if (tab == 1) {
            ScheduleContent(
                scheduleState,
                ZoneId.systemDefault(),
                onSelect = schedule::select,
                onShiftWeek = schedule::shiftWeek,
                onRefresh = schedule::refresh,
                onSession = { sheet = it },
            )
        } else if (tab == 2) {
            ClassesContent(
                classesState,
                classes::refresh,
                onOpenClass = onOpenClass,
                onOpenArchived = { showComingSoon() },
                onCreate = { onOpenClassForm(null) },
            )
        } else Column(
            Modifier.fillMaxSize().padding(Dimens.spacingPage).padding(bottom = DhBottomNavHeight),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(
                stringResource(R.string.space_coming),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (tab == items.lastIndex) {
                DhPrimaryButton(
                    text = stringResource(R.string.logout),
                    loading = loggingOut,
                    onClick = {
                        loggingOut = true
                        scope.launch {
                            onLogout()
                            // Có hộp thoại "còn buổi chưa đồng bộ" thì chưa đăng xuất: trả nút về trạng thái bình thường.
                            loggingOut = false
                        }
                    },
                )
            }
        }
        sheet?.let { session ->
            SessionSheet(
                session = session,
                zone = ZoneId.systemDefault(),
                loadRepeat = loadRepeat,
                onAttend = {
                    sheet = null
                    onOpenAttendance(session.id, session.end.toString())
                },
                onDismiss = { sheet = null },
                onReschedule = {
                    sheet = null
                    changing = session to false
                },
                onMakeup = {
                    sheet = null
                    changing = session to true
                },
                onCancel = {
                    sheet = null
                    cancelling = session
                },
            )
        }
        changing?.let { (session, makeup) ->
            SessionChangeScreen(
                session,
                makeup,
                ZoneId.systemDefault(),
                busy = scheduleState.busy,
                onClose = { changing = null },
                onConfirm = { startsAt -> schedule.reschedule(session, startsAt, makeup) { changing = null } },
            )
        }
        cancelling?.let { session ->
            CancelSessionDialog(
                session,
                ZoneId.systemDefault(),
                busy = scheduleState.busy,
                onDismiss = { cancelling = null },
                onConfirm = { schedule.cancel(session) { cancelling = null } },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = DhBottomNavHeight))
        DhBottomNav(items, tab, { tab = it }, Modifier.align(Alignment.BottomCenter))
    }
}

private fun scheduleErrorText(e: ApiError): Int = when {
    e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
    e is ApiError.Http && e.code == "SESSION_HAS_ATTENDANCE" -> R.string.schedule_error_has_attendance
    e is ApiError.Http && e.code == "SESSION_CANCELLED" -> R.string.schedule_error_cancelled
    e is ApiError.Http && e.code == "CONFLICT_STALE" -> R.string.schedule_error_stale
    e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> R.string.class_settings_read_only
    e is ApiError.Http && e.code == "VALIDATION_FAILED" -> R.string.schedule_error_past
    else -> R.string.schedule_error_generic
}
