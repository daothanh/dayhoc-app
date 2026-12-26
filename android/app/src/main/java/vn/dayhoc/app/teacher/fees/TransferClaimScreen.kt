package vn.dayhoc.app.teacher.fees

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhFilterPill
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.ThousandsTransformation
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.classes.SelectInput
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.onboarding.DateDialog

private val PHOTO_HEIGHT = 180.dp

private val Live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/**
 * [T11c] Giáo viên xử lý một lần phụ huynh báo đã chuyển khoản: xác nhận kèm ghi thu, báo chưa nhận được, hoặc xem kết quả khi đã xử lý.
 * [onDone]: đã xử lý xong, về màn trước và báo ở đó ([ClaimDoneEffect]).
 */
@Composable
fun TransferClaimScreen(
    vm: TransferClaimViewModel,
    zone: ZoneId,
    onBack: () -> Unit,
    onDone: (ClaimDone) -> Unit,
    onOpenDebt: (studentId: String, name: String) -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    LaunchedEffect(s.done) { s.done?.let(onDone) }
    UnsavedChanges.Report(vm.hasUnsavedChanges(), saving = s.sending != null, if (s.unsure) DiscardPrompt.Sent else DiscardPrompt.Form)
    // Đang gửi thì không rời màn: phải thấy kết quả.
    BackHandler(enabled = s.sending != null) {}
    var viewing by rememberSaveable { mutableStateOf(false) }
    val data = s.data
    val form = s.form
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.transfer_title),
                subtitle = data?.let { studentText(it.invoice) },
                onBack = { if (s.sending == null) onBack() },
                backDescription = stringResource(R.string.back),
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                data != null && form != null -> ClaimBody(data, form, s, zone, vm, onOpenDebt) { viewing = true }
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.transfer_not_found),
                    description = null,
                    actionText = stringResource(R.string.back),
                    onAction = onBack,
                    illustration = DhIllustrationType.Wallet,
                )
                s.failed -> DhEmptyState(
                    title = stringResource(R.string.transfer_load_failed),
                    description = stringResource(R.string.debts_check_network),
                    actionText = stringResource(R.string.retry),
                    onAction = vm::refresh,
                    illustration = DhIllustrationType.Wallet,
                )
                else -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    repeat(2) { DhSkeletonCard() }
                }
            }
        }
    }
    if (data == null || form == null) return
    if (viewing) {
        val caption = stringResource(R.string.transfer_viewer_sent, timeDay(data.claim.createdAt, zone), formatVnd(data.claim.amount))
        ReceiptViewer(s.photo, data.invoice.studentName, caption, vm::loadPhoto) { viewing = false }
    }
    if (s.confirming && data.debt != null) ConfirmDialog(data, form, data.debt, vm)
    if (s.closing) CloseDialog(s.closeReason.trim(), vm)
    if (s.rejecting) RejectSheet(data, s, vm)
}

/** Màn trước báo kết quả một lần. */
@Composable
internal fun ClaimDoneEffect(claimDone: MutableStateFlow<ClaimDone?>, snackbar: SnackbarHostState) {
    val done by claimDone.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val text = when (val d = done) {
        null -> null
        is ClaimDone.Confirmed -> stringResource(if (d.studying) R.string.transfer_done_confirmed else R.string.transfer_done_confirmed_left, formatVnd(d.amount))
        is ClaimDone.Rejected -> stringResource(if (d.studying) R.string.transfer_done_rejected else R.string.transfer_done_rejected_left)
        ClaimDone.Closed -> stringResource(R.string.transfer_done_closed)
    }
    LaunchedEffect(done) {
        if (text == null) return@LaunchedEffect
        // Snackbar chạy ở scope của màn: xóa giá trị đổi khóa và hủy effect này.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
        claimDone.value = null
    }
}

/** "Phụ huynh đã báo chuyển khoản" kèm lối mở T11c, dùng ở T10a và T11d. */
@Composable
internal fun PendingClaimEntry(onOpen: () -> Unit) {
    DhInfoBanner(stringResource(R.string.debt_pending_title), stringResource(R.string.debt_pending_body))
    DhPrimaryButton(stringResource(R.string.transfer_open), onOpen)
}

