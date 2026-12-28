package vn.dayhoc.app.teacher.grades

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhExpandableRow
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.core.format.formatDecimal
import vn.dayhoc.app.core.format.savedAtText
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.teacher.attendance.cleanNote
import vn.dayhoc.app.teacher.classes.DiscardDialog
import vn.dayhoc.app.teacher.classes.SnackEffect
import vn.dayhoc.app.teacher.classes.Str

/** Mục đầu danh sách: banner, rồi đầu cột dính; sau đó là các em. */
private const val FIRST_ROW = 2
private const val COLUMNS = "columns"

/** Bàn phím mở mà danh sách còn thấp hơn mức này thì ẩn thanh Lưu. */
private val LIST_MIN = 200.dp

/** Từ cỡ chữ này nút "Sửa đầu điểm" thành biểu tượng bút. */
private const val ICON_FONT_SCALE = 1.6f

/** Ô điểm rộng theo cỡ chữ tới mức này. */
private const val FIELD_MAX_SCALE = 1.85f

private enum class Leaving { Back, Edit }

@Composable
internal fun gradeStr(): Str {
    val res = LocalResources.current
    return { id, args -> res.getString(id, *args.toTypedArray()) }
}

/** [T20b] Nhập điểm cả lớp (Figma G08–G21, G24, G25), kèm [T20c] khi có em lệch. */
@Composable
fun GradeEntryScreen(
    viewModel: GradeEntryViewModel,
    className: String,
    online: StateFlow<Boolean>,
    onBack: () -> Unit,
    onEditItem: (GradeItemDto) -> Unit,
    onOpenPlan: () -> Unit,
    archived: Boolean = false,
    noParents: Boolean = false,
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycle, hasNetwork) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.refresh() } }
    SnackEffect(s.snack, snackbar, viewModel::snackShown)

    var leaving by rememberSaveable { mutableStateOf<Leaving?>(null) }
    val go: (Leaving) -> Unit = {
        viewModel.discard()
        if (it == Leaving.Back) onBack() else onEditItem(s.item)
    }
    val leave: (Leaving) -> Unit = { if (!s.saving) if (s.unsaved) leaving = it else go(it) }
    val back = { if (s.resolving) viewModel.leaveConflicts() else leave(Leaving.Back) }
    val prompt = if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form
    UnsavedChanges.Report(s.unsaved, saving = s.saving, prompt)
    BackHandler(enabled = s.saving || s.unsaved || s.resolving) { back() }
    leaving?.let { to ->
        DiscardDialog(onKeep = { leaving = null }, prompt) {
            leaving = null
            go(to)
        }
    }
    if (s.gone) {
        val toList = { go(Leaving.Back) }
        DhDialog(toList, buttons = { DhPrimaryButton(stringResource(R.string.grade_gone_back), toList) }) {
            Text(stringResource(R.string.grade_gone_title), style = TeachHubText.h3)
            if (s.dirty) Text(stringResource(R.string.grade_entry_gone_body), style = TeachHubText.body)
        }
    }

    val list = rememberLazyListState()
    if (s.resolving) {
        GradeConflictScreen(s, hasNetwork, noParents, viewModel::choose, onBack = back, onSave = { viewModel.save() })
    } else {
        EntryTable(s, viewModel, className, hasNetwork, archived, noParents, list, snackbar, onBack = back, onEditItem = { leave(Leaving.Edit) }, onOpenPlan = onOpenPlan)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryTable(
    s: GradeEntryUiState,
    vm: GradeEntryViewModel,
    className: String,
    online: Boolean,
    archived: Boolean,
    noParents: Boolean,
    list: LazyListState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onEditItem: () -> Unit,
    onOpenPlan: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val cells = s.cells
    val active = cells.orEmpty().filter { !it.left }
    val canEditItem = online && !s.saving && !s.locked && !s.closed && !s.fromCache

    /** Em sẽ nhận con trỏ: "Tiếp" của bàn phím, hoặc ô sai đầu tiên khi bấm Lưu. */
    var target by remember { mutableStateOf<String?>(null) }
    val moveTo: (String) -> Unit = { id ->
        scope.launch {
            val index = FIRST_ROW + active.indexOfFirst { it.id == id }
            val shown = list.layoutInfo.visibleItemsInfo
            val headBottom = shown.firstOrNull { it.key == COLUMNS }?.run { offset + size } ?: 0
            // Cuộn tới em ngay trước: đầu cột dính che đúng em đó.
            if (shown.none { it.index == index && it.offset >= headBottom }) list.scrollToItem(index - 1)
            target = id
        }
    }
    LaunchedEffect(s.scaleFrom, s.scale) { if (s.scaleFrom != null) list.scrollToItem(0) }

    Scaffold(
        topBar = {
            DhAppBar(
                title = s.item.name,
                subtitle = stringResource(R.string.grade_entry_subtitle, className, dateText(s.item.date), formatDecimal(s.item.weight)),
                onBack = onBack,
                backDescription = stringResource(R.string.back),
                trailing = {
                    if (archived || cells == null) return@DhAppBar
                    val label = stringResource(R.string.grade_form_edit_title)
                    if (density.fontScale >= ICON_FONT_SCALE) {
                        DhIconButton(R.drawable.ic_pencil, label, onEditItem, enabled = canEditItem)
                    } else {
                        // Chữ lớn thì nút hẹp lại để nhãn xuống dòng, nhường chỗ cho tên.
                        DhTextButton(label, onEditItem, if (stackedText()) Modifier.widthIn(max = 104.dp) else Modifier, enabled = canEditItem)
                    }
                },
            )
        },
    ) { padding ->
        var height by remember { mutableIntStateOf(0) }
        var barHeight by remember { mutableIntStateOf(0) }
        val ime = WindowInsets.isImeVisible
        val crowded by remember(density) { derivedStateOf { height - barHeight < with(density) { LIST_MIN.roundToPx() } } }
        val showBar = active.isNotEmpty() && !archived && !(ime && crowded)
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding().onSizeChanged { height = it.height }) {
            Box(Modifier.weight(1f)) {
                when {
                    cells == null && s.failed -> Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                        DhEmptyState(
                            title = stringResource(if (s.offline) R.string.today_offline_title else R.string.grade_entry_load_failed),
                            description = stringResource(if (s.offline) R.string.grade_entry_offline_none else R.string.grade_entry_load_failed_body),
                            actionText = stringResource(R.string.retry),
                            onAction = vm::refresh,
                            illustration = DhIllustrationType.Error,
                        )
                    }
                    cells == null -> Column(Modifier.fillMaxSize().padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingPage)) { repeat(6) { DhSkeletonRow() } }
                    cells.isEmpty() -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        TopBanners(s, online, archived, onOpenPlan)
                        DhEmptyState(
                            title = stringResource(R.string.grade_entry_empty_title),
                            description = if (archived) null else stringResource(R.string.grade_entry_empty_body),
                            actionText = null,
                            onAction = {},
                            illustration = DhIllustrationType.Notebook,
                        )
                    }
                    else -> Rows(s, vm, active, online, archived, list, target, onOpenPlan, onTargetReached = { target = null }, moveTo = moveTo, modifier = Modifier.fillMaxSize())
                }
                // Trên thanh Lưu, không che nút; không có thanh Lưu thì chừa thanh điều hướng của máy.
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).then(if (showBar) Modifier else Modifier.navigationBarsPadding()))
            }
            if (showBar) {
                Column(Modifier.onSizeChanged { barHeight = it.height }) {
                    SaveProblem(s)
                    SaveBar(s, online, noParents, keyboard = ime) { vm.save()?.let(moveTo) }
                }
            }
        }
    }
}

