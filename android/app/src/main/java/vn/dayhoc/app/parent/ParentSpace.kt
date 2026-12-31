package vn.dayhoc.app.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhAppBarChip
import vn.dayhoc.app.core.designsystem.DhBottomNav
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhCheckbox
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhNavItem
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.LocalSuccessColor
import vn.dayhoc.app.core.designsystem.LocalWarningColor
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.notifications.GradeRef
import vn.dayhoc.app.core.notifications.NotificationItem
import vn.dayhoc.app.core.notifications.NotificationTarget
import vn.dayhoc.app.core.notifications.NotificationsList
import vn.dayhoc.app.core.notifications.NotificationsViewModel
import vn.dayhoc.app.core.notifications.notificationRole
import vn.dayhoc.app.core.push.PushTap
import vn.dayhoc.app.core.session.AccountSection
import vn.dayhoc.app.core.session.AccountTextButtons
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.RoleSpaceScaffold
import vn.dayhoc.app.core.session.Roles

/**
 * Không gian phụ huynh: Bottom Nav `Parent` Con · Lịch · Học phí · Thông báo. Tab Con, Học phí (P03) và Thông báo chạy; Lịch
 * `Disabled` như P05 tới khi có màn (#47). Tab Thông báo có huy hiệu số chưa đọc. Chưa đồng ý điều khoản thì hiện P01a thay cho nội dung, ẩn Bottom Nav.
 * Đăng xuất, Xóa tài khoản: khối "Tài khoản" ở cuối tab Con (không gian phụ huynh không có tab Thêm).
 */
