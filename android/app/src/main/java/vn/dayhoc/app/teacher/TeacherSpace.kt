package vn.dayhoc.app.teacher

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhBottomNav
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhNavItem
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.push.AskNotificationPermissionOnce
import vn.dayhoc.app.core.push.PushManager
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.RoleSpaceScaffold
import vn.dayhoc.app.teacher.more.MoreContent
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.OnboardingStep
import vn.dayhoc.app.teacher.attendance.AttendanceNotice
import vn.dayhoc.app.teacher.attendance.AttendanceNoticeEffect
import vn.dayhoc.app.teacher.attendance.FollowUpStore
import vn.dayhoc.app.teacher.attendance.SessionSheet
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassesContent
import vn.dayhoc.app.teacher.classes.ClassesViewModel
import vn.dayhoc.app.teacher.schedule.CancelSessionDialog
import vn.dayhoc.app.teacher.schedule.ScheduleContent
import vn.dayhoc.app.teacher.schedule.ScheduleNotice
import vn.dayhoc.app.teacher.schedule.ScheduleViewModel
import vn.dayhoc.app.teacher.schedule.SessionChangeScreen
import vn.dayhoc.app.teacher.fees.DEBTS_SECTION
import vn.dayhoc.app.teacher.fees.DebtChip
import vn.dayhoc.app.teacher.fees.FeesContent
import vn.dayhoc.app.teacher.fees.FeesViewModel
import vn.dayhoc.app.teacher.fees.InvoiceDto
import vn.dayhoc.app.teacher.fees.ClaimDone
import vn.dayhoc.app.teacher.fees.ClaimDoneEffect
import vn.dayhoc.app.teacher.fees.OverviewContent
import vn.dayhoc.app.teacher.fees.OverviewViewModel
import vn.dayhoc.app.teacher.fees.PendingClaimsViewModel
import vn.dayhoc.app.teacher.fees.ReceivablesContent
import vn.dayhoc.app.teacher.fees.ReceivablesViewModel
import vn.dayhoc.app.teacher.today.TodayContent
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.TodayViewModel

internal const val TAB_TODAY = 0
internal const val TAB_CLASSES = 2
internal const val TAB_FEES = 3
internal const val TAB_MORE = 4

/** Tab mở theo yêu cầu từ ngoài; [periodId] = kỳ ở tab Học phí, [section] = mục của tab đó, [notice] = câu báo một lần. */
data class TeacherLanding(val tab: Int, val periodId: String? = null, @StringRes val notice: Int? = null, val section: Int = 0)

/**
 * Không gian giáo viên: 5 tab Hôm nay · Lịch · Lớp · Học phí · Thêm (Figma C02 `Teacher`).
 * Thiết lập lớp học là bắt buộc nên còn bước dở thì tự mở lại.
 */
