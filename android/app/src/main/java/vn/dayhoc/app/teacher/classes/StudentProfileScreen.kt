package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

/**
 * [T07] Hồ sơ học sinh (Figma D14, US-1.4, US-1.7): header, phụ huynh (trạng thái mời + Mời/Gửi lại),
 * học phí, công tắc nhắc nợ và công nợ, lớp đang học, lịch sử trạng thái. "Sửa" mở form [T07f].
 * shortcut: [T07a] đổi trạng thái học và card Chuyên cần chờ backend bổ sung API.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentProfileScreen(
    viewModel: StudentProfileViewModel,
    online: StateFlow<Boolean>,
    onBack: () -> Unit,
    /** Công nợ của học sinh (T11d). */
    onOpenDebt: (name: String) -> Unit,
    /** Hồ sơ vừa tải lại: mở form sửa. */
    onEdit: () -> Unit,
    /** Học phí riêng của một ghi danh ([T07e]). */
    onOpenFee: (enrollmentId: String) -> Unit,
) {
    var openClass by rememberSaveable { mutableStateOf<String?>(null) }
    val hasNetwork by online.collectAsStateWithLifecycle()
    val s by viewModel.state.collectAsStateWithLifecycle()
    // Quay về từ T11d: số nợ có thể đã đổi.
    LaunchedEffect(Unit) { viewModel.refresh() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val now = remember { Instant.now() }
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    LaunchedEffect(s.editReady) {
        if (s.editReady) {
            viewModel.editOpened()
            onEdit()
        }
    }

    val p = s.profile
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.student_profile_title),
                onBack = onBack,
                backDescription = stringResource(R.string.back),
                trailing = {
                    if (s.opening) {
                        DhSpinner(Modifier.padding(end = Dimens.spacingContent), small = true)
                    } else if (p != null && canEditProfile(p)) {
                        DhTextButton(stringResource(R.string.student_edit), viewModel::openEdit, enabled = !s.busy)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.student_not_found),
                    description = null,
                    actionText = null,
                    onAction = {},
                    modifier = Modifier.align(Alignment.Center),
                )
                s.failed -> DhEmptyState(
                    title = stringResource(R.string.today_load_failed),
                    description = null,
                    actionText = stringResource(R.string.today_retry),
                    onAction = viewModel::refresh,
                    modifier = Modifier.align(Alignment.Center),
                )
                p == null -> DhSpinner(Modifier.align(Alignment.Center))
                else -> PullToRefreshBox(s.refreshing, viewModel::refresh, Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = Dimens.spacingPage),
                        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                    ) {
                        item { Header(p) }
                        item { GuardiansCard(p.guardians, s.invitingGuardianId, enabled = !s.busy, now, viewModel::invite) }
                        item { FeeCard(p, s, hasNetwork, viewModel) { onOpenDebt(p.fullName) } }
                        item { ClassesCard(p.enrollments, enabled = !s.busy) { openClass = it.enrollmentId } }
                        item { HistoryCard(p.statusHistory) }
                    }
                }
            }
        }
    }
    p?.enrollments?.firstOrNull { it.enrollmentId == openClass }?.let { e ->
        ClassActionsSheet(p.fullName, e, onDismiss = { openClass = null }, onFee = {
            openClass = null
            onOpenFee(e.enrollmentId)
        })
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
}

@Composable
private fun Header(p: StudentProfileDto) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Dimens.spacingPage),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        DhAvatar(p.fullName, size = 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
            Text(p.fullName, style = TeachHubText.h1)
            val schoolLine = listOfNotNull(p.schoolClass?.takeIf { it.isNotBlank() }, p.school?.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (schoolLine.isNotEmpty()) Text(schoolLine, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        DhChip(stringResource(studentStatusRes(p.status)), style = statusChipStyle(p.status))
    }
}

private fun statusChipStyle(status: String) = when (status) {
    "paused" -> DhChipStyle.Dashed
    "left" -> DhChipStyle.Outline
    else -> DhChipStyle.Success
}

@Composable
private fun GuardiansCard(guardians: List<GuardianDto>, invitingId: String?, enabled: Boolean, now: Instant, onInvite: (GuardianDto) -> Unit) {
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_guardians))
        if (guardians.isEmpty()) {
            Text(stringResource(R.string.student_no_guardian), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            guardians.forEachIndexed { i, g ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                GuardianRow(g, inviting = g.id == invitingId, enabled = enabled, now = now, onInvite = { onInvite(g) })
            }
        }
    }
}

