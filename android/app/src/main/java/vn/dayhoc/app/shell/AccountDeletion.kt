package vn.dayhoc.app.shell

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.HTTP
import retrofit2.http.Header
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.neverLeftDevice

interface AccountApi {
    /** Chỉ 204 là xong. Phải tạo từ `Network.manualRetrofit`. */
    @HTTP(method = "DELETE", path = "me", hasBody = true)
    suspend fun delete(
        @Header("Authorization") bearer: String,
        @Header("Idempotency-Key") key: String,
        @Body body: DeleteAccountRequest,
    ): Response<Unit>
}

@Serializable
data class DeleteAccountRequest(val otp: String)

enum class DeletionBlock { Classes, Staff }

sealed interface DeletionResult {
    /** Chắc chắn đã xóa, máy đã dọn xong. */
    data object Deleted : DeletionResult

    /** Chưa rõ đã xóa chưa (A9). [signedIn] = còn phiên để gửi lại; không thì phải đăng nhập lại để kiểm tra. */
    data class Unconfirmed(val signedIn: Boolean) : DeletionResult

    // Từ đây trở xuống: chắc chắn chưa xóa.

    /** [attemptsLeft] `null` = mã hết hạn hoặc không còn dùng được. */
    data class WrongCode(val attemptsLeft: Int?) : DeletionResult
    data class Locked(val seconds: Int?) : DeletionResult
    data class Blocked(val by: DeletionBlock) : DeletionResult
    data object Rejected : DeletionResult
}

/**
 * Lệnh `DELETE /me` không hoàn tác được nên không đoán kết quả (A9). Sống theo phiên app: rời màn rồi quay lại vẫn gửi lại
 * đúng khóa cũ, và một lần gửi đang chạy luôn chạy hết kể cả khi màn đã đóng. Khóa chỉ trong bộ nhớ, gắn với người đang
 * đăng nhập, [reset] khi đăng xuất hoặc hết phiên.
 */
class AccountDeletion(
    private val api: AccountApi,
    private val tokens: TokenStore,
    /** Làm mới phiên cho token vừa bị từ chối; `null` = không được. */
    private val refresh: suspend (failedAccessToken: String) -> Tokens?,
    private val scope: CoroutineScope,
    private val userId: () -> String?,
    /** Dọn mọi dữ liệu của người này trên máy; không ném lỗi. */
    private val cleanUp: suspend (userId: String?) -> Unit,
    private val newKey: () -> String = { UUID.randomUUID().toString() },
) {
    /** [maybeSent] = có lần gửi mất phản hồi mà server có thể đã nhận. */
    private class Command(val userId: String?, val otp: String, val key: String, var maybeSent: Boolean = false)

    @Volatile
    private var command: Command? = null
    private val mutex = Mutex()

    private val _pending = MutableStateFlow(false)

    /** Có lệnh xóa đang chạy hoặc chưa rõ kết quả. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** Vừa xóa xong: gốc điều hướng về Đăng nhập, màn đó báo một lần rồi đặt lại `false`. */
    val completed = MutableStateFlow(false)

    suspend fun start(otp: String): DeletionResult = launchRun {
        if (command == null) {
            command = Command(userId(), otp, newKey())
            _pending.value = true
        }
    }

    /** "Kiểm tra lại": gửi lại đúng lệnh cũ, cùng khóa. */
    suspend fun resend(): DeletionResult = launchRun {}

    fun reset() {
        command = null
        _pending.value = false
    }

    private suspend fun launchRun(prepare: () -> Unit): DeletionResult =
        scope.async { mutex.withLock { prepare(); run() } }.await()

    private suspend fun run(): DeletionResult {
        val c = command ?: return if (completed.value) DeletionResult.Deleted else unconfirmed()
        var lostOnce = false
        var refreshed = false
        while (true) {
            // Không gửi khi thiếu token: 401 của lần gửi đó không nói gì về tài khoản.
            val token = tokens.tokens?.accessToken ?: return unconfirmed()
            val error = send(c, token)
            // Đã đăng xuất hoặc đổi người trong lúc chờ: kết quả không còn thuộc về phiên này.
            if (command !== c) return unconfirmed()
            val http = error as? ApiError.Http
            when {
                error == null || http?.code == ApiError.UNAUTHENTICATED && c.maybeSent -> {
                    cleanUp(c.userId)
                    completed.value = true
                    reset()
                    return DeletionResult.Deleted
                }
                // Lần gửi đầu đã 401: phiên không dùng được nữa, chưa có gì chứng tỏ lệnh này đã xóa.
                http?.code == ApiError.UNAUTHENTICATED -> return DeletionResult.Unconfirmed(signedIn = false)
                http?.code == ApiError.TOKEN_EXPIRED -> {
                    if (refreshed || refresh(token) == null) return unconfirmed()
                    refreshed = true
                }
                http?.code == ApiError.OTP_INVALID -> return notDeleted(DeletionResult.WrongCode(http.detailInt("attemptsLeft")))
                http?.code == ApiError.OTP_LOCKED -> return notDeleted(DeletionResult.Locked(http.retryAfterSec))
                http?.detailString("reason") == "TENANT_HAS_ACTIVE_CLASSES" -> return notDeleted(DeletionResult.Blocked(DeletionBlock.Classes))
                http?.detailString("reason") == "OWNER_HAS_STAFF" -> return notDeleted(DeletionResult.Blocked(DeletionBlock.Staff))
                // Bị chặn trước khi tới lệnh xóa (429, 401 lạ): không nói gì về lần gửi trước.
                http != null && (http.httpStatus == 429 || http.httpStatus == 401) ->
                    return if (c.maybeSent) unconfirmed() else notDeleted(DeletionResult.Rejected)
                error.retryable -> {
                    if (lostOnce) return unconfirmed()
                    lostOnce = true
                    delay(RETRY_DELAY_MS)
                }
                // Từng mất phản hồi mà nay nhận mã lạ hoặc rỗng thì không suy ra là chưa xóa.
                c.maybeSent && http?.code != ApiError.VALIDATION_FAILED -> return unconfirmed()
                else -> return notDeleted(DeletionResult.Rejected)
            }
        }
    }

    /** `null` = 204. */
    private suspend fun send(c: Command, token: String): ApiError? {
        var unsent = false
        val error = try {
            apiCall {
                try {
                    val response = api.delete("Bearer $token", c.key, DeleteAccountRequest(c.otp))
                    // 2xx khác hoặc chuyển hướng không phải câu trả lời của API: chưa rõ.
                    if (response.code() in 200..399 && response.code() != 204) throw SerializationException("HTTP ${response.code()}")
                    if (!response.isSuccessful) throw HttpException(response)
                } catch (e: IOException) {
                    unsent = neverLeftDevice(e)
                    throw e
                }
            }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            e
        } catch (e: Exception) {
            // Lỗi lạ sau khi có thể đã gửi: coi như mất phản hồi.
            ApiError.InvalidResponse
        }
        val answeredBeforeCommand = error is ApiError.Http && (error.httpStatus == 401 || error.httpStatus == 429)
        if (error.retryable && !unsent && !answeredBeforeCommand) c.maybeSent = true
        return error
    }

    private fun unconfirmed() = DeletionResult.Unconfirmed(signedIn = tokens.tokens != null)

    private fun notDeleted(result: DeletionResult): DeletionResult {
        reset()
        return result
    }

    private companion object {
        const val RETRY_DELAY_MS = 1_000L
    }
}
