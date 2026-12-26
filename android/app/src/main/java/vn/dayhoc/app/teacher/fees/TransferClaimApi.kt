package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.core.network.Network
import vn.dayhoc.app.teacher.classes.PaymentActorDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (paymentClaims_listTenant, paymentClaims_list, paymentClaims_resolve, payments_list).

interface TransferClaimApi {
    /** Lần báo của cả tenant, mới trước. Đã loại hóa đơn đã hủy khỏi `pending`. */
    @GET("payment-claims")
    suspend fun pendingClaims(@Query("page") page: Int, @Query("status") status: String = "pending", @Query("pageSize") pageSize: Int = CLAIMS_PAGE_SIZE): PendingClaimPageDto

    /** Mọi lần báo của hóa đơn, mới trước. */
    @GET("invoices/{id}/payment-claims")
    suspend fun claims(@Path("id") invoiceId: String): ClaimListDto

    @GET("invoices/{id}")
    suspend fun invoice(@Path("id") id: String): InvoiceDto

    @GET("receivables/{studentId}")
    suspend fun studentDebt(@Path("studentId") studentId: String): StudentReceivableHistoryDto

    /** Mọi khoản thu của hóa đơn, gồm cả đã hủy. */
    @GET("invoices/{id}/payments")
    suspend fun payments(@Path("id") invoiceId: String): PaymentListDto

    /** Server chỉ xử lý một lần báo một lần. Từ chối: 409 `CONFLICT_STALE` (đã xử lý), `INVOICE_NOT_PAYABLE` (lần báo vẫn chờ). */
    @POST("payment-claims/{id}/resolve")
    suspend fun resolve(@Path("id") claimId: String, @Header("Idempotency-Key") key: String, @Body body: ResolveClaimRequest): ResolveClaimResultDto
}

/** Riêng lệnh xử lý không để OkHttp tự gửi lại: đứt giữa chừng thì tải lại lần báo để biết kết quả. */
fun transferClaimApi(network: Network): TransferClaimApi {
    val noResend = network.noResendRetrofit.create(TransferClaimApi::class.java)
    return object : TransferClaimApi by network.retrofit.create(TransferClaimApi::class.java) {
        override suspend fun resolve(claimId: String, key: String, body: ResolveClaimRequest) = noResend.resolve(claimId, key, body)
    }
}

/** Trần của server. */
const val CLAIMS_PAGE_SIZE = 100

@Serializable
data class PendingClaimPageDto(val items: List<PendingClaimDto> = emptyList(), val total: Int = 0)

/** Một dòng ở mục báo chuyển khoản của T11. [amount] là số phụ huynh khai. */
@Serializable
data class PendingClaimDto(
    val id: String,
    val invoiceId: String,
    val amount: Long,
    val createdAt: String,
    val periodMonth: String,
    val studentName: String,
)

@Serializable
data class ClaimListDto(val items: List<ClaimDto> = emptyList())

/** [status] `pending` | `confirmed` | `rejected`, lạ coi như `pending`. [amount] là số phụ huynh khai, không phải số đã ghi. */
@Serializable
data class ClaimDto(
    val id: String,
    val status: String,
    val amount: Long,
    val note: String? = null,
    val receiptFileId: String,
    val claimedBy: PaymentActorDto? = null,
    val createdAt: String,
    val resolvedAt: String? = null,
    val resolvedBy: PaymentActorDto? = null,
    val rejectReason: String? = null,
    /** Khoản thu sinh ra khi `confirmed`. */
    val paymentId: String? = null,
)

@Serializable
data class PaymentListDto(val items: List<ReceivablePaymentDto> = emptyList())

/** Trường `null` không có trong JSON. */
@Serializable
data class ResolveClaimRequest(val decision: String, val amount: Long? = null, val paidOn: String? = null, val reason: String? = null)

/** Chỉ đọc trạng thái: đọc thừa trường thì một thay đổi nhỏ của server biến lần xử lý thành công thành "chưa rõ". */
@Serializable
data class ResolveClaimResultDto(val claim: ResolvedClaimDto)

@Serializable
data class ResolvedClaimDto(val status: String)
