package vn.dayhoc.app.teacher.settings

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Query

// DTO viết tay theo openapi.json (Dunning, QuietHours). PUT thay toàn bộ nên gửi lại an toàn, không cần Idempotency-Key.
interface SettingsApi {
    @GET("tenant/settings/dunning")
    suspend fun dunning(): DunningSettingsDto

    @PUT("tenant/settings/dunning")
    suspend fun putDunning(@Body body: DunningSettingsDto): DunningSettingsDto

    @GET("tenant/settings/dunning/preview")
    suspend fun dunningPreview(@Query("offsetDays") offsetDays: Int): DunningPreviewDto

    @GET("tenant/settings/quiet-hours")
    suspend fun quietHours(): QuietHoursDto

    @PUT("tenant/settings/quiet-hours")
    suspend fun putQuietHours(@Body body: QuietHoursDto): QuietHoursDto
}

/** [offsetsDays]: ngày so với hạn, âm = trước hạn; tăng dần, không trùng. Là cả body PUT nên không đặt mặc định: Json của app bỏ trường bằng mặc định. */
@Serializable
data class DunningSettingsDto(val enabled: Boolean, val offsetsDays: List<Int>)

@Serializable
data class DunningPreviewDto(val title: String, val body: String)

/** `HH:MM` giờ tenant; [end] sớm hơn [start] = qua đêm. Là cả body PUT, không đặt mặc định. */
@Serializable
data class QuietHoursDto(val start: String, val end: String)