@Composable
fun ParentSpace(
    vm: ParentViewModel,
    store: MembershipStore,
    onSwitched: (MembershipDto) -> Unit,
    onAddRole: () -> Unit,
    onLogout: suspend () -> Unit,
    onDeleteAccount: () -> Unit,
    /** Mở P04 cho con đang xem. */
    onReportAbsence: (FamilyStudentDto) -> Unit,
    notifications: NotificationsViewModel,
    /** `PushManager.tap`: mở tin ở tab Thông báo rồi đặt lại `null`. Push của giáo viên thì để gốc điều hướng đổi vai trò. */
    pushTap: MutableStateFlow<PushTap?> = MutableStateFlow(null),
    /** `PushManager.bellRefresh`: có push lúc app đang mở thì tải lại cho huy hiệu. */
    bellRefresh: Flow<Unit> = emptyFlow(),
    /** Tab Học phí (P03). */
    invoices: InvoicesViewModel,
    /** Khối Điểm ở tab Con; P20 dùng chung. */
    grades: FamilyGradesViewModel,
    online: StateFlow<Boolean> = MutableStateFlow(true),
    /** Mở P20: chạm lớp ở khối Điểm, hoặc tin "có điểm mới" (có `itemId`). */
    onOpenGrades: (FamilyStudentDto, GradeRef) -> Unit = { _, _ -> },
    /** Mở chi tiết hóa đơn: chạm thẻ ở tab Học phí. */
    onOpenInvoice: (String) -> Unit = {},
    /** Mở hóa đơn của thông báo; không còn xem được thì gọi [ParentViewModel.invoiceGone]. */
    onOpenNotifiedInvoice: (NotificationTarget.Invoice) -> Unit = {},
    /** Dán link ở P05a: mở thẻ lời mời với mã trong link ([InviteFlow]). */
    onInviteLink: (String) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val notif by notifications.state.collectAsStateWithLifecycle()
    val scores by grades.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(TAB_CHILD) }
    // Chờ biết đã đồng ý điều khoản; rồi tải một lần cho huy hiệu và tải lại mỗi lần mở tab Thông báo.
    val canLoad = state.phase == ParentPhase.Ready || state.phase == ParentPhase.Failed
    LaunchedEffect(tab) { if (tab != TAB_NOTIFICATIONS) notifications.forgetPushed() }
    val tapped by pushTap.collectAsStateWithLifecycle()
    LaunchedEffect(tapped, canLoad) {
        val tap = tapped?.takeIf { canLoad && notificationRole(it.type) != Roles.TEACHER } ?: return@LaunchedEffect
        pushTap.value = null
        tab = TAB_NOTIFICATIONS
        notifications.openPushed(tap.id)
    }
    val openTarget: (NotificationItem) -> Unit = { n ->
        when (val to = n.target) {
            is NotificationTarget.Invoice -> onOpenNotifiedInvoice(to)
            is NotificationTarget.Child -> {
                tab = TAB_CHILD
                vm.openChild(to)
            }
            // Màn của giáo viên: server lọc theo vai trò nên không tới đây.
            else -> Unit
        }
    }
    LaunchedEffect(notif.open) {
        val item = notif.open ?: return@LaunchedEffect
        notifications.opened()
        openTarget(item)
    }
    LaunchedEffect(canLoad, tab) { if (canLoad && (tab == TAB_NOTIFICATIONS || !notif.loaded)) notifications.refresh() }
    LaunchedEffect(tab) { if (tab == TAB_CHILD) vm.refreshChildren() }
    LaunchedEffect(hasNetwork) { if (hasNetwork && state.offline) vm.reconnected() }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(state.phase, state.selectedId, tab, hasNetwork) {
        val id = state.selectedId?.takeIf { state.phase == ParentPhase.Ready && tab == TAB_CHILD } ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { grades.show(id) }
    }
    LaunchedEffect(state.openGrade) {
        val ref = state.openGrade ?: return@LaunchedEffect
        vm.gradeOpened()
        // Đã sang tab khác trong lúc chờ thì thôi.
        val child = state.selected?.takeIf { tab == TAB_CHILD } ?: return@LaunchedEffect
        // Tải lại trước khi mở: bản đang có trong bộ nhớ cũ hơn tin, chưa có điểm này không có nghĩa là đã xóa.
        grades.show(child.id)
        onOpenGrades(child, ref)
    }
    // Em đang lọc ở tab Học phí vừa bị gỡ: chip của em biến mất, bỏ lọc kẻo kẹt ở danh sách không gỡ được.
    LaunchedEffect(state.phase, state.children) { if (state.phase == ParentPhase.Ready) invoices.select(invoiceFilter(invoices.state.value.studentId, state.children)) }
    LaunchedEffect(canLoad) { if (canLoad) bellRefresh.collect { notifications.refresh() } }
    // Tab Học phí tải lại mỗi lần mở (trạng thái hóa đơn đổi khi giáo viên ghi thu).
    LaunchedEffect(canLoad, tab) { if (canLoad && tab == TAB_FEES) invoices.refresh() }
    // Quay lại từ P04 (gửi xong, hoặc đóng vì CONSENT_REQUIRED) hoặc từ nền: tải lại báo vắng và số chưa đọc.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshAbsences()
        vm.refreshChildren()
        if (canLoad) notifications.refresh()
        if (canLoad && tab == TAB_FEES) invoices.refresh()
    }
    val snackbar = remember { SnackbarHostState() }
    val noticeText = state.notice?.let { stringResource(if (it == AbsenceError.Generic || it == AbsenceError.Network) R.string.absence_cancel_failed else errorRes(it)) }
    LaunchedEffect(state.notice) {
        if (noticeText == null) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(noticeText)
        vm.noticeShown()
    }
    val addedText = state.added?.let { stringResource(R.string.parent_invite_added, it) }
    LaunchedEffect(state.added) {
        if (addedText == null) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(addedText)
        vm.addedShown()
    }
    val goneText = when (val gone = state.gone) {
        is Gone.Child -> gone.name?.let { stringResource(R.string.notif_child_gone, it) } ?: stringResource(R.string.notif_child_gone_unknown)
        is Gone.Invoice -> stringResource(R.string.notif_invoice_gone)
        Gone.Grade -> stringResource(R.string.parent_grades_gone)
        null -> null
    }
    LaunchedEffect(state.gone) {
        val gone = state.gone ?: return@LaunchedEffect
        if (gone is Gone.Invoice) {
            tab = TAB_FEES
            invoices.select(invoiceFilter(gone.studentId, state.children))
        }
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(goneText.orEmpty())
        vm.goneShown()
    }
    val items = listOf(
        DhNavItem(stringResource(R.string.nav_child), R.drawable.ic_person, R.drawable.ic_person),
        DhNavItem(stringResource(R.string.nav_schedule), R.drawable.ic_nav_calendar, R.drawable.ic_nav_calendar_bold, enabled = false),
        DhNavItem(stringResource(R.string.nav_fees), R.drawable.ic_nav_wallet, R.drawable.ic_nav_wallet_bold),
        DhNavItem(stringResource(R.string.nav_notifications), R.drawable.ic_bell, R.drawable.ic_bell, badge = notif.unreadCount),
    )
    val consent = state.phase == ParentPhase.Consent
    // Mất mạng mà chưa tải được con (Figma M23): tab Con nói ngay trong nội dung, không thêm banner.
    val noData = state.phase == ParentPhase.Failed && state.offline
    val canReadAll = tab == TAB_NOTIFICATIONS && !consent && (notif.items.any { it.unread } || notif.hiddenUnreadIds.isNotEmpty())
    RoleSpaceScaffold(
        store,
        onSwitched,
        onAddRole,
        title = if (consent) null else items[tab].label,
        // "Đọc hết" như màn của giáo viên: gửi cả tin loại lạ chưa đọc để huy hiệu về đúng số server.
        actions = {
            if (noData && tab == TAB_CHILD) DhAppBarChip(stringResource(R.string.today_sync_offline), R.drawable.ic_wifi_off)
            if (canReadAll) DhTextButton(stringResource(R.string.notif_read_all), notifications::markAllRead)
        },
    ) {
        if (consent) {
            ConsentContent(state.termsVersion, state.accepting, state.consentError, vm::accept) { AccountTextButtons(onLogout, onDeleteAccount) }
            return@RoleSpaceScaffold
        }
        if (tab == TAB_NOTIFICATIONS) {
            Column(Modifier.fillMaxSize()) {
                if (state.offline || notif.offline) DhOfflineBanner(stringResource(R.string.parent_offline_title), stringResource(R.string.parent_offline_body))
                NotificationsList(
                    notifications,
                    vm.zone,
                    Modifier.weight(1f),
                    bottomPadding = DhBottomNavHeight,
                    emptyBody = stringResource(R.string.notif_parent_empty_body),
                    onOpen = openTarget,
                )
            }
        } else if (tab == TAB_FEES) {
            val fees by invoices.state.collectAsStateWithLifecycle()
            Column(Modifier.fillMaxSize()) {
                if (state.offline || fees.offline) DhOfflineBanner(stringResource(R.string.parent_offline_title), stringResource(R.string.parent_offline_body))
                InvoicesList(invoices, state.children, vm.zone, onOpenInvoice, Modifier.weight(1f), bottomPadding = DhBottomNavHeight)
            }
        } else Column(Modifier.fillMaxSize()) {
            val saved = state.phase == ParentPhase.Ready && scores.studentId == state.selectedId && scores.classes != null && (scores.offline || scores.stale)
            if (saved) SavedGradesBanner(scores, scores.offline, vm.zone)
            else if (state.offline && !noData) DhOfflineBanner(stringResource(R.string.parent_offline_title), stringResource(R.string.parent_offline_body))
            when (state.phase) {
                ParentPhase.Loading -> Skeleton()
                ParentPhase.Failed -> Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = DhBottomNavHeight)) {
                    DhEmptyState(
                        title = stringResource(if (noData) R.string.parent_offline_title else R.string.parent_load_failed),
                        description = if (noData) stringResource(R.string.parent_offline_body) else null,
                        actionText = stringResource(R.string.retry),
                        onAction = vm::load,
                        illustration = if (noData) DhIllustrationType.Student else DhIllustrationType.Calendar,
                        loading = state.retrying,
                    )
                    Box(Modifier.padding(Dimens.spacingPage)) { AccountSection(onLogout, onDeleteAccount) }
                }
                else -> ChildContent(state, vm.zone, vm::select, { vm.retryWeek(); grades.refresh() }, vm::showThisWeek, onReportAbsence, vm::cancelAbsence, onLogout, onDeleteAccount, onOpenFees = { id ->
                    tab = TAB_FEES
                    invoices.select(invoiceFilter(id, state.children))
                }, grades = { child ->
                    GradesBlock(scores, child.id, vm.zone, grades::refresh) { onOpenGrades(child, GradeRef(it.classId, it.className, null)) }
                }) { onDismiss ->
                    val redeem = { raw: String ->
                        when (val input = parseInviteInput(raw)) {
                            is InviteInput.Token -> {
                                onDismiss()
                                onInviteLink(input.token)
                            }
                            else -> vm.redeem(raw)
                        }
                    }
                    InviteSheet(state, redeem, vm::clearInviteError, onDismiss)
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = DhBottomNavHeight))
        DhBottomNav(items, tab, { tab = it }, Modifier.align(Alignment.BottomCenter))
    }
}

