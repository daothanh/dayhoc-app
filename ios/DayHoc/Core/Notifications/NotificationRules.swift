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

    /// Tên đưa vào `DhAvatar`; thông báo hệ thống dùng "Day Hoc" để ra chữ tắt "DH".
    var avatarName: String { studentName ?? "Day Hoc" }
    var avatarText: String { initialsOf(avatarName) }
}

private extension Dictionary where Key == String, Value == PayloadValue {
    func string(_ key: String) -> String? {
        if case .string(let s) = self[key] { return s.isEmpty ? nil : s }
        return nil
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

/// Dựng chữ cho một thông báo của giáo viên. Loại lạ hoặc thiếu trường bắt buộc → `nil` (bỏ qua, không báo lỗi).
func notificationItem(_ dto: NotificationDTO, timeZone tz: TimeZone) -> NotificationItem? {
    guard let created = parseInstant(dto.createdAt) else { return nil }
    let p = dto.payload
    let time = formatTime(created, tz)
    var title: String
    var subtitle = time
    var student: String?

    switch dto.type {
    case "student_absence_reported":
        guard let name = p.string("studentName"), let at = p.string("sessionStartsAt").flatMap(parseInstant) else { return nil }
        student = name
        title = String(localized: "notifications.absenceReported \(name) \(formatShortDay(at, tz))")
        if let reason = reasonLabel(p.string("reason")) {
            subtitle = String(localized: "notifications.reason \(reason) \(time)")
        }
    case "payment_claim_created":
        title = String(localized: "notifications.paymentClaim")
    case "billing_ready":
        guard let month = p.string("periodMonth").flatMap(monthOf), let count = p.int("draftCount"),
              let total = p.int("draftTotalAmount") else { return nil }
        title = String(localized: "notifications.billingReady \(month)")
        subtitle = String(localized: "notifications.billingDrafts \(count) \(formatVnd(total))")
    case "tax_threshold_alert":
        guard let year = p.int("fiscalYear"), let milestone = p.string("milestone") else { return nil }
        let million = milestone == "400m" ? 400 : milestone == "800m" ? 800 : nil
        guard let million else { return nil }
        title = String(localized: "notifications.taxThreshold \(String(year)) \(million)")
    case "subscription_expiring":
        guard let days = p.int("offsetDays") else { return nil }
        title = String(localized: "notifications.subscriptionExpiring \(days)")
    case "subscription_activated":
        title = String(localized: "notifications.subscriptionActivated")
    case "student_absent":
        guard let name = p.string("studentName"), let cls = p.string("className") else { return nil }
        student = name
        title = String(localized: "notifications.studentAbsent \(name) \(cls)")
    case "student_absent_correction":
        guard let name = p.string("studentName") else { return nil }
        student = name
        title = String(localized: "notifications.absentCorrection \(name)")
    case "schedule_changed":
        guard let cls = p.string("className") else { return nil }
        title = String(localized: "notifications.scheduleChanged \(cls)")
    default:
        return nil
    }
    return NotificationItem(id: dto.id, title: title, subtitle: subtitle, studentName: student, createdAt: created, read: dto.readAt != nil)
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
