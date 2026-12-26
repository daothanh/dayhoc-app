package vn.dayhoc.app.shell

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import vn.dayhoc.app.AppContainer
import vn.dayhoc.app.BuildConfig
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.localdb.PaymentAttemptStore
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.session.AccountSection
import vn.dayhoc.app.core.session.LocalAccountEmail
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.RoleSpaceScaffold
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.core.session.isVersionBelow
import vn.dayhoc.app.core.session.roleNameRes
import vn.dayhoc.app.core.session.zone
import vn.dayhoc.app.parent.AbsenceScreen
import vn.dayhoc.app.parent.AbsenceViewModel
import vn.dayhoc.app.parent.InviteDialog
import vn.dayhoc.app.parent.InvoiceDetailScreen
import vn.dayhoc.app.parent.InvoiceDetailViewModel
import vn.dayhoc.app.parent.InvoicesViewModel
import vn.dayhoc.app.parent.PaymentClaimViewModel
import vn.dayhoc.app.parent.ParentSpace
import vn.dayhoc.app.parent.ParentViewModel
import java.time.Clock
import java.time.LocalDate
import vn.dayhoc.app.teacher.TeacherSpace
import vn.dayhoc.app.teacher.attendance.AttendanceNotice
import vn.dayhoc.app.teacher.attendance.AttendanceScreen
import vn.dayhoc.app.teacher.attendance.AttendanceViewModel
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.repeatLabel
import vn.dayhoc.app.teacher.classes.FeeOverrideScreen
import vn.dayhoc.app.teacher.classes.FeeOverrideViewModel
import vn.dayhoc.app.teacher.fees.InvoiceDetailScreen as TeacherInvoiceScreen
import vn.dayhoc.app.teacher.fees.InvoiceDetailViewModel as TeacherInvoiceViewModel
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.onboarding.OnboardingScreen
import vn.dayhoc.app.teacher.onboarding.OnboardingStep
import vn.dayhoc.app.teacher.classes.AddStudentScreen
import vn.dayhoc.app.teacher.classes.AddStudentViewModel
import vn.dayhoc.app.teacher.classes.ClassDetailScreen
import vn.dayhoc.app.teacher.classes.StudentImportScreen
import vn.dayhoc.app.teacher.classes.StudentImportViewModel
import vn.dayhoc.app.teacher.classes.ClassDetailViewModel
import vn.dayhoc.app.teacher.classes.ParentNoticesScreen
import vn.dayhoc.app.teacher.classes.EditResult
import vn.dayhoc.app.teacher.classes.InviteAllScreen
import vn.dayhoc.app.teacher.classes.InviteAllViewModel
import vn.dayhoc.app.teacher.classes.StudentEditScreen
import vn.dayhoc.app.teacher.classes.StudentEditViewModel
import vn.dayhoc.app.teacher.classes.StudentProfileScreen
import vn.dayhoc.app.teacher.classes.StudentProfileViewModel
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassFormScreen
import vn.dayhoc.app.teacher.classes.ClassFormViewModel
import vn.dayhoc.app.teacher.classes.ClassSection
import vn.dayhoc.app.teacher.classes.ClassesApi
import vn.dayhoc.app.teacher.classes.ClassesViewModel
import vn.dayhoc.app.core.notifications.NotificationsScreen
import vn.dayhoc.app.core.notifications.NotificationsApi
import vn.dayhoc.app.core.notifications.NotificationsViewModel
import vn.dayhoc.app.teacher.payout.PayoutScreen
import vn.dayhoc.app.teacher.payout.PayoutViewModel
import vn.dayhoc.app.teacher.schedule.ScheduleViewModel
import vn.dayhoc.app.teacher.today.OutboxSessions
import vn.dayhoc.app.teacher.today.TodayViewModel
import vn.dayhoc.app.teacher.onboarding.OnboardingViewModel
import vn.dayhoc.app.teacher.fees.ClaimDone
import vn.dayhoc.app.teacher.fees.ClaimDoneEffect
import vn.dayhoc.app.teacher.fees.PendingClaimsViewModel
import vn.dayhoc.app.teacher.fees.FeesApi
import vn.dayhoc.app.teacher.fees.FeesViewModel
import vn.dayhoc.app.teacher.fees.InvoiceDto
import vn.dayhoc.app.teacher.fees.ReceivablesApi
import vn.dayhoc.app.teacher.fees.ReceivablesViewModel
import vn.dayhoc.app.teacher.fees.StudentDebtScreen
import vn.dayhoc.app.teacher.fees.StudentDebtViewModel
import vn.dayhoc.app.teacher.fees.TransferClaimApi
import vn.dayhoc.app.teacher.fees.TransferClaimScreen
import vn.dayhoc.app.teacher.fees.TransferClaimViewModel
import vn.dayhoc.app.core.files.ImageLoader

@Serializable
data object SplashRoute

@Serializable
data object LoginRoute

/** [adding] = mở từ "Thêm vai trò" trong T00: có nút quay lại. */
@Serializable
data class RolePickerRoute(val adding: Boolean = false)

@Serializable
data object CenterWaitlistRoute

/** [T16] Xóa tài khoản, mở từ mọi vai trò. */
@Serializable
data object DeleteAccountRoute

@Serializable
data object TeacherRoute

/** [T17] Tài khoản nhận tiền. [adding] = mở thẳng màn thêm (M18). Số tài khoản không được nằm trong route. */
@Serializable
data class PayoutRoute(val adding: Boolean = false)

@Serializable
data object NotificationsRoute

/** [T06] Chi tiết lớp. */
@Serializable
data class ClassDetailRoute(val classId: String)

/** [T06i] Thông báo cho phụ huynh của lớp (Figma I18), con của [ClassDetailRoute]: dùng chung ViewModel của chi tiết lớp. */
@Serializable
data class ParentNoticesRoute(val classId: String)

@Serializable
data class AddStudentRoute(val classId: String, val fromContacts: Boolean = false)

