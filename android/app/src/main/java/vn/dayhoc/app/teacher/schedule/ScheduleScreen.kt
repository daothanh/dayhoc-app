package vn.dayhoc.app.teacher.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhTextWithChips
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.teacher.classes.SelectInput
import vn.dayhoc.app.teacher.onboarding.DateDialog
import vn.dayhoc.app.teacher.onboarding.TimeDialog
import vn.dayhoc.app.teacher.today.SessionKind
import vn.dayhoc.app.teacher.today.NothingSaved
import vn.dayhoc.app.teacher.today.SavedDataBanner
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.formatUpdatedAt
import vn.dayhoc.app.core.format.formatShortDay
import vn.dayhoc.app.teacher.today.formatSheetDay
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.teacher.today.formatTimeRange
import vn.dayhoc.app.teacher.today.mergePending

/**
 * [T05] Lịch — Ngày (Figma D01, D30, D31): hàng tuần ‹ ›, dải 7 ngày có chấm, danh sách buổi của ngày chọn.
 * Chạm buổi → [onSession] (sheet T05a).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleContent(
    state: ScheduleUiState,
    zone: ZoneId,
    onSelect: (LocalDate) -> Unit,
    onShiftWeek: (Long) -> Unit,
    onRefresh: () -> Unit,
    onSession: (TodaySession) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sessions = state.sessions?.let { mergePending(it, state.pending, state.syncFailed, state.awaitingUpgrade) }
    Column(Modifier.fillMaxSize()) {
        SavedDataBanner(state.offline, state.stale)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.spacingPage, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DhIconButton(R.drawable.ic_arrow_right, stringResource(R.string.schedule_prev_week), { onShiftWeek(-1) }, Modifier.rotate(180f))
            Text(weekLabel(state.week), style = TeachHubText.bodyBold, color = colors.onSurface, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            DhIconButton(R.drawable.ic_arrow_right, stringResource(R.string.schedule_next_week), { onShiftWeek(1) })
        }
        DayStrip(state.week, state.selected, sessions?.let { dotsByDay(it, zone) }.orEmpty(), LocalDate.now(zone), onSelect)
        if (state.usingSaved && state.updatedAt != null) {
            Text(
                stringResource(R.string.saved_updated, formatUpdatedAt(state.updatedAt, Instant.now(), zone)),
                Modifier.padding(horizontal = Dimens.spacingPage).padding(top = 8.dp),
                style = TeachHubText.caption,
                color = colors.onSurfaceVariant,
            )
        }
        val day = sessions?.filter { dayOf(it, zone) == state.selected }
        PullToRefreshBox(isRefreshing = state.loading && sessions != null, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Dimens.spacingPage, end = Dimens.spacingPage, top = 8.dp, bottom = Dimens.spacingPage + DhBottomNavHeight),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                item {
                    Text(formatSheetDay(state.selected).uppercase(Locale.ROOT), style = TeachHubText.section, color = colors.onSurfaceVariant)
                }
                when {
                    day == null && state.nothingSaved -> item { NothingSaved(onRefresh) }
                    day != null && state.usingSaved && state.savedDays?.contains(state.selected) == false -> item {
                        DhEmptyState(stringResource(R.string.saved_day_missing), null, stringResource(R.string.retry), onRefresh)
                    }
                    day == null && state.failed -> item {
                        DhEmptyState(stringResource(R.string.today_load_failed), null, stringResource(R.string.today_retry), onRefresh)
                    }
                    day == null -> items(3) { DhSkeletonCard() }
                    day.isEmpty() -> item {
                        DhEmptyState(stringResource(R.string.schedule_empty_title), stringResource(R.string.schedule_empty_body), null, {})
                    }
                    else -> {
                        val clash = conflicts(day)
                        items(day, key = { it.id }) { s -> SessionRow(s, zone, clash[s.id], onSession) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayStrip(week: LocalDate, selected: LocalDate, dots: Map<LocalDate, Int>, today: LocalDate, onSelect: (LocalDate) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        weekDays(week).forEach { d ->
            val isSelected = d == selected
            val fg = if (isSelected) colors.onPrimary else colors.onSurface
            Column(
                Modifier
                    .weight(1f)
                    .height(64.dp)
                    .clip(RoundedCornerShape(Dimens.cardRadius))
                    .then(if (isSelected) Modifier.background(colors.primary) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(d) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(weekdayShort(d.dayOfWeek), style = TeachHubText.caption, color = if (isSelected) fg else colors.onSurfaceVariant)
                Text(
                    "%02d".format(d.dayOfMonth),
                    style = TeachHubText.h3,
                    color = fg,
                    textDecoration = if (d == today) TextDecoration.Underline else null,
                )
                Row(Modifier.height(6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(dots[d] ?: 0) {
                        Box(Modifier.size(4.dp).clip(CircleShape).background(if (isSelected) fg else colors.secondary))
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(s: TodaySession, zone: ZoneId, clashWith: String?, onSession: (TodaySession) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val cancelled = s.kind == SessionKind.Cancelled
    val stacked = stackedText()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Chữ lớn: cột giờ hẹp làm "18:00" gãy đôi, mà giờ đã có trong thẻ.
        if (!stacked) Text(formatTime(s.start, zone), style = TeachHubText.caption, color = colors.onSurfaceVariant, modifier = Modifier.width(48.dp).padding(top = 14.dp))
        val subtitle = buildList {
            add(formatTimeRange(s.start, s.end, zone))
            if (cancelled) {
                add(stringResource(R.string.schedule_not_charged))
            } else if (s.showsNeedsNetwork) {
                add(stringResource(R.string.session_no_roster))
            } else {
                s.enrolled?.let { add(stringResource(R.string.today_students, it)) }
                s.location?.let { add(it) }
            }
        }.joinToString(" · ")
        val maxLines = if (stacked) Int.MAX_VALUE else 1
        DhCard(
            Modifier.weight(1f),
            style = if (cancelled || s.kind == SessionKind.Taught) DhCardStyle.Muted else DhCardStyle.Default,
            onClick = { onSession(s) },
        ) {
            DhTextWithChips(chips = {
                if (s.isMakeup) DhChip(stringResource(R.string.today_chip_makeup))
                when {
                    cancelled -> DhChip(stringResource(R.string.today_chip_cancelled), style = DhChipStyle.DangerFilled)
                    s.showsNeedsNetwork -> DhChip(stringResource(R.string.session_chip_needs_network))
                    clashWith != null -> DhChip(stringResource(R.string.schedule_conflict, clashWith), style = DhChipStyle.Warning)
                    s.kind == SessionKind.Taught -> if (!s.pending) DhChip(stringResource(R.string.today_chip_taught), style = DhChipStyle.Success)
                    s.kind == SessionKind.Teaching -> DhChip(stringResource(R.string.today_chip_teaching), style = DhChipStyle.Filled)
                    s.kind == SessionKind.Missed -> DhChip(stringResource(R.string.today_chip_missed), style = DhChipStyle.Filled)
                    else -> DhChip(stringResource(R.string.today_chip_upcoming))
                }
            }) {
                Text(
                    s.className,
                    style = TeachHubText.bodyBold,
                    color = colors.onSurface,
                    maxLines = maxLines,
                    textDecoration = if (cancelled) TextDecoration.LineThrough else null,
                )
                Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant, maxLines = maxLines)
            }
            if (s.syncFailed) {
                DhChip(stringResource(R.string.today_chip_sync_failed), style = DhChipStyle.Danger)
            } else if (s.awaitingUpgrade) {
                DhChip(stringResource(R.string.today_chip_awaiting_upgrade), style = DhChipStyle.Warning)
            } else if (s.pending) {
                DhChip(stringResource(R.string.today_chip_pending), style = DhChipStyle.Dashed)
            }
        }
    }
}

private fun hm(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)

/**
 * [T05b] Dời buổi / Tạo buổi bù (Figma D03), toàn màn. Giữ thời lượng buổi gốc; giờ mặc định = giờ buổi gốc.
 * [onConfirm] nhận `startsAt` ISO 8601.
 */
