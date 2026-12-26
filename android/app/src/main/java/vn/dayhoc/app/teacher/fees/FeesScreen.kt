package vn.dayhoc.app.teacher.fees

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTabs
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

/** Vị trí của mục Công nợ, Tổng quan trong tab Học phí. */
const val DEBTS_SECTION = 1
private const val OVERVIEW_SECTION = 2

private fun dayMonth(date: String): String = parseDay(date)?.let(DM::format) ?: date

/**
 * [T10] Thân tab Học phí: tab con Kỳ này · Công nợ ([debts], T11) · Tổng quan ([overview], T12).
 * Mở Kỳ này, Công nợ từ Tổng quan thì Back về lại Tổng quan, giữ vị trí cuộn.
 * [section] do nơi gọi giữ để đổi tab rồi quay lại vẫn đúng mục, và để Hôm nay mở thẳng [DEBTS_SECTION].
 * Nơi gọi tự gọi `refresh()` khi mở tab; kết quả "Chốt & gửi" và lỗi làm mới báo qua [snackbar] của không gian giáo viên.
 * [onAddPayout] mở thẳng màn thêm tài khoản nhận tiền (M18), [payoutAdded] báo khi quay về mà đã thêm xong.
 * [onOpenInvoice] mở T10a; `null` = dòng không chạm được.
 */
@Composable
fun FeesContent(
    vm: FeesViewModel,
    zone: ZoneId,
    snackbar: SnackbarHostState,
    section: MutableIntState,
    debts: @Composable () -> Unit,
    onAddPayout: () -> Unit = {},
    payoutAdded: MutableStateFlow<Boolean> = remember { MutableStateFlow(false) },
    overview: @Composable (LazyListState, onOpenPeriod: (String) -> Unit, onOpenDebts: () -> Unit) -> Unit = { _, _, _ -> },
    onOpenInvoice: ((String) -> Unit)? = null,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val notice = s.notice
    val noticeText = notice?.let(::feesNoticeText)?.let { (res, count) -> if (count != null) stringResource(res, count) else stringResource(res) }
    LaunchedEffect(notice) {
        if (noticeText == null) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(noticeText)
        vm.noticeShown()
    }
    val refreshFailed = stringResource(R.string.today_refresh_failed)
    LaunchedEffect(s.refreshError) {
        if (s.refreshError) {
            snackbar.currentSnackbarData?.dismiss()
            // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
            snackbar.showSnackbar(refreshFailed)
            vm.refreshErrorShown()
        }
    }
    val issueLabel = stringResource(R.string.fees_issue_confirm)
    PayoutAddedEffect(payoutAdded, snackbar, stringResource(R.string.fees_payout_added, issueLabel))
    var sub by section
    val overviewList = rememberLazyListState()
    var fromOverview by rememberSaveable { mutableStateOf(false) }
    BackHandler(fromOverview && sub != OVERVIEW_SECTION) {
        fromOverview = false
        sub = OVERVIEW_SECTION
    }
    Column(Modifier.fillMaxSize()) {
        DhTabs(
            listOf(stringResource(R.string.fees_tab_period), stringResource(R.string.fees_tab_debts), stringResource(R.string.fees_tab_overview)),
            sub,
            {
                fromOverview = false
                if (it == 0) vm.showPeriod(null)
                sub = it
            },
        )
        when (sub) {
            0 -> PeriodTab(s, vm, zone, onOpenInvoice)
            DEBTS_SECTION -> debts()
            else -> overview(
                overviewList,
                { periodId ->
                    vm.showPeriod(periodId)
                    vm.refresh()
                    fromOverview = true
                    sub = 0
                },
                {
                    fromOverview = true
                    sub = DEBTS_SECTION
                },
            )
        }
    }
    s.confirmPeriod?.let { IssueAllDialog(it, zone, vm) }
    if (notice == FeesNotice.Failed(IssueError.PayoutMissing)) {
        PayoutMissingDialog(issueLabel, vm::noticeShown) {
            vm.noticeShown()
            onAddPayout()
        }
    }
}

