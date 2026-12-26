package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

internal val DM = DateTimeFormatter.ofPattern("dd/MM")

/**
 * [T11] Mục Công nợ: thẻ tổng, chip lọc, sắp xếp, học viên còn nợ. Tải lại mỗi lần hiện ra (mở mục, quay về từ màn khác).
 * [snackbar] của không gian giáo viên, nằm trên Bottom Nav.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceivablesContent(
    vm: ReceivablesViewModel,
    claims: PendingClaimsViewModel,
    zone: ZoneId,
    snackbar: SnackbarHostState,
    onOpenStudent: (id: String, name: String) -> Unit,
    onOpenClaim: (invoiceId: String, claimId: String) -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c by claims.state.collectAsStateWithLifecycle()
    val refresh = {
        vm.refresh()
        claims.refresh()
    }
    LaunchedEffect(Unit) { refresh() }
    val refreshFailed = stringResource(R.string.today_refresh_failed)
    val refreshError = s.refreshError || c.refreshError
    LaunchedEffect(refreshError) {
        if (!refreshError) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(refreshFailed)
        vm.refreshErrorShown()
        claims.refreshErrorShown()
    }
    val summary = s.summary
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasClaims = c.items?.isEmpty() != true
    // Đổi chip, sắp xếp: về đầu danh sách nợ, không kéo mục báo chuyển khoản đang thấy ra khỏi màn.
    val toDebtsTop: () -> Unit = {
        val top = if (hasClaims) 1 else 0
        if (listState.firstVisibleItemIndex > top) scope.launch { listState.scrollToItem(top) }
    }
    PullToRefreshBox(s.refreshing, {
        vm.pull()
        claims.refresh()
    }, Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = Dimens.spacingPage, end = Dimens.spacingPage, top = Dimens.spacingPage, bottom = Dimens.spacingPage + DhBottomNavHeight,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            // Đứng trước mọi nhánh của công nợ: công nợ lỗi hoặc hết nợ vẫn thấy lần báo (D2, D3).
            if (hasClaims) item { PendingClaims(c, debtsFailed = s.failed, expanded, zone, onExpand = { expanded = true }, claims::refresh, onOpenClaim) }
            if (s.failed) {
                item {
                    DhEmptyState(
                        title = stringResource(R.string.debts_load_failed),
                        description = stringResource(R.string.debts_check_network),
                        actionText = stringResource(R.string.retry),
                        onAction = vm::refresh,
                        illustration = DhIllustrationType.Wallet,
                    )
                }
                return@LazyColumn
            }
            if (summary == null) {
                item { DhSkeletonCard() }
                items(5) { DhSkeletonRow() }
                return@LazyColumn
            }
            if (summary.totalAmount == 0L) {
                item {
                    DhEmptyState(
                        title = stringResource(R.string.debts_none_title),
                        description = stringResource(R.string.debts_none_body),
                        actionText = null,
                        onAction = {},
                        illustration = DhIllustrationType.Wallet,
                    )
                }
                return@LazyColumn
            }
            item { SummaryCard(summary) }
            item {
                Chips(s.chip) {
                    vm.select(it)
                    toDebtsTop()
                }
            }
            val loaded = !s.listLoading && !s.listFailed
            if (loaded && s.rows.isEmpty()) {
                item { Caption(stringResource(emptyRes(s.chip))) }
                return@LazyColumn
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                    Section(stringResource(sectionRes(s.chip), debtorCount(summary, s.chip) ?: s.total), Modifier.weight(1f))
                    SortMenu(s.sort) {
                        vm.sortBy(it)
                        toDebtsTop()
                    }
                }
            }
            if (s.listLoading) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhSpinner() } }
            if (s.listFailed) {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Caption(stringResource(R.string.debts_list_failed), Modifier.weight(1f))
                        DhTextButton(stringResource(R.string.retry), vm::refresh)
                    }
                }
            }
            if (loaded) {
                // shortcut: cả nhóm là một item (khung bo chung) nên dựng hết các dòng, tách theo trang khi có giáo viên nhiều hơn vài trăm em nợ.
                item {
                    val today = LocalDate.now(zone)
                    DhListGroup { s.rows.forEach { row -> DebtorRow(row, today) { onOpenStudent(row.studentId, row.studentName) } } }
                }
                if (s.hasMore) {
                    item {
                        LaunchedEffect(s.page, s.updating) { if (!s.loadMoreFailed) vm.loadMore() }
                        Box(Modifier.fillMaxWidth(), Alignment.Center) {
                            if (s.loadMoreFailed) DhTextButton(stringResource(R.string.retry), vm::loadMore) else DhSpinner()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(s: ReceivablesSummaryDto) {
    val colors = MaterialTheme.colorScheme
    DhCard {
        Caption(stringResource(R.string.debts_total))
        Text(formatVnd(s.totalAmount), style = TeachHubText.h1, color = colors.onSurface)
        Caption(stringResource(R.string.debts_students, debtorCount(s, DebtChip.All) ?: 0))
        MoneyLine(stringResource(R.string.debts_bucket_30), formatVnd(bucketAmount(s, DebtChip.UpTo30)))
        MoneyLine(stringResource(R.string.debts_bucket_60), formatVnd(bucketAmount(s, DebtChip.UpTo60)))
        MoneyLine(stringResource(R.string.debts_bucket_over_60), formatVnd(bucketAmount(s, DebtChip.Over60)))
        Caption(stringResource(R.string.debts_bucket_hint))
    }
}

@Composable
private fun Chips(selected: DebtChip, onSelect: (DebtChip) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(selected) { state.animateScrollToItem(selected.ordinal) }
    LazyRow(Modifier.fillMaxWidth(), state, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        items(DebtChip.entries) { chip ->
            val (label, spoken) = when (chip) {
                DebtChip.All -> R.string.fees_chip_all to null
                DebtChip.Overdue -> R.string.debts_chip_overdue to null
                DebtChip.UpTo30 -> R.string.debts_bucket_30 to null
                DebtChip.UpTo60 -> R.string.debts_chip_60 to R.string.debts_bucket_60
                DebtChip.Over60 -> R.string.debts_chip_over_60 to R.string.debts_bucket_over_60
            }
            DhFilterPill(
                stringResource(label),
                chip == selected,
                description = spoken?.let { stringResource(it) },
            ) { onSelect(chip) }
        }
    }
}

@Composable
private fun SortMenu(selected: DebtSort, onSelect: (DebtSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val short = when (selected) {
            DebtSort.Amount -> R.string.debts_sort_amount_short
            DebtSort.Overdue -> R.string.debts_sort_overdue_short
            DebtSort.Name -> R.string.debts_sort_name_short
        }
        DhTextButton(stringResource(R.string.debts_sort, stringResource(short)), { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DebtSort.entries.forEach { sort ->
                val label = when (sort) {
                    DebtSort.Amount -> R.string.debts_sort_amount
                    DebtSort.Overdue -> R.string.debts_sort_overdue
                    DebtSort.Name -> R.string.debts_sort_name
                }
                DropdownMenuItem(
                    text = { Text(stringResource(label), style = if (sort == selected) TeachHubText.bodyBold else TeachHubText.body) },
                    trailingIcon = if (sort == selected) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                    modifier = Modifier.semantics { this.selected = sort == selected },
                    onClick = {
                        open = false
                        onSelect(sort)
                    },
                )
            }
        }
    }
}

/** Mục "Phụ huynh báo đã chuyển": đang tải, lỗi (thử lại tại chỗ) hoặc danh sách. */
@Composable
private fun PendingClaims(
    c: PendingClaimsUiState,
    debtsFailed: Boolean,
    expanded: Boolean,
    zone: ZoneId,
    onExpand: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (invoiceId: String, claimId: String) -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
    val items = c.items
    Section(if (items == null) stringResource(R.string.claims_section) else stringResource(R.string.claims_section_count, items.size))
    if (c.failed) {
        DhInfoBanner(
            stringResource(R.string.claims_load_failed),
            if (debtsFailed) null else stringResource(R.string.claims_load_failed_body),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            actionText = stringResource(R.string.retry),
            onAction = onRetry,
            warning = true,
        )
        return@Column
    }
    if (items == null) {
        DhSkeletonRow()
        return@Column
    }
    val today = LocalDate.now(zone)
    val shown = visibleClaims(items, expanded)
    // shortcut: mở hết thì dựng mọi dòng trong một item như danh sách nợ, tách ra khi có hàng trăm lần báo cùng chờ.
    DhListGroup { shown.forEach { ClaimRow(it, today, zone) { onOpen(it.invoiceId, it.id) } } }
    if (shown.size < items.size) DhTextButton(stringResource(R.string.claims_more, items.size - shown.size), onExpand)
}

