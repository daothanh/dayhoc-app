package vn.dayhoc.app.teacher.payout

import java.util.UUID
import retrofit2.Response
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.sendOnce

sealed interface PayoutOp {
    data class Add(val id: String) : PayoutOp
    data class Edit(val account: PayoutAccountDto) : PayoutOp

    /** [current]: tài khoản chính sẽ bị thay. */
    data class MakePrimary(val account: PayoutAccountDto, val current: PayoutAccountDto?) : PayoutOp

    /** [successor] khác `null`: xóa tài khoản chính, tài khoản này lên thay, cần mã. */
    data class Delete(val account: PayoutAccountDto, val successor: PayoutAccountDto?, val last: Boolean) : PayoutOp
}

/** Một lệnh ghi: gửi lại luôn đúng [key] và nội dung cũ. */
class PayoutCommand(
    val op: PayoutOp,
    val expected: Int,
    private val call: suspend (bearer: String, key: String) -> Response<Unit>,
) {
    private val key = UUID.randomUUID().toString()

    /** Có lần gửi mất phản hồi mà server có thể đã nhận. */
    var maybeSent = false

    /** Server đã từ chối nhưng chưa tải lại được danh sách để đối chiếu. */
    var refusal: ApiError.Http? = null

    suspend fun send(bearer: String) = call(bearer, key)
}

sealed interface SendResult {
    data object Done : SendResult

    /** Chắc chắn chưa làm gì: chưa rời máy hoặc phiên chưa làm mới được. */
    data object NotSent : SendResult
    data object Unknown : SendResult

    /** Server trả lời là không làm. Kết quả thành công được lưu cùng giao dịch với khóa nên gửi lại mà bị từ chối là chưa lưu. */
    data class Refused(val error: ApiError.Http) : SendResult
}

/** Gửi lệnh có mã xác nhận: tự kèm token, chỉ làm mới phiên khi 401 không phải do sai mã. */
class PayoutSender(
    private val tokens: TokenStore,
    private val refresh: suspend (failedAccessToken: String) -> Tokens?,
) {
    suspend fun send(command: PayoutCommand): SendResult {
        var refreshed = false
        while (true) {
            val token = tokens.tokens?.accessToken ?: return unsure(command)
            val failure = sendOnce(command.expected) { command.send("Bearer $token") } ?: return SendResult.Done
            if (failure.maybeApplied) command.maybeSent = true
            val http = failure.error as? ApiError.Http ?: return unsure(command)
            when {
                http.code == ApiError.OTP_INVALID || http.code == ApiError.OTP_LOCKED -> return SendResult.Refused(http)
                http.httpStatus == 401 -> {
                    if (refreshed || refresh(token) == null) return unsure(command)
                    refreshed = true
                }
                http.httpStatus == 429 -> return if (command.maybeSent) SendResult.Unknown else SendResult.Refused(http)
                // 403 bị chặn trước khi server tra khóa: không nói gì về lần gửi trước.
                http.httpStatus == 403 && command.maybeSent -> return SendResult.Unknown
                http.retryable || http.code.isEmpty() && command.maybeSent -> return unsure(command)
                else -> return SendResult.Refused(http)
            }
        }
    }

    private fun unsure(command: PayoutCommand) = if (command.maybeSent) SendResult.Unknown else SendResult.NotSent
}
