package vn.dayhoc.app.parent

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (consents_status, consents_create, family_students, family_attendance).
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

    /** Báo vắng đang hiệu lực của con cho các buổi chưa bắt đầu, buổi gần nhất trước. */
    @GET("family/absence-requests")
    suspend fun absences(@Query("studentId") studentId: String): AbsenceListDto

    /** 201 tạo mới, 200 đã có báo vắng cho buổi đó: cả hai trả bản đang hiệu lực. [key] giữ nguyên khi thử lại. */
    @POST("family/absence-requests")
    suspend fun reportAbsence(@Header("Idempotency-Key") key: String, @Body body: AbsenceRequestBody): AbsenceDto

    /** 204, gọi lại trên báo vắng đã hủy vẫn 204. */
    @DELETE("family/absence-requests/{id}")
    suspend fun cancelAbsence(@Path("id") id: String)

    /** Nhận lời mời bằng mã ngắn 8 ký tự. [key] giữ nguyên khi thử lại cùng mã sau lỗi mạng/5xx. */
    @POST("invites/redeem-code")
    suspend fun redeemCode(@Header("Idempotency-Key") key: String, @Body body: RedeemCodeRequest): InviteAcceptedDto

    /** Nhận lời mời bằng token lấy từ link `https://dayhoc.app/i#t=<token>`. */
    @POST("invites/accept")
    suspend fun acceptInvite(@Header("Idempotency-Key") key: String, @Body body: InviteTokenRequest): InviteAcceptedDto

    companion object {
        const val ROLE = "parent"
        const val CONSENT_REQUIRED = "CONSENT_REQUIRED"
        const val INVITE_INVALID = "INVITE_INVALID"
        const val INVITE_CODE_LOCKED = "INVITE_CODE_LOCKED"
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
data class FamilyStudentDto(val id: String, val fullName: String, val classes: List<FamilyClassDto> = emptyList())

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
data class InviteAcceptedDto(val membershipId: String, val studentId: String, val studentName: String)
