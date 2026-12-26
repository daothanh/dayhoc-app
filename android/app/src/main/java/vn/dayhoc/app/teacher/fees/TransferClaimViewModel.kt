package vn.dayhoc.app.teacher.fees

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.files.ImageLoader
import vn.dayhoc.app.core.format.amountDigits
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.neverLeftDevice
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

data class ClaimData(
    val claim: ClaimDto,
    val invoice: InvoiceDto,
    /** Số còn nợ và trạng thái mới nhất của [invoice]. */
    val bill: ReceivableInvoiceDto,
    /** `null` = chưa tải được: khóa Xác nhận vì chưa biết còn hóa đơn khác không. */
    val debt: StudentReceivableHistoryDto?,
    /** Khoản thu của lần báo đã xác nhận; `null` = chưa tải được. */
    val payment: ReceivablePaymentDto?,
) {
    val mode: ClaimMode get() = claimMode(claim, bill)

    /** Chưa tải được công nợ thì coi như đã nghỉ: không hứa biên nhận hay báo lại được. */
    val studying: Boolean get() = debt?.enrollments?.isNotEmpty() == true
}

sealed interface ReceiptPhoto {
    data object Loading : ReceiptPhoto
    data object Failed : ReceiptPhoto
    data class Ready(val image: ImageBitmap) : ReceiptPhoto
}

enum class ClaimDecision(val outcome: String) { Confirm(CLAIM_CONFIRMED), Reject(CLAIM_REJECTED), Close(CLAIM_REJECTED) }

/** Chưa xử lý xong, lần báo chắc chắn còn gửi lại được. */
enum class ClaimError { Offline, StillPending, InProgress, RateLimited, Generic }

/** Đã xử lý xong, màn trước báo một lần. [studying] `false` thì không nói tới biên nhận hay báo lại. */
sealed interface ClaimDone {
    data class Confirmed(val amount: Long, val studying: Boolean) : ClaimDone
    data class Rejected(val studying: Boolean) : ClaimDone
    data object Closed : ClaimDone
}

data class TransferClaimUiState(
    val data: ClaimData? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val notFound: Boolean = false,
    /** Có cùng lúc với [data]; giữ số đã nhập qua các lần tải lại. */
    val form: RecordForm? = null,
    val photo: ReceiptPhoto = ReceiptPhoto.Loading,
    /** Đang gửi, kể cả lúc tự tải lại vì chưa rõ kết quả. */
    val sending: ClaimDecision? = null,
    /** Đã gửi mà chưa biết kết quả và tải lại cũng lỗi: chỉ còn "Tải lại". */
    val unsure: Boolean = false,
    /** Hộp xác nhận ghi thu. */
    val confirming: Boolean = false,
    /** Sheet Chưa nhận được. */
    val rejecting: Boolean = false,
    /** Hộp Đóng lần báo. */
    val closing: Boolean = false,
    val rejectReason: String = "",
    /** Lý do điền sẵn khi hóa đơn đã thu đủ. */
    val closePrefill: String = "",
    /** Lý do đóng đã sửa tay; `null` = chưa sửa. */
    val closeTyped: String? = null,
    /** Lỗi của ô lý do đang hiện. */
    val reasonProblem: FieldProblem? = null,
    val error: ClaimError? = null,
    val done: ClaimDone? = null,
) {
    val closeReason: String get() = closeTyped ?: if (data?.mode == ClaimMode.Settled) closePrefill else ""

    /** Khóa mọi ô và nút quyết định. */
    val locked: Boolean get() = sending != null || unsure || done != null

    /** Đang tải lại thì chờ số mới rồi mới cho ghi tiền. */
    val canConfirm: Boolean get() = !locked && !loading && data?.mode == ClaimMode.Open && data.debt != null
}

/**
 * [T11c] Xử lý một lần phụ huynh báo đã chuyển khoản. Không lưu dấu trên máy: server chỉ xử lý mỗi lần báo một lần,
 * nên mất phản hồi thì tải lại lần báo để biết kết quả thật (D14, D15).
 */
