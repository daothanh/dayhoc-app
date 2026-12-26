package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.ThousandsTransformation
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.onboarding.FeeTypes

private val Live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** [T07e] Học phí riêng của em ở một lớp (Figma W03–W05). Chỉ gửi khi bấm Lưu ở sheet xác nhận. */
@Composable
fun FeeOverrideScreen(viewModel: FeeOverrideViewModel, online: StateFlow<Boolean>, onClose: () -> Unit, onDone: (EditResult) -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    LaunchedEffect(s.result) { s.result?.let(onDone) }

    var leaving by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { if (!s.saving && s.result == null) if (s.unsaved) leaving = true else onClose() }
    UnsavedChanges.Report(s.unsaved, saving = s.saving, if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form)
    BackHandler(enabled = s.saving || s.unsaved) { close() }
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

    Scaffold(
        topBar = {
            DhAppBar(
                title = if (s.studentName.isEmpty()) stringResource(R.string.fee_override_row) else stringResource(R.string.fee_override_title, s.studentName),
                onBack = close,
                backDescription = stringResource(R.string.class_form_close),
                backIcon = R.drawable.ic_close,
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            if (!hasNetwork) DhOfflineBanner(stringResource(R.string.today_offline_title), stringResource(R.string.student_edit_offline))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                val base = s.base
                when {
                    s.failed -> DhEmptyState(
                        title = stringResource(R.string.fee_override_load_failed),
                        description = null,
                        actionText = stringResource(R.string.retry),
                        onAction = viewModel::load,
                    )
                    base == null -> repeat(4) { DhSkeletonRow() }
                    else -> Form(s, base, viewModel)
                }
            }
            if (!s.failed) {
                DhBottomActionBar {
                    if (s.readOnly) {
                        Text(stringResource(R.string.class_settings_read_only), Live, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                            if (s.preview == null) ProblemBanner(s, viewModel)
                            DhPrimaryButton(stringResource(R.string.class_form_review), viewModel::preview, enabled = s.canPreview && hasNetwork, loading = s.previewing)
                        }
                    }
                }
            }
        }
    }
    s.adding?.let { DiscountSheet(it, s.base?.feeType, viewModel) }
    s.preview?.let { ConfirmSheet(s, it, hasNetwork, viewModel) }
}

@Composable
private fun ProblemBanner(s: FeeOverrideUiState, vm: FeeOverrideViewModel) {
    val problem = s.problem ?: return
    if (problem == FeeProblem.Conflict) {
        DhInfoBanner(
            stringResource(R.string.fee_override_conflict, s.studentName), null, Live,
            actionText = stringResource(R.string.student_dunning_reload), onAction = vm::load, warning = true,
        )
        return
    }
    val text = when (problem) {
        FeeProblem.PreviewFailed -> stringResource(R.string.fee_override_preview_failed)
        FeeProblem.Unsure -> stringResource(R.string.fee_override_unsure)
        FeeProblem.RateLimited -> stringResource(R.string.invite_rate_limited)
        is FeeProblem.Rejected -> problem.message
        else -> stringResource(R.string.fee_override_save_failed)
    }
    DhInfoBanner(text, null, Live, warning = true)
}

