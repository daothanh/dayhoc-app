package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.STACKED_BUTTONS_FONT_SCALE
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

private val Live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** [T06i] Mời phụ huynh cả lớp (Figma V10–V13, V24): trước khi tạo, đang tạo, rồi chia sẻ từng link. */
@Composable
fun InviteAllScreen(
    viewModel: InviteAllViewModel,
    className: String,
    online: StateFlow<Boolean>,
    onBack: () -> Unit,
    onOpenStudent: (String) -> Unit,
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    val pending = unshared(s.links)
    var leaving by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = {
        when {
            s.busy -> viewModel.stop()
            pending.isNotEmpty() -> leaving = true
            else -> onBack()
        }
    }
    UnsavedChanges.Report(pending.isNotEmpty(), saving = s.progress != null, DiscardPrompt.Links)
    BackHandler(enabled = s.busy || pending.isNotEmpty()) { leave() }
    if (leaving && pending.isNotEmpty()) {
        DhConfirmDialog(
            stringResource(R.string.invite_all_leave_title, pending.size),
            stringResource(R.string.invite_all_leave_body, namesText(studentNames(pending))),
            stringResource(R.string.student_edit_leave_stay),
            { leaving = false },
            stringResource(R.string.student_edit_leave_confirm),
            {
                leaving = false
                onBack()
            },
        )
    }

    Scaffold(
        topBar = {
            DhAppBar(title = stringResource(R.string.invite_all_title), subtitle = className, onBack = leave, backDescription = stringResource(R.string.back))
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (!s.failed) BottomActions(s, pending.isEmpty(), hasNetwork, viewModel, leave) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            when {
                s.failed -> DhEmptyState(
                    title = stringResource(R.string.invite_all_load_failed),
                    description = null,
                    actionText = stringResource(R.string.retry),
                    onAction = viewModel::refresh,
                )
                s.plan == null -> repeat(5) { DhSkeletonRow() }
                else -> {
                    if (s.links.isNotEmpty()) Links(s, pending, hasNetwork, viewModel)
                    when {
                        s.batchRunning -> Unit
                        s.batchRun -> Invited(s.invitedElsewhere, hasNetwork && !s.busy, viewModel)
                        else -> Plan(s, hasNetwork, viewModel, onOpenStudent)
                    }
                }
            }
        }
    }
    val sharing = s.links.firstOrNull { it.who.guardianId == s.sharing }
    (sharing?.state as? LinkState.Ready)?.let { ready ->
        val who = sharing.who
        InviteShareSheet(
            ready.invite,
            onMessage = { m ->
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(m)
                }
            },
            onDismiss = viewModel::closeShare,
            title = stringResource(R.string.invite_all_share_title, who.guardianName, stringResource(guardianRelationRes(who.relation)), who.studentName),
            onShared = { viewModel.shared(who.guardianId, it) },
        )
    }
}

/** "A", "A và B", "A, B và C", "A, B và 3 em khác". */
@Composable
private fun namesText(names: List<String>): String = when {
    names.size <= 1 -> names.firstOrNull().orEmpty()
    names.size <= 3 -> stringResource(R.string.names_and, names.dropLast(1).joinToString(", "), names.last())
    else -> stringResource(R.string.invite_all_names_more, names[0], names[1], names.size - 2)
}

@Composable
private fun BottomActions(s: InviteAllUiState, allShared: Boolean, online: Boolean, vm: InviteAllViewModel, onLeave: () -> Unit) {
    val create = s.toCreate.size
    val batch = !s.batchRun && create > 0
    val retry = s.retryable.size
    val loading = s.plan == null
    if (!loading && !s.busy && !batch && s.links.isEmpty()) return
    val progress = s.progress
    DhBottomActionBar {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            when {
                progress != null -> {
                    val text = stringResource(R.string.invite_all_creating, (progress.done + 1).coerceAtMost(progress.total), progress.total)
                    DhPrimaryButton(text, {}, loading = true)
                }
                loading || batch || s.preparing || retry >= 2 -> {
                    if (!online) Text(stringResource(R.string.invite_all_offline), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (loading || batch || s.preparing) {
                        val text = if (loading) stringResource(R.string.invite_all_create_loading) else stringResource(R.string.invite_all_create, create)
                        DhPrimaryButton(text, vm::createAll, enabled = online && !loading, loading = s.preparing)
                    } else {
                        DhPrimaryButton(stringResource(R.string.invite_all_retry_n, retry), vm::retryAll, enabled = online)
                    }
                }
            }
            if (s.links.isNotEmpty() && !s.busy) {
                val done = stringResource(R.string.add_student_done)
                if (allShared && !batch && retry < 2) DhPrimaryButton(done, onLeave) else DhSecondaryButton(done, onLeave, Modifier.fillMaxWidth())
            }
        }
    }
}

