package vn.dayhoc.app.core.otp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError

sealed interface OtpError {
    /** Sai mã, còn [attemptsLeft] lần. */
    data class Wrong(val attemptsLeft: Int) : OtpError

    /** Mã hết hạn hoặc không còn dùng được: xin mã mới. */
    data object Expired : OtpError

    /** Mã vừa xin vẫn không dùng được: chạm trần nhập sai theo giờ của server. */
    data object TooMany : OtpError

    /** Bị giới hạn khi gửi mã; thời gian chờ là [OtpUiState.resendIn]. */
    data object SendLimited : OtpError

    data object SendFailed : OtpError
}

data class OtpUiState(
    val email: String? = null,
    val code: String = "",
    val sending: Boolean = false,
    /** Có thể đã có mã trong hộp thư: cho nhập. */
    val codeSent: Boolean = false,
    /** Chắc chắn đã gửi mã từ màn này: mới hiện "đã gửi tới". */
    val sentHere: Boolean = false,
    val resendIn: Int = 0,
    val lockedFor: Int = 0,
    val error: OtpError? = null,
) {
    /** Lỗi thuộc về mã đang nhập: tắt nút gửi cho tới khi sửa mã. */
    val codeRejected get() = error is OtpError.Wrong || error == OtpError.Expired || error == OtpError.TooMany
    val inputEnabled get() = codeSent && !sending && lockedFor == 0 && error != OtpError.TooMany
    val canSubmit get() = inputEnabled && code.length == OtpEntry.CODE_LENGTH && !codeRejected
}

/** Số phút làm tròn lên cho "Thử lại sau {n} phút". */
fun waitMinutes(seconds: Int): Int = (seconds + 59) / 60

/**
 * Nhập mã xác nhận một thao tác khi đã đăng nhập (T16, T17): gửi mã, đếm ngược, sai mã, hết hạn, tạm khóa.
 * Không tự gửi khi đủ 6 số; nơi dùng đọc [OtpUiState.canSubmit] rồi báo kết quả bằng [rejected], [locked].
 */
