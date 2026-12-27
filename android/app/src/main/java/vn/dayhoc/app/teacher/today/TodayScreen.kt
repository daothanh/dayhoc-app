package vn.dayhoc.app.teacher.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import vn.dayhoc.app.core.format.formatShortDay
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhBellButton
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhTextWithChips
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.teacher.attendance.AttendanceFollowUp
import vn.dayhoc.app.teacher.attendance.FollowUpCard
import vn.dayhoc.app.teacher.onboarding.OnboardingStep

/**
 * Nội dung dưới App Bar của [T03] Hôm nay. Chạm thẻ → [onSession] (sheet T05a), nút "Điểm danh" và thẻ đã điểm danh → [onAttendance] (T04).
 * [onOverdue]: dòng "Học sinh quá hạn" → Công nợ, chip Quá hạn (T11).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayContent(
    state: TodayUiState,
    zone: ZoneId,
    onRefresh: () -> Unit,
    onOverdue: () -> Unit,
    onSession: (TodaySession) -> Unit,
    onAttendance: (TodaySession) -> Unit,
    onOpenSchedule: () -> Unit,
    onContinueSetup: (OnboardingStep) -> Unit,
    followUps: List<AttendanceFollowUp> = emptyList(),
    onFollowUpRead: (AttendanceFollowUp) -> Unit = {},
    onFollowUpDebts: (AttendanceFollowUp) -> Unit = {},
) {
    val data = state.data
    // Giờ trôi qua thì thẻ buổi tự chuyển trạng thái; sang ngày mới thì tải lại.
    var now by remember { mutableStateOf(Instant.now()) }
    val latestRefresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(zone) {
        while (true) {
            delay(60_000)
            now = Instant.now()
            if (LocalDate.now(zone) != state.data?.date) latestRefresh()
        }
    }
    Column(Modifier.fillMaxSize()) {
        SavedDataBanner(state.offline, state.stale)
        when {
            data == null && state.nothingSaved -> NothingSaved(onRefresh)
            data == null && state.failed -> DhEmptyState(
                title = stringResource(R.string.today_load_failed),
                description = null,
                actionText = stringResource(R.string.today_retry),
                onAction = onRefresh,
            )
            data == null -> Skeleton()
            else -> PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(Dimens.spacingPage).plusBottom(DhBottomNavHeight),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    item {
                        val line = formatDateLine(data.date)
                        Caption(if (state.usingSaved) stringResource(R.string.saved_date_updated, line, formatUpdatedAt(data.updatedAt, now, zone)) else line)
                    }
                    items(followUps) { f -> FollowUpCard(f, { onFollowUpRead(f) }) { onFollowUpDebts(f) } }
                    val sessions = arrange(data.sessions, now, state.pending, state.syncFailed, state.awaitingUpgrade)
                    if (sessions.isEmpty()) {
                        item { EmptyToday(data.next, canCreate = !state.usingSaved, onOpenSchedule) { onContinueSetup(OnboardingStep.SetSchedule) } }
                    } else {
                        item { Section(stringResource(R.string.today_section_sessions, sessions.size)) }
                        items(sessions, key = { it.id }) { SessionCard(it, zone, onSession, onAttendance) }
                    }
                    val setup = bannerSteps(data.setupSteps, sessions.isEmpty(), data.next)
                    if (setup.isNotEmpty()) item { SetupBanner(setup, onContinueSetup) }
                    val overdue = data.overdue
                    if (overdue != null && overdue.studentCount > 0) {
                        item { Section(stringResource(R.string.today_section_todo)) }
                        item {
                            DhListRow(
                                title = stringResource(R.string.today_overdue_title),
                                subtitle = stringResource(R.string.today_overdue_total, formatVnd(overdue.totalAmount)),
                                description = stringResource(R.string.today_overdue_a11y, overdue.studentCount, formatVnd(overdue.totalAmount).removeSuffix(" đ")),
                                onClick = onOverdue,
                                trailing = { DhChip(overdue.studentCount.toString(), style = DhChipStyle.Counter) },
                            )
                        }
                    }
                    if (state.usingSaved) item { Caption(stringResource(R.string.today_saved_footer)) }
                }
            }
        }
    }
}

/** Banner khi đang hiện dữ liệu lưu (Figma M22): mất mạng, hoặc có mạng mà server lỗi hay chậm. */
@Composable
internal fun SavedDataBanner(offline: Boolean, stale: Boolean) {
    if (offline) DhOfflineBanner(stringResource(R.string.today_offline_title), stringResource(R.string.today_offline_body))
    else if (stale) DhOfflineBanner(stringResource(R.string.saved_stale_title), stringResource(R.string.saved_stale_body))
}

/** Mất mạng mà máy chưa lưu lịch. */
@Composable
internal fun NothingSaved(onRetry: () -> Unit) =
    DhEmptyState(stringResource(R.string.saved_none_title), stringResource(R.string.saved_none_body), stringResource(R.string.retry), onRetry)

