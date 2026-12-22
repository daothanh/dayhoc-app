package vn.dayhoc.app.parent

/** Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → `accept` bằng token. */
sealed interface InviteInput {
    data class Code(val code: String) : InviteInput

    data class Token(val token: String) : InviteInput
}

/** Crockford base32 theo `RedeemInviteCodeRequest.code`: server tự đổi `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`. */
private val CODE = Regex("^[0-9A-TV-Z]{8}$")

/**
 * Link `https://dayhoc.app/i#t=<token>`: token nằm ở fragment. Mã: bỏ khoảng trắng và gạch, viết hoa ("7k3q-z9xm" → "7K3QZ9XM").
 * `null` = không phải mã cũng không phải link có `t=`: báo sai định dạng, không gọi server.
 */
fun parseInviteInput(raw: String): InviteInput? {
    val text = raw.trim()
    if (text.contains('#') || text.contains("://")) {
        val token = text.substringAfter('#', "").split('&').firstOrNull { it.startsWith("t=") }?.removePrefix("t=")
        return token?.takeIf { it.length in 1..128 }?.let(InviteInput::Token)
    }
    val code = text.filterNot { it.isWhitespace() || it == '-' }.uppercase()
    return if (CODE.matches(code)) InviteInput.Code(code) else null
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
