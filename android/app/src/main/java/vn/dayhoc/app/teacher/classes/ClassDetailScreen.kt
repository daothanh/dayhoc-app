package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhTabs
import vn.dayhoc.app.teacher.grades.GradeBookLoad
import vn.dayhoc.app.teacher.grades.GradeBookViewModel
import vn.dayhoc.app.teacher.grades.GradeItemDto
import vn.dayhoc.app.teacher.grades.gradeBook
import vn.dayhoc.app.teacher.settings.QuietHoursDto

private const val TAB_STUDENTS = 0
private const val TAB_GRADES = 1
private const val TAB_SETTINGS = 2

/**
 * [T06] Chi tiết lớp (Figma D07, I16): App Bar Detail, thẻ tóm tắt (chạm mở tab Cài đặt), tab Học sinh | Điểm | Cài đặt (dính khi cuộn).
 * Tab Học sinh: tìm (bỏ dấu), lọc "PH chưa kích hoạt", mời / gửi lại link phụ huynh qua bảng chia sẻ của hệ thống.
 * Tab Cài đặt: [ClassSettingsTab].
 * Tab Điểm: [gradeBook] ([T20], Figma G01–G03).
 * Chạm dòng học sinh mở hồ sơ học sinh ([T07], [onOpenStudent]).
 * Lớp chỉ đọc (`readOnly`, Figma D35, I22): banner "Xem gói", chip "Chỉ xem", khóa thêm/mời học sinh và mọi chỗ sửa trừ lưu trữ.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ClassDetailScreen(
    viewModel: ClassDetailViewModel,
    grades: GradeBookViewModel,
    online: StateFlow<Boolean>,
    notice: MutableStateFlow<ClassFormDone?>,
    onBack: () -> Unit,
    /** Mở màn sửa một khối của lớp (J02, J03, J05). */
    onEdit: (ClassSection) -> Unit,
    /** `true` = mở bộ chọn liên hệ ngay khi vào. */
    onAddStudent: (fromContacts: Boolean) -> Unit,
    onImport: () -> Unit,
    /** Lưu trữ từ tab Cài đặt xong. */
    onArchived: () -> Unit,
    /** Mở hồ sơ học sinh ([T07]). */
    onOpenStudent: (String) -> Unit,
    /** Mở màn Thông báo cho phụ huynh ([T06i], Figma I18). */
    onNotices: () -> Unit,
    /** Mời phụ huynh cả lớp ([InviteAllScreen]). */
    onInviteAll: (className: String) -> Unit,
    onOpenPlan: () -> Unit,
    /** Mở form thêm đầu điểm ([T20a]). */
    onAddGrade: (className: String) -> Unit,
    /** Mở màn nhập điểm ([T20b]); [noParents]: chưa em nào có phụ huynh kết nối. */
    onOpenGrade: (className: String, item: GradeItemDto, noParents: Boolean) -> Unit,
) {
    val g by grades.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val s by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(TAB_STUDENTS) }
    var addSheet by rememberSaveable { mutableStateOf(false) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
    var reminderSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(s.archived) { if (s.archived) onArchived() }

    // Quay lại từ form sửa: tải lại thông tin lớp.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val saved by notice.collectAsStateWithLifecycle()
    val savedText = stringResource(
        when (saved) {
            ClassFormDone.Created -> R.string.class_form_done_created
            ClassFormDone.CreatedWithPro -> R.string.plan_saved_class
            else -> R.string.class_form_done_saved
        },
    )
    LaunchedEffect(saved) {
        if (saved != null && saved != ClassFormDone.Archived) {
            // Xóa trước để rời màn rồi quay lại không hiện lần hai; hiện trong scope của màn vì xóa đổi khóa và hủy effect này.
            notice.value = null
            scope.launch { snackbar.showSnackbar(savedText) }
        }
    }
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    SnackEffect(g.snack, snackbar, grades::snackShown)
    GradeBookLoad(grades, visible = tab == TAB_GRADES, hasNetwork)
    WarningDialog(viewModel.warning)
    LaunchedEffect(s.editInfo) {
        if (!s.editInfo) return@LaunchedEffect
        viewModel.editInfoShown()
        onEdit(ClassSection.Info)
    }

    val d = s.detail
    val gradesOffline = !hasNetwork || g.offline
    val refresh = {
        viewModel.refresh()
        if (tab == TAB_GRADES) grades.refresh()
    }
    LaunchedEffect(tab, d?.id) { if (tab == TAB_SETTINGS && d != null) viewModel.settingsShown() }
    val res = LocalResources.current
    val str: Str = { id, args -> res.getString(id, *args.toTypedArray()) }
    Scaffold(
        topBar = {
            DhAppBar(
                title = d?.name,
                subtitle = d?.let { infoLine(it, withCapacity = false, str) },
                onBack = onBack,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (d != null && tab == TAB_STUDENTS) {
                DhBottomActionBar {
                    DhPrimaryButton("+ " + stringResource(R.string.class_detail_add_student), { addSheet = true }, enabled = editable(d))
                }
            } else if (d != null && tab == TAB_GRADES) {
                DhBottomActionBar {
                    if (gradesOffline && editable(d)) {
                        Text(
                            stringResource(R.string.grades_add_offline),
                            Modifier.fillMaxWidth().padding(bottom = Dimens.spacingControl),
                            style = TeachHubText.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    DhPrimaryButton("+ " + stringResource(R.string.grades_add), { onAddGrade(d.name) }, enabled = editable(d) && !gradesOffline)
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                s.failed -> DhEmptyState(
                    title = stringResource(R.string.today_load_failed),
                    description = null,
                    actionText = stringResource(R.string.today_retry),
                    onAction = viewModel::refresh,
                    modifier = Modifier.align(Alignment.Center),
                )
                d == null -> DhSpinner(Modifier.align(Alignment.Center))
                else -> PullToRefreshBox(s.refreshing, refresh, Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dimens.spacingPage)) {
                        item { SummaryCard(d, s.rows.size, feeLine(d, withType = false, str)) { tab = TAB_SETTINGS } }
                        if (d.readOnly) {
                            item {
                                DhInfoBanner(
                                    title = stringResource(R.string.class_read_only_title),
                                    description = stringResource(R.string.class_read_only_body),
                                    modifier = Modifier.padding(start = Dimens.spacingPage, end = Dimens.spacingPage, bottom = Dimens.spacingPage),
                                    actionText = stringResource(R.string.plan_open),
                                    onAction = onOpenPlan,
                                    actionDescription = stringResource(R.string.plan_open_description),
                                    warning = true,
                                )
                            }
                        }
                        stickyHeader {
                            DhTabs(
                                listOf(R.string.class_detail_tab_students, R.string.class_detail_tab_grades, R.string.class_detail_tab_settings).map { stringResource(it) },
                                tab,
                                { tab = it },
                            )
                        }
                        if (tab == TAB_STUDENTS) {
                            studentsTab(s, viewModel, editable(d), onOpenStudent, { onInviteAll(d.name) }) { addSheet = true }
                        } else if (tab == TAB_SETTINGS) {
                            item {
                                ClassSettingsTab(
                                    d,
                                    archiving = s.archiving,
                                    editable = editable(d),
                                    onEdit = onEdit,
                                    onNotices = onNotices,
                                    onReminder = { reminderSheet = true },
                                    onWeeklyDigest = viewModel::setWeeklyDigest,
                                    onArchive = { confirmArchive = true },
                                )
                            }
                        } else {
                            gradeBook(g, gradesOffline, editable(d), grades::refresh) { item ->
                                onOpenGrade(d.name, item, s.rows.isNotEmpty() && s.rows.none { it.state == InviteState.Activated })
                            }
                        }
                    }
                }
            }
        }
    }
    s.share?.let { invite ->
        InviteShareSheet(
            invite,
            onMessage = { m ->
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(m)
                }
            },
            onDismiss = viewModel::shareShown,
        )
    }
    if (reminderSheet && d != null) {
        ReminderSheet(
            d.reminderMinutes,
            onSave = {
                reminderSheet = false
                viewModel.setReminder(it)
            },
            onDismiss = { reminderSheet = false },
        )
    }
    if (confirmArchive && d != null) {
        ArchiveDialog(d.name, s.archiveReopens && !d.readOnly, onDismiss = { confirmArchive = false }) {
            confirmArchive = false
            viewModel.archive()
        }
    }
    if (addSheet) {
        AddStudentSheet(
            onManual = {
                addSheet = false
                onAddStudent(false)
            },
            onContacts = {
                addSheet = false
                onAddStudent(true)
            },
            onExcel = {
                addSheet = false
                onImport()
            },
            onDismiss = { addSheet = false },
        )
    }
}

/** Snackbar từ ViewModel: hiện rồi báo đã hiện; snack mới thay snack đang hiện. */
@Composable
internal fun SnackEffect(snack: Snack?, host: SnackbarHostState, onShown: () -> Unit) {
    val text = snack?.let { it.text ?: it.res?.let { r -> stringResource(r, *it.args.toTypedArray()) } }
    LaunchedEffect(snack) {
        if (text != null) {
            host.currentSnackbarData?.dismiss()
            host.showSnackbar(text)
            onShown()
        }
    }
}

/**
 * [T06i] Màn Thông báo cho phụ huynh (Figma I18–I20), mở từ tab Cài đặt. Dùng chung [ClassDetailViewModel] với chi tiết lớp
 * (cùng back stack entry) để công tắc, PATCH tuần tự và trả về khi lỗi giống hệt; lỗi PATCH báo snackbar ngay trên màn này.
 */
@Composable
fun ParentNoticesScreen(viewModel: ClassDetailViewModel, quiet: QuietHoursDto?, onBack: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    val d = s.detail
    Scaffold(
        topBar = { DhAppBar(title = stringResource(R.string.class_settings_notify), subtitle = d?.name, onBack = onBack, backDescription = stringResource(R.string.back)) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (d == null) {
                DhSpinner(Modifier.align(Alignment.Center))
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) { ParentNoticesContent(d, quiet, viewModel::setNotice) }
            }
        }
    }
}

