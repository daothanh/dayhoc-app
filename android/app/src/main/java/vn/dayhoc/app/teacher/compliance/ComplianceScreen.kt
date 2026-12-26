package vn.dayhoc.app.teacher.compliance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCheckbox
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.DhThresholdBar
import vn.dayhoc.app.core.designsystem.STACKED_BUTTONS_FONT_SCALE
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.showWithAction
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.fees.Caption
import vn.dayhoc.app.teacher.fees.RevenueList
import vn.dayhoc.app.teacher.fees.RevenueListViewModel
import vn.dayhoc.app.teacher.fees.percentText

private val Polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** [T13] Tuân thủ & thuế (O08–O11, O14). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComplianceScreen(vm: ComplianceViewModel, onBack: () -> Unit, onOpenBook: (year: Int) -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val prompt = if (s.number?.unsure == true) DiscardPrompt.Sent else DiscardPrompt.Form
    UnsavedChanges.Report(s.number?.dirty == true, saving = s.number?.sending == true, prompt)
    val snackbar = remember { SnackbarHostState() }
    s.notice?.let { Notice(it, snackbar, vm) }
    Scaffold(
        topBar = { DhAppBar(title = stringResource(R.string.tax_title), onBack = onBack, backDescription = stringResource(R.string.back)) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(s.refreshing, { vm.refresh(pull = true) }, Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                if (s.offline) {
                    DhEmptyState(
                        title = stringResource(R.string.ov_offline_title),
                        description = stringResource(R.string.tax_offline_body),
                        actionText = stringResource(R.string.retry),
                        onAction = { vm.refresh() },
                        illustration = DhIllustrationType.Error,
                    )
                } else {
                    Revenue(s, vm, onOpenBook)
                    Todos(s, vm)
                }
                Caption(stringResource(R.string.tax_disclaimer))
            }
        }
    }
    s.number?.let { form ->
        when {
            form.closing -> DhConfirmDialog(
                stringResource(prompt.title),
                stringResource(prompt.body),
                stringResource(prompt.stay),
                vm::stayInNumber,
                stringResource(prompt.discard),
                vm::closeNumber,
            )
            form.removing -> RemoveDialog(form, vm)
            else -> NumberSheet(form, vm)
        }
    }
}

@Composable
private fun Notice(notice: ComplianceNotice, snackbar: SnackbarHostState, vm: ComplianceViewModel) {
    val text = stringResource(
        when (notice) {
            ComplianceNotice.RefreshFailed -> R.string.ov_refresh_failed
            ComplianceNotice.DismissFailed -> R.string.tax_dismiss_failed
            ComplianceNotice.MarkFailed -> R.string.compliance_save_failed
            ComplianceNotice.MarkInProgress -> R.string.fees_error_in_progress
            is ComplianceNotice.MarkUnsure -> R.string.todo_mark_unsure
            ComplianceNotice.NumberSaved -> R.string.reg_saved
            ComplianceNotice.NumberRemoved -> R.string.reg_removed
        },
    )
    val retry = stringResource(R.string.retry)
    LaunchedEffect(notice) {
        if (notice is ComplianceNotice.MarkUnsure) {
            val result = snackbar.showWithAction(text, retry)
            vm.noticeShown()
            // Không thử lại: tải để thấy server đã lưu hay chưa.
            if (result == SnackbarResult.ActionPerformed) vm.mark(notice.done) else vm.loadChecklist()
        } else {
            snackbar.showSnackbar(text)
            vm.noticeShown()
        }
    }
}

