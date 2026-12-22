package vn.dayhoc.app.parent

/** Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → `accept` bằng token. */
sealed interface InviteInput {
    data class Code(val code: String) : InviteInput

    data class Token(val token: String) : InviteInput
}

/** Crockford base32 theo `RedeemInviteCodeRequest.code`: server tự đổi `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`. */
private val CODE = Regex("^[0-9A-TV-Z]{8}$")

/** Token base64url trong link `https://dayhoc.app/i#t=<token>`, ở bất kỳ đâu trong chữ dán vào. */
private val LINK_TOKEN = Regex("#(?:[^&\\s]*&)*t=([A-Za-z0-9_-]{1,128})")

/** Một mã 8 ký tự đứng riêng trong câu; biên là chữ/số Unicode để không cắt giữa chữ có dấu. */
private val LONE_CODE = Regex("(?<![\\p{L}\\p{N}])[0-9A-TV-Za-tv-z]{8}(?![\\p{L}\\p{N}])")

/**
 * Đọc ô nhập, kể cả khi dán nguyên tin nhắn mời của giáo viên ("…: https://dayhoc.app/i#t=… Hoặc nhập mã 7K3QZ9XM …"):
 * có link thì lấy token (link thắng); không thì cả ô là mã ("7k3q-z9xm" → "7K3QZ9XM", bỏ khoảng trắng và gạch);
 * không thì tìm đúng một mã đứng riêng trong câu. `null` = không đọc được: báo sai định dạng, không gọi server.
 */
fun parseInviteInput(raw: String): InviteInput? {
    LINK_TOKEN.find(raw)?.let { return InviteInput.Token(it.groupValues[1]) }
    val code = raw.filterNot { it.isWhitespace() || it == '-' }.uppercase()
    if (CODE.matches(code)) return InviteInput.Code(code)
    return LONE_CODE.findAll(raw).singleOrNull()?.value?.uppercase()?.let(InviteInput::Code)
}

/** Lỗi nhập mã ở P05a. */
enum class InviteError {
    /** Ô nhập không phải mã 8 ký tự hay link mời. */
    Format,

    /** 410 `INVITE_INVALID` (B28): sai, hết hạn, đã dùng, bị thu hồi. */
    Invalid,
    Network,
    Generic,
}

/** "mm:ss" còn lại của khóa B29. */
fun formatCountdown(seconds: Long): String = "%02d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