/** Thẻ tóm tắt D07: lịch, sĩ số, học phí; chạm mở tab Cài đặt (nơi sửa lịch, học phí). */
@Composable
private fun SummaryCard(d: ClassDetailDto, enrolled: Int, fee: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.padding(Dimens.spacingPage)) {
        DhCard(onClick = onClick, onClickLabel = stringResource(R.string.class_detail_open_settings)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                Text(
                    scheduleLine(d.scheduleRules) ?: stringResource(R.string.class_detail_no_schedule),
                    style = TeachHubText.bodyBold,
                    modifier = Modifier.weight(1f),
                )
                val cap = d.capacity
                val size = if (cap != null) stringResource(R.string.classes_size_of, enrolled, cap) else stringResource(R.string.classes_size, enrolled)
                when {
                    d.readOnly -> DhChip(stringResource(R.string.class_read_only_chip), style = DhChipStyle.Dashed)
                    else -> DhChip(size, style = if (cap != null && enrolled >= cap) DhChipStyle.Warning else DhChipStyle.Outline)
                }
                DhChevron()
            }
            Text(fee, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
    }
}

private fun LazyListScope.studentsTab(
    s: ClassDetailUiState,
    vm: ClassDetailViewModel,
    editable: Boolean,
    onOpenStudent: (String) -> Unit,
    onInviteAll: () -> Unit,
    onAdd: () -> Unit,
) {
    if (s.rows.isEmpty()) {
        item {
            DhEmptyState(
                title = stringResource(R.string.class_detail_empty_title),
                description = stringResource(R.string.class_detail_empty_body),
                actionText = if (editable) "+ " + stringResource(R.string.class_detail_add_student) else null,
                onAction = onAdd,
                illustration = DhIllustrationType.Notebook,
            )
        }
        return
    }
    item {
        Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            DhTextField(
                value = s.query,
                onValueChange = vm::setQuery,
                label = null,
                placeholder = stringResource(R.string.class_detail_search),
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                DhFilterPill(stringResource(R.string.class_detail_filter_all, s.rows.size), !s.notActivatedOnly) { vm.setNotActivatedOnly(false) }
                DhFilterPill(stringResource(R.string.class_detail_filter_not_activated, s.notActivatedCount), s.notActivatedOnly) {
                    vm.setNotActivatedOnly(true)
                }
            }
            if (s.inviteAllCount > 0) {
                DhListGroup {
                    DhListRow(
                        stringResource(R.string.invite_all_entry),
                        subtitle = stringResource(R.string.invite_all_entry_sub, s.inviteAllCount),
                        onClick = onInviteAll,
                        trailing = { DhChevron() },
                    )
                }
            }
        }
    }
    val rows = s.visible
    if (rows.isEmpty()) {
        item {
            Text(
                if (s.query.isBlank()) stringResource(R.string.class_detail_all_activated) else stringResource(R.string.class_detail_no_result, s.query.trim()),
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Dimens.spacingPage),
            )
        }
    }
    items(rows, key = { it.id }) { r -> StudentRowView(r, r.id in s.inviting, editable, { vm.invite(r) }, { onOpenStudent(r.id) }) }
}