/** Các dòng đã bấm tạo: V11 khi đang tạo cả lớp, V12 khi chia sẻ. */
@Composable
private fun Links(s: InviteAllUiState, pending: List<LinkRow>, online: Boolean, vm: InviteAllViewModel) {
    val ready = s.links.count { it.state is LinkState.Ready }
    val shared = s.links.count { (it.state as? LinkState.Ready)?.shared != null }
    if (s.batchRunning) {
        Text(stringResource(R.string.invite_all_keep_open), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (ready > shared) {
        DhInfoBanner(stringResource(R.string.invite_all_banner_title), stringResource(R.string.invite_all_banner_body), warning = true)
    } else if (ready > 0 && pending.isEmpty()) {
        DhInfoBanner(stringResource(R.string.invite_all_shared_all), null, Live)
    }
    DhSectionLabel(
        if (s.batchRunning || ready == 0) stringResource(R.string.invite_all_created, ready, s.links.size) else stringResource(R.string.invite_all_shared, shared, ready),
        Live,
    )
    DhListGroup {
        s.links.forEachIndexed { i, row ->
            if (i > 0) RowDivider()
            LinkRowView(row, sharable = !s.batchRunning, canCreate = online && !s.busy, vm)
        }
    }
}

@Composable
private fun LinkRowView(row: LinkRow, sharable: Boolean, canCreate: Boolean, vm: InviteAllViewModel) {
    val who = row.who
    val state = row.state
    val note = when (state) {
        LinkState.NotCreated -> stringResource(R.string.invite_all_not_created)
        LinkState.Failed -> stringResource(R.string.invite_all_failed)
        LinkState.Unsure -> stringResource(R.string.invite_all_unsure)
        LinkState.Activated -> stringResource(R.string.invite_all_activated)
        LinkState.ReadOnly -> stringResource(R.string.invite_all_read_only)
        LinkState.FamilyEnded -> stringResource(R.string.invite_family_ended, who.studentName)
        is LinkState.Ready -> if (state.shared == ShareWay.Copied && sharable) stringResource(R.string.invite_all_paste_first) else null
        else -> null
    }
    val chip = (state as? LinkState.Ready)?.shared?.takeIf { sharable }?.let {
        stringResource(if (it == ShareWay.Copied) R.string.invite_all_copied else R.string.invite_all_sent)
    }
    PersonRow(who.studentName, relationAndName(who), chip, note) {
        when {
            state == LinkState.Waiting -> DhChip(stringResource(R.string.invite_all_waiting), style = DhChipStyle.Dashed)
            state == LinkState.Creating -> DhChip(stringResource(R.string.invite_all_creating_one))
            state is LinkState.Ready && !sharable -> DhChip(stringResource(R.string.invite_all_ready), style = DhChipStyle.Success)
            state is LinkState.Ready && state.shared != null -> {
                val spoken = stringResource(R.string.invite_all_reshare_a11y, who.studentName)
                DhTextButton(stringResource(R.string.class_detail_resend), { vm.openShare(who.guardianId) }, Modifier.semantics { contentDescription = spoken })
            }
            state is LinkState.Ready -> SmallButton(R.string.invite_all_share, R.string.invite_all_share_a11y, who) { vm.openShare(who.guardianId) }
            sharable && state == LinkState.NotCreated -> SmallButton(R.string.invite_all_create_one, R.string.invite_all_create_one_a11y, who, canCreate) { vm.create(who) }
            sharable && canRetry(state) -> SmallButton(R.string.invite_all_retry, R.string.invite_all_retry_a11y, who, canCreate) { vm.create(who) }
        }
    }
}

@Composable
private fun SmallButton(text: Int, spoken: Int, who: Invitee, enabled: Boolean = true, onClick: () -> Unit) {
    val description = stringResource(spoken, who.studentName)
    DhSecondaryButton(stringResource(text), onClick, Modifier.semantics { contentDescription = description }, enabled = enabled, small = true)
}

@Composable
private fun relationAndName(who: Invitee) = stringResource(guardianRelationRes(who.relation)) + " · " + who.guardianName

/** V10. Khối rỗng thì ẩn. */
@Composable
private fun Plan(s: InviteAllUiState, online: Boolean, vm: InviteAllViewModel, onOpenStudent: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val plan = s.plan ?: return
    val toCreate = s.toCreate
    val invited = s.invited
    if (toCreate.isEmpty() && invited.isEmpty() && s.links.isEmpty()) {
        DhEmptyState(
            title = stringResource(R.string.invite_all_empty_title),
            description = stringResource(R.string.invite_all_empty_body),
            actionText = null,
            onAction = {},
        )
    }
    if (toCreate.isNotEmpty()) {
        Text(stringResource(R.string.invite_all_intro), style = TeachHubText.body, color = muted)
        DhSectionLabel(stringResource(R.string.invite_all_to_create, toCreate.size))
        DhListGroup {
            toCreate.forEachIndexed { i, who ->
                if (i > 0) RowDivider()
                PersonRow(who.studentName, relationAndName(who)) {
                    val expired = who.state == InviteState.Expired
                    DhChip(
                        stringResource(if (expired) R.string.student_invite_expired else R.string.student_invite_not_invited),
                        style = if (expired) DhChipStyle.Warning else DhChipStyle.Outline,
                    )
                }
            }
        }
    }
    Invited(invited, online && !s.busy, vm)
    if (plan.activated > 0 && (toCreate.isNotEmpty() || invited.isNotEmpty())) {
        Text(stringResource(R.string.invite_all_activated_count, plan.activated), style = TeachHubText.caption, color = muted)
    }
    if (plan.noGuardian.isNotEmpty()) {
        DhSectionLabel(stringResource(R.string.invite_all_no_guardian, plan.noGuardian.size))
        DhListGroup {
            plan.noGuardian.forEach { (id, name) ->
                DhListRow(
                    name,
                    subtitle = stringResource(R.string.invite_all_no_guardian_sub),
                    onClick = { if (!s.busy) onOpenStudent(id) },
                    leading = { DhAvatar(name) },
                    trailing = { DhChevron() },
                )
            }
        }
    }
}

/** Đang giữ link còn hạn: chỉ tạo lại khi bấm từng người. */
@Composable
private fun Invited(invited: List<Invitee>, canCreate: Boolean, vm: InviteAllViewModel) {
    if (invited.isEmpty()) return
    DhSectionLabel(stringResource(R.string.invite_all_invited, invited.size))
    DhListGroup {
        invited.forEachIndexed { i, who ->
            if (i > 0) RowDivider()
            val days = who.invitedDaysAgo?.toInt() ?: 0
            val since = if (days > 0) stringResource(R.string.invite_all_invited_days, days) else stringResource(R.string.invite_all_invited_today)
            PersonRow(who.studentName, stringResource(guardianRelationRes(who.relation)) + " · " + since) {
                SmallButton(R.string.invite_all_renew, R.string.invite_all_renew_a11y, who, canCreate) { vm.create(who) }
            }
        }
    }
    Text(stringResource(R.string.invite_all_renew_note), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RowDivider() = HorizontalDivider(Modifier.padding(horizontal = Dimens.spacingControl), color = MaterialTheme.colorScheme.surfaceContainerLow)

/** Dòng một phụ huynh: [chip] và [note] dưới phụ đề; chữ lớn thì [trailing] xuống dưới cùng. */
@Composable
private fun PersonRow(title: String, subtitle: String, chip: String? = null, note: String? = null, trailing: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val stacked = LocalDensity.current.fontScale >= STACKED_BUTTONS_FONT_SCALE
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Dimens.spacingContent, vertical = Dimens.spacingControl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        DhAvatar(title)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = TeachHubText.body, color = colors.onSurface)
            Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant)
            if (chip != null) DhChip(chip, style = DhChipStyle.Success)
            if (note != null) Text(note, style = TeachHubText.caption, color = colors.onSurfaceVariant)
            if (stacked) trailing()
        }
        if (!stacked) trailing()
    }
}