internal fun dateText(date: String): String = runCatching { LocalDate.parse(date).format(DMY) }.getOrDefault(date)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Rows(
    s: GradeEntryUiState,
    vm: GradeEntryViewModel,
    active: List<GradeCell>,
    online: Boolean,
    archived: Boolean,
    list: LazyListState,
    target: String?,
    onOpenPlan: () -> Unit,
    onTargetReached: () -> Unit,
    moveTo: (String) -> Unit,
    modifier: Modifier,
) {
    val focus = LocalFocusManager.current
    val left = s.cells.orEmpty().filter { it.left }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val toggle: (String) -> Unit = { open = if (open == it) null else it }
    LazyColumn(modifier.fillMaxWidth(), state = list) {
        item(key = "top") { TopBanners(s, online, archived, onOpenPlan) }
        stickyHeader(key = COLUMNS) { ColumnHeads(active, s.scale, archived) }
        itemsIndexed(active, key = { _, c -> c.id }) { i, c ->
            val next = active.drop(i + 1).firstOrNull { it.row.editable }?.id
            EntryRow(
                c,
                s,
                expanded = open == c.id,
                last = next == null,
                wanted = target == c.id,
                onWantedDone = onTargetReached,
                onToggle = { toggle(c.id) },
                onScore = { vm.score(c.id, it) },
                onScoreFocus = { if (open != c.id) open = null },
                onNext = { if (next == null) focus.clearFocus() else moveTo(next) },
                onComment = { vm.comment(c.id, it) },
            )
        }
        if (left.isNotEmpty()) {
            item(key = "left") {
                Column(Modifier.padding(horizontal = Dimens.spacingPage).padding(top = Dimens.spacingPage, bottom = Dimens.spacingControl)) {
                    DhSectionLabel(stringResource(R.string.grade_entry_left_title))
                    Text(stringResource(R.string.grade_entry_left_body), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(left, key = { it.id }) { c -> EntryRow(c, s, expanded = open == c.id, onToggle = { toggle(c.id) }) }
        }
    }
}

@Composable
private fun ColumnHeads(active: List<GradeCell>, scale: Double, archived: Boolean) {
    val colors = MaterialTheme.colorScheme
    val spoken = stringResource(R.string.grade_entry_scale_spoken, formatDecimal(scale))
    val short = LocalDensity.current.fontScale >= ICON_FONT_SCALE
    Row(
        Modifier.fillMaxWidth().background(colors.background).padding(horizontal = Dimens.spacingPage, vertical = Dimens.spacingControl),
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Text(
            stringResource(if (archived) R.string.grade_entry_progress_archived else R.string.grade_entry_progress, active.count { it.scoreText.isNotBlank() }, active.size),
            Modifier.weight(1f),
            style = TeachHubText.label,
            color = colors.onSurfaceVariant,
        )
        Text(
            stringResource(if (short) R.string.grade_entry_scale_short else R.string.grade_entry_scale, formatDecimal(scale)),
            Modifier.semantics { contentDescription = spoken },
            style = TeachHubText.label,
            color = colors.onSurfaceVariant,
        )
    }
}

/** Banner đầu danh sách: bản lưu, lớp chỉ xem, lưu trữ, thang vừa đổi. */
@Composable
private fun TopBanners(s: GradeEntryUiState, online: Boolean, archived: Boolean, onOpenPlan: () -> Unit) {
    val inset = Modifier.padding(start = Dimens.spacingPage, end = Dimens.spacingPage, top = Dimens.spacingContent, bottom = Dimens.spacingInline)
    Column {
        if (s.fromCache) {
            DhOfflineBanner(
                stringResource(if (!online || s.offline) R.string.today_offline_title else R.string.saved_stale_title),
                stringResource(R.string.grades_saved_at, savedAtText(s.loadedAt, LocalTenantZone.current)),
            )
        }
        if (archived) {
            DhInfoBanner(stringResource(R.string.grades_archived_title), stringResource(R.string.grades_archived_body), inset)
        } else if (s.locked) {
            DhInfoBanner(
                stringResource(R.string.class_read_only_title), stringResource(R.string.class_read_only_body), inset,
                actionText = stringResource(R.string.plan_open), onAction = onOpenPlan, actionDescription = stringResource(R.string.plan_open_description), warning = true,
            )
        }
        s.scaleFrom?.let { from ->
            val review = stringResource(if (s.cells.orEmpty().any { it.error(s.scale) != null }) R.string.grade_entry_scale_review_errors else R.string.grade_entry_scale_review)
            DhInfoBanner(
                stringResource(R.string.grade_entry_scale_title, formatDecimal(from), formatDecimal(s.scale)), "${notSavedText(s)} $review",
                inset.semantics { liveRegion = LiveRegionMode.Polite }, warning = true,
            )
        }
    }
}

/** "Chưa lưu em nào." hoặc, khi lần gửi trước đã được nhận, số em của lần đó. */
@Composable
internal fun notSavedText(s: GradeEntryUiState): String =
    if (s.savedBefore > 0) stringResource(R.string.grade_entry_saved_before, s.savedBefore) else stringResource(R.string.grade_entry_none_saved)

@Composable
private fun EntryRow(
    c: GradeCell,
    s: GradeEntryUiState,
    expanded: Boolean,
    onToggle: () -> Unit,
    last: Boolean = true,
    wanted: Boolean = false,
    onWantedDone: () -> Unit = {},
    onScore: (String) -> Unit = {},
    onScoreFocus: () -> Unit = {},
    onNext: () -> Unit = {},
    onComment: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val input = c.row.editable && !s.fromCache
    val stacked = stackedText()
    val problem = when (c.error(s.scale)) {
        null -> null
        GradeFieldError.Decimals -> stringResource(R.string.grade_form_error_decimals)
        else -> stringResource(R.string.grade_entry_error_range, formatDecimal(s.scale))
    }
    val comment = cleanNote(c.commentText)
    val opens = input || comment != null
    val score: @Composable () -> Unit = {
        if (input) {
            ScoreField(c, s, problem, last, wanted, onWantedDone, onScore, onScoreFocus, onNext)
        } else {
            val text = c.scoreText.ifEmpty { stringResource(R.string.grade_entry_no_score) }
            val spoken = stringResource(R.string.grade_entry_score_spoken, c.row.fullName, formatDecimal(s.scale)) + ", " +
                c.scoreText.ifEmpty { stringResource(R.string.grade_entry_no_average) }
            Text(text, Modifier.semantics { contentDescription = spoken }, style = TeachHubText.bodyBold, color = colors.onSurface)
        }
    }
    DhExpandableRow(
        // Lề 16 của thiết kế: 8 ở đây, 8 của hàng.
        Modifier.background(if (expanded) colors.surfaceContainerLow else colors.surface).padding(horizontal = Dimens.spacingControl),
        expanded = expanded,
        main = {
            if (stacked) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                    Student(c, comment, problem, input, expanded, if (opens) onToggle else null, Modifier.fillMaxWidth())
                    score()
                }
            } else {
                Student(c, comment, problem, input, expanded, if (opens) onToggle else null, Modifier.weight(1f))
                score()
            }
        },
        expandedContent = {
            if (input) CommentField(c, s, onComment) else if (comment != null) Text(comment, style = TeachHubText.body, color = colors.onSurface)
        },
    )
}

/** Phần trái của dòng: tên và phụ đề; chạm để mở nhận xét. */
@Composable
private fun Student(c: GradeCell, comment: String?, problem: String?, input: Boolean, expanded: Boolean, onClick: (() -> Unit)?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val str = gradeStr()
    val stacked = stackedText()
    val paused = c.row.status == "paused"
    val pausedText = stringResource(R.string.student_status_paused)
    val average = if (c.left) null else averageText(c.row.average, str)
    val add = stringResource(R.string.grade_entry_add_comment)
    val spoken = listOfNotNull(
        c.row.fullName,
        pausedText.lowercase().takeIf { paused },
        average?.replaceFirstChar(Char::lowercase),
        if (comment != null) stringResource(R.string.grade_entry_comment_value, comment) else add.lowercase().takeIf { input },
    ).joinToString(", ")
    Column(
        modifier
            .heightIn(min = 48.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            c.row.fullName,
            style = TeachHubText.body,
            color = if (c.left) colors.onSurfaceVariant else colors.onSurface,
            maxLines = if (stacked) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = buildAnnotatedString {
            if (problem != null) {
                append(problem)
                return@buildAnnotatedString
            }
            average?.let(::append)
            if (expanded) return@buildAnnotatedString
            if (comment != null) {
                if (average != null) append(" · ")
                append(comment.replace('\n', ' '))
            } else if (input) {
                append(" · ")
                withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(add) }
            }
        }
        val detail: @Composable () -> Unit = {
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = TeachHubText.caption,
                    color = if (problem != null) colors.error else colors.onSurfaceVariant,
                    // Chữ lớn: đủ chỗ cho cả nhãn "Thêm nhận xét"; nhận xét dài vẫn gọn vì mở ra đọc được.
                    maxLines = if (stacked) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        when {
            !paused -> detail()
            stacked -> {
                DhChip(pausedText, style = DhChipStyle.Dashed)
                detail()
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl), verticalAlignment = Alignment.CenterVertically) {
                DhChip(pausedText, style = DhChipStyle.Dashed)
                detail()
            }
        }
    }
}

@Composable
private fun ScoreField(
    c: GradeCell,
    s: GradeEntryUiState,
    problem: String?,
    last: Boolean,
    wanted: Boolean,
    onWantedDone: () -> Unit,
    onChange: (String) -> Unit,
    onFocus: () -> Unit,
    onNext: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        requester.requestFocus()
        onWantedDone()
    }
    val spoken = stringResource(R.string.grade_entry_score_spoken, c.row.fullName, formatDecimal(s.scale))
    val unsaved = stringResource(R.string.grade_entry_not_saved_yet)
    DhTextField(
        value = c.scoreText,
        onValueChange = onChange,
        label = null,
        modifier = Modifier
            .width(76.dp * LocalDensity.current.fontScale.coerceIn(1f, FIELD_MAX_SCALE))
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) onFocus() }
            .semantics {
                contentDescription = spoken
                if (c.scoreDirty) stateDescription = unsaved
                if (problem != null) error(problem)
            },
        placeholder = stringResource(R.string.grade_entry_no_score),
        isError = problem != null,
        enabled = !s.saving,
        readOnly = s.closed,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = if (last) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }, onDone = { onNext() }),
        compact = true,
    )
}