/** "Lê Chi · Toán 9A". */
private fun studentText(inv: InvoiceDto): String {
    val classes = inv.lines.mapNotNull { it.className }.distinct().joinToString(", ")
    return listOf(inv.studentName, classes).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
private fun ClaimBody(
    data: ClaimData,
    form: RecordForm,
    s: TransferClaimUiState,
    zone: ZoneId,
    vm: TransferClaimViewModel,
    onOpenDebt: (studentId: String, name: String) -> Unit,
    onViewPhoto: () -> Unit,
) {
    val mode = data.mode
    val amountFocus = remember { FocusRequester() }
    val dateFocus = remember { FocusRequester() }
    val dateView = remember { BringIntoViewRequester() }
    val reasonFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val banner = data.debt?.let { claimBanner(form, it, data.claim.amount) }
    val bannerView: (@Composable () -> Unit)? = when {
        s.unsure -> ({ DhInfoBanner(stringResource(R.string.transfer_unsure_title), stringResource(R.string.transfer_unsure_body), Live, warning = true) })
        mode == ClaimMode.Open && data.debt == null -> ({
            DhInfoBanner(
                stringResource(R.string.transfer_debt_failed),
                stringResource(R.string.transfer_debt_failed_body),
                Live,
                actionText = stringResource(R.string.record_reload),
                onAction = vm::refresh,
                warning = true,
                actionEnabled = !s.loading && !s.locked,
            )
        })
        mode == ClaimMode.Open && banner != null -> ({ ClaimBannerView(banner, data.studying) })
        else -> null
    }
    val debtRow: @Composable () -> Unit = {
        data.invoice.studentId?.let { id ->
            DhListGroup {
                DhListRow(
                    stringResource(R.string.debt_from_invoice),
                    onClick = { if (s.sending == null) onOpenDebt(id, data.invoice.studentName) },
                    trailing = { DhChevron() },
                )
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val compact = maxHeight < COMPACT_HEIGHT * LocalDensity.current.fontScale
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                when (mode) {
                    ClaimMode.Open -> if (!s.unsure) DhInfoBanner(stringResource(R.string.transfer_check_title), stringResource(R.string.transfer_check_body), warning = true)
                    ClaimMode.Settled -> {
                        DhInfoBanner(stringResource(R.string.transfer_settled_title), stringResource(R.string.transfer_settled_body), Live)
                        DhInfoBanner(stringResource(R.string.transfer_twice_title), stringResource(R.string.transfer_twice_body), warning = true)
                    }
                    ClaimMode.Carried -> DhInfoBanner(stringResource(R.string.transfer_carried_title), stringResource(R.string.transfer_carried_body), Live, warning = true)
                    ClaimMode.InvoiceVoid -> DhInfoBanner(stringResource(R.string.transfer_void_title), stringResource(R.string.transfer_void_body), Live)
                    ClaimMode.Confirmed, ClaimMode.Rejected -> Unit
                }
                ClaimCard(data, zone, s.loading, vm::refresh)
                if (mode == ClaimMode.Rejected && !data.claim.rejectReason.isNullOrBlank()) {
                    Section(stringResource(R.string.transfer_rejected_reason))
                    DhCard { Text(data.claim.rejectReason, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface) }
                }
                if (mode != ClaimMode.Open) debtRow()
                Section(stringResource(R.string.transfer_receipt))
                PhotoCard(data, s.photo, zone, vm::loadPhoto, onViewPhoto)
                if (mode == ClaimMode.Open) {
                    AmountForm(form, data.debt, zone, s.locked, amountFocus, dateFocus, dateView, vm)
                    if (banner is ClaimBanner.SplitOther) debtRow()
                    if (!s.unsure) {
                        Section(stringResource(R.string.transfer_not_arrived), Modifier.padding(top = Dimens.spacingContent))
                        Caption(stringResource(R.string.transfer_not_arrived_body))
                        val description = stringResource(R.string.transfer_not_received_description)
                        DhSecondaryButton(
                            stringResource(R.string.transfer_not_received),
                            vm::askReject,
                            Modifier.fillMaxWidth().semantics { contentDescription = description },
                            enabled = !s.locked,
                        )
                    }
                }
                if (mode.closable) {
                    Section(stringResource(R.string.transfer_close))
                    ReasonField(s.closeReason, vm::setCloseReason, s.reasonProblem, !s.locked, reasonFocus)
                    Caption(stringResource(R.string.transfer_close_notice))
                }
                if (compact) bannerView?.invoke()
                // Cách thanh đáy ít nhất 24, tránh bấm nhầm.
                Spacer(Modifier.height(Dimens.spacingContent))
                if (mode != ClaimMode.Open && !mode.closable) Spacer(Modifier.navigationBarsPadding())
            }
            if (mode == ClaimMode.Open || mode.closable) {
                DhBottomActionBar {
                    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                        if (!compact) bannerView?.invoke()
                        if (!s.rejecting) s.error?.let { ErrorView(it) }
                        when {
                            s.unsure -> DhPrimaryButton(stringResource(R.string.record_reload), vm::refresh, loading = s.loading)
                            mode == ClaimMode.Open -> ConfirmButton(form, s, vm, focusAmount = { amountFocus.requestFocus() }) {
                                dateFocus.requestFocus()
                                // Đang focus sẵn thì requestFocus không cuộn.
                                scope.launch { dateView.bringIntoView() }
                            }
                            else -> SendButton(R.string.transfer_close, s.sending != null, enabled = !s.locked) {
                                vm.askClose()
                                if (vm.state.value.reasonProblem != null) reasonFocus.requestFocus()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmButton(form: RecordForm, s: TransferClaimUiState, vm: TransferClaimViewModel, focusAmount: () -> Unit, focusDate: () -> Unit) {
    val text = if (form.amount > 0) stringResource(R.string.transfer_confirm, formatVnd(form.amount)) else stringResource(R.string.transfer_form)
    val spoken = if (form.amount > 0) stringResource(R.string.transfer_confirm_description, formatVnd(form.amount).removeSuffix(" đ")) else text
    val sending = s.sending == ClaimDecision.Confirm
    DhPrimaryButton(
        text,
        {
            vm.askConfirm()
            // Bị chặn: đưa về ô sai đầu tiên.
            val now = vm.state.value
            val debt = now.data?.debt
            if (debt != null && now.form?.let { amountNote(it, debt)?.blocks } == true) focusAmount() else if (now.form?.rejected?.contains(RecordField.PaidOn) == true) focusDate()
        },
        if (sending) Live else Modifier.semantics { contentDescription = spoken },
        enabled = s.canConfirm,
        loading = sending,
        loadingText = stringResource(R.string.record_sending),
    )
}

/** Nút viền gửi lệnh không ghi tiền. */
@Composable
private fun SendButton(label: Int, sending: Boolean, enabled: Boolean, onClick: () -> Unit) = DhSecondaryButton(
    stringResource(if (sending) R.string.transfer_sending else label),
    onClick,
    Modifier.fillMaxWidth().then(if (sending) Live else Modifier),
    enabled = enabled,
)

@Composable
private fun ErrorView(e: ClaimError) {
    if (e == ClaimError.Offline) {
        DhInfoBanner(stringResource(R.string.transfer_offline_title), stringResource(R.string.transfer_offline_body), Live, warning = true)
        return
    }
    ErrorText(
        stringResource(
            when (e) {
                ClaimError.StillPending -> R.string.transfer_still_pending
                ClaimError.InProgress -> R.string.fees_error_in_progress
                ClaimError.RateLimited -> R.string.fees_error_rate
                else -> R.string.transfer_error_generic
            },
        ),
    )
}

@Composable
private fun ClaimBannerView(b: ClaimBanner, hasClass: Boolean) = when (b) {
    is ClaimBanner.Record -> RecordBannerView(b.banner, hasClass)
    is ClaimBanner.SplitOther -> DhInfoBanner(stringResource(R.string.transfer_split_title, formatVnd(b.amount)), stringResource(R.string.transfer_split_other), Live)
    is ClaimBanner.SplitCarried -> DhInfoBanner(stringResource(R.string.transfer_split_title, formatVnd(b.amount)), stringResource(R.string.transfer_split_carried), Live)
    is ClaimBanner.Overclaimed -> DhInfoBanner(
        stringResource(R.string.transfer_over_title, formatVnd(b.excess)),
        stringResource(if (hasClass) R.string.transfer_over_next else R.string.transfer_over_keep, formatVnd(b.claimed)),
        Live,
    )
}

/** Thẻ của lần báo. Đã xác nhận thì số to là số đã ghi, lấy từ khoản thu chứ không từ số phụ huynh khai (D16). */
@Composable
private fun ClaimCard(data: ClaimData, zone: ZoneId, loading: Boolean, onRetry: () -> Unit) {
    val claim = data.claim
    val inv = data.invoice
    val mode = data.mode
    val remaining = data.bill.remainingAmount
    val payment = data.payment
    val voided = payment?.voidedAt != null
    DhCard {
        if (mode == ClaimMode.Confirmed) {
            Caption(stringResource(R.string.transfer_recorded))
            if (payment != null) {
                BigAmount(payment.amount)
            } else {
                Caption(stringResource(R.string.transfer_payment_failed), Live)
                DhTextButton(stringResource(R.string.retry), onRetry, enabled = !loading)
            }
        } else {
            Caption(stringResource(R.string.transfer_claimed))
            BigAmount(claim.amount)
        }
        when (mode) {
            ClaimMode.Open, ClaimMode.Settled, ClaimMode.Carried -> DhChip(stringResource(R.string.fees_status_pending), style = DhChipStyle.Dashed)
            ClaimMode.InvoiceVoid -> DhChip(stringResource(R.string.transfer_chip_void), style = DhChipStyle.Dashed)
            ClaimMode.Rejected -> DhChip(stringResource(R.string.transfer_not_received), Live)
            ClaimMode.Confirmed -> if (voided) {
                DhChip(stringResource(R.string.transfer_chip_voided), Live)
                Caption(stringResource(R.string.transfer_voided_body))
            } else {
                DhChip(stringResource(R.string.transfer_chip_confirmed), Live, DhChipStyle.Success)
            }
        }
        if (mode == ClaimMode.Open) {
            Text(
                when {
                    claim.amount == remaining -> stringResource(R.string.transfer_diff_exact)
                    claim.amount < remaining -> stringResource(R.string.transfer_diff_short, formatVnd(remaining - claim.amount))
                    else -> stringResource(R.string.transfer_diff_over, formatVnd(claim.amount - remaining))
                },
                style = TeachHubText.bodyBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        when (mode) {
            ClaimMode.Open, ClaimMode.Settled, ClaimMode.Carried -> {
                if (data.bill.paidAmount > 0) InfoRow(R.string.transfer_paid, formatVnd(data.bill.paidAmount))
                InfoRow(R.string.transfer_remaining, formatVnd(remaining), bold = true)
            }
            ClaimMode.Confirmed -> {
                payment?.let { InfoRow(R.string.record_paid_on, day(it.paidOn, DMY)) }
                InfoRow(R.string.transfer_confirmed_by, claim.resolvedBy?.name)
                InfoRow(R.string.transfer_confirmed_at, claim.resolvedAt?.let { timeDay(it, zone) })
                InfoRow(R.string.transfer_claimed_amount, formatVnd(claim.amount))
            }
            ClaimMode.Rejected -> {
                InfoRow(R.string.transfer_rejected_by, claim.resolvedBy?.name)
                InfoRow(R.string.transfer_rejected_at, claim.resolvedAt?.let { timeDay(it, zone) })
            }
            ClaimMode.InvoiceVoid -> Unit
        }
        InfoRow(R.string.transfer_student, studentText(inv))
        InfoRow(R.string.transfer_invoice, listOfNotNull(stringResource(R.string.transfer_period, periodLabel(inv.periodMonth)), inv.code).joinToString(" · "))
        InfoRow(R.string.transfer_claimed_by, claim.claimedBy?.name)
        InfoRow(R.string.transfer_claimed_at, timeDay(claim.createdAt, zone))
        claim.note?.takeIf { it.isNotBlank() }?.let {
            Text(stringResource(R.string.transfer_note), style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(it, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun BigAmount(amount: Long) = Text(formatVnd(amount), style = TeachHubText.h1, color = MaterialTheme.colorScheme.onSurface)

/** Nhãn và giá trị, TalkBack đọc liền; giá trị dài xuống dòng, căn phải. Không có giá trị thì ẩn. */
@Composable
private fun InfoRow(label: Int, value: String?, bold: Boolean = false) {
    if (value.isNullOrEmpty()) return
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        Text(stringResource(label), style = TeachHubText.body, color = colors.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = if (bold) TeachHubText.bodyBold else TeachHubText.body, color = colors.onSurface, textAlign = TextAlign.End)
    }
}

@Composable
private fun PhotoCard(data: ClaimData, photo: ReceiptPhoto, zone: ZoneId, onRetry: () -> Unit, onView: () -> Unit) {
    if (photo == ReceiptPhoto.Failed) return PhotoFailedCard(R.string.transfer_photo_failed_body, onRetry)
    val description = stringResource(R.string.transfer_photo_description, data.claim.claimedBy?.name.orEmpty(), timeDay(data.claim.createdAt, zone))
    DhCard {
        Box(
            Modifier
                .fillMaxWidth()
                .height(PHOTO_HEIGHT)
                .clip(RoundedCornerShape(Dimens.fieldRadius))
                .clickable(role = Role.Button, onClick = onView)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            if (photo is ReceiptPhoto.Ready) Image(photo.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else DhSpinner()
        }
        DhTextButton(stringResource(R.string.transfer_view_photo), onView, Modifier.align(Alignment.End))
    }
}

/** Ảnh lỗi, dùng ở T11c và T11b. */
@Composable
internal fun PhotoFailedCard(body: Int, onRetry: () -> Unit) = DhCard {
    DhInfoBanner(stringResource(R.string.transfer_photo_failed), stringResource(body), Live, warning = true)
    DhSecondaryButton(stringResource(R.string.transfer_photo_retry), onRetry, Modifier.fillMaxWidth())
}

@Composable
private fun AmountForm(
    form: RecordForm,
    debt: StudentReceivableHistoryDto?,
    zone: ZoneId,
    locked: Boolean,
    amountFocus: FocusRequester,
    dateFocus: FocusRequester,
    dateView: BringIntoViewRequester,
    vm: TransferClaimViewModel,
) {
    val amountView = remember { BringIntoViewRequester() }
    var pickDate by remember { mutableStateOf(false) }
    val note = debt?.let { amountNote(form, it) }
    val dateError = RecordField.PaidOn in form.rejected
    LaunchedEffect(form.rejected) {
        when {
            RecordField.Amount in form.rejected -> amountView.bringIntoView()
            dateError -> dateView.bringIntoView()
        }
    }
    Section(stringResource(R.string.transfer_form))
    Label(stringResource(R.string.transfer_amount))
    DhTextField(
        value = form.typed,
        onValueChange = vm::setAmount,
        label = null,
        placeholder = "0",
        supportingText = amountText(note),
        isError = note?.blocks == true,
        enabled = !locked,
        suffix = "đ",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        visualTransformation = ThousandsTransformation,
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(amountView).focusRequester(amountFocus),
    )
    Label(stringResource(R.string.record_paid_on))
    val first = firstPayDay(form.invoice, zone)
    Column(Modifier.bringIntoViewRequester(dateView).focusRequester(dateFocus).focusable()) {
        SelectInput(DMY.format(form.paidOn), null, dateError, { pickDate = true }, R.drawable.ic_calendar_blank, enabled = !locked)
        if (dateError) ErrorText(first?.let { stringResource(R.string.record_paid_on_range, DMY.format(it)) } ?: stringResource(R.string.fees_field_invalid))
    }
    Caption(stringResource(R.string.transfer_method))
    if (pickDate) DateDialog(form.paidOn, { pickDate = false }, minDate = first, maxDate = LocalDate.now(zone), onPick = vm::setPaidOn)
}

/** Ô lý do bắt buộc kèm bộ đếm. */
@Composable
private fun ReasonField(value: String, onChange: (String) -> Unit, problem: FieldProblem?, enabled: Boolean, focus: FocusRequester) {
    Label(stringResource(R.string.transfer_reason))
    DhTextField(
        value = value,
        onValueChange = onChange,
        label = null,
        supportingText = problemText(problem, null, REASON_MAX) ?: stringResource(R.string.transfer_reason_count, value.trim().length, REASON_MAX),
        isError = problem != null,
        enabled = enabled,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** Bước hai trước khi ghi tiền: số tiền, học sinh, ngày, hóa đơn và phần thừa hoặc còn thiếu. */
@Composable
private fun ConfirmDialog(data: ClaimData, form: RecordForm, debt: StudentReceivableHistoryDto, vm: TransferClaimViewModel) {
    val inv = data.invoice
    val day = DMY.format(form.paidOn)
    val period = periodLabel(inv.periodMonth)
    val invoice = inv.code?.let { stringResource(R.string.transfer_dialog_invoice, it, period) } ?: stringResource(R.string.transfer_period, period)
    DhDialog(vm::dismissConfirm, buttons = {
        DhDialogButtons(stringResource(R.string.transfer_dialog_back), vm::dismissConfirm, stringResource(R.string.transfer_dialog_confirm), vm::confirm)
    }) {
        DialogTitle(stringResource(R.string.transfer_dialog_title, formatVnd(form.amount), inv.studentName))
        Text(
            when (val note = amountNote(form, debt)) {
                is AmountNote.Short -> stringResource(R.string.transfer_dialog_short, day, invoice, formatVnd(note.missing))
                is AmountNote.Over -> stringResource(if (data.studying) R.string.transfer_dialog_over_next else R.string.transfer_dialog_over_keep, day, invoice, formatVnd(note.excess))
                else -> stringResource(R.string.transfer_dialog_paid, day, invoice)
            },
            style = TeachHubText.body,
        )
        if (data.studying) Text(stringResource(R.string.transfer_dialog_receipt), style = TeachHubText.body)
    }
}

@Composable
private fun CloseDialog(reason: String, vm: TransferClaimViewModel) = DhDialog(vm::dismissClose, buttons = {
    DhDialogButtons(stringResource(R.string.transfer_dialog_back), vm::dismissClose, stringResource(R.string.transfer_close), vm::close)
}) {
    DialogTitle(stringResource(R.string.transfer_close_title))
    Text(stringResource(R.string.transfer_close_body, reason), style = TeachHubText.body)
}

/** Sheet Chưa nhận được: lý do bắt buộc, không điền sẵn; lỗi báo ngay trong sheet. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RejectSheet(data: ClaimData, s: TransferClaimUiState, vm: TransferClaimViewModel) {
    // Đọc state lúc vuốt: đang gửi thì sheet không trượt ẩn.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(vm) { { it != SheetValue.Hidden || vm.state.value.sending == null } },
    )
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = vm::dismissReject, sheetState = sheetState) {
        Column(
            Modifier.navigationBarsPadding().imePadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.transfer_reject_title),
                    Modifier.weight(1f).align(Alignment.CenterVertically).semantics { heading() },
                    style = TeachHubText.h3,
                    color = colors.onSurface,
                )
                DhIconButton(R.drawable.ic_close, stringResource(R.string.transfer_viewer_close), vm::dismissReject)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                Text(stringResource(R.string.transfer_reject_body), style = TeachHubText.body, color = colors.onSurface)
                ReasonField(s.rejectReason, vm::setRejectReason, s.reasonProblem, !s.locked, focus)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    listOf(R.string.transfer_reject_quick_missing, R.string.transfer_reject_quick_photo).map { stringResource(it) }.forEach { text ->
                        DhFilterPill(text, s.rejectReason.trim() == text) { vm.setRejectReason(text) }
                    }
                }
                Caption(stringResource(if (data.studying) R.string.transfer_reject_effect else R.string.transfer_reject_effect_left))
            }
            s.error?.let { ErrorView(it) }
            SendButton(R.string.transfer_reject_submit, s.sending != null, enabled = !s.locked) {
                vm.reject()
                if (vm.state.value.reasonProblem != null) focus.requestFocus()
            }
        }
    }
}
