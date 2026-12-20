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

func feeSummary(_ d: ClassEditDTO) -> FeeSummary? { feeSummary(type: d.feeType, amount: d.feeAmount, rules: d.feeRules) }

func feeSummary(type: String?, amount: Int?, rules: FeeRulesDTO?) -> FeeSummary? {
    guard let type, let amount else { return nil }
    let r = rules ?? FeeRulesDTO()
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
func feeLine(_ d: ClassEditDTO, withType: Bool) -> String { feeLine(feeSummary(d), withType: withType) }

func feeLine(_ f: FeeSummary?, withType: Bool) -> String {
    guard let f else { return String(localized: "classDetail.feeNone") }
    let amount = formatVnd(f.amount)
    let fee: String
    switch f.type {
    case FeeTypes.monthly:
        fee = String(localized: "classDetail.feeMonthly \(amount)")
    case FeeTypes.course:
        fee = String(localized: "classDetail.feeCourse \(amount) \(f.installments)")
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
    }
    return withType ? feeTypeName(f.type) + " · " + fee : fee
}

func feeTypeName(_ type: String) -> String {
    switch type {
    case FeeTypes.monthly: String(localized: "feeType.monthly")
    case FeeTypes.course: String(localized: "feeType.course")
    default: String(localized: "feeType.perSession")
    }
}

/// Dòng đầu sheet J06: "Theo buổi → Theo tháng" (cùng kiểu thì một tên) và "200.000 đ/buổi → 800.000 đ/tháng".
func feeChangeLines(_ c: FeeChangeDTO) -> (title: String, detail: String) {
    let a = feeSummary(type: c.before.feeType, amount: c.before.feeAmount, rules: c.before.feeRules)
    let b = feeSummary(type: c.after.feeType, amount: c.after.feeAmount, rules: c.after.feeRules)
    var names: [String] = []
    for f in [a, b].compactMap({ $0 }) where !names.contains(feeTypeName(f.type)) { names.append(feeTypeName(f.type)) }
    let title = names.isEmpty ? String(localized: "classDetail.feeNone") : names.joined(separator: " → ")
    return (title, feeLine(a, withType: false) + " → " + feeLine(b, withType: false))
}

/// Kỳ thu `2027-01` → "01/2027"; `monthsBack` = 1 cho kỳ trước ("Hóa đơn 12/2026 giữ mức cũ"). Sai định dạng thì trả nguyên.
func periodLabel(_ period: String, monthsBack: Int = 0) -> String {
    let p = period.split(separator: "-", omittingEmptySubsequences: false)
    guard p.count == 2, p[0].count == 4, p[1].count == 2, let y = Int(p[0]), let m = Int(p[1]), (1...12).contains(m) else { return period }
    let n = y * 12 + (m - 1) - monthsBack
    return String(format: "%02d/%04d", n % 12 + 1, n / 12)
}

/// "T4 16/12" cho dòng "Áp dụng từ …" của sheet J04; ngày sai định dạng thì `nil`.
func impactDayLabel(_ iso: String) -> String? {
    guard let date = parseIsoDate(iso) else { return nil }
    let c = Calendar(identifier: .gregorian).dateComponents([.day, .month], from: date)
    return "\(weekdays[isoWeekday(date) - 1]) " + String(format: "%02d/%02d", c.day ?? 0, c.month ?? 0)
}

/// Nút sửa, mời, thêm học sinh và công tắc cài đặt của lớp chỉ đọc bị khóa (D35, I22); lưu trữ vẫn được.
func editable(_ d: ClassEditDTO) -> Bool { !d.readOnly }

/// Sáu loại thông báo cho phụ huynh (US-6.2), theo thứ tự của Figma I18; `rawValue` là khóa của API.
/// shortcut: Figma đổi Bài tập thành "Bài chưa nộp · 1 giờ sau hạn nộp" nhưng backend chưa có thông báo đó; giữ tên và nghĩa
/// "Bài tập" (bài mới, sắp hết hạn) tới khi backend gửi nhắc bài chưa nộp.
enum ParentNotice: String, CaseIterable, CodingKey, Identifiable, Sendable {
    case absence, grade, homework, invoice, dunning, schedule
    var id: String { rawValue }
    var titleResource: LocalizedStringResource { LocalizedStringResource(stringLiteral: "notice.\(rawValue)") }
    var subtitle: LocalizedStringResource { LocalizedStringResource(stringLiteral: "notice.\(rawValue).sub") }
}

/// Dòng tóm tắt "Thông báo cho phụ huynh" ở tab Cài đặt (Figma I17): "5/6 loại đang bật · đã tắt: Bài tập".
/// Bật hết: "Đang bật cả 6 loại"; tắt hết: "Đã tắt cả 6 loại".
func noticeSummary(_ s: NotificationSettingsDTO) -> String {
    let all = ParentNotice.allCases
    let off = all.filter { !s[$0] }
    switch off.count {
    case 0: return String(localized: "classSettings.notifyAllOn \(all.count)")
    case all.count: return String(localized: "classSettings.notifyAllOff \(all.count)")
    default:
        let names = off.map { String(localized: $0.titleResource) }.joined(separator: ", ")
        return String(localized: "classSettings.notifySummary \(all.count - off.count) \(all.count) \(names)")
    }
}

/// Tắt thông báo hóa đơn mới phải xác nhận (Figma I19): phụ huynh dễ đóng trễ. Bật, hay loại khác, đổi ngay.
func confirmsNotice(_ n: ParentNotice, _ on: Bool) -> Bool { n == .invoice && !on }

/// PATCH chỉ gửi khóa đổi, server gộp với giá trị đã lưu.
func noticeBody(_ n: ParentNotice, _ on: Bool) -> JSONBody {
    JSONBody(["notificationSettings": .object([n.rawValue: .bool(on)])])
}

func reminderBody(_ minutes: Int?) -> JSONBody { JSONBody(["reminderMinutes": minutes.map(JSONValue.int) ?? .null]) }

func weeklyDigestBody(_ on: Bool) -> JSONBody { JSONBody(["weeklyDigest": .bool(on)]) }
