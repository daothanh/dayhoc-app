package vn.dayhoc.app.teacher.settings

import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.minutesOf

const val MAX_OFFSETS = 6
const val BEFORE_MAX_DAYS = 7
const val AFTER_MAX_DAYS = 30

/** Thứ tự ô chọn của sheet "Thêm mốc nhắc". */
enum class OffsetSide { Before, DueDay, After }

enum class OffsetProblem { BeforeRange, AfterRange, Duplicate }

sealed interface OffsetInput {
    data class Ok(val offset: Int) : OffsetInput
    data class Bad(val problem: OffsetProblem) : OffsetInput
}

fun offsetInput(side: OffsetSide, days: String, offsets: List<Int>): OffsetInput {
    val n = days.toIntOrNull() ?: 0
    val offset = when (side) {
        OffsetSide.Before -> if (n in 1..BEFORE_MAX_DAYS) -n else return OffsetInput.Bad(OffsetProblem.BeforeRange)
        OffsetSide.DueDay -> 0
        OffsetSide.After -> if (n in 1..AFTER_MAX_DAYS) n else return OffsetInput.Bad(OffsetProblem.AfterRange)
    }
    return if (offset in offsets) OffsetInput.Bad(OffsetProblem.Duplicate) else OffsetInput.Ok(offset)
}

/** Phút của khung yên lặng; qua đêm khi kết thúc sớm hơn bắt đầu. */
fun quietMinutes(q: QuietHoursDto): Int = Math.floorMod(minutesOf(q.end) - minutesOf(q.start), DAY_MINUTES)

fun overnight(q: QuietHoursDto): Boolean = minutesOf(q.end) < minutesOf(q.start)

/** Lời nhắc học phí gửi lúc 09:00: rơi vào khung thì chờ tới giờ kết thúc. */
fun holdsDunning(q: QuietHoursDto): Boolean = Math.floorMod(DUNNING_MINUTE - minutesOf(q.start), DAY_MINUTES) < quietMinutes(q)

private const val DAY_MINUTES = 24 * 60
private const val DUNNING_MINUTE = 9 * 60

private val HHMM = Regex("([01]\\d|2[0-3]):[0-5]\\d")

/** Giờ server sai dạng thì coi như phản hồi hỏng, không để màn hình đọc nhầm hay sập. */
fun checked(q: QuietHoursDto): QuietHoursDto = if (HHMM.matches(q.start) && HHMM.matches(q.end)) q else throw ApiError.InvalidResponse

enum class SaveError { Unknown, RateLimited, Failed }

fun saveError(e: ApiError): SaveError = when {
    (e as? ApiError.Http)?.httpStatus == 429 -> SaveError.RateLimited
    e.retryable -> SaveError.Unknown
    else -> SaveError.Failed
}

/** Server đang bật nhắc nợ? Lần lưu trước chưa rõ kết quả thì coi như server giữ bản ngược với bản đang sửa, để câu cảnh báo không hứa thừa. */
fun enabledOnServer(s: SettingUiState<DunningSettingsDto>): Boolean = if (s.unsure) s.draft?.enabled == false else s.saved?.enabled == true
