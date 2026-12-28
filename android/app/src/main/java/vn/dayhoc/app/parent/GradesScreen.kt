package vn.dayhoc.app.parent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextWithChips
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.core.format.formatAverage
import vn.dayhoc.app.core.format.formatDecimal
import vn.dayhoc.app.core.format.savedAtText

private val DAY_MONTH = DateTimeFormatter.ofPattern("dd/MM")
private val DAY_MONTH_YEAR = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** Khối Điểm ở tab Con (P02, Figma H01) của [studentId]. Không có lớp nào thì ẩn. */
@Composable
internal fun GradesBlock(s: FamilyGradesUiState, studentId: String, zone: ZoneId, onRetry: () -> Unit, onOpen: (FamilyGradeClassDto) -> Unit) {
    val classes = s.classes?.takeIf { s.studentId == studentId }?.let(::gradeClasses)
    if (classes?.isEmpty() == true) return
    val failed = s.failed && s.studentId == studentId
    val today = LocalDate.now(zone)
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        DhSectionLabel(stringResource(R.string.parent_grades_section))
        when {
            classes != null -> DhListGroup {
                classes.forEach { c ->
                    val open = c.items.isNotEmpty()
                    // Dòng không chạm được thì không tự gộp: TalkBack đọc rời tên lớp với "Chưa có điểm".
                    DhListRow(c.className, if (open) Modifier else Modifier.semantics(mergeDescendants = true) {}, subtitle = classSubtitle(c, today), onClick = if (open) ({ onOpen(c) }) else null, trailing = if (open) ({ DhChevron() }) else null)
                }
            }
            failed -> DhCard {
                Text(stringResource(R.string.parent_grades_block_failed), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DhTextButton(stringResource(R.string.retry), onRetry)
            }
            else -> DhSkeletonRow()
        }
    }
}

@Composable
private fun classSubtitle(c: FamilyGradeClassDto, today: LocalDate): String {
    val average = c.average?.let { stringResource(R.string.parent_grades_average_of, formatAverage(it)) } ?: stringResource(R.string.parent_grades_none)
    val latest = if (c.old || c.average == null) null else latestGradeDay(c.items, today)
    return listOfNotNull(
        oldClassLabel(c),
        average,
        latest?.let { stringResource(R.string.parent_grades_latest, DAY_MONTH.format(it)) },
    ).joinToString(" · ")
}

@Composable
private fun oldClassLabel(c: FamilyGradeClassDto): String? = when (c.status) {
    "left" -> stringResource(R.string.parent_grades_left)
    "archived" -> stringResource(R.string.parent_grades_archived)
    else -> null
}

/**
 * [P20] Điểm của một con ở một lớp (Figma H02–H04). [itemId]: đầu điểm của tin "có điểm mới", cuộn tới và tô.
 * [onRefused]: máy chủ không cho xem con này nữa. [onClassGone]: lớp không còn điểm nào.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChildGradesScreen(
    vm: FamilyGradesViewModel,
    studentId: String,
    studentName: String,
    classId: String,
    className: String,
    itemId: String?,
    online: StateFlow<Boolean>,
    zone: ZoneId,
    onBack: () -> Unit,
    onRefused: () -> Unit,
    onClassGone: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    // Kho điểm dùng chung với tab Con: chưa phải con của màn này thì coi như đang tải.
    val s = if (state.studentId == studentId) state else FamilyGradesUiState(studentId, loading = true)
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(vm, lifecycle, studentId, hasNetwork) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.show(studentId) } }

    val snackbar = remember { SnackbarHostState() }
    var told by rememberSaveable { mutableStateOf(false) }
    val opened = openedGrade(s, classId, itemId)
    val goneText = stringResource(R.string.parent_grades_gone)
    LaunchedEffect(s.gone) { if (s.gone) onRefused() }
    LaunchedEffect(opened) { if (opened == OpenedGrade.ClassGone) onClassGone() }
    LaunchedEffect(opened == OpenedGrade.ItemGone) {
        if (opened != OpenedGrade.ItemGone || told) return@LaunchedEffect
        told = true
        snackbar.showSnackbar(goneText)
    }

    val data = s.classes?.firstOrNull { it.classId == classId }?.takeIf { it.items.isNotEmpty() }
    val offline = !hasNetwork || s.offline
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.parent_grades_title, data?.className ?: className),
                subtitle = studentName.ifEmpty { null },
                onBack = onBack,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when {
                data != null -> {
                    if (offline || s.stale) SavedGradesBanner(s, offline, zone)
                    PullToRefreshBox(s.loading, vm::refresh, Modifier.weight(1f)) { ClassGrades(data, itemId) }
                }
                // Bản lưu chưa có lớp của tin thì như chưa có gì để xem.
                s.failed || (s.offline || s.stale) && !s.loading -> DhEmptyState(
                    title = stringResource(if (offline) R.string.parent_offline_title else R.string.parent_grades_load_failed),
                    description = if (offline) stringResource(R.string.parent_grades_offline_none) else null,
                    actionText = stringResource(R.string.retry),
                    onAction = vm::refresh,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    illustration = DhIllustrationType.Notebook,
                )
                else -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    DhSkeletonCard()
                    repeat(3) { DhSkeletonRow() }
                }
            }
        }
    }
}

/** Đang xem bản tải lần trước. [offline] `false` = có mạng nhưng máy chủ chưa trả lời được. */
@Composable
internal fun SavedGradesBanner(s: FamilyGradesUiState, offline: Boolean, zone: ZoneId) = DhOfflineBanner(
    stringResource(if (offline) R.string.parent_offline_title else R.string.saved_stale_title),
    stringResource(R.string.grades_saved_at, savedAtText(s.loadedAt, zone)),
)