@Composable
private fun ClaimRow(claim: PendingClaimDto, today: LocalDate, zone: ZoneId, onClick: () -> Unit) {
    val period = periodLabel(claim.periodMonth)
    val at = claimedAt(claim.createdAt, today, zone).orEmpty()
    val amount = formatVnd(claim.amount)
    DhListRow(
        title = claim.studentName,
        subtitle = stringResource(R.string.claims_row, period, at),
        description = stringResource(R.string.claims_row_description, claim.studentName, amount.removeSuffix(" đ"), period, at.substringBefore(' '), at.substringAfter(' ')),
        onClick = onClick,
        leading = { DhAvatar(claim.studentName) },
        trailing = {
            Amount(claim.amount)
            DhChevron()
        },
    )
}

@Composable
private fun DebtorRow(row: ReceivableRowDto, today: LocalDate, onClick: () -> Unit) {
    DhListRow(
        title = row.studentName,
        subtitle = listOfNotNull(dueState(row.oldestDueDate, row.overdueDays, today)?.let { dueText(it) }, classText(row.classNames)).joinToString(" · "),
        onClick = onClick,
        leading = { DhAvatar(row.studentName) },
        trailing = {
            Amount(row.outstandingAmount)
            DhChevron()
        },
    )
}

@Composable
internal fun dueText(due: DueState): String = when (due) {
    is DueState.Overdue -> stringResource(R.string.debts_overdue_days, due.days)
    DueState.Today -> stringResource(R.string.debts_due_today)
    is DueState.Due -> stringResource(R.string.debts_due_on, DM.format(due.date))
}

