import Foundation

/// Một dòng thông báo đã dựng chữ để hiển thị (Figma A33).
struct NotificationItem: Identifiable, Equatable, Sendable {
    let id: String
    let title: String
    let subtitle: String
    /// Họ tên học sinh nếu có (avatar lấy chữ tắt), không thì `nil` → "DH".
    let studentName: String?
    let createdAt: Date
    var read: Bool
    /// Hóa đơn liên quan (invoice_issued, payment_recorded, payment_reminder, payment_claim_rejected): chạm dòng mở P03.
    var invoiceId: String?
    /// Chỉ `payment_claim_created`: giáo viên chạm dòng thì mở T11c.
    var claim: ClaimTarget?
    /// Thông báo về con hoặc lịch lớp (phụ huynh): chạm dòng mở tab Con đúng em, đúng tuần.
    var child: ChildTarget?
    /// Chạm dòng mở màn Gói (subscription_expiring, subscription_activated).
    var plan = false
    /// `tax_threshold_alert` (giáo viên): năm của thông báo đã mở màn Tuân thủ & thuế.
    var tax: Int?
    /// Chạm dòng mở T04 đúng buổi (student_absence_reported, session_reminder).
    var attendance: String?
    /// Chạm dòng mở kỳ học phí (billing_ready); `periodId` `nil` = kỳ mới nhất.
    var period: PeriodTarget?

    /// Tên đưa vào `DhAvatar`; thông báo hệ thống dùng "Day Hoc" để ra chữ tắt "DH".
    var avatarName: String { studentName ?? "Day Hoc" }
    var avatarText: String { initialsOf(avatarName) }
}

struct ClaimTarget: Equatable, Sendable {
    let claimId: String
    let invoiceId: String
}

/// Màn kỳ học phí mở khi chạm thông báo `billing_ready`; `periodId` `nil` = kỳ mới nhất.
struct PeriodTarget: Equatable, Sendable {
    let periodId: String?
}

/// `studentIds` rỗng = server không nói em nào: giữ em đang chọn. `name` chỉ để báo khi không còn xem được.
/// `day` (`YYYY-MM-DD`) = ngày của buổi đổi lịch: mở tuần có ngày này; `nil` = tuần này.
struct ChildTarget: Equatable, Sendable {
    let studentIds: [String]
    let name: String?
    var day: String?
    /// Mở tiếp điểm của em ở lớp đó.
    var grade: GradeRef?
}

/// Đầu điểm của tin "có điểm mới"; `itemId` `nil` = chỉ biết lớp.
struct GradeRef: Hashable, Sendable {
    let classId: String
    let className: String
    let itemId: String?
}

private extension Dictionary where Key == String, Value == PayloadValue {
    func string(_ key: String) -> String? {
        if case .string(let s) = self[key] { return s.isEmpty ? nil : s }
        return nil
    }

    func strings(_ key: String) -> [String] {
        guard case .array(let list) = self[key] else { return [] }
        return list.compactMap { if case .string(let s) = $0, !s.isEmpty { s } else { nil } }
    }

    func int(_ key: String) -> Int? {
        if case .number(let n) = self[key] { return Int(n) }
        return nil
    }
}

private func reasonLabel(_ reason: String?) -> String? {
    switch reason {
    case "sick": String(localized: "attendance.reason.sick")
    case "family": String(localized: "attendance.reason.family")
    case "other": String(localized: "attendance.reason.other")
    default: nil
    }
}

