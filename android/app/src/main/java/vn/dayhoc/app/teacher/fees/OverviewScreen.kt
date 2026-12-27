package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.YearMonth
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhBar
import vn.dayhoc.app.core.designsystem.DhBarChart
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.LocalSuccessColor
import vn.dayhoc.app.core.designsystem.STACKED_BUTTONS_FONT_SCALE
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

/** "tháng 11 năm 2026" cho TalkBack. */
@Composable
private fun spokenMonth(month: String): String = YearMonth.parse(month).let { stringResource(R.string.ov_month_spoken, it.monthValue, it.year) }

/** "600.000 đồng", số âm "trừ 600.000 đồng" cho TalkBack. */
@Composable
internal fun spokenVnd(amount: Long): String =
    stringResource(if (amount < 0) R.string.ov_spoken_minus else R.string.ov_spoken_vnd, plainNumber(if (amount < 0) -amount else amount))

private fun plainNumber(n: Long) = formatVnd(n).removeSuffix(" đ")

@Composable
internal fun stackedText(): Boolean = LocalDensity.current.fontScale >= STACKED_BUTTONS_FONT_SCALE

/** [T12] Mục Tổng quan của tab Học phí. Tải lại mỗi lần hiện ra; [snackbar] của không gian giáo viên, nằm trên Bottom Nav. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewContent(
    vm: OverviewViewModel,
    list: LazyListState,
    snackbar: SnackbarHostState,
    onOpenPeriod: (periodId: String) -> Unit,
    onOpenPayments: (month: String) -> Unit,
    onOpenDebts: () -> Unit,
    onOpenClass: (classId: String) -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    RefreshFailedEffect(s.refreshError, snackbar, vm::refreshErrorShown)
    if (s.dead) {
        DhEmptyState(
            title = stringResource(if (s.offline) R.string.ov_offline_title else R.string.ov_all_failed_title),
            description = stringResource(if (s.offline) R.string.ov_offline_body else R.string.ov_all_failed_body),
            actionText = stringResource(R.string.retry),
            onAction = vm::refresh,
            illustration = DhIllustrationType.Wallet,
        )
        return
    }
    PullToRefreshBox(s.refreshing, vm::pull, Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(
                start = Dimens.spacingPage, end = Dimens.spacingPage, top = Dimens.spacingPage, bottom = Dimens.spacingPage + DhBottomNavHeight,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            item { MonthPicker(s, vm) }
            item { Numbers(s, vm::retryNumbers, onOpenPeriod, onOpenPayments, onOpenDebts) }
            if (s.now != null || !s.numbers.failed) item { Caption(stringResource(R.string.ov_explain)) }
            item { DhSectionLabel(stringResource(R.string.ov_class_section)) }
            item { Classes(s.classes, vm::retryClasses, onOpenClass) }
            item { Chart(s, vm::retryChart, vm::pick) }
        }
    }
}

/** Làm mới lỗi khi đã có số: báo một lần, số cũ còn nguyên. */
@Composable
internal fun RefreshFailedEffect(failed: Boolean, snackbar: SnackbarHostState, onShown: () -> Unit) {
    val text = stringResource(R.string.ov_refresh_failed)
    LaunchedEffect(failed) {
        if (!failed) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
        snackbar.showSnackbar(text)
        onShown()
    }
}

@Composable
private fun MonthPicker(s: OverviewUiState, vm: OverviewViewModel) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DhIconButton(R.drawable.ic_arrow_back, stringResource(R.string.ov_month_previous), vm::previous, enabled = s.canGoBack)
        val month = s.month
        if (month == null) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) { DhSkeletonBar(120.dp, 12.dp) }
        } else {
            Text(
                stringResource(R.string.ov_month, monthLabel(month)),
                Modifier.weight(1f).semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
                style = TeachHubText.h3,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
        DhIconButton(R.drawable.ic_arrow_right, stringResource(R.string.ov_month_next), vm::next, enabled = s.canGoForward)
    }
}

/** Nội dung một ô; [value] `null` = đang tải. */
private class TileData(
    val label: String,
    val value: String?,
    val note: String?,
    val description: String,
    val color: Color,
    val clickLabel: String? = null,
    val onClick: (() -> Unit)? = null,
)

