package vn.dayhoc.app.teacher.classes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import vn.dayhoc.app.teacher.attendance.PendingAttendance
import vn.dayhoc.app.teacher.attendance.WaitingSession
import vn.dayhoc.app.teacher.grades.GradeBookViewModel
import vn.dayhoc.app.teacher.plan.FakePlanApi
import vn.dayhoc.app.teacher.plan.PlanApi
import vn.dayhoc.app.teacher.plan.PlanScreen
import vn.dayhoc.app.teacher.plan.PlanViewModel
import vn.dayhoc.app.teacher.plan.plan
import vn.dayhoc.app.teacher.settings.QuietHoursDto
import vn.dayhoc.app.core.designsystem.TeachHubTheme

/*
 * Khung chung cho test E2E quản lý lớp. AppRoot cần AppContainer thật (Retrofit, Room, push), nên test dựng một NavHost
 * nhỏ nối các màn thật y như AppRoot (danh sách → chi tiết → màn sửa / thông báo phụ huynh), chạy trên [FakeClassesApi].
 */

internal const val TIMEOUT_MS = 10_000L
internal const val CLASS_ID = "c1"
internal val TODAY: LocalDate = LocalDate.of(2026, 12, 20)

internal fun classDetail(
    readOnly: Boolean = false,
    firstAttendedOn: String? = null,
) = ClassDetailDto(
    id = CLASS_ID,
    name = "Toán 9A",
    subject = "Toán",
    grade = 9,
    mode = "offline",
    location = "12 Lê Lợi",
    capacity = 20,
    startDate = "2026-12-01",
    feeType = "per_session",
    feeAmount = 200_000,
    scheduleRules = listOf(ClassRuleDto(1, "17:30", 90)),
    firstAttendedOn = firstAttendedOn,
    readOnly = readOnly,
    readOnlyReason = if (readOnly) "plan_limit" else null,
)

internal fun roster() = RosterDto(
    listOf(
        RosterItemDto("s1", "Nguyễn Văn An", "active", "activated", listOf(RosterGuardianDto("g1", "Phụ huynh An", "activated"))),
        RosterItemDto("s2", "Trần Thị Bình", "active", "not_invited", listOf(RosterGuardianDto("g2", "Phụ huynh Bình", "not_invited"))),
    ),
)

internal fun fakeApi(detail: ClassDetailDto = classDetail()) = FakeClassesApi().apply {
    this.detail = detail
    roster = roster()
    page = { status ->
        if (status == "active") {
            ClassPageDto(listOf(ClassDto(CLASS_ID, detail.name, detail.subject, detail.grade, detail.mode, detail.capacity, 2, detail.scheduleRules)), 1)
        } else {
            ClassPageDto(emptyList(), 0)
        }
    }
}

/** Chờ tới khi có node mang đúng [text] (cây đã gộp, gồm cả dialog và bottom sheet). */
internal fun ComposeContentTestRule.waitForText(text: String, substring: Boolean = false) = waitFor(hasText(text, substring = substring))

internal fun ComposeContentTestRule.waitFor(matcher: SemanticsMatcher) =
    waitUntil(TIMEOUT_MS) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

internal fun ComposeContentTestRule.waitGone(text: String) =
    waitUntil(TIMEOUT_MS) { onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }

/** NavHost thu nhỏ của AppRoot cho các màn lớp. [onFormVm] cho test cầm ViewModel của màn sửa đang mở. */
@Composable
internal fun ClassesHarness(
    api: FakeClassesApi,
    start: String,
    notice: MutableStateFlow<ClassFormDone?>,
    onArchived: () -> Unit = {},
    onFormVm: (ClassFormViewModel) -> Unit = {},
    online: MutableStateFlow<Boolean> = MutableStateFlow(true),
    planApi: PlanApi = FakePlanApi(),
) = TeachHubTheme {
    val nav = rememberNavController()
    NavHost(nav, startDestination = start) {
        composable("list") {
            val vm = viewModel { ClassesViewModel(api) }
            LaunchedEffect(Unit) { vm.refresh() }
            val s by vm.state.collectAsStateWithLifecycle()
            ClassesContent(s, vm::refresh, onOpenClass = { nav.navigate("detail") }, onOpenArchived = {}, onCreate = {})
        }
        composable("detail") {
            val vm = viewModel { ClassDetailViewModel(api, CLASS_ID) }
            ClassDetailScreen(
                vm,
                // Tab Điểm có test riêng ở GradeItemsFlowTest.
                grades = viewModel { GradeBookViewModel(unused(), CLASS_ID, unused(), { null }) },
                online = online,
                notice = notice,
                onBack = { nav.popBackStack() },
                onEdit = { section -> nav.navigate("form/${section.name}") },
                onAddStudent = {},
                onImport = {},
                onArchived = onArchived,
                onOpenStudent = {},
                onNotices = { nav.navigate("notices") },
                onInviteAll = { nav.navigate("invites") },
                onOpenPlan = { nav.navigate("plan") },
                onAddGrade = {},
                onOpenGrade = { _, _, _ -> },
            )
        }
        composable("plan") {
            PlanScreen(viewModel { PlanViewModel(plan(planApi), ZoneId.of("Asia/Ho_Chi_Minh")) }, onBack = { nav.popBackStack() })
        }
        composable("invites") {
            val vm = viewModel { InviteAllViewModel(api, CLASS_ID, { online.value }) }
            InviteAllScreen(vm, "Toán 9A", online, onBack = { nav.popBackStack() }, onOpenStudent = {})
        }
        composable("notices") { entry ->
            // Như AppRoot: dùng chung ViewModel của chi tiết lớp nằm dưới trong back stack.
            val parent = remember(entry) { nav.getBackStackEntry("detail") }
            val vm = viewModel(parent) { ClassDetailViewModel(api, CLASS_ID) }
            ParentNoticesScreen(vm, QuietHoursDto("22:00", "06:30"), onBack = { nav.popBackStack() })
        }
        composable("form/{section}") { entry ->
            val section = ClassSection.valueOf(entry.arguments!!.getString("section")!!)
            val vm = viewModel { ClassFormViewModel(api, plan(), CLASS_ID, section) { TODAY } }
            LaunchedEffect(vm) { onFormVm(vm) }
            ClassFormScreen(vm, onClose = { nav.popBackStack() }, onDone = { done ->
                notice.value = done
                nav.popBackStack()
            })
        }
    }
}

/** Máy không còn điểm danh chờ gửi. */
internal object NoPendingAttendance : PendingAttendance {
    override suspend fun of(studentId: String) = emptyList<WaitingSession>()
    override suspend fun send() = Unit
    override suspend fun discard(sessionIds: Set<String>) = Unit
}

private inline fun <reified T> unused(): T =
    java.lang.reflect.Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("Không được gọi ${method.name}") } as T
