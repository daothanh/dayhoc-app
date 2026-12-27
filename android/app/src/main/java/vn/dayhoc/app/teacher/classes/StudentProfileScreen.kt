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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

/**
 * [T07] Hồ sơ học sinh (Figma D14, US-1.4, US-1.7): header, phụ huynh (trạng thái mời + Mời/Gửi lại),
 * học phí, công tắc nhắc nợ và công nợ, lớp đang học, lịch sử trạng thái. "Sửa" mở form [T07f].
 * Đổi trạng thái học ở sheet [T07a], rời một lớp ở [T07g]; có lịch chờ thì hủy ở banner.
 * shortcut: card Chuyên cần chờ backend bổ sung API.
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
    /** Form đổi trạng thái [T07h], [T07i]; [kind] theo [ChangeKind], `enrollmentId` khi rời một lớp. */
    onChangeStatus: (kind: String, enrollmentId: String?) -> Unit,
) {
    var openClass by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var cancelling by rememberSaveable { mutableStateOf(false) }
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

    val str = rememberStr()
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
                        statusBanner(p, str)?.let { b ->
                            item {
                                DhInfoBanner(
                                    b.title, b.body, Modifier.padding(horizontal = Dimens.spacingPage),
                                    actionText = b.action?.let { stringResource(if (it == BannerAction.Cancel) R.string.change_cancel else R.string.status_return) },
                                    onAction = { if (b.action == BannerAction.Cancel) cancelling = true else onChangeStatus(ChangeKind.RETURN, null) },
                                    warning = b.warning,
                                    actionEnabled = !s.busy && hasNetwork,
                                )
                            }
                        }
                        item { GuardiansCard(p.guardians, s.invitingGuardianId, enabled = !s.busy, inviteLocked = s.inviteLocked, now, viewModel::invite) }
                        item { FeeCard(p, s, hasNetwork, viewModel) { onOpenDebt(p.fullName) } }
                        if (p.status == "left" && p.changes != null) {
                            if (p.pastEnrollments.isNotEmpty()) item { PastClassesCard(p.pastEnrollments) }
                        } else {
                            item { ClassesCard(p, enabled = !s.busy) { openClass = it.enrollmentId } }
                        }
                        if (canChangeStatus(p) && p.status != "left") item { StatusCard(p, enabled = !s.busy) { choosing = true } }
                        item { HistoryCard(p) }
                    }
                }
            }
        }
    }
    p?.enrollments?.firstOrNull { it.enrollmentId == openClass }?.let { e ->
        ClassActionsSheet(p, e, onDismiss = { openClass = null }, onFee = {
            openClass = null
            onOpenFee(e.enrollmentId)
        }, onChange = { kind ->
            openClass = null
            onChangeStatus(kind, e.enrollmentId.takeIf { kind != ChangeKind.LEAVE })
        })
    }
    if (choosing && p != null) {
        StatusSheet(p, onDismiss = { choosing = false }) { kind ->
            choosing = false
            onChangeStatus(kind, null)
        }
    }
    val pending = p?.pendingChange
    if (cancelling && pending != null) {
        val (title, body) = cancelText(p, pending, str)
        DhConfirmDialog(
            title, body, stringResource(R.string.change_review), { cancelling = false }, stringResource(R.string.change_cancel),
            {
                cancelling = false
                viewModel.cancelChange()
            },
        )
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
    "paused", "left" -> DhChipStyle.Dashed
    else -> DhChipStyle.Success
}

@Composable
private fun GuardiansCard(
    guardians: List<GuardianDto>,
    invitingId: String?,
    enabled: Boolean,
    inviteLocked: Boolean,
    now: Instant,
    onInvite: (GuardianDto) -> Unit,
) {
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_guardians))
        if (guardians.isEmpty()) {
            Text(stringResource(R.string.student_no_guardian), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            guardians.forEachIndexed { i, g ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                GuardianRow(g, inviting = g.id == invitingId, enabled = enabled && !inviteLocked, inviteLocked = inviteLocked, now = now, onInvite = { onInvite(g) })
            }
        }
    }
}

@Composable
private fun GuardianRow(g: GuardianDto, inviting: Boolean, enabled: Boolean, inviteLocked: Boolean, now: Instant, onInvite: () -> Unit) {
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
        } else if (g.inviteStatus != "activated") {
            when (g.inviteStatus) {
                "not_invited" -> DhPrimaryButton(stringResource(R.string.student_invite_action), onInvite, enabled = enabled, fullWidth = false, small = true)
                "expired" -> DhSecondaryButton(stringResource(R.string.student_resend_action), onInvite, enabled = enabled, small = true)
                else -> DhTextButton(stringResource(R.string.student_resend_action), onInvite, enabled = enabled)
            }
            if (inviteLocked) Text(stringResource(R.string.invite_all_read_only), style = TeachHubText.caption, color = colors.onSurfaceVariant)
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
        StudentDunningRow(r, s.dunning, online, vm::setDunning, vm::refresh, locked = s.busy, reloading = s.refreshing, lockedUntil = transferDate(p))
        DebtLine(r.outstandingAmount, enabled = !s.opening, onOpenDebt)
    }
}

/** Mở T11d, kể cả khi số nợ là 0 (để xem lại khoản đã thu). */
@Composable
private fun DebtLine(amount: Long, enabled: Boolean, onOpen: () -> Unit) {
    val spoken = stringResource(R.string.student_outstanding_a11y, formatVnd(amount).removeSuffix(" đ"))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled, role = Role.Button, onClick = onOpen)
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
private fun ClassesCard(p: StudentProfileDto, enabled: Boolean, onOpen: (StudentProfileEnrollmentDto) -> Unit) {
    val current = currentEnrollments(p)
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_classes))
        if (current.isEmpty()) {
            Text(stringResource(R.string.student_no_classes), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            current.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ClassRow(p, e, onClick = if (canEditFee(e) || canChangeStatus(p)) ({ if (enabled) onOpen(e) }) else null)
            }
        }
    }
}

