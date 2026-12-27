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

/// `attended`/`recorded` = "Có mặt 2/3" (đi muộn tính là có mặt); `next` = "T6 13/11 · 17:30" của buổi tới trong tuần.
struct WeekView: Equatable, Sendable {
    let days: [WeekDay]
    let attended: Int
    let recorded: Int
    let next: String?
}

/// Gom buổi của tuần (Thứ Hai → Chủ Nhật) vào 7 ô. Server gửi giờ UTC (`…Z`): đổi sang `timeZone` rồi mới lấy ngày.
/// shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác.
func weekView(_ dto: FamilyWeekDTO, now: Date, timeZone: TimeZone) -> WeekView {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = timeZone
    func key(_ p: DateComponents) -> String { "\(p.year!)-\(p.month!)-\(p.day!)" }
    let ymd = dto.weekStart.split(separator: "-").compactMap { Int($0) }
    let start = ymd.count == 3 ? cal.date(from: DateComponents(year: ymd[0], month: ymd[1], day: ymd[2])) ?? now : now
    let sessions: [(FamilySessionDTO, Date, DayMark)] = dto.sessions.compactMap { s in
        guard let begin = isoDate(s.startsAt), let end = isoDate(s.endsAt) else { return nil }
        return (s, begin, markOf(s, end: end, now: now))
    }
    let days = (0..<7).map { i -> WeekDay in
        let p = cal.dateComponents([.year, .month, .day], from: cal.date(byAdding: .day, value: i, to: start)!)
        let mark = sessions.filter { key(cal.dateComponents([.year, .month, .day], from: $0.1)) == key(p) }.map(\.2).min() ?? .none
        return WeekDay(weekday: i + 1, day: p.day!, month: p.month!, mark: mark)
    }
    let s = dto.summary
    let next = sessions.filter { $0.0.sessionStatus != "cancelled" && $0.1 > now }.min { $0.1 < $1.1 }
    return WeekView(
        days: days, attended: s.present + s.late, recorded: s.present + s.late + s.excused + s.unexcused,
        next: next.map { formatNext(cal.dateComponents([.month, .day, .hour, .minute, .weekday], from: $0.1)) }
    )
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

private func ymdDate(_ ymd: String) -> Date? {
    let p = ymd.split(separator: "-")
    guard p.count == 3, let y = Int(p[0]), let m = Int(p[1]), let d = Int(p[2]) else { return nil }
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = .gmt
    let dc = DateComponents(calendar: cal, year: y, month: m, day: d)
    return dc.isValidDate ? cal.date(from: dc) : nil
}

/// Thứ Hai của tuần có `day` (`YYYY-MM-DD`).
func weekStartDay(_ day: String) -> String? {
    guard let date = ymdDate(day) else { return nil }
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = .gmt
    let offset = (cal.component(.weekday, from: date) + 5) % 7
    guard let monday = cal.date(byAdding: .day, value: -offset, to: date) else { return nil }
    return dayString(monday, .gmt)
}

/// "28/12 – 03/01": tuần có `day` (`YYYY-MM-DD`).
func weekRange(_ day: String) -> String {
    guard let startStr = weekStartDay(day), let start = ymdDate(startStr) else { return "" }
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = .gmt
    guard let end = cal.date(byAdding: .day, value: 6, to: start) else { return "" }
    func dm(_ d: Date) -> String {
        let c = cal.dateComponents([.day, .month], from: d)
        return String(format: "%02d/%02d", c.day!, c.month!)
    }
    return "\(dm(start)) – \(dm(end))"
}

/// `day` nếu nằm ngoài tuần này, không thì `nil` (tuần này).
func otherWeek(_ day: String?, today: String) -> String? {
    guard let day, let a = weekStartDay(day), let b = weekStartDay(today), a != b else { return nil }
    return day
}

/// "Toán 9A · Cô Lan", nhiều lớp nối bằng ", "; em đã nghỉ thì chỉ còn tên giáo viên.
func classLine(_ student: FamilyStudentDTO) -> String {
    if student.status == "left" { return student.teacherName ?? "" }
    return student.classes.map { "\($0.name) · \($0.teacherName)" }.joined(separator: ", ")
}

extension FamilyStudentDTO {
    /// Đang nghỉ thì không có buổi học để xem. Trạng thái lạ coi như đang học.
    var away: Bool { status == "paused" || status == "left" }
}

/// Lọc tab Học phí theo em `id`: chỉ khi còn em đó và có chip để bỏ lọc (≥ 2 con).
func invoiceFilter(_ id: String?, _ children: [FamilyStudentDTO]) -> String? {
    guard let id, children.count > 1, children.contains(where: { $0.id == id }) else { return nil }
    return id
}

/// Em phải mở theo thông báo có `ids`: em đang chọn nếu có trong đó (hoặc server không nói em nào), không thì em đầu tiên; `nil` = không còn xem được em nào.
func childToOpen(ids: [String], children: [FamilyStudentDTO], selected: String?) -> String? {
    let known = children.map(\.id)
    if ids.isEmpty { return selected.flatMap { known.contains($0) ? $0 : nil } ?? known.first }
    let allowed = ids.filter { known.contains($0) }
    return selected.flatMap { allowed.contains($0) ? $0 : nil } ?? allowed.first
}

/// `dd/MM` của ngày bắt đầu nghỉ; `nil` = server không gửi, hoặc sai định dạng.
func awayDay(_ c: FamilyStudentDTO) -> String? {
    let p = (c.statusEffectiveOn ?? "").split(separator: "-")
    return p.count == 3 && p[1].count == 2 && p[2].count == 2 ? "\(p[2])/\(p[1])" : nil
}

/// Ngày giờ ISO có offset (`Z`, `+07:00`, có hoặc không phần lẻ giây như `toISOString()` của backend) → `Date`; sai thì `nil`.
func isoDate(_ iso: String) -> Date? {
    (try? Date(iso, strategy: .iso8601)) ?? (try? Date(iso, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true)))
}
