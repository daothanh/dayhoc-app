package vn.dayhoc.app.teacher.grades

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.teacher.classes.DiscardDialog
import vn.dayhoc.app.teacher.classes.FormField
import vn.dayhoc.app.teacher.classes.SelectInput
import vn.dayhoc.app.teacher.classes.Str
import vn.dayhoc.app.teacher.onboarding.DateDialog

private val Live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** [T20a] Thêm, sửa, xóa đầu điểm (Figma G05–G07). [onDone] `null` = đầu điểm đã bị xóa ở máy khác. */
@Composable
fun GradeItemScreen(viewModel: GradeItemViewModel, className: String, online: StateFlow<Boolean>, onClose: () -> Unit, onDone: (GradeFormDone?) -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val anchors = remember { GradeField.entries.associateWith { BringIntoViewRequester() } }
    LaunchedEffect(s.done) { s.done?.let(onDone) }

    var leaving by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { if (!s.locked) if (s.unsaved) leaving = true else onClose() }
    val prompt = if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form
    UnsavedChanges.Report(s.unsaved, saving = s.sending != null, prompt)
    BackHandler(enabled = s.locked || s.unsaved) { close() }
    if (leaving) {
        DiscardDialog(onKeep = { leaving = false }, prompt) {
            leaving = false
            onClose()
        }
    }
    val res = LocalResources.current
    val str: Str = { id, args -> res.getString(id, *args.toTypedArray()) }
    val base = s.base
    if (s.confirmDelete && base != null) {
        DhConfirmDialog(
            stringResource(R.string.grade_delete_title, base.name),
            deleteBody(base, str),
            stringResource(R.string.grade_delete_keep),
            viewModel::keep,
            stringResource(R.string.grade_delete),
            viewModel::delete,
        )
    }
    if (s.gone) {
        DhDialog({ onDone(null) }, buttons = { DhPrimaryButton(stringResource(R.string.grade_gone_back), { onDone(null) }) }) {
            Text(stringResource(R.string.grade_gone_title), style = TeachHubText.h3)
            if (s.dirty) Text(stringResource(R.string.grade_gone_body), style = TeachHubText.body)
        }
    }

    Scaffold(
        topBar = {
            DhAppBar(
                title = if (base == null) stringResource(R.string.grade_form_add_title, className) else stringResource(R.string.grade_form_edit_title),
                onBack = close,
                backDescription = stringResource(R.string.class_form_close),
                backIcon = R.drawable.ic_close,
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                Fields(s, viewModel, anchors)
                if (base != null) {
                    DhSectionLabel(stringResource(R.string.class_form_section_danger), Modifier.padding(top = Dimens.spacingInline))
                    DhListGroup {
                        val deleting = s.sending == GradeSending.Delete
                        val canDelete = hasNetwork && !s.locked && !s.closed
                        DhListRow(
                            stringResource(R.string.grade_delete),
                            if (canDelete || deleting) Modifier else Modifier.alpha(0.38f).semantics(mergeDescendants = true) { disabled() },
                            subtitle = gradedNow(base, str),
                            onClick = if (canDelete) viewModel::askDelete else null,
                            trailing = if (deleting) ({ DhSpinner(small = true) }) else if (canDelete) ({ DhChevron() }) else null,
                        )
                    }
                }
            }
            Problems(s, hasNetwork, viewModel::delete)
            DhBottomActionBar {
                if (!hasNetwork) {
                    Text(
                        stringResource(R.string.settings_offline_body),
                        Live.fillMaxWidth().padding(bottom = Dimens.spacingControl),
                        style = TeachHubText.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DhPrimaryButton(
                    // shortcut: tạo xong về danh sách; PR màn nhập điểm (T20b) đổi nhãn thành "Tạo và nhập điểm" và mở màn đó.
                    stringResource(
                        when {
                            s.saveUnsure || s.problem in RETRY -> R.string.retry
                            base == null -> R.string.grade_form_create
                            else -> R.string.class_form_save
                        },
                    ),
                    onClick = {
                        if (!viewModel.save()) {
                            gradeErrors(viewModel.state.value.fields).keys.firstOrNull()?.let { first -> scope.launch { anchors.getValue(first).bringIntoView() } }
                        }
                    },
                    enabled = s.canSave && hasNetwork,
                    loading = s.sending == GradeSending.Save,
                    loadingText = stringResource(R.string.onboarding_saving),
                )
            }
        }
    }
}

private val RETRY = setOf(GradeProblem.Network, GradeProblem.Later, GradeProblem.Partly)

/** Kết quả lần lưu, lần xóa gần nhất, ngay trên thanh nút (Figma G12). */
@Composable
private fun Problems(s: GradeItemUiState, online: Boolean, onRetryDelete: () -> Unit) {
    val delete = when {
        s.deleteUnsure -> R.string.grade_delete_unsure_title to R.string.grade_delete_unsure_body
        s.deleteProblem == null -> null
        else -> R.string.grade_not_deleted_title to when (s.deleteProblem) {
            GradeProblem.Network -> R.string.grade_not_deleted_network
            GradeProblem.ReadOnly -> R.string.grade_not_saved_read_only
            GradeProblem.Archived -> R.string.grade_not_saved_archived
            else -> R.string.grade_not_deleted_later
        }
    }
    val save = when {
        s.saveUnsure -> R.string.grade_unsure_title to R.string.grade_unsure_body
        // Lý do lớp chỉ xem đã nêu ở lần xóa.
        s.closed && delete != null -> null
        else -> when (s.problem) {
            null -> null
            GradeProblem.ScaleKept -> R.string.grade_scale_kept_title to R.string.grade_scale_kept_body
            GradeProblem.Network -> R.string.grade_not_saved_title to R.string.grade_not_saved_network
            GradeProblem.Later -> R.string.grade_not_saved_title to R.string.grade_not_saved_later
            GradeProblem.Partly -> R.string.grade_not_saved_title to R.string.grade_not_saved_partly
            GradeProblem.ReadOnly -> R.string.grade_not_saved_title to R.string.grade_not_saved_read_only
            GradeProblem.Archived -> R.string.grade_not_saved_title to R.string.grade_not_saved_archived
        }
    }
    if (s.sending != null || delete == null && save == null) return
    Column(Modifier.padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingContent), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        save?.let { (title, body) -> DhInfoBanner(stringResource(title), stringResource(body), Live, warning = true) }
        delete?.let { (title, body) ->
            DhInfoBanner(
                stringResource(title), stringResource(body), Live,
                actionText = if (s.closed && !s.deleteUnsure) null else stringResource(R.string.retry), onAction = onRetryDelete, actionEnabled = online, warning = true,
            )
        }
    }
}

@Composable
private fun Fields(s: GradeItemUiState, vm: GradeItemViewModel, anchors: Map<GradeField, BringIntoViewRequester>) {
    val f = s.fields
    val scaleLocked = s.base?.scaleLocked == true
    var pickDate by rememberSaveable { mutableStateOf(false) }
    Input(
        s, GradeField.Name, stringResource(R.string.grade_form_name), f.name, { v -> vm.update { it.copy(name = v) } }, Modifier.bringIntoViewRequester(anchors.getValue(GradeField.Name)),
        placeholder = stringResource(R.string.grade_form_name_hint), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    FormField(stringResource(R.string.grade_form_kind), required = true) {
        DhSegmented(GRADE_KINDS.map { stringResource(it.second) }, GRADE_KINDS.indexOfFirst { it.first == f.kind }, { i -> vm.update { it.copy(kind = GRADE_KINDS[i].first) } })
    }
    FormField(stringResource(R.string.grade_form_date), required = true) {
        val date = f.date.format(DMY)
        val spoken = stringResource(R.string.grade_form_date_value, date)
        SelectInput(date, null, false, { pickDate = true }, R.drawable.ic_calendar_blank, enabled = !s.locked, modifier = Modifier.semantics { contentDescription = spoken })
    }
    val number = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    val scale: @Composable (Modifier) -> Unit = { m ->
        Input(
            s, GradeField.Scale, stringResource(R.string.grade_form_scale), f.scale, { v -> vm.update { it.copy(scale = decimalInput(v)) } }, m.bringIntoViewRequester(anchors.getValue(GradeField.Scale)),
            helper = if (scaleLocked) stringResource(R.string.grade_form_scale_locked) else stringResource(R.string.grade_form_max, GRADE_SCALE_MAX), enabled = !scaleLocked, keyboard = number,
        )
    }
    val weight: @Composable (Modifier) -> Unit = { m ->
        Input(
            s, GradeField.Weight, stringResource(R.string.grade_form_weight), f.weight, { v -> vm.update { it.copy(weight = decimalInput(v)) } }, m.bringIntoViewRequester(anchors.getValue(GradeField.Weight)),
            helper = stringResource(R.string.grade_form_max, GRADE_WEIGHT_MAX), keyboard = number,
        )
    }
    if (stackedText()) {
        scale(Modifier)
        weight(Modifier)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            scale(Modifier.weight(1f))
            weight(Modifier.weight(1f))
        }
    }
    if (scaleLocked) Text(stringResource(R.string.grade_form_scale_note), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (pickDate) DateDialog(f.date, { pickDate = false }, minDate = null) { d -> vm.update { it.copy(date = d) } }
}

@Composable
private fun Input(
    s: GradeItemUiState,
    field: GradeField,
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    helper: String? = null,
    placeholder: String? = null,
    enabled: Boolean = true,
    keyboard: KeyboardOptions,
) {
    val problem = when (s.errors[field]) {
        null -> null
        GradeFieldError.NameEmpty -> stringResource(R.string.grade_form_error_name)
        GradeFieldError.NameLong -> stringResource(R.string.grade_form_error_name_long)
        GradeFieldError.Decimals -> stringResource(R.string.grade_form_error_decimals)
        GradeFieldError.Range -> stringResource(R.string.grade_form_error_range, if (field == GradeField.Scale) GRADE_SCALE_MAX else GRADE_WEIGHT_MAX)
    }
    FormField(label, modifier.fillMaxWidth(), required = true, error = problem, helper = helper, enabled = enabled) {
        DhTextField(
            value = value,
            onValueChange = onChange,
            label = null,
            placeholder = placeholder,
            isError = problem != null,
            enabled = enabled && !s.locked,
            keyboardOptions = keyboard,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                if (problem != null) error(problem)
            },
        )
    }
}