internal const val TAB_CHILD = 0
internal const val TAB_FEES = 2
internal const val TAB_NOTIFICATIONS = 3

@Composable
private fun Skeleton() {
    Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        DhSkeletonRow()
        repeat(2) { DhSkeletonCard() }
    }
}

/** [P01a] Đồng ý xử lý dữ liệu (Figma C16): tick rồi mới bấm được "Đồng ý & tiếp tục". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConsentContent(termsVersion: String?, accepting: Boolean, error: ConsentError?, onAccept: () -> Unit, footer: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    var checked by rememberSaveable(termsVersion) { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.parent_consent_title), style = TeachHubText.h1, color = colors.onSurface)
            Text(stringResource(R.string.parent_consent_body), style = TeachHubText.body, color = colors.onSurfaceVariant)
            DhCard(style = if (checked) DhCardStyle.Emphasis else DhCardStyle.Default) {
                Row(
                    Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { checked = it },
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
                ) {
                    DhCheckbox(checked, null)
                    Text(
                        stringResource(R.string.parent_consent_check),
                        Modifier.weight(1f).padding(top = Dimens.spacingControl),
                        style = TeachHubText.body,
                        color = colors.onSurface,
                    )
                }
                DhTextButton(stringResource(R.string.parent_consent_details), { details = true })
            }
            error?.let { e ->
                Text(
                    stringResource(
                        when (e) {
                            ConsentError.Network -> R.string.error_network
                            ConsentError.Stale -> R.string.parent_consent_error_stale
                            ConsentError.Generic -> R.string.parent_consent_error_generic
                        },
                    ),
                    style = TeachHubText.caption,
                    color = colors.error,
                )
            }
        }
        Column(
            Modifier.navigationBarsPadding().padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
        ) {
            DhPrimaryButton(stringResource(R.string.parent_consent_accept), onAccept, enabled = checked, loading = accepting)
            footer()
        }
    }
    if (details) {
        ModalBottomSheet(onDismissRequest = { details = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(
                Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                Text(stringResource(R.string.parent_consent_sheet_title), style = TeachHubText.h3, color = colors.onSurface)
                // shortcut: tóm tắt cố định; thay bằng văn bản chính sách theo `termsVersion` khi backend có endpoint nội dung.
                Text(stringResource(R.string.parent_consent_sheet_body), style = TeachHubText.body, color = colors.onSurface)
                termsVersion?.let {
                    Text(stringResource(R.string.parent_consent_version, it), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

/** Tab Con (P02 rút gọn, Figma C17): đầu trang chọn con, thẻ chuyên cần tuần. */
@Composable
private fun ChildContent(
    state: ParentUiState,
    zone: ZoneId,
    onSelect: (String) -> Unit,
    onRetryWeek: () -> Unit,
    onThisWeek: () -> Unit,
    onReportAbsence: (FamilyStudentDto) -> Unit,
    onCancelAbsence: (String) -> Unit,
    onLogout: suspend () -> Unit,
    onDeleteAccount: () -> Unit,
    /** Tab Học phí của em đang nghỉ. */
    onOpenFees: (studentId: String) -> Unit,
    grades: @Composable (FamilyStudentDto) -> Unit,
    /** P05a (#45), mở từ màn trống P05 và "Kết nối thêm con" ở C18. */
    inviteSheet: @Composable (onDismiss: () -> Unit) -> Unit,
) {
    val child = state.selected
    var picker by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf(false) }
    LaunchedEffect(state.added) { if (state.added != null) invite = false }
    var confirmCancel by remember { mutableStateOf<AbsenceDto?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage).padding(bottom = DhBottomNavHeight),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        if (child == null) {
            // P05 (Figma B16): ẩn quét QR và nhắn giáo viên, chỉ còn nhập mã/dán link.
            DhEmptyState(
                title = stringResource(R.string.parent_empty_title),
                description = stringResource(R.string.parent_empty_body),
                actionText = stringResource(R.string.parent_invite_open),
                onAction = { invite = true },
                illustration = DhIllustrationType.Student,
            )
        } else {
            // Luôn mở được C18 để tới "Kết nối thêm con", kể cả khi mới có một con.
            ChildHeader(child, canPick = true) { picker = true }
            // C15: báo vắng đang hiệu lực ở đầu trang, mỗi dòng có "Hủy".
            state.absences.forEach { a -> ReportedAbsence(a, zone, cancelling = state.cancelling == a.id) { confirmCancel = a } }
            if (child.away) AwayCard(child) { onOpenFees(child.id) } else WeekCard(state, zone, onRetryWeek, onThisWeek) { onReportAbsence(child) }
            grades(child)
        }
        AccountSection(onLogout, onDeleteAccount)
    }
    if (picker) {
        val addChild = {
            picker = false
            invite = true
        }
        ChildPickerSheet(state, onDismiss = { picker = false }, onAddChild = addChild) {
            picker = false
            onSelect(it)
        }
    }
    if (invite) inviteSheet { invite = false }
    confirmCancel?.let { a ->
        DhConfirmDialog(
            title = stringResource(R.string.absence_cancel_title),
            body = stringResource(R.string.absence_cancel_body, zoned(a.sessionStartsAt, zone)?.let(::formatDay).orEmpty()),
            dismissText = stringResource(R.string.absence_cancel_keep),
            onDismiss = { confirmCancel = null },
            confirmText = stringResource(R.string.absence_cancel_confirm),
            onConfirm = {
                confirmCancel = null
                onCancelAbsence(a.id)
            },
        )
    }
}

