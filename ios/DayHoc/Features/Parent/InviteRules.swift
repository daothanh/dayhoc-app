import Foundation

/// Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → `accept` bằng token.
enum InviteInput: Equatable, Sendable {
    case code(String)
    case token(String)
}

/// Đọc ô nhập, kể cả khi dán nguyên tin nhắn mời của giáo viên ("…: https://dayhoc.app/i#t=… Hoặc nhập mã 7K3QZ9XM …"):
/// có link thì lấy token (link thắng); không thì cả ô là mã ("7k3q-z9xm" → "7K3QZ9XM", bỏ khoảng trắng và gạch);
/// không thì tìm đúng một mã đứng riêng trong câu. Mã theo `RedeemInviteCodeRequest.code`: Crockford base32, server tự đổi
/// `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`. `nil` = không đọc được: báo sai định dạng, không gọi server.
/// Cùng ca với `parseInviteInput` bên Android.
func parseInviteInput(_ raw: String) -> InviteInput? {
    if let m = raw.firstMatch(of: /#(?:[^&\s]*&)*t=([A-Za-z0-9_\-]{1,128})/) { return .token(String(m.1)) }
    let code = raw.filter { !$0.isWhitespace && $0 != "-" }.uppercased()
    if code.wholeMatch(of: /[0-9A-TV-Z]{8}/) != nil { return .code(code) }
    // Biên là chữ/số Unicode (không cắt giữa chữ có dấu); Swift Regex không có lookbehind nên biên trái là đầu chuỗi hoặc một ký tự khác.
    let lone = raw.matches(of: /(?:^|[^\p{L}\p{N}])([0-9A-TV-Za-tv-z]{8})(?![\p{L}\p{N}])/)
    return lone.count == 1 ? .code(String(lone[0].1).uppercased()) : nil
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