/** [T07c] Nhập học sinh từ Excel/CSV. */
@Serializable
data class StudentImportRoute(val classId: String)

/** [T07] Hồ sơ học sinh. */
@Serializable
data class StudentProfileRoute(val studentId: String)

/** Mời phụ huynh cả lớp. Link mời không được nằm trong route. */
@Serializable
data class InviteAllRoute(val classId: String, val className: String)

/** [T07f] Sửa hồ sơ, con của [StudentProfileRoute]: sửa đúng bản T07 vừa tải. */
@Serializable
data object StudentEditRoute

/** [T07e] Học phí riêng ở một lớp, con của [StudentProfileRoute]. */
@Serializable
data class FeeOverrideRoute(val enrollmentId: String)

/** [T06c] Tạo lớp ([classId] `null`) hoặc sửa một khối [section] của lớp (J02, J03, J05). */
@Serializable
data class ClassFormRoute(val classId: String? = null, val section: ClassSection? = null)

/** [endsAt] = giờ kết thúc buổi (ISO) từ thẻ ở T03, chỉ để hiện "17:30–19:00" ở tiêu đề; API T04 không trả giờ kết thúc. */
@Serializable
data class AttendanceRoute(val sessionId: String, val endsAt: String, val undoKey: String? = null)

/** [startStep] = mở lại đúng bước đã bỏ qua (banner ở T03); `null` = bước đang dở theo server. */
@Serializable
data class OnboardingRoute(val startStep: String? = null)

@Serializable
data object ParentRoute

@Serializable
data object StudentRoute

/** [P04] Báo vắng cho một con; [sessionId] = buổi chọn sẵn (mở từ tab Lịch sau này), `null` = buổi gần nhất. */
@Serializable
data class AbsenceRoute(val studentId: String, val studentName: String, val sessionId: String? = null)

/** [T10a] Chi tiết hóa đơn của giáo viên. [replaced] = hóa đơn thay thế vừa tạo, mở ngay sau khi hủy hóa đơn cũ. */
@Serializable
data class TeacherInvoiceRoute(val invoiceId: String, val replaced: Boolean = false)

/** [T11d] Công nợ của học sinh; [studentName] hiện trên thanh đầu khi đang tải. */
@Serializable
data class StudentDebtRoute(val studentId: String, val studentName: String)

/** [T11c]. Không có [claimId] thì mở lần báo đang chờ của hóa đơn. */
@Serializable
data class TransferClaimRoute(val invoiceId: String, val claimId: String? = null)

/** [P03] Chi tiết hóa đơn của phụ huynh. */
@Serializable
data class InvoiceRoute(val invoiceId: String)

internal fun spaceRoute(role: String): Any = when (role) {
    Roles.TEACHER -> TeacherRoute
    Roles.PARENT -> ParentRoute
    else -> StudentRoute
}

/**
 * Mọi màn cần token và vai trò. Hệ điều hành tắt tiến trình rồi mở lại từ Recents thì Navigation khôi phục thẳng màn đang mở,
 * nên chưa nạp lại phiên ([start], mất mạng thì từ bản lưu) thì chưa dựng [content]. Vẫn đúng vai trò cũ thì về màn cũ; hết phiên
 * hoặc vai trò đã đổi thì bỏ các màn cũ, đi lại từ Splash.
 */
@Composable
internal fun SessionGate(store: MembershipStore, start: () -> SplashViewModel, content: @Composable (NavHostController) -> Unit) {
    var inSession by rememberSaveable { mutableStateOf(false) }
    var membershipId by rememberSaveable { mutableStateOf<String?>(null) }
    var generation by rememberSaveable { mutableIntStateOf(0) }
    fun restored(): Int = with(store.state.value) { if (loaded && active?.id == membershipId) generation else generation + 1 }
    var current by remember { mutableStateOf(if (!inSession) generation else if (store.state.value.loaded) restored() else null) }

    val open = current
    if (open == null) {
        // Khóa riêng: màn Splash của Navigation có ViewModel của nó.
        SplashScreen(viewModel(key = "restore") { start() }) { current = restored() }
        return
    }
    SideEffect { generation = open }
    // Khóa mới thì `rememberSaveable` bên trong không thấy trạng thái cũ, nên không màn cũ nào kịp vẽ.
    val nav = key(open) { rememberNavController() }
    val entry by nav.currentBackStackEntryAsState()
    val roles by store.state.collectAsState()
    LaunchedEffect(entry) { entry?.let { inSession = !it.destination.hasRoute<SplashRoute>() && !it.destination.hasRoute<LoginRoute>() } }
    LaunchedEffect(roles.active?.id) { membershipId = roles.active?.id }
    content(nav)
}

/** Hỏi trước khi đăng xuất: máy còn [count] buổi chưa đồng bộ (`null` = không đọc được nên không rõ) và [attempts] lần ghi thu chưa rõ kết quả. */
internal data class UnsyncedPrompt(val count: Int?, val attempts: Int = 0)

/** `null` = chắc chắn không còn gì, đăng xuất luôn. */
internal suspend fun unsyncedPrompt(unsynced: suspend () -> OutboxSessions, attempts: suspend () -> Int): UnsyncedPrompt? {
    val prompt = try {
        UnsyncedPrompt(unsynced().pending.size, attempts())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return UnsyncedPrompt(null)
    }
    return prompt.takeIf { it != UnsyncedPrompt(0) }
}

/**
 * Điều hướng gốc: Splash → Đăng nhập | "Bạn là…?" | không gian vai trò đang mở.
 * Hết phiên ở bất kỳ đâu → Đăng nhập. Bản cài thấp hơn mức tối thiểu → chặn bằng màn cập nhật.
 */
@Composable
fun AppRoot(container: AppContainer) {
    val start = { SplashViewModel(container.tokenStore, container.membershipStore) }
    SessionGate(container.membershipStore, start) { nav -> AppNavigation(container, nav, start) }
}

