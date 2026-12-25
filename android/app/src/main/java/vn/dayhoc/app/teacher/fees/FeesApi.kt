package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// DTO viết tay theo teachhub-backend/contracts/openapi.json (billing_list, billing_get, billing_issue).
// Chỉ khai trường màn Học phí dùng; Json của app bỏ qua trường lạ.

interface FeesApi {
    /** Kỳ mới nhất trước. Kỳ do tác vụ nền tạo, app không tạo kỳ. */
    @GET("billing-periods")
    suspend fun periods(@Query("page") page: Int = 1, @Query("pageSize") pageSize: Int = 1): BillingPeriodPage

    /** [status]: một giá trị `InvoiceStatus`, `null` = mọi trạng thái. */
    @GET("billing-periods/{id}")
    suspend fun period(
        @Path("id") id: String,
        @Query("page") page: Int,
        @Query("status") status: String? = null,
        @Query("pageSize") pageSize: Int = PAGE_SIZE,
    ): BillingPeriodDetailDto

    @POST("billing-periods/{id}/issue")
    suspend fun issue(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: IssueRequest): IssueResultDto

    companion object {
        const val PAGE_SIZE = 20
    }
}

@Serializable
data class BillingPeriodPage(val items: List<BillingPeriodDto>, val total: Int)

/** Tiền là số nguyên VND. [status] drafting | closed; ngày dạng `YYYY-MM-DD`. */
@Serializable
data class BillingPeriodDto(
    val id: String,
    val periodMonth: String,
    val closeDate: String,
    val dueDate: String,
    val status: String,
    val draftCount: Int,
    val issuedCount: Int,
    val voidCount: Int = 0,
    val draftTotalAmount: Long,
    val issuedTotalAmount: Long,
)

/** Trường của kỳ lấy ở [FeesApi.periods]; ở đây chỉ đọc trang hóa đơn. */
@Serializable
data class BillingPeriodDetailDto(val invoices: InvoicePage)

@Serializable
data class InvoicePage(val items: List<InvoiceSummaryDto>, val total: Int, val page: Int)

/** [code] `null` khi còn bản nháp. [status] lạ coi như `issued` ([rowStatus]). */
@Serializable
data class InvoiceSummaryDto(
    val id: String,
    val code: String? = null,
    val status: String,
    val studentId: String,
    val studentName: String,
    val totalAmount: Long,
    val hasOverride: Boolean = false,
)

/** [invoiceIds] luôn có trong body (contract bắt buộc), `null` = chốt mọi bản nháp của kỳ. */
@Serializable
data class IssueRequest(val invoiceIds: List<String>?)

@Serializable
data class IssueResultDto(val issuedCount: Int, val skipped: List<IssueSkippedDto> = emptyList(), val totalAmount: Long)

/** [reason] ZERO_AMOUNT | NOT_DRAFT. */
@Serializable
data class IssueSkippedDto(val invoiceId: String, val studentName: String, val reason: String)