@Composable
private fun ColumnScope.CommentField(c: GradeCell, s: GradeEntryUiState, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val spoken = stringResource(R.string.grade_entry_comment_spoken, c.row.fullName)
    Text(stringResource(R.string.grade_entry_comment), style = TeachHubText.label, color = colors.onSurface)
    DhTextField(
        value = c.commentText,
        onValueChange = onChange,
        label = null,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = spoken },
        enabled = !s.saving,
        readOnly = s.closed,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        maxLines = 4,
        compact = true,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        Text(stringResource(R.string.grade_entry_comment_note), Modifier.weight(1f), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        Text(stringResource(R.string.attendance_note_count, c.commentText.length, GRADE_COMMENT_MAX), style = TeachHubText.caption, color = colors.onSurfaceVariant)
    }
}

/** Kết quả lần lưu gần nhất, ngay trên thanh Lưu (Figma G12, G13, G15). */
@Composable
private fun SaveProblem(s: GradeEntryUiState) {
    val kept = if (s.savedBefore > 0) stringResource(R.string.grade_entry_saved_before, s.savedBefore) else stringResource(R.string.grade_entry_kept)
    val notSaved = stringResource(R.string.grade_not_saved_title)
    val (title, body) = when {
        s.saving -> return
        s.unsure -> stringResource(R.string.grade_unsure_title) to stringResource(R.string.grade_entry_unsure_body)
        s.problem != null -> notSaved to when (s.problem) {
            EntryProblem.Network -> "$kept ${stringResource(R.string.grade_entry_check_network)}"
            EntryProblem.Later -> "$kept ${stringResource(R.string.grade_not_deleted_later)}"
            EntryProblem.TooBig -> "$kept ${stringResource(R.string.grade_entry_too_big)}"
            EntryProblem.ReadOnly -> stringResource(R.string.grade_not_saved_read_only)
            EntryProblem.Archived -> stringResource(R.string.grade_not_saved_archived)
        }
        s.left.isNotEmpty() && s.conflicts.isEmpty() -> {
            val rest = s.cells.orEmpty().count { it.dirty }
            val dropped = when {
                s.savedBefore > 0 && s.left.size == 1 -> stringResource(R.string.grade_entry_left_lost_partly)
                s.savedBefore > 0 -> stringResource(R.string.grade_entry_left_lost_partly_many, s.left.joinToString())
                s.left.size == 1 -> stringResource(R.string.grade_entry_left_dropped)
                else -> stringResource(R.string.grade_entry_left_dropped_many, s.left.joinToString())
            }
            stringResource(R.string.grade_entry_left_unsaved, leftText(s.left)) to
                listOfNotNull(dropped, if (rest > 0) stringResource(R.string.grade_entry_left_save_rest, rest) else null).joinToString(" ")
        }
        else -> return
    }
    DhInfoBanner(
        title, body,
        Modifier.padding(horizontal = Dimens.spacingPage).padding(top = Dimens.spacingControl, bottom = Dimens.spacingContent).semantics { liveRegion = LiveRegionMode.Polite },
        warning = true,
    )
}