@Composable
private fun AppNavigation(container: AppContainer, nav: NavHostController, start: () -> SplashViewModel) {
    var unsynced by remember { mutableStateOf<UnsyncedPrompt?>(null) }
    val scope = rememberCoroutineScope()

    // Không chờ khi khởi động, lỗi thì bỏ qua: app phải mở được khi mất mạng (NFR-17); lần mở sau kiểm lại.
    var updateRequired by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val min = runCatching { apiCall { container.sessionApi.appConfig() }.minSupportedVersion.android }.getOrNull()
        if (min != null) updateRequired = isVersionBelow(BuildConfig.VERSION_NAME, min)
    }

    val sessionExpired by container.sessionExpired.collectAsState()
    val deleting by container.accountDeletion.pending.collectAsState()
    LaunchedEffect(sessionExpired, deleting) {
        if (!sessionExpired) return@LaunchedEffect
        // Đang xóa tài khoản thì hết phiên có thể vì đã xóa xong: màn đó tự báo (M09), không kéo về Đăng nhập.
        if (deleting && nav.currentDestination?.hasRoute<DeleteAccountRoute>() == true) return@LaunchedEffect
        container.forgetSession()
        // Đang ở Đăng nhập thì giữ nguyên, không mất email đang nhập.
        if (nav.currentDestination?.hasRoute<LoginRoute>() != true) nav.resetTo(LoginRoute)
        container.sessionExpired.value = false
    }

    // Vào app bằng vai trò đã lưu: có mạng thì tải lại, kể cả khi quay lại app.
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { container.membershipStore.keepFresh(container.connectivity.online) }
    }
    val removedRole by container.membershipStore.removed.collectAsState()
    val context = LocalContext.current
    val removedText = removedRole?.let { stringResource(R.string.role_removed, stringResource(roleNameRes(it.role))) }
    LaunchedEffect(removedRole) {
        if (removedRole == null) return@LaunchedEffect
        container.membershipStore.removed.value = null
        Toast.makeText(context, removedText, Toast.LENGTH_LONG).show()
        nav.resetTo(container.membershipStore.state.value.active?.let { spaceRoute(it.role) } ?: RolePickerRoute())
    }

    val accountDeleted by container.accountDeletion.completed.collectAsState()
    LaunchedEffect(accountDeleted) {
        if (accountDeleted && nav.currentDestination?.hasRoute<LoginRoute>() != true) nav.resetTo(LoginRoute)
    }

    if (updateRequired) {
        UpdateRequiredScreen()
        return
    }

    val forceLogout: suspend () -> Unit = {
        container.logout()
        nav.resetTo(LoginRoute)
    }
    // Đăng xuất xóa điểm danh chưa gửi và lần ghi thu chưa rõ của người này trên máy: còn thì hỏi trước. Hết phiên không qua đây (giữ cả hai).
    val logout: suspend () -> Unit = {
        val prompt = unsyncedPrompt(container::unsyncedSessions, container::unsurePayments)
        if (prompt != null) unsynced = prompt else forceLogout()
    }

    val openDeleteAccount: () -> Unit = { nav.navigate(DeleteAccountRoute) { launchSingleTop = true } }

    val activeMembership by container.membershipStore.state.collectAsState()
    var email by remember { mutableStateOf<String?>(null) }
    var emailFailed by remember { mutableStateOf(false) }
    var emailTry by remember { mutableIntStateOf(0) }
    val invite by container.invites.state.collectAsState()
    // Đổi vai trò, tải lại vai trò hoặc có lời mời mới thì thử lại.
    LaunchedEffect(activeMembership, invite?.id, emailTry) {
        if (!activeMembership.loaded) email = null
        if (!activeMembership.loaded || email != null) return@LaunchedEffect
        emailFailed = false
        try {
            email = container.authRepository.me().email
        } catch (e: ApiError) {
            emailFailed = true
        }
    }
    PushTapEffect(nav, container.push.openNotifications)
    CompositionLocalProvider(LocalTenantZone provides activeMembership.active.zone(), LocalAccountEmail provides email) {
        NavHost(navController = nav, startDestination = SplashRoute) {
            composable<SplashRoute> {
                val vm = viewModel { start() }
                SplashScreen(vm) { dest ->
                    nav.resetTo(
                        when (dest) {
                            SplashDest.Login -> LoginRoute
                            SplashDest.RolePicker -> RolePickerRoute()
                            is SplashDest.Space -> spaceRoute(dest.role)
                        },
                    )
                }
            }
            composable<LoginRoute> {
                val vm = viewModel { LoginViewModel(container.authRepository, createSavedStateHandle()) }
                val appleCode by container.appleCallbackCode.collectAsState()
                LaunchedEffect(appleCode) {
                    val code = appleCode ?: return@LaunchedEffect
                    container.appleCallbackCode.value = null
                    vm.onAppleCallback(code)
                }
                // Đăng nhập xong: splash tải vai trò rồi mở đúng nơi.
                LoginScreen(
                    vm,
                    onLoggedIn = {
                        // Đăng nhập trước khi snackbar "Đã xóa tài khoản" kịp tắt: lần sau không báo lại.
                        container.accountDeletion.completed.value = false
                        nav.resetTo(SplashRoute)
                    },
                    accountDeleted = accountDeleted,
                    onAccountDeletedShown = { container.accountDeletion.completed.value = false },
                    inviteWaiting = invite != null,
                )
            }
            composable<RolePickerRoute> { entry ->
                val adding = entry.toRoute<RolePickerRoute>().adding
                val vm = viewModel { RolePickerViewModel(container.membershipStore) }
                RolePickerScreen(
                    viewModel = vm,
                    onOpened = { m -> nav.resetTo(spaceRoute(m.role)) },
                    onCenterOwner = { nav.navigate(CenterWaitlistRoute) },
                    onBack = if (adding) ({ nav.popBackStack() }) else null,
                    onLogout = logout,
                    onDeleteAccount = openDeleteAccount,
                )
            }
            composable<DeleteAccountRoute> {
                val vm = viewModel {
                    DeleteAccountViewModel(
                        // Tải thẳng, không qua MembershipStore: chỉ đọc, không đổi vai trò đang mở.
                        loadRoles = { apiCall { container.sessionApi.memberships() }.items.map { it.role } },
                        loadEmail = container::accountEmail,
                        sendOtp = container.authRepository::sendDeleteAccountOtp,
                        countActiveClasses = { apiCall { container.classesApi.list("active", pageSize = 1) }.total },
                        unsynced = container::unsyncedSessions,
                        sync = container::syncAllTenants,
                        deletion = container.accountDeletion,
                        sessionExpired = container.sessionExpired,
                    )
                }
                DeleteAccountScreen(
                    vm,
                    inTeacherSpace = activeMembership.active?.role == Roles.TEACHER,
                    onClose = { nav.popBackStack() },
                    onOpenClasses = {
                        val store = container.membershipStore
                        val teacher = store.state.value.items.firstOrNull { it.role == Roles.TEACHER }
                        container.openClassesTab.value = true
                        when {
                            store.state.value.active?.role == Roles.TEACHER -> nav.popBackStack(TeacherRoute, inclusive = false)
                            teacher != null -> {
                                store.select(teacher)
                                nav.resetTo(TeacherRoute)
                            }
                            // Vai trò trên máy đã cũ: tải lại từ Splash.
                            else -> nav.resetTo(SplashRoute)
                        }
                    },
                    onSignInAgain = {
                        container.dropSession()
                        nav.resetTo(LoginRoute)
                    },
                )
            }
            composable<CenterWaitlistRoute> {
                val vm = viewModel { CenterWaitlistViewModel(container.sessionApi) }
                CenterWaitlistScreen(vm, onBack = { nav.popBackStack() })
            }
            composable<TeacherRoute> {
                // Gắn chủ dữ liệu ngoại tuyến (người dùng + tenant) trước khi vào không gian giáo viên, và gắn lại khi đổi tenant.
                val membership by container.membershipStore.state.collectAsState()
                val tenantId = membership.active?.tenantId
                val zone = membership.active.zone()
                val bound by produceState(false, tenantId) {
                    value = false
                    container.bindAttendanceOwner(tenantId)
                    value = true
                }
                if (!bound) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                    return@composable
                }
                // Chạm thông báo push (app tắt/nền/mở): mở màn Thông báo một lần.
                val openNotifications by container.push.openNotifications.collectAsState()
                LaunchedEffect(openNotifications) {
                    if (!openNotifications) return@LaunchedEffect
                    container.push.openNotifications.value = false
                    nav.navigate(NotificationsRoute) { launchSingleTop = true }
                }
                TeacherSpace(
                    zone = zone,
                    push = container.push,
                    store = container.membershipStore,
                    onboardingApi = container.onboardingApi,
                    today = viewModel {
                        TodayViewModel(container.todayApi, Clock.system(zone), container.outboxSessions, container.offlineSchedule, container.lessonsChanged)
                    },
                    classes = viewModel { ClassesViewModel(container.classesApi, container::resumeReadOnlyAttendance) },
                    schedule = viewModel {
                        ScheduleViewModel(container.scheduleApi, Clock.system(zone), container.outboxSessions, container.offlineSchedule, container.lessonsChanged)
                    },
                    fees = viewModel { FeesViewModel(container.feesApi) },
                    debts = viewModel { ReceivablesViewModel(container.receivablesApi) },
                    claims = viewModel { PendingClaimsViewModel(container.transferClaimApi) },
                    more = viewModel { MoreViewModel(container.moreApi, zone, container.payoutApi, container.bankCatalog::get) },
                    openClassesTab = container.openClassesTab,
                    invoiceChanged = container.invoiceChanged,
                    onOpenInvoice = { id -> nav.navigate(TeacherInvoiceRoute(id)) { launchSingleTop = true } },
                    onOpenClaim = { invoiceId, claimId -> nav.navigate(TransferClaimRoute(invoiceId, claimId)) { launchSingleTop = true } },
                    claimDone = container.claimDone,
                    onOpenStudentDebt = { id, name -> nav.navigate(StudentDebtRoute(id, name)) { launchSingleTop = true } },
                    online = container.connectivity.online,
                    attendanceNotice = container.attendanceNotice,
                    loadRepeat = { classId ->
                        try {
                            repeatLabel(apiCall { container.attendanceApi.classDetail(classId) }.scheduleRules.map { it.weekday })
                        } catch (e: ApiError) {
                            null
                        }
                    },
                    onOpenAttendance = { id, endsAt, undoKey -> nav.navigate(AttendanceRoute(id, endsAt, undoKey)) { launchSingleTop = true } },
                    onOpenNotifications = { nav.navigate(NotificationsRoute) { launchSingleTop = true } },
                    classNotice = container.classNotice,
                    onOpenClassForm = { id -> nav.navigate(ClassFormRoute(id)) { launchSingleTop = true } },
                    onOpenClass = { id -> nav.navigate(ClassDetailRoute(id)) { launchSingleTop = true } },
                    onOpenOnboarding = { step -> nav.navigate(OnboardingRoute(step?.wire)) { launchSingleTop = true } },
                    onSwitched = { m -> nav.resetTo(spaceRoute(m.role)) },
                    onAddRole = { nav.navigate(RolePickerRoute(adding = true)) },
                    onOpenPayout = { nav.navigate(PayoutRoute()) { launchSingleTop = true } },
                    onAddPayout = { nav.navigate(PayoutRoute(adding = true)) { launchSingleTop = true } },
                    payoutAdded = container.payoutAdded,
                    onLogout = logout,
                    onDeleteAccount = openDeleteAccount,
                )
            }
            composable<PayoutRoute> { entry ->
                val vm = viewModel {
                    PayoutViewModel(
                        api = container.payoutApi,
                        writeApi = container.payoutWriteApi,
                        sender = container.payoutSender,
                        loadBanks = container.bankCatalog::get,
                        loadEmail = container::accountEmail,
                        sendOtp = container.authRepository::sendPayoutOtp,
                        adding = entry.toRoute<PayoutRoute>().adding,
                    )
                }
                val close = rememberWhenTop(nav, entry) { nav.popBackStack() }
                PayoutScreen(vm, onClose = { added ->
                    if (added) container.payoutAdded.value = true
                    close()
                })
            }
            composable<AttendanceRoute> { entry ->
                val route = entry.toRoute<AttendanceRoute>()
                val zone = LocalTenantZone.current
                val vm = viewModel {
                    // "Hoàn tác" chỉ một lần: khôi phục sau khi app bị tắt thì lô đã bỏ rồi, không làm lại.
                    val handle = createSavedStateHandle()
                    val undoKey = route.undoKey.takeIf { handle.get<Boolean>("undone") == null }
                    handle["undone"] = true
                    AttendanceViewModel(
                        sessionId = route.sessionId,
                        api = container.attendanceApi,
                        outbox = container.localStore,
                        roster = container.localStore,
                        device = container.localStore,
                        engine = container.syncEngine,
                        connectivity = container.connectivity,
                        ownerProvider = container::currentOwner,
                        notify = { n -> container.attendanceNotice.value = if (n is AttendanceNotice.SavedLocal) n.copy(endsAt = route.endsAt) else n },
                        onEnqueued = container::onOutboxEnqueued,
                        undoKey = undoKey,
                    )
                }
                AttendanceScreen(vm, route.endsAt, zone, onClose = rememberWhenTop(nav, entry) { nav.popBackStack() })
            }
            val invoiceChanged = { inv: InvoiceDto -> container.invoiceChanged.update { it + inv } }
            teacherInvoice(nav, container.feesApi, container.claimDone, container.payoutAdded, container.connectivity.online, invoiceChanged)
            studentDebt(nav, container.receivablesApi, container.claimDone, container.localStore, container::currentOwner)
            transferClaim(nav, container.transferClaimApi, container.signedImages, container.claimDone, invoiceChanged)
            teacherNotifications(nav, container.notificationsApi, container.push.openNotificationId, container.claimDone)
            composable<ClassFormRoute> { entry ->
                val route = entry.toRoute<ClassFormRoute>()
                val vm = viewModel { ClassFormViewModel(container.classesApi, route.classId, route.section) }
                val close = rememberWhenTop(nav, entry) { nav.popBackStack() }
                ClassFormScreen(vm, onClose = close, onDone = { done ->
                    // Sửa xong: T06 tải lại khi resume và báo "Đã lưu thay đổi".
                    container.classNotice.value = done
                    close()
                })
            }
            composable<ClassDetailRoute> { entry ->
                val id = entry.toRoute<ClassDetailRoute>().classId
                val vm = viewModel { ClassDetailViewModel(container.classesApi, id) }
                ClassDetailScreen(
                    vm,
                    notice = container.classNotice,
                    onBack = { nav.popBackStack() },
                    onEdit = { section -> nav.navigate(ClassFormRoute(id, section)) { launchSingleTop = true } },
                    onAddStudent = { contacts -> nav.navigate(AddStudentRoute(id, contacts)) { launchSingleTop = true } },
                    onImport = { nav.navigate(StudentImportRoute(id)) { launchSingleTop = true } },
                    onArchived = rememberWhenTop(nav, entry) {
                        container.classNotice.value = ClassFormDone.Archived
                        nav.popBackStack(TeacherRoute, inclusive = false)
                    },
                    onOpenStudent = { sid -> nav.navigate(StudentProfileRoute(sid)) { launchSingleTop = true } },
                    onNotices = { nav.navigate(ParentNoticesRoute(id)) { launchSingleTop = true } },
                    onInviteAll = { name -> nav.navigate(InviteAllRoute(id, name)) { launchSingleTop = true } },
                )
            }
            composable<ParentNoticesRoute> { entry ->
                val id = entry.toRoute<ParentNoticesRoute>().classId
                // ViewModel của chi tiết lớp nằm dưới trong back stack: công tắc đổi ở đây hiện ngay khi quay lại.
                val parent = remember(entry) { nav.getBackStackEntry<ClassDetailRoute>() }
                val vm = viewModel(parent) { ClassDetailViewModel(container.classesApi, id) }
                ParentNoticesScreen(vm, onBack = { nav.popBackStack() })
            }
            studentProfile(nav, container.classesApi, container.connectivity.online)
            inviteAll(nav, container.classesApi, container.connectivity.online)
            composable<StudentImportRoute> { entry ->
                val id = entry.toRoute<StudentImportRoute>().classId
                val vm = viewModel { StudentImportViewModel(container.classesApi, id) }
                StudentImportScreen(vm, onDone = { nav.popBackStack() })
            }
            composable<AddStudentRoute> { entry ->
                val route = entry.toRoute<AddStudentRoute>()
                val zone = LocalTenantZone.current
                val vm = viewModel { AddStudentViewModel(container.onboardingApi, route.classId) { LocalDate.now(zone) } }
                AddStudentScreen(vm, route.fromContacts, onDone = { nav.popBackStack() })
            }
            composable<OnboardingRoute> { entry ->
                val start = OnboardingStep.fromWire(entry.toRoute<OnboardingRoute>().startStep)
                val zone = LocalTenantZone.current
                val vm = viewModel { OnboardingViewModel(container.onboardingApi, container.pendingFeeStore, startStep = start) { LocalDate.now(zone) } }
                OnboardingScreen(viewModel = vm, onFinished = rememberWhenTop(nav, entry) { nav.popBackStack() })
            }
            composable<ParentRoute> { entry ->
                val parentVm = viewModel { ParentViewModel(container.parentApi, container.parentSelectedChild) }
                val childAdded by container.childAdded.collectAsState()
                LaunchedEffect(childAdded) {
                    // Nhận lời mời khi đang ở đây thì màn cũ còn hiện tới hết hiệu ứng chuyển: để màn mới báo.
                    if (nav.currentBackStackEntry?.id != entry.id) return@LaunchedEffect
                    childAdded?.let(parentVm::childAdded)
                    container.childAdded.value = null
                }
                ParentSpace(
                    vm = parentVm,
                    store = container.membershipStore,
                    onSwitched = { m -> nav.resetTo(spaceRoute(m.role)) },
                    onAddRole = { nav.navigate(RolePickerRoute(adding = true)) },
                    onLogout = logout,
                    onDeleteAccount = openDeleteAccount,
                    onReportAbsence = { child -> nav.navigate(AbsenceRoute(child.id, child.fullName)) { launchSingleTop = true } },
                    notifications = viewModel { NotificationsViewModel(container.notificationsApi, parentVm.zone, parentVm::onApiError) },
                    openNotifications = container.push.openNotifications,
                    openNotificationsType = container.push.openNotificationsType,
                    bellRefresh = container.push.bellRefresh,
                    invoices = viewModel { InvoicesViewModel(container.parentApi, parentVm::onApiError) },
                    // Không launchSingleTop: so theo đích chứ không theo id, mở hóa đơn khác sẽ bị nuốt.
                    onOpenInvoice = { id -> nav.navigate(InvoiceRoute(id)) },
                    onInviteLink = container.invites::receive,
                )
            }
            composable<InvoiceRoute> { entry ->
                val id = entry.toRoute<InvoiceRoute>().invoiceId
                // ViewModel của không gian phụ huynh nằm dưới trong back stack: 403 CONSENT_REQUIRED → P01a khi quay lại.
                val parent = remember(entry) { nav.getBackStackEntry<ParentRoute>() }
                val parentVm = viewModel(parent) { ParentViewModel(container.parentApi, container.parentSelectedChild) }
                val vm = viewModel { InvoiceDetailViewModel(container.parentApi, id, parentVm::onApiError) }
                val claim = viewModel { PaymentClaimViewModel(container.parentApi, container.fileUploader, id, container.connectivity, parentVm::onApiError) }
                // Múi giờ máy như cả không gian phụ huynh (ParentViewModel.zone).
                InvoiceDetailScreen(vm, claim, java.time.ZoneId.systemDefault(), onBack = { nav.popBackStack() }, loadBanks = container.bankCatalog::get)
            }
            composable<AbsenceRoute> { entry ->
                val route = entry.toRoute<AbsenceRoute>()
                val vm = viewModel { AbsenceViewModel(container.parentApi, route.studentId, route.sessionId, container.connectivity) }
                AbsenceScreen(vm, route.studentName, onClose = { nav.popBackStack() })
            }
            composable<StudentRoute> {
                PlaceholderSpace(container.membershipStore, nav, logout)
            }
        }
    }

    // Lời mời chờ tới khi đã vào app; màn Xóa tài khoản đang gửi lệnh thì phải ở trên cùng để báo kết quả.
    val entry by nav.currentBackStackEntryAsState()
    val inside = activeMembership.loaded && !deleting &&
        entry?.destination?.let { !it.hasRoute<SplashRoute>() && !it.hasRoute<LoginRoute>() } == true
    invite?.takeIf { inside }?.let { i ->
        val connected = i.connected
        if (connected == null) InviteDialog(container.invites, i, email, emailFailed, onRetryEmail = { emailTry++ })
        LaunchedEffect(connected) {
            if (connected == null) return@LaunchedEffect
            container.childAdded.value = connected
            container.invites.close()
            nav.resetTo(ParentRoute)
        }
    }

    unsynced?.let { prompt ->
        LogoutDialog(prompt, onStay = { unsynced = null }) {
            unsynced = null
            scope.launch { forceLogout() }
        }
    }
}

