package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.ThousandsTransformation
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.classes.SelectInput
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.onboarding.DateDialog

/** Vùng thấp hơn mức này (nhân theo cỡ chữ) thì banner cuộn cùng phần nhập liệu. shortcut: ngưỡng ước tính, chỉnh khi thử trên máy thấp. */
internal val COMPACT_HEIGHT = 340.dp

/** [T11a] Đánh dấu đã thu. Gửi mà mất phản hồi thì sheet đổi thành lần ghi chưa rõ (TR21), không sửa được nội dung. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordPaymentSheet(form: RecordForm, debt: StudentReceivableHistoryDto, s: StudentDebtUiState, zone: ZoneId, vm: StudentDebtViewModel, onViewPayments: () -> Unit) {
    val id = form.invoice.id
    // Đọc state lúc vuốt: đang gửi thì sheet không trượt ẩn.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(vm, id) { { it != SheetValue.Hidden || vm.state.value.let { now -> now.record?.sending != true && now.resending != id } } },
    )
    ModalBottomSheet(onDismissRequest = vm::dismissRecord, sheetState = sheetState) {
        BoxWithConstraints(Modifier.navigationBarsPadding().imePadding()) {
            val compact = maxHeight < COMPACT_HEIGHT * LocalDensity.current.fontScale
            Column(Modifier.padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.record_action),
                        Modifier.weight(1f).align(Alignment.CenterVertically).semantics { heading() },
                        style = TeachHubText.h3,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    DhIconButton(R.drawable.ic_close, stringResource(R.string.debt_remind_close), vm::dismissRecord)
                }
                val unsure = s.attemptFor(id)?.takeIf { !form.sending }
                if (unsure != null) UnsureBody(unsure, form, debt, s, zone, compact, vm, onViewPayments) else FormBody(form, debt, zone, compact, vm)
            }
        }
    }
}

/** Phần nhập liệu cuộn, chân sheet cố định; [compact] thì [banner] vào cuối phần cuộn. */
@Composable
private fun ColumnScope.SheetBody(compact: Boolean, banner: (@Composable () -> Unit)?, footer: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        content()
        if (compact) banner?.invoke()
    }
    if (!compact) banner?.invoke()
    footer()
}

