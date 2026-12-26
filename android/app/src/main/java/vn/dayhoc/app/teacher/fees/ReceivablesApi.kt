package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.core.network.Network
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// DTO viết tay theo teachhub-backend/contracts/openapi.json (Receivables, StudentReceivableHistory).
// Chỉ khai trường màn Công nợ dùng; Json của app bỏ qua trường lạ.

interface ReceivablesApi {
    /** Mỗi dòng một học viên còn nợ. `summary` không theo [agingBucket] và [overdue]. [overdue] chỉ nhận `"true"`, bỏ trống = không lọc. */
    @GET("receivables")
    suspend fun receivables(
        @Query("page") page: Int,
        @Query("sortField") sortField: String,
        @Query("sortOrder") sortOrder: String,
        @Query("agingBucket") agingBucket: String?,
        @Query("overdue") overdue: String?,
        @Query("pageSize") pageSize: Int = PAGE_SIZE,
    ): ReceivablesDto

    /** Học viên hết nợ vẫn xem được; không thuộc tenant thì 404. */
    @GET("receivables/{studentId}")
    suspend fun studentDebt(@Path("studentId") studentId: String): StudentReceivableHistoryDto

    /**
     * [body] là [RecordPaymentRequest] đã lưu ([wireBody]). Cùng khóa và nội dung thì trả lại kết quả cũ, chỉ một khoản thu.
     * Từ chối: 409 `CONFLICT_STALE`, `INVOICE_NOT_PAYABLE` ([recordRejection]).
     */
    @POST("invoices/{id}/payments")
    suspend fun recordPayment(@Path("id") invoiceId: String, @Header("Idempotency-Key") key: String, @Body body: JsonObject): PaymentResultDto

    /** Hủy khoản đã hủy vẫn 200 và giữ lý do ban đầu. Không đọc body: màn tải lại [studentDebt] để có số mới. */
    @POST("payments/{id}/void")
    suspend fun voidPayment(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: VoidPaymentRequest)

    /** 201 = đã xếp hàng gửi, chưa chắc phụ huynh đã nhận. Từ chối: 409 `INVOICE_NOT_REMINDABLE`, `REMINDER_TOO_SOON` ([remindRejection]). */
    @POST("invoices/{id}/reminders")
    suspend fun remind(@Path("id") invoiceId: String, @Header("Idempotency-Key") key: String)

    /** Lỗi 409 `CONFLICT_STALE`, 404: em vừa rời lớp. Đặt lại cùng giá trị là an toàn. */
    @PUT("enrollments/{id}/dunning")
    suspend fun setDunning(@Path("id") enrollmentId: String, @Body body: EnrollmentDunningRequest)

    /** Hóa đơn của khoản thu nằm ngoài [DEBT_INVOICES_MAX] hóa đơn của [studentDebt]. */
    @GET("invoices/{id}")
    suspend fun invoice(@Path("id") id: String): InvoiceDto

    companion object {
        /** Trần của server: gần như mọi giáo viên chỉ cần một trang. */
        const val PAGE_SIZE = 100
    }
}

/** Riêng ghi thu không để OkHttp tự gửi lại: đứt giữa chừng thì giữ dấu, người dùng quyết định. */
fun receivablesApi(network: Network): ReceivablesApi {
    val noResend = network.noResendRetrofit.create(ReceivablesApi::class.java)
    return object : ReceivablesApi by network.retrofit.create(ReceivablesApi::class.java) {
        override suspend fun recordPayment(invoiceId: String, key: String, body: JsonObject) = noResend.recordPayment(invoiceId, key, body)
    }
}

/** Chỉ đọc mã khoản thu: đọc thừa trường thì một thay đổi nhỏ của server biến lần ghi thành công thành "chưa rõ". */
@Serializable
data class PaymentResultDto(val payment: RecordedPaymentDto)

@Serializable
data class RecordedPaymentDto(val id: String)

@Serializable
data class EnrollmentDunningRequest(val enabled: Boolean)

/** [reason] 1–300 ký tự. */
@Serializable
data class VoidPaymentRequest(val reason: String)

@Serializable
data class ReceivablesDto(val items: List<ReceivableRowDto> = emptyList(), val total: Int = 0, val summary: ReceivablesSummaryDto)

/** [oldestDueDate] `null` = chưa rõ hạn (server cũ), không có nghĩa là chưa quá hạn. */
@Serializable
data class ReceivableRowDto(
    val studentId: String,
    val studentName: String,
    val classNames: List<String> = emptyList(),
    val outstandingAmount: Long,
    val oldestDueDate: String? = null,
    val overdueDays: Int = 0,
)

/** [overdue] `null` khi server cũ. */
@Serializable
data class ReceivablesSummaryDto(val totalAmount: Long, val buckets: List<AgingBucketDto> = emptyList(), val overdue: OverdueDebtDto? = null)

/** [agingBucket] `0-30` | `31-60` | `over-60`. */
@Serializable
data class AgingBucketDto(val agingBucket: String, val studentCount: Int, val totalAmount: Long)

@Serializable
data class OverdueDebtDto(val studentCount: Int, val totalAmount: Long)