class TransferClaimViewModel(
    private val api: TransferClaimApi,
    private val images: ImageLoader,
    private val invoiceId: String,
    /** `null` = chưa biết lần nào ([pickClaim]); tải xong thì ghim, để không nhảy sang lần báo mới hơn. */
    private var claimId: String?,
    /** Theo múi giờ tenant. */
    private val clock: Clock,
    /** Lý do điền sẵn khi hóa đơn đã thu đủ. */
    closePrefill: String,
) : ViewModel() {
    private val _state = MutableStateFlow(TransferClaimUiState(closePrefill = closePrefill))
    val state: StateFlow<TransferClaimUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()
    private var job: Job? = null
    private var photoJob: Job? = null

    /** Có lần gửi chưa rõ kết quả: lệnh đó còn có thể tới server, nên không lần nào sau được báo là chưa gửi. */
    private var everUnsure = false

    /** Màn gọi mỗi lần hiện ra (mở, quay về từ T11d) và ở các nút Thử lại, Tải lại. */
    fun refresh() {
        val s = _state.value
        if (s.sending != null || s.done != null || s.confirming || s.closing) return
        job?.cancel()
        _state.update { it.copy(loading = true, failed = false, notFound = false) }
        job = viewModelScope.launch { load(if (s.unsure) ClaimError.StillPending else null) }
    }

    /** [sent] khác `null`: đã gửi mà chưa rõ kết quả, là câu báo nếu lần báo vẫn chờ. */
    private suspend fun load(sent: ClaimError?) {
        try {
            val data = fetch()
            claimId = data.claim.id
            _state.update { s ->
                val waiting = data.mode == ClaimMode.Open || data.mode.closable
                s.copy(
                    data = data,
                    form = s.form?.let { rebaseClaim(it, data.claim, data.bill) } ?: claimForm(data.claim, data.bill, LocalDate.now(clock), clock.zone),
                    loading = false,
                    sending = null,
                    unsure = false,
                    rejecting = s.rejecting && data.mode == ClaimMode.Open,
                    error = if (waiting) sent ?: s.error else null,
                )
            }
            loadPhoto()
        } catch (e: ApiError) {
            if ((e as? ApiError.Http)?.httpStatus == 404) return gone()
            _state.update { s ->
                val next = s.copy(loading = false, sending = null)
                when {
                    sent != null -> next.copy(unsure = true, rejecting = false, error = null)
                    s.data == null -> next.copy(failed = true)
                    // Số đang có đã cũ: khóa Xác nhận tới khi tải lại được.
                    else -> next.copy(data = s.data.copy(debt = null))
                }
            }
        }
    }

    private fun gone() = _state.update { it.copy(data = null, notFound = true, loading = false, sending = null, unsure = false, rejecting = false) }

    /** Lần báo tải sau hóa đơn và công nợ: trạng thái của nó luôn là phần mới nhất. */
    private suspend fun fetch(): ClaimData {
        val invoice = apiCall { api.invoice(invoiceId) }
        val debt = invoice.studentId?.let { id -> orNull { api.studentDebt(id) } }
        val claim = pickClaim(apiCall { api.claims(invoiceId) }.items, claimId) ?: throw ApiError.Http("NOT_FOUND", 404)
        val payment = claim.paymentId?.let { id -> orNull { api.payments(invoiceId) }?.items?.firstOrNull { it.id == id } }
        return ClaimData(claim, invoice, claimBill(invoice, debt), debt, payment)
    }

    private suspend fun <T> orNull(call: suspend () -> T): T? = try {
        apiCall(call)
    } catch (e: ApiError) {
        null
    }

    /** Ảnh tải riêng: lỗi ảnh không chặn xử lý (D6). */
    fun loadPhoto() {
        val fileId = _state.value.data?.claim?.receiptFileId ?: return
        if (_state.value.photo is ReceiptPhoto.Ready || photoJob?.isActive == true) return
        _state.update { it.copy(photo = ReceiptPhoto.Loading) }
        photoJob = viewModelScope.launch {
            val photo = try {
                ReceiptPhoto.Ready(images.load(fileId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ReceiptPhoto.Failed
            }
            _state.update { it.copy(photo = photo) }
        }
    }

    private fun edit(field: RecordField, change: (RecordForm) -> RecordForm) = _state.update { s ->
        if (s.form == null || s.locked || s.confirming) s else s.copy(form = change(s.form).copy(rejected = s.form.rejected - field), error = null)
    }

    /** Lần báo chưa xử lý mà giáo viên đã sửa số điền sẵn, gõ lý do, hoặc đã gửi mà chưa rõ kết quả. */
    fun hasUnsavedChanges(): Boolean {
        val s = _state.value
        val form = s.form
        if (s.done != null || s.data == null || form == null || s.data.mode != ClaimMode.Open && !s.data.mode.closable) return false
        if (s.unsure) return true
        val filled = claimForm(s.data.claim, form.invoice, LocalDate.now(clock), clock.zone)
        return form.typed != filled.typed || form.paidOn != filled.paidOn || s.rejectReason.isNotBlank() || s.closeTyped != null
    }

    fun setAmount(v: String) = edit(RecordField.Amount) { it.copy(typed = amountDigits(v, PAYMENT_AMOUNT_MAX), missing = false) }
    fun setPaidOn(d: LocalDate) = edit(RecordField.PaidOn) {
        if (canPayOn(it.invoice, d, LocalDate.now(clock), clock.zone)) it.copy(paidOn = d) else it
    }

    /** "Xác nhận đã nhận X": ô sai thì báo ở ô, đúng thì mở hộp xác nhận. */
    fun askConfirm() = _state.update { s ->
        val debt = s.data?.debt
        if (s.form == null || debt == null || !s.canConfirm) return@update s
        val checked = s.form.copy(missing = s.form.amount == 0L)
        if (recordHasProblem(checked, debt)) s.copy(form = checked) else s.copy(confirming = true, error = null)
    }

    fun dismissConfirm() = _state.update { it.copy(confirming = false) }

    fun confirm() {
        val s = _state.value
        val form = s.form ?: return
        if (!s.confirming || !s.canConfirm) return
        send(ClaimDecision.Confirm, ResolveClaimRequest("confirm", amount = form.amount, paidOn = form.paidOn.toString()))
    }

    fun askReject() = _state.update { if (it.locked || it.data?.mode != ClaimMode.Open) it else it.copy(rejecting = true, reasonProblem = null, error = null) }

    /** Giữ lý do đang gõ tới khi rời màn. */
    fun dismissReject() = _state.update { if (it.sending != null) it else it.copy(rejecting = false, reasonProblem = null, error = null) }

    fun setRejectReason(v: String) = _state.update { if (it.locked) it else it.copy(rejectReason = v, reasonProblem = null, error = null) }

    fun reject() {
        val s = _state.value
        if (!s.rejecting || s.locked) return
        val problem = textProblem(s.rejectReason, REASON_MAX)
        if (problem != null) _state.update { it.copy(reasonProblem = problem) } else send(ClaimDecision.Reject, ResolveClaimRequest("reject", reason = s.rejectReason.trim()))
    }

    fun setCloseReason(v: String) = _state.update { if (it.locked || it.closing) it else it.copy(closeTyped = v, reasonProblem = null, error = null) }

    fun askClose() = _state.update { s ->
        if (s.locked || s.data?.mode?.closable != true) return@update s
        val problem = textProblem(s.closeReason, REASON_MAX)
        s.copy(reasonProblem = problem, closing = problem == null, error = null)
    }

    fun dismissClose() = _state.update { it.copy(closing = false) }

    fun close() {
        val s = _state.value
        if (s.closing && !s.locked) send(ClaimDecision.Close, ResolveClaimRequest("reject", reason = s.closeReason.trim()))
    }

    private fun send(decision: ClaimDecision, body: ResolveClaimRequest) {
        val data = _state.value.data ?: return
        // Lượt tải đang bay có thể trả số trước lần xử lý này.
        job?.cancel()
        _state.update {
            it.copy(sending = decision, loading = false, confirming = false, closing = false, reasonProblem = null, error = null, form = it.form?.copy(stale = false, changedFrom = null))
        }
        job = viewModelScope.launch {
            var unsent = false
            try {
                val result = keys.run("resolve:${data.claim.id}", body) { key -> resolve(data.claim.id, key, body) { unsent = true } }
                // 2xx mà trạng thái không như đã gửi thì không báo thành công.
                if (result.claim.status != decision.outcome) return@launch load(ClaimError.StillPending)
                _state.update {
                    it.copy(
                        sending = null,
                        rejecting = false,
                        done = when (decision) {
                            ClaimDecision.Confirm -> ClaimDone.Confirmed(checkNotNull(body.amount), data.studying)
                            ClaimDecision.Reject -> ClaimDone.Rejected(data.studying)
                            ClaimDecision.Close -> ClaimDone.Closed
                        },
                    )
                }
            } catch (e: ApiError) {
                if (unsent) notSent(ClaimError.Offline) else rejected(e)
            }
        }
    }

    /** Lần này chắc chắn không ghi; lần trước chưa rõ thì vẫn phải tải lại mới biết. */
    private suspend fun notSent(error: ClaimError) = if (everUnsure) load(ClaimError.StillPending) else _state.update { it.copy(sending = null, error = error) }

    /** Trả lời không đọc được, kể cả 4xx không có mã của proxy: chưa rõ kết quả, để [IdempotencyKeys] giữ khóa. */
    private suspend fun resolve(id: String, key: String, body: ResolveClaimRequest, onUnsent: () -> Unit): ResolveClaimResultDto = try {
        apiCall {
            try {
                api.resolve(id, key, body)
            } catch (e: IOException) {
                if (neverLeftDevice(e)) onUnsent()
                throw e
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw if (e is ApiError && (e as? ApiError.Http)?.code != "") e else ApiError.InvalidResponse
    }

    private suspend fun rejected(e: ApiError) {
        val code = (e as? ApiError.Http)?.code
        // Đã được xử lý ở nơi khác: tải lại rồi hiện kết quả thật.
        if (code == ApiError.CONFLICT_STALE) return load(ClaimError.StillPending)
        when (val r = recordRejection(e)) {
            null -> {
                everUnsure = true
                load(if (code == ApiError.IDEMPOTENCY_IN_PROGRESS) ClaimError.InProgress else ClaimError.StillPending)
            }
            RecordRejection.Stale -> load(ClaimError.StillPending)
            // Server nói hóa đơn hết nợ, lần báo vẫn chờ: sang nhánh đóng lần báo.
            is RecordRejection.Blocked -> _state.update { s ->
                val old = s.data?.bill ?: return@update s
                val status = (e as ApiError.Http).detailString("status")
                // Trạng thái vẫn thu được mà hết nợ: phần còn lại vừa chuyển sang hóa đơn kỳ sau.
                val carried = r.why == RecordBlock.Carried || r.why == RecordBlock.ClaimPending
                val bill = old.copy(status = status ?: old.status, remainingAmount = 0, carriedAmount = old.carriedAmount + if (carried) old.remainingAmount else 0)
                s.copy(sending = null, rejecting = false, data = s.data.copy(bill = bill), form = s.form?.let { rebaseClaim(it, s.data.claim, bill) })
            }
            RecordRejection.Gone -> gone()
            is RecordRejection.Fields -> _state.update { it.copy(sending = null, form = it.form?.copy(rejected = r.fields)) }
            is RecordRejection.Failed -> when {
                "reason" in (e as ApiError.Http).errors -> _state.update { it.copy(sending = null, reasonProblem = FieldProblem.Invalid) }
                r.error == RecordError.RateLimited -> _state.update { it.copy(sending = null, error = ClaimError.RateLimited) }
                else -> notSent(ClaimError.Generic)
            }
        }
    }
}
