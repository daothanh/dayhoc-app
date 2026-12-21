package vn.dayhoc.app.parent

import kotlinx.serialization.Serializable
import retrofit2.http.Body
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

    companion object {
        const val ROLE = "parent"
        const val CONSENT_REQUIRED = "CONSENT_REQUIRED"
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
data class FamilyClassDto(val id: String, val name: String, val teacherName: String)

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