@Composable
private fun StudentRowView(r: StudentRow, inviting: Boolean, editable: Boolean, onInvite: () -> Unit, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = when (r.state) {
        InviteState.Activated -> stringResource(R.string.class_detail_ph_activated)
        InviteState.Invited -> r.invitedDaysAgo?.takeIf { it > 0 }
            ?.let { stringResource(R.string.class_detail_ph_invited_days, it.toInt()) }
            ?: stringResource(R.string.class_detail_ph_invited_today)
        InviteState.NotInvited -> stringResource(R.string.class_detail_ph_not_invited)
        InviteState.Expired -> stringResource(R.string.class_detail_ph_expired)
    }
    val subtitle = if (r.customFee) status + " · " + stringResource(R.string.class_detail_custom_fee) else status
    Column(Modifier.background(colors.surface).clickable(onClick = onOpen)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Dimens.spacingPage, vertical = Dimens.spacingControl),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            DhAvatar(r.name)
            Column(Modifier.weight(1f)) {
                Text(r.name, style = TeachHubText.body, maxLines = 1)
                Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant, maxLines = 1)
            }
            when {
                r.paused -> DhChip(stringResource(R.string.class_detail_chip_paused), style = DhChipStyle.Dashed)
                inviting -> DhSpinner(small = true)
                r.state == InviteState.Activated -> DhChip(stringResource(R.string.class_detail_chip_activated), style = DhChipStyle.Success)
                r.state == InviteState.Invited -> DhChip(stringResource(R.string.class_detail_chip_invited))
                else -> DhSecondaryButton(
                    stringResource(if (r.state == InviteState.Expired) R.string.class_detail_resend else R.string.class_detail_invite),
                    onInvite,
                    enabled = editable,
                    small = true,
                )
            }
        }
        HorizontalDivider(color = colors.surfaceContainerLow, modifier = Modifier.padding(horizontal = Dimens.spacingPage))
    }
}