/** Một báo vắng đang hiệu lực (Figma C15): "Đã báo vắng T6 13/11 · Lý do cá nhân", giờ gửi, nút "Hủy". */
@Composable
private fun ReportedAbsence(a: AbsenceDto, zone: ZoneId, cancelling: Boolean, onCancel: () -> Unit) {
    val day = zoned(a.sessionStartsAt, zone)?.let(::formatDay).orEmpty()
    val reason = AbsenceReason.fromWire(a.reason)?.let { stringResource(reasonRes(it)) } ?: a.reason
    DhInfoBanner(
        title = stringResource(R.string.absence_reported_title, day, reason),
        description = stringResource(R.string.absence_reported_body, zoned(a.reportedAt, zone)?.let(::formatTimeDay).orEmpty()),
        actionText = if (cancelling) null else stringResource(R.string.absence_cancel),
        onAction = onCancel,
    )
}

@Composable
private fun ChildHeader(child: FamilyStudentDto, canPick: Boolean, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dimens.fieldRadius))
            .then(if (canPick) Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.parent_pick_child), onClick = onPick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        DhAvatar(child.fullName, size = 48.dp)
        Column(Modifier.weight(1f)) {
            Text(if (canPick) "${child.fullName} ▾" else child.fullName, style = TeachHubText.h3, color = colors.onSurface)
            val line = classLine(child)
            if (line.isNotEmpty()) Text(line, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        if (child.away) AwayChip(child)
    }
}

