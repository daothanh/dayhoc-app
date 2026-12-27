package vn.dayhoc.app.teacher.fees

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.InvoiceBadgeChip
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.invoiceBadge
import vn.dayhoc.app.core.billing.lineDescription
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.teacher.classes.dayMonth
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.core.format.ThousandsTransformation
import vn.dayhoc.app.core.format.formatVnd

internal val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private val HM_DMY = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")

internal fun day(date: String?, f: DateTimeFormatter): String? = date?.let { parseDay(it)?.let(f::format) ?: it }

internal fun timeDay(iso: String, zone: ZoneId): String = runCatching { HM_DMY.format(OffsetDateTime.parse(iso).atZoneSameInstant(zone)) }.getOrDefault(iso)

/**
 * [T10a] Chi tiết hóa đơn của giáo viên (Figma 40:3143): thẻ tổng, từng buổi, khác, điều chỉnh.
 * Bản nháp: [+ Giảm trừ] [+ Phụ thu] mở sheet (Figma 40:3307; phụ thu dựng theo cùng mẫu). Đã phát hành chưa thu: menu "Hủy hóa đơn".
 * Bản nháp chốt riêng được (Figma 329:2577). Hóa đơn thay thế (Figma 292:1994): so với hóa đơn đã hủy, khoản chưa thêm lại.
 * [onReplaced]: vừa hủy, mở hóa đơn thay thế thế chỗ màn này. [onOpenInvoice]: link giữa hóa đơn cũ và hóa đơn thay thế.
 * [onOpenDebt]: Công nợ của học sinh (T11d). [onAddPayout], [payoutAdded]: như [FeesContent].
 */
@Composable
fun InvoiceDetailScreen(
    vm: InvoiceDetailViewModel,
    zone: ZoneId,
    onBack: () -> Unit,
    onReplaced: (String) -> Unit,
    onOpenInvoice: (String) -> Unit,
    onOpenDebt: (studentId: String, name: String) -> Unit,
    onAddPayout: () -> Unit,
    payoutAdded: MutableStateFlow<Boolean>,
    onOpenClaim: () -> Unit,
    claimDone: MutableStateFlow<ClaimDone?>,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.reload() }
    val snackbar = remember { SnackbarHostState() }
    ClaimDoneEffect(claimDone, snackbar)
    val scope = rememberCoroutineScope()
    val noticeText = s.notice?.let { noticeRes(it, replacement = s.invoice?.replacesInvoiceId != null) }
        ?.let { stringResource(it, s.invoice?.studentName.orEmpty()) }
    LaunchedEffect(s.notice) {
        if (noticeText == null) return@LaunchedEffect
        // Snackbar chạy ở scope của màn: noticeShown() đổi khóa sẽ hủy effect này.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(noticeText)
        }
        vm.noticeShown()
    }
    val settles = s.invoice?.let(::issueMode) == IssueMode.Settle
    val issueLabel = stringResource(if (settles) R.string.fees_replacement_settle else R.string.fees_issue_confirm)
    // Hóa đơn 0 đ chỉ chốt, không gửi.
    val payoutAddedText = stringResource(if (settles) R.string.fees_payout_added_settle else R.string.fees_payout_added, issueLabel)
    PayoutAddedEffect(payoutAdded, snackbar, payoutAddedText)
    LaunchedEffect(s.openReplacement) {
        val id = s.openReplacement ?: return@LaunchedEffect
        vm.replacementOpened()
        onReplaced(id)
    }
    val inv = s.invoice
    val largeText = stackedText()
    val issueBar: @Composable () -> Unit = {
        if (inv != null && showIssue(inv)) IssueBar(inv, s, vm::askIssue, vm::loadNewTotal)
    }
    BackHandler(enabled = s.issuing) {}
    Scaffold(
        topBar = {
            DhAppBar(
                title = inv?.let { stringResource(R.string.fees_invoice_title, it.studentName) },
                subtitle = inv?.let { subtitle(it) },
                onBack = { if (!s.issuing) onBack() },
                backDescription = stringResource(R.string.back),
                trailing = { if (inv != null) VoidMenu(voidAction(inv), vm::askVoid) },
            )
        },
        snackbarHost = { if (!largeText) SnackbarHost(snackbar) },
        bottomBar = { if (!largeText) issueBar() },
    ) { padding ->
        val body: @Composable (Boolean) -> Unit = { issueInScroll ->
            when {
                inv != null -> InvoiceBody(inv, s, zone, vm, onOpenInvoice, onOpenDebt, onOpenClaim, issueInScroll)
                s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    DhSkeletonText()
                    DhSkeletonCard()
                    DhSkeletonCard()
                }
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.fees_invoice_not_found),
                    description = null,
                    actionText = stringResource(R.string.back),
                    onAction = onBack,
                )
                else -> DhEmptyState(
                    title = stringResource(R.string.invoices_load_failed),
                    description = null,
                    actionText = stringResource(R.string.retry),
                    onAction = vm::load,
                )
            }
        }
        val modifier = Modifier.fillMaxSize().padding(padding)
        if (largeText) {
            LargeTextInvoiceLayout(modifier.consumeWindowInsets(padding), issueBar) { issueInScroll ->
                Box(Modifier.fillMaxSize()) {
                    body(issueInScroll)
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                }
            }
        } else {
            Box(modifier) { body(false) }
        }
    }
    // Tải lại thấy hóa đơn đã đổi (đã gửi, đủ 20 dòng, đã hủy): sheet / hộp thoại tự ẩn.
    val type = s.adjusting
    val adjusting = type != null && inv != null && canAdjust(inv)
    val voiding = s.confirmingVoid && inv != null && voidAction(inv) == VoidAction.Enabled
    UnsavedChanges.Report(
        unsaved = adjusting && (s.amount.isNotBlank() || s.description.isNotBlank() || s.reason.isNotBlank()) || voiding && s.voidReason.isNotBlank(),
        saving = s.saving || s.voiding || s.issuing,
        prompt = if (s.writeError?.unsure == true) DiscardPrompt.Sent else DiscardPrompt.Form,
    )
    if (adjusting) AdjustSheet(type, s, vm)
    if (voiding) VoidDialog(inv, s, zone, vm)
    if (s.confirmingIssue && inv != null) IssueDialog(inv, s.missing.size, zone, vm)
    if (s.notice == InvoiceNotice.IssueFailed(IssueError.PayoutMissing)) {
        PayoutMissingDialog(issueLabel, vm::noticeShown) {
            vm.noticeShown()
            onAddPayout()
        }
    }
}

