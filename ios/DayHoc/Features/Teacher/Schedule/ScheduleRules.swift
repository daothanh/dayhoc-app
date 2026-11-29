import Foundation

// Ngày là `Date` bất kỳ trong ngày đó; mọi phép tính theo múi giờ `tz` truyền vào (như Hôm nay).

private func calendar(_ tz: TimeZone) -> Calendar {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    return cal
}

/// 0:00 của Thứ Hai trong tuần chứa `date` (tuần Việt Nam bắt đầu Thứ Hai).
func weekStart(_ date: Date, _ tz: TimeZone) -> Date {
    let cal = calendar(tz)
    let back = (cal.component(.weekday, from: date) + 5) % 7 // Chủ nhật = 1 → 6, Thứ Hai = 2 → 0
    return cal.startOfDay(for: cal.date(byAdding: .day, value: -back, to: date) ?? date)
}

func addDays(_ date: Date, _ days: Int, _ tz: TimeZone) -> Date {
    calendar(tz).date(byAdding: .day, value: days, to: date) ?? date
}

func weekDays(_ start: Date, _ tz: TimeZone) -> [Date] { (0..<7).map { addDays(start, $0, tz) } }

/// "09/11 – 15/11/2026".
func weekLabel(_ start: Date, _ tz: TimeZone) -> String {
    let a = dayString(start, tz).split(separator: "-")
    let b = dayString(addDays(start, 6, tz), tz).split(separator: "-")
    return "\(a[2])/\(a[1]) – \(b[2])/\(b[1])/\(b[0])"
}

/// "T2" … "T7", "CN".
func weekdayShort(_ date: Date, _ tz: TimeZone) -> String {
    let w = calendar(tz).component(.weekday, from: date) // 1 = Chủ nhật
    return w == 1 ? "CN" : "T\(w)"
}

/// Số chấm dưới ô ngày (khóa `dayString`): buổi chưa hủy, tối đa 3.
func dotsByDay(_ sessions: [TodaySession], _ tz: TimeZone) -> [String: Int] {
    var out: [String: Int] = [:]
    for s in sessions where s.status != "cancelled" { out[dayString(s.start, tz), default: 0] += 1 }
    return out.mapValues { min($0, 3) }
}

/// Buổi trùng giờ (chỉ cảnh báo, không chặn): mã buổi → tên lớp của buổi bắt đầu sớm hơn mà nó chồng lên.
/// Buổi đã hủy không tính.
func conflicts(_ sessions: [TodaySession]) -> [String: String] {
    let live = sessions.filter { $0.status != "cancelled" }.sorted { $0.start < $1.start }
    var out: [String: String] = [:]
    for (i, s) in live.enumerated() {
        if let hit = live.prefix(i).last(where: { $0.end > s.start }) { out[s.id] = hit.className }
    }
    return out
}

/// Mốc `date` lúc `minutes` phút kể từ 0:00 theo `tz`.
private func moment(_ date: Date, minutes: Int, _ tz: TimeZone) -> Date {
    let cal = calendar(tz)
    return cal.date(bySettingHour: minutes / 60, minute: minutes % 60, second: 0, of: date) ?? date
}

/// `startsAt` mới: ISO 8601 có offset và luôn có giây (hợp đồng bắt buộc), vd "2026-12-18T18:00:00+07:00".
func startsAtIso(_ date: Date, minutes: Int, _ tz: TimeZone) -> String {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.calendar = Calendar(identifier: .gregorian)
    f.timeZone = tz
    f.dateFormat = "yyyy-MM-dd'T'HH:mm:ssXXX"
    return f.string(from: moment(date, minutes: minutes, tz))
}

/// Server từ chối giờ ở quá khứ (422): chặn sẵn ở app.
func isFuture(_ date: Date, minutes: Int, _ tz: TimeZone, now: Date) -> Bool { moment(date, minutes: minutes, tz) > now }

/// Dời / hủy chỉ cho buổi `planned` chưa có lô điểm danh chờ; tạo buổi bù chỉ cho buổi đã hủy.
struct ChangeActions: Equatable, Sendable {
    let reschedule: Bool
    let makeup: Bool
    let cancel: Bool
}

func changeActions(_ s: TodaySession) -> ChangeActions {
    let planned = s.status == "planned" && !s.pending
    return ChangeActions(reschedule: planned, makeup: s.status == "cancelled", cancel: planned)
}