@Composable
private fun Form(s: FeeOverrideUiState, base: StudentProfileEnrollmentDto, vm: FeeOverrideViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val e = s.edit
    val enabled = !s.locked
    val wrong = s.showErrors && feeAmountWrong(e)
    val focus = remember { FocusRequester() }
    LaunchedEffect(wrong) { if (wrong) focus.requestFocus() }
    val problem = if (wrong) stringResource(R.string.fee_override_amount_zero) else null
    FormField(
        stringResource(
            when (base.feeType) {
                FeeTypes.MONTHLY -> R.string.fee_override_amount_monthly
                FeeTypes.COURSE -> R.string.fee_override_amount_course
                else -> R.string.fee_override_amount_per_session
            },
        ),
        Modifier.fillMaxWidth(),
        error = problem,
        helper = stringResource(
            R.string.fee_override_amount_helper,
            base.className,
            formatVnd(base.classFeeAmount ?: 0) + "/" + stringResource(feeUnitRes(base.feeType ?: FeeTypes.PER_SESSION)),
        ),
    ) {
        MoneyField(e.amount, vm::setAmount, problem, enabled, Modifier.focusRequester(focus))
    }

    val rules = base.classFeeRules
    if (base.feeType == FeeTypes.PER_SESSION && rules != null) {
        DhSectionLabel(stringResource(R.string.fee_override_rules))
        DhCard {
            RuleRow(R.string.class_form_charge_excused, e.chargeExcused, rules.chargeExcused, enabled, vm::setChargeExcused)
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
            RuleRow(R.string.class_form_charge_unexcused, e.chargeUnexcused, rules.chargeUnexcused, enabled, vm::setChargeUnexcused)
        }
    }

    DhSectionLabel(stringResource(R.string.fee_override_discounts, e.discounts.size, MAX_DISCOUNTS))
    if (e.discounts.isEmpty()) {
        Text(stringResource(R.string.fee_override_discounts_none), style = TeachHubText.body, color = muted)
    } else {
        DhListGroup {
            e.discounts.forEachIndexed { i, d ->
                val spoken = stringResource(R.string.fee_override_discount_remove_a11y, d.description)
                DhListRow(
                    d.description,
                    subtitle = discountText(d, base.feeType),
                    trailing = {
                        DhTextButton(
                            stringResource(R.string.fee_override_discount_remove),
                            { vm.removeDiscount(i) },
                            Modifier.semantics { contentDescription = spoken },
                            enabled = enabled,
                        )
                    },
                )
            }
        }
    }
    if (e.discounts.size < MAX_DISCOUNTS) {
        DhTextButton(stringResource(R.string.fee_override_discount_add), vm::openDiscount, enabled = enabled)
    } else {
        Text(stringResource(R.string.fee_override_discounts_full), style = TeachHubText.caption, color = muted)
    }

    val after = s.after
    if (after != null && after.discounts.isNotEmpty()) After(base, after)
    if (e.custom) DhTextButton(stringResource(R.string.fee_override_use_class), vm::useClassFee, enabled = enabled)
}

@Composable
private fun RuleRow(title: Int, own: Boolean?, classRule: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val on = own ?: classRule
    val sub = when {
        on == classRule -> if (on) R.string.fee_override_rule_class_on else R.string.fee_override_rule_class_off
        else -> if (on) R.string.fee_override_rule_own_on else R.string.fee_override_rule_own_off
    }
    SwitchRow(stringResource(title), stringResource(sub), on, enabled, onChange)
}

@Composable
private fun discountText(d: FeeDiscountDto, feeType: String?): String? = when {
    d.percent != null -> stringResource(R.string.fee_override_discount_percent, d.percent)
    d.amount != null -> stringResource(
        R.string.fee_override_discount_amount,
        formatVnd(d.amount),
        stringResource(if (feeType == FeeTypes.COURSE) R.string.fee_override_unit_installment else R.string.student_fee_unit_monthly),
    )
    else -> null
}

/** Khối "SAU GIẢM" (B4). */
@Composable
private fun After(base: StudentProfileEnrollmentDto, o: FeeOverrideDto) {
    val a = feeAfter(base, o)
    val perSession = base.feeType == FeeTypes.PER_SESSION
    DhSectionLabel(stringResource(R.string.fee_override_after))
    DhListGroup {
        // Lớp theo buổi: giảm số tiền tính theo tháng, nằm ở dòng dưới.
        val minus = o.discounts.mapNotNull { d -> d.percent?.let { "$it%" } ?: d.amount?.takeIf { !perSession }?.let(::formatVnd) }
        DhListRow(
            stringResource(
                when (base.feeType) {
                    FeeTypes.MONTHLY -> R.string.fee_override_after_monthly
                    FeeTypes.COURSE -> R.string.fee_override_after_installment
                    else -> R.string.fee_override_after_per_session
                },
            ),
            subtitle = if (minus.isEmpty()) null else (listOf(formatVnd(a.base)) + minus).joinToString(" − "),
            trailing = { Text(formatVnd(a.amount), style = TeachHubText.bodyBold) },
        )
        if (a.monthlyOff > 0) DhListRow(stringResource(R.string.fee_override_monthly_off, formatVnd(a.monthlyOff)))
    }
    if (a.odd) OddNote()
    if (a.free) DhInfoBanner(stringResource(R.string.fee_override_free_title), stringResource(R.string.fee_override_free_body), Live)
}

