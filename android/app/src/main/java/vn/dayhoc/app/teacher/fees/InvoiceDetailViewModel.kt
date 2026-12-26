package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.format.amountDigits
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

/** Kết quả điều chỉnh / hủy, màn báo một lần rồi gọi [InvoiceDetailViewModel.noticeShown]. */
sealed interface InvoiceNotice {
    data object Adjusted : InvoiceNotice
    data object Voided : InvoiceNotice
    /** Lỗi đã đóng sheet / hộp thoại; còn mở thì báo tại chỗ bằng [InvoiceDetailUiState.writeError]. */
    data class Failed(val error: InvoiceWriteError) : InvoiceNotice

    /** Vừa hủy hóa đơn cũ, màn này là hóa đơn thay thế. */
    data object Replaced : InvoiceNotice
    data object IssueSent : InvoiceNotice
    data object IssueSettled : InvoiceNotice
    data object IssueZeroAmount : InvoiceNotice
    data object IssueNotDraft : InvoiceNotice
    /** Chưa rõ đã chốt chưa; [settle] = hóa đơn 0 đ. */
    data class IssueUnknown(val settle: Boolean) : InvoiceNotice
    data class IssueFailed(val error: IssueError) : InvoiceNotice
    data object RefreshFailed : InvoiceNotice
}

data class InvoiceDetailUiState(
    val invoice: InvoiceDto? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val notFound: Boolean = false,
    val sessionsExpanded: Boolean = false,
    /** Sheet điều chỉnh đang mở (giảm trừ hay phụ thu); `null` = đóng. */
    val adjusting: AdjustType? = null,
    /** Chỉ chữ số; màn hiện kèm dấu chấm nghìn. */
    val amount: String = "",
    val description: String = "",
    val reason: String = "",
    /** Lỗi theo ô: hiện sau lần bấm Lưu đầu tiên hoặc khi server trả 422. */
    val problems: Map<AdjustField, FieldProblem> = emptyMap(),
    val saving: Boolean = false,
    /** Lỗi ghi khi sheet hoặc hộp thoại hủy còn mở: hiện ngay trong đó, snackbar của màn bị che. */
    val writeError: InvoiceWriteError? = null,
    /** Hộp thoại "Hủy hóa đơn" đang mở. */
    val confirmingVoid: Boolean = false,
    val voidChoice: VoidChoice? = null,
    /** Bấm hủy khi chưa chọn cách hủy. */
    val voidChoiceMissing: Boolean = false,
    val voidReason: String = "",
    val voidProblem: FieldProblem? = null,
    val voiding: Boolean = false,
    /** Hủy xong có hóa đơn thay thế: màn mở nó rồi gọi [InvoiceDetailViewModel.replacementOpened]. */
    val openReplacement: String? = null,
    /** Hóa đơn đã hủy mà hóa đơn này thay thế, để so tổng và liệt kê khoản chưa thêm lại. */
    val original: InvoiceDto? = null,
    val originalFailed: Boolean = false,
    /** Đang tải lại trước khi mở hộp chốt. */
    val checkingIssue: Boolean = false,
    val confirmingIssue: Boolean = false,
    val issuing: Boolean = false,
    /** Tổng giáo viên đã xem trước khi server báo số khác; còn tới khi chốt lại hoặc giáo viên tự điều chỉnh. */
    val changedFrom: Long? = null,
    /** Biết số đã đổi nhưng chưa tải được số mới: khóa nút chốt tới khi [InvoiceDetailViewModel.loadNewTotal] xong. */
    val newTotalFailed: Boolean = false,
    val offline: Boolean = false,
    val notice: InvoiceNotice? = null,
) {
    val originalPending: Boolean get() = invoice?.replacesInvoiceId != null && original == null && !originalFailed

    val totalChanged: Boolean get() = newTotalFailed || changedFrom != null && invoice != null && invoice.totalAmount != changedFrom

    /** Đang mở sheet điều chỉnh thì không chốt: lưu điều chỉnh hủy lượt tải của [InvoiceDetailViewModel.askIssue], nút chốt sẽ treo. */
    val canIssue: Boolean
        get() = invoice != null && showIssue(invoice) && issueMode(invoice) != IssueMode.Blocked &&
            !originalPending && !checkingIssue && !issuing && !saving && adjusting == null && !newTotalFailed && !offline

    /** Khoản tay của hóa đơn cũ chưa thêm lại; rỗng khi chưa tải được hóa đơn cũ. */
    val missing: List<InvoiceLineDto>
        get() = if (invoice != null && original != null) missingAdjustments(original, invoice) else emptyList()
}

