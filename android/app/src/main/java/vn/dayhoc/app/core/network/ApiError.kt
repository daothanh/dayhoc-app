package vn.dayhoc.app.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import retrofit2.HttpException

/** Lỗi gọi API có kiểu (Technical Spec Mục 5.6). Màn hình đổi sang chuỗi tiếng Việt theo [Http.code]. */
sealed class ApiError : Exception() {
    /** API trả lỗi. [code] lấy từ body (`contracts/error_codes.json`), rỗng nếu body sai định dạng. */
    data class Http(
        val code: String,
        val httpStatus: Int,
        val details: JsonObject = JsonObject(emptyMap()),
        val retryAfterSec: Int? = null,
        /** Lỗi theo trường của 422: `{ "endDate": ["…"] }`. */
        val errors: JsonObject = JsonObject(emptyMap()),
    ) : ApiError() {
        /** Không kèm [details], [errors]: có thể chứa tên, SĐT và lọt vào log qua thông điệp của lỗi bọc ngoài. */
        override fun toString() = "ApiError.Http(code=$code, httpStatus=$httpStatus)"

        fun detailInt(key: String): Int? = (details[key] as? JsonPrimitive)?.intOrNull
        fun detailString(key: String): String? = (details[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        /** Thông báo đầu tiên của server theo trường, nếu có. */
        fun firstFieldError(): String? = errors.values.firstNotNullOfOrNull { v ->
            (v as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
        }
    }

    /** Không kết nối được (mất mạng, DNS, từ chối kết nối). */
    data object Network : ApiError()

    /** Kết nối được nhưng quá thời gian chờ. */
    data object Timeout : ApiError()

    /** Body thành công nhưng sai hợp đồng (không giải mã được). */
    data object InvalidResponse : ApiError()

    /**
     * Lệnh ghi có thể đã tới server (mất mạng, hết giờ, 5xx, server đang xử lý cùng khóa, 2xx không giải mã được):
     * thử lại phải giữ nguyên `Idempotency-Key`. 401 và 429 bị chặn trước khi server tra khóa nên không nói gì về
     * lần gửi trước. Lỗi khác là server đã từ chối hẳn.
     */
    val retryable: Boolean
        get() = when (this) {
            Network, Timeout, InvalidResponse -> true
            is Http -> httpStatus >= 500 || httpStatus == 401 || httpStatus == 429 || code == IDEMPOTENCY_IN_PROGRESS
        }

    /**
     * Được dùng dữ liệu đã lưu: mất mạng, hết giờ, 5xx, hoặc access token hết hạn mà chưa làm mới được vì mạng
     * (phiên bị từ chối hẳn thì `sessionExpired` đã đưa về Đăng nhập).
     */
    val allowsCache: Boolean
        get() = this == Network || this == Timeout || this is Http && (httpStatus >= 500 || code == TOKEN_EXPIRED)

    companion object {
        /** Đã có dữ liệu lưu thì chỉ chờ mạng chừng này (D1). */
        const val CACHE_WAIT_MS = 5_000L

        // shortcut: chỉ khai mã cần cho đăng nhập; sinh đủ từ error_codes.json bằng script khi làm các feature sau.
        const val OTP_INVALID = "OTP_INVALID"
        const val OTP_LOCKED = "OTP_LOCKED"
        const val RATE_LIMITED = "RATE_LIMITED"
        const val SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE"
        const val UNAUTHENTICATED = "UNAUTHENTICATED"
        const val TOKEN_EXPIRED = "TOKEN_EXPIRED"
        const val VALIDATION_FAILED = "VALIDATION_FAILED"
        const val CONFLICT_STALE = "CONFLICT_STALE"
        const val PLAN_LIMIT_EXCEEDED = "PLAN_LIMIT_EXCEEDED"
        const val READONLY_PLAN_LIMIT = "READONLY_PLAN_LIMIT"
        const val GRADE_ITEM_HAS_GRADES = "GRADE_ITEM_HAS_GRADES"
        const val CLASS_HAS_ATTENDANCE = "CLASS_HAS_ATTENDANCE"
        const val STUDENT_POSSIBLE_DUPLICATE = "STUDENT_POSSIBLE_DUPLICATE"
        const val IDEMPOTENCY_IN_PROGRESS = "IDEMPOTENCY_IN_PROGRESS"
        const val TRIAL_ALREADY_USED = "TRIAL_ALREADY_USED"
    }
}

@Serializable
private data class ErrorBody(
    val code: String = "",
    val details: JsonObject = JsonObject(emptyMap()),
    val errors: JsonObject = JsonObject(emptyMap()),
)

private val errorJson = Json { ignoreUnknownKeys = true }

/** Chạy một lời gọi Retrofit, đổi lỗi HTTP/mạng thành [ApiError]. */
suspend fun <T> apiCall(block: suspend () -> T): T =
    try {
        block()
    } catch (e: HttpException) {
        val response = e.response()
        // Body lỗi đọc hỏng hoặc sai định dạng không được che mất mã HTTP.
        val body = try {
            response?.errorBody()?.string()?.let { errorJson.decodeFromString<ErrorBody>(it) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (parseError: Exception) {
            null
        }
        throw ApiError.Http(
            code = body?.code.orEmpty(),
            httpStatus = e.code(),
            details = body?.details ?: JsonObject(emptyMap()),
            retryAfterSec = (body?.details?.get("retryAfterSec") as? JsonPrimitive)?.intOrNull
                ?: response?.headers()?.get("Retry-After")?.toIntOrNull(),
            errors = body?.errors ?: JsonObject(emptyMap()),
        )
    } catch (e: SerializationException) {
        throw ApiError.InvalidResponse
    } catch (e: InterruptedIOException) {
        throw ApiError.Timeout
    } catch (e: IOException) {
        throw ApiError.Network
    }

/** Request chắc chắn chưa rời máy: không phân giải được tên, không kết nối được, không có đường tới máy chủ. */
fun neverLeftDevice(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(8).any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException }
