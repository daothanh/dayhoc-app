package vn.dayhoc.app.teacher.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.classes.SelectInput
import vn.dayhoc.app.teacher.onboarding.TimeDialog

private val Polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** "Trước hạn 1 ngày" | "Đúng ngày đến hạn" | "Quá hạn 3 ngày". */
@Composable
private fun offsetText(offset: Int): String = when {
    offset < 0 -> stringResource(R.string.dunning_before, -offset)
    offset == 0 -> stringResource(R.string.dunning_due_day)
    else -> stringResource(R.string.dunning_after, offset)
}

/** "21:30 đến 07:00 hôm sau" | "12:00 đến 13:30". */
@Composable
fun quietRange(q: QuietHoursDto): String = stringResource(if (overnight(q)) R.string.quiet_range_overnight else R.string.quiet_range, q.start, q.end)

/** Khung chung của T18, T19: tải, lỗi, ngoại tuyến, nút lưu, hỏi trước khi bỏ. [onSave] chỉ được gọi khi lưu được. */
@Composable
private fun <T : Any> SettingScaffold(
    title: String,
    vm: SettingViewModel<T>,
    online: StateFlow<Boolean>,
    doneText: @Composable (T) -> String,
    onBack: () -> Unit,
    canSave: (T) -> Boolean = { true },
    onSave: () -> Unit = vm::save,
    content: @Composable ColumnScope.(draft: T, saved: T, enabled: Boolean) -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val isOnline by online.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val prompt = if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form
    UnsavedChanges.Report(s.dirty, saving = s.saving, prompt)
    var leaving by rememberSaveable { mutableStateOf(false) }
    val back = {
        when {
            s.saving -> Unit
            s.dirty -> leaving = true
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    val snackbar = remember { SnackbarHostState() }
    s.done?.let { done ->
        val text = doneText(done)
        LaunchedEffect(done) {
            snackbar.showSnackbar(text)
            vm.doneShown()
        }
    }
    val draft = s.draft
    val saved = s.saved
    Scaffold(
        topBar = { DhAppBar(title = title, onBack = back, backDescription = stringResource(R.string.back)) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!s.failed) {
                DhBottomActionBar {
                    val error = when {
                        !isOnline -> R.string.settings_offline_body
                        s.error == SaveError.Unknown -> R.string.settings_error_unknown
                        s.error == SaveError.RateLimited -> R.string.fees_error_rate
                        s.error == SaveError.Failed -> R.string.settings_error_failed
                        else -> null
                    }
                    if (error != null) {
                        Text(
                            stringResource(error),
                            Polite.fillMaxWidth().padding(bottom = Dimens.spacingControl),
                            style = TeachHubText.caption,
                            color = if (isOnline) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DhPrimaryButton(
                        stringResource(R.string.class_form_save),
                        onSave,
                        enabled = isOnline && draft != null && s.dirty && canSave(draft),
                        loading = s.saving,
                        loadingText = stringResource(R.string.payout_saving),
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!isOnline) DhOfflineBanner(stringResource(R.string.today_offline_title), stringResource(R.string.settings_offline_body))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                when {
                    draft != null && saved != null -> content(draft, saved, !s.saving)
                    s.failed -> DhEmptyState(
                        title = stringResource(R.string.settings_load_failed),
                        description = stringResource(R.string.debts_check_network),
                        actionText = stringResource(R.string.retry),
                        onAction = vm::refresh,
                        illustration = DhIllustrationType.Error,
                    )
                    else -> repeat(3) { DhSkeletonRow() }
                }
            }
        }
    }
    if (leaving) {
        DhConfirmDialog(
            stringResource(prompt.title),
            stringResource(prompt.body),
            stringResource(prompt.stay),
            { leaving = false },
            stringResource(prompt.discard),
            {
                leaving = false
                onBack()
            },
        )
    }
}

// --- T18, V18–V21 ---

@Composable
fun DunningScreen(vm: DunningViewModel, online: StateFlow<Boolean>, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var confirmOff by rememberSaveable { mutableStateOf(false) }
    SettingScaffold(
        stringResource(R.string.debt_auto_dunning),
        vm,
        online,
        doneText = { stringResource(if (it.enabled) R.string.dunning_saved else R.string.dunning_saved_off) },
        onBack = onBack,
        onSave = { if (s.saved?.enabled == true && s.draft?.enabled == false) confirmOff = true else vm.save() },
    ) { draft, _, enabled ->
        DhListGroup {
            DhListRow(
                stringResource(R.string.debt_auto_dunning),
                Modifier.toggleable(draft.enabled, enabled = enabled, role = Role.Switch, onValueChange = vm::setEnabled),
                subtitle = stringResource(R.string.dunning_scope),
                trailing = { DhSwitch(draft.enabled, null, enabled = enabled) },
            )
        }
        if (draft.enabled) Offsets(draft.offsetsDays, enabled, vm::openPreview, vm::remove) { adding = true }
        val wasOn = enabledOnServer(s)
        val (title, body) = when {
            draft.enabled && wasOn -> R.string.dunning_banner_title to R.string.dunning_banner_body
            draft.enabled -> R.string.dunning_banner_on_title to R.string.dunning_banner_on_body
            wasOn -> R.string.dunning_banner_off_title to R.string.dunning_banner_off_body
            else -> R.string.dunning_banner_still_off_title to R.string.dunning_banner_still_off_body
        }
        DhInfoBanner(stringResource(title), stringResource(body), Polite, warning = !draft.enabled && wasOn)
    }
    if (adding) s.draft?.let { AddOffsetSheet(it.offsetsDays, onAdd = vm::add) { adding = false } }
    preview?.let { PreviewSheet(it, onRetry = { vm.openPreview(it.offset) }, onDismiss = vm::closePreview) }
    if (confirmOff) {
        DhDialog(onDismiss = { confirmOff = false }, buttons = {
            DhDialogButtons(
                stringResource(R.string.dunning_off_keep),
                {
                    confirmOff = false
                    vm.setEnabled(true)
                },
                stringResource(R.string.dunning_off_confirm),
                {
                    confirmOff = false
                    vm.save()
                },
            )
        }) {
            Text(stringResource(R.string.dunning_off_title), Modifier.semantics { heading() }, style = TeachHubText.h3)
            Text(stringResource(R.string.dunning_off_body), style = TeachHubText.body)
        }
    }
}

@Composable
private fun Offsets(offsets: List<Int>, enabled: Boolean, onPreview: (Int) -> Unit, onRemove: (Int) -> Unit, onAdd: () -> Unit) {
    DhSectionLabel(stringResource(R.string.dunning_offsets, offsets.size, MAX_OFFSETS))
    DhListGroup {
        offsets.forEach { offset ->
            val text = offsetText(offset)
            val remove = stringResource(R.string.dunning_remove, text.replaceFirstChar(Char::lowercase))
            DhListRow(
                text,
                onClick = { if (enabled) onPreview(offset) },
                trailing = if (offsets.size > 1) ({ DhIconButton(R.drawable.ic_close, remove, { onRemove(offset) }) }) else null,
            )
        }
    }
    Caption(stringResource(R.string.dunning_offsets_hint))
    if (offsets.size == 1) Caption(stringResource(R.string.dunning_min))
    if (offsets.size < MAX_OFFSETS) DhTextButton(stringResource(R.string.dunning_add), onAdd, enabled = enabled) else Caption(stringResource(R.string.dunning_max))
}

/** T18a: chỉ đưa mốc vào form, chưa lưu. */
@Composable
private fun AddOffsetSheet(offsets: List<Int>, onAdd: (Int) -> Unit, onDismiss: () -> Unit) {
    var side by rememberSaveable { mutableStateOf(OffsetSide.After) }
    var days by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<OffsetProblem?>(null) }
    val submit = {
        when (val r = offsetInput(side, days, offsets)) {
            is OffsetInput.Bad -> problem = r.problem
            is OffsetInput.Ok -> {
                onAdd(r.offset)
                onDismiss()
            }
        }
    }
    Sheet(stringResource(R.string.dunning_add_title), onDismiss) {
        DhSegmented(
            listOf(R.string.dunning_side_before, R.string.dunning_side_due, R.string.dunning_side_after).map { stringResource(it) },
            side.ordinal,
            {
                side = OffsetSide.entries[it]
                problem = null
            },
        )
        val error = when (problem) {
            null -> null
            OffsetProblem.BeforeRange -> stringResource(R.string.dunning_days_range, BEFORE_MAX_DAYS)
            OffsetProblem.AfterRange -> stringResource(R.string.dunning_days_range, AFTER_MAX_DAYS)
            OffsetProblem.Duplicate -> stringResource(if (side == OffsetSide.DueDay) R.string.dunning_duplicate_due else R.string.dunning_duplicate)
        }
        if (side == OffsetSide.DueDay) {
            if (error != null) Text(error, Polite, style = TeachHubText.caption, color = MaterialTheme.colorScheme.error)
        } else {
            val label = stringResource(R.string.dunning_days)
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
                Text("$label *", Modifier.clearAndSetSemantics {}, style = TeachHubText.label, color = MaterialTheme.colorScheme.onSurface)
                DhTextField(
                    value = days,
                    onValueChange = {
                        days = it.filter(Char::isDigit).take(2)
                        problem = null
                    },
                    label = null,
                    supportingText = error,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                )
            }
        }
        DhPrimaryButton(stringResource(R.string.dunning_add_confirm), submit)
    }
}

/** T18b: nội dung email do server dựng. */
@Composable
private fun PreviewSheet(p: PreviewState, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Sheet(stringResource(R.string.dunning_preview_title, offsetText(p.offset)), onDismiss) {
        Caption(stringResource(R.string.dunning_preview_sample))
        when {
            p.body != null -> DhCard {
                Caption(stringResource(R.string.dunning_preview_email))
                Text(p.body.title, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
                Text(p.body.body, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
            }
            p.failed -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.dunning_preview_failed), Polite.weight(1f), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
                DhTextButton(stringResource(R.string.retry), onRetry)
            }
            else -> DhSkeletonText()
        }
        Caption(stringResource(R.string.dunning_preview_note))
        DhSecondaryButton(stringResource(R.string.class_form_close), onDismiss, Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(start = Dimens.spacingPage, end = Dimens.spacingPage, bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = TeachHubText.h3, color = MaterialTheme.colorScheme.onSurface)
                DhIconButton(R.drawable.ic_close, stringResource(R.string.class_form_close), onDismiss)
            }
            content()
        }
    }
}

@Composable
private fun Caption(text: String) = Text(text, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

// --- T19, V22 ---

private enum class QuietField { Start, End }

/** Từ cỡ chữ này hai ô giờ xếp dọc. */
private const val STACKED_FONT_SCALE = 1.3f

@Composable
fun QuietHoursScreen(vm: QuietHoursViewModel, online: StateFlow<Boolean>, onBack: () -> Unit) {
    var picking by rememberSaveable { mutableStateOf<QuietField?>(null) }
    SettingScaffold(
        stringResource(R.string.quiet_title),
        vm,
        online,
        doneText = { stringResource(R.string.quiet_saved) },
        onBack = onBack,
        canSave = { quietMinutes(it) > 0 },
    ) { draft, _, enabled ->
        Text(stringResource(R.string.quiet_intro), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val same = quietMinutes(draft) == 0
        val start: @Composable (Modifier) -> Unit = { m -> TimeField(R.string.quiet_start, draft.start, null, enabled, m) { picking = QuietField.Start } }
        val end: @Composable (Modifier) -> Unit = { m ->
            TimeField(R.string.quiet_end, draft.end, stringResource(R.string.quiet_same).takeIf { same }, enabled, m) { picking = QuietField.End }
        }
        if (LocalDensity.current.fontScale >= STACKED_FONT_SCALE) {
            start(Modifier.fillMaxWidth())
            end(Modifier.fillMaxWidth())
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                start(Modifier.weight(1f))
                end(Modifier.weight(1f))
            }
        }
        if (!same) {
            val minutes = quietMinutes(draft)
            val length = listOfNotNull(
                (minutes / 60).takeIf { it > 0 }?.let { stringResource(R.string.quiet_hours, it) },
                (minutes % 60).takeIf { it > 0 }?.let { stringResource(R.string.quiet_minutes, it) },
            ).joinToString(" ")
            Column(Polite, verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
                Caption(stringResource(if (overnight(draft)) R.string.quiet_summary_overnight else R.string.quiet_summary, draft.start, draft.end, length))
                if (holdsDunning(draft)) Caption(stringResource(R.string.quiet_holds_dunning, draft.end))
            }
        }
        DhSectionLabel(stringResource(R.string.quiet_still_sent))
        DhListGroup {
            DhListRow(stringResource(R.string.quiet_sent_absent))
            DhListRow(stringResource(R.string.quiet_sent_change))
        }
        DhInfoBanner(stringResource(R.string.quiet_banner_title), stringResource(R.string.quiet_banner_body))
        picking?.let { field ->
            TimeDialog(if (field == QuietField.Start) draft.start else draft.end, { picking = null }) { time ->
                vm.edit { if (field == QuietField.Start) it.copy(start = time) else it.copy(end = time) }
            }
        }
    }
}

@Composable
private fun TimeField(label: Int, value: String, error: String?, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val name = stringResource(label)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
        Text(name, style = TeachHubText.label, color = MaterialTheme.colorScheme.onSurface)
        // Nút tự đọc tên ô kèm giờ.
        Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "$name, $value" }) {
            SelectInput(value, placeholder = null, isError = error != null, onClick = onClick, enabled = enabled)
        }
        if (error != null) Text(error, Polite, style = TeachHubText.caption, color = MaterialTheme.colorScheme.error)
    }
}