/** Một hộp cho cả hai loại dữ liệu sẽ mất khi đăng xuất. */
@Composable
internal fun LogoutDialog(prompt: UnsyncedPrompt, onStay: () -> Unit, onLogout: () -> Unit) {
    val count = prompt.count
    val attempts = prompt.attempts
    val title = when {
        count == null -> stringResource(R.string.logout_unsynced_unknown_title)
        attempts == 0 -> stringResource(R.string.logout_unsynced_title, count)
        count == 0 -> stringResource(R.string.logout_attempts_title, attempts)
        else -> stringResource(R.string.logout_both_title)
    }
    val body = listOfNotNull(
        when {
            count == null || attempts == 0 -> stringResource(R.string.logout_unsynced_body)
            count > 0 -> stringResource(R.string.logout_both_body, count)
            else -> null
        },
        if (attempts > 0) stringResource(R.string.logout_attempts_body) else null,
        // Không đọc được thì có thể cũng còn lần ghi thu.
        if (attempts > 0 || count == null) stringResource(R.string.logout_attempts_check) else null,
    )
    DhDialog(onStay, buttons = { DhDialogButtons(stringResource(R.string.logout_unsynced_stay), onStay, stringResource(R.string.logout_unsynced_confirm), onLogout) }) {
        Text(title, Modifier.semantics { heading() }, style = TeachHubText.h3)
        body.forEach { Text(it, style = TeachHubText.body) }
    }
}