@Composable
private fun GuardianRow(g: GuardianDto, inviting: Boolean, enabled: Boolean, now: Instant, onInvite: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
                Text(g.fullName, style = TeachHubText.bodyBold)
                val sub = listOfNotNull(stringResource(guardianRelationRes(g.relation)), g.phone?.takeIf { it.isNotBlank() }).joinToString(" · ")
                Text(sub, style = TeachHubText.caption, color = colors.onSurfaceVariant)
            }
            val (chipText, chipStyle) = inviteChip(g, now)
            DhChip(chipText, style = chipStyle)
        }
        if (inviting) {
            DhSpinner(small = true)
        } else {
            when (g.inviteStatus) {
                "activated" -> Unit
                "not_invited" -> DhPrimaryButton(stringResource(R.string.student_invite_action), onInvite, enabled = enabled, fullWidth = false, small = true)
                "expired" -> DhSecondaryButton(stringResource(R.string.student_resend_action), onInvite, enabled = enabled, small = true)
                else -> DhTextButton(stringResource(R.string.student_resend_action), onInvite, enabled = enabled)
            }
        }
    }
}

@Composable
internal fun inviteChip(g: GuardianDto, now: Instant): Pair<String, DhChipStyle> = when (g.inviteStatus) {
    "activated" -> stringResource(R.string.student_invite_activated) to DhChipStyle.Success
    "expired" -> stringResource(R.string.student_invite_expired) to DhChipStyle.Warning
    "invited" -> {
        val days = invitedDaysAgo(g, now)
        val text = if (days != null && days > 0) stringResource(R.string.student_invite_invited_days, days.toInt()) else stringResource(R.string.student_invite_invited_today)
        text to DhChipStyle.Dashed
    }
    else -> stringResource(R.string.student_invite_not_invited) to DhChipStyle.Outline
}

@Composable
private fun FeeCard(p: StudentProfileDto, s: StudentProfileUiState, online: Boolean, vm: StudentProfileViewModel, onOpenDebt: () -> Unit) {
    val r = p.receivables
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_fee))
        DunningRow(p, s, online, vm)
        DebtLine(r.outstandingAmount, onOpenDebt)
    }
}

/** Công tắc nhắc nợ của cả em (Figma V05): cả hàng là một nút, đổi xong mới kết luận theo server. */
@Composable
private fun DunningRow(p: StudentProfileDto, s: StudentProfileUiState, online: Boolean, vm: StudentProfileViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val on = dunningOn(p)
    val title = stringResource(R.string.debt_auto_dunning)
    if (p.receivables.enrollments.isEmpty()) {
        InfoRow(title, stringResource(if (on) R.string.debt_auto_dunning_on else R.string.debt_auto_dunning_off))
        Text(stringResource(R.string.student_dunning_no_class), style = TeachHubText.caption, color = muted)
        return
    }
    val enabled = online && !s.busy && s.dunningProblem !is DunningProblem.Unknown
    val spoken = stringResource(R.string.student_dunning_a11y, p.fullName)
    val spokenState = stringResource(if (on) R.string.student_dunning_state_on else R.string.student_dunning_state_off)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(on, enabled = enabled, role = Role.Switch) { vm.setDunning(it) }
            .semantics {
                contentDescription = spoken
                stateDescription = spokenState
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TeachHubText.body)
            Text(stringResource(R.string.student_dunning_sub, p.fullName), style = TeachHubText.caption, color = muted)
        }
        if (s.dunningSending) DhSpinner(small = true) else DhSwitch(on, null, enabled = enabled)
    }
    if (p.receivables.tenantDunningEnabled == false) {
        Text(stringResource(R.string.student_dunning_tenant_off), style = TeachHubText.caption, color = muted)
    }
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (val problem = s.dunningProblem) {
        null -> Unit
        is DunningProblem.Unknown -> DhInfoBanner(
            stringResource(R.string.student_dunning_unknown), null, live,
            actionText = stringResource(R.string.student_dunning_reload), onAction = vm::refresh, warning = true, actionEnabled = !s.refreshing,
        )
        is DunningProblem.Partial -> {
            val classes = problem.left.joinToString(", ") { it.className }
            DhInfoBanner(
                stringResource(if (problem.on) R.string.student_dunning_partial_on_title else R.string.student_dunning_partial_off_title),
                if (problem.on) stringResource(R.string.student_dunning_partial_on_body, classes) else stringResource(R.string.student_dunning_partial_off_body, classes, p.fullName),
                live,
                actionText = stringResource(R.string.retry), onAction = { vm.setDunning(problem.on, problem.left) }, warning = true, actionEnabled = online && !s.busy,
            )
        }
    }
}

