package vn.dayhoc.app.teacher.settings

import kotlinx.coroutines.CompletableDeferred
import vn.dayhoc.app.core.network.ApiError

/** Server giả giữ cài đặt thật; [lost]: đã lưu nhưng mất phản hồi. */
class FakeSettingsApi : SettingsApi {
    var dunning = DunningSettingsDto(true, listOf(-1, 0, 3, 7))
    var quiet = QuietHoursDto("21:30", "07:00")
    var error: ApiError? = null
    var lost = false
    var gate: CompletableDeferred<Unit>? = null
    val puts = mutableListOf<Any>()
    val previews = mutableListOf<Int>()

    override suspend fun dunning() = answer { dunning }
    override suspend fun quietHours() = answer { quiet }
    override suspend fun putDunning(body: DunningSettingsDto) = put(body) { dunning = body; dunning }
    override suspend fun putQuietHours(body: QuietHoursDto) = put(body) { quiet = body; quiet }

    override suspend fun dunningPreview(offsetDays: Int): DunningPreviewDto {
        previews += offsetDays
        gate?.await()
        return answer { DunningPreviewDto("DayHoc nhắc học phí", "mốc $offsetDays") }
    }

    private fun <T> answer(value: () -> T): T = error?.let { throw it } ?: value()

    private suspend fun <T> put(body: Any, apply: () -> T): T {
        puts += body
        gate?.await()
        if (lost) apply()
        error?.let { throw it }
        return apply()
    }
}
