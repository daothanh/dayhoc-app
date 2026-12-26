package vn.dayhoc.app.parent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.files.FileUploader
import vn.dayhoc.app.core.files.FilesApi
import vn.dayhoc.app.core.files.PickedFile
import vn.dayhoc.app.core.files.StorageRejected
import vn.dayhoc.app.core.format.amountInput
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.ConnectivityMonitor
import vn.dayhoc.app.core.network.apiCall

/** Trần ảnh biên lai của backend (`receipt`: 10 MB thập phân). */
const val RECEIPT_MAX_BYTES = 10_000_000L

/** Trần `amount` của `payment-claims`. */
const val CLAIM_AMOUNT_MAX = 100_000_000_000L

/** MIME backend nhận cho biên lai. */
val RECEIPT_MIME_TYPES = setOf("image/jpeg", "image/png", "image/heic")

/** Ảnh không gửi được (Figma H02). */
sealed interface ReceiptProblem {
    data object Type : ReceiptProblem
    data class TooLarge(val sizeBytes: Long) : ReceiptProblem
}

fun receiptProblem(mimeType: String, sizeBytes: Long): ReceiptProblem? = when {
    mimeType.lowercase() !in RECEIPT_MIME_TYPES -> ReceiptProblem.Type
    sizeBytes > RECEIPT_MAX_BYTES -> ReceiptProblem.TooLarge(sizeBytes)
    sizeBytes <= 0 -> ReceiptProblem.Type
    else -> null
}

/** Lỗi gửi hiện trong sheet; ảnh và số tiền giữ nguyên để thử lại. */
enum class ClaimError { Network, RateLimited, InvalidPhoto, Upload, Validation, Generic }

/** Kết quả đóng sheet: màn báo một lần rồi tải lại hóa đơn. */
enum class ClaimNotice { Sent, AlreadyClaimed, NotPayable }

data class ClaimUiState(
    val open: Boolean = false,
    val photo: PickedFile? = null,
    val problem: ReceiptProblem? = null,
    /** Chữ số trơn; rỗng = server lấy số còn nợ. */
    val amount: String = "",
    val note: String = "",
    val sending: Boolean = false,
    val error: ClaimError? = null,
    val offline: Boolean = false,
    val notice: ClaimNotice? = null,
    /** 403 `CONSENT_REQUIRED`: màn chi tiết đóng, không gian phụ huynh mở P01a. */
    val consentRequired: Boolean = false,
) {
    val canSend: Boolean
        get() = photo != null && problem == null && !sending && !offline && (amount.isEmpty() || amount.toLong() >= 1)
}

/**
 * [P03] Sheet "Báo đã chuyển khoản" (Figma C08, H01, H02): ảnh biên lai bắt buộc, số tiền điền sẵn số còn nợ, lời nhắn tùy chọn.
 * Gửi: tải ảnh ([FileUploader]) rồi `payment-claims`. Ảnh đã tải giữ lại cho lần thử sau; `Idempotency-Key` của lần báo
 * giữ khi thử lại cùng body sau lỗi có thể đã tới server (mạng, 5xx). Chỉ gửi khi có mạng.
 */