@Composable
private fun OddNote() = Text(stringResource(R.string.fee_override_odd), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun MoneyField(value: String, onChange: (String) -> Unit, problem: String?, enabled: Boolean, modifier: Modifier = Modifier, money: Boolean = true) = DhTextField(
    value = value,
    onValueChange = onChange,
    label = null,
    isError = problem != null,
    enabled = enabled,
    suffix = if (money) "đ" else "%",
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    visualTransformation = if (money) ThousandsTransformation else VisualTransformation.None,
    maxLines = 1,
    modifier = modifier.fillMaxWidth().semantics { if (problem != null) error(problem) },
)

/** Sheet thêm giảm trừ (W04). Chỉ thêm vào form, chưa gửi gì. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscountSheet(d: DiscountDraft, feeType: String?, vm: FeeOverrideViewModel) {
    val course = feeType == FeeTypes.COURSE
    ModalBottomSheet(onDismissRequest = vm::closeDiscount, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(stringResource(R.string.discount_title), vm::closeDiscount)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                val nameError = if (d.showErrors && d.nameWrong) stringResource(R.string.discount_name_error) else null
                FormField(
                    stringResource(R.string.discount_name), Modifier.fillMaxWidth(), required = true, error = nameError, helper = stringResource(R.string.discount_name_helper),
                ) {
                    DhTextField(
                        value = d.name,
                        onValueChange = vm::setDiscountName,
                        label = null,
                        isError = nameError != null,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth().semantics { if (nameError != null) error(nameError) },
                    )
                }
                DhSegmented(
                    listOf(stringResource(R.string.discount_kind_percent), stringResource(R.string.discount_kind_amount)),
                    if (d.percent) 0 else 1,
                    { vm.setDiscountPercent(it == 0) },
                )
                val valueError = when {
                    !d.showErrors || !d.valueWrong -> null
                    d.percent -> stringResource(R.string.discount_percent_error)
                    else -> stringResource(R.string.discount_amount_error)
                }
                FormField(
                    stringResource(if (d.percent) R.string.discount_percent else if (course) R.string.discount_amount_installment else R.string.discount_amount_monthly),
                    Modifier.fillMaxWidth(),
                    required = true,
                    error = valueError,
                    helper = when {
                        d.percent -> null
                        course -> stringResource(R.string.discount_amount_helper_installment)
                        else -> stringResource(R.string.discount_amount_helper_monthly)
                    },
                ) {
                    MoneyField(d.value, vm::setDiscountValue, valueError, enabled = true, money = !d.percent)
                }
            }
            DhPrimaryButton(stringResource(R.string.discount_title), vm::addDiscount, Modifier.fillMaxWidth())
        }
    }
}

/** Sheet xác nhận (W05): tháng bị ảnh hưởng lấy từ bản xem trước của server. */
@Composable
private fun ConfirmSheet(s: FeeOverrideUiState, p: FeePreview, online: Boolean, vm: FeeOverrideViewModel) {
    val base = s.base ?: return
    val r = p.result
    ImpactSheet(stringResource(R.string.fee_confirm_title), stringResource(R.string.fee_confirm_save), s.saving, vm::save, vm::dismissPreview, enabled = online) {
        DhListGroup {
            val who = stringResource(R.string.fee_confirm_who, s.studentName, base.className)
            val change = feeChangeText(base, p.after, rememberStr()).joinToString("\n")
            DhListRow(who, subtitle = change, description = who + ". " + change.replace("→", stringResource(R.string.fee_confirm_becomes)))
            r.refreshedPeriods.forEach { DhListRow(stringResource(R.string.fee_confirm_month, periodLabel(it)), subtitle = stringResource(R.string.fee_confirm_draft)) }
            if (r.refreshedPeriods.isEmpty()) {
                DhListRow(stringResource(R.string.fee_confirm_month_open, periodLabel(r.appliesFromMonth)), subtitle = stringResource(R.string.fee_confirm_whole_month))
            }
            nextPeriod(r)?.let { DhListRow(stringResource(R.string.fee_confirm_from, periodLabel(it)), subtitle = stringResource(R.string.fee_confirm_from_sub)) }
        }
        if (p.after.discounts.isNotEmpty() && feeAfter(base, p.after).odd) OddNote()
        val note = stringResource(R.string.fee_confirm_sent_note)
        Text(
            if (r.refreshedPeriods.isEmpty()) note else note + " " + stringResource(R.string.fee_confirm_draft_note),
            style = TeachHubText.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ProblemBanner(s, vm)
        if (!online) Text(stringResource(R.string.student_edit_offline), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