class OtpEntry(
    private val scope: CoroutineScope,
    /** Email của tài khoản; ném [ApiError] khi không tải được. */
    private val loadEmail: suspend () -> String,
    private val send: suspend (email: String) -> Unit,
    /** Mốc thời gian đơn điệu, mili giây. */
    private val now: () -> Long,
) {
    private val _state = MutableStateFlow(OtpUiState())
    val state: StateFlow<OtpUiState> = _state.asStateFlow()

    private var sendJob: Job? = null
    private var resendJob: Job? = null
    private var lockJob: Job? = null

    private var sentAt: Long? = null

    /** Còn bị giới hạn gửi tới mốc này; giữ qua [close] để mở lại không gửi thừa. */
    private var limitedUntil = Long.MIN_VALUE

    /** [sentAt] của mã đã báo [OtpError.Expired]; `null` khi lần gần nhất không phải vậy. */
    private var expiredCodeSentAt: Long? = null

    /** Bắt đầu lại từ đầu và gửi mã. Mã gửi chưa tới 60 giây thì server báo chờ, mã đó vẫn dùng được. */
    fun open() {
        close()
        sendCode()
    }

    fun close() {
        listOf(sendJob, resendJob, lockJob).forEach { it?.cancel() }
        _state.update { OtpUiState(email = it.email) }
    }

    fun onCodeChange(input: String) {
        val code = input.filter { it in '0'..'9' }.take(CODE_LENGTH)
        _state.update {
            if (!it.inputEnabled || code == it.code) it else it.copy(code = code, error = it.error.takeUnless { _ -> it.codeRejected })
        }
    }

    fun sendCode() {
        val s = _state.value
        if (s.sending || s.resendIn > 0 || s.lockedFor > 0) return
        val t = now()
        if (limitedUntil > t) {
            _state.update { it.copy(error = OtpError.SendLimited) }
            return startResend(((limitedUntil - t + 999) / 1_000).toInt())
        }
        _state.update { it.copy(sending = true, error = null) }
        sendJob = scope.launch {
            try {
                val email = _state.value.email ?: loadEmail().also { e -> _state.update { it.copy(email = e) } }
                send(email)
                sentAt = now()
                _state.update { it.copy(sending = false, codeSent = true, sentHere = true, code = "") }
                startResend(RESEND_AFTER_SEC)
            } catch (e: ApiError) {
                val wait = (e as? ApiError.Http)?.takeIf { it.httpStatus == 429 }?.let { it.retryAfterSec ?: RESEND_AFTER_SEC }
                _state.update {
                    when {
                        wait == null -> it.copy(sending = false, error = OtpError.SendFailed)
                        // Chờ ngắn = thường là vừa gửi một mã xong (vd mở lại màn): cho nhập, nhưng chỉ ghi "đã gửi" khi màn này từng gửi được.
                        wait <= RESEND_AFTER_SEC -> it.copy(sending = false, codeSent = true, sentHere = sentAt != null)
                        else -> it.copy(sending = false, error = OtpError.SendLimited)
                    }
                }
                if (wait != null) {
                    if (wait > RESEND_AFTER_SEC) limitedUntil = now() + wait * 1_000L
                    startResend(wait)
                }
            }
        }
    }

    /** Mã vừa dùng xong: lần [open] sau không ghi là mã cũ còn trong hộp thư. */
    fun consumed() {
        sentAt = null
        expiredCodeSentAt = null
    }

    /** Server từ chối mã. [attemptsLeft] `null` = mã không còn dùng được. */
    fun rejected(attemptsLeft: Int?) {
        val sent = sentAt
        val previous = expiredCodeSentAt
        val error = when {
            attemptsLeft != null -> OtpError.Wrong(attemptsLeft)
            // Đã xin mã mới sau lần trước, mã đó còn trong hạn 5 phút mà vẫn bị từ chối.
            previous != null && sent != null && sent != previous && now() - sent < CODE_TTL_MS -> OtpError.TooMany
            else -> OtpError.Expired
        }
        expiredCodeSentAt = if (error == OtpError.Expired) sent else null
        // Tới được bước gửi lệnh thì đã từng có mã (kể cả khi màn mở lại): cho sửa mã.
        _state.update { it.copy(error = error, codeSent = true) }
    }

    /** Nhập sai quá số lần: khóa ô nhập; hết giờ thì mã cũ cũng đã hết hạn nên xóa mã đang nhập. */
    fun locked(seconds: Int?) {
        lockJob?.cancel()
        _state.update { it.copy(error = null) }
        lockJob = countdown(seconds ?: LOCK_DEFAULT_SEC) { st, sec -> st.copy(lockedFor = sec, code = if (sec == 0) "" else st.code) }
    }

    private fun startResend(seconds: Int) {
        resendJob?.cancel()
        resendJob = countdown(seconds) { st, sec ->
            st.copy(resendIn = sec, error = st.error.takeUnless { it == OtpError.SendLimited && sec == 0 })
        }
    }

    private fun countdown(seconds: Int, set: (OtpUiState, Int) -> OtpUiState): Job {
        _state.update { set(it, seconds) }
        return scope.launch {
            // Theo đồng hồ, không cộng dồn từng giây: màn tắt làm chậm `delay` thì mở lại vẫn đúng giờ còn lại.
            val end = now() + seconds * 1_000L
            var left = seconds
            while (left > 0) {
                delay(1_000)
                left = ((end - now() + 999) / 1_000).toInt().coerceAtLeast(0)
                _state.update { set(it, left) }
            }
        }
    }

    companion object {
        const val CODE_LENGTH = 6

        /** Server cho gửi lại sau 60 giây. */
        const val RESEND_AFTER_SEC = 60
        const val LOCK_DEFAULT_SEC = 15 * 60
        const val CODE_TTL_MS = 5 * 60 * 1_000L
    }
}
