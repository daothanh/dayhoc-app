package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.InvoiceBadgeChip
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.invoiceBadge
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.ThousandsTransformation
import vn.dayhoc.app.core.format.formatVnd

private val DM = DateTimeFormatter.ofPattern("dd/MM")
private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private val HM_DMY = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")

private fun day(date: String?, f: DateTimeFormatter): String? = date?.let { parseDay(it)?.let(f::format) ?: it }

private fun timeDay(iso: String, zone: ZoneId): String = runCatching { HM_DMY.format(OffsetDateTime.parse(iso).atZoneSameInstant(zone)) }.getOrDefault(iso)

/**
 * [T10a] Chi tiết hóa đơn của giáo viên (Figma 40:3143): thẻ tổng, từng buổi, khác, điều chỉnh.
 * Bản nháp: [+ Giảm trừ] [+ Phụ thu] mở sheet (Figma 40:3307; phụ thu dựng theo cùng mẫu). Đã phát hành chưa thu: menu "Hủy hóa đơn".
 */
@Composable
fun InvoiceDetailScreen(vm: InvoiceDetailViewModel, zone: ZoneId, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val noticeText = s.notice?.let { stringResource(noticeRes(it)) }
    LaunchedEffect(s.notice) {
        if (noticeText == null) return@LaunchedEffect
        // Snackbar chạy ở scope của màn: noticeShown() đổi khóa sẽ hủy effect này.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(noticeText)
        }
        vm.noticeShown()
    }
    val inv = s.invoice
    Scaffold(
        topBar = {
            DhAppBar(
                title = inv?.let { stringResource(R.string.fees_invoice_title, it.studentName) },
                subtitle = inv?.let { subtitle(it) },
                onBack = onBack,
                backDescription = stringResource(R.string.back),
                trailing = { if (inv != null) VoidMenu(voidAction(inv), vm::askVoid) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                inv != null -> InvoiceBody(inv, s.sessionsExpanded, zone, vm)
                s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    DhSkeletonText()
                    DhSkeletonCard()
                    DhSkeletonCard()
                }
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.fees_invoice_not_found),
                    description = null,
                    actionText = stringResource(R.string.back),
                    onAction = onBack,
                )
                else -> DhEmptyState(
                    title = stringResource(R.string.invoices_load_failed),
                    description = null,
                    actionText = stringResource(R.string.retry),
                    onAction = vm::load,
                )
            }
        }
    }
    // Tải lại thấy hóa đơn đã đổi (đã gửi, đủ 20 dòng, đã hủy): sheet / hộp thoại tự ẩn.
    val type = s.adjusting
    if (type != null && inv != null && canAdjust(inv)) AdjustSheet(type, s, vm)
    if (s.confirmingVoid && inv != null && voidAction(inv) == VoidAction.Enabled) VoidDialog(s, vm)
}

@Composable
private fun subtitle(inv: InvoiceDto): String {
    val period = periodLabel(inv.periodMonth)
    val cls = inv.lines.mapNotNull { it.className }.distinct().singleOrNull()
    return if (cls != null) stringResource(R.string.fees_invoice_subtitle_class, period, cls) else stringResource(R.string.fees_invoice_subtitle, period)
}

@Composable
private fun VoidMenu(action: VoidAction, onVoid: () -> Unit) {
    if (action == VoidAction.Hidden) return
    var open by remember { mutableStateOf(false) }
    Box {
        DhIconButton(R.drawable.ic_dots_three, stringResource(R.string.fees_invoice_more), { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.fees_void_action), style = TeachHubText.body)
                        if (action == VoidAction.PaymentsFirst) {
                            Text(stringResource(R.string.fees_void_payments_first), style = TeachHubText.caption)
                        }
                    }
                },
                enabled = action == VoidAction.Enabled,
                onClick = {
                    open = false
                    onVoid()
                },
            )
        }
    }
}

