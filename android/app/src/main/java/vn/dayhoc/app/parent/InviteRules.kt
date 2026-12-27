package vn.dayhoc.app.parent

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.network.ApiError

/** Link mời mở app. [token] `null` = đúng link mời của DayHoc nhưng mất hoặc hỏng mã. */
data class InviteLink(val token: String?) {
    /** Mã là bí mật: không in ra. */
    override fun toString() = "InviteLink"
}

/** App khác có thể gửi link dài tùy ý: chặn trước khi chạy regex. */
private const val MAX_LINK = 2048
private val APP_LINK = Regex("https://dayhoc\\.app/i/(?:\\?[^#]*)?(?:#(.*))?")
private val FRAGMENT_TOKEN = Regex("(?:.*&)?t=([A-Za-z0-9_-]{1,128})(?:&.*)?")

/** Chỉ nhận `https://dayhoc.app/i/`, khớp cả chuỗi; `null` = không phải link mời, bỏ qua. */
fun parseInviteLink(link: String?): InviteLink? {
    if (link == null || link.length > MAX_LINK) return null
    val fragment = APP_LINK.matchEntire(link)?.groupValues?.get(1) ?: return null
    return InviteLink(FRAGMENT_TOKEN.matchEntire(fragment)?.groupValues?.get(1))
}

private val EXPIRY = DateTimeFormatter.ofPattern("HH:mm, dd/MM/yyyy")

fun formatInviteExpiry(iso: String, zone: ZoneId): String? = toInstantOrNull(iso)?.atZone(zone)?.let(EXPIRY::format)

/** Token sai, hết hạn, đã dùng, bị thu hồi (410) hoặc sai định dạng (422): xin link mới, thử lại vô ích. */
fun ApiError.inviteUnusable() = this is ApiError.Http && (httpStatus == 410 || code == ApiError.VALIDATION_FAILED)

/** Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → thẻ lời mời ([InviteFlow]). */
sealed interface InviteInput {
    data class Code(val code: String) : InviteInput

    data class Token(val token: String) : InviteInput
}

/** Crockford base32 theo `RedeemInviteCodeRequest.code`: server tự đổi `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`. */
private val CODE = Regex("^[0-9A-TV-Z]{8}(?:[0-9A-TV-Z]{2})?$")

/** Server đang phát mã 8 ký tự, sẽ đổi sang 10. */
private val CODE_LENGTHS = setOf(8, 10)

/** Token base64url trong link `https://dayhoc.app/i/#t=<token>` (link cũ thiếu `/` cuối), ở bất kỳ đâu trong chữ dán vào. */
private val LINK_TOKEN = Regex("#(?:[^&\\s]*&)*t=([A-Za-z0-9_-]{1,128})")

/** Một mã 8 hoặc 10 ký tự đứng riêng trong câu; biên là chữ/số Unicode để không cắt giữa chữ có dấu. */
private val LONE_CODE = Regex("(?<![\\p{L}\\p{N}])[0-9A-TV-Za-tv-z]{8}(?:[0-9A-TV-Za-tv-z]{2})?(?![\\p{L}\\p{N}])")

private val SEPARATOR = Regex("[\\s\\p{Z}-]+")

/** Nhóm 1–2 ký tự ngay sau mã đứng riêng: có thể là phần cuối của mã 10 ký tự. */
private val SHORT_TAIL = Regex("[\\s\\p{Z}-]+[0-9A-Za-z]{1,2}(?![\\p{L}\\p{N}])")

/**
 * Đọc ô nhập, kể cả khi dán nguyên tin nhắn mời của giáo viên ("…: https://dayhoc.app/i/#t=… Hoặc nhập mã 7K3QZ9XM …"):
 * có link thì lấy token (link thắng); không thì cả ô là mã viết liền hay chia nhóm ("7k3q-z9xm", "7K3QZ9XM 4W");
 * không thì tìm đúng một mã đứng riêng trong câu. Không đoán khi mã đứng riêng còn một nhóm ngắn theo sau. `null` = không đọc được: báo sai định dạng, không gọi server.
 */
fun parseInviteInput(raw: String): InviteInput? {
    LINK_TOKEN.find(raw)?.let { return InviteInput.Token(it.groupValues[1]) }
    if (!startsWithWord(raw) && CODE.matches(joined(raw))) return InviteInput.Code(joined(raw))
    val lone = LONE_CODE.findAll(raw).singleOrNull()?.takeIf { SHORT_TAIL.matchAt(raw, it.range.last + 1) == null }
    return lone?.let { InviteInput.Code(it.value.uppercase()) }
}

private fun joined(raw: String) = raw.replace(SEPARATOR, "").uppercase()

/** Nhóm đầu 1–2 ký tự và ngắn hơn nhóm sau là chữ ("Ma 7K3Q-Z9XM"), không phải đầu mã. */
private fun startsWithWord(raw: String): Boolean {
    val (first, second) = raw.split(SEPARATOR).filter { it.isNotEmpty() }.takeIf { it.size > 1 } ?: return false
    return first.length <= 2 && first.length < second.length
}

/**
 * Nút "Tiếp tục": gõ mã thì phải đủ 8 hoặc 10 ký tự. Đủ dài mà sai ký tự, hoặc không phải mã (link, tin nhắn) thì vẫn bấm được để đọc lỗi.
 * Ô không cắt ở 10 ký tự vì cũng nhận link và tin nhắn.
 */
fun canSubmitInvite(raw: String): Boolean {
    val code = joined(raw)
    return code.length in CODE_LENGTHS || code.any { !it.isLetterOrDigit() } || parseInviteInput(raw) != null
}

/** Lỗi nhập mã ở P05a. */
enum class InviteError {
    /** Ô nhập không phải mã 8 hoặc 10 ký tự hay link mời. */
    Format,

    /** 410 `INVITE_INVALID` (B28): sai, hết hạn, đã dùng, bị thu hồi. */
    Invalid,
    Network,
    Generic,
}

/** "mm:ss" còn lại của khóa B29. */
fun formatCountdown(seconds: Long): String = "%02d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
