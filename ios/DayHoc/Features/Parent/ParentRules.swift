import Foundation

/// Ô ngày của thẻ chuyên cần (P02 D). Thứ tự = ưu tiên khi một ngày có nhiều buổi: vắng nổi nhất.
enum DayMark: Int, Comparable, Sendable {
    case absent, excused, late, present, notRecorded, upcoming, cancelled, none

    static func < (a: DayMark, b: DayMark) -> Bool { a.rawValue < b.rawValue }
}

/// `weekday` 1 = Thứ Hai … 7 = Chủ Nhật; `day`, `month` để đọc VoiceOver.
struct WeekDay: Equatable, Sendable {
    let weekday: Int
    let day: Int
    let month: Int
    let mark: DayMark
}

/// `attended`/`recorded` = "Có mặt 2/3" (đi muộn tính là có mặt); `next` = "T6 13/11 · 17:30" của buổi tới trong tuần, giờ tenant.
struct WeekView: Equatable, Sendable {
    let days: [WeekDay]
    let attended: Int
    let recorded: Int
    let next: String?
}

/// Ngày giờ ISO có offset, giữ offset của server (giờ tenant).
private struct LocalTime {
    let instant: Date
    let parts: DateComponents

    init?(_ iso: String) {
        guard let date = try? Date(iso, strategy: .iso8601), let tz = TimeZone(iso8601Offset: iso) else { return nil }
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = tz
        instant = date
        parts = cal.dateComponents([.year, .month, .day, .hour, .minute, .weekday], from: date)
    }

    var dayKey: String { "\(parts.year!)-\(parts.month!)-\(parts.day!)" }
}

private extension TimeZone {
    /// Offset ở cuối chuỗi ISO: `Z`, `+07:00`.
    init?(iso8601Offset iso: String) {
        if iso.hasSuffix("Z") { self.init(secondsFromGMT: 0); return }
        let tail = iso.suffix(6)
        guard let sign = tail.first, sign == "+" || sign == "-",
              let h = Int(tail.dropFirst().prefix(2)), let m = Int(tail.suffix(2)) else { return nil }
        self.init(secondsFromGMT: (sign == "-" ? -1 : 1) * (h * 3600 + m * 60))
    }
}

/// Gom buổi của tuần (Thứ Hai → Chủ Nhật) vào 7 ô. Ngày lấy theo offset server gửi (giờ tenant), không theo máy.
func weekView(_ dto: FamilyWeekDTO, now: Date) -> WeekView {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = TimeZone(secondsFromGMT: 0)!
    let start = (try? Date(dto.weekStart + "T00:00:00Z", strategy: .iso8601)) ?? now
    let sessions: [(FamilySessionDTO, LocalTime, DayMark)] = dto.sessions.compactMap { s in
        guard let begin = LocalTime(s.startsAt), let end = LocalTime(s.endsAt) else { return nil }
        return (s, begin, markOf(s, end: end.instant, now: now))
    }
    let days = (0..<7).map { i -> WeekDay in
        let date = cal.date(byAdding: .day, value: i, to: start)!
        let p = cal.dateComponents([.year, .month, .day], from: date)
        let key = "\(p.year!)-\(p.month!)-\(p.day!)"
        let mark = sessions.filter { $0.1.dayKey == key }.map(\.2).min() ?? .none
        return WeekDay(weekday: i + 1, day: p.day!, month: p.month!, mark: mark)
    }
    let s = dto.summary
    let next = sessions.filter { $0.0.sessionStatus != "cancelled" && $0.1.instant > now }.min { $0.1.instant < $1.1.instant }
    return WeekView(days: days, attended: s.present + s.late, recorded: s.present + s.late + s.excused + s.unexcused, next: next.map { formatNext($0.1.parts) })
}

private func markOf(_ s: FamilySessionDTO, end: Date, now: Date) -> DayMark {
    if s.sessionStatus == "cancelled" { return .cancelled }
    switch s.attendanceStatus {
    case "present": return .present
    case "late": return .late
    case "excused": return .excused
    case "unexcused": return .absent
    default: return end > now ? .upcoming : .notRecorded
    }
}

/// "T2" … "T7", "CN" theo 1 = Thứ Hai … 7 = Chủ Nhật.
func weekdayShort(_ weekday: Int) -> String { weekday == 7 ? "CN" : "T\(weekday + 1)" }

/// "T6 13/11 · 17:30". `weekday` của Calendar: 1 = Chủ Nhật.
private func formatNext(_ p: DateComponents) -> String {
    let w = p.weekday! == 1 ? 7 : p.weekday! - 1
    return String(format: "%@ %02d/%02d · %02d:%02d", weekdayShort(w), p.day!, p.month!, p.hour!, p.minute!)
}

/// "Toán 9A · Cô Lan", nhiều lớp nối bằng ", ".
func classLine(_ student: FamilyStudentDTO) -> String {
    student.classes.map { "\($0.name) · \($0.teacherName)" }.joined(separator: ", ")
}