/** Đo thanh Chốt trong phần cửa sổ còn lại sau app bar và lề hệ thống. */
@Composable
private fun LargeTextInvoiceLayout(
    modifier: Modifier,
    issueBar: @Composable () -> Unit,
    body: @Composable (issueInScroll: Boolean) -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minHeight = 0)
        val bar = subcompose("issueBar", issueBar).singleOrNull()?.measure(loose)
        val heightWithBar = constraints.maxHeight - (bar?.height ?: 0)
        // Chừa chỗ cho một mục nhiều dòng trong vùng cuộn.
        val issueInScroll = bar != null && heightWithBar < (Dimens.touchTarget * 3).roundToPx()
        val bodyHeight = if (issueInScroll) constraints.maxHeight else heightWithBar
        val content = subcompose("body") { body(issueInScroll) }.single().measure(loose.copy(maxHeight = bodyHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            content.placeRelative(0, 0)
            if (!issueInScroll) bar?.placeRelative(0, bodyHeight)
        }
    }
}

@Composable
private fun subtitle(inv: InvoiceDto): String {
    val period = periodLabel(inv.periodMonth)
    val cls = inv.lines.mapNotNull { it.className }.distinct().singleOrNull()
    return if (cls != null) stringResource(R.string.fees_invoice_subtitle_class, period, cls) else stringResource(R.string.fees_invoice_subtitle, period)
}

