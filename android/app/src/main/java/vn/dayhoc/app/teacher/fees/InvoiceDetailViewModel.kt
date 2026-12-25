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
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

/** Kết quả điều chỉnh / hủy, màn báo một lần rồi gọi [InvoiceDetailViewModel.noticeShown]. */
sealed interface InvoiceNotice {
    data object Adjusted : InvoiceNotice
    data object Voided : InvoiceNotice
    /** Lỗi đã đóng sheet / hộp thoại; còn mở thì báo tại chỗ bằng [InvoiceDetailUiState.writeError]. */
    data class Failed(val error: InvoiceWriteError) : InvoiceNotice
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
    val voidReason: String = "",
    val voidProblem: FieldProblem? = null,
    val voiding: Boolean = false,
    val notice: InvoiceNotice? = null,
)

/**
 * [T10a] Chi tiết hóa đơn của giáo viên: các dòng, thêm giảm trừ / phụ thu (bản nháp), hủy hóa đơn (đã phát hành, chưa có khoản thu).
 * [onChanged] báo T10 sau khi lưu điều chỉnh hoặc hủy: tô dòng và tải lại kỳ.
 */
class InvoiceDetailViewModel(
    private val api: FeesApi,
    private val invoiceId: String,
    private val onChanged: (String) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(InvoiceDetailUiState())
    val state: StateFlow<InvoiceDetailUiState> = _state.asStateFlow()

    /** Một khóa cho mỗi nội dung gửi: thử lại sau lỗi mạng / đang xử lý dùng lại khóa, server trả lời hẳn thì khóa mới. */
    private val keys = IdempotencyKeys()
    private var job: Job? = null

    init {
        load()
    }

    /** Lần đầu, Thử lại, tải lại sau khi ghi lỗi. */
    fun load() {
        if (job?.isActive == true) return
        _state.update { it.copy(loading = it.invoice == null, failed = false, notFound = false) }
        job = viewModelScope.launch {
            try {
                val invoice = apiCall { api.invoice(invoiceId) }
                _state.update { it.copy(invoice = invoice, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        (e as? ApiError.Http)?.httpStatus == 404 -> it.copy(loading = false, notFound = true, invoice = null)
                        it.invoice != null -> it.copy(loading = false)
                        else -> it.copy(loading = false, failed = true)
                    }
                }
            }
        }
    }

    fun expandSessions() = _state.update { it.copy(sessionsExpanded = true) }

    fun openAdjust(type: AdjustType) {
        val inv = _state.value.invoice ?: return
        if (!canAdjust(inv)) return
        _state.update { it.copy(adjusting = type, amount = "", description = "", reason = "", problems = emptyMap(), writeError = null) }
    }

    fun dismissAdjust() {
        if (_state.value.saving) return
        _state.update { it.copy(adjusting = null) }
    }

    fun setAmount(v: String) = _state.update { it.copy(amount = v.filter(Char::isDigit).take(10), problems = it.problems - AdjustField.Amount) }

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
                _state.update { it.copy(invoice = invoice, saving = false, adjusting = null, notice = InvoiceNotice.Adjusted) }
                onChanged(invoiceId)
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
        _state.update { it.copy(confirmingVoid = true, voidReason = "", voidProblem = null, writeError = null) }
    }

    fun dismissVoid() {
        if (_state.value.voiding) return
        _state.update { it.copy(confirmingVoid = false) }
    }

    fun setVoidReason(v: String) = _state.update { it.copy(voidReason = v, voidProblem = null) }

    fun confirmVoid() {
        val s = _state.value
        if (s.voiding || !s.confirmingVoid) return
        textProblem(s.voidReason, REASON_MAX)?.let { p ->
            _state.update { it.copy(voidProblem = p) }
            return
        }
        val body = VoidRequest(s.voidReason.trim())
        job?.cancel()
        _state.update { it.copy(voiding = true, writeError = null) }
        viewModelScope.launch {
            try {
                val result = keys.run("void:$invoiceId", body) { key -> apiCall { api.voidInvoice(invoiceId, key, body) } }
                _state.update { it.copy(invoice = result.invoice, voiding = false, confirmingVoid = false, notice = InvoiceNotice.Voided) }
                onChanged(invoiceId)
            } catch (e: ApiError) {
                val error = invoiceWriteError(e)
                _state.update {
                    when (error) {
                        InvoiceWriteError.Validation -> it.copy(voiding = false, voidProblem = FieldProblem.Invalid)
                        // Chưa rõ đã hủy chưa: giữ hộp thoại và khóa, tải lại; đã hủy thì hộp thoại tự ẩn.
                        InvoiceWriteError.Network, InvoiceWriteError.InProgress, InvoiceWriteError.RateLimited ->
                            it.copy(voiding = false, writeError = error)
                        else -> it.copy(voiding = false, confirmingVoid = false, notice = InvoiceNotice.Failed(error))
                    }
                }
                if (error == InvoiceWriteError.Stale || error == InvoiceWriteError.NotFound || error == InvoiceWriteError.Network) load()
            }
        }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }
}
