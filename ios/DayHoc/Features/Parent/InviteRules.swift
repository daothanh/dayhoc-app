import Foundation

/// Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → `accept` bằng token.
enum InviteInput: Equatable, Sendable {
    case code(String)
    case token(String)
}

/// Link `https://dayhoc.app/i#t=<token>`: token nằm ở fragment. Mã: bỏ khoảng trắng và gạch, viết hoa ("7k3q-z9xm" → "7K3QZ9XM").
/// Mã theo `RedeemInviteCodeRequest.code`: Crockford base32, server tự đổi `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`.
/// `nil` = không phải mã cũng không phải link có `t=`: báo sai định dạng, không gọi server. Cùng ca với `parseInviteInput` bên Android.
func parseInviteInput(_ raw: String) -> InviteInput? {
    let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    if text.contains("#") || text.contains("://") {
        guard let hash = text.firstIndex(of: "#") else { return nil }
        let token = text[text.index(after: hash)...].split(separator: "&").first { $0.hasPrefix("t=") }?.dropFirst(2)
        guard let token, (1...128).contains(token.count) else { return nil }
        return .token(String(token))
    }
    let code = text.filter { !$0.isWhitespace && $0 != "-" }.uppercased()
    return code.wholeMatch(of: /[0-9A-TV-Z]{8}/) != nil ? .code(code) : nil
}

/// Lỗi nhập mã ở P05a.
enum InviteError: Equatable {
    /// Ô nhập không phải mã 8 ký tự hay link mời.
    case format
    /// 410 `INVITE_INVALID` (B28): sai, hết hạn, đã dùng, bị thu hồi.
    case invalid
    case network
    case generic
}

/// "mm:ss" còn lại của khóa B29.
func formatCountdown(_ seconds: Int) -> String {
    let s = max(seconds, 0)
    return String(format: "%02d:%02d", s / 60, s % 60)
}