/** Bốn ô số: hai cột; có số không vừa một dòng, hoặc chữ lớn, thì cả bốn thành một cột. */
@Composable
private fun Numbers(s: OverviewUiState, onRetry: () -> Unit, onOpenPeriod: (String) -> Unit, onOpenPayments: (String) -> Unit, onOpenDebts: () -> Unit) {
    val now = s.now
    if (now == null && s.numbers.failed) return FailedCard(stringResource(R.string.ov_numbers_failed), onRetry)
    val colors = MaterialTheme.colorScheme
    val n = s.numbers.data
    val current = stringResource(R.string.ov_now)
    val month = s.month
    val inMonth = month?.let { " " + spokenMonth(it) }.orEmpty()

    val byMonth = if (s.numbers.failed) null else {
        val billed = n?.billed
        val billedLabel = stringResource(R.string.ov_billed)
        val billedValue = when (billed) {
            null -> null
            Billed.None -> stringResource(R.string.ov_billed_none)
            is Billed.Unsent -> stringResource(R.string.ov_billed_unsent)
            is Billed.Amount -> signedVnd(billed.amount)
        }
        val draft = if (billed is Billed.Unsent || billed is Billed.Amount && billed.hasDrafts) stringResource(R.string.ov_billed_draft) else null
        val collectedLabel = stringResource(R.string.ov_collected)
        listOf(
            TileData(
                billedLabel, billedValue, draft,
                listOfNotNull(billedLabel + inMonth, if (billed is Billed.Amount) spokenVnd(billed.amount) else billedValue?.lowercase(), draft?.lowercase()).joinToString(),
                colors.onSurface, stringResource(R.string.ov_billed_open), billed?.periodId?.let { { onOpenPeriod(it) } },
            ),
            TileData(
                collectedLabel, n?.let { signedVnd(it.collected) }, stringResource(R.string.ov_collected_note),
                listOfNotNull(collectedLabel + inMonth, n?.let { spokenVnd(it.collected) }).joinToString(),
                if (n?.collected == 0L) colors.onSurface else LocalSuccessColor.current,
                stringResource(R.string.ov_collected_open), if (n != null && month != null) ({ onOpenPayments(month) }) else null,
            ),
        )
    }
    val debtLabel = stringResource(R.string.ov_debt)
    val studentsLabel = stringResource(R.string.ov_students)
    val always = listOf(
        TileData(
            debtLabel, now?.let { signedVnd(it.debt) }, current,
            listOfNotNull(debtLabel, now?.let { spokenVnd(it.debt) }, current.lowercase()).joinToString(),
            if (now != null && now.debt > 0) colors.error else colors.onSurface,
            stringResource(R.string.ov_debt_open), if (now != null) onOpenDebts else null,
        ),
        TileData(
            studentsLabel, now?.let { plainNumber(it.students.toLong()) }, current,
            listOfNotNull(studentsLabel, now?.let { plainNumber(it.students.toLong()) }, current.lowercase()).joinToString(),
            colors.onSurface,
        ),
    )
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widest = with(density) {
        (byMonth.orEmpty() + always).maxOf { t -> t.value?.let { measurer.measure(it, TeachHubText.h2, softWrap = false).size.width } ?: 0 }.toDp()
    }
    BoxWithConstraints {
        val stacked = stackedText() || widest > (maxWidth - Dimens.spacingControl) / 2 - Dimens.spacingContent * 2
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            if (byMonth == null) FailedCard(stringResource(R.string.ov_month_failed), onRetry) else TileRow(byMonth, stacked)
            TileRow(always, stacked)
        }
    }
}

@Composable
private fun TileRow(tiles: List<TileData>, stacked: Boolean) {
    if (stacked) {
        tiles.forEach { Tile(it, Modifier) }
    } else {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            tiles.forEach { Tile(it, Modifier.weight(1f).fillMaxHeight()) }
        }
    }
}

@Composable
private fun Tile(t: TileData, modifier: Modifier) {
    DhCard(modifier, onClick = t.onClick, onClickLabel = t.clickLabel) {
        Column(
            Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = t.description },
            verticalArrangement = Arrangement.spacedBy(if (t.value == null) Dimens.spacingControl else 0.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Caption(t.label, Modifier.weight(1f))
                if (t.onClick != null) DhChevron() else Spacer(Modifier.height(20.dp))
            }
            if (t.value == null) {
                DhSkeletonBar(110.dp, 16.dp)
                DhSkeletonBar(80.dp, 9.dp)
            } else {
                Text(t.value, style = TeachHubText.h2, color = t.color)
                if (t.note != null) Caption(t.note)
            }
        }
    }
}