@Composable
private fun InvoiceBody(inv: InvoiceDto, expanded: Boolean, zone: ZoneId, vm: InvoiceDetailViewModel) {
    val colors = MaterialTheme.colorScheme
    val status = InvoiceStatus.fromWire(inv.status)
    val groups = groupLines(inv.lines)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        if (status == InvoiceStatus.Void) {
            val parts = listOfNotNull(
                inv.voidedAt?.let { stringResource(R.string.fees_void_banner_at, timeDay(it, zone)) },
                inv.voidReason?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.fees_void_banner_reason, it) },
            )
            DhInfoBanner(stringResource(R.string.fees_void_banner_title), parts.joinToString("\n"), warning = true)
        }
        DhCard {
            Text(stringResource(R.string.fees_invoice_total), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            Text(formatVnd(inv.totalAmount), style = TeachHubText.h1, color = colors.onSurface)
            if (status == InvoiceStatus.Draft) {
                DhChip(stringResource(R.string.fees_invoice_draft), style = DhChipStyle.Dashed)
            } else {
                invoiceBadge(status, inv.dueDate, inv.remainingAmount, LocalDate.now(zone))?.let { InvoiceBadgeChip(it, inv.dueDate) }
            }
            moneyRows(inv).filter { it.first != MoneyRow.Total }.forEach { (row, amount) ->
                val label = stringResource(
                    when (row) {
                        MoneyRow.Paid -> R.string.fees_invoice_paid
                        MoneyRow.Remaining -> R.string.fees_invoice_remaining
                        MoneyRow.Carried -> R.string.fees_invoice_carried
                        MoneyRow.Total -> R.string.fees_invoice_total
                    },
                )
                Row {
                    Text(label, style = TeachHubText.body, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text(formatVnd(amount), style = TeachHubText.bodyBold, color = colors.onSurface)
                }
            }
            val meta = listOfNotNull(
                day(inv.dueDate, DMY)?.let { stringResource(R.string.fees_invoice_due, it) },
                inv.code?.let { stringResource(R.string.fees_invoice_code, it) },
            )
            Text(meta.joinToString(" · "), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        if (groups.sessions.isNotEmpty()) {
            Section(stringResource(R.string.fees_section_sessions))
            DhListGroup {
                visibleSessions(groups.sessions, expanded).forEach { SessionRow(it) }
            }
            val hidden = hiddenSessions(groups.sessions, expanded)
            if (hidden > 0) DhTextButton(stringResource(R.string.fees_sessions_more, hidden), vm::expandSessions)
        }
        if (groups.other.isNotEmpty()) {
            Section(stringResource(R.string.fees_section_other))
            DhListGroup { groups.other.forEach { LineRow(it, inv) } }
        }
        if (groups.adjustments.isNotEmpty() || showAdjust(inv)) {
            Section(stringResource(R.string.fees_section_adjust))
            if (groups.adjustments.isNotEmpty()) DhListGroup { groups.adjustments.forEach { LineRow(it, inv) } }
            if (showAdjust(inv)) {
                val enabled = canAdjust(inv)
                Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    val plus = painterResource(R.drawable.ic_plus)
                    DhSecondaryButton(stringResource(R.string.fees_adjust_discount), { vm.openAdjust(AdjustType.Discount) }, Modifier.weight(1f), enabled, plus)
                    DhSecondaryButton(stringResource(R.string.fees_adjust_surcharge), { vm.openAdjust(AdjustType.Surcharge) }, Modifier.weight(1f), enabled, plus)
                }
                if (adjustLimitReached(inv)) {
                    Text(stringResource(R.string.fees_adjust_limit, MAX_ADJUSTMENTS), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SessionRow(line: InvoiceLineDto) {
    val title = listOfNotNull(day(line.sessionDate, DM), line.className).joinToString(" · ").ifEmpty { line.description }
    val reason = notCharged(line)?.let {
        stringResource(
            when (it) {
                NotCharged.Excused -> R.string.fees_line_excused
                NotCharged.Unexcused -> R.string.fees_line_unexcused
                NotCharged.Cancelled -> R.string.fees_line_cancelled
                NotCharged.Makeup -> R.string.fees_line_makeup
                NotCharged.NotMarked -> R.string.fees_line_not_marked
            },
        )
    }
    DhListRow(title = title, subtitle = reason, trailing = { Amount(line.amount) })
}

@Composable
private fun LineRow(line: InvoiceLineDto, inv: InvoiceDto) {
    val title = when (lineLabel(line, inv)) {
        LineLabel.PrevAdjustment -> stringResource(R.string.fees_line_prev)
        LineLabel.Installment -> stringResource(R.string.fees_line_installment, inv.installmentNo ?: 0, inv.installmentCount ?: 0)
        null -> line.description
    }
    DhListRow(title = title, subtitle = lineSubtitleParts(line, inv).joinToString(" · ").ifEmpty { null }, trailing = { Amount(line.amount) })
}

@Composable
private fun Amount(amount: Long) {
    Text(signedVnd(amount), style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun Section(text: String) {
    Text(text.uppercase(Locale.ROOT), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun problemText(p: FieldProblem?, field: AdjustField?, max: Int): String? = when (p) {
    null -> null
    FieldProblem.Required -> stringResource(if (field == AdjustField.Amount) R.string.fees_field_amount_required else R.string.fees_field_required)
    FieldProblem.TooLong -> if (field == AdjustField.Amount) stringResource(R.string.fees_field_amount_max) else stringResource(R.string.fees_field_too_long, max)
    FieldProblem.Invalid -> stringResource(R.string.fees_field_invalid)
}

/** Sheet "Thêm giảm trừ" / "Thêm phụ thu": số tiền dương (dấu theo loại), mô tả, lý do (chip gợi ý điền sẵn, vẫn gõ tay được). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AdjustSheet(type: AdjustType, s: InvoiceDetailUiState, vm: InvoiceDetailViewModel) {
    val colors = MaterialTheme.colorScheme
    val suggestions = if (type == AdjustType.Discount) {
        listOf(R.string.fees_suggest_siblings, R.string.fees_suggest_scholarship, R.string.fees_suggest_trial)
    } else {
        listOf(R.string.fees_suggest_material, R.string.fees_suggest_extra, R.string.fees_suggest_exam)
    }.map { stringResource(it) }
    // Đọc state lúc vuốt: đang lưu thì sheet không trượt ẩn.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(vm) { { it != SheetValue.Hidden || !vm.state.value.saving } },
    )
    ModalBottomSheet(onDismissRequest = vm::dismissAdjust, sheetState = sheetState) {
        Column(
            Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(if (type == AdjustType.Discount) R.string.fees_adjust_title_discount else R.string.fees_adjust_title_surcharge),
                    Modifier.weight(1f).align(Alignment.CenterVertically),
                    style = TeachHubText.h3,
                    color = colors.onSurface,
                )
                DhIconButton(R.drawable.ic_close, stringResource(R.string.fees_adjust_close), vm::dismissAdjust)
            }
            Field(
                label = stringResource(R.string.fees_adjust_amount),
                value = s.amount,
                onChange = vm::setAmount,
                error = problemText(s.problems[AdjustField.Amount], AdjustField.Amount, 0),
                enabled = !s.saving,
                placeholder = "0",
                number = true,
            )
            Field(
                label = stringResource(R.string.fees_adjust_description),
                value = s.description,
                onChange = vm::setDescription,
                error = problemText(s.problems[AdjustField.Description], AdjustField.Description, DESCRIPTION_MAX),
                enabled = !s.saving,
                placeholder = stringResource(R.string.fees_adjust_description_hint),
            )
            Text(stringResource(R.string.fees_adjust_reason), style = TeachHubText.bodyBold, color = colors.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                suggestions.forEach { text -> DhFilterPill(text, s.reason.trim() == text) { vm.pickSuggestion(text) } }
            }
            DhTextField(
                value = s.reason,
                onValueChange = vm::setReason,
                label = null,
                placeholder = stringResource(R.string.fees_adjust_reason_hint),
                supportingText = problemText(s.problems[AdjustField.Reason], AdjustField.Reason, REASON_MAX),
                isError = AdjustField.Reason in s.problems,
                enabled = !s.saving,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            s.writeError?.let { WriteError(it, voiding = false) }
            DhPrimaryButton(
                stringResource(R.string.fees_adjust_save),
                vm::saveAdjust,
                loading = s.saving,
                loadingText = stringResource(R.string.fees_adjust_saving),
            )
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, error: String?, enabled: Boolean, placeholder: String, number: Boolean = false) {
    Text(label, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
    DhTextField(
        value = value,
        onValueChange = onChange,
        label = null,
        placeholder = placeholder,
        supportingText = error,
        isError = error != null,
        enabled = enabled,
        suffix = if (number) "đ" else null,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        visualTransformation = if (number) ThousandsTransformation else VisualTransformation.None,
        maxLines = if (number) 1 else 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Hộp thoại "Hủy hóa đơn" (không có Figma, dựng theo DhDialog): lý do bắt buộc, không hoàn tác. */
@Composable
private fun VoidDialog(s: InvoiceDetailUiState, vm: InvoiceDetailViewModel) {
    DhDialog(vm::dismissVoid) {
        Text(stringResource(R.string.fees_void_title), style = TeachHubText.h3)
        Text(stringResource(R.string.fees_void_body), style = TeachHubText.body)
        DhTextField(
            value = s.voidReason,
            onValueChange = vm::setVoidReason,
            label = stringResource(R.string.fees_void_reason),
            supportingText = problemText(s.voidProblem, null, REASON_MAX),
            isError = s.voidProblem != null,
            enabled = !s.voiding,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        s.writeError?.let { WriteError(it, voiding = true) }
        DhDialogButtons(
            stringResource(R.string.fees_void_keep),
            vm::dismissVoid,
            stringResource(R.string.fees_void_confirm),
            vm::confirmVoid,
            confirmEnabled = !s.voiding,
        )
    }
}

/** Lỗi ghi ngay trên nút của sheet / hộp thoại; TalkBack tự đọc khi hiện. */
@Composable
private fun WriteError(e: InvoiceWriteError, voiding: Boolean) {
    Text(
        stringResource(writeErrorRes(e, voiding)),
        style = TeachHubText.caption,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun noticeRes(n: InvoiceNotice): Int = when (n) {
    InvoiceNotice.Adjusted -> R.string.fees_adjust_saved
    InvoiceNotice.Voided -> R.string.fees_void_done
    is InvoiceNotice.Failed -> writeErrorRes(n.error)
}

private fun writeErrorRes(e: InvoiceWriteError, voiding: Boolean = false): Int = when (e) {
    InvoiceWriteError.Network -> if (voiding) R.string.fees_void_network else R.string.fees_write_network
    InvoiceWriteError.Immutable -> R.string.fees_write_immutable
    InvoiceWriteError.Stale -> R.string.fees_write_stale
    InvoiceWriteError.InProgress -> R.string.fees_error_in_progress
    InvoiceWriteError.RateLimited -> R.string.fees_error_rate
    InvoiceWriteError.NotFound -> R.string.fees_write_not_found
    InvoiceWriteError.Validation, InvoiceWriteError.Generic -> R.string.fees_write_generic
}
