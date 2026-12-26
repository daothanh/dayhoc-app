package vn.dayhoc.app.teacher.more

import kotlinx.serialization.Serializable
import retrofit2.http.GET

// DTO viết tay theo openapi.json (tag subscription). Chỉ khai trường tab Thêm dùng.
interface MoreApi {
    @GET("plan-usage")
    suspend fun planUsage(): PlanUsageDto
}

@Serializable
data class PlanUsageDto(val plan: PlanDto)

@Serializable
data class PlanDto(
    /** `free` | `pro`. */
    val code: String = "free",
    /** `free` | `trialing` | `active` | `expired`. */
    val status: String = "free",
    val currentPeriodEnd: String? = null,
    val daysLeft: Int? = null,
)