@Composable
private fun Revenue(s: ComplianceUiState, vm: ComplianceViewModel, onOpenBook: (Int) -> Unit) {
    val years = s.years
    if (years.isNotEmpty()) {
        val large = LocalDensity.current.fontScale >= STACKED_BUTTONS_FONT_SCALE
        DhSegmented(years.map { if (large) it.toString() else stringResource(R.string.tax_year, it.toString()) }, years.indexOf(s.year), { vm.select(years[it]) })
    }
    if (s.canReturnToNow) DhTextButton(stringResource(R.string.tax_back_now), { s.nowYear?.let(vm::select) })
    val book = s.book
    s.banner?.let { t ->
        DhInfoBanner(
            stringResource(if (t.level == TaxLevel.Exceeded) R.string.tax_banner_reached else R.string.tax_banner_near, book?.year.toString(), shortVnd(t.thresholdAmount)),
            stringResource(R.string.tax_banner_sum, formatVnd(book?.cumulativeAmount ?: 0)),
            actionText = stringResource(R.string.class_form_close),
            onAction = vm::dismissBanner,
            warning = true,
            actionDescription = stringResource(R.string.tax_banner_close),
            actionEnabled = !s.dismissing,
        )
    }
    DhSectionLabel(s.year?.let { stringResource(R.string.tax_section, it.toString()) } ?: stringResource(R.string.tax_section_unknown))
    when {
        book != null -> {
            DhCard {
                Text(formatVnd(book.cumulativeAmount), style = TeachHubText.h1, color = MaterialTheme.colorScheme.onSurface)
                Caption(stringResource(R.string.tax_sum_note, book.year.toString()))
                barThreshold(book.thresholds)?.let { Progress(it, book.thresholds) }
            }
            DhListGroup {
                DhListRow(stringResource(R.string.book_title), subtitle = stringResource(R.string.tax_book_row, book.year.toString()), onClick = { onOpenBook(book.year) }, trailing = { DhChevron() })
            }
        }
        s.bookError != null -> FailedCard(stringResource(R.string.tax_book_failed)) { vm.loadBook() }
        else -> DhCard {
            DhSkeletonBar(180.dp, 20.dp)
            DhSkeletonBar(240.dp, 9.dp)
            DhSkeletonBar(null, 12.dp)
            DhSkeletonBar(280.dp, 9.dp)
        }
    }
}

@Composable
private fun Progress(bar: TaxThresholdDto, thresholds: List<TaxThresholdDto>) {
    val percent = percentText(bar.progressPercent)
    val limit = shortVnd(bar.thresholdAmount)
    val warn = shortVnd(bar.warnAmount)
    val warning = bar.level != TaxLevel.Below
    val spoken = stringResource(if (warning) R.string.tax_bar_spoken_passed else R.string.tax_bar_spoken_below, percent, limit, warn)
    Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("$percent%", style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
            Caption(stringResource(R.string.tax_bar_limit, limit))
        }
        DhThresholdBar((bar.progressPercent / 100).toFloat(), if (bar.thresholdAmount > 0) bar.warnAmount.toFloat() / bar.thresholdAmount else 1f, warning)
    }
    val all = thresholds.sortedBy { it.thresholdAmount }.map { shortVnd(it.thresholdAmount) }
    val reached = thresholds.filter { it.level == TaxLevel.Exceeded }
    val two = all.size == 2
    Caption(
        listOfNotNull(
            when {
                reached.isEmpty() -> null
                two && reached.size == 2 -> stringResource(R.string.tax_bar_both, all[0], all[1])
                else -> stringResource(R.string.tax_bar_one, shortVnd(reached.maxOf { it.thresholdAmount }))
            },
            stringResource(R.string.tax_bar_warn, warn),
            if (two && reached.size < 2) stringResource(R.string.tax_bar_two, all[0], all[1]) else null,
        ).joinToString(" "),
    )
}

@Composable
private fun Todos(s: ComplianceUiState, vm: ComplianceViewModel) {
    DhSectionLabel(stringResource(R.string.todo_section))
    val list = s.checklist
    when {
        list != null -> {
            val items = visibleItems(list)
            DhListGroup {
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = Dimens.spacingControl, vertical = Dimens.spacingContent)) {
                    Text(stringResource(R.string.todo_progress, items.count { it.done }, items.size), style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
                    items.firstOrNull { !it.done }?.let { Caption(stringResource(R.string.todo_next, it.title)) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
                items.forEach { item ->
                    if (item.itemKey == REGISTERED) {
                        DhListRow(
                            item.title,
                            Modifier.toggleable(item.done, enabled = !s.marking, role = Role.Checkbox, onValueChange = vm::mark),
                            subtitle = if (item.done) stringResource(R.string.todo_reg_done) else item.description,
                            trailing = { DhCheckbox(item.done, null, enabled = !s.marking) },
                        )
                    } else {
                        val number = savedNumber(list)
                        DhListRow(
                            item.title,
                            subtitle = if (number != null) stringResource(R.string.todo_no_done, number) else item.description,
                            subtitleMaxLines = if (number != null) 1 else Int.MAX_VALUE,
                            onClick = vm::openNumber,
                            trailing = { DhChevron() },
                        )
                    }
                }
            }
            Caption(stringResource(R.string.todo_later))
        }
        s.checklistError != null -> FailedCard(stringResource(R.string.todo_failed), vm::loadChecklist)
        else -> DhCard {
            repeat(2) {
                DhSkeletonBar(180.dp, 12.dp)
                DhSkeletonBar(240.dp, 9.dp)
            }
        }
    }
}

@Composable
private fun FailedCard(text: String, onRetry: () -> Unit) = DhCard {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Polite.weight(1f), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
        DhTextButton(stringResource(R.string.retry), onRetry)
    }
}