/** Lớp đang học kèm học phí đang áp dụng (W01, B6), hoặc ngày học cuối khi có lịch chờ; [onClick] `null` = chưa có việc gì làm được ở lớp này. */
@Composable
private fun ClassRow(p: StudentProfileDto, e: StudentProfileEnrollmentDto, onClick: (() -> Unit)?) {
    val str = rememberStr()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        Column(Modifier.weight(1f)) {
            Text(e.className, style = TeachHubText.body)
            Text(classRowNote(p, e, str) ?: feeText(e, str), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onClick != null) DhChevron()
    }
}

/** Em đã nghỉ (W13). */
@Composable
private fun PastClassesCard(past: List<PastEnrollmentDto>) = CardBox {
    DhSectionLabel(stringResource(R.string.student_section_past_classes))
    past.map { it.className }.distinct().forEach { Text(it, style = TeachHubText.body) }
}

/** Mở [T07a]. Có lịch chờ hoặc đã nghỉ hẳn thì banner lo việc này. */
@Composable
private fun StatusCard(p: StudentProfileDto, enabled: Boolean, onOpen: () -> Unit) = CardBox {
    DhSectionLabel(stringResource(R.string.status_section))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(studentStatusRes(p.status)), style = TeachHubText.body)
            Text(
                stringResource(if (p.status == "paused") R.string.status_paused_sub else R.string.status_active_sub),
                style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DhChevron()
    }
}

/** [T07a] (W06). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatusSheet(p: StudentProfileDto, onDismiss: () -> Unit, onPick: (kind: String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(stringResource(R.string.status_sheet_title, p.fullName), onDismiss)
            DhListGroup {
                if (p.status == "paused") {
                    val classes = currentEnrollments(p).joinToString { it.className }.ifEmpty { null }
                    DhListRow(
                        stringResource(R.string.status_return), subtitle = classes?.let { stringResource(R.string.status_return_sub, it) },
                        onClick = { onPick(ChangeKind.RETURN) }, trailing = { DhChevron() },
                    )
                } else {
                    DhListRow(stringResource(R.string.status_pause), subtitle = stringResource(R.string.status_pause_sub), onClick = { onPick(ChangeKind.PAUSE) }, trailing = { DhChevron() })
                }
                DhListRow(stringResource(R.string.status_leave), subtitle = stringResource(R.string.status_leave_sub), onClick = { onPick(ChangeKind.LEAVE) }, trailing = { DhChevron() })
            }
            Text(stringResource(R.string.status_sheet_note), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun rememberStr(): Str {
    val res = LocalResources.current
    return { id, args -> res.getString(id, *args.toTypedArray()) }
}

/** [T07g] Việc của em ở một lớp (W02). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClassActionsSheet(p: StudentProfileDto, e: StudentProfileEnrollmentDto, onFee: () -> Unit, onChange: (kind: String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(e.className, onDismiss)
            Text(
                stringResource(R.string.class_actions_since, p.fullName, formatDay(e.joinedOn)),
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DhListGroup {
                if (canEditFee(e)) {
                    val transferOn = transferDate(p)
                    DhListRow(
                        stringResource(R.string.fee_override_row),
                        subtitle = if (transferOn == null) feeText(e, rememberStr(), short = true) else stringResource(R.string.class_locked_transfer, dayMonth(transferOn)),
                        onClick = onFee.takeIf { transferOn == null },
                        trailing = if (transferOn == null) ({ DhChevron() }) else null,
                    )
                }
                if (canChangeStatus(p)) {
                    if (p.status == "paused" || changeAllowed(p, ChangeKind.TRANSFER, e.enrollmentId)) {
                        val paused = p.status == "paused"
                        DhListRow(
                            stringResource(R.string.class_transfer),
                            subtitle = if (paused) stringResource(R.string.class_transfer_paused) else stringResource(R.string.class_transfer_sub, e.className),
                            onClick = { onChange(ChangeKind.TRANSFER) }.takeIf { !paused },
                            trailing = if (paused) null else ({ DhChevron() }),
                        )
                    }
                    val others = currentEnrollments(p).filter { it.enrollmentId != e.enrollmentId }
                    DhListRow(
                        stringResource(if (others.isEmpty()) R.string.status_leave else R.string.class_leave),
                        subtitle = if (others.isEmpty()) stringResource(R.string.class_leave_only) else stringResource(R.string.class_leave_sub, others.joinToString { it.className }),
                        onClick = { onChange(if (others.isEmpty()) ChangeKind.LEAVE else ChangeKind.LEAVE_CLASS) },
                        trailing = { DhChevron() },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(p: StudentProfileDto) {
    val zone = LocalTenantZone.current
    val str = rememberStr()
    // Server cũ chỉ có lần đổi trạng thái đã xảy ra.
    val lines = p.changes?.map { historyLine(it, p.pendingChange?.id, zone, str) } ?: p.statusHistory.map {
        stringResource(R.string.student_history_line, stringResource(studentStatusRes(it.fromStatus)), stringResource(studentStatusRes(it.toStatus)), formatDay(it.changedAt, zone)) to ""
    }
    CardBox {
        DhSectionLabel(stringResource(R.string.student_section_history))
        if (lines.isEmpty()) {
            Text(stringResource(R.string.student_no_history), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        lines.forEach { (title, sub) ->
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(title, style = TeachHubText.body)
                if (sub.isNotEmpty()) Text(sub, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
