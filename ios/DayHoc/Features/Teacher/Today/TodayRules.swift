import Foundation

/// Trạng thái hiển thị của thẻ buổi, theo thứ tự xếp (T03, Figma A01).
enum SessionKind: Int, Comparable, Sendable {
    case teaching, missed, upcoming, taught, cancelled

    static func < (a: Self, b: Self) -> Bool { a.rawValue < b.rawValue }
}

func classify(status: String, start: Date, end: Date, now: Date) -> SessionKind {
    switch status {
    case "taught": .taught
    case "cancelled": .cancelled
    default: now < start ? .upcoming : (now < end ? .teaching : .missed)
    }
}

struct TodaySession: Identifiable, Equatable, Sendable {
    let id: String
    let className: String
    let start: Date
    let end: Date
    var kind: SessionKind
    let enrolled: Int?
    let location: String?
    /// Chỉ có khi buổi đã điểm danh và lấy được số liệu; `nil` thì chip không kèm số.
    var attended: Int?
    var total: Int?
    /// Trạng thái server (`planned`, `taught`, `cancelled`) để tính lại `kind` khi giờ trôi qua.
    var status = "planned"
    var classId = ""
    /// Có lô điểm danh chờ đồng bộ trong outbox: thẻ hiện như đã điểm danh nhưng phụ huynh chưa được báo.
    var pending = false
    /// Lô của buổi bị server từ chối vĩnh viễn (giữ trong outbox): thẻ báo "Đồng bộ lỗi".
    var syncFailed = false
    /// Lô của buổi bị giữ vì lớp chỉ đọc (vượt gói): thẻ báo "Chờ nâng cấp".
    var awaitingUpgrade = false
    /// Lớp chỉ đọc vì vượt gói (lấy từ danh sách lớp đã tải); chưa biết thì `false`, server vẫn chặn.
    var readOnly = false
    /// Buổi bù (`isMakeup`): chip "Buổi bù" trên thẻ T03 và dòng T05.
    var isMakeup = false
    /// Đang dùng dữ liệu lưu mà máy chưa có danh sách học sinh của buổi: chưa điểm danh được.
    var needsNetwork = false

    /// Thẻ báo "Cần mạng". Buổi đã điểm danh vẫn hiện "Đã điểm danh", chỉ báo cần mạng khi chạm.
    var showsNeedsNetwork: Bool { needsNetwork && kind != .taught }
}

/// `nil` khi giờ sai định dạng: bỏ buổi đó.
extension SessionDTO {
    func toSession(_ cls: ClassInfoDTO?, now: Date, attendance: AttendanceDTO? = nil) -> TodaySession? {
        guard let start = parseInstant(startsAt), let end = parseInstant(endsAt) else { return nil }
        return TodaySession(
            id: id,
            className: className,
            start: start,
            end: end,
            kind: classify(status: status, start: start, end: end, now: now),
            enrolled: cls?.enrolledCount,
            location: cls?.location.flatMap { $0.isEmpty ? nil : $0 },
            attended: attendance.map { $0.summary.present + $0.summary.late },
            total: attendance?.items.count,
            status: status,
            classId: classId,
            readOnly: cls?.readOnly == true,
            isMakeup: isMakeup
        )
    }
}

/// Tính lại `kind` theo `now` rồi xếp lại: thẻ tự chuyển Sắp tới → Đang dạy → Chưa điểm danh theo giờ.
func arrange(
    _ sessions: [TodaySession], now: Date, pendingIds: Set<String> = [], failedIds: Set<String> = [], upgradeIds: Set<String> = []
) -> [TodaySession] {
    let classified = sessions.map { s -> TodaySession in
        var s = s
        s.kind = classify(status: s.status, start: s.start, end: s.end, now: now)
        return s
    }
    return sortSessions(mergePending(classified, pendingIds: pendingIds, failedIds: failedIds, upgradeIds: upgradeIds))
}

