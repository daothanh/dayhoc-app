package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.STACKED_BUTTONS_FONT_SCALE
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.teacher.onboarding.DateDialog
import vn.dayhoc.app.teacher.onboarding.OptionsSheet

/** Thấp hơn mức này (bàn phím đang mở) thì banner lỗi vào cuối phần cuộn, nhường chỗ cho ô nhập. */
private val COMPACT_FORM_HEIGHT = 480.dp

private val RELATIONS = listOf("father", "mother", "guardian")

/** [T07f] Sửa hồ sơ học sinh và phụ huynh (Figma V06–V08, V25). Chỉ gửi khi bấm Lưu. */
@Composable
fun StudentEditScreen(
    viewModel: StudentEditViewModel,
    online: StateFlow<Boolean>,
    /** Bỏ form, chưa gửi gì. */
    onClose: () -> Unit,
    /** Đã gửi: T07 phải tải lại. */
    onDone: (EditResult) -> Unit,
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    LaunchedEffect(s.result) { s.result?.let(onDone) }

    val focus = remember { mutableStateMapOf<EditField, FocusRequester>() }
    LaunchedEffect(s.focus) {
        val field = s.focus ?: return@LaunchedEffect
        focus[field]?.requestFocus()
        viewModel.focused()
    }

    var leaving by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { if (!s.locked) if (s.dirty || s.unsure) leaving = true else onClose() }
    UnsavedChanges.Report(s.dirty || s.unsure, saving = s.saving, if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form)
    BackHandler(enabled = s.locked || s.dirty || s.unsure) { close() }
    if (leaving) {
        if (s.unsure) {
            DhConfirmDialog(
                stringResource(R.string.student_edit_leave_title),
                stringResource(R.string.student_edit_leave_body),
                stringResource(R.string.student_edit_leave_stay),
                { leaving = false },
                stringResource(R.string.student_edit_leave_confirm),
                {
                    leaving = false
                    onDone(EditResult.Unknown)
                },
            )
        } else {
            DiscardDialog(onKeep = { leaving = false }) {
                leaving = false
                onClose()
            }
        }
    }
    if (s.confirming) RemoveDialog(s, viewModel)

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.student_edit_title),
                onBack = close,
                backDescription = stringResource(R.string.class_form_close),
                backIcon = R.drawable.ic_close,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            val compact = maxHeight < COMPACT_FORM_HEIGHT
            Column(Modifier.fillMaxSize()) {
                if (!hasNetwork) DhOfflineBanner(stringResource(R.string.today_offline_title), stringResource(R.string.student_edit_offline))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    StudentFields(s, viewModel, focus)
                    GuardianFields(s, viewModel, focus)
                    if (compact) ProblemBanner(s, viewModel)
                }
                DhBottomActionBar {
                    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                        if (!compact) ProblemBanner(s, viewModel)
                        DhPrimaryButton(
                            stringResource(R.string.student_edit_save),
                            viewModel::save,
                            enabled = s.canSave && hasNetwork,
                            loading = s.saving,
                            loadingText = stringResource(R.string.onboarding_saving),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProblemBanner(s: StudentEditUiState, vm: StudentEditViewModel) {
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (s.problem) {
        null -> Unit
        SaveProblem.GuardiansStale -> DhInfoBanner(
            stringResource(R.string.student_edit_conflict_title, s.base.fullName),
            stringResource(R.string.student_edit_conflict_body),
            live,
            actionText = stringResource(R.string.student_dunning_reload),
            onAction = vm::reloadGuardians,
            warning = true,
            actionEnabled = !s.locked,
        )
        SaveProblem.Unsure -> DhInfoBanner(stringResource(R.string.student_edit_unsure), null, live, warning = true)
        SaveProblem.RateLimited -> DhInfoBanner(stringResource(R.string.invite_rate_limited), null, live, warning = true)
        SaveProblem.Generic -> DhInfoBanner(stringResource(R.string.onboarding_error_generic), null, live, warning = true)
    }
}

/** Hỏi trước khi gỡ người đã kích hoạt (V08): họ mất quyền xem ngay khi lưu. */
@Composable
private fun RemoveDialog(s: StudentEditUiState, vm: StudentEditViewModel) {
    val names = removedActivated(s.edit).map { it.original?.fullName.orEmpty() }
    val who = if (names.size > 1) stringResource(R.string.names_and, names[0], names[1]) else names.firstOrNull().orEmpty()
    val body = stringResource(R.string.student_edit_remove_body, who, s.base.fullName)
    DhConfirmDialog(
        if (names.size > 1) stringResource(R.string.student_edit_remove_title_two) else stringResource(R.string.student_edit_remove_title, who),
        if (keepsActivated(s.edit)) body else body + " " + stringResource(R.string.student_edit_remove_last, s.base.fullName),
        stringResource(R.string.student_edit_remove_back),
        vm::dismissConfirm,
        stringResource(R.string.student_edit_remove_confirm),
        vm::confirmRemove,
    )
}

/** Câu lỗi của ô: lỗi app tự thấy, hoặc server báo 422. */
@Composable
private fun errorOf(s: StudentEditUiState, field: EditField): String? {
    val server = s.serverErrors[field]
    if (field !in s.errors && server == null) return null
    return when (field.name) {
        "fullName" -> stringResource(if (field.guardian == null) R.string.student_edit_error_name else R.string.student_edit_error_guardian)
        "phone" -> stringResource(R.string.student_edit_error_phone)
        "email" -> stringResource(R.string.student_edit_error_email)
        else -> server
    }
}

@Composable
private fun EditText(
    s: StudentEditUiState,
    field: EditField,
    label: String,
    value: String,
    onChange: (String) -> Unit,
    max: Int,
    focus: MutableMap<EditField, FocusRequester>,
    modifier: Modifier = Modifier,
    required: Boolean = false,
    placeholder: String? = null,
    helper: String? = null,
    maxLines: Int = 1,
    keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
) {
    val problem = errorOf(s, field)
    val requester = remember(field) { FocusRequester().also { focus[field] = it } }
    val visible = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    if (problem != null && focused) {
        // Ô tự cuộn chỉ tính con trỏ: cuộn cả dòng lỗi, tính lại khi bàn phím đổi chiều cao.
        val ime = WindowInsets.ime.getBottom(LocalDensity.current)
        LaunchedEffect(problem, ime) { visible.bringIntoView() }
    }
    FormField(label, modifier.fillMaxWidth().bringIntoViewRequester(visible), required = required, error = problem, helper = helper) {
        DhTextField(
            value = value,
            onValueChange = { onChange(it.take(max)) },
            label = null,
            placeholder = placeholder,
            isError = problem != null,
            enabled = !s.locked,
            keyboardOptions = keyboard,
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { focused = it.isFocused }.semantics { if (problem != null) error(problem) },
        )
    }
}

/** Hai ô cạnh nhau; chữ lớn thì xếp dọc (V25). */
@Composable
private fun FieldPair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (LocalDensity.current.fontScale >= STACKED_BUTTONS_FONT_SCALE) {
        first(Modifier)
        second(Modifier)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent), verticalAlignment = Alignment.Top) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

@Composable
private fun StudentFields(s: StudentEditUiState, vm: StudentEditViewModel, focus: MutableMap<EditField, FocusRequester>) {
    val e = s.edit
    var pickDob by rememberSaveable { mutableStateOf(false) }
    val name = EditField("fullName")
    EditText(
        s, name, stringResource(R.string.onboarding_student_name), e.fullName, { v -> vm.update(name) { it.copy(fullName = v) } }, NAME_MAX, focus,
        required = true, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
    )
    FieldPair(
        { m ->
            val dobError = errorOf(s, EditField("dob"))
            FormField(stringResource(R.string.student_edit_dob), m.fillMaxWidth(), error = dobError) {
                SelectInput(
                    if (e.dob.isEmpty()) "" else formatDay(e.dob),
                    stringResource(R.string.student_edit_dob_hint),
                    isError = dobError != null,
                    onClick = { pickDob = true },
                    leadingIcon = R.drawable.ic_calendar_blank,
                    enabled = !s.locked,
                )
            }
        },
        { m ->
            val f = EditField("schoolClass")
            EditText(s, f, stringResource(R.string.student_edit_school_class), e.schoolClass, { v -> vm.update(f) { it.copy(schoolClass = v) } }, SCHOOL_CLASS_MAX, focus, m)
        },
    )
    val school = EditField("school")
    EditText(s, school, stringResource(R.string.student_edit_school), e.school, { v -> vm.update(school) { it.copy(school = v) } }, SCHOOL_MAX, focus)
    val note = EditField("note")
    EditText(
        s, note, stringResource(R.string.student_edit_note), e.note, { v -> vm.update(note) { it.copy(note = v) } }, NOTE_MAX, focus,
        helper = stringResource(R.string.student_edit_note_count, e.note.length, NOTE_MAX), maxLines = 5,
    )
    if (pickDob) {
        val today = LocalDate.now(LocalTenantZone.current)
        val set = { v: String -> vm.update(EditField("dob")) { it.copy(dob = v) } }
        DateDialog(
            initial = runCatching { LocalDate.parse(e.dob) }.getOrDefault(today),
            onDismiss = { pickDob = false },
            minDate = null,
            maxDate = today,
            onClear = if (e.dob.isEmpty()) null else ({ set("") }),
            clearText = stringResource(R.string.student_edit_dob_clear),
            onPick = { set(it.toString()) },
        )
    }
}

@Composable
private fun GuardianFields(s: StudentEditUiState, vm: StudentEditViewModel, focus: MutableMap<EditField, FocusRequester>) {
    val kept = s.edit.kept.size
    val now = remember { Instant.now() }
    DhSectionLabel(stringResource(R.string.student_edit_guardians, kept, MAX_GUARDIANS))
    if (s.edit.guardians.isEmpty()) {
        Text(stringResource(R.string.student_no_guardian), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    s.edit.guardians.forEachIndexed { i, g ->
        androidx.compose.runtime.key(g.key) {
            if (g.removed) RemovedCard(g, full = kept >= MAX_GUARDIANS, locked = s.locked, vm) else GuardianCard(s, i, g, now, vm, focus)
        }
    }
    if (kept < MAX_GUARDIANS) DhTextButton(stringResource(R.string.student_edit_add), vm::addGuardian, enabled = !s.locked)
}

@Composable
private fun RemovedCard(g: GuardianEdit, full: Boolean, locked: Boolean, vm: StudentEditViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val name = g.fullName.ifBlank { g.original?.fullName.orEmpty() }
    val undo = stringResource(R.string.student_edit_undo_a11y, name)
    DhCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            Column(Modifier.weight(1f)) {
                Text(name, style = TeachHubText.bodyBold)
                Text(
                    stringResource(if (g.original?.inviteStatus == "invited") R.string.student_edit_removed_invited else R.string.student_edit_removed),
                    style = TeachHubText.caption,
                    color = muted,
                )
                if (full) Text(stringResource(R.string.student_edit_full), style = TeachHubText.caption, color = muted)
            }
            DhTextButton(
                stringResource(R.string.student_edit_undo),
                { vm.undoRemove(g.key) },
                Modifier.semantics { contentDescription = undo },
                enabled = !full && !locked,
            )
        }
    }
}

@Composable
private fun GuardianCard(s: StudentEditUiState, index: Int, g: GuardianEdit, now: Instant, vm: StudentEditViewModel, focus: MutableMap<EditField, FocusRequester>) {
    var pickRelation by rememberSaveable { mutableStateOf(false) }
    DhCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            Text(
                if (g.original == null) stringResource(R.string.student_edit_guardian_new) else stringResource(R.string.student_edit_guardian_n, index + 1),
                Modifier.weight(1f),
                style = TeachHubText.bodyBold,
            )
            g.original?.let {
                val (text, style) = inviteChip(it, now)
                DhChip(text, style = style)
            }
        }
        EditText(
            s, EditField("fullName", g.key), stringResource(R.string.student_edit_guardian_name), g.fullName,
            { v -> vm.updateGuardian(g.key, "fullName") { it.copy(fullName = v) } }, NAME_MAX, focus,
            required = true, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        )
        FieldPair(
            { m ->
                val relationError = errorOf(s, EditField("relation", g.key))
                FormField(stringResource(R.string.student_edit_relation), m.fillMaxWidth(), error = relationError) {
                    SelectInput(stringResource(guardianRelationRes(g.relation)), null, isError = relationError != null, onClick = { pickRelation = true }, enabled = !s.locked)
                }
            },
            { m ->
                EditText(
                    s, EditField("phone", g.key), stringResource(R.string.student_edit_phone), g.phone,
                    { v -> vm.updateGuardian(g.key, "phone") { it.copy(phone = v) } }, PHONE_MAX, focus, m,
                    placeholder = stringResource(R.string.student_edit_optional), keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
            },
        )
        val email = remember { BringIntoViewRequester() }
        // Ngay dưới SĐT và tự cuộn vào màn, kẻo bàn phím che mất khi đang gõ.
        if (losesInvite(g)) {
            val text = when {
                phoneChanged(g) && emailChanged(g) -> R.string.student_edit_contact_both
                phoneChanged(g) -> R.string.student_edit_contact_phone
                else -> R.string.student_edit_contact_email
            }
            val warning = remember { BringIntoViewRequester() }
            LaunchedEffect(Unit) {
                warning.bringIntoView()
                // Đang gõ Email thì cảnh báo vừa chen vào đẩy ô đó xuống.
                if (!phoneChanged(g)) email.bringIntoView()
            }
            DhInfoBanner(
                stringResource(R.string.student_edit_contact_title),
                stringResource(text, g.fullName.ifBlank { g.original?.fullName.orEmpty() }),
                Modifier.bringIntoViewRequester(warning).semantics { liveRegion = LiveRegionMode.Polite },
                warning = true,
            )
        }
        EditText(
            s, EditField("email", g.key), stringResource(R.string.student_edit_email), g.email,
            { v -> vm.updateGuardian(g.key, "email") { it.copy(email = v) } }, EMAIL_MAX, focus, Modifier.bringIntoViewRequester(email),
            placeholder = stringResource(R.string.student_edit_optional), keyboard = KeyboardOptions(keyboardType = KeyboardType.Email),
        )
        if (g.original == null) {
            DhTextButton(stringResource(R.string.student_edit_drop), { vm.removeGuardian(g.key) }, enabled = !s.locked)
        } else {
            val spoken = stringResource(R.string.student_edit_remove_a11y, g.original.fullName)
            DhTextButton(stringResource(R.string.student_edit_remove), { vm.removeGuardian(g.key) }, Modifier.semantics { contentDescription = spoken }, enabled = !s.locked)
        }
    }
    if (pickRelation) {
        val labels = RELATIONS.map { stringResource(guardianRelationRes(it)) }
        OptionsSheet(stringResource(R.string.student_edit_relation), labels, { pickRelation = false }) { v ->
            vm.updateGuardian(g.key, "relation") { it.copy(relation = RELATIONS[labels.indexOf(v)]) }
        }
    }
}
