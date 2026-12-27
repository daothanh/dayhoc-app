import Foundation

/// Link mời mở app. `token` `nil` = đúng link mời của DayHoc nhưng mất hoặc hỏng mã.
struct InviteLink: Equatable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let token: String?

    /// Mã là bí mật: không in ra.
    var description: String { "InviteLink" }
    var debugDescription: String { description }
}

/// Chỉ nhận `https://dayhoc.app/i/`, khớp cả chuỗi; `nil` = không phải link mời, bỏ qua.
/// Nơi khác có thể gửi link dài tùy ý: quá 2048 ký tự thì bỏ trước khi chạy regex.
func parseInviteLink(_ link: String?) -> InviteLink? {
    guard let link, link.utf16.count <= 2048,
          let match = link.wholeMatch(of: /https:\/\/dayhoc\.app\/i\/(?:\?[^#]*)?(?:#(.*))?/) else { return nil }
    let token = match.1?.wholeMatch(of: /(?:.*&)?t=([A-Za-z0-9_\-]{1,128})(?:&.*)?/)?.1
    return InviteLink(token: token.map(String.init))
}

/// "17:30, 16/11/2026"; ngày sai định dạng thì `nil`.
func formatInviteExpiry(_ iso: String, _ timeZone: TimeZone) -> String? {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = timeZone
    f.dateFormat = "HH:mm, dd/MM/yyyy"
    return isoDate(iso).map(f.string)
}

extension APIError {
    /// Token sai, hết hạn, đã dùng, bị thu hồi (410) hoặc sai định dạng (422): xin link mới, thử lại vô ích.
    var inviteUnusable: Bool { status == 410 || code == "VALIDATION_FAILED" }
}

/// Ô "Dán link hoặc nhập mã mời" (P05a) đã đọc: mã ngắn → `redeem-code`, link → thẻ lời mời (`InviteFlow`).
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