/// Buổi có lô chờ đồng bộ (trừ buổi đã hủy trên server) thành thẻ Taught + `pending`; buổi có lô `failed`
/// (`failedIds`, tập con của `pendingIds`) thêm `syncFailed`; chỉ lỗi do lớp chỉ đọc (`upgradeIds`) thêm `awaitingUpgrade`.
/// Các tập đã lọc theo chủ hiện tại.
func mergePending(
    _ sessions: [TodaySession], pendingIds: Set<String>, failedIds: Set<String> = [], upgradeIds: Set<String> = []
) -> [TodaySession] {
    sessions.map { s in
        var s = s
        let hit = pendingIds.contains(s.id) && s.kind != .cancelled
        if hit { s.kind = .taught }
        s.pending = hit
        s.syncFailed = hit && failedIds.contains(s.id)
        s.awaitingUpgrade = hit && upgradeIds.contains(s.id)
        return s
    }
}

/// Đang dạy → Chưa điểm danh → Sắp tới → Đã điểm danh → Đã hủy; cùng nhóm thì theo giờ bắt đầu.
func sortSessions(_ sessions: [TodaySession]) -> [TodaySession] {
    sessions.sorted { ($0.kind, $0.start) < ($1.kind, $1.start) }
}

func formatTimeRange(_ start: Date, _ end: Date, _ tz: TimeZone) -> String {
    "\(formatTime(start, tz))–\(formatTime(end, tz))"
}

private let weekdayLong = ["", "Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy", "Chủ Nhật"]

/// "Thứ Hai, 09/11/2026".
func formatDateLine(_ date: Date, _ tz: TimeZone) -> String {
    let d = dayString(date, tz).split(separator: "-")
    return "\(weekdayLong[weekdayIndex(date, tz)]), \(d[2])/\(d[1])/\(d[0])"
}

/// Giờ của dữ liệu lưu: "07:45", khác ngày hôm nay thì "07:45, 08/11".
func formatUpdatedAt(_ at: Date, now: Date, _ tz: TimeZone) -> String {
    let time = formatTime(at, tz)
    guard dayString(at, tz) != dayString(now, tz) else { return time }
    let d = dayString(at, tz).split(separator: "-")
    return "\(time), \(d[2])/\(d[1])"
}

/// "Thứ Hai 09/11" cho dòng ngày của sheet Chi tiết buổi.
func formatSheetDay(_ date: Date, _ tz: TimeZone) -> String {
    let d = dayString(date, tz).split(separator: "-")
    return "\(weekdayLong[weekdayIndex(date, tz)]) \(d[2])/\(d[1])"
}

/// Bước onboarding đã bỏ qua mà banner nhắc lại (US-0.2 AC2): chỉ thêm học sinh, đặt lịch học.
func skippedSetupSteps(_ onboarding: OnboardingDTO) -> [OnboardingStep] {
    [OnboardingStep.addStudents, .setSchedule].filter { step in
        onboarding.steps.contains { $0.step == step.rawValue && $0.status == "skipped" }
    }
}

/// Buổi `planned` sớm nhất (cho dòng "Buổi tiếp theo" của Empty).
func earliestPlanned(_ sessions: [SessionDTO]) -> SessionDTO? {
    sessions.filter { $0.status == "planned" }
        .compactMap { s in parseInstant(s.startsAt).map { (s, $0) } }
        .min { $0.1 < $1.1 }?.0
}

/// Hai biến thể trạng thái "Hôm nay không có buổi": A24 còn buổi kế tiếp, A35 chưa có lịch nào.
enum TodayEmptyVariant: Equatable, Sendable { case nextSession, noSchedule }

func todayEmptyVariant(next: NextSession?) -> TodayEmptyVariant { next == nil ? .noSchedule : .nextSession }

/// Màn A35 đã có nút "Tạo lịch" cùng đích với bước `set_schedule`, nên banner bỏ bước đó (hết bước thì ẩn).
func bannerSteps(_ steps: [OnboardingStep], sessionsEmpty: Bool, next: NextSession?) -> [OnboardingStep] {
    guard sessionsEmpty, todayEmptyVariant(next: next) == .noSchedule else { return steps }
    return steps.filter { $0 != .setSchedule }
}
