package vn.dayhoc.app.teacher.notifications

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** [T03b] Thông báo (Figma A33 danh sách, A34 trống). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(viewModel: NotificationsViewModel, zone: ZoneId, onBack: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    val today = remember(zone) { LocalDate.now(zone) }
    val listState = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { listState.isNearEnd() } }
    LaunchedEffect(nearEnd, s.items.size) { if (nearEnd) viewModel.loadMore() }

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.notif_title),
                onBack = onBack,
                backDescription = stringResource(R.string.back),
                trailing = {
                    if (s.items.any { it.unread } || s.hiddenUnreadIds.isNotEmpty()) DhTextButton(stringResource(R.string.notif_read_all), viewModel::markAllRead)
                },
            )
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
                s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    repeat(6) { DhSkeletonRow() }
                }
                else -> PullToRefreshBox(isRefreshing = s.refreshing, onRefresh = viewModel::refresh, modifier = Modifier.fillMaxSize()) {
                    val groups = groupByDay(s.items)
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(Dimens.spacingPage),
                        verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
                    ) {
                        if (groups.isEmpty()) {
                            item {
                                Box(Modifier.fillParentMaxSize(), Alignment.Center) {
                                    DhEmptyState(
                                        title = stringResource(R.string.notif_empty_title),
                                        description = stringResource(R.string.notif_empty_body),
                                        actionText = null,
                                        onAction = {},
                                        illustration = DhIllustrationType.Bell,
                                    )
                                }
                            }
                        }
                        groups.forEach { g ->
                            item(key = "h-${g.day}") { SectionHeader(g.day, today) }
                            itemsIndexed(g.items, key = { _, it -> it.id }) { _, n -> NotificationRow(n) { viewModel.markRead(n.id) } }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListState.isNearEnd(): Boolean {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull()?.index ?: return false
    return last >= info.totalItemsCount - 4
}

@Composable
private fun SectionHeader(day: LocalDate, today: LocalDate) {
    val text = when (day) {
        today -> stringResource(R.string.notif_today)
        today.minusDays(1) -> stringResource(R.string.notif_yesterday)
        else -> DMY.format(day)
    }
    Text(text.uppercase(Locale.ROOT), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NotificationRow(n: NotificationItem, onClick: () -> Unit) {
    val t = n.titleArgs
    val title = when (n.kind) {
        NotificationKind.AbsenceReported -> stringResource(R.string.notif_absence_reported, t[0], t[1])
        NotificationKind.PaymentClaim -> stringResource(R.string.notif_payment_claim)
        NotificationKind.BillingReady -> stringResource(R.string.notif_billing_ready, t[0])
        NotificationKind.TaxThreshold -> stringResource(R.string.notif_tax_threshold, t[0], t[1])
        NotificationKind.SubscriptionExpiring -> stringResource(R.string.notif_sub_expiring, t[0])
        NotificationKind.SubscriptionActivated -> stringResource(R.string.notif_sub_activated)
        NotificationKind.StudentAbsent -> stringResource(R.string.notif_student_absent, t[0], t[1])
        NotificationKind.AbsentCorrection -> stringResource(R.string.notif_absent_correction, t[0])
        NotificationKind.ScheduleChanged -> stringResource(R.string.notif_schedule_changed, t[0])
    }
    val reason = when (n.reason) {
        "sick" -> R.string.attendance_reason_sick
        "family" -> R.string.attendance_reason_family
        "other" -> R.string.attendance_reason_other
        else -> null
    }
    val subtitle = when {
        n.kind == NotificationKind.BillingReady -> stringResource(R.string.notif_billing_ready_sub, n.subtitleArgs[0], n.subtitleArgs[1])
        n.kind == NotificationKind.AbsenceReported && reason != null -> stringResource(R.string.notif_absence_reason, stringResource(reason), n.time)
        else -> n.time
    }
    val fallback = stringResource(R.string.notif_avatar_fallback)
    DhListRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        highlighted = n.unread,
        singleLine = true,
        leading = { DhAvatar(n.avatarName ?: fallback) },
        trailing = {
            Icon(painterResource(R.drawable.ic_arrow_right), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}
