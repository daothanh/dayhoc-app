import Foundation

/// Lý do báo vắng theo contract (`AbsenceReason`).
enum AbsenceReason: String, CaseIterable, Sendable {
    case sick, family, other

    var label: String.LocalizationValue {
        switch self {
        case .sick: "absence.reason.sick"
        case .family: "absence.reason.family"
        case .other: "absence.reason.other"
        }
    }
}

/// Ghi chú tối đa (contract `CreateAbsenceRequest.note.maxLength`), đếm theo UTF-16 như backend.
let absenceNoteMax = 300

/// Bỏ trọn ký tự từ cuối tới khi còn ≤ 300 đơn vị UTF-16 (không cắt đôi emoji).
func truncatedNote(_ note: String) -> String {
    var s = note
    while s.utf16.count > absenceNoteMax { s.removeLast() }
    return s
}

/// Một buổi trong danh sách chọn của P04; `reported` = đã có báo vắng đang hiệu lực ("đã báo vắng", không chọn được).
/// AC4: dòng học phí dưới form theo lớp của buổi đang chọn; `nil` (backend cũ, không thấy lớp) = câu chung.
func absenceFeeNotice(_ chargeExcused: Bool?) -> LocalizedStringResource {
    switch chargeExcused {
    case true?: "absence.feeNotice.charged"
    case false?: "absence.feeNotice.free"
    case nil: "absence.feeNotice"
    }
}

struct AbsenceOption: Equatable, Sendable, Identifiable {
    let sessionId: String
    let classId: String
    let className: String
    let start: Date
    let end: Date
    var reported: Bool

    var id: String { sessionId }
}

/// Buổi còn báo vắng được: chưa hủy, chưa diễn ra (`planned`), chưa bắt đầu so với `now`. Chưa tính đã báo.
func isUpcoming(_ s: FamilySessionDTO, now: Date) -> Bool {
    guard s.sessionStatus == "planned", let start = isoDate(s.startsAt) else { return false }
    return start > now
}

/// Chọn được = còn báo vắng được và chưa báo.
func bookable(_ s: FamilySessionDTO, now: Date, reported: Set<String>) -> Bool {
    isUpcoming(s, now: now) && !reported.contains(s.sessionId)
}

/// Gộp các tuần (tuần này, tuần sau), bỏ buổi trùng, giữ buổi sắp tới, sắp theo giờ bắt đầu.
func absenceOptions(_ weeks: [FamilyWeekDTO], reported: Set<String>, now: Date) -> [AbsenceOption] {
    var seen = Set<String>()
    return weeks.flatMap(\.sessions)
        .filter { seen.insert($0.sessionId).inserted && isUpcoming($0, now: now) }
        .compactMap { s in
            guard let start = isoDate(s.startsAt), let end = isoDate(s.endsAt) else { return nil }
            return AbsenceOption(sessionId: s.sessionId, classId: s.classId, className: s.className, start: start, end: end,
                                 reported: reported.contains(s.sessionId))
        }
        .sorted { $0.start < $1.start }
}

/// Buổi chọn sẵn: `preferred` nếu còn chọn được, không thì buổi chọn được gần nhất (có thể sang tuần sau).
func nextBookable(_ options: [AbsenceOption], preferred: String? = nil) -> AbsenceOption? {
    options.first { $0.sessionId == preferred && !$0.reported } ?? options.first { !$0.reported }
}

/// Gửi được khi đã chọn buổi chưa báo, có lý do, ghi chú ≤ 300 và (lý do Khác) có ghi chú.
func canSubmit(_ option: AbsenceOption?, reason: AbsenceReason?, note: String) -> Bool {
    guard let option, !option.reported, let reason, note.utf16.count <= absenceNoteMax else { return false }
    return reason != .other || !note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
}

/// Lỗi khi gửi hoặc hủy báo vắng, màn đổi sang câu tiếng Việt.
enum AbsenceError: Equatable, Sendable {
    case started, cancelled, notFound, rateLimited, invalid, network, generic

    init(_ e: APIError) {
        switch (e.kind, e.code, e.status) {
        case (.offline, _, _), (.timeout, _, _): self = .network
        case (_, "ABSENCE_SESSION_STARTED", _): self = .started
        case (_, "SESSION_CANCELLED", _): self = .cancelled
        case (_, _, 404): self = .notFound
        case (_, "RATE_LIMITED", _): self = .rateLimited
        case (_, "VALIDATION_FAILED", _): self = .invalid
        default: self = .generic
        }
    }

    /// Lỗi này nghĩa là danh sách buổi / báo vắng đã cũ: tải lại.
    var needsRefresh: Bool { self == .started || self == .cancelled || self == .notFound }

    var message: String.LocalizationValue {
        switch self {
        case .network: "absence.error.network"
        case .started: "absence.error.started"
        case .cancelled: "absence.error.cancelled"
        case .notFound: "absence.error.notFound"
        case .rateLimited: "absence.error.rateLimited"
        case .invalid: "absence.error.invalid"
        case .generic: "absence.error.generic"
        }
    }
}

/// Lịch theo múi giờ máy. shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác.
private func calendar(_ tz: TimeZone) -> Calendar {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    return cal
}

private func hm(_ p: DateComponents) -> String { String(format: "%02d:%02d", p.hour!, p.minute!) }

/// "T6 13/11" theo `timeZone`.
func formatDay(_ date: Date, timeZone: TimeZone) -> String {
    let p = calendar(timeZone).dateComponents([.weekday, .day, .month], from: date)
    return String(format: "%@ %02d/%02d", weekdayShort(p.weekday! == 1 ? 7 : p.weekday! - 1), p.day!, p.month!)
}

/// "T6 13/11 · 17:30–19:00 · Toán 9A".
func formatOption(_ o: AbsenceOption, timeZone: TimeZone) -> String {
    let cal = calendar(timeZone)
    let a = cal.dateComponents([.hour, .minute], from: o.start)
    let b = cal.dateComponents([.hour, .minute], from: o.end)
    return "\(formatDay(o.start, timeZone: timeZone)) · \(hm(a))–\(hm(b)) · \(o.className)"
}

/// "18:02 15/12".
func formatTimeDay(_ date: Date, timeZone: TimeZone) -> String {
    let p = calendar(timeZone).dateComponents([.hour, .minute, .day, .month], from: date)
    return String(format: "%@ %02d/%02d", hm(p), p.day!, p.month!)
}
