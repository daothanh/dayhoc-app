package vn.dayhoc.app.parent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.billing.payoutBankName
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.DhSkeletonText
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.files.PickedFile
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.billing.InvoiceBadgeChip
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.invoiceBadge
import vn.dayhoc.app.core.billing.lineDescription
import vn.dayhoc.app.core.billing.parseDay
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.billing.vietQrMatrix
import vn.dayhoc.app.core.network.ApiError

private val DM = DateTimeFormatter.ofPattern("dd/MM")

/**
 * Ngày hôm nay theo [zone], tự đổi qua nửa đêm khi màn còn mở (chip "Quá hạn").
 * shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant; đổi sang múi giờ lớp khi API trả.
 */
@Composable
private fun rememberToday(zone: ZoneId): LocalDate {
    val today by produceState(LocalDate.now(zone), zone) {
        while (true) {
            val next = value.plusDays(1).atStartOfDay(zone)
            delay(Duration.between(ZonedDateTime.now(zone), next).toMillis().coerceAtLeast(1_000))
            value = LocalDate.now(zone)
        }
    }
    return today
}

private fun dayMonth(date: String): String = parseDay(date)?.let(DM::format) ?: date

/**
 * [P03] Thân tab Học phí: chip lọc theo con (khi có ≥ 2 con), thẻ hóa đơn mới nhất trước, nạp thêm khi cuộn gần cuối.
 * Nơi gọi tự gọi `refresh()` và hiện banner ngoại tuyến. [bottomPadding] chừa chỗ cho Bottom Nav nổi.
 */
@Composable
fun InvoicesList(
    vm: InvoicesViewModel,
    children: List<FamilyStudentDto>,
    zone: ZoneId,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 0.dp,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val today = rememberToday(zone)
    val listState = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { listState.isNearEnd() } }
    LaunchedEffect(nearEnd, s.items.size) { if (nearEnd) vm.loadMore() }
    Column(modifier.fillMaxSize()) {
        if (children.size >= 2) ChildFilter(children, s.studentId, vm::select)
        when {
            s.failed -> Column(Modifier.verticalScroll(rememberScrollState())) {
                DhEmptyState(
                    title = stringResource(R.string.invoices_load_failed),
                    description = null,
                    actionText = stringResource(R.string.retry),
                    onAction = vm::refresh,
                )
            }
            s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                repeat(3) { DhSkeletonCard() }
            }
            s.items.isEmpty() -> Column(Modifier.verticalScroll(rememberScrollState())) {
                DhEmptyState(
                    title = stringResource(R.string.invoices_empty_title),
                    description = stringResource(R.string.invoices_empty_body),
                    actionText = null,
                    onAction = {},
                    illustration = DhIllustrationType.Wallet,
                )
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = Dimens.spacingPage, top = Dimens.spacingPage, end = Dimens.spacingPage, bottom = Dimens.spacingPage + bottomPadding),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                items(s.items, key = { it.id }) { InvoiceCard(it, today) { onOpen(it.id) } }
                if (s.loadingMore) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhSpinner() } }
                if (s.loadMoreFailed) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { DhTextButton(stringResource(R.string.retry), vm::loadMore) } }
            }
        }
    }
}

private fun LazyListState.isNearEnd(): Boolean {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull()?.index ?: return false
    return last >= info.totalItemsCount - 3
}

/** Chip "Tất cả" + mỗi con; chip đang chọn đặc (Filled). */
@Composable
private fun ChildFilter(children: List<FamilyStudentDto>, selected: String?, onSelect: (String?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(top = Dimens.spacingContent),
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
    ) {
        FilterChip(stringResource(R.string.invoices_filter_all), selected == null) { onSelect(null) }
        children.forEach { c -> FilterChip(c.fullName, selected == c.id) { onSelect(c.id) } }
    }
}

@Composable
private fun FilterChip(text: String, isSelected: Boolean, onClick: () -> Unit) {
    DhChip(
        text,
        Modifier
            .clip(RoundedCornerShape(Dimens.tagRadius))
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = isSelected },
        style = if (isSelected) DhChipStyle.Filled else DhChipStyle.Outline,
    )
}