@Composable
fun SessionChangeScreen(
    session: TodaySession,
    makeup: Boolean,
    zone: ZoneId,
    busy: Boolean,
    onClose: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val origin = session.start.atZone(zone)
    val minutes = Duration.between(session.start, session.end).toMinutes()
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var time by remember { mutableStateOf(origin.toLocalTime().withSecond(0).withNano(0)) }
    var picking by remember { mutableStateOf<String?>(null) }
    val d = date
    val future = d != null && isFuture(d, time, zone, Instant.now())
    // Giữ nguyên ngày giờ cũ thì không có gì để dời.
    val same = d == origin.toLocalDate() && time == origin.toLocalTime().withSecond(0).withNano(0)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                DhAppBar(
                    title = stringResource(if (makeup) R.string.schedule_makeup_title else R.string.schedule_reschedule_title, session.className),
                    onBack = onClose,
                    backDescription = stringResource(R.string.session_sheet_close),
                    backIcon = R.drawable.ic_close,
                )
            },
            bottomBar = {
                DhBottomActionBar {
                    DhPrimaryButton(
                        text = stringResource(if (makeup) R.string.schedule_confirm_makeup else R.string.schedule_confirm_reschedule),
                        loading = busy,
                        enabled = future && !same,
                        onClick = { if (d != null) onConfirm(startsAtIso(d, time, zone)) },
                    )
                }
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                val originLine = "${formatShortDay(origin.toLocalDate())} · ${formatTimeRange(session.start, session.end, zone)}"
                Text(stringResource(R.string.schedule_original, originLine), style = TeachHubText.body, color = colors.onSurfaceVariant)
                Label(stringResource(R.string.schedule_new_date) + " *")
                SelectInput(
                    value = d?.let { "${formatShortDay(it)}/${it.year}" }.orEmpty(),
                    placeholder = stringResource(R.string.schedule_new_date_hint),
                    isError = false,
                    onClick = { picking = "date" },
                    leadingIcon = R.drawable.ic_calendar_blank,
                )
                Label(stringResource(R.string.schedule_start) + " *")
                SelectInput(
                    value = stringResource(R.string.schedule_start_value, hm(time), minutes.toInt()),
                    placeholder = null,
                    isError = d != null && !future,
                    onClick = { picking = "time" },
                )
                if (d != null && !future) Text(stringResource(R.string.schedule_past), style = TeachHubText.caption, color = colors.error)
                if (d != null) {
                    val span = "${hm(time)}–${hm(time.plusMinutes(minutes))}"
                    Text(stringResource(R.string.schedule_preview).uppercase(Locale.ROOT), style = TeachHubText.section, color = colors.onSurfaceVariant)
                    Surface(shape = RoundedCornerShape(Dimens.cardRadius), color = colors.surfaceContainerLow) {
                        Text(
                            if (makeup) {
                                stringResource(R.string.schedule_preview_makeup, session.className, formatShortDay(d), span)
                            } else {
                                stringResource(R.string.schedule_preview_reschedule, session.className, formatShortDay(origin.toLocalDate()), formatShortDay(d), span)
                            },
                            style = TeachHubText.body,
                            color = colors.onSurface,
                            modifier = Modifier.fillMaxWidth().padding(Dimens.spacingContent),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        when (picking) {
            "date" -> DateDialog(initial = d ?: maxOf(origin.toLocalDate(), LocalDate.now(zone)), onDismiss = { picking = null }) { date = it }
            "time" -> TimeDialog(hm(time), onDismiss = { picking = null }) { time = LocalTime.parse(it) }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, style = TeachHubText.label, color = MaterialTheme.colorScheme.onSurface)

/** [T05c] Dialog hủy buổi (Figma D05). */
@Composable
fun CancelSessionDialog(session: TodaySession, zone: ZoneId, busy: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(Dimens.sheetRadius), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                Text(stringResource(R.string.schedule_cancel_title, formatShortDay(session.start.atZone(zone).toLocalDate())), style = TeachHubText.h3)
                Text(stringResource(R.string.schedule_cancel_body), style = TeachHubText.body)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                    DhSecondaryButton(stringResource(R.string.schedule_cancel_no), onDismiss, Modifier.weight(1f))
                    DhPrimaryButton(stringResource(R.string.schedule_cancel_yes), onConfirm, Modifier.weight(1f), loading = busy)
                }
            }
        }
    }
}