/** M18: chốt bị chặn vì chưa có tài khoản nhận tiền. Dùng chung cho T10 và T10a; [action] là nhãn nút chốt của màn đang mở. */
@Composable
internal fun PayoutMissingDialog(action: String, onDismiss: () -> Unit, onAdd: () -> Unit) = DhConfirmDialog(
    title = stringResource(R.string.payout_empty_title),
    body = stringResource(R.string.fees_payout_body, action),
    dismissText = stringResource(R.string.class_archive_later),
    onDismiss = onDismiss,
    confirmText = stringResource(R.string.payout_add),
    onConfirm = onAdd,
)

/** Về từ màn thêm tài khoản: nhắc bấm chốt lại, không tự chốt. */
@Composable
internal fun PayoutAddedEffect(added: MutableStateFlow<Boolean>, snackbar: SnackbarHostState, text: String) {
    val show by added.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(show) {
        // Xóa cờ trước để màn khác không báo lại; snackbar chạy ở scope của màn nên không bị hủy theo effect.
        if (added.compareAndSet(expect = true, update = false)) {
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(text)
            }
        }
    }
}

/** [T10b] Xác nhận chốt mọi bản nháp của kỳ (Figma IR15): số hóa đơn thay thế, tổng tiền, cảnh báo hạn đã qua. */
@Composable
private fun IssueAllDialog(p: BillingPeriodDto, zone: ZoneId, vm: FeesViewModel) {
    DhDialog(vm::dismissIssue, buttons = {
        DhDialogButtons(stringResource(R.string.fees_issue_review), vm::dismissIssue, stringResource(R.string.fees_issue_confirm), vm::issue)
    }) {
        DialogTitle(stringResource(R.string.fees_issue_title, issueCount(p)))
        Text(stringResource(R.string.fees_period_title, periodLabel(p.periodMonth)), style = TeachHubText.bodyBold)
        if (p.replacementDraftCount > 0) Text(stringResource(R.string.fees_issue_replacements, p.replacementDraftCount), style = TeachHubText.body)
        Text(stringResource(R.string.fees_issue_body, formatVnd(p.draftTotalAmount)), style = TeachHubText.body)
        if (duePassed(p.dueDate, LocalDate.now(zone))) {
            DhInfoBanner(
                stringResource(R.string.fees_due_passed_title, dayMonth(p.dueDate)),
                stringResource(R.string.fees_issue_due_passed_body),
                warning = true,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeriodTab(s: FeesUiState, vm: FeesViewModel, zone: ZoneId, onOpenInvoice: ((String) -> Unit)?) {
    val listState = rememberLazyListState()
    // Rời tab hoặc mở màn khác trong lúc tìm hóa đơn thay thế thì thôi, không tự mở sau đó.
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val nearEnd by remember { derivedStateOf { listState.isNearEnd() } }
    LaunchedEffect(nearEnd, s.invoices.size) { if (nearEnd) vm.loadMore() }
    when {
        s.failed -> DhEmptyState(
            title = stringResource(R.string.invoices_load_failed),
            description = null,
            actionText = stringResource(R.string.retry),
            onAction = vm::refresh,
        )
        s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            DhSkeletonCard()
            repeat(4) { DhSkeletonRow() }
        }
        else -> Column(Modifier.fillMaxSize()) {
            PullToRefreshBox(s.refreshing, vm::pull, Modifier.weight(1f)) {
                val period = s.period
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
                ) {
                    skippedSummary(s.skipped)?.let { item { SkippedBanner(it) } }
                    s.replacement?.let { banner ->
                        item {
                            PendingReplacementBanner(banner, enabled = !s.openingReplacement) {
                                scope.launch {
                                    val id = vm.openReplacement() ?: return@launch
                                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) onOpenInvoice?.invoke(id)
                                }
                            }
                        }
                    }
                    if (period == null) {
                        item {
                            DhEmptyState(
                                title = stringResource(R.string.fees_empty_title, LocalDate.now(zone).monthValue),
                                description = stringResource(R.string.fees_empty_body),
                                actionText = null,
                                onAction = {},
                                illustration = DhIllustrationType.Wallet,
                            )
                        }
                    } else {
                        if (s.older) item { DhTextButton(stringResource(R.string.fees_period_latest), { vm.showPeriod(null) }) }
                        item { PeriodCard(period) }
                        item { Chips(s.chip, vm::select) }
                        if (s.listLoading) {
                            item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhSpinner() } }
                        } else if (s.listFailed) {
                            item {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.fees_list_failed),
                                        style = TeachHubText.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DhTextButton(stringResource(R.string.retry), vm::refresh)
                                }
                            }
                        } else if (s.invoices.isEmpty()) {
                            item {
                                Text(
                                    stringResource(R.string.fees_list_empty),
                                    style = TeachHubText.caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = Dimens.spacingContent),
                                )
                            }
                        }
                        items(s.invoices, key = { it.id }) { InvoiceRow(it, it.id == s.highlightId, onOpenInvoice) }
                        if (s.loadingMore) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhSpinner() } }
                        if (s.loadMoreFailed) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhTextButton(stringResource(R.string.retry), vm::loadMore) } }
                    }
                }
            }
            IssueBar(s, vm::askIssue)
        }
    }
}

