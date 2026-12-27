package vn.dayhoc.app.core.notifications

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

// DTO viết tay theo teachhub-backend/contracts/openapi.json (notifications_list, notifications_mark_read).
// `payload` giữ nguyên JSON: mỗi `type` một dạng, đọc lỏng ở NotificationRules; sai kiểu ở một tin không được làm hỏng cả trang.

interface NotificationsApi {
    /** [membershipId] = vai trò đang mở (`/me/memberships`): tin và số chưa đọc theo vai trò này, không phụ thuộc vai trò server lưu. 404 = vai trò đã bị thu hồi. */
    @GET("notifications")
    suspend fun list(@Query("membershipId") membershipId: String?, @Query("cursor") cursor: String? = null, @Query("limit") limit: Int = PAGE_SIZE): NotificationPageDto

    /** [key] = `Idempotency-Key`: UUID mỗi lần gọi. 1..100 mã. */
    @POST("notifications/read")
    suspend fun markRead(@Header("Idempotency-Key") key: String, @Body body: MarkReadRequest): MarkReadResult

    companion object {
        const val PAGE_SIZE = 20
    }
}

@Serializable
data class NotificationPageDto(
    val items: List<NotificationDto>,
    val nextCursor: String? = null,
    val unreadCount: Int = 0,
)

@Serializable
data class NotificationDto(
    val id: String,
    val type: String = "",
    val urgency: String? = null,
    val payload: JsonElement = JsonNull,
    val readAt: String? = null,
    val createdAt: String = "",
    val deepLink: String? = null,
)

@Serializable
data class MarkReadRequest(val ids: List<String>, val membershipId: String? = null)

@Serializable
data class MarkReadResult(val updated: Int = 0, val unreadCount: Int = 0)
