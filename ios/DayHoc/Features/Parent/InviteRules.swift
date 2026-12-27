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
/// có link thì lấy token (link thắng); không thì cả ô là mã viết liền hay chia nhóm ("7k3q-z9xm", "7K3QZ9XM 4W");
/// không thì tìm đúng một mã đứng riêng trong câu. Không đoán khi mã đứng riêng còn một nhóm ngắn theo sau.
/// Mã theo `RedeemInviteCodeRequest.code`: Crockford base32 (8 hoặc 10 ký tự), server tự đổi `I`/`L` → `1`, `O` → `0`, chỉ cấm `U`.
/// `nil` = không đọc được: báo sai định dạng, không gọi server. Cùng ca với `parseInviteInput` bên Android.
func parseInviteInput(_ raw: String) -> InviteInput? {
    if let m = raw.firstMatch(of: /#(?:[^&\s]*&)*t=([A-Za-z0-9_\-]{1,128})/) { return .token(String(m.1)) }
    let code = joinedInvite(raw)
    if !startsWithWord(raw), code.wholeMatch(of: /[0-9A-TV-Z]{8}(?:[0-9A-TV-Z]{2})?/) != nil { return .code(code) }
    // Biên là chữ/số Unicode (không cắt giữa chữ có dấu); Swift Regex không có lookbehind nên biên trái là đầu chuỗi hoặc một ký tự khác.
    let lone = raw.matches(of: /(?:^|[^\p{L}\p{N}])([0-9A-TV-Za-tv-z]{8}(?:[0-9A-TV-Za-tv-z]{2})?)(?![\p{L}\p{N}])/)
    guard lone.count == 1 else { return nil }
    // Nhóm 1–2 ký tự ngay sau mã đứng riêng: có thể là phần cuối của mã 10 ký tự.
    if raw[lone[0].1.endIndex...].prefixMatch(of: /[\s\p{Z}\-]+[0-9A-Za-z]{1,2}(?![\p{L}\p{N}])/) != nil { return nil }
    return .code(String(lone[0].1).uppercased())
}

private func joinedInvite(_ raw: String) -> String {
    raw.replacing(/[\s\p{Z}\-]+/, with: "").uppercased()
}

/// Nhóm đầu 1–2 ký tự và ngắn hơn nhóm sau là chữ ("Ma 7K3Q-Z9XM"), không phải đầu mã.
private func startsWithWord(_ raw: String) -> Bool {
    let parts = raw.split(separator: /[\s\p{Z}\-]+/).filter { !$0.isEmpty }
    guard parts.count > 1 else { return false }
    return parts[0].count <= 2 && parts[0].count < parts[1].count
}

/// Nút "Tiếp tục": gõ mã thì phải đủ 8 hoặc 10 ký tự. Đủ dài mà sai ký tự, hoặc không phải mã (link, tin nhắn) thì vẫn bấm được để đọc lỗi.
/// Ô không cắt ở 10 ký tự vì cũng nhận link và tin nhắn.
func canSubmitInvite(_ raw: String) -> Bool {
    let code = joinedInvite(raw)
    return code.count == 8 || code.count == 10 || code.contains { !$0.isLetter && !$0.isNumber } || parseInviteInput(raw) != nil
}

/// Lỗi nhập mã ở P05a.
enum InviteError: Equatable {
    /// Ô nhập không phải mã 8 hoặc 10 ký tự hay link mời.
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