@Composable
private fun FailedCard(text: String, onRetry: () -> Unit) = DhCard {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Caption(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        DhTextButton(stringResource(R.string.retry), onRetry)
    }
}

@Composable
private fun Classes(b: Block<List<ClassRevenueDto>>, onRetry: () -> Unit, onOpen: (String) -> Unit) {
    val rows = b.data
    when {
        b.failed -> FailedCard(stringResource(R.string.ov_class_failed), onRetry)
        rows == null -> DhCard {
            repeat(3) {
                DhSkeletonBar(160.dp, 12.dp)
                DhSkeletonBar(110.dp, 9.dp)
            }
        }
        rows.isEmpty() -> DhCard { Caption(stringResource(R.string.ov_class_empty)) }
        else -> DhListGroup { rows.forEach { ClassRow(it, onOpen) } }
    }
}

@Composable
private fun ClassRow(row: ClassRevenueDto, onOpen: (String) -> Unit) {
    val id = row.classId
    val rate = row.attendancePercent?.let { stringResource(R.string.ov_class_rate, percentText(it)) } ?: stringResource(R.string.ov_class_norate)
    MoneyRow(
        title = if (id == null) stringResource(R.string.ov_class_other) else row.className.orEmpty(),
        subtitle = when {
            id == null -> stringResource(R.string.ov_class_other_note)
            row.archived -> stringResource(R.string.ov_class_archived, rate)
            else -> rate
        },
        amount = row.collectedAmount,
        onClick = id?.let { { onOpen(it) } },
        onClickLabel = stringResource(R.string.ov_class_open),
        end = { if (id != null) DhChevron() else Spacer(Modifier.size(20.dp)) },
    )
}

/** Dòng có số tiền bên phải; chữ lớn thì số tiền xuống dưới tên. */
@Composable
internal fun MoneyRow(
    title: String,
    subtitle: String,
    amount: Long,
    onClick: (() -> Unit)?,
    onClickLabel: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    description: String? = null,
    end: @Composable (() -> Unit)? = null,
) {
    val stacked = stackedText()
    val money: @Composable () -> Unit = { Text(signedVnd(amount), style = TeachHubText.bodyBold, color = color) }
    DhListRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        onClickLabel = onClickLabel,
        description = description,
        below = if (stacked) money else null,
        trailing = {
            if (!stacked) money()
            end?.invoke()
        },
    )
}

@Composable
private fun Chart(s: OverviewUiState, onRetry: () -> Unit, onPick: (String) -> Unit) {
    val months = s.chart.data
    if (s.chart.failed) return FailedCard(stringResource(R.string.ov_chart_failed), onRetry)
    val colors = MaterialTheme.colorScheme
    DhCard {
        Text(stringResource(R.string.ov_chart_title), Modifier.semantics { heading() }, style = TeachHubText.h3, color = colors.onSurface)
        when {
            months == null -> {
                DhSkeletonBar(180.dp, 12.dp)
                DhSkeletonBar(null, 120.dp)
            }
            months.all { it.collectedAmount == 0L } -> Caption(stringResource(R.string.ov_chart_empty))
            else -> {
                val shown = months.firstOrNull { it.month == (s.picked ?: s.month) }
                val hint = stringResource(R.string.ov_chart_hint)
                Text(
                    shown?.let { stringResource(R.string.ov_chart_value, monthLabel(it.month), signedVnd(it.collectedAmount)) } ?: hint,
                    style = TeachHubText.bodyBold,
                    color = colors.onSurface,
                )
                val viewing = stringResource(R.string.ov_chart_viewing)
                val fractions = barFractions(months.map { it.collectedAmount })
                val bars = months.mapIndexed { i, m ->
                    val spoken = spokenMonth(m.month).replaceFirstChar(Char::uppercase) + ", " + spokenVnd(m.collectedAmount)
                    DhBar(
                        stringResource(R.string.ov_chart_label, YearMonth.parse(m.month).monthValue),
                        fractions[i],
                        if (m.month == s.month) "$spoken, $viewing" else spoken,
                    )
                }
                fun indexOf(month: String?) = months.indexOfFirst { it.month == month }.takeIf { it >= 0 }
                DhBarChart(bars, indexOf(s.month), indexOf(s.picked), { onPick(months[it].month) })
                val range = stringResource(R.string.ov_chart_range, monthLabel(months.first().month), monthLabel(months.last().month))
                Caption(if (shown == null) range else "$range $hint.", Modifier.clearAndSetSemantics {})
            }
        }
    }
}