@Composable
private fun ClassGrades(c: FamilyGradeClassDto, itemId: String?) {
    val colors = MaterialTheme.colorScheme
    val target = remember { BringIntoViewRequester() }
    var scrolled by rememberSaveable { mutableStateOf(false) }
    val found = c.items.any { it.id == itemId }
    LaunchedEffect(found) {
        if (!found || scrolled) return@LaunchedEffect
        scrolled = true
        target.bringIntoView()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        DhCard {
            DhTextWithChips(chips = { oldClassLabel(c)?.let { DhChip(it, style = DhChipStyle.Dashed) } }) {
                Text(stringResource(R.string.parent_grades_average), style = TeachHubText.body, color = colors.onSurfaceVariant)
            }
            Text(c.average?.let(::formatAverage) ?: stringResource(R.string.parent_grades_none), style = if (c.average == null) TeachHubText.h3 else TeachHubText.h1, color = colors.onSurface)
            if (c.average != null) Text(stringResource(R.string.parent_grades_average_note), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        DhSectionLabel(stringResource(R.string.parent_grades_list))
        DhListGroup {
            // Khung nhóm vẽ đè lên mép 1,5 của dòng: dòng tô lùi vào để thấy đủ viền.
            c.items.forEach { g -> GradeRow(g, isNew = g.id == itemId, if (g.id == itemId) Modifier.bringIntoViewRequester(target).padding(1.5.dp) else Modifier) }
        }
    }
}

@Composable
private fun GradeRow(g: FamilyGradeDto, isNew: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val stacked = stackedText()
    val kind = when (g.kind) {
        "homework" -> R.string.grade_kind_homework
        "test" -> R.string.grade_kind_test
        "mock_exam" -> R.string.grade_kind_mock_exam
        else -> null
    }
    val score: @Composable () -> Unit = {
        if (isNew) DhChip(stringResource(R.string.parent_grades_new))
        if (g.score == null) Text(stringResource(R.string.parent_grades_none), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        else Text("${formatDecimal(g.score)}/${formatDecimal(g.scale)}", style = TeachHubText.bodyBold, color = colors.onSurface)
    }
    DhListRow(
        title = g.name,
        // Dòng không chạm được: TalkBack đọc cả dòng một lần.
        modifier = modifier.semantics(mergeDescendants = true) {},
        subtitle = listOfNotNull(
            kind?.let { stringResource(it) },
            gradeDay(g)?.let(DAY_MONTH_YEAR::format) ?: g.date,
            if (g.weight == 1.0) null else stringResource(R.string.grade_item_weight, formatDecimal(g.weight)),
        ).joinToString(" · "),
        highlighted = isNew,
        verticalAlignment = Alignment.Top,
        below = {
            if (stacked) Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) { score() }
            g.comment?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.parent_grades_comment, it), style = TeachHubText.body, color = colors.onSurface) }
        },
        trailing = if (stacked) null else ({ Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) { score() } }),
    )
}