private fun LazyListState.isNearEnd(): Boolean {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull()?.index ?: return false
    return last >= info.totalItemsCount - 3
}

/** Thẻ kỳ (T10): tháng, chip Bản nháp / Đã chốt, ngày chốt và hạn, tổng phải thu, số hóa đơn. */
@Composable
private fun PeriodCard(p: BillingPeriodDto) {
    val colors = MaterialTheme.colorScheme
    DhCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.fees_period_title, periodLabel(p.periodMonth)), style = TeachHubText.h3, color = colors.onSurface, modifier = Modifier.weight(1f))
            if (isDrafting(p)) {
                DhChip(stringResource(R.string.fees_period_draft), style = DhChipStyle.Dashed)
            } else {
                DhChip(stringResource(R.string.fees_period_sent), style = DhChipStyle.Success)
            }
        }
        Text(stringResource(R.string.fees_period_dates, dayMonth(p.closeDate), dayMonth(p.dueDate)), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.fees_period_total), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                Text(formatVnd(periodTotal(p)), style = TeachHubText.h1, color = colors.onSurface)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(stringResource(R.string.fees_period_count), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                Text(periodInvoiceCount(p).toString(), style = TeachHubText.h1, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun Chips(selected: FeeChip, onSelect: (FeeChip) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        FeeChip.entries.forEach { chip ->
            val label = when (chip) {
                FeeChip.All -> R.string.fees_chip_all
                FeeChip.Draft -> R.string.fees_chip_draft
                FeeChip.Unpaid -> R.string.fees_chip_unpaid
                FeeChip.PartiallyPaid -> R.string.fees_chip_partial
                FeeChip.Paid -> R.string.fees_chip_paid
            }
            DhFilterPill(stringResource(label), chip == selected) { onSelect(chip) }
        }
    }
}

/** Dòng hóa đơn rút gọn theo `InvoiceSummary`: chữ tắt, tên học viên, trạng thái, số tiền. */
@Composable
private fun InvoiceRow(inv: InvoiceSummaryDto, highlighted: Boolean, onOpen: ((String) -> Unit)?) {
    val status = stringResource(
        when (rowStatus(inv.status)) {
            InvoiceStatus.Draft -> R.string.fees_status_draft
            InvoiceStatus.Issued -> R.string.fees_status_issued
            InvoiceStatus.PendingConfirmation -> R.string.fees_status_pending
            InvoiceStatus.PartiallyPaid -> R.string.fees_status_partial
            InvoiceStatus.Paid -> R.string.fees_status_paid
            InvoiceStatus.Void -> R.string.fees_status_void
        },
    )
    val updated = stringResource(R.string.fees_row_updated)
    DhListRow(
        title = inv.studentName,
        subtitle = if (inv.replacesInvoiceId != null) stringResource(R.string.fees_row_replacement, status) else status,
        singleLine = true,
        highlighted = highlighted,
        state = if (highlighted) updated else null,
        onClick = onOpen?.let { { it(inv.id) } },
        leading = { DhAvatar(inv.studentName) },
        trailing = { Text(formatVnd(inv.totalAmount), style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface) },
    )
}

/** Banner sau khi chốt mà còn hóa đơn bị bỏ qua (Figma 42:5068, không có nút gửi lại vì server không gửi được các hóa đơn này). */
@Composable
private fun SkippedBanner(sum: SkippedSummary) {
    val names = sum.names.joinToString(", ")
    val who = if (sum.more > 0) stringResource(R.string.fees_skipped_more, names, sum.more) else names
    val reason = stringResource(
        when (sum.reason) {
            SkipReason.ZeroAmount -> R.string.fees_skip_zero
            SkipReason.NotDraft -> R.string.fees_skip_not_draft
            SkipReason.Mixed -> R.string.fees_skip_mixed
        },
    )
    DhInfoBanner(stringResource(R.string.fees_skipped_title, sum.count), stringResource(R.string.fees_skipped_body, who, reason), warning = true)
}

/** Hóa đơn thay thế chưa chốt mà nút chốt tất cả không gồm (Figma IR16, IR25). */
@Composable
private fun PendingReplacementBanner(b: ReplacementBanner, enabled: Boolean, onOpen: () -> Unit) {
    val period = periodLabel(b.periodMonth)
    val name = b.studentName
    DhInfoBanner(
        title = stringResource(R.string.fees_pending_replacement_title, b.count),
        description = when {
            b.count > 1 -> stringResource(R.string.fees_pending_replacement_body_many)
            name != null -> stringResource(R.string.fees_pending_replacement_body, period, name)
            else -> stringResource(R.string.fees_pending_replacement_body_unnamed, period)
        },
        actionText = stringResource(R.string.fees_pending_replacement_open),
        onAction = onOpen,
        warning = true,
        actionDescription = if (name != null) {
            stringResource(R.string.fees_pending_replacement_open_a11y, name, period)
        } else {
            stringResource(R.string.fees_pending_replacement_open_a11y_unnamed, period)
        },
        actionEnabled = enabled,
    )
}

/** Nút "Chốt & gửi N hóa đơn" dính đáy, phía sau Bottom Nav nổi. */
@Composable
private fun IssueBar(s: FeesUiState, onIssue: () -> Unit) {
    val n = issueCount(s.period)
    DhBottomActionBar {
        val label = if (n > 0) stringResource(R.string.fees_issue_cta, n) else stringResource(R.string.fees_issue_cta_none)
        DhPrimaryButton(
            text = label,
            onClick = onIssue,
            enabled = canIssue(s.period, s.sending || s.checking),
            loading = s.sending || s.checking,
            loadingText = if (s.sending) stringResource(R.string.fees_issue_sending) else label,
        )
        Spacer(Modifier.height(DhBottomNavHeight))
    }
}

/** Chuỗi báo kết quả "Chốt & gửi" cho snackbar: (chuỗi, số hóa đơn nếu có); `null` = báo bằng hộp thoại. */
private fun feesNoticeText(n: FeesNotice): Pair<Int, Int?>? = when (n) {
    is FeesNotice.Sent -> R.string.fees_issue_sent to n.count
    FeesNotice.NothingToIssue -> R.string.fees_nothing_to_issue to null
    FeesNotice.ReplacementOpenFailed -> R.string.fees_pending_replacement_failed to null
    FeesNotice.ReplacementGone -> R.string.fees_replacement_not_draft to null
    is FeesNotice.Failed -> issueErrorRes(n.error)?.let { it to null }
}

/** Dùng chung cho "Chốt & gửi" cả kỳ (T10b) và chốt riêng một hóa đơn (T10a). `null` = [PayoutMissingDialog]. */
internal fun issueErrorRes(e: IssueError): Int? = when (e) {
    IssueError.Network -> R.string.fees_error_network
    IssueError.PayoutMissing -> null
    IssueError.Stale -> R.string.fees_error_stale
    IssueError.InProgress -> R.string.fees_error_in_progress
    IssueError.RateLimited -> R.string.fees_error_rate
    IssueError.NotFound -> R.string.fees_error_not_found
    IssueError.Generic -> R.string.fees_error_generic
}
