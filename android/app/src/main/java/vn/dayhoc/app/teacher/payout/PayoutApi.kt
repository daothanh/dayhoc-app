package vn.dayhoc.app.teacher.payout

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path

// DTO viết tay theo openapi.json (tag payout-accounts). Server không bao giờ trả số tài khoản đầy đủ.
interface PayoutApi {
    /** Tài khoản chính đứng đầu, rồi cũ nhất trước. */
    @GET("payout-accounts")
    suspend fun list(): PayoutAccountListDto
}

/** Lệnh ghi, tạo từ `Network.manualRetrofit`: 401 `OTP_INVALID` không được kéo theo gửi lại, vì mỗi lần gửi tốn một lượt nhập. */
interface PayoutWriteApi {
    @POST("payout-accounts")
    suspend fun create(@Header("Authorization") bearer: String, @Header("Idempotency-Key") key: String, @Body body: CreatePayoutRequest): Response<Unit>

    @PATCH("payout-accounts/{id}")
    suspend fun update(
        @Header("Authorization") bearer: String,
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
        @Body body: UpdatePayoutRequest,
    ): Response<Unit>

    @HTTP(method = "DELETE", path = "payout-accounts/{id}", hasBody = true)
    suspend fun delete(
        @Header("Authorization") bearer: String,
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
        @Body body: DeletePayoutRequest,
    ): Response<Unit>
}

@Serializable
data class PayoutAccountListDto(val items: List<PayoutAccountDto> = emptyList())

@Serializable
data class PayoutAccountDto(
    val id: String,
    val bankBin: String,
    /** `******6789`. */
    val accountNoMasked: String,
    val accountName: String,
    val isPrimary: Boolean = false,
)

/** [id] do app sinh một lần cho cả lần nhập: xin mã mới rồi gửi lại cũng không tạo tài khoản trùng. */
@Serializable
data class CreatePayoutRequest(val id: String, val bankBin: String, val accountNo: String, val accountName: String, val otpCode: String) {
    // Không để số tài khoản và mã lọt vào log.
    override fun toString() = "CreatePayoutRequest"
}

/** Trường `null` thì bỏ khỏi body; gửi trường nào xem [editBody]. */
@Serializable
data class UpdatePayoutRequest(
    val bankBin: String? = null,
    val accountNo: String? = null,
    val accountName: String? = null,
    val isPrimary: Boolean? = null,
    val otpCode: String? = null,
) {
    override fun toString() = "UpdatePayoutRequest"
}

@Serializable
data class DeletePayoutRequest(val otpCode: String? = null) {
    override fun toString() = "DeletePayoutRequest"
}