/**
 * Không gian học sinh ở trạng thái chưa có lời mời (US-0.10 AC3).
 * shortcut: chỉ có chip vai trò và đăng xuất; màn thật và bottom nav `Student` làm ở NA-12.
 */
@Composable
private fun PlaceholderSpace(store: MembershipStore, nav: NavHostController, logout: suspend () -> Unit) {
    RoleSpaceScaffold(
        store = store,
        onSwitched = { m -> nav.resetTo(spaceRoute(m.role)) },
        onAddRole = { nav.navigate(RolePickerRoute(adding = true)) },
    ) {
        Column(
            Modifier.fillMaxSize().padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.space_no_invite), style = MaterialTheme.typography.bodyLarge)
            AccountSection(onLogout = logout, onDelete = { nav.navigate(DeleteAccountRoute) { launchSingleTop = true } })
        }
    }
}

/**
 * [T10a]. Không launchSingleTop khi đi giữa hóa đơn cũ và hóa đơn thay thế: cùng đích nên sẽ giữ ViewModel của hóa đơn đang mở.
 * Hủy xong thì hóa đơn thay thế thế chỗ hóa đơn cũ; link sang hóa đơn nằm ngay dưới trong back stack thì quay về nó.
 */
internal fun NavGraphBuilder.teacherInvoice(
    nav: NavHostController,
    api: FeesApi,
    claimDone: MutableStateFlow<ClaimDone?>,
    payoutAdded: MutableStateFlow<Boolean> = MutableStateFlow(false),
    online: StateFlow<Boolean> = MutableStateFlow(true),
    onChanged: (InvoiceDto) -> Unit,
) {
    composable<TeacherInvoiceRoute> { entry ->
        val route = entry.toRoute<TeacherInvoiceRoute>()
        val vm = viewModel { TeacherInvoiceViewModel(api, route.invoiceId, route.replaced, online, onChanged) }
        // Chạm đúp, hoặc kết quả về khi đã rời màn: bỏ qua.
        val isTop = { nav.currentBackStackEntry?.id == entry.id }
        TeacherInvoiceScreen(
            vm,
            LocalTenantZone.current,
            onBack = { nav.popBackStack() },
            onReplaced = { id ->
                if (isTop()) nav.navigate(TeacherInvoiceRoute(id, replaced = true)) { popUpTo<TeacherInvoiceRoute> { inclusive = true } }
            },
            onOpenInvoice = { id ->
                val below = nav.previousBackStackEntry?.takeIf { it.destination.hasRoute<TeacherInvoiceRoute>() }
                when {
                    !isTop() -> Unit
                    below?.toRoute<TeacherInvoiceRoute>()?.invoiceId == id -> nav.popBackStack()
                    else -> nav.navigate(TeacherInvoiceRoute(id))
                }
            },
            onOpenDebt = { studentId, name -> if (isTop()) nav.openDebt(studentId, name) },
            onAddPayout = { if (isTop()) nav.navigate(PayoutRoute(adding = true)) },
            payoutAdded = payoutAdded,
            onOpenClaim = { if (isTop()) nav.navigate(TransferClaimRoute(route.invoiceId)) },
            claimDone = claimDone,
        )
    }
}

/** Đã mở từ T11d của học sinh này (có thể cách vài màn): quay về, không chồng thêm màn. */
private fun NavHostController.openDebt(studentId: String, name: String) {
    val open = runCatching { getBackStackEntry<StudentDebtRoute>() }.getOrNull()
    if (open?.toRoute<StudentDebtRoute>()?.studentId == studentId) popBackStack<StudentDebtRoute>(inclusive = false) else navigate(StudentDebtRoute(studentId, name))
}

/** [T11c]. Xử lý xong thì về màn trước, màn đó báo kết quả qua [claimDone]. */
internal fun NavGraphBuilder.transferClaim(
    nav: NavHostController,
    api: TransferClaimApi,
    images: ImageLoader,
    claimDone: MutableStateFlow<ClaimDone?>,
    onChanged: (InvoiceDto) -> Unit,
) {
    composable<TransferClaimRoute> { entry ->
        val route = entry.toRoute<TransferClaimRoute>()
        val zone = LocalTenantZone.current
        val closeReason = stringResource(R.string.transfer_close_reason)
        val vm = viewModel { TransferClaimViewModel(api, images, route.invoiceId, route.claimId, Clock.system(zone), closeReason) }
        val isTop = { nav.currentBackStackEntry?.id == entry.id }
        val close = rememberWhenTop(nav, entry) { nav.popBackStack() }
        TransferClaimScreen(
            vm,
            zone,
            onBack = { if (isTop()) nav.popBackStack() },
            onDone = { done ->
                vm.state.value.data?.invoice?.let(onChanged)
                claimDone.value = done
                close()
            },
            onOpenDebt = { studentId, name -> if (isTop()) nav.openDebt(studentId, name) },
        )
    }
}

