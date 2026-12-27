package vn.dayhoc.app.teacher.plan

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST

// DTO viết tay theo openapi.json (tag subscription). Chỉ khai trường app dùng.
interface PlanApi {
    @GET("plan-usage")
    suspend fun planUsage(): PlanUsageDto

    @POST("subscription/trial")
    suspend fun startTrial(@Header("Idempotency-Key") key: String): PlanUsageDto
}

@Serializable
data class PlanUsageDto(
    val plan: PlanDto,
    val limits: PlanLimitsDto = PlanLimitsDto(),
    val usage: PlanCountsDto = PlanCountsDto(),
    val readOnly: PlanReadOnlyDto = PlanReadOnlyDto(),
)

@Serializable
data class PlanDto(
    /** `free` | `pro`. */
    val code: String = "free",
    /** `free` | `trialing` | `active` | `expired`. */
    val status: String = "free",
    val currentPeriodEnd: String? = null,
    val daysLeft: Int? = null,
    val trialAvailable: Boolean = false,
)

/** `null` = không giới hạn. */
@Serializable
data class PlanLimitsDto(val maxActiveClasses: Int? = null, val maxActiveStudents: Int? = null)

@Serializable
data class PlanCountsDto(val activeClasses: Int = 0, val activeStudents: Int = 0)

@Serializable
data class PlanReadOnlyDto(val classCount: Int = 0)