/** Mở T11d, kể cả khi số nợ là 0 (để xem lại khoản đã thu). */
@Composable
private fun DebtLine(amount: Long, onOpen: () -> Unit) {
    val spoken = stringResource(R.string.student_outstanding_a11y, formatVnd(amount).removeSuffix(" đ"))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.student_outstanding), style = TeachHubText.body)
            Text(stringResource(R.string.student_outstanding_sub), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(formatVnd(amount), style = TeachHubText.bodyBold)
        DhChevron()
    }
}

@Composable
private fun ClassesCard(enrollments: List<StudentProfileEnrollmentDto>, enabled: Boolean, onOpen: (StudentProfileEnrollmentDto) -> Unit) {
    val current = enrollments.filter { it.leftOn == null }
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_classes))
        if (current.isEmpty()) {
            Text(stringResource(R.string.student_no_classes), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            current.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ClassRow(e, onClick = if (canEditFee(e)) ({ if (enabled) onOpen(e) }) else null)
            }
        }
    }
}

/** Lớp đang học kèm học phí đang áp dụng (W01, B6); [onClick] `null` = chưa có việc gì làm được ở lớp này. */
@Composable
private fun ClassRow(e: StudentProfileEnrollmentDto, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        Column(Modifier.weight(1f)) {
            Text(e.className, style = TeachHubText.body)
            Text(feeText(e, rememberStr()), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onClick != null) DhChevron()
    }
}

@Composable
internal fun rememberStr(): Str {
    val res = LocalResources.current
    return { id, args -> res.getString(id, *args.toTypedArray()) }
}

/** [T07g] Việc của em ở một lớp (W02). Chuyển lớp, rời lớp chờ server. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClassActionsSheet(studentName: String, e: StudentProfileEnrollmentDto, onFee: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(e.className, onDismiss)
            Text(
                stringResource(R.string.class_actions_since, studentName, formatDay(e.joinedOn)),
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DhListGroup {
                DhListRow(
                    stringResource(R.string.fee_override_row),
                    subtitle = feeText(e, rememberStr(), short = true),
                    onClick = onFee,
                    trailing = { DhChevron() },
                )
            }
        }
    }
}

@Composable
private fun HistoryCard(history: List<StudentStatusChangeDto>) {
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_history))
        if (history.isEmpty()) {
            Text(stringResource(R.string.student_no_history), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            history.forEach {
                Text(
                    stringResource(
                        R.string.student_history_line,
                        stringResource(studentStatusRes(it.fromStatus)),
                        stringResource(studentStatusRes(it.toStatus)),
                        formatDay(it.changedAt, LocalTenantZone.current),
                    ),
                    style = TeachHubText.body,
                )
            }
        }
    }
}

@Composable
private fun CardBox(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Box(Modifier.padding(horizontal = Dimens.spacingPage)) {
        DhCard(content = content)
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = TeachHubText.body)
        Text(value, style = TeachHubText.bodyBold, color = valueColor)
    }
}