private fun PaddingValues.plusBottom(extra: androidx.compose.ui.unit.Dp) =
    PaddingValues(start = calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), top = calculateTopPadding(),
        end = calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), bottom = calculateBottomPadding() + extra)

@Composable
private fun Caption(text: String) =
    Text(text, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Section(text: String) =
    Text(text.uppercase(Locale.ROOT), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Skeleton() {
    Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        DhSkeletonText()
        repeat(3) { DhSkeletonCard() }
        repeat(3) { DhSkeletonRow() }
    }
}

@Composable
private fun SessionCard(s: TodaySession, zone: ZoneId, onSession: (TodaySession) -> Unit, onAttendance: (TodaySession) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = when (s.kind) {
        SessionKind.Teaching, SessionKind.Missed -> DhCardStyle.Emphasis
        SessionKind.Upcoming -> DhCardStyle.Default
        SessionKind.Taught, SessionKind.Cancelled -> DhCardStyle.Muted
    }.let { if (s.showsNeedsNetwork && it == DhCardStyle.Emphasis) DhCardStyle.Default else it }
    val subtitle = buildList {
        add(formatTimeRange(s.start, s.end, zone))
        if (s.showsNeedsNetwork) {
            add(stringResource(R.string.session_no_roster))
        } else {
            s.enrolled?.let { add(stringResource(R.string.today_students, it)) }
            s.location?.let { add(it) }
        }
    }.joinToString(" · ")
    val maxLines = if (stackedText()) Int.MAX_VALUE else 1
    DhCard(style = style, onClick = { if (s.kind == SessionKind.Taught) onAttendance(s) else onSession(s) }) {
        DhTextWithChips(chips = {
            if (s.isMakeup) DhChip(stringResource(R.string.today_chip_makeup))
            if (s.showsNeedsNetwork) DhChip(stringResource(R.string.session_chip_needs_network))
            else when (s.kind) {
                SessionKind.Teaching -> DhChip(stringResource(R.string.today_chip_teaching), style = DhChipStyle.Filled)
                SessionKind.Missed -> DhChip(stringResource(R.string.today_chip_missed), style = DhChipStyle.Filled)
                SessionKind.Upcoming -> DhChip(stringResource(R.string.today_chip_upcoming))
                SessionKind.Cancelled -> DhChip(stringResource(R.string.today_chip_cancelled))
                SessionKind.Taught -> if (!s.pending) DhChip(
                    if (s.attended != null && s.total != null) {
                        stringResource(R.string.today_chip_taught_count, s.attended, s.total)
                    } else {
                        stringResource(R.string.today_chip_taught)
                    },
                    style = DhChipStyle.Success,
                )
            }
        }) {
            Text(s.className, style = TeachHubText.bodyBold, color = colors.onSurface, maxLines = maxLines)
            Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant, maxLines = maxLines)
        }
        // Lô chờ đồng bộ: phụ huynh chưa được báo (US-3.5), đọc từ outbox nên không cần mạng.
        if (s.syncFailed) DhChip(stringResource(R.string.today_chip_sync_failed), style = DhChipStyle.Danger)
        else if (s.awaitingUpgrade) DhChip(stringResource(R.string.today_chip_awaiting_upgrade), style = DhChipStyle.Warning)
        else if (s.pending) DhChip(stringResource(R.string.today_chip_pending), style = DhChipStyle.Dashed)
        if (style == DhCardStyle.Emphasis) DhPrimaryButton(stringResource(R.string.today_attendance), { onAttendance(s) })
    }
}

@Composable
private fun SetupBanner(steps: List<OnboardingStep>, onContinue: (OnboardingStep) -> Unit) {
    val addStudents = stringResource(R.string.today_setup_add_students)
    val setSchedule = stringResource(R.string.today_setup_set_schedule)
    val names = steps.joinToString(" · ") { if (it == OnboardingStep.AddStudents) addStudents else setSchedule }
    DhInfoBanner(
        title = stringResource(R.string.today_setup_title, steps.size),
        description = names,
        actionText = stringResource(R.string.today_setup_continue),
        onAction = { onContinue(steps.first()) },
    )
}

/** [canCreate] `false` (mất mạng): không mời tạo lịch. */
@Composable
private fun EmptyToday(next: NextSession?, canCreate: Boolean, onOpenSchedule: () -> Unit, onCreateSchedule: () -> Unit) {
    val title = stringResource(R.string.today_empty_title)
    when (emptyVariant(next)) {
        EmptyVariant.NextSession -> DhEmptyState(
            title,
            stringResource(R.string.today_empty_next, next!!.className, formatShortDay(next.day), next.time),
            stringResource(R.string.today_empty_action),
            onOpenSchedule,
        )
        EmptyVariant.NoSchedule -> DhEmptyState(
            title,
            stringResource(R.string.today_empty_none).takeIf { canCreate },
            stringResource(R.string.today_empty_create).takeIf { canCreate },
            onCreateSchedule,
            illustration = DhIllustrationType.CalendarPlus,
        )
    }
}
