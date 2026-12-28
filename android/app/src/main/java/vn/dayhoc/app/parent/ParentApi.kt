package vn.dayhoc.app.parent

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.core.billing.PayoutDto

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (consents_status, consents_create, family_students, family_attendance, family_grades,
// familyInvoices_list, familyInvoices_get, paymentClaims_create).
// Mọi các API `family` trả 403 `CONSENT_REQUIRED` (`details.termsVersion`) tới khi phụ huynh đồng ý điều khoản hiện hành.

interface ParentApi {
    @GET("consents/status")
    suspend fun consentStatus(@Query("role") role: String = ROLE): ConsentStatusDto

    /** [key] = `Idempotency-Key`: giữ nguyên khi thử lại sau lỗi mạng. */
    @POST("consents")
    suspend fun acceptConsent(@Header("Idempotency-Key") key: String, @Body body: ConsentRequest): ConsentDto

    @GET("family/students")
    suspend fun students(): FamilyStudentListDto

    /** [week] = một ngày bất kỳ trong tuần (`YYYY-MM-DD`); `null` = tuần hiện tại theo múi giờ tenant. */
    @GET("family/students/{id}/attendance")
    suspend fun attendance(@Path("id") studentId: String, @Query("week") week: String? = null): FamilyWeekDto

    /** Lớp con đang học (kể cả chưa có điểm) và lớp cũ con có điểm hoặc nhận xét. 404 khi không còn được xem con này. */
    @GET("family/students/{id}/grades")
    suspend fun grades(@Path("id") studentId: String): FamilyGradesDto

    /** Báo vắng đang hiệu lực của con cho các buổi chưa bắt đầu, buổi gần nhất trước. */
    @GET("family/absence-requests")
    suspend fun absences(@Query("studentId") studentId: String): AbsenceListDto

    /** 201 tạo mới, 200 đã có báo vắng cho buổi đó: cả hai trả bản đang hiệu lực. [key] giữ nguyên khi thử lại. */
    @POST("family/absence-requests")
    suspend fun reportAbsence(@Header("Idempotency-Key") key: String, @Body body: AbsenceRequestBody): AbsenceDto

    /** 204, gọi lại trên báo vắng đã hủy vẫn 204. */
    @DELETE("family/absence-requests/{id}")
    suspend fun cancelAbsence(@Path("id") id: String)

    /** Nhận lời mời bằng mã ngắn 8 hoặc 10 ký tự. [key] giữ nguyên khi thử lại cùng mã sau lỗi mạng/5xx. */
    @POST("invites/redeem-code")
    suspend fun redeemCode(@Header("Idempotency-Key") key: String, @Body body: RedeemCodeRequest): InviteAcceptedDto

    /** Xem trước lời mời, không cần đăng nhập. 410 `INVITE_INVALID` = sai, hết hạn, đã dùng hoặc bị thu hồi; 429. */
    @POST("invites/preview")
    suspend fun previewInvite(@Body body: InviteTokenRequest): InvitePreviewDto

    /**
     * Nhận lời mời bằng token lấy từ link `https://dayhoc.app/i/#t=<token>`; server tự tạo vai trò Phụ huynh. 403 `CONSENT_REQUIRED` trước khi
     * xét token. Gửi lại cùng [key] sau 10 phút thì 409 `CONFLICT_STALE`: lần trước đã nhận xong, server không phát lại nội dung nữa.
     */
    @POST("invites/accept")
    suspend fun acceptInvite(@Header("Idempotency-Key") key: String, @Body body: InviteTokenRequest): InviteAcceptedDto

    /** Hóa đơn đã phát hành (hoặc đã hủy) của các con, mới phát hành trước. [studentId] `null` = mọi con. */
    @GET("family/invoices")
    suspend fun invoices(@Query("studentId") studentId: String? = null, @Query("cursor") cursor: String? = null): FamilyInvoiceListDto

    /** 404 `NOT_FOUND` khi không phải hóa đơn của con đã liên kết (hoặc nháp, không tồn tại). */
    @GET("family/invoices/{id}")
    suspend fun invoice(@Path("id") id: String): FamilyInvoiceDto

    /**
     * "Tôi đã chuyển khoản" kèm biên lai đã tải ([PaymentClaimBody.receiptFileId]). 409 `INVOICE_NOT_PAYABLE` (đã hủy, đã thu đủ),
     * 409 `CONFLICT_STALE` (đã có lần báo chờ xử lý), 422 biên lai không hợp lệ, 429. [key] giữ nguyên khi thử lại cùng body.
     */
    @POST("family/invoices/{id}/payment-claims")
    suspend fun paymentClaim(@Path("id") invoiceId: String, @Header("Idempotency-Key") key: String, @Body body: PaymentClaimBody): PaymentClaimDto

    companion object {
        const val ROLE = "parent"
        const val CONSENT_REQUIRED = "CONSENT_REQUIRED"
        const val INVITE_INVALID = "INVITE_INVALID"
        const val INVITE_CODE_LOCKED = "INVITE_CODE_LOCKED"
        const val INVOICE_NOT_PAYABLE = "INVOICE_NOT_PAYABLE"
    }
}

@Serializable
data class ConsentStatusDto(val currentTermsVersion: String, val accepted: Boolean = false)

/** [role] không để mặc định: JSON của app không ghi giá trị mặc định, server bắt buộc trường này. */
@Serializable
data class ConsentRequest(val role: String, val termsVersion: String)

@Serializable
data class ConsentDto(val id: String, val termsVersion: String)

@Serializable
data class FamilyStudentListDto(val items: List<FamilyStudentDto>)

@Serializable
data class FamilyStudentDto(
    val id: String,
    val fullName: String,
    val classes: List<FamilyClassDto> = emptyList(),
    /** `active` | `paused` | `left`; server cũ không trả em đã nghỉ. Em `left` có [classes] rỗng. */
    val status: String = "active",
    val statusEffectiveOn: String? = null,
    val teacherName: String? = null,
)

@Serializable
data class FamilyClassDto(
    val id: String,
    val name: String,
    val teacherName: String,
    /** Buổi vắng có phép của con ở lớp này có tính học phí không (US-3.4 AC4); `null` = backend cũ chưa trả. */
    val chargeExcused: Boolean? = null,
)

@Serializable
data class FamilyWeekDto(
    val studentId: String,
    val weekStart: String,
    val weekEnd: String,
    val summary: FamilySummaryDto,
    val sessions: List<FamilySessionDto> = emptyList(),
)

/** Đếm theo buổi không hủy; `upcoming` vắng trong ví dụ của contract nên để mặc định 0. */
@Serializable
data class FamilySummaryDto(
    val present: Int = 0,
    val late: Int = 0,
    val excused: Int = 0,
    val unexcused: Int = 0,
    val notRecorded: Int = 0,
    val upcoming: Int = 0,
)

@Serializable
data class FamilySessionDto(
    val sessionId: String,
    val classId: String,
    val className: String,
    val startsAt: String,
    val endsAt: String,
    /** planned | taught | cancelled */
    val sessionStatus: String,
    val isMakeup: Boolean = false,
    /** present | late | excused | unexcused; `null` = chưa điểm danh hoặc buổi đã hủy. */
    val attendanceStatus: String? = null,
)

@Serializable
data class FamilyGradesDto(val classes: List<FamilyGradeClassDto>)

@Serializable
data class FamilyGradeClassDto(
    val classId: String,
    val className: String,
    /** `current` | `left` | `archived`. */
    val status: String = "current",
    /** Máy chủ tính, thang 10, một số lẻ; `null` = chưa có điểm nào. */
    val average: Double? = null,
    /** Chỉ đầu điểm con có điểm hoặc nhận xét, ngày mới nhất trước. */
    val items: List<FamilyGradeDto> = emptyList(),
)

@Serializable
data class FamilyGradeDto(
    val id: String,
    val name: String,
    /** `homework` | `test` | `mock_exam`; loại lạ vẫn hiện, chỉ thiếu tên loại. */
    val kind: String,
    /** `YYYY-MM-DD`. */
    val date: String,
    val scale: Double,
    val weight: Double = 1.0,
    /** `null` = chỉ có nhận xét. */
    val score: Double? = null,
    val comment: String? = null,
)

/**
 * Trường bắt buộc không để mặc định vì JSON của app không ghi giá trị mặc định. [note] thì ngược lại: mặc định `null`
 * để bỏ hẳn khỏi body (contract nhận chuỗi, không nhận `null`).
 */
@Serializable
data class AbsenceRequestBody(val sessionId: String, val studentId: String, val reason: String, val note: String? = null)

@Serializable
data class AbsenceListDto(val items: List<AbsenceDto>)

/** Giờ có offset (backend gửi theo múi giờ tenant); app đổi sang múi giờ máy khi hiển thị. */
@Serializable
data class AbsenceDto(
    val id: String,
    val sessionId: String,
    val studentId: String,
    val classId: String,
    val className: String,
    val sessionStartsAt: String,
    /** sick | family | other */
    val reason: String,
    val note: String? = null,
    val reportedAt: String,
)

@Serializable
data class RedeemCodeRequest(val code: String)

@Serializable
data class InviteTokenRequest(val token: String)

@Serializable
data class InvitePreviewDto(val teacherName: String, val studentGivenName: String, val expiresAt: String)

@Serializable
data class InviteAcceptedDto(val membershipId: String, val studentId: String, val studentName: String)

@Serializable
data class FamilyInvoiceListDto(val items: List<FamilyInvoiceSummaryDto>, val nextCursor: String? = null)

/** Tiền là số nguyên VND. [periodMonth], [dueDate] là ngày (`YYYY-MM-DD`), không có giờ. */
@Serializable
data class FamilyInvoiceSummaryDto(
    val id: String,
    val code: String,
    /** issued | pending_confirmation | partially_paid | paid | void */
    val status: String,
    val studentId: String,
    val studentName: String,
    val teacherName: String,
    val periodMonth: String,
    val totalAmount: Long,
    val paidAmount: Long = 0,
    val carriedAmount: Long = 0,
    val remainingAmount: Long,
    val dueDate: String,
)

/** P03. [qrPayload] `null` khi hết nợ, đã hủy hoặc không dựng được; [qrAmount] là số tiền trong mã, server cũ không trả. [payout] `null` khi đã hủy. */
@Serializable
data class FamilyInvoiceDto(
    val id: String,
    val code: String,
    val status: String,
    val studentId: String,
    val studentName: String,
    val teacherName: String,
    val periodMonth: String,
    val totalAmount: Long,
    val paidAmount: Long = 0,
    val carriedAmount: Long = 0,
    val remainingAmount: Long,
    val dueDate: String,
    val lines: List<FamilyInvoiceLineDto> = emptyList(),
    val payments: List<FamilyPaymentDto> = emptyList(),
    val transferNote: String,
    val qrPayload: String? = null,
    val qrAmount: Long? = null,
    val payout: PayoutDto? = null,
    val voidedAt: String? = null,
)

/** [amount] có dấu (giảm trừ âm). [kind] lạ coi như dòng thường. */
@Serializable
data class FamilyInvoiceLineDto(val kind: String, val className: String? = null, val description: String, val amount: Long)

/** [method] bank_transfer | cash; [voidedAt] khác `null` = giáo viên đã hủy thanh toán này. */
@Serializable
data class FamilyPaymentDto(val id: String, val amount: Long, val method: String, val paidOn: String, val recordedAt: String, val voidedAt: String? = null)

/** [amount] `null` = server lấy số còn nợ; [amount], [note] `null` thì bỏ khỏi body (contract không nhận `null`). */
@Serializable
data class PaymentClaimBody(val receiptFileId: String, val amount: Long? = null, val note: String? = null)

/** [status] pending | confirmed | rejected. */
@Serializable
data class PaymentClaimDto(val id: String, val invoiceId: String, val status: String, val amount: Long)
