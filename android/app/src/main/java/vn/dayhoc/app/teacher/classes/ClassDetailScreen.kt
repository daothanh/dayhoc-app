package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.today.formatVnd

/**
 * [T06] Chi tiết lớp (Figma D07, I16): App Bar Detail + "Sửa", thẻ tóm tắt, tab Học sinh | Bài tập | Cài đặt (dính khi cuộn).
 * Tab Học sinh: tìm (bỏ dấu), lọc "PH chưa kích hoạt", mời / gửi lại link phụ huynh qua bảng chia sẻ của hệ thống.
 * Tab Cài đặt: [ClassSettingsTab].
 * shortcut: tab Bài tập và chạm dòng học sinh ([T07]) báo "đang hoàn thiện". Làm khi có các màn đó.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ClassDetailScreen(
    viewModel: ClassDetailViewModel,
    notice: MutableStateFlow<ClassFormDone?>,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    /** `true` = mở bộ chọn liên hệ ngay khi vào. */
    onAddStudent: (fromContacts: Boolean) -> Unit,
    onImport: () -> Unit,
    /** Lưu trữ từ tab Cài đặt xong. */
    onArchived: () -> Unit,
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var addSheet by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf<ParentNotice?>(null) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
    var reminderSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(s.archived) { if (s.archived) onArchived() }
    val scope = rememberCoroutineScope()
    val comingSoonText = stringResource(R.string.coming_soon)
    val onComingSoon: () -> Unit = {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(comingSoonText)
        }
    }

    // Quay lại từ form sửa: tải lại thông tin lớp.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val saved by notice.collectAsStateWithLifecycle()
    val savedText = stringResource(R.string.class_form_done_saved)
    LaunchedEffect(saved) {
        if (saved == ClassFormDone.Saved) {
            // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
            snackbar.showSnackbar(savedText)
            notice.value = null
        }
    }
    val snackText = s.snack?.let { it.text ?: it.res?.let { r -> stringResource(r) } }
    LaunchedEffect(s.snack) {
        if (snackText != null) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }

    val d = s.detail
    Scaffold(
        topBar = {
            DhAppBar(
                title = d?.name,
                subtitle = d?.let { classInfo(it) },
                onBack = onBack,
                backDescription = stringResource(R.string.back),
                trailing = { if (d != null) DhTextButton(stringResource(R.string.class_detail_edit), onEdit) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (d != null && tab == 0) {
                DhBottomActionBar { DhPrimaryButton("+ " + stringResource(R.string.class_detail_add_student), { addSheet = true }) }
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
                d == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> PullToRefreshBox(s.refreshing, viewModel::refresh, Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dimens.spacingPage)) {
                        item { SummaryCard(d, s.rows.size) }
                        stickyHeader { Tabs(tab) { tab = it } }
                        if (tab == 0) {
                            studentsTab(s, viewModel, onComingSoon) { addSheet = true }
                        } else if (tab == 2) {
                            item {
                                ClassSettingsTab(
                                    d,
                                    onEdit = onEdit,
                                    onNotice = viewModel::setNotice,
                                    onPreview = { preview = it },
                                    onAbsenceRule = viewModel::setAbsenceRule,
                                    onReminder = { reminderSheet = true },
                                    onWeeklyDigest = viewModel::setWeeklyDigest,
                                    onArchive = { confirmArchive = true },
                                )
                            }
                        } else {
                            item {
                                Text(
                                    stringResource(R.string.space_coming),
                                    style = TeachHubText.body,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(Dimens.spacingPage),
                                )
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
    val previewing = preview
    if (previewing != null && d != null) {
        NoticePreviewSheet(
            previewing,
            on = d.notificationSettings.isOn(previewing),
            onToggle = { viewModel.setNotice(previewing, it) },
            onDismiss = { preview = null },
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
        ArchiveDialog(d.name, onDismiss = { confirmArchive = false }) {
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

@Composable
private fun classInfo(d: ClassDetailDto): String = stringResource(
    R.string.classes_info,
    d.subject,
    d.grade,
    stringResource(if (d.mode == "online") R.string.classes_mode_online else R.string.classes_mode_offline),
)

@Composable
private fun SummaryCard(d: ClassDetailDto, enrolled: Int) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.padding(Dimens.spacingPage)) {
        DhCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                Text(
                    scheduleLine(d.scheduleRules) ?: stringResource(R.string.class_detail_no_schedule),
                    style = TeachHubText.bodyBold,
                    modifier = Modifier.weight(1f),
                )
                val cap = d.capacity
                val size = if (cap != null) stringResource(R.string.classes_size_of, enrolled, cap) else stringResource(R.string.classes_size, enrolled)
                DhChip(size, style = if (cap != null && enrolled >= cap) DhChipStyle.Warning else DhChipStyle.Outline)
            }
            Text(feeLine(d), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun feeLine(d: ClassDetailDto): String {
    val f = feeSummary(d) ?: return stringResource(R.string.class_detail_fee_none)
    val amount = formatVnd(f.amount)
    return when (f.type) {
        FeeTypes.MONTHLY -> stringResource(R.string.class_detail_fee_monthly, amount)
        FeeTypes.COURSE -> stringResource(R.string.class_detail_fee_course, amount, f.installments)
        else -> stringResource(R.string.class_detail_fee_per_session, amount) + " · " + stringResource(
            when {
                f.excused && f.unexcused -> R.string.class_detail_rule_all
                f.excused -> R.string.class_detail_rule_excused
                f.unexcused -> R.string.class_detail_rule_unexcused
                else -> R.string.class_detail_rule_none
            },
        )
    }
}

/** Tab gạch chân (Figma D07 C): cao 44, mục chọn đậm + gạch 2. Nền màn để dính lên đầu khi cuộn. */
@Composable
private fun Tabs(selected: Int, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val labels = listOf(R.string.class_detail_tab_students, R.string.class_detail_tab_homework, R.string.class_detail_tab_settings)
    Column(Modifier.fillMaxWidth().background(colors.background).padding(horizontal = Dimens.spacingPage)) {
        Row {
            labels.forEachIndexed { i, res ->
                val on = i == selected
                Column(
                    Modifier.weight(1f).heightIn(min = 44.dp).clickable(role = Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        stringResource(res),
                        style = TeachHubText.body.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Normal),
                        color = if (on) colors.onSurface else colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) colors.onSurface else colors.background))
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

private fun LazyListScope.studentsTab(s: ClassDetailUiState, vm: ClassDetailViewModel, onComingSoon: () -> Unit, onAdd: () -> Unit) {
    if (s.rows.isEmpty()) {
        item {
            DhEmptyState(
                title = stringResource(R.string.class_detail_empty_title),
                description = stringResource(R.string.class_detail_empty_body),
                actionText = "+ " + stringResource(R.string.class_detail_add_student),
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
                FilterPill(stringResource(R.string.class_detail_filter_all, s.rows.size), !s.notActivatedOnly) { vm.setNotActivatedOnly(false) }
                FilterPill(stringResource(R.string.class_detail_filter_not_activated, s.notActivatedCount), s.notActivatedOnly) {
                    vm.setNotActivatedOnly(true)
                }
            }
        }
    }
    val rows = s.visible
    if (rows.isEmpty()) {
        item {
            Text(
                stringResource(R.string.class_detail_no_result, s.query.trim()),
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Dimens.spacingPage),
            )
        }
    }
    items(rows, key = { it.id }) { r -> StudentRowView(r, r.id in s.inviting, { vm.invite(r) }, onComingSoon) }
}

/** Chip lọc (Figma D07 E): chọn = nền primary; không chọn = nền surface viền mảnh. */
@Composable
private fun FilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        color = if (selected) colors.primary else colors.surface,
        border = if (selected) null else BorderStroke(1.5.dp, colors.outlineVariant),
        modifier = Modifier.clip(shape).clickable(role = Role.Tab, onClick = onClick),
    ) {
        Text(
            text,
            style = TeachHubText.label,
            color = if (selected) colors.onPrimary else colors.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun StudentRowView(r: StudentRow, inviting: Boolean, onInvite: () -> Unit, onOpen: () -> Unit) {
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
                inviting -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                r.state == InviteState.Activated -> DhChip(stringResource(R.string.class_detail_chip_activated), style = DhChipStyle.Success)
                r.state == InviteState.Invited -> DhChip(stringResource(R.string.class_detail_chip_invited))
                else -> DhSecondaryButton(
                    stringResource(if (r.state == InviteState.Expired) R.string.class_detail_resend else R.string.class_detail_invite),
                    onInvite,
                    small = true,
                )
            }
        }
        HorizontalDivider(color = colors.surfaceContainerLow, modifier = Modifier.padding(horizontal = Dimens.spacingPage))
    }
}