/**
 * [T10a] Chi tiết hóa đơn của giáo viên: các dòng, thêm giảm trừ / phụ thu (bản nháp), hủy hóa đơn (đã phát hành, chưa có khoản thu).
 * Bản nháp chốt riêng được. Hóa đơn thay thế: tải thêm hóa đơn đã hủy để so. [replaced] = vừa mở ra sau khi hủy hóa đơn cũ.
 * [onChanged] báo T10 sau khi lưu điều chỉnh, hủy, chốt, hoặc tải lại thấy trạng thái hay các dòng đã đổi: tô dòng và tải lại kỳ.
 */
class InvoiceDetailViewModel(
    private val api: FeesApi,
    private val invoiceId: String,
    private val replaced: Boolean = false,
    online: StateFlow<Boolean> = MutableStateFlow(true),
    private val onChanged: (InvoiceDto) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(InvoiceDetailUiState(offline = !online.value))
    val state: StateFlow<InvoiceDetailUiState> = _state.asStateFlow()

    /** Một khóa cho mỗi nội dung gửi: thử lại sau lỗi mạng / đang xử lý dùng lại khóa, server trả lời hẳn thì khóa mới. */
    private val keys = IdempotencyKeys()
    private var job: Job? = null
    private var originalJob: Job? = null

    init {
        viewModelScope.launch { online.collect { on -> _state.update { it.copy(offline = !on) } } }
        load()
    }

    /** Lần đầu, Thử lại, tải lại sau khi ghi lỗi. */
    fun load() = load(reportFailure = false)

    /** [seen]: tổng server vừa từ chối; nút chốt khóa tới khi có số mới. */
    private fun load(reportFailure: Boolean, seen: Long? = null) {
        if (job?.isActive == true) return
        _state.update { it.copy(loading = it.invoice == null, failed = false, notFound = false, checkingIssue = seen != null) }
        job = viewModelScope.launch {
            try {
                val fresh = apiCall { api.invoice(invoiceId) }
                accept(fresh)
                if (seen != null) {
                    _state.update {
                        it.copy(
                            checkingIssue = false,
                            changedFrom = seen,
                            notice = when {
                                !isDraft(fresh) -> InvoiceNotice.IssueNotDraft
                                // Tải lại vẫn ra số cũ: không có số mới để hiện.
                                fresh.totalAmount == seen -> InvoiceNotice.IssueFailed(IssueError.Stale)
                                else -> it.notice
                            },
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        (e as? ApiError.Http)?.httpStatus == 404 -> it.copy(loading = false, checkingIssue = false, notFound = true, invoice = null)
                        seen != null -> it.copy(checkingIssue = false, changedFrom = seen, newTotalFailed = true)
                        it.invoice != null -> it.copy(loading = false, notice = if (reportFailure) InvoiceNotice.RefreshFailed else it.notice)
                        else -> it.copy(loading = false, failed = true)
                    }
                }
            }
        }
    }

    /** "Thử lại" khi chưa tải được số mới. */
    fun loadNewTotal() = load(reportFailure = false, seen = _state.value.changedFrom)

    /** Màn hiện lại (quay về từ T11d). Đang ghi hoặc sắp chốt thì thôi: bản đọc trước lúc ghi về sau sẽ đè kết quả. */
    fun reload() {
        val s = _state.value
        if (!s.saving && !s.voiding && !s.issuing && !s.confirmingIssue) load(reportFailure = true)
    }

    /** Hóa đơn vừa tải: hộp thoại hủy tự đóng khi không còn hủy được, báo T10 khi trạng thái hoặc các dòng đã đổi (vd. lệnh trước mất phản hồi). */
    private fun accept(invoice: InvoiceDto) {
        val before = _state.value.invoice
        _state.update {
            it.copy(
                invoice = invoice,
                loading = false,
                newTotalFailed = false,
                confirmingVoid = it.confirmingVoid && voidAction(invoice) == VoidAction.Enabled,
                // [replaced] nằm trong route nên còn sau khi tiến trình bị thu hồi: đã gửi rồi thì không nhắc "xem lại rồi gửi" nữa.
                notice = if (replaced && before == null && isDraft(invoice)) InvoiceNotice.Replaced else it.notice,
            )
        }
        if (before != null && (before.status != invoice.status || before.lines != invoice.lines)) onChanged(invoice)
        if (!_state.value.originalFailed) loadOriginal()
    }

    /** Tải hóa đơn đã hủy (không đổi nữa nên chỉ tải một lần); "Thử lại" khi lỗi. */
    fun loadOriginal() {
        val s = _state.value
        val id = s.invoice?.replacesInvoiceId ?: return
        if (s.original != null || originalJob?.isActive == true) return
        _state.update { it.copy(originalFailed = false) }
        originalJob = viewModelScope.launch {
            try {
                val original = apiCall { api.invoice(id) }
                _state.update { it.copy(original = original) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(originalFailed = true) }
            }
        }
    }

    fun expandSessions() = _state.update { it.copy(sessionsExpanded = true) }

    fun openAdjust(type: AdjustType) {
        val s = _state.value
        val inv = s.invoice ?: return
        if (!canAdjust(inv) || s.checkingIssue || s.confirmingIssue || s.issuing) return
        _state.update { it.copy(adjusting = type, amount = "", description = "", reason = "", problems = emptyMap(), writeError = null) }
    }

    fun dismissAdjust() {
        if (_state.value.saving) return
        _state.update { it.copy(adjusting = null) }
    }

    fun setAmount(v: String) = _state.update { it.copy(amount = amountDigits(v, ADJUST_AMOUNT_MAX), problems = it.problems - AdjustField.Amount) }

    fun setDescription(v: String) = _state.update { it.copy(description = v, problems = it.problems - AdjustField.Description) }

    /** Gõ tay hoặc chọn chip gợi ý. */
    fun setReason(v: String) = _state.update { it.copy(reason = v, problems = it.problems - AdjustField.Reason) }

    /** Chip gợi ý: điền lý do, và mô tả nếu còn trống. */
    fun pickSuggestion(text: String) = _state.update {
        it.copy(
            reason = text,
            description = it.description.ifBlank { text },
            problems = it.problems - AdjustField.Reason - (if (it.description.isBlank()) AdjustField.Description else AdjustField.Reason),
        )
    }

    fun saveAdjust() {
        val s = _state.value
        val type = s.adjusting ?: return
        if (s.saving) return
        val problems = adjustProblems(s.amount, s.description, s.reason)
        if (problems.isNotEmpty()) {
            _state.update { it.copy(problems = problems) }
            return
        }
        val body = adjustmentRequest(type, parseAmount(s.amount) ?: return, s.description, s.reason)
        // GET đang bay có thể trả hóa đơn trước lần ghi này.
        job?.cancel()
        _state.update { it.copy(saving = true, writeError = null) }
        viewModelScope.launch {
            try {
                val invoice = keys.run("adjust:$invoiceId", body) { key -> apiCall { api.adjust(invoiceId, key, body) } }
                _state.update { it.copy(invoice = invoice, saving = false, adjusting = null, changedFrom = null, newTotalFailed = false, notice = InvoiceNotice.Adjusted) }
                onChanged(invoice)
            } catch (e: ApiError) {
                val error = invoiceWriteError(e)
                _state.update {
                    when (error) {
                        // Nội dung giữ nguyên trong sheet: sửa rồi lưu lại.
                        InvoiceWriteError.Validation -> it.copy(saving = false, problems = adjustFieldErrors(e).ifEmpty { mapOf(AdjustField.Amount to FieldProblem.Invalid) })
                        // Không sửa được nữa: đóng sheet, tải lại để thấy trạng thái mới.
                        InvoiceWriteError.Immutable, InvoiceWriteError.NotFound -> it.copy(saving = false, adjusting = null, notice = InvoiceNotice.Failed(error))
                        // Chưa rõ đã lưu chưa: giữ sheet và khóa, lưu lại cùng nội dung thì server không ghi hai lần.
                        else -> it.copy(saving = false, writeError = error)
                    }
                }
                if (error == InvoiceWriteError.Immutable || error == InvoiceWriteError.NotFound || error == InvoiceWriteError.Network || error == InvoiceWriteError.Validation) load()
            }
        }
    }

    fun askVoid() {
        val inv = _state.value.invoice ?: return
        if (voidAction(inv) != VoidAction.Enabled) return
        _state.update { it.copy(confirmingVoid = true, voidChoice = null, voidChoiceMissing = false, voidReason = "", voidProblem = null, writeError = null) }
    }

    fun dismissVoid() {
        if (_state.value.voiding) return
        _state.update { it.copy(confirmingVoid = false) }
    }

    fun chooseVoid(choice: VoidChoice) {
        if (_state.value.voiding) return
        _state.update { it.copy(voidChoice = choice, voidChoiceMissing = false, writeError = if (it.voidChoice == choice) it.writeError else null) }
    }

    fun setVoidReason(v: String) = _state.update { it.copy(voidReason = v, voidProblem = null) }

    fun confirmVoid() {
        val s = _state.value
        if (s.voiding || !s.confirmingVoid) return
        val choice = s.voidChoice
        val problem = textProblem(s.voidReason, REASON_MAX)
        if (choice == null || problem != null) {
            _state.update { it.copy(voidChoiceMissing = choice == null, voidProblem = problem) }
            return
        }
        val body = voidRequest(choice, s.voidReason)
        job?.cancel()
        _state.update { it.copy(voiding = true, writeError = null) }
        viewModelScope.launch {
            try {
                val result = keys.run("void:$invoiceId", body) { key -> apiCall { api.voidInvoice(invoiceId, key, body) } }
                // Có thể có cả khi chọn "Chỉ hủy": lần gửi trước mất phản hồi đã tạo hóa đơn thay thế.
                val replacement = result.replacementInvoiceId ?: result.invoice.replacementInvoiceId
                _state.update {
                    it.copy(
                        invoice = result.invoice,
                        voiding = false,
                        confirmingVoid = false,
                        openReplacement = replacement,
                        notice = if (replacement == null) InvoiceNotice.Voided else null,
                    )
                }
                onChanged(result.invoice)
            } catch (e: ApiError) {
                val error = voidError(e)
                // 422 không phải do lý do: server cũ chưa nhận cờ tạo hóa đơn thay thế, hóa đơn chưa bị hủy, vẫn chọn "Chỉ hủy" được.
                val flagRejected = error == InvoiceWriteError.Validation && body.createReplacementDraft && "reason" !in (e as ApiError.Http).errors
                _state.update {
                    when {
                        flagRejected -> it.copy(voiding = false, writeError = InvoiceWriteError.Generic)
                        error == InvoiceWriteError.Validation -> it.copy(voiding = false, voidProblem = FieldProblem.Invalid)
                        // Chưa rõ đã hủy chưa: giữ hộp thoại và khóa, tải lại; đã hủy thì hộp thoại tự đóng.
                        keepsVoidDialog(error) -> it.copy(voiding = false, writeError = error)
                        else -> it.copy(voiding = false, confirmingVoid = false, notice = InvoiceNotice.Failed(error))
                    }
                }
                when (error) {
                    InvoiceWriteError.Network, InvoiceWriteError.NotFound, InvoiceWriteError.Stale,
                    InvoiceWriteError.NotIssued, InvoiceWriteError.CarryOver, InvoiceWriteError.AlreadyVoid,
                    -> load()
                    else -> Unit
                }
            }
        }
    }

    fun replacementOpened() = _state.update { it.copy(openReplacement = null) }

    /** Chạm nút chốt riêng: tải lại rồi mới mở hộp thoại, vì nợ chuyển kỳ và điều chỉnh có thể vừa đổi. */
    fun askIssue() {
        if (!_state.value.canIssue) return
        val seen = _state.value.invoice?.totalAmount
        job?.cancel()
        _state.update { it.copy(checkingIssue = true) }
        job = viewModelScope.launch {
            try {
                val fresh = apiCall { api.invoice(invoiceId) }
                accept(fresh)
                _state.update {
                    it.copy(
                        checkingIssue = false,
                        confirmingIssue = isDraft(fresh) && issueMode(fresh) != IssueMode.Blocked,
                        // Nút sắp biến mất: màn nói vì sao.
                        changedFrom = if (isDraft(fresh) && issueMode(fresh) == IssueMode.Blocked) seen else it.changedFrom,
                        notice = if (isDraft(fresh)) it.notice else InvoiceNotice.IssueNotDraft,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(checkingIssue = false, notice = InvoiceNotice.RefreshFailed) }
            }
        }
    }

    fun dismissIssue() = _state.update { it.copy(confirmingIssue = false) }

    /** Chốt riêng hóa đơn này, kể cả khi kỳ đã `closed`. */
    fun issue() {
        val s = _state.value
        val inv = s.invoice ?: return
        val periodId = inv.periodId ?: return
        if (!s.confirmingIssue || s.issuing) return
        val settle = issueMode(inv) == IssueMode.Settle
        val body = IssueRequest(listOf(invoiceId), expectedTotalAmount = inv.totalAmount)
        _state.update { it.copy(confirmingIssue = false, issuing = true, changedFrom = null) }
        viewModelScope.launch {
            try {
                // Khóa gắn với các khoản đang chốt: thêm phụ thu rồi chốt lại không được nhận kết quả cũ của khóa trước.
                val result = keys.run("issue:$invoiceId", body to inv.lines.map { it.kind to it.amount }) { key -> apiCall { api.issue(periodId, key, body) } }
                val outcome = issueOutcome(result)
                // Hết là bản nháp ngay trên máy, phòng khi tải lại lỗi.
                val issued = if (outcome == IssueOutcome.Sent || outcome == IssueOutcome.Settled) issuedLocally(inv, result.totalAmount) else null
                _state.update {
                    it.copy(
                        invoice = issued ?: it.invoice,
                        issuing = false,
                        notice = when (outcome) {
                            IssueOutcome.Sent -> InvoiceNotice.IssueSent
                            IssueOutcome.Settled -> InvoiceNotice.IssueSettled
                            IssueOutcome.ZeroAmount -> InvoiceNotice.IssueZeroAmount
                            IssueOutcome.NotDraft -> InvoiceNotice.IssueNotDraft
                            IssueOutcome.Failed -> InvoiceNotice.IssueFailed(IssueError.Generic)
                        },
                    )
                }
                issued?.let(onChanged)
                load()
            } catch (e: ApiError) {
                if (totalChanged(e)) {
                    _state.update { it.copy(issuing = false) }
                    // Lượt tải trước lúc bị từ chối có thể mang số cũ.
                    job?.cancel()
                    load(reportFailure = false, seen = inv.totalAmount)
                    return@launch
                }
                val error = issueError(e)
                _state.update {
                    it.copy(issuing = false, notice = if (error == IssueError.Network) InvoiceNotice.IssueUnknown(settle) else InvoiceNotice.IssueFailed(error))
                }
                if (error == IssueError.Network || error == IssueError.Stale || error == IssueError.NotFound) load()
            }
        }
    }

    private fun issuedLocally(inv: InvoiceDto, total: Long) = inv.copy(
        status = (if (total == 0L) InvoiceStatus.Paid else InvoiceStatus.Issued).wire,
        totalAmount = total,
        remainingAmount = total,
    )

    fun noticeShown() = _state.update { it.copy(notice = null) }
}