/** [T13b] Sổ doanh thu của [year] (O13): chung danh sách với T12b. */
@Composable
fun RevenueBookScreen(vm: RevenueListViewModel, year: Int, onBack: () -> Unit, onOpenInvoice: (String) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.book_title),
                subtitle = stringResource(R.string.tax_year, year.toString()),
                onBack = onBack,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        RevenueList(
            vm, snackbar, stringResource(R.string.book_total, year.toString()), stringResource(R.string.book_empty, year.toString()), onOpenInvoice,
            Modifier.padding(padding), note = stringResource(R.string.book_note),
        )
    }
}

/** [T13a] O16, O17. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NumberSheet(form: NumberForm, vm: ComplianceViewModel) {
    // Đọc state lúc vuốt: đang gửi thì sheet không trượt ẩn.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(vm) { { it != SheetValue.Hidden || vm.state.value.number?.sending != true } },
    )
    ModalBottomSheet(onDismissRequest = vm::leaveNumber, sheetState = sheetState) {
        Column(
            Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (form.saved == null) R.string.reg_title_new else R.string.reg_title_edit),
                    Modifier.weight(1f).semantics { heading() },
                    style = TeachHubText.h3,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                DhIconButton(R.drawable.ic_close, stringResource(R.string.class_form_close), vm::leaveNumber)
            }
            val label = stringResource(R.string.reg_field)
            val invalid = form.error as? WriteError.Invalid
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
                Text(label, Modifier.clearAndSetSemantics {}, style = TeachHubText.label, color = MaterialTheme.colorScheme.onSurface)
                DhTextField(
                    value = form.text,
                    onValueChange = vm::editNumber,
                    label = null,
                    supportingText = if (invalid != null) invalid.message ?: stringResource(R.string.reg_invalid) else stringResource(R.string.reg_hint, REGISTRATION_MAX),
                    isError = invalid != null,
                    enabled = !form.sending,
                    // Bàn phím không học số giấy.
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.saveNumber() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                )
            }
            when (form.error) {
                WriteError.Offline -> ErrorText(stringResource(R.string.error_network))
                WriteError.InProgress -> ErrorText(stringResource(R.string.fees_error_in_progress))
                WriteError.Failed -> ErrorText(stringResource(R.string.compliance_save_failed))
                else -> if (form.unsure) DhInfoBanner(stringResource(R.string.reg_unsure_title), stringResource(R.string.reg_unsure_body), Polite, warning = true)
            }
            DhPrimaryButton(
                stringResource(if (form.unsure) R.string.reg_save_again else R.string.reg_save),
                vm::saveNumber,
                enabled = form.canSave || form.sending,
                loading = form.sending,
                loadingText = stringResource(R.string.payout_saving),
            )
            if (form.saved != null && !form.unsure) DhSecondaryButton(stringResource(R.string.reg_remove), vm::askRemove, Modifier.fillMaxWidth(), enabled = !form.sending)
        }
    }
}

/** O18. */
@Composable
private fun RemoveDialog(form: NumberForm, vm: ComplianceViewModel) {
    DhDialog(vm::keepNumber, buttons = {
        Column {
            val error = when (form.error) {
                null -> null
                WriteError.Offline -> R.string.error_network
                WriteError.InProgress -> R.string.fees_error_in_progress
                WriteError.Unsure -> R.string.reg_remove_unsure
                else -> R.string.reg_remove_failed
            }
            if (error != null) ErrorText(stringResource(error))
            DhDialogButtons(
                stringResource(R.string.reg_remove_keep),
                vm::keepNumber,
                stringResource(R.string.reg_remove_confirm),
                vm::removeNumber,
                loading = form.sending,
                loadingText = stringResource(R.string.reg_removing),
            )
        }
    }) {
        Text(stringResource(R.string.reg_remove_title), Modifier.semantics { heading() }, style = TeachHubText.h3, color = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(R.string.reg_remove_body, form.saved.orEmpty()), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun ErrorText(text: String) = Text(text, Polite, style = TeachHubText.caption, color = MaterialTheme.colorScheme.error)