class PaymentClaimViewModel(
    private val api: ParentApi,
    private val uploader: FileUploader,
    private val invoiceId: String,
    connectivity: ConnectivityMonitor,
    private val onError: (ApiError) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(ClaimUiState(offline = !connectivity.online.value))
    val state: StateFlow<ClaimUiState> = _state.asStateFlow()

    /** `fileId` của ảnh đang chọn đã tải xong. */
    private var uploaded: Pair<PickedFile, String>? = null
    private var key: String? = null
    private var lastBody: PaymentClaimBody? = null

    init {
        viewModelScope.launch { connectivity.online.collect { on -> _state.update { it.copy(offline = !on) } } }
    }

    /** "Tôi đã chuyển khoản": sheet sạch, số tiền điền sẵn số còn nợ. */
    fun open(remaining: Long) {
        uploaded = null
        key = null
        lastBody = null
        _state.update { ClaimUiState(open = true, amount = remaining.coerceAtLeast(0).takeIf { it > 0 }?.toString().orEmpty(), offline = it.offline) }
    }

    fun dismiss() {
        if (_state.value.sending) return
        _state.update { it.copy(open = false) }
    }

    /** Ảnh từ bộ chọn ([file] `null` = không chọn gì: giữ ảnh cũ). */
    fun pick(file: PickedFile?) {
        file ?: return
        _state.update { it.copy(photo = file, problem = receiptProblem(file.mimeType, file.size), error = null) }
    }

    fun setAmount(text: String) = _state.update { it.copy(amount = amountInput(text, it.amount, CLAIM_AMOUNT_MAX).trimStart('0'), error = null) }

    fun setNote(text: String) = _state.update { it.copy(note = text.take(NOTE_MAX), error = null) }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun send() {
        val s = _state.value
        val photo = s.photo ?: return
        if (!s.canSend) return
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            val fileId = uploaded?.takeIf { it.first === photo }?.second ?: try {
                uploader.upload(FilesApi.PURPOSE_RECEIPT, invoiceId, photo).also { uploaded = photo to it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageRejected) {
                return@launch failWith(ClaimError.Upload)
            } catch (e: ApiError) {
                return@launch failUpload(e)
            }
            val body = PaymentClaimBody(fileId, s.amount.toLongOrNull(), s.note.trim().ifEmpty { null })
            val k = key?.takeIf { body == lastBody } ?: UUID.randomUUID().toString()
            key = k
            lastBody = body
            try {
                apiCall { api.paymentClaim(invoiceId, k, body) }
                key = null
                _state.update { it.copy(sending = false, open = false, notice = ClaimNotice.Sent) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (!e.retryable) key = null
                failClaim(e)
            }
        }
    }

    private fun failWith(error: ClaimError) = _state.update { it.copy(sending = false, error = error) }

    /** Trả `true` khi đã xử lý (403 điều khoản, mạng, 429). */
    private fun failCommon(e: ApiError): Boolean {
        when {
            e.isConsentRequired() -> {
                onError(e)
                _state.update { it.copy(sending = false, open = false, consentRequired = true) }
            }
            e == ApiError.Network || e == ApiError.Timeout -> failWith(ClaimError.Network)
            (e as? ApiError.Http)?.httpStatus == 429 -> failWith(ClaimError.RateLimited)
            else -> return false
        }
        return true
    }

    /** Lỗi ở `upload-urls`/`complete`: 422 (loại, cỡ) là ảnh không hợp lệ; còn lại (kể cả 409 của `complete`) là lỗi tải ảnh. */
    private fun failUpload(e: ApiError) {
        if (failCommon(e)) return
        failWith(if ((e as? ApiError.Http)?.httpStatus == 422) ClaimError.InvalidPhoto else ClaimError.Upload)
    }

    /** Lỗi ở `payment-claims`. */
    private fun failClaim(e: ApiError) {
        if (failCommon(e)) return
        val http = e as? ApiError.Http
        val notice = when {
            http?.httpStatus == 409 && http.code == ParentApi.INVOICE_NOT_PAYABLE -> ClaimNotice.NotPayable
            http?.httpStatus == 409 && http.code == ApiError.CONFLICT_STALE -> ClaimNotice.AlreadyClaimed
            else -> null
        }
        if (notice != null) {
            _state.update { it.copy(sending = false, open = false, notice = notice) }
            return
        }
        failWith(
            when {
                // Biên lai bị từ chối (đổi sau khi tải, đã dùng): bỏ tệp đã tải, lần sau tải lại hoặc chọn ảnh khác.
                http?.httpStatus == 422 && RECEIPT_FIELD in http.errors -> ClaimError.InvalidPhoto.also { uploaded = null }
                http?.httpStatus == 422 -> ClaimError.Validation
                else -> ClaimError.Generic
            },
        )
    }

    companion object {
        const val NOTE_MAX = 300
        private const val RECEIPT_FIELD = "receiptFileId"
    }
}