private val AWAY_DAY = DateTimeFormatter.ofPattern("dd/MM")

@Composable
private fun AwayChip(child: FamilyStudentDto) =
    DhChip(stringResource(if (child.status == "paused") R.string.student_status_paused else R.string.student_status_left), style = DhChipStyle.Dashed)

/** Em tạm nghỉ hoặc đã nghỉ (W15, W16): thay thẻ tuần. */
@Composable
private fun AwayCard(child: FamilyStudentDto, onOpenFees: () -> Unit) {
    val paused = child.status == "paused"
    val since = child.statusEffectiveOn?.let { runCatching { AWAY_DAY.format(LocalDate.parse(it)) }.getOrNull() }
    DhCard {
        Text(
            when {
                since == null -> stringResource(if (paused) R.string.student_status_paused else R.string.student_status_left)
                paused -> stringResource(R.string.status_paused_title, since)
                else -> stringResource(R.string.status_left_title, since)
            },
            style = TeachHubText.h3,
        )
        Text(stringResource(if (paused) R.string.parent_paused_body else R.string.parent_left_body), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DhSecondaryButton(stringResource(R.string.parent_open_fees), onOpenFees, small = true)
    }
}

@Composable
private fun WeekCard(state: ParentUiState, zone: ZoneId, onRetry: () -> Unit, onThisWeek: () -> Unit, onReportAbsence: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val week = state.week
    DhCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val title = state.weekDay?.let { stringResource(R.string.parent_week_other, weekRange(it)) }
                ?: stringResource(R.string.parent_week_title)
            Text(title, Modifier.weight(1f), style = TeachHubText.h3, color = colors.onSurface)
            if (week != null && week.recorded > 0) {
                DhChip(
                    stringResource(R.string.parent_week_attended, week.attended, week.recorded),
                    style = if (week.attended == week.recorded) DhChipStyle.Success else DhChipStyle.Warning,
                )
            }
        }
        when {
            week != null -> {
                val today = LocalDate.now(zone)
                Row(Modifier.fillMaxWidth()) { week.days.forEach { DayCell(it, it.date == today, Modifier.weight(1f)) } }
                val legend = stringResource(R.string.parent_week_legend)
                val next = week.next?.let { stringResource(R.string.parent_week_next, formatNext(it)) }
                Text(listOfNotNull(legend, next).joinToString(" · "), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            }
            state.weekFailed -> {
                Text(stringResource(R.string.parent_week_failed), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                DhTextButton(stringResource(R.string.retry), onRetry)
            }
            else -> {
                DhSkeletonBar(null, 48.dp, radius = 10.dp)
                DhSkeletonBar(200.dp, 9.dp)
            }
        }
        if (state.weekDay != null) DhTextButton(stringResource(R.string.parent_week_back), onThisWeek)
        DhSecondaryButton(stringResource(R.string.absence_report), onReportAbsence, small = true)
    }
}

@Composable
private fun DayCell(day: WeekDay, today: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val (glyph, tint) = when (day.mark) {
        DayMark.Present -> "●" to LocalSuccessColor.current
        DayMark.Late -> "●" to LocalWarningColor.current
        DayMark.Absent -> "○" to colors.error
        DayMark.Excused -> "P" to LocalWarningColor.current
        DayMark.NotRecorded -> "–" to colors.onSurfaceVariant
        DayMark.Upcoming -> "◌" to colors.onSurface
        DayMark.Cancelled -> "×" to colors.onSurfaceVariant
        DayMark.None -> "·" to colors.onSurfaceVariant
    }
    val markText = stringResource(
        when (day.mark) {
            DayMark.Present -> R.string.parent_mark_present
            DayMark.Late -> R.string.parent_mark_late
            DayMark.Absent -> R.string.parent_mark_absent
            DayMark.Excused -> R.string.parent_mark_excused
            DayMark.NotRecorded -> R.string.parent_mark_not_recorded
            DayMark.Upcoming -> R.string.parent_mark_upcoming
            DayMark.Cancelled -> R.string.parent_mark_cancelled
            DayMark.None -> R.string.parent_mark_none
        },
    )
    val label = weekdayShort(day.date.dayOfWeek)
    val background = when {
        day.mark == DayMark.Absent -> colors.error.copy(alpha = 0.08f)
        today -> colors.surfaceContainerLow
        else -> colors.surface
    }
    Column(
        modifier
            .height(56.dp)
            .clip(RoundedCornerShape(Dimens.fieldRadius))
            .background(background)
            .clearAndSetSemantics { contentDescription = "$label ${day.date.dayOfMonth}/${day.date.monthValue}: $markText" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(label, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(glyph, style = TeachHubText.bodyBold, color = tint, textAlign = TextAlign.Center)
    }
}

/** [C18] Sheet chọn con: con đang xem nổi bật kèm chip "Đang xem", cuối sheet "Kết nối thêm con" mở P05a. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChildPickerSheet(state: ParentUiState, onDismiss: () -> Unit, onAddChild: () -> Unit, onSelect: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.parent_pick_child), style = TeachHubText.h3, color = MaterialTheme.colorScheme.onSurface)
            val stacked = stackedText()
            state.children.forEach { c ->
                val current = c.id == state.selectedId
                DhListRow(
                    title = c.fullName,
                    subtitle = classLine(c).ifEmpty { null },
                    highlighted = current,
                    onClick = { if (current) onDismiss() else onSelect(c.id) },
                    leading = { DhAvatar(c.fullName) },
                    // Chữ to: hai nhãn cạnh nhau ép tên thành cột một chữ.
                    below = if (c.away && stacked) ({ AwayChip(c) }) else null,
                    trailing = {
                        if (c.away && !stacked) AwayChip(c)
                        if (current) DhChip(stringResource(R.string.parent_viewing), style = DhChipStyle.Filled) else DhChevron()
                    },
                )
            }
            DhSecondaryButton(stringResource(R.string.parent_add_child), onAddChild, icon = painterResource(R.drawable.ic_plus))
        }
    }
}