/** "Phạm Dũng vừa rời lớp", hoặc "3 em vừa rời lớp". */
@Composable
internal fun leftText(names: List<String>): String =
    if (names.size == 1) stringResource(R.string.grade_entry_left_one, names[0]) else stringResource(R.string.grade_entry_left_many, names.size)

@Composable
private fun SaveBar(s: GradeEntryUiState, online: Boolean, noParents: Boolean, keyboard: Boolean, onSave: () -> Unit) {
    val cells = s.cells.orEmpty()
    val bannered = s.unsure || s.problem != null || s.left.isNotEmpty() && s.conflicts.isEmpty()
    val note = when {
        s.saving -> null
        s.fromCache -> stringResource(R.string.grade_entry_offline_view)
        s.locked -> stringResource(R.string.grade_entry_locked)
        !online -> stringResource(if (s.unsaved) R.string.grade_entry_offline_edit else R.string.settings_offline_body)
        bannered -> null
        s.scaleFrom != null -> stringResource(R.string.grade_entry_scale_note, formatDecimal(s.scale))
        else -> unsavedNote(cells, noParents, stackedText(), gradeStr())
    }
    GradeSaveBar(
        // Bàn phím mở thì bỏ chú thích, nhường chỗ cho danh sách.
        note.takeIf { !keyboard },
        stringResource(
            when {
                s.unsure || s.problem == EntryProblem.Network || s.problem == EntryProblem.Later -> R.string.retry
                willNotify(cells) && !s.closed -> R.string.grade_entry_save_notify
                else -> R.string.grade_entry_save
            },
        ),
        enabled = s.canSave && online,
        saving = s.saving,
        onSave,
    )
}

@Composable
internal fun GradeSaveBar(note: String?, label: String, enabled: Boolean, saving: Boolean, onSave: () -> Unit) {
    DhBottomActionBar {
        if (note != null) {
            Text(
                note,
                Modifier.fillMaxWidth().padding(bottom = Dimens.spacingControl).semantics { liveRegion = LiveRegionMode.Polite },
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        DhPrimaryButton(label, onSave, enabled = enabled, loading = saving, loadingText = stringResource(R.string.onboarding_saving))
    }
}