/// Dựng chữ cho một thông báo của vai trò đang mở (server chỉ trả loại của vai trò đó nên mọi vai trò dùng chung).
/// Loại lạ hoặc thiếu trường bắt buộc → `nil` (bỏ qua, không báo lỗi).
func notificationItem(_ dto: NotificationDTO, timeZone tz: TimeZone) -> NotificationItem? {
    guard let created = parseInstant(dto.createdAt) else { return nil }
    let p = dto.payload
    let time = formatTime(created, tz)
    var title: String
    var subtitle = time
    var student: String?
    var claim: ClaimTarget?
    var child: ChildTarget?
    var plan = false
    var tax: Int?
    var attendance: String?
    var period: PeriodTarget?

    func childTarget(day: String? = nil, grade: GradeRef? = nil) -> ChildTarget {
        ChildTarget(studentIds: p.string("studentId").map { [$0] } ?? p.strings("studentIds"), name: p.string("studentName"), day: day, grade: grade)
    }

    /// Ngày theo giờ của lớp (độ lệch server gửi), như server chia tuần; không theo múi giờ máy.
    func sessionDate() -> String? {
        guard let raw = p.string("sessionStartsAt"), parseInstant(raw) != nil,
              let match = raw.prefixMatch(of: /^(\d{4}-\d{2}-\d{2})[Tt ]/) else { return nil }
        return String(match.1)
    }

    switch dto.type {
    case "student_absence_reported":
        guard let name = p.string("studentName"), let at = p.string("sessionStartsAt").flatMap(parseInstant) else { return nil }
        student = name
        attendance = p.string("sessionId")
        title = String(localized: "notifications.absenceReported \(name) \(formatShortDay(at, tz))")
        let code = p.string("reason")
        if let reason = reasonLabel(code) {
            // Nhãn "Lý do cá nhân" đã có chữ "Lý do".
            subtitle = code == "sick" ? "\(reason) · \(time)" : String(localized: "notifications.reason \(reason) \(time)")
        }
    case "payment_claim_created":
        guard let claimId = p.string("claimId"), let invoiceId = p.string("invoiceId") else { return nil }
        claim = ClaimTarget(claimId: claimId, invoiceId: invoiceId)
        title = String(localized: "notifications.paymentClaim")
    case "session_reminder":
        guard let cls = p.string("className") else { return nil }
        attendance = p.string("sessionId")
        title = String(localized: "notifications.sessionReminder \(cls)")
        if let at = p.string("startsAt").flatMap(parseInstant) { subtitle = "\(formatShortDay(at, tz)) \(formatTime(at, tz))" }
    case "billing_ready":
        guard let month = p.string("periodMonth").flatMap(monthOf), let count = p.int("draftCount"),
              let total = p.int("draftTotalAmount") else { return nil }
        period = PeriodTarget(periodId: p.string("periodId"))
        title = String(localized: "notifications.billingReady \(month)")
        subtitle = String(localized: "notifications.billingDrafts \(count) \(formatVnd(total))")
    case "tax_threshold_alert":
        guard let year = p.int("fiscalYear"), let milestone = p.string("milestone") else { return nil }
        let million = milestone == "400m" ? 400 : milestone == "800m" ? 800 : nil
        guard let million else { return nil }
        tax = year
        title = String(localized: "notifications.taxThreshold \(String(year)) \(million)")
    case "subscription_expiring":
        guard let days = p.int("offsetDays") else { return nil }
        plan = true
        title = String(localized: "notifications.subscriptionExpiring \(days)")
    case "subscription_activated":
        plan = true
        title = String(localized: "notifications.subscriptionActivated")
    case "student_absent":
        guard let name = p.string("studentName"), let cls = p.string("className") else { return nil }
        student = name
        child = childTarget()
        title = String(localized: "notifications.studentAbsent \(name) \(cls)")
    case "student_absent_correction":
        guard let name = p.string("studentName") else { return nil }
        student = name
        child = childTarget()
        title = String(localized: "notifications.absentCorrection \(name)")
    case "schedule_changed":
        guard let cls = p.string("className") else { return nil }
        child = childTarget(day: sessionDate())
        title = String(localized: "notifications.scheduleChanged \(cls)")
        // Loại đổi lạ hoặc thiếu giờ buổi: chỉ hiện tiêu đề chung.
        if let at = p.string("sessionStartsAt").flatMap(parseInstant) {
            let when = "\(formatShortDay(at, tz)) \(formatTime(at, tz))"
            switch p.string("change") {
            case "cancelled": subtitle = String(localized: "notifications.scheduleCancelled \(when)")
            case "rescheduled": subtitle = String(localized: "notifications.scheduleRescheduled \(when)")
            case "makeup": subtitle = String(localized: "notifications.scheduleMakeup \(when)")
            default: break
            }
        }
    case "schedule_rules_changed":
        guard let cls = p.string("className"), let from = p.string("firstAffectedOn").flatMap(dayMonth) else { return nil }
        child = childTarget()
        title = String(localized: "notifications.scheduleRulesChanged \(cls) \(from)")
    case "grade_posted":
        guard let name = p.string("studentName"), let cls = p.string("className") else { return nil }
        student = name
        // Không biết em nào thì không được mở điểm của em đang chọn.
        let classId = p.string("studentId") == nil ? nil : p.string("classId")
        child = childTarget(grade: classId.map { GradeRef(classId: $0, className: cls, itemId: p.string("gradeItemId")) })
        title = String(localized: "notifications.gradePosted \(name) \(cls)")
        if let item = p.string("gradeItemName") { subtitle = "\(item) · \(time)" }
    case "invoice_issued":
        guard p.string("invoiceId") != nil, let name = p.string("studentName"), let month = p.string("periodMonth").flatMap(monthOf),
              let total = p.int("totalAmount"), let due = p.string("dueDate").flatMap(dayMonth) else { return nil }
        student = name
        title = String(localized: "notifications.invoiceIssued \(month) \(name)")
        subtitle = String(localized: "notifications.dueSub \(formatVnd(total)) \(due)")
    case "payment_recorded":
        guard p.string("invoiceId") != nil, let name = p.string("studentName"), let amount = p.int("amount") else { return nil }
        student = name
        title = String(localized: "notifications.paymentRecorded \(formatVnd(amount)) \(name)")
        // Thu đủ: "Đã thanh toán đủ"; thu một phần: số còn lại.
        switch p.string("status") {
        case "paid":
            subtitle = String(localized: "notifications.paymentPaid \(time)")
        case "partially_paid":
            guard let remaining = p.int("remainingAmount") else { return nil }
            subtitle = String(localized: "notifications.paymentRemaining \(formatVnd(remaining)) \(time)")
        default:
            return nil
        }
    case "payment_reminder":
        guard p.string("invoiceId") != nil, let name = p.string("studentName"), let remaining = p.int("remainingAmount"),
              let due = p.string("dueDate").flatMap(dayMonth) else { return nil }
        student = name
        title = String(localized: "notifications.paymentReminder \(name)")
        subtitle = String(localized: "notifications.remainingDueSub \(formatVnd(remaining)) \(due)")
    case "payment_claim_rejected":
        guard p.string("claimId") != nil, p.string("invoiceId") != nil else { return nil }
        title = String(localized: "notifications.claimRejected")
        // Lý do giáo viên nhập (chuỗi tự do), hiện nguyên văn.
        if let reason = p.string("reason") { subtitle = String(localized: "notifications.reason \(reason) \(time)") }
    default:
        return nil
    }
    // `payment_claim_created` (giáo viên) cũng có `invoiceId`, mở lần báo qua `claim`.
    let invoiceTypes: Set = ["invoice_issued", "payment_recorded", "payment_reminder", "payment_claim_rejected"]
    return NotificationItem(
        id: dto.id, title: title, subtitle: subtitle, studentName: student, createdAt: created, read: dto.readAt != nil,
        invoiceId: invoiceTypes.contains(dto.type) ? p.string("invoiceId") : nil, claim: claim, child: child, plan: plan, tax: tax,
        attendance: attendance, period: period
    )
}