/**
 * Chạm push khi đang ở một màn mở trên không gian giáo viên (hóa đơn, điểm danh…): mở màn Thông báo chồng lên.
 * [TeacherRoute] tự xử lý khi nó ở trên cùng (phải gắn chủ dữ liệu trước). Ngoài không gian giáo viên thì để [open] chờ.
 */
@Composable
internal fun PushTapEffect(nav: NavHostController, open: MutableStateFlow<Boolean>) {
    val waiting by open.collectAsState()
    val entry by nav.currentBackStackEntryAsState()
    LaunchedEffect(waiting, entry) {
        val top = entry?.destination
        if (!waiting || top == null || top.hasRoute<TeacherRoute>()) return@LaunchedEffect
        // Màn Xóa tài khoản dựa vào việc nó ở trên cùng để báo kết quả: chờ đóng rồi mở.
        if (top.hasRoute<DeleteAccountRoute>() || runCatching { nav.getBackStackEntry<TeacherRoute>() }.isFailure) return@LaunchedEffect
        open.value = false
        nav.navigate(NotificationsRoute) { launchSingleTop = true }
    }
}

/**
 * Hàm đóng màn [entry] khi nó xong việc (có thể muộn, sau lúc push mở màn Thông báo chồng lên): chỉ chạy [action] khi
 * màn ở trên cùng, đang bị che thì chờ tới lúc lên lại. Màn đã rời hẳn giao diện thì tự gọi lại từ state của nó.
 */
@Composable
internal fun rememberWhenTop(nav: NavHostController, entry: NavBackStackEntry, action: () -> Unit): () -> Unit {
    var asked by remember { mutableStateOf(false) }
    val top by nav.currentBackStackEntryAsState()
    LaunchedEffect(asked, top) {
        if (!asked || top?.id != entry.id) return@LaunchedEffect
        asked = false
        action()
    }
    return { asked = true }
}