@Composable
internal fun classText(names: List<String>): String = names.joinToString(", ").ifEmpty { stringResource(R.string.debts_no_class) }

@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Dòng nhãn và giá trị trong thẻ; nhãn xuống dòng, giá trị không bị cắt. */
@Composable
internal fun MoneyLine(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        Text(label, Modifier.weight(1f), style = TeachHubText.body, color = colors.onSurfaceVariant)
        Text(value, style = TeachHubText.bodyBold, color = colors.onSurface)
    }
}

private fun sectionRes(chip: DebtChip): Int = when (chip) {
    DebtChip.All -> R.string.debts_section_all
    DebtChip.Overdue -> R.string.debts_section_overdue
    DebtChip.UpTo30 -> R.string.debts_section_30
    DebtChip.UpTo60 -> R.string.debts_section_60
    DebtChip.Over60 -> R.string.debts_section_over_60
}

private fun emptyRes(chip: DebtChip): Int = when (chip) {
    DebtChip.All -> R.string.debts_none_body
    DebtChip.Overdue -> R.string.debts_empty_overdue
    DebtChip.UpTo30 -> R.string.debts_empty_30
    DebtChip.UpTo60 -> R.string.debts_empty_60
    DebtChip.Over60 -> R.string.debts_empty_over_60
}
