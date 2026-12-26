package vn.dayhoc.app.core.network

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import retrofit2.Response

/** [maybeApplied]: phản hồi bị mất hoặc không rõ, server có thể đã làm xong lệnh. */
class SendFailure(val error: ApiError, val maybeApplied: Boolean)

/**
 * Gửi đúng một lần một lệnh của [Network.manualRetrofit]. `null` = server trả đúng mã [expected]; 2xx khác hay chuyển hướng
 * không phải câu trả lời của API nên coi là chưa rõ.
 */
suspend fun sendOnce(expected: Int, call: suspend () -> Response<*>): SendFailure? {
    var unsent = false
    val error = try {
        apiCall {
            val response = try {
                call()
            } catch (e: IOException) {
                unsent = neverLeftDevice(e)
                throw e
            }
            if (response.code() in 200..399 && response.code() != expected) throw SerializationException("HTTP ${response.code()}")
            if (!response.isSuccessful) throw HttpException(response)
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
    // 401 và 429 bị chặn trước khi tới lệnh.
    val answeredBeforeCommand = error is ApiError.Http && (error.httpStatus == 401 || error.httpStatus == 429)
    return SendFailure(error, error.retryable && !unsent && !answeredBeforeCommand)
}
