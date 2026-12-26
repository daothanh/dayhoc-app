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
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

data class StudentDebtUiState(
    /** `null` = đang tải lần đầu, trừ khi [failed] hoặc [notFound]. */
    val debt: StudentReceivableHistoryDto? = null,
    val failed: Boolean = false,
    val notFound: Boolean = false,
    /** Tải lại lỗi khi đã có dữ liệu: màn báo rồi gọi [StudentDebtViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
    /** Hộp "Hủy khoản thu" (T11e) đang mở cho khoản này. */
    val voiding: ReceivablePaymentDto? = null,
    /** Hóa đơn của [voiding]; `null` = chưa tải được, hộp nói hậu quả chung. */
    val voidInvoice: ReceivableInvoiceDto? = null,
    val voidReason: String = "",
    val voidProblem: FieldProblem? = null,
    /** Hộp "Gửi lời nhắc" (T11f) đang mở cho hóa đơn này. */
    val reminding: ReceivableInvoiceDto? = null,
    /** Hộp "Chưa gửi lời nhắc". */
    val rejection: RemindRejection? = null,
    /** Đang gửi lệnh của hộp đang mở: khóa hộp. */
    val sending: Boolean = false,
    /** Lỗi hiện trong hộp đang mở. */
    val writeError: InvoiceWriteError? = null,
    val notice: DebtNotice? = null,
)

sealed interface DebtNotice {
    data class PaymentVoided(val amount: Long) : DebtNotice
    data object PaymentGone : DebtNotice
    data object ReminderSent : DebtNotice
    data object InvoiceGone : DebtNotice
}

/** [T11d] Công nợ của một học sinh: xem, hủy khoản thu ghi nhầm (T11e), gửi lời nhắc (T11f). */
class StudentDebtViewModel(private val api: ReceivablesApi, private val studentId: String) : ViewModel() {
    private val _state = MutableStateFlow(StudentDebtUiState())
    val state: StateFlow<StudentDebtUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var invoiceJob: Job? = null

    /** Thử lại cùng nội dung sau khi mất phản hồi thì dùng lại khóa: không hủy, không nhắc hai lần. */
    private val keys = IdempotencyKeys()

    /** Màn gọi mỗi lần hiện ra (mở, quay về từ T10a) và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(failed = false, notFound = false, refreshError = false) }
        job = viewModelScope.launch {
            try {
                val debt = apiCall { api.studentDebt(studentId) }
                accept(debt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        (e as? ApiError.Http)?.httpStatus == 404 -> it.copy(debt = null, notFound = true, voiding = null, reminding = null)
                        it.debt != null -> it.copy(refreshError = true)
                        else -> it.copy(failed = true)
                    }
                }
            }
        }
    }

    /** Khoản đang hỏi đã bị hủy (lần gửi mất phản hồi, hoặc máy khác): đóng hộp và báo, không để gửi lại. */
    private fun accept(debt: StudentReceivableHistoryDto) = _state.update {
        val done = !it.sending && it.voiding != null && debt.payments.any { p -> p.id == it.voiding.id && p.voidedAt != null }
        it.copy(
            debt = debt,
            voiding = if (done) null else it.voiding,
            writeError = if (done) null else it.writeError,
            voidInvoice = it.voiding?.let { p -> debt.invoices.firstOrNull { inv -> inv.id == p.invoiceId } } ?: it.voidInvoice,
            reminding = it.reminding?.let { r -> debt.invoices.firstOrNull { inv -> inv.id == r.id } ?: r },
            notice = if (done) DebtNotice.PaymentVoided(it.voiding.amount) else it.notice,
        )
    }

    fun askVoid(payment: ReceivablePaymentDto) {
        val s = _state.value
        if (s.sending || payment.voidedAt != null) return
        val invoice = s.debt?.invoices?.firstOrNull { it.id == payment.invoiceId }
        _state.update { it.copy(voiding = payment, voidInvoice = invoice, voidReason = "", voidProblem = null, writeError = null) }
        invoiceJob?.cancel()
        if (invoice != null) return
        invoiceJob = viewModelScope.launch {
            try {
                val i = apiCall { api.invoice(payment.invoiceId) }
                _state.update { it.copy(voidInvoice = ReceivableInvoiceDto(i.id, i.code, i.periodMonth, i.status, i.totalAmount, i.paidAmount, i.remainingAmount, i.dueDate)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiError) {
                // Hộp vẫn nói hậu quả chung, không chặn hủy.
            }
        }
    }

    fun dismissVoid() {
        if (_state.value.sending) return
        invoiceJob?.cancel()
        _state.update { it.copy(voiding = null) }
    }

    fun setVoidReason(v: String) = _state.update { it.copy(voidReason = v, voidProblem = null) }

    fun confirmVoid() {
        val s = _state.value
        val payment = s.voiding ?: return
        if (s.sending) return
        val problem = textProblem(s.voidReason, REASON_MAX)
        if (problem != null) {
            _state.update { it.copy(voidProblem = problem) }
            return
        }
        val body = VoidPaymentRequest(s.voidReason.trim())
        _state.update { it.copy(sending = true, writeError = null) }
        viewModelScope.launch {
            try {
                keys.run("void:${payment.id}", body) { key -> apiCall { api.voidPayment(payment.id, key, body) } }
                _state.update { it.copy(sending = false, voiding = null, notice = DebtNotice.PaymentVoided(payment.amount)) }
                refresh()
            } catch (e: ApiError) {
                val error = invoiceWriteError(e)
                _state.update {
                    when (error) {
                        InvoiceWriteError.NotFound -> it.copy(sending = false, voiding = null, notice = DebtNotice.PaymentGone)
                        InvoiceWriteError.Validation -> it.copy(sending = false, voidProblem = FieldProblem.Invalid)
                        else -> it.copy(sending = false, writeError = error)
                    }
                }
                if (error == InvoiceWriteError.Network || error == InvoiceWriteError.NotFound) refresh()
            }
        }
    }

    fun askRemind(invoice: ReceivableInvoiceDto) {
        if (_state.value.sending || !canRemind(invoice)) return
        _state.update { it.copy(reminding = invoice, writeError = null) }
    }

    fun dismissRemind() {
        if (_state.value.sending) return
        _state.update { it.copy(reminding = null) }
    }

    fun confirmRemind() {
        val s = _state.value
        val invoice = s.reminding ?: return
        if (s.sending) return
        _state.update { it.copy(sending = true, writeError = null) }
        viewModelScope.launch {
            try {
                keys.run("remind:${invoice.id}", Unit) { key -> apiCall { api.remind(invoice.id, key) } }
                _state.update { it.copy(sending = false, reminding = null, notice = DebtNotice.ReminderSent) }
                refresh()
            } catch (e: ApiError) {
                val rejection = remindRejection(e)
                val error = invoiceWriteError(e)
                _state.update {
                    when {
                        rejection != null -> it.copy(sending = false, reminding = null, rejection = rejection)
                        error == InvoiceWriteError.NotFound -> it.copy(sending = false, reminding = null, notice = DebtNotice.InvoiceGone)
                        else -> it.copy(sending = false, writeError = error)
                    }
                }
                if (rejection != null || error == InvoiceWriteError.Network || error == InvoiceWriteError.NotFound) refresh()
            }
        }
    }

    fun dismissRejection() = _state.update { it.copy(rejection = null) }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