@Composable
private fun InvoiceLine(form: RecordForm, debt: StudentReceivableHistoryDto) = Text(
    stringResource(R.string.record_invoice, debt.studentName, periodLabel(form.invoice.periodMonth), form.invoice.code.orEmpty()),
    style = TeachHubText.body,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun ColumnScope.FormBody(form: RecordForm, debt: StudentReceivableHistoryDto, zone: ZoneId, compact: Boolean, vm: StudentDebtViewModel) {
    val colors = MaterialTheme.colorScheme
    val amountFocus = remember { FocusRequester() }
    val amountView = remember { BringIntoViewRequester() }
    val dateView = remember { BringIntoViewRequester() }
    val noteView = remember { BringIntoViewRequester() }
    val bannerView = remember { BringIntoViewRequester() }
    var pickDate by remember { mutableStateOf(false) }
    val hasClass = debt.enrollments.isNotEmpty()
    val note = amountNote(form, debt)
    val noteTooLong = form.note.trim().length > PAYMENT_NOTE_MAX
    val banner = recordBanner(form, debt)

    // Sang "Một phần" thì bàn phím số tự mở.
    LaunchedEffect(form.full) { if (!form.full) amountFocus.requestFocus() }
    LaunchedEffect(form.stale, form.reload, form.rejected, form.claimPending) {
        when {
            form.claimPending -> bannerView.bringIntoView()
            note?.blocks == true -> amountView.bringIntoView()
            RecordField.PaidOn in form.rejected -> dateView.bringIntoView()
            RecordField.Note in form.rejected -> noteView.bringIntoView()
            form.stale || form.reload == Reload.Failed -> bannerView.bringIntoView()
        }
    }
    SheetBody(
        compact,
        banner = banner?.let { b -> { RecordBannerView(b, hasClass, Modifier.bringIntoViewRequester(bannerView)) } },
        footer = {
            form.error?.let {
                ErrorText(
                    stringResource(
                        when (it) {
                            RecordError.NotSaved -> R.string.record_error_not_saved
                            RecordError.RateLimited -> R.string.fees_error_rate
                            RecordError.Generic -> R.string.record_error_generic
                        },
                    ),
                )
            }
            val submit = when {
                form.reload != null -> stringResource(R.string.record_reload)
                form.amount > 0 -> stringResource(R.string.record_submit, formatVnd(form.amount))
                else -> stringResource(R.string.record_submit_empty)
            }
            DhPrimaryButton(
                submit,
                {
                    vm.submitRecord()
                    // Bị chặn vì ô tiền: đưa con trỏ về ô.
                    val now = vm.state.value
                    val f = now.record
                    if (f != null && !f.busy && !f.full && now.debt?.let { amountNote(f, it)?.blocks } == true) amountFocus.requestFocus()
                },
                enabled = !form.claimPending,
                loading = form.busy,
                loadingText = if (form.sending) stringResource(R.string.record_sending) else submit,
            )
        },
    ) {
        InvoiceLine(form, debt)
        Text(stringResource(R.string.record_remaining, formatVnd(form.invoice.remainingAmount)), style = TeachHubText.body, color = colors.onSurfaceVariant)
        if (debt.ledgerBalanceAmount < 0) {
            Text(
                stringResource(if (hasClass) R.string.record_credit else R.string.record_credit_no_class, formatVnd(-debt.ledgerBalanceAmount), formatVnd(form.invoice.remainingAmount)),
                style = TeachHubText.body,
                color = colors.onSurface,
            )
        }
        DhSegmented(listOf(stringResource(R.string.record_full), stringResource(R.string.record_part)), if (form.full) 0 else 1, { vm.setFull(it == 0) })
        Label(stringResource(R.string.record_amount))
        DhTextField(
            value = if (form.full) form.invoice.remainingAmount.toString() else form.typed,
            onValueChange = vm::setAmount,
            label = null,
            placeholder = "0",
            supportingText = amountText(note),
            isError = note?.blocks == true,
            readOnly = form.full,
            enabled = !form.busy,
            suffix = "đ",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            visualTransformation = ThousandsTransformation,
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(amountView).focusRequester(amountFocus),
        )
        DhSegmented(listOf(stringResource(R.string.debt_method_transfer), stringResource(R.string.debt_method_cash)), form.method.ordinal, { vm.setMethod(PayMethod.entries[it]) })
        Label(stringResource(R.string.record_paid_on))
        val first = firstPayDay(form.invoice, zone)
        Column(Modifier.bringIntoViewRequester(dateView)) {
            val dateError = RecordField.PaidOn in form.rejected
            SelectInput(DMY.format(form.paidOn), null, dateError, { pickDate = true }, R.drawable.ic_calendar_blank, enabled = !form.busy)
            if (dateError) ErrorText(first?.let { stringResource(R.string.record_paid_on_range, DMY.format(it)) } ?: stringResource(R.string.fees_field_invalid))
        }
        Label(stringResource(R.string.record_note))
        DhTextField(
            value = form.note,
            onValueChange = vm::setNote,
            label = null,
            placeholder = stringResource(R.string.record_note_hint),
            supportingText = when {
                noteTooLong -> stringResource(R.string.fees_field_too_long, PAYMENT_NOTE_MAX)
                RecordField.Note in form.rejected -> stringResource(R.string.fees_field_invalid)
                else -> null
            },
            isError = noteTooLong || RecordField.Note in form.rejected,
            enabled = !form.busy,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(noteView),
        )
        if (pickDate) DateDialog(form.paidOn, { pickDate = false }, minDate = first, maxDate = LocalDate.now(zone), onPick = vm::setPaidOn)
    }
}

@Composable
internal fun Label(text: String) = Text(text, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)

@Composable
internal fun amountText(note: AmountNote?): String? = when (note) {
    null, is AmountNote.Over -> null
    AmountNote.Full -> stringResource(R.string.record_amount_full)
    is AmountNote.Short -> stringResource(R.string.record_amount_short, formatVnd(note.missing))
    AmountNote.Exact -> stringResource(R.string.record_amount_exact)
    AmountNote.Required -> stringResource(R.string.fees_field_amount_required)
    AmountNote.TooLarge -> stringResource(R.string.record_amount_max)
    AmountNote.OtherOpen -> stringResource(R.string.record_amount_other_open)
    is AmountNote.CarriedMax -> stringResource(R.string.record_amount_carried, formatVnd(note.max))
    AmountNote.Invalid -> stringResource(R.string.fees_field_invalid)
}

@Composable
internal fun RecordBannerView(b: RecordBanner, hasClass: Boolean, modifier: Modifier = Modifier) {
    val live = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (b) {
        is RecordBanner.Over -> DhInfoBanner(
            stringResource(R.string.record_over_title),
            stringResource(if (hasClass) R.string.record_over_next else R.string.record_over_keep, formatVnd(b.excess)),
            live,
            warning = true,
        )
        is RecordBanner.Changed -> DhInfoBanner(
            stringResource(R.string.record_stale_title),
            listOfNotNull(
                b.from?.let { stringResource(R.string.record_stale_changed, formatVnd(it), formatVnd(b.to)) },
                b.excess?.let { stringResource(if (hasClass) R.string.record_stale_over_next else R.string.record_stale_over_keep, formatVnd(it)) }
                    ?: stringResource(R.string.record_stale_check),
            ).joinToString(" "),
            live,
            warning = true,
        )
        RecordBanner.ReloadFailed -> DhInfoBanner(stringResource(R.string.record_stale_title), stringResource(R.string.record_stale_failed), live, warning = true)
        RecordBanner.ClaimPending -> DhInfoBanner(stringResource(R.string.record_blocked_claim), null, live, warning = true)
    }
}

@Composable
private fun ColumnScope.UnsureBody(
    a: UnsureAttempt, form: RecordForm, debt: StudentReceivableHistoryDto, s: StudentDebtUiState, zone: ZoneId, compact: Boolean, vm: StudentDebtViewModel, onViewPayments: () -> Unit,
) {
    val sending = s.resending == a.mark.invoiceId
    SheetBody(
        compact,
        banner = {
            DhInfoBanner(
                stringResource(R.string.unsure_sheet_title),
                when {
                    !a.resendable -> stringResource(R.string.unsure_expired)
                    a.problem != null -> problemReason(a.problem)
                    else -> stringResource(R.string.unsure_sheet_body)
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                warning = true,
            )
        },
        footer = {
            if (a.resendable) {
                ResendButton(sending) { vm.resend(a.mark.invoiceId) }
                DhTextButton(stringResource(R.string.unsure_view_payments), onViewPayments, Modifier.fillMaxWidth(), enabled = !sending)
            } else {
                DhPrimaryButton(stringResource(R.string.unsure_view_payments), onViewPayments)
            }
        },
    ) {
        InvoiceLine(form, debt)
        val lines = listOfNotNull(
            stringResource(R.string.unsure_last, formatVnd(a.body.amount), methodText(a.body.method).orEmpty()),
            stringResource(R.string.unsure_sent, day(a.body.paidOn, DMY).orEmpty(), sentAt(a, zone)),
            a.body.note?.let { stringResource(R.string.debt_payment_note, it) },
        )
        Text(lines.joinToString("\n"), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun ResendButton(sending: Boolean, onClick: () -> Unit) =
    DhPrimaryButton(stringResource(R.string.unsure_resend), onClick, loading = sending, loadingText = stringResource(R.string.unsure_resending))

private val HM_DMY = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")

/** "14:32"; khác hôm nay thì "14:32 04/12/2026". */
internal fun sentAt(a: UnsureAttempt, zone: ZoneId): String {
    val at = Instant.ofEpochMilli(a.mark.createdAt)
    return if (at.atZone(zone).toLocalDate() == LocalDate.now(zone)) formatTime(at, zone) else HM_DMY.format(at.atZone(zone))
}

@Composable
internal fun methodText(wire: String): String? = when (wire) {
    PayMethod.Transfer.wire -> stringResource(R.string.debt_method_transfer)
    PayMethod.Cash.wire -> stringResource(R.string.debt_method_cash)
    else -> null
}

/** Vì sao lần gửi lại chưa xong. */
@Composable
internal fun problemReason(p: ResendProblem): String = when (p) {
    is ResendProblem.RemainingChanged ->
        p.to?.let { stringResource(R.string.unsure_reason_changed, formatVnd(p.from), formatVnd(it)) } ?: stringResource(R.string.unsure_reason_changed_unknown)
    is ResendProblem.Blocked -> stringResource(
        when (p.why) {
            RecordBlock.ClaimPending -> R.string.unsure_reason_claim
            RecordBlock.Paid -> R.string.unsure_reason_paid
            RecordBlock.Void -> R.string.unsure_reason_void
            RecordBlock.Carried -> R.string.unsure_reason_carried
        },
    )
    ResendProblem.Gone -> stringResource(R.string.fees_write_not_found)
    ResendProblem.Other -> stringResource(R.string.unsure_reason_other)
    ResendProblem.RateLimited -> stringResource(R.string.fees_error_rate)
    ResendProblem.InProgress -> stringResource(R.string.unsure_in_progress)
}
