package vn.dayhoc.app.teacher.classes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.teacher.onboarding.RulesRequest

// DTO viết tay theo teachhub-backend/contracts/openapi.json (tag classes, schedule). Chỉ khai trường màn T06L, T06c dùng.
// Body tạo/sửa là JsonObject: PATCH phải gửi được `null` để xóa trường (Json của app bỏ giá trị mặc định).

interface ClassesApi {
    /** [status] = `active` | `archived`. */
    @GET("classes")
    suspend fun list(@Query("status") status: String, @Query("pageSize") pageSize: Int = PAGE_SIZE): ClassPageDto

    @GET("classes/{id}")
    suspend fun get(@Path("id") id: String): ClassDetailDto

    /** Body có `id` do app sinh: gửi lại sau khi mất mạng không tạo lớp thứ hai. */
    @POST("classes")
    suspend fun create(@Header("Idempotency-Key") key: String, @Body body: JsonObject): ClassDetailDto

    @PATCH("classes/{id}")
    suspend fun update(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: JsonObject): ClassDetailDto

    @PUT("classes/{id}/schedule-rules")
    suspend fun putRules(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: RulesRequest)

    @POST("classes/{id}/archive")
    suspend fun archive(@Path("id") id: String, @Header("Idempotency-Key") key: String)

    companion object {
        // shortcut: chỉ tải trang đầu 100 lớp (tối đa của API); thêm phân trang khi có giáo viên vượt mức này.
        const val PAGE_SIZE = 100
    }
}

@Serializable
data class ClassPageDto(val items: List<ClassDto>, val total: Int = 0)

@Serializable
data class ClassDto(
    val id: String,
    val name: String,
    val subject: String,
    val grade: Int,
    /** `offline` | `online`. */
    val mode: String,
    val capacity: Int? = null,
    val enrolledCount: Int = 0,
    val scheduleRules: List<ClassRuleDto> = emptyList(),
)

/** `weekday` theo ISO 8601: 1 = Thứ Hai … 7 = Chủ Nhật; `startTime` là `HH:mm`. */
@Serializable
data class ClassRuleDto(val weekday: Int, val startTime: String, val durationMin: Int)

@Serializable
data class FeeRulesDto(
    val chargeExcused: Boolean = true,
    val chargeUnexcused: Boolean = true,
    val deductCancelled: Boolean = false,
    val installments: Int = 1,
)

/** `GET /classes/{id}`: đủ trường để điền form sửa lớp. */
@Serializable
data class ClassDetailDto(
    val id: String,
    val name: String,
    val subject: String,
    val grade: Int,
    val mode: String,
    val location: String? = null,
    val capacity: Int? = null,
    val startDate: String,
    val endDate: String? = null,
    /** `per_session` | `monthly` | `course`; `null` = lớp chưa có học phí. */
    val feeType: String? = null,
    val feeAmount: Long? = null,
    val feeRules: FeeRulesDto? = null,
    val scheduleRules: List<ClassRuleDto> = emptyList(),
)