/** [T03b] của giáo viên. [pushedId]: tin của push vừa chạm, tìm thấy ở trang đầu thì mở luôn màn đích. */
internal fun NavGraphBuilder.teacherNotifications(
    nav: NavHostController,
    api: NotificationsApi,
    pushedId: MutableStateFlow<String?>,
    claimDone: MutableStateFlow<ClaimDone?>,
) {
    composable<NotificationsRoute> { entry ->
        val zone = LocalTenantZone.current
        val vm = viewModel { NotificationsViewModel(api, zone) }
        val snackbar = remember { SnackbarHostState() }
        ClaimDoneEffect(claimDone, snackbar)
        val pushed by pushedId.collectAsState()
        LaunchedEffect(pushed) {
            pushed?.let(vm::openPushed)
            pushedId.value = null
        }
        NotificationsScreen(
            vm,
            zone,
            onBack = { nav.popBackStack() },
            onOpen = { n ->
                if (n.claim != null && nav.currentBackStackEntry?.id == entry.id) nav.navigate(TransferClaimRoute(n.claim.invoiceId, n.claim.claimId))
            },
            snackbar = snackbar,
        )
    }
}

internal fun NavGraphBuilder.inviteAll(nav: NavHostController, api: ClassesApi, online: StateFlow<Boolean>) {
    composable<InviteAllRoute> { entry ->
        val route = entry.toRoute<InviteAllRoute>()
        val vm = viewModel { InviteAllViewModel(api, route.classId, online = { online.value }) }
        InviteAllScreen(
            vm,
            route.className,
            online,
            onBack = rememberWhenTop(nav, entry) { nav.popBackStack() },
            onOpenStudent = { id -> nav.navigate(StudentProfileRoute(id)) { launchSingleTop = true } },
        )
    }
}

/** [T07] và form sửa [T07f]. */
internal fun NavGraphBuilder.studentProfile(nav: NavHostController, api: ClassesApi, online: StateFlow<Boolean>) {
    composable<StudentProfileRoute> { entry ->
        val sid = entry.toRoute<StudentProfileRoute>().studentId
        val vm = viewModel { StudentProfileViewModel(api, sid) }
        StudentProfileScreen(
            vm,
            online,
            onBack = { nav.popBackStack() },
            onOpenDebt = { name -> nav.navigate(StudentDebtRoute(sid, name)) { launchSingleTop = true } },
            // Tải xong mới mở: lúc đó có thể đã sang màn khác.
            onEdit = { if (nav.currentBackStackEntry?.id == entry.id) nav.navigate(StudentEditRoute) },
            onOpenFee = { id -> nav.navigate(FeeOverrideRoute(id)) { launchSingleTop = true } },
        )
    }
    feeOverride(nav, api, online)
    composable<StudentEditRoute> { entry ->
        val parent = remember(entry) { nav.getBackStackEntry<StudentProfileRoute>() }
        val sid = parent.toRoute<StudentProfileRoute>().studentId
        val profileVm = viewModel(parent) { StudentProfileViewModel(api, sid) }
        val profile = remember(entry) { profileVm.state.value.profile }
        var result by remember { mutableStateOf<EditResult?>(null) }
        val close = rememberWhenTop(nav, entry) {
            result?.let(profileVm::edited)
            nav.popBackStack()
        }
        if (profile == null) {
            // Hệ thống dựng lại app ngay ở form: nội dung đang nhập đã mất, về T07 tải lại.
            LaunchedEffect(Unit) { close() }
            return@composable
        }
        val vm = viewModel { StudentEditViewModel(api, profile) }
        StudentEditScreen(vm, online, onClose = close, onDone = {
            result = it
            close()
        })
    }
}

/** [T07e]. Luôn mở từ T07 nên trả kết quả thẳng cho ViewModel của T07. */
private fun NavGraphBuilder.feeOverride(nav: NavHostController, api: ClassesApi, online: StateFlow<Boolean>) {
    composable<FeeOverrideRoute> { entry ->
        val parent = remember(entry) { nav.getBackStackEntry<StudentProfileRoute>() }
        val sid = parent.toRoute<StudentProfileRoute>().studentId
        val profileVm = viewModel(parent) { StudentProfileViewModel(api, sid) }
        val vm = viewModel { FeeOverrideViewModel(api, sid, entry.toRoute<FeeOverrideRoute>().enrollmentId) }
        var result by remember { mutableStateOf<EditResult?>(null) }
        val close = rememberWhenTop(nav, entry) {
            result?.let(profileVm::edited)
            nav.popBackStack()
        }
        FeeOverrideScreen(vm, online, onClose = close, onDone = {
            result = it
            close()
        })
    }
}

/** [T11d]. Hóa đơn nằm ngay dưới trong back stack thì quay về nó, như [teacherInvoice]. */
internal fun NavGraphBuilder.studentDebt(
    nav: NavHostController,
    api: ReceivablesApi,
    claimDone: MutableStateFlow<ClaimDone?>,
    attempts: PaymentAttemptStore,
    owner: suspend () -> OutboxOwner?,
) {
    composable<StudentDebtRoute> { entry ->
        val route = entry.toRoute<StudentDebtRoute>()
        val zone = LocalTenantZone.current
        val vm = viewModel { StudentDebtViewModel(api, route.studentId, attempts, owner, Clock.system(zone)) }
        val isTop = { nav.currentBackStackEntry?.id == entry.id }
        StudentDebtScreen(
            vm,
            route.studentName,
            zone,
            onBack = { nav.popBackStack() },
            onOpenInvoice = { id ->
                val below = nav.previousBackStackEntry?.takeIf { it.destination.hasRoute<TeacherInvoiceRoute>() }
                when {
                    !isTop() -> Unit
                    below?.toRoute<TeacherInvoiceRoute>()?.invoiceId == id -> nav.popBackStack()
                    else -> nav.navigate(TeacherInvoiceRoute(id))
                }
            },
            onOpenClaim = { id -> if (isTop()) nav.navigate(TransferClaimRoute(id)) },
            claimDone = claimDone,
        )
    }
}

private fun NavHostController.resetTo(route: Any) = navigate(route) {
    popUpTo(graph.id) { inclusive = true }
}
