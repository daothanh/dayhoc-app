package vn.dayhoc.app.teacher.schedule

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.teacher.today.ClassInfoPage
import vn.dayhoc.app.teacher.today.SessionDto
import vn.dayhoc.app.teacher.today.SessionList

// DTO viết tay theo teachhub-backend/contracts/openapi.json (schedule_sessions, schedule_reschedule, schedule_cancel, schedule_makeup).

interface ScheduleApi {
    /** `from`, `to`: ngày theo múi giờ tenant, gồm cả hai đầu, tối đa 62 ngày. */
    @GET("sessions")
    suspend fun sessions(@Query("from") from: String, @Query("to") to: String): SessionList

    @GET("classes")
    suspend fun classes(@Query("status") status: String = "active", @Query("pageSize") pageSize: Int = 100): ClassInfoPage

    @POST("sessions/{id}/reschedule")
    suspend fun reschedule(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: StartsAtRequest): SessionDto

    @POST("sessions/{id}/cancel")
    suspend fun cancel(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: CancelRequest = CancelRequest()): SessionDto

    /** `id` là buổi gốc đã hủy; trả buổi bù mới (201). */
    @POST("sessions/{id}/makeup")
    suspend fun makeup(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: StartsAtRequest): SessionDto
}

/** Thời lượng bỏ trống: server giữ thời lượng buổi gốc. */
@Serializable
data class StartsAtRequest(val startsAt: String)

@Serializable
data class CancelRequest(val reason: String? = null)