@Composable
private fun VoidMenu(action: VoidAction, onVoid: () -> Unit) {
    if (action == VoidAction.Hidden) return
    var open by remember { mutableStateOf(false) }
    Box {
        DhIconButton(R.drawable.ic_dots_three, stringResource(R.string.fees_invoice_more), { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.fees_void_action), style = TeachHubText.body)
                        if (action == VoidAction.PaymentsFirst) {
                            Text(stringResource(R.string.fees_void_payments_first), style = TeachHubText.caption)
                        }
                    }
                },
                enabled = action == VoidAction.Enabled,
                onClick = {
                    open = false
                    onVoid()
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InvoiceBody(
    inv: InvoiceDto,
    s: InvoiceDetailUiState,
    zone: ZoneId,
    vm: InvoiceDetailViewModel,
    onOpenInvoice: (String) -> Unit,
    onOpenDebt: (studentId: String, name: String) -> Unit,
    onOpenClaim: () -> Unit,
    issueInScroll: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val status = InvoiceStatus.fromWire(inv.status)
    val groups = groupLines(inv.lines)
    val isReplacement = inv.replacesInvoiceId != null
    // Nháp thường không có phát sinh: không có thanh nút nên lý do nằm dưới thẻ tổng.
    val explainZero = isDraft(inv) && !isReplacement && issueMode(inv) == IssueMode.Blocked
    val scroll = rememberScrollState()
    val notesHere = stackedText() && showIssue(inv)
    // Nút chốt vừa biến mất, hoặc số vừa đổi mà banner nằm ở đây: đưa lý do vào tầm nhìn.
    LaunchedEffect(explainZero, notesHere, s.totalChanged) { if ((explainZero || notesHere) && s.totalChanged) scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        if (notesHere) IssueNotes(inv, s, vm::loadNewTotal)
        if (status == InvoiceStatus.Void) {
            val parts = listOfNotNull(
                inv.voidedAt?.let { stringResource(R.string.fees_void_banner_at, timeDay(it, zone)) },
                inv.voidReason?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.fees_void_banner_reason, it) },
                if (inv.replacementInvoiceId == null) stringResource(R.string.fees_void_no_replacement) else null,
            )
            DhInfoBanner(stringResource(R.string.fees_void_banner_title), parts.joinToString("\n"), warning = true)
            inv.replacementInvoiceId?.let { id ->
                DhListGroup {
                    DhListRow(
                        stringResource(R.string.fees_replacement),
                        subtitle = stringResource(R.string.fees_replacement_link_sub, periodLabel(inv.periodMonth)),
                        onClick = { onOpenInvoice(id) },
                        trailing = { DhChevron() },
                    )
                }
            }
        }
        DhCard {
            Text(stringResource(R.string.fees_invoice_total), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            Text(formatVnd(inv.totalAmount), style = TeachHubText.h1, color = colors.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl), verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
                if (status == InvoiceStatus.Draft) {
                    DhChip(stringResource(R.string.fees_invoice_draft), style = DhChipStyle.Dashed)
                } else {
                    invoiceBadge(status, inv.dueDate, inv.remainingAmount, LocalDate.now(zone))?.let { InvoiceBadgeChip(it, inv.dueDate) }
                }
                if (isReplacement) DhChip(stringResource(R.string.fees_replacement_chip))
            }
            moneyRows(inv).filter { it.first != MoneyRow.Total }.forEach { (row, amount) ->
                val label = stringResource(
                    when (row) {
                        MoneyRow.Paid -> R.string.fees_invoice_paid
                        MoneyRow.Remaining -> R.string.fees_invoice_remaining
                        MoneyRow.Carried -> R.string.fees_invoice_carried
                        MoneyRow.Total -> R.string.fees_invoice_total
                    },
                )
                Row {
                    Text(label, style = TeachHubText.body, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text(formatVnd(amount), style = TeachHubText.bodyBold, color = colors.onSurface)
                }
            }
            val meta = listOfNotNull(
                day(inv.dueDate, DMY)?.let { stringResource(R.string.fees_invoice_due, it) },
                inv.code?.let { stringResource(R.string.fees_invoice_code, it) },
            )
            Text(meta.joinToString(" · "), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        if (explainZero) ZeroBanner(s.totalChanged)
        if (isDraft(inv)) inv.unresolvedAdjustments.forEach { u ->
            DhInfoBanner(
                stringResource(R.string.fees_unresolved_title, u.month.takeLast(2)),
                stringResource(R.string.fees_unresolved_body, u.className, u.sessionDates.joinToString { dayMonth(it) }),
                warning = true,
            )
        }
        if (status == InvoiceStatus.PendingConfirmation) PendingClaimEntry(onOpenClaim)
        debtStudentId(inv)?.let { id ->
            DhListGroup {
                DhListRow(stringResource(R.string.debt_from_invoice), onClick = { onOpenDebt(id, inv.studentName) }, trailing = { DhChevron() })
            }
        }
        // Hóa đơn thay thế: Điều chỉnh đứng ngay dưới các khoản chưa thêm lại.
        if (isReplacement) {
            CompareSection(inv, s, vm::loadOriginal, onOpenInvoice)
            if (isDraft(inv) && s.missing.isNotEmpty()) MissingBanner(s.missing)
            AdjustSection(inv, groups.adjustments, locked = s.issuing, vm)
        }
        if (groups.sessions.isNotEmpty()) {
            Section(stringResource(R.string.fees_section_sessions))
            DhListGroup {
                visibleSessions(groups.sessions, s.sessionsExpanded).forEach { SessionRow(it) }
            }
            val hidden = hiddenSessions(groups.sessions, s.sessionsExpanded)
            if (hidden > 0) DhTextButton(stringResource(R.string.fees_sessions_more, hidden), vm::expandSessions)
        }
        if (groups.other.isNotEmpty()) {
            Section(stringResource(R.string.fees_section_other))
            DhListGroup { groups.other.forEach { LineRow(it, inv) } }
        }
        if (!isReplacement) AdjustSection(inv, groups.adjustments, locked = s.issuing, vm)
        if (issueInScroll) IssueButton(inv, s, vm::askIssue)
    }
}

@Composable
private fun AdjustSection(inv: InvoiceDto, adjustments: List<InvoiceLineDto>, locked: Boolean, vm: InvoiceDetailViewModel) {
    if (adjustments.isEmpty() && !showAdjust(inv)) return
    Section(stringResource(R.string.fees_section_adjust))
    if (adjustments.isNotEmpty()) DhListGroup { adjustments.forEach { LineRow(it, inv) } }
    if (showAdjust(inv)) {
        val enabled = canAdjust(inv) && !locked
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            val plus = painterResource(R.drawable.ic_plus)
            DhSecondaryButton(stringResource(R.string.fees_adjust_discount), { vm.openAdjust(AdjustType.Discount) }, Modifier.weight(1f), enabled, plus)
            DhSecondaryButton(stringResource(R.string.fees_adjust_surcharge), { vm.openAdjust(AdjustType.Surcharge) }, Modifier.weight(1f), enabled, plus)
        }
        if (adjustLimitReached(inv)) {
            Text(stringResource(R.string.fees_adjust_limit, MAX_ADJUSTMENTS), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "So với hóa đơn đã hủy": tổng cũ (chạm mở), tổng mới, chênh lệch; đang tải, tải lỗi kèm Thử lại. Còn nháp thì thêm chú thích điểm danh. */
@Composable
private fun CompareSection(inv: InvoiceDto, s: InvoiceDetailUiState, onRetry: () -> Unit, onOpenInvoice: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val mode = issueMode(inv)
    val original = s.original
    Section(stringResource(R.string.fees_compare_title))
    if (original != null) {
        val diff = inv.totalAmount - original.totalAmount
        DhListGroup {
            DhListRow(stringResource(R.string.fees_void_banner_title), onClick = { onOpenInvoice(original.id) }, trailing = {
                Amount(original.totalAmount)
                DhChevron()
            })
            DhListRow(stringResource(R.string.fees_replacement), trailing = { Amount(inv.totalAmount) })
            if (diff == 0L) {
                DhListRow(stringResource(R.string.fees_compare_equal))
            } else {
                DhListRow(stringResource(if (diff < 0) R.string.fees_compare_less else R.string.fees_compare_more), trailing = { Amount(abs(diff)) })
            }
        }
    } else if (s.originalFailed) {
        val text = when {
            !isDraft(inv) || mode == IssueMode.Blocked -> R.string.fees_compare_failed
            mode == IssueMode.Settle -> R.string.fees_compare_failed_settle
            else -> R.string.fees_compare_failed_send
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(text),
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                style = TeachHubText.caption,
                color = colors.onSurfaceVariant,
            )
            DhTextButton(stringResource(R.string.retry), onRetry)
        }
    } else {
        val loading = stringResource(R.string.fees_compare_loading)
        DhListGroup(Modifier.semantics { contentDescription = loading }) {
            Column(Modifier.padding(vertical = Dimens.spacingContent)) { DhSkeletonRow() }
        }
    }
    if (isDraft(inv)) {
        Text(
            stringResource(if (mode == IssueMode.Blocked) R.string.fees_replacement_attendance_blocked else R.string.fees_replacement_attendance),
            style = TeachHubText.caption,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun MissingBanner(missing: List<InvoiceLineDto>) {
    val lines = missing.map { stringResource(R.string.fees_missing_line, it.description, signedVnd(it.amount)) }
    DhInfoBanner(
        stringResource(R.string.fees_missing_title, missing.size),
        (listOf(stringResource(R.string.fees_missing_intro)) + lines + stringResource(R.string.fees_missing_hint)).joinToString("\n"),
        warning = true,
    )
}

/** Vì sao hóa đơn không gửi cho phụ huynh: số dư hoặc điều chỉnh kỳ trước đã trừ hết, hoặc không có gì để chốt. `null` = gửi bình thường. */
@Composable
private fun notSentReason(inv: InvoiceDto): String? {
    val incurred = incurred(inv)
    return when (issueMode(inv)) {
        IssueMode.Send -> null
        IssueMode.Blocked -> stringResource(R.string.fees_replacement_blocked)
        IssueMode.Settle ->
            when {
                incurred > 0 -> stringResource(R.string.fees_replacement_covered, formatVnd(incurred))
                incurred < 0 -> stringResource(R.string.fees_replacement_negative, formatVnd(-incurred))
                else -> stringResource(R.string.fees_settle_adjusted)
            }
    }
}

/** Nháp thường không có phát sinh (Figma 329:2954). [changed]: vừa đổi thành 0 đ. */
@Composable
private fun ZeroBanner(changed: Boolean) {
    DhInfoBanner(
        stringResource(if (changed) R.string.fees_one_zero_changed_title else R.string.fees_one_zero_title),
        stringResource(R.string.fees_one_zero_body),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * Số vừa đổi (Figma 329:2827): banner số cũ, số mới; câu giải thích hóa đơn 0 đ và mất mạng. Nằm trên nút chốt,
 * chữ lớn thì vào đầu phần cuộn để thanh đáy không chiếm hết màn.
 */
@Composable
private fun IssueNotes(inv: InvoiceDto, s: InvoiceDetailUiState, onRetryTotal: () -> Unit) {
    if (s.totalChanged && (s.newTotalFailed || issueMode(inv) != IssueMode.Blocked)) {
        DhInfoBanner(
            stringResource(R.string.fees_one_changed_title),
            if (s.newTotalFailed) stringResource(R.string.fees_one_changed_failed)
            else stringResource(R.string.fees_one_changed_body, formatVnd(s.changedFrom ?: 0), formatVnd(inv.totalAmount)),
            Modifier.padding(bottom = Dimens.spacingContent).semantics { liveRegion = LiveRegionMode.Polite },
            actionText = if (s.newTotalFailed) stringResource(R.string.retry) else null,
            onAction = onRetryTotal,
            warning = true,
            actionEnabled = !s.checkingIssue,
        )
    }
    listOfNotNull(notSentReason(inv), offlineReason(inv, s)).forEach {
        Text(
            it,
            Modifier.padding(bottom = Dimens.spacingControl),
            style = TeachHubText.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun offlineReason(inv: InvoiceDto, s: InvoiceDetailUiState): String? =
    if (s.offline && issueMode(inv) != IssueMode.Blocked) stringResource(R.string.fees_one_offline) else null

/** Nút chốt riêng, kèm [IssueNotes] ngay trên nút ở cỡ chữ thường. */
@Composable
private fun IssueBar(inv: InvoiceDto, s: InvoiceDetailUiState, onIssue: () -> Unit, onRetryTotal: () -> Unit) {
    DhBottomActionBar {
        if (!stackedText()) IssueNotes(inv, s, onRetryTotal)
        IssueButton(inv, s, onIssue)
    }
}

@Composable
private fun IssueButton(inv: InvoiceDto, s: InvoiceDetailUiState, onIssue: () -> Unit) {
    val mode = issueMode(inv)
    // TalkBack đọc lý do nút bị khóa.
    val locked = when {
        mode == IssueMode.Blocked -> notSentReason(inv)
        s.originalPending -> stringResource(R.string.fees_compare_loading)
        else -> offlineReason(inv, s)
    }
    val label = stringResource(if (mode == IssueMode.Settle) R.string.fees_replacement_settle else R.string.fees_replacement_send)
    val sending = stringResource(if (mode == IssueMode.Settle) R.string.fees_replacement_settling else R.string.fees_issue_sending)
    DhPrimaryButton(
        label,
        onIssue,
        if (locked != null) Modifier.semantics { stateDescription = locked } else Modifier,
        enabled = s.canIssue,
        loading = s.checkingIssue || s.issuing,
        loadingText = if (s.issuing) sending else label,
    )
}

/** Xác nhận chốt riêng: còn phải thu (kèm cảnh báo hạn đã qua) hoặc 0 đ, không hủy được sau khi chốt. [missing] = số khoản chưa thêm lại. */
@Composable
private fun IssueDialog(inv: InvoiceDto, missing: Int, zone: ZoneId, vm: InvoiceDetailViewModel) {
    val settle = issueMode(inv) == IssueMode.Settle
    DhDialog(vm::dismissIssue, buttons = {
        DhDialogButtons(
            stringResource(R.string.fees_issue_review),
            vm::dismissIssue,
            stringResource(if (settle) R.string.fees_replacement_settle_confirm else R.string.fees_issue_confirm),
            vm::issue,
        )
    }) {
        DialogTitle(stringResource(if (settle) R.string.fees_replacement_settle_title else R.string.fees_replacement_send_title))
        if (settle) {
            Text(stringResource(R.string.fees_replacement_settle_body, inv.studentName), style = TeachHubText.body)
            val incurred = incurred(inv)
            if (incurred < 0) Text(stringResource(R.string.fees_replacement_settle_negative, formatVnd(-incurred)), style = TeachHubText.body)
            if (incurred == 0L) Text(stringResource(R.string.fees_settle_adjusted), style = TeachHubText.body)
            Text(stringResource(R.string.fees_replacement_settle_final), style = TeachHubText.body)
        } else {
            Text(stringResource(R.string.fees_replacement_send_body, inv.studentName, formatVnd(inv.totalAmount)), style = TeachHubText.body)
        }
        if (missing > 0) Text(stringResource(R.string.fees_missing_confirm, missing), style = TeachHubText.body)
        if (!settle && duePassed(inv.dueDate, LocalDate.now(zone))) {
            DhInfoBanner(
                stringResource(R.string.fees_due_passed_title, day(inv.dueDate, DM).orEmpty()),
                stringResource(R.string.fees_due_passed_body),
                warning = true,
            )
        }
    }
}

@Composable
internal fun DialogTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = TeachHubText.h3)
}

@Composable
private fun SessionRow(line: InvoiceLineDto) {
    val title = listOfNotNull(day(line.sessionDate, DM), line.className).joinToString(" · ").ifEmpty { lineDescription(line.kind, line.description) }
    val reason = notCharged(line)?.let {
        stringResource(
            when (it) {
                NotCharged.Excused -> R.string.fees_line_excused
                NotCharged.Unexcused -> R.string.fees_line_unexcused
                NotCharged.Cancelled -> R.string.fees_line_cancelled
                NotCharged.Makeup -> R.string.fees_line_makeup
                NotCharged.NotMarked -> R.string.fees_line_not_marked
            },
        )
    }
    DhListRow(title = title, subtitle = reason, trailing = { Amount(line.amount) })
}

@Composable
private fun LineRow(line: InvoiceLineDto, inv: InvoiceDto) {
    val title = when (lineLabel(line, inv)) {
        LineLabel.PrevAdjustment -> stringResource(R.string.fees_line_prev)
        LineLabel.Installment -> stringResource(R.string.fees_line_installment, inv.installmentNo ?: 0, inv.installmentCount ?: 0)
        null -> line.description
    }
    DhListRow(title = title, subtitle = lineSubtitleParts(line, inv).joinToString(" · ").ifEmpty { null }, trailing = { Amount(line.amount) })
}

@Composable
internal fun Amount(amount: Long) {
    Text(signedVnd(amount), style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun Section(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(Locale.ROOT), modifier.semantics { heading() }, style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun problemText(p: FieldProblem?, field: AdjustField?, max: Int): String? = when (p) {
    null -> null
    FieldProblem.Required -> stringResource(if (field == AdjustField.Amount) R.string.fees_field_amount_required else R.string.fees_field_required)
    FieldProblem.TooLong -> if (field == AdjustField.Amount) stringResource(R.string.fees_field_amount_max) else stringResource(R.string.fees_field_too_long, max)
    FieldProblem.Invalid -> stringResource(R.string.fees_field_invalid)
}

/** Sheet "Thêm giảm trừ" / "Thêm phụ thu": số tiền dương (dấu theo loại), mô tả, lý do (chip gợi ý điền sẵn, vẫn gõ tay được). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AdjustSheet(type: AdjustType, s: InvoiceDetailUiState, vm: InvoiceDetailViewModel) {
    val colors = MaterialTheme.colorScheme
    val suggestions = if (type == AdjustType.Discount) {
        listOf(R.string.fees_suggest_siblings, R.string.fees_suggest_scholarship, R.string.fees_suggest_trial)
    } else {
        listOf(R.string.fees_suggest_material, R.string.fees_suggest_extra, R.string.fees_suggest_exam)
    }.map { stringResource(it) }
    // Đọc state lúc vuốt: đang lưu thì sheet không trượt ẩn.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(vm) { { it != SheetValue.Hidden || !vm.state.value.saving } },
    )
    ModalBottomSheet(onDismissRequest = vm::dismissAdjust, sheetState = sheetState) {
        Column(
            Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(if (type == AdjustType.Discount) R.string.fees_adjust_title_discount else R.string.fees_adjust_title_surcharge),
                    Modifier.weight(1f).align(Alignment.CenterVertically),
                    style = TeachHubText.h3,
                    color = colors.onSurface,
                )
                DhIconButton(R.drawable.ic_close, stringResource(R.string.fees_adjust_close), vm::dismissAdjust)
            }
            Field(
                label = stringResource(R.string.fees_adjust_amount),
                value = s.amount,
                onChange = vm::setAmount,
                error = problemText(s.problems[AdjustField.Amount], AdjustField.Amount, 0),
                enabled = !s.saving,
                placeholder = "0",
                number = true,
            )
            Field(
                label = stringResource(R.string.fees_adjust_description),
                value = s.description,
                onChange = vm::setDescription,
                error = problemText(s.problems[AdjustField.Description], AdjustField.Description, DESCRIPTION_MAX),
                enabled = !s.saving,
                placeholder = stringResource(R.string.fees_adjust_description_hint),
            )
            Text(stringResource(R.string.fees_adjust_reason), style = TeachHubText.bodyBold, color = colors.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                suggestions.forEach { text -> DhFilterPill(text, s.reason.trim() == text) { vm.pickSuggestion(text) } }
            }
            DhTextField(
                value = s.reason,
                onValueChange = vm::setReason,
                label = null,
                placeholder = stringResource(R.string.fees_adjust_reason_hint),
                supportingText = problemText(s.problems[AdjustField.Reason], AdjustField.Reason, REASON_MAX),
                isError = AdjustField.Reason in s.problems,
                enabled = !s.saving,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            s.writeError?.let { WriteError(it, voiding = false) }
            DhPrimaryButton(
                stringResource(R.string.fees_adjust_save),
                vm::saveAdjust,
                loading = s.saving,
                loadingText = stringResource(R.string.fees_adjust_saving),
            )
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, error: String?, enabled: Boolean, placeholder: String, number: Boolean = false) {
    Text(label, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
    DhTextField(
        value = value,
        onValueChange = onChange,
        label = null,
        placeholder = placeholder,
        supportingText = error,
        isError = error != null,
        enabled = enabled,
        suffix = if (number) "đ" else null,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        visualTransformation = if (number) ThousandsTransformation else VisualTransformation.None,
        maxLines = if (number) 1 else 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Hộp thoại "Hủy hóa đơn" (Figma IR01–IR06): chọn một trong hai cách hủy, lý do bắt buộc; lỗi giữ hộp thoại thay chỗ banner nhắc. */
@Composable
private fun VoidDialog(inv: InvoiceDto, s: InvoiceDetailUiState, zone: ZoneId, vm: InvoiceDetailViewModel) {
    val choiceFocus = remember { FocusRequester() }
    val reasonFocus = remember { FocusRequester() }
    val choiceView = remember { BringIntoViewRequester() }
    val reasonView = remember { BringIntoViewRequester() }
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(s.voidChoice) { if (s.voidChoice != null) reasonView.bringIntoView() }
    LaunchedEffect(s.voidChoiceMissing) { if (s.voidChoiceMissing) choiceView.bringIntoView() }
    LaunchedEffect(s.writeError) { if (s.writeError != null) errorView.bringIntoView() }
    DhDialog(vm::dismissVoid, buttons = {
        DhDialogButtons(
            stringResource(R.string.fees_void_keep),
            vm::dismissVoid,
            stringResource(
                when (s.voidChoice) {
                    null -> R.string.fees_void_confirm
                    VoidChoice.Replace -> R.string.fees_void_confirm_replace
                    VoidChoice.VoidOnly -> R.string.fees_void_only
                },
            ),
            {
                vm.confirmVoid()
                // Thiếu dữ liệu: đưa focus về mục thiếu đầu tiên.
                val now = vm.state.value
                if (now.voidChoiceMissing) choiceFocus.requestFocus() else if (now.voidProblem != null) reasonFocus.requestFocus()
            },
            loading = s.voiding,
            loadingText = stringResource(R.string.fees_void_sending),
        )
    }) {
        DialogTitle(stringResource(R.string.fees_void_title))
        Text(stringResource(R.string.fees_void_body, inv.studentName, formatVnd(inv.totalAmount)), style = TeachHubText.body)
        Column(Modifier.bringIntoViewRequester(choiceView)) {
            DhListGroup(Modifier.selectableGroup().alpha(if (s.voiding) 0.38f else 1f)) {
                VoidChoice.entries.forEach { choice ->
                    val (title, sub) = when (choice) {
                        VoidChoice.Replace -> R.string.fees_void_replace to R.string.fees_void_replace_sub
                        VoidChoice.VoidOnly -> R.string.fees_void_only to R.string.fees_void_only_sub
                    }
                    val selected = s.voidChoice == choice
                    DhListRow(
                        stringResource(title),
                        subtitle = stringResource(sub),
                        modifier = Modifier
                            .then(if (choice == VoidChoice.entries.first()) Modifier.focusRequester(choiceFocus) else Modifier)
                            .selectable(selected, enabled = !s.voiding, role = Role.RadioButton) { vm.chooseVoid(choice) },
                        leading = { DhRadio(selected) },
                    )
                }
            }
            if (s.voidChoiceMissing) ErrorText(stringResource(R.string.fees_void_choice_required))
        }
        if (s.voidChoice == VoidChoice.Replace && s.writeError == null) {
            val body = listOfNotNull(
                stringResource(R.string.fees_void_attendance_body),
                if (hasLockedSession(inv, LocalDate.now(zone))) stringResource(R.string.fees_void_attendance_locked) else null,
            )
            DhInfoBanner(
                stringResource(R.string.fees_void_attendance_title),
                body.joinToString(" "),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                warning = true,
            )
        }
        DhTextField(
            value = s.voidReason,
            onValueChange = vm::setVoidReason,
            label = stringResource(R.string.fees_void_reason),
            placeholder = stringResource(R.string.fees_void_reason_hint),
            supportingText = problemText(s.voidProblem, null, REASON_MAX),
            isError = s.voidProblem != null,
            enabled = !s.voiding,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(reasonView).focusRequester(reasonFocus),
        )
        s.writeError?.let { WriteError(it, voiding = true, Modifier.bringIntoViewRequester(errorView)) }
    }
}

/** Lỗi ghi ngay trên nút của sheet / hộp thoại. */
@Composable
private fun WriteError(e: InvoiceWriteError, voiding: Boolean, modifier: Modifier = Modifier) = ErrorText(stringResource(writeErrorRes(e, voiding)), modifier)

/** TalkBack tự đọc khi hiện. */
@Composable
internal fun ErrorText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = TeachHubText.caption,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** `null` = [PayoutMissingDialog]. */
private fun noticeRes(n: InvoiceNotice, replacement: Boolean): Int? = when (n) {
    InvoiceNotice.Adjusted -> R.string.fees_adjust_saved
    InvoiceNotice.Voided -> R.string.fees_void_done
    is InvoiceNotice.Failed -> writeErrorRes(n.error)
    InvoiceNotice.Replaced -> R.string.fees_void_done_replaced
    InvoiceNotice.IssueSent -> if (replacement) R.string.fees_replacement_sent else R.string.fees_one_sent
    InvoiceNotice.IssueSettled -> if (replacement) R.string.fees_replacement_settled else R.string.fees_one_settled
    InvoiceNotice.IssueZeroAmount -> R.string.fees_replacement_zero
    InvoiceNotice.IssueNotDraft -> R.string.fees_replacement_not_draft
    is InvoiceNotice.IssueUnknown -> if (n.settle) R.string.fees_replacement_settle_unknown else R.string.fees_replacement_send_unknown
    is InvoiceNotice.IssueFailed -> issueErrorRes(n.error)
    InvoiceNotice.RefreshFailed -> R.string.today_refresh_failed
}

internal fun writeErrorRes(e: InvoiceWriteError, voiding: Boolean = false): Int = when (e) {
    InvoiceWriteError.Network -> if (voiding) R.string.fees_void_network else R.string.fees_write_network
    InvoiceWriteError.Immutable -> R.string.fees_write_immutable
    InvoiceWriteError.Stale -> R.string.fees_write_stale
    InvoiceWriteError.InProgress -> R.string.fees_error_in_progress
    InvoiceWriteError.RateLimited -> R.string.fees_error_rate
    InvoiceWriteError.NotFound -> R.string.fees_write_not_found
    InvoiceWriteError.Validation, InvoiceWriteError.Generic -> R.string.fees_write_generic
    InvoiceWriteError.NewerPeriod -> R.string.fees_void_newer_period
    InvoiceWriteError.NothingToBill -> R.string.fees_void_nothing_to_bill
    InvoiceWriteError.OverLimit -> R.string.fees_void_over_limit
    InvoiceWriteError.NotIssued -> R.string.fees_void_not_issued
    InvoiceWriteError.CarryOver -> R.string.fees_void_carry_over
    InvoiceWriteError.AlreadyVoid -> R.string.fees_void_already
}
