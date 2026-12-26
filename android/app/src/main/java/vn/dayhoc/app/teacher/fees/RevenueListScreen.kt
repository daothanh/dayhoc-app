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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.network.ApiError

/** [T12b] Khoản thu của tháng [month]. */
@Composable
fun PaymentsScreen(vm: RevenueListViewModel, month: String, onBack: () -> Unit, onOpenInvoice: (String) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val spoken = stringResource(R.string.pay_title_spoken, monthLabel(month))
    Scaffold(
        // Tiêu đề trên thanh viết ngắn để không bị cắt khi chữ lớn; TalkBack đọc tên màn đầy đủ lúc mở.
        Modifier.semantics { paneTitle = spoken },
        topBar = { DhAppBar(title = stringResource(R.string.pay_title, monthLabel(month)), onBack = onBack, backDescription = stringResource(R.string.back)) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        RevenueList(
            vm, snackbar, stringResource(R.string.pay_total), stringResource(R.string.pay_empty), onOpenInvoice, Modifier.padding(padding),
        )
    }
}

/** Tổng, các khoản thu và "Xem thêm". Tải lại mỗi lần hiện ra (mở màn, quay về từ hóa đơn). */
@Composable
internal fun RevenueList(
    vm: RevenueListViewModel,
    snackbar: SnackbarHostState,
    totalLabel: String,
    emptyText: String,
    onOpenInvoice: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Ghi chú cuối danh sách. */
    note: String? = null,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    RefreshFailedEffect(s.refreshError, snackbar, vm::refreshErrorShown)
    val total = s.totalAmount
    val error = s.error
    when {
        error != null -> DhEmptyState(
            title = stringResource(if (error == ApiError.Network) R.string.ov_offline_title else R.string.pay_failed),
            description = if (error == ApiError.Network) stringResource(R.string.pay_offline_body) else null,
            actionText = stringResource(R.string.retry),
            onAction = vm::refresh,
            modifier = modifier,
            illustration = DhIllustrationType.Wallet,
        )
        total == null -> Column(modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            DhSkeletonCard()
            repeat(5) { DhSkeletonRow() }
        }
        else -> LazyColumn(
            modifier.fillMaxSize(),
            contentPadding = PaddingValues(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            item {
                DhCard {
                    Column {
                        Caption(totalLabel)
                        Text(signedVnd(total), style = TeachHubText.h1, color = MaterialTheme.colorScheme.onSurface)
                        if (s.total > 0) Caption(stringResource(R.string.pay_count, s.total))
                    }
                }
            }
            if (s.entries.isEmpty()) {
                item { Caption(emptyText) }
            } else {
                // shortcut: cả nhóm là một item (khung bo chung) nên dựng hết các dòng, tách theo trang khi có người mở tới vài trăm dòng.
                item { DhListGroup { s.entries.forEach { EntryRow(it, onOpenInvoice) } } }
            }
            if (s.hasMore) item { More(s, vm::more) }
            if (note != null) item { Caption(note) }
        }
    }
}

@Composable
private fun More(s: RevenueListUiState, onMore: () -> Unit) = when {
    s.loadingMore -> Box(Modifier.fillMaxWidth(), Alignment.Center) { DhSpinner() }
    s.moreFailed -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Caption(stringResource(R.string.pay_more_failed), Modifier.weight(1f))
        DhTextButton(stringResource(R.string.retry), onMore)
    }
    else -> DhSecondaryButton(stringResource(R.string.pay_more), onMore, Modifier.fillMaxWidth())
}

@Composable
private fun EntryRow(e: RevenueEntryDto, onOpen: (String) -> Unit) {
    val method = stringResource(
        when (e.method) {
            PayMethod.Transfer.wire -> R.string.debt_method_transfer
            PayMethod.Cash.wire -> R.string.debt_method_cash
            else -> R.string.pay_method_other
        },
    )
    val subtitle = listOfNotNull(parseDay(e.entryDate)?.let(DM::format) ?: e.entryDate, method, e.invoiceCode).joinToString(" · ")
    MoneyRow(
        title = if (e.reversal) stringResource(R.string.pay_reversal, e.studentName) else e.studentName,
        subtitle = subtitle,
        amount = e.amount,
        onClick = { onOpen(e.invoiceId) },
        onClickLabel = stringResource(R.string.debt_open_invoice),
        color = if (e.reversal) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        description = if (e.reversal) stringResource(R.string.pay_reversal_spoken, e.studentName, spokenVnd(e.amount), subtitle) else null,
    )
}
