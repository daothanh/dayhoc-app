package vn.dayhoc.app.parent

import java.util.UUID
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

enum class ConsentError { Network, Stale, Generic }

/** [termsVersion] = bản điều khoản mới phải đọc lại; `null` = giữ bản đang hiện. */
class ConsentFailure(val error: ConsentError, val termsVersion: String? = null)

/** Gửi đồng ý ở P01a, dùng chung cho không gian phụ huynh và luồng nhận lời mời. */
class ConsentSender(private val api: ParentApi) {
    /** `Idempotency-Key` của lần đồng ý đang dở: giữ qua các lần thử lại sau lỗi mạng. */
    private var key: String? = null

    /** `null` = đã ghi nhận. */
    suspend fun send(version: String): ConsentFailure? {
        val k = key ?: UUID.randomUUID().toString().also { key = it }
        return try {
            apiCall { api.acceptConsent(k, ConsentRequest(ParentApi.ROLE, version)) }
            key = null
            null
        } catch (e: ApiError) {
            if (!e.retryable) key = null
            when {
                // Điều khoản vừa đổi bản: lấy bản mới để phụ huynh đồng ý đúng văn bản hiện hành.
                e is ApiError.Http && e.code == ApiError.CONFLICT_STALE -> ConsentFailure(ConsentError.Stale, currentTerms())
                e.isOffline() -> ConsentFailure(ConsentError.Network)
                else -> ConsentFailure(ConsentError.Generic)
            }
        }
    }

    /**
     * Bản điều khoản phải đồng ý theo lỗi 403 `CONSENT_REQUIRED` (thiếu thì hỏi `consents/status`, không hỏi được thì [ConsentNeeded.termsVersion] `null`);
     * trả `null` nếu [e] không phải lỗi này.
     */
    suspend fun needed(e: ApiError): ConsentNeeded? {
        if (e !is ApiError.Http || e.httpStatus != 403 || e.code != ParentApi.CONSENT_REQUIRED) return null
        return ConsentNeeded(e.detailString("termsVersion") ?: currentTerms())
    }

    private suspend fun currentTerms(): String? = try {
        apiCall { api.consentStatus() }.currentTermsVersion
    } catch (e: ApiError) {
        null
    }
}

class ConsentNeeded(val termsVersion: String?)