/** Một hóa đơn: kỳ, con · giáo viên, số tiền, chip trạng thái (quá hạn đổi tông). */
@Composable
private fun InvoiceCard(inv: FamilyInvoiceSummaryDto, today: LocalDate, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = InvoiceStatus.fromWire(inv.status)
    DhCard(onClick = onClick, onClickLabel = stringResource(R.string.invoice_title, periodLabel(inv.periodMonth))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.invoice_period, periodLabel(inv.periodMonth)), style = TeachHubText.h3, color = colors.onSurface)
                Text(
                    stringResource(R.string.invoice_who, inv.studentName, inv.teacherName),
                    style = TeachHubText.caption,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DhChevron()
        }
        Text(formatVnd(inv.totalAmount), style = TeachHubText.h2, color = colors.onSurface)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            invoiceBadge(status, inv.dueDate, inv.remainingAmount, today)?.let { InvoiceBadgeChip(it, inv.dueDate, paidOn = null) }
            if (status == InvoiceStatus.PartiallyPaid) {
                Text(stringResource(R.string.invoice_remaining_short, formatVnd(inv.remainingAmount)), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            }
        }
    }
}

/**
 * [P03] Chi tiết hóa đơn (Figma C07 chưa trả, C09 chờ xác nhận, C10 đã thanh toán, C23 lỗi tạo QR; bản web chuyển sang màn native).
 * Hủy: không có QR và tài khoản nhận. Thanh dưới: "Tôi đã chuyển khoản" mở [PaymentClaimSheet] (#46b); chờ xác nhận thì nút tắt.
 * "Lưu ảnh QR" và "Tải biên nhận (PDF)" chưa làm.
 */
@Composable
fun InvoiceDetailScreen(
    vm: InvoiceDetailViewModel,
    claim: PaymentClaimViewModel,
    zone: ZoneId,
    onBack: () -> Unit,
    /** Mở bộ chọn ảnh biên lai; E2E thay bằng nguồn ảnh giả. */
    pickReceipt: @Composable (onPicked: (PickedFile?) -> Unit) -> () -> Unit = { rememberPhotoPicker(it) },
    /** Danh mục ngân hàng, chỉ tải khi hóa đơn không có tên ngân hàng. */
    loadBanks: suspend () -> List<BankDto> = { emptyList() },
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c by claim.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val pickPhoto = pickReceipt(claim::pick)
    LaunchedEffect(s.consentRequired, c.consentRequired) { if (s.consentRequired || c.consentRequired) onBack() }
    val noticeText = c.notice?.let {
        stringResource(
            when (it) {
                ClaimNotice.Sent -> R.string.claim_sent
                ClaimNotice.AlreadyClaimed -> R.string.claim_already
                ClaimNotice.NotPayable -> R.string.claim_not_payable
            },
        )
    }
    LaunchedEffect(c.notice) {
        if (noticeText == null) return@LaunchedEffect
        // Hóa đơn đổi trạng thái (chờ xác nhận, đã thu, đã hủy): tải lại; tab Học phí tự làm mới khi quay về.
        vm.load()
        // Snackbar chạy ở scope của màn: noticeShown() đổi khóa sẽ hủy effect này.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(noticeText)
        }
        claim.noticeShown()
    }
    val copiedText = s.copied?.let {
        stringResource(
            when (it) {
                CopyField.Account -> R.string.invoice_copied_account
                CopyField.Amount -> R.string.invoice_copied_amount
                CopyField.Note -> R.string.invoice_copied_note
            },
        )
    }
    LaunchedEffect(s.copied) {
        if (copiedText == null) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(copiedText)
        vm.copiedShown()
    }
    val copy: (CopyField) -> Unit = { field -> vm.copy(field)?.let { copyText(context, it) } }
    val inv = s.invoice
    val needsBanks = inv?.payout?.let { payoutBankName(it, null) == null } == true
    val banks by produceState<List<BankDto>?>(null, needsBanks) {
        if (!needsBanks) return@produceState
        value = try {
            loadBanks()
        } catch (e: ApiError) {
            null
        }
    }
    Scaffold(
        topBar = {
            DhAppBar(
                title = inv?.let { stringResource(R.string.invoice_title, periodLabel(it.periodMonth)) },
                subtitle = inv?.code,
                onBack = onBack,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (inv != null && showPaySection(inv)) {
                val pending = InvoiceStatus.fromWire(inv.status) == InvoiceStatus.PendingConfirmation
                DhBottomActionBar {
                    DhPrimaryButton(
                        stringResource(if (pending) R.string.claim_already_button else R.string.claim_open),
                        { claim.open(inv.remainingAmount) },
                        enabled = !pending,
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (s.offline) DhOfflineBanner(stringResource(R.string.parent_offline_title), stringResource(R.string.invoice_offline_body))
            when {
                inv != null -> InvoiceBody(inv, zone, banks, onRetryQr = vm::load, onCopy = copy)
                s.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                    DhSkeletonText()
                    DhSkeletonCard()
                    DhSkeletonCard()
                }
                s.notFound -> DhEmptyState(
                    title = stringResource(R.string.invoice_not_found),
                    description = stringResource(R.string.invoice_not_found_body),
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
    UnsavedChanges.Report(c.open && (c.photo != null || c.note.isNotBlank()), saving = c.sending)
    if (c.open) PaymentClaimSheet(claim, pickPhoto)
}

@Composable
private fun InvoiceBody(inv: FamilyInvoiceDto, zone: ZoneId, banks: List<BankDto>?, onRetryQr: () -> Unit, onCopy: (CopyField) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = InvoiceStatus.fromWire(inv.status)
    val today = rememberToday(zone)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        DhCard {
            Text(stringResource(R.string.invoice_who, inv.studentName, inv.teacherName), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            Text(formatVnd(inv.totalAmount), style = TeachHubText.h1, color = colors.onSurface)
            invoiceBadge(status, inv.dueDate, inv.remainingAmount, today)?.let { InvoiceBadgeChip(it, inv.dueDate, lastPaidOn(inv)) }
        }
        when (status) {
            InvoiceStatus.PendingConfirmation ->
                DhInfoBanner(stringResource(R.string.invoice_pending_title), stringResource(R.string.invoice_pending_body))
            InvoiceStatus.Paid -> if (settledWithoutPayment(inv)) {
                DhInfoBanner(stringResource(R.string.invoice_paid_zero_title), stringResource(R.string.invoice_paid_zero_body))
            } else {
                DhInfoBanner(stringResource(R.string.invoice_paid_title, inv.teacherName, formatVnd(inv.paidAmount)), stringResource(R.string.invoice_paid_body))
            }
            InvoiceStatus.Void -> {
                val at = inv.voidedAt?.let { zoned(it, zone) }?.let(::formatTimeDay)
                DhInfoBanner(
                    stringResource(R.string.invoice_void_title),
                    if (at != null) stringResource(R.string.invoice_void_body_at, at) else stringResource(R.string.invoice_void_body),
                )
            }
            else -> when {
                // Còn nợ 0 mà chưa `paid`: phần nợ đã chuyển sang hóa đơn kỳ sau, không còn gì để trả ở hóa đơn này.
                inv.remainingAmount <= 0 && inv.carriedAmount > 0 ->
                    DhInfoBanner(stringResource(R.string.invoice_carried_title), stringResource(R.string.invoice_carried_body, formatVnd(inv.carriedAmount)))
                inv.remainingAmount in 1 until inv.totalAmount ->
                    DhInfoBanner(stringResource(R.string.invoice_partial_title), stringResource(R.string.invoice_partial_body))
            }
        }
        if (showPaySection(inv)) PaySection(inv, banks, onRetryQr, onCopy)
        Section(stringResource(R.string.invoice_section_details))
        DhListGroup {
            inv.lines.forEach { line ->
                DhListRow(title = lineDescription(line.kind, line.description), subtitle = line.className, trailing = { Amount(signedVnd(line.amount)) })
            }
            DhListRow(title = stringResource(R.string.invoice_total), trailing = { Amount(formatVnd(inv.totalAmount), bold = true) })
            if (inv.paidAmount > 0) DhListRow(title = stringResource(R.string.invoice_paid), trailing = { Amount(formatVnd(inv.paidAmount)) })
            if (inv.carriedAmount > 0) DhListRow(title = stringResource(R.string.invoice_carried), trailing = { Amount(formatVnd(inv.carriedAmount)) })
            if (status != InvoiceStatus.Void) {
                DhListRow(title = stringResource(R.string.invoice_remaining), trailing = { Amount(formatVnd(inv.remainingAmount), bold = true) })
            }
            DhListRow(title = stringResource(R.string.invoice_due), trailing = { Amount(dayMonthYear(inv.dueDate)) })
        }
        if (inv.payments.isNotEmpty()) {
            Section(stringResource(R.string.invoice_section_payments))
            DhListGroup {
                inv.payments.forEach { p ->
                    val method = stringResource(if (p.method == "cash") R.string.invoice_method_cash else R.string.invoice_method_transfer)
                    DhListRow(
                        title = formatVnd(p.amount),
                        subtitle = "$method · ${dayMonthYear(p.paidOn)}",
                        trailing = { if (p.voidedAt != null) DhChip(stringResource(R.string.invoice_payment_voided)) },
                    )
                }
            }
        }
    }
}

private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

private fun dayMonthYear(date: String): String = parseDay(date)?.let(DMY::format) ?: date

/** Khối "Quét để chuyển khoản" (C07): QR, rồi số tài khoản, số tiền, nội dung kèm nút Sao chép. Lỗi tạo QR → banner C23. */
@Composable
private fun PaySection(inv: FamilyInvoiceDto, banks: List<BankDto>?, onRetryQr: () -> Unit, onCopy: (CopyField) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val qr = qrToShow(inv)
    val matrix = remember(qr) { qr?.let(::vietQrMatrix) }
    Section(stringResource(R.string.invoice_section_pay))
    if (qr == null) {
        // Chờ xác nhận, số trong mã lệch hoặc server không dựng được: không có QR, chỉ chép thông tin chuyển khoản bên dưới.
    } else if (matrix != null) {
        DhCard {
            val desc = stringResource(R.string.invoice_qr_desc, formatVnd(inv.remainingAmount), inv.transferNote)
            // Màu cố định, không lấy token: nền trắng, mô-đun đen ở cả theme tối vì app ngân hàng cần tương phản tối đa để quét.
            // Rộng ≤ 280 dp (≥ 5 dp/mô-đun với VietQR thường gặp).
            Canvas(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = 280.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(Dimens.fieldRadius))
                    .background(Color.White)
                    .testTag("invoice.qr")
                    .semantics { contentDescription = desc },
            ) {
                val cell = size.width / matrix.width
                for (y in 0 until matrix.height) {
                    for (x in 0 until matrix.width) {
                        // +0.5 px chồng mép: không lộ khe trắng giữa các ô khi kích thước lẻ.
                        if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                    }
                }
            }
            Text(stringResource(R.string.invoice_qr_hint), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
    } else {
        DhInfoBanner(
            stringResource(R.string.invoice_qr_failed_title),
            stringResource(R.string.invoice_qr_failed_body),
            actionText = stringResource(R.string.retry),
            onAction = onRetryQr,
            warning = true,
        )
    }
    DhListGroup {
        inv.payout?.let { p ->
            val bank = payoutBankName(p, banks) ?: stringResource(R.string.payout_unknown_bank, p.bankBin)
            CopyRow(stringResource(R.string.invoice_account), "$bank · ${p.accountNo} · ${p.accountName}") { onCopy(CopyField.Account) }
        }
        CopyRow(stringResource(R.string.invoice_amount), formatVnd(inv.remainingAmount)) { onCopy(CopyField.Amount) }
        CopyRow(stringResource(R.string.invoice_note), inv.transferNote) { onCopy(CopyField.Note) }
    }
}

@Composable
private fun CopyRow(label: String, value: String, onCopy: () -> Unit) {
    val desc = stringResource(R.string.invoice_copy_desc, label.lowercase(Locale.ROOT))
    DhListRow(
        title = label,
        subtitle = value,
        trailing = {
            DhSecondaryButton(stringResource(R.string.invoice_copy), onCopy, Modifier.semantics { contentDescription = desc }, small = true)
        },
    )
}

@Composable
private fun Section(text: String) {
    Text(text.uppercase(Locale.ROOT), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Amount(text: String, bold: Boolean = false) {
    Text(text, style = if (bold) TeachHubText.bodyBold else TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("DayHoc", text))
}
