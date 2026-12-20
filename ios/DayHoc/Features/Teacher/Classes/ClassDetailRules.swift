import Foundation

/// Trạng thái mời phụ huynh của một học sinh (gộp theo các phụ huynh, US-1.6 AC4).
enum InviteState: Equatable, Sendable { case notInvited, invited, activated, expired }

func inviteState(_ wire: String) -> InviteState {
    switch wire {
    case "activated": .activated
    case "invited": .invited
    case "expired": .expired
    default: .notInvited
    }
}

/// Việc nút "Mời"/"Gửi lại" phải làm với học sinh này.
enum InviteAction: Equatable, Sendable {
    case create(guardianId: String)
    case resend(inviteId: String)
    /// Học sinh chưa có phụ huynh: chưa mời được.
    case noGuardian
}

/// Một dòng học sinh của [T06] (tên khác `StudentRow` riêng của điểm danh) (Figma D07, I16). Cùng ca kiểm thử với `ClassDetailRulesTest` bên Android.
struct RosterRow: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let state: InviteState
    let paused: Bool
    let customFee: Bool
    /// Đã mời: số ngày từ lúc tạo lời mời (= hạn − 7 ngày); 0 = trong 24 giờ qua.
    let invitedDaysAgo: Int?
    let action: InviteAction?
}

/// Lời mời sống 7 ngày (server): ngày tạo = hạn − 7 ngày, roster không trả ngày tạo.
private let inviteDays = 7

private func parseInviteExpiry(_ text: String) -> Date? {
    let plain = ISO8601DateFormatter()
    let fractional = ISO8601DateFormatter()
    fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return plain.date(from: text) ?? fractional.date(from: text)
}

func toStudentRow(_ d: RosterItemDTO, now: Date) -> RosterRow {
    let state = inviteState(d.inviteStatus)
    let expiry = d.guardians.filter { $0.inviteStatus == "invited" }
        .compactMap { g in g.latestInvite.flatMap { parseInviteExpiry($0.expiresAt) } }
        .max()
    let daysAgo = expiry.map { exp in
        let created = exp.addingTimeInterval(-Double(inviteDays) * 86_400)
        return min(max(Int(now.timeIntervalSince(created) / 86_400), 0), inviteDays)
    }
    // Nút chỉ hiện khi chưa ai kích hoạt và không còn lời mời hiệu lực: ưu tiên gửi lại link hết hạn, rồi mời người chưa mời.
    let action: InviteAction? = switch state {
    case .expired, .notInvited:
        if let invite = d.guardians.first(where: { $0.inviteStatus == "expired" && $0.latestInvite != nil })?.latestInvite {
            .resend(inviteId: invite.id)
        } else if let g = d.guardians.first(where: { $0.inviteStatus == "not_invited" }) {
            .create(guardianId: g.id)
        } else {
            .noGuardian
        }
    default: nil
    }
    return RosterRow(
        id: d.studentId, name: d.fullName, state: state, paused: d.studentStatus == "paused", customFee: d.customFee,
        invitedDaysAgo: daysAgo, action: action
    )
}

/// Bỏ dấu, chữ thường: "Nguyễn" khớp "nguyen".
func fold(_ s: String) -> String {
    s.replacingOccurrences(of: "đ", with: "d").replacingOccurrences(of: "Đ", with: "D")
        .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil)
        .lowercased()
}

/// Lọc theo ô tìm và chip "PH chưa kích hoạt".
func filterRows(_ rows: [RosterRow], query: String, notActivatedOnly: Bool) -> [RosterRow] {
    let q = fold(query.trimmingCharacters(in: .whitespaces))
    return rows.filter { (!notActivatedOnly || $0.state != .activated) && (q.isEmpty || fold($0.name).contains(q)) }
}

/// Học phí trên thẻ tóm tắt; lớp chưa có học phí thì `nil`.
struct FeeSummary: Equatable {
    let type: String
    let amount: Int
    let excused: Bool
    let unexcused: Bool
    let installments: Int
}

func feeSummary(_ d: ClassEditDTO) -> FeeSummary? {
    guard let type = d.feeType, let amount = d.feeAmount else { return nil }
    let r = d.feeRules ?? FeeRulesDTO()
    return FeeSummary(type: type, amount: amount, excused: r.chargeExcused, unexcused: r.chargeUnexcused, installments: type == FeeTypes.course ? r.installments : 1)
}

/// "Toán · Khối 9 · Tại chỗ" (App Bar D07); `withCapacity` thêm "· tối đa 20 HS" cho dòng Thông tin lớp ở tab Cài đặt (I17).
func infoLine(_ d: ClassEditDTO, withCapacity: Bool) -> String {
    let mode = d.mode == "online" ? String(localized: "classes.mode.online") : String(localized: "classes.mode.offline")
    let info = String(localized: "classes.info \(d.subject) \(d.grade) \(mode)")
    guard withCapacity, let cap = d.capacity else { return info }
    return info + " · " + String(localized: "classSettings.capacityMax \(cap)")
}

/// "200.000 đ/buổi · tính tiền cả buổi vắng" (thẻ tóm tắt D07); `withType` thêm kiểu thu ở đầu ("Theo buổi · …")
/// cho dòng Học phí ở tab Cài đặt (I17). Lớp chưa có học phí: "Chưa đặt học phí".
func feeLine(_ d: ClassEditDTO, withType: Bool) -> String {
    guard let f = feeSummary(d) else { return String(localized: "classDetail.feeNone") }
    let amount = formatVnd(f.amount)
    let fee: String
    let type: String
    switch f.type {
    case FeeTypes.monthly:
        fee = String(localized: "classDetail.feeMonthly \(amount)")
        type = String(localized: "feeType.monthly")
    case FeeTypes.course:
        fee = String(localized: "classDetail.feeCourse \(amount) \(f.installments)")
        type = String(localized: "feeType.course")
    default:
        let rule: String = if f.excused && f.unexcused {
            String(localized: "classDetail.ruleAll")
        } else if f.excused {
            String(localized: "classDetail.ruleExcused")
        } else if f.unexcused {
            String(localized: "classDetail.ruleUnexcused")
        } else {
            String(localized: "classDetail.ruleNone")
        }
        fee = String(localized: "classDetail.feePerSession \(amount)") + " · " + rule
        type = String(localized: "feeType.perSession")
    }
    return withType ? type + " · " + fee : fee
}

/// Sáu loại thông báo cho phụ huynh của tab Cài đặt (US-6.2), theo thứ tự hiển thị; `rawValue` là khóa của API.
enum ParentNotice: String, CaseIterable, CodingKey, Identifiable, Sendable {
    case absence, schedule, homework, grade, invoice, dunning
    var id: String { rawValue }
}

/// PATCH chỉ gửi khóa đổi, server gộp với giá trị đã lưu.
func noticeBody(_ n: ParentNotice, _ on: Bool) -> JSONBody {
    JSONBody(["notificationSettings": .object([n.rawValue: .bool(on)])])
}

func reminderBody(_ minutes: Int?) -> JSONBody { JSONBody(["reminderMinutes": minutes.map(JSONValue.int) ?? .null]) }

func weeklyDigestBody(_ on: Bool) -> JSONBody { JSONBody(["weeklyDigest": .bool(on)]) }
