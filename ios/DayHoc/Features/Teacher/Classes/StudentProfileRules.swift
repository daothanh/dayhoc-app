import Foundation

// [T07] Quy tắc của hồ sơ học sinh. Cùng ca kiểm thử với `StudentProfileRulesTest` bên Android.

/// Nhãn trạng thái học; khớp enum backend `active` | `paused` | `left`.
func studentStatusText(_ wire: String) -> String {
    switch wire {
    case "paused": String(localized: "studentProfile.statusPaused")
    case "left": String(localized: "studentProfile.statusLeft")
    default: String(localized: "studentProfile.statusActive")
    }
}

/// Quan hệ của phụ huynh; khớp enum backend `father` | `mother` | `guardian`.
func guardianRelationText(_ relation: String) -> String {
    switch relation {
    case "father": String(localized: "studentProfile.relationFather")
    case "mother": String(localized: "studentProfile.relationMother")
    default: String(localized: "studentProfile.relationGuardian")
    }
}

/// Việc nút "Mời"/"Gửi lại" phải làm với một phụ huynh; `nil` = đã kích hoạt (hoặc thiếu lời mời), không có nút.
func inviteActionFor(_ g: GuardianDTO) -> InviteAction? {
    switch g.inviteStatus {
    case "not_invited": .create(guardianId: g.id)
    // Đã mời hoặc hết hạn: gửi lại bằng lời mời gần nhất (server cấp link, mã mới).
    case "invited", "expired": g.latestInvite.map { .resend(inviteId: $0.id) }
    default: nil
    }
}

/// Số ngày từ lúc mời; `nil` = phụ huynh không có lời mời.
func invitedDaysAgo(_ g: GuardianDTO, now: Date) -> Int? {
    g.latestInvite.flatMap { parseInstant($0.expiresAt) }.map { daysSinceInvite(expiry: $0, now: now) }
}

/// Học phí hiển thị của một ghi danh: `overridden` = mức riêng, ngược lại mức của lớp.
struct FeeLine: Equatable {
    let amount: Int
    let feeType: String
    let overridden: Bool
}

/// Mức riêng ghi đè mức lớp; chưa đặt gì thì `nil`.
func feeLine(_ e: StudentProfileEnrollmentDTO) -> FeeLine? {
    let type = e.feeType ?? FeeTypes.perSession
    if let o = e.feeOverrideAmount { return FeeLine(amount: o, feeType: type, overridden: true) }
    if let c = e.classFeeAmount { return FeeLine(amount: c, feeType: type, overridden: false) }
    return nil
}

/// Đơn vị của mức học phí theo cách thu; mặc định theo buổi khi chưa rõ.
func feeUnitText(_ feeType: String) -> String {
    switch feeType {
    case FeeTypes.monthly: String(localized: "studentProfile.feeUnitMonthly")
    case FeeTypes.course: String(localized: "studentProfile.feeUnitCourse")
    default: String(localized: "studentProfile.feeUnitPerSession")
    }
}

/// Ngày dd/MM/yyyy; nhận cả chuỗi ngày học (`2026-12-01`) lẫn thời điểm ISO (server trả UTC `…Z`: đổi sang `zone`
/// trước, kẻo 01:30 sáng giờ VN hiện thành hôm trước); sai định dạng thì giữ nguyên.
func formatDay(_ iso: String, zone: TimeZone = .current) -> String {
    let posix = Locale(identifier: "en_US_POSIX")
    let out = DateFormatter()
    out.locale = posix
    out.timeZone = zone
    out.dateFormat = "dd/MM/yyyy"
    if let d = parseInstant(iso) { return out.string(from: d) }
    let day = DateFormatter()
    day.locale = posix
    day.timeZone = zone
    day.dateFormat = "yyyy-MM-dd"
    return day.date(from: iso).map(out.string) ?? iso
}