/// "2026-11-20" → "20/11"; ngày hỏng → `nil`.
private func dayMonth(_ date: String) -> String? { dayParts(date).map { "\($0[2])/\($0[1])" } }

private let teacherTypes: Set = [
    "student_absence_reported", "payment_claim_created", "billing_ready", "tax_threshold_alert", "subscription_expiring", "subscription_activated",
    // Cũng gửi cho học sinh: khi có không gian học sinh thì phải biết push thuộc vai trò nào.
    "session_reminder",
]
private let parentTypes: Set = [
    "student_absent", "student_absent_correction", "schedule_changed", "schedule_rules_changed",
    "invoice_issued", "payment_recorded", "payment_reminder", "payment_claim_rejected",
    // 4C gửi cả cho học sinh: khi đó phải đọc `role` trong push.
    "grade_posted",
]

/// Vai trò nhận loại thông báo (`Roles.*`); loại lạ hoặc thiếu → `nil` (không đoán).
func notificationRole(_ type: String?) -> String? {
    guard let type else { return nil }
    if teacherTypes.contains(type) { return Roles.teacher }
    return parentTypes.contains(type) ? Roles.parent : nil
}

/// "2026-11-01" → 11.
private func monthOf(_ date: String) -> Int? {
    let parts = date.split(separator: "-")
    return parts.count == 3 ? Int(parts[1]) : nil
}

enum NotificationDayLabel: Hashable, Sendable {
    case today, yesterday
    /// `dd/MM/yyyy`.
    case date(String)
}

struct NotificationDay: Equatable, Sendable {
    let label: NotificationDayLabel
    let items: [NotificationItem]
}

/// Gom các dòng liên tiếp cùng ngày (theo múi giờ máy); danh sách vào đã xếp mới nhất trước.
func groupByDay(_ items: [NotificationItem], now: Date, timeZone tz: TimeZone) -> [NotificationDay] {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    let today = dayString(now, tz)
    let yesterday = cal.date(byAdding: .day, value: -1, to: now).map { dayString($0, tz) }
    var days: [(key: String, items: [NotificationItem])] = []
    for item in items {
        let key = dayString(item.createdAt, tz)
        if days.last?.key == key { days[days.count - 1].items.append(item) } else { days.append((key, [item])) }
    }
    return days.map { key, items in
        let label: NotificationDayLabel
        if key == today {
            label = .today
        } else if key == yesterday {
            label = .yesterday
        } else {
            let d = key.split(separator: "-")
            label = .date("\(d[2])/\(d[1])/\(d[0])")
        }
        return NotificationDay(label: label, items: items)
    }
}