@Composable
fun TeacherSpace(
    /** Múi giờ tenant của vai trò đang mở (múi giờ máy khi không có). */
    zone: ZoneId,
    push: PushManager,
    store: MembershipStore,
    onboardingApi: OnboardingApi,
    today: TodayViewModel,
    classes: ClassesViewModel,
    schedule: ScheduleViewModel,
    fees: FeesViewModel,
    debts: ReceivablesViewModel,
    claims: PendingClaimsViewModel,
    overview: OverviewViewModel,
    more: MoreViewModel,
    /** Tab phải mở; mở rồi đặt lại `null`. */
    landing: MutableStateFlow<TeacherLanding?>,
    /** Hóa đơn vừa đổi ở T10a: tô dòng ở T10 và tải lại. */
    invoiceChanged: MutableStateFlow<List<InvoiceDto>>,
    onOpenInvoice: (invoiceId: String) -> Unit,
    /** T12b: khoản thu của tháng `YYYY-MM`. */
    onOpenPayments: (month: String) -> Unit,
    onOpenClaim: (invoiceId: String, claimId: String) -> Unit,
    /** T11c mở từ mục báo chuyển khoản vừa xử lý xong: báo một lần. */
    claimDone: MutableStateFlow<ClaimDone?>,
    onOpenStudentDebt: (studentId: String, name: String) -> Unit,
    online: StateFlow<Boolean>,
    attendanceNotice: MutableStateFlow<AttendanceNotice?>,
    followUps: FollowUpStore,
    loadRepeat: suspend (classId: String) -> String?,
    /** [undoKey]: "Hoàn tác" lô vừa lưu trên máy, T04 bỏ lô khi tải xong (chỉ khi lô chưa gửi). */
    onOpenAttendance: (sessionId: String, endsAt: String, undoKey: String?) -> Unit,
    onOpenHistory: (TodaySession) -> Unit,
    onOpenNotifications: () -> Unit,
    classNotice: MutableStateFlow<ClassFormDone?>,
    /** `null` = tạo lớp mới. */
    onOpenClassForm: (classId: String?) -> Unit,
    onOpenClass: (classId: String) -> Unit,
    onOpenOnboarding: (OnboardingStep?) -> Unit,
    onSwitched: (MembershipDto) -> Unit,
    onAddRole: () -> Unit,
    onOpenPlan: () -> Unit,
    onOpenPayout: () -> Unit,
    onOpenDunning: () -> Unit,
    onOpenQuietHours: () -> Unit,
    onOpenCompliance: () -> Unit,
    /** Mở thẳng màn thêm tài khoản nhận tiền (M18); thêm xong thì [payoutAdded] là `true`. */
    onAddPayout: () -> Unit,
    payoutAdded: MutableStateFlow<Boolean>,
    onLogout: suspend () -> Unit,
    onDeleteAccount: () -> Unit,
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
    val feesSection = rememberSaveable { mutableIntStateOf(0) }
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
        if (tab == 3) fees.refresh()
        if (tab == 4) more.refresh()
    }
    // Mạng vừa đổi: có lại thì số mới thay bản lưu, vừa mất thì bỏ số nợ và khóa đổi lịch.
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        var last = online.value
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            online.collect {
                if (it == last) return@collect
                last = it
                today.reload()
                if (tab == 1) schedule.reload()
            }
        }
    }
    val changedInvoices by invoiceChanged.collectAsStateWithLifecycle()
    LaunchedEffect(changedInvoices) {
        invoiceChanged.getAndUpdate { emptyList() }.takeIf { it.isNotEmpty() }?.let(fees::markChanged)
    }
    val classesState by classes.state.collectAsStateWithLifecycle()
    val scheduleState by schedule.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val isOnline by online.collectAsStateWithLifecycle()
    ClaimDoneEffect(claimDone, snackbar)
    val comingSoon = stringResource(R.string.coming_soon)
    val land by landing.collectAsStateWithLifecycle()
    val landNotice = land?.notice?.let { stringResource(it) }
    LaunchedEffect(land) {
        val to = land ?: return@LaunchedEffect
        landing.value = null
        tab = to.tab
        if (to.tab == TAB_FEES) {
            feesSection.intValue = to.section
            fees.showPeriod(to.periodId)
        }
        // Đặt lại `null` đổi khóa của effect này: báo ở scope của màn.
        if (landNotice != null) scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(landNotice)
        }
    }
    val showComingSoon: () -> Unit = {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(comingSoon)
        }
    }

    val needsNetwork = stringResource(R.string.session_needs_network)
    val showNeedsNetwork: () -> Unit = {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(needsNetwork)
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

    AttendanceNoticeEffect(attendanceNotice, snackbar, onOpenAttendance)
    // Có push khi app đang mở: tải lại để chấm đỏ của chuông đúng.
    LaunchedEffect(Unit) { push.bellRefresh.collect { today.refresh() } }

    val refreshFailed = stringResource(R.string.today_refresh_failed)
    val classDone by classNotice.collectAsStateWithLifecycle()
    val classDoneText = classDone?.let {
        stringResource(
            when (it) {
                ClassFormDone.Created -> R.string.class_form_done_created
                ClassFormDone.CreatedWithPro -> R.string.plan_saved_class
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
            // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
            snackbar.showSnackbar(refreshFailed)
            classes.refreshErrorShown()
        }
    }
    LaunchedEffect(todayState.refreshError) {
        if (todayState.refreshError) {
            snackbar.currentSnackbarData?.dismiss()
            // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
            snackbar.showSnackbar(refreshFailed)
            today.refreshErrorShown()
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
            val pendingFollowUps by followUps.items.collectAsStateWithLifecycle(emptyList())
            TodayContent(
                state = todayState,
                followUps = pendingFollowUps,
                onFollowUpRead = { scope.launch { followUps.done(it) } },
                onFollowUpDebts = { f ->
                    val one = f.byHand.singleOrNull()
                    if (one != null) {
                        onOpenStudentDebt(one.studentId, one.name)
                    } else {
                        feesSection.intValue = DEBTS_SECTION
                        tab = TAB_FEES
                    }
                },
                zone = zone,
                onRefresh = today::refresh,
                onOverdue = {
                    debts.preselect(DebtChip.Overdue)
                    feesSection.intValue = DEBTS_SECTION
                    tab = 3
                },
                onSession = { if (it.needsNetwork) showNeedsNetwork() else sheet = it },
                onAttendance = { if (it.needsNetwork) showNeedsNetwork() else onOpenAttendance(it.id, it.end.toString(), null) },
                onOpenSchedule = { tab = 1 },
                onContinueSetup = onOpenOnboarding,
            )
        } else if (tab == 1) {
            ScheduleContent(
                scheduleState,
                zone,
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
        } else if (tab == 3) {
            FeesContent(fees, zone, snackbar, feesSection, { ReceivablesContent(debts, claims, zone, snackbar, onOpenStudentDebt, onOpenClaim) }, onAddPayout, payoutAdded, { list, onOpenPeriod, onOpenDebts ->
                OverviewContent(overview, list, snackbar, onOpenPeriod, onOpenPayments, onOpenDebts, onOpenClass)
            }, onOpenInvoice)
        } else {
            MoreContent(more, onOpenPlan, onOpenPayout, onOpenDunning, onOpenQuietHours, onOpenCompliance, onLogout, onDeleteAccount)
        }
        sheet?.let { session ->
            SessionSheet(
                session = session,
                zone = zone,
                loadRepeat = loadRepeat,
                onAttend = {
                    sheet = null
                    onOpenAttendance(session.id, session.end.toString(), null)
                },
                onDismiss = { sheet = null },
                online = isOnline,
                onHistory = {
                    sheet = null
                    onOpenHistory(session)
                },
                usingSaved = if (tab == 1) scheduleState.usingSaved else todayState.usingSaved,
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
                zone,
                busy = scheduleState.busy,
                onClose = { changing = null },
                onConfirm = { startsAt -> schedule.reschedule(session, startsAt, makeup) { changing = null } },
            )
        }
        cancelling?.let { session ->
            CancelSessionDialog(
                session,
                zone,
                busy = scheduleState.busy,
                onDismiss = { cancelling = null },
                onConfirm = { schedule.cancel(session) { cancelling = null } },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = DhBottomNavHeight))
        DhBottomNav(
            items, tab,
            {
                // Tự mở tab thì về kỳ mới nhất, không giữ kỳ của thông báo cũ.
                if (it == TAB_FEES && tab != TAB_FEES) fees.showPeriod(null)
                tab = it
            },
            Modifier.align(Alignment.BottomCenter))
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
