package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// DTO viết tay theo teachhub-backend/contracts/openapi.json (billing_list, billing_get, billing_issue, billing_invoice,
// billing_adjust, billing_voidInvoice).
// Chỉ khai trường màn Học phí dùng; Json của app bỏ qua trường lạ.

interface FeesApi {
    /** Kỳ mới nhất trước. Kỳ do tác vụ nền tạo, app không tạo kỳ. Đủ [PERIODS] kỳ để tìm hóa đơn thay thế chưa chốt ở kỳ cũ. */
    @GET("billing-periods")
    suspend fun periods(@Query("page") page: Int = 1, @Query("pageSize") pageSize: Int = PERIODS): BillingPeriodPage

    /** Số đếm và tổng tiền tính lại lúc gọi; tổng bản nháp ở [periods] là số đã lưu, có thể cũ. Cùng endpoint với [period], bỏ qua `invoices`. */
    @GET("billing-periods/{id}")
    suspend fun periodTotals(@Path("id") id: String, @Query("pageSize") pageSize: Int = 1): BillingPeriodDto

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

    @GET("invoices/{id}")
    suspend fun invoice(@Path("id") id: String): InvoiceDto

    /** Chỉ bản nháp; trả hóa đơn đã tính lại. */
    @POST("invoices/{id}/adjustments")
    suspend fun adjust(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: AdjustmentRequest): InvoiceDto

    /** Chỉ hóa đơn `issued` chưa có khoản thu. */
    @POST("invoices/{id}/void")
    suspend fun voidInvoice(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: VoidRequest): VoidResultDto

    companion object {
        const val PAGE_SIZE = 20
        const val PERIODS = 12

        /** Trần `pageSize` của server. */
        const val MAX_PAGE_SIZE = 100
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
    /** Hóa đơn thay thế còn nháp mà chốt được. Server cũ không trả: coi là 0. */
    val replacementDraftCount: Int = 0,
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
    /** Khác `null`: hóa đơn thay thế. */
    val replacesInvoiceId: String? = null,
    /** Bản nháp chốt được ngay, kể cả khi tổng 0 đ. `null` = server cũ. */
    val issuable: Boolean? = null,
)

/**
 * [invoiceIds] luôn có trong body (contract bắt buộc), `null` = chốt mọi bản nháp của kỳ.
 * [expectedTotalAmount]: số giáo viên đã xác nhận, chỉ gửi khi chốt đúng một hóa đơn; server thấy khác thì từ chối ([totalChanged]).
 */
@Serializable
data class IssueRequest(val invoiceIds: List<String>?, val expectedTotalAmount: Long? = null)

@Serializable
data class IssueResultDto(val issuedCount: Int, val skipped: List<IssueSkippedDto> = emptyList(), val totalAmount: Long)

/** [reason] ZERO_AMOUNT | NOT_DRAFT. */
@Serializable
data class IssueSkippedDto(val invoiceId: String, val studentName: String, val reason: String)

/** Hóa đơn của giáo viên (`Invoice`). [remainingAmount] 0 khi bản nháp hoặc đã hủy; [code] `null` khi bản nháp. */
@Serializable
data class InvoiceDto(
    val id: String,
    val periodMonth: String,
    val code: String? = null,
    val status: String,
    val studentName: String,
    val totalAmount: Long,
    val paidAmount: Long = 0,
    val carriedAmount: Long = 0,
    val remainingAmount: Long = 0,
    val dueDate: String,
    val voidedAt: String? = null,
    val voidReason: String? = null,
    val installmentNo: Int? = null,
    val installmentCount: Int? = null,
    val lines: List<InvoiceLineDto> = emptyList(),
    val periodId: String? = null,
    /** Hóa đơn đã hủy mà hóa đơn này thay thế. */
    val replacesInvoiceId: String? = null,
    /** Hóa đơn thay thế, khi hóa đơn này đã hủy kèm tạo lại. */
    val replacementInvoiceId: String? = null,
    /** `null` = server cũ: ẩn dòng mở Công nợ của học sinh. */
    val studentId: String? = null,
    /** Lúc phát hành (ISO); `null` = bản nháp hoặc server cũ. */
    val issuedAt: String? = null,
    /** Bản nháp chốt được ngay, kể cả khi tổng 0 đ. `null` = server cũ ([issueMode] tự xét các dòng). */
    val issuable: Boolean? = null,
    /** Lớp có điểm danh sửa sau khi hóa đơn cũ đã gửi mà server không tính được chênh lệch; chỉ ở bản nháp. */
    val unresolvedAdjustments: List<UnresolvedAdjustmentDto> = emptyList(),
)

/** [month] `YYYY-MM`; [sessionDates] `YYYY-MM-DD`. */
@Serializable
data class UnresolvedAdjustmentDto(val month: String, val className: String, val sessionDates: List<String> = emptyList())

/** [amount] có dấu (giảm trừ âm, buổi không tính 0). [kind] lạ hiện như dòng thường ([LineKind.Other]). */
@Serializable
data class InvoiceLineDto(
    val id: String,
    val kind: String,
    val description: String,
    val amount: Long,
    val charged: Boolean = true,
    val notChargedReason: String? = null,
    val sessionDate: String? = null,
    val className: String? = null,
    val adjustmentReason: String? = null,
)

/** [kind] luôn gửi: `manual_adjustment` (giảm trừ, số âm) hoặc `surcharge` (phụ thu, số dương). */
@Serializable
data class AdjustmentRequest(val amount: Long, val description: String, val adjustmentReason: String, val kind: String)

/** [createReplacementDraft] `false` thì không có trong body (Json bỏ giá trị mặc định). Server cũ trả 422 khi nhận `true`, hóa đơn chưa bị hủy. */
@Serializable
data class VoidRequest(val reason: String, val createReplacementDraft: Boolean = false)

@Serializable
data class VoidResultDto(val invoice: InvoiceDto, val replacementInvoiceId: String? = null)
