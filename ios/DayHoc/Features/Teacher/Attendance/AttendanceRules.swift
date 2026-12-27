import Foundation

/// Trạng thái điểm danh. `rawValue` là giá trị của API (`AttendanceStatus`).
enum AttStatus: String, CaseIterable, Sendable {
    case present, late, excused, unexcused

    var absent: Bool { self == .excused || self == .unexcused }
}

/// Một hàng học sinh ở T04. `original` là giá trị đang lưu trên server (`nil` = chưa có dòng điểm danh);
/// `status` là giá trị đang hiển thị; `originalNote` / `note` tương tự cho ghi chú (`note` là chữ đang gõ, chưa cắt khoảng trắng).
/// `parentReported`: phụ huynh đã báo vắng trước (điền sẵn, không tính vào số báo).
struct AttRow: Equatable, Sendable {
    let studentId: String
    let name: String
    var status: AttStatus
    var original: AttStatus?
    var note: String?
    var parentReported = false
    /// Lý do phụ huynh báo: `sick` | `family` | `other`; chỉ có khi `parentReported`.
    var parentReason: String?
    var originalNote: String?

    /// Khác giá trị đang lưu (chưa có dòng thì mặc định "Có mặt"), kể cả chỉ đổi ghi chú.
    var changed: Bool { status != (original ?? .present) || cleanNote(note) != cleanNote(originalNote) }
}

/// Ghi chú tối đa của API (`AttendanceItem.note`).
let noteMax = 500

/// Ghi chú gửi đi: cắt khoảng trắng hai đầu, rỗng thì `nil`.
func cleanNote(_ s: String?) -> String? {
    guard let t = s?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return nil }
    return t
}

func rowsOf(_ items: [AttendanceItemDTO]) -> [AttRow] {
    items.map {
        let server = $0.status.flatMap(AttStatus.init(rawValue:))
        // Phụ huynh đã báo mà chưa có dòng điểm danh: điền sẵn "Vắng có phép" (US-3.1 AC5).
        let prefilled: AttStatus? = $0.parentReport != nil ? .excused : nil
        return AttRow(studentId: $0.studentId, name: $0.fullName, status: server ?? prefilled ?? .present, original: server ?? prefilled, note: $0.note,
                      parentReported: $0.parentReport != nil, parentReason: $0.parentReport?.reason, originalNote: $0.note)
    }
}

/// Bộ đếm ở đầu T04. "Có mặt" không gồm "Muộn"; "Vắng" gồm cả có phép và không phép.
struct Counts: Equatable, Sendable {
    let present: Int
    let absent: Int
    let late: Int
}

func countsOf(_ rows: [AttRow]) -> Counts {
    Counts(present: rows.filter { $0.status == .present }.count,
           absent: rows.filter { $0.status.absent }.count,
           late: rows.filter { $0.status == .late }.count)
}

/// Số phụ huynh sẽ nhận báo vắng: học sinh giáo viên đánh vắng, trừ học sinh phụ huynh đã báo trước (US-3.2 AC2).
func notifyCount(_ rows: [AttRow]) -> Int { rows.filter { $0.status.absent && !$0.parentReported }.count }

enum SaveLabel: Equatable, Sendable {
    case save
    case notify(Int)
    case saveChanges
    case saveLocal
}

func saveLabel(_ rows: [AttRow], editMode: Bool, offline: Bool) -> SaveLabel {
    let n = notifyCount(rows)
    if offline { return .saveLocal }
    if editMode { return .saveChanges }
    return n > 0 ? .notify(n) : .save
}

/// Lần đầu: mutation cho mọi học sinh. Chế độ sửa: chỉ học sinh đổi (trạng thái hoặc ghi chú). `newId` sinh `clientMutationId`, `now` là `clientUpdatedAt`.
func buildMutations(_ rows: [AttRow], editMode: Bool, newId: () -> String, now: String) -> [OutboxMutation] {
    rows.filter { !editMode || $0.changed }
        .map { OutboxMutation(clientMutationId: newId(), studentId: $0.studentId, status: $0.status.rawValue, note: cleanNote($0.note), clientUpdatedAt: now) }
}

/// Chồng các lô của buổi lên danh sách server để giáo viên thấy điều mình đã lưu. Lô đang chờ: giá trị trong lô
/// coi như đã lưu (`original`), nên chỉ phần đổi thêm mới được gửi. Lô lỗi: chỉ hiện giá trị, `original` giữ của server
/// để gửi lại đủ.
func overlayPending(_ rows: [AttRow], batches: [OutboxBatch]) -> [AttRow] {
    var pending: [String: OutboxMutation] = [:]
    var failed: [String: OutboxMutation] = [:]
    for b in batches {
        for m in b.mutations {
            if b.state == .pending { pending[m.studentId] = m } else { failed[m.studentId] = m }
        }
    }
    return rows.map { r in
        var r = r
        if let m = failed[r.studentId], let s = AttStatus(rawValue: m.status) { r.status = s; r.note = m.note }
        if let m = pending[r.studentId], let s = AttStatus(rawValue: m.status) { r.status = s; r.original = s; r.note = m.note; r.originalNote = m.note }
        return r
    }
}

/// "Hoàn tác": giá trị của lô vừa bỏ thành thay đổi chưa lưu (giữ `original` của server) để giáo viên sửa rồi lưu lại.
func restoreEdits(_ rows: [AttRow], mutations: [OutboxMutation]) -> [AttRow] {
    let byStudent = Dictionary(mutations.map { ($0.studentId, $0) }, uniquingKeysWith: { _, last in last })
    return rows.map { r in
        var r = r
        if let m = byStudent[r.studentId], let s = AttStatus(rawValue: m.status) { r.status = s; r.note = m.note }
        return r
    }
}

struct Applied: Equatable, Sendable {
    let rows: [AttRow]
    let staleCount: Int
}

/// Áp kết quả từng mutation, ghép theo `clientMutationId` (không theo thứ tự): `applied`/`duplicate` thì giá trị gửi đi
/// thành giá trị đang lưu; `stale` thì lấy `current` của server (bản mới hơn thắng); `rejected` thì giữ nguyên hàng.
func applyResults(_ rows: [AttRow], mutations: [OutboxMutation], results: [MutationResultDTO]) -> Applied {
    var byStudent = Dictionary(rows.map { ($0.studentId, $0) }, uniquingKeysWith: { a, _ in a })
    let byId = Dictionary(results.map { ($0.clientMutationId, $0) }, uniquingKeysWith: { a, _ in a })
    var stale = 0
    for m in mutations {
        guard let r = byId[m.clientMutationId], var row = byStudent[m.studentId] else { continue }
        switch r.result {
        case "applied", "duplicate":
            if let s = AttStatus(rawValue: m.status) { row.original = s; row.originalNote = m.note; byStudent[m.studentId] = row }
        case "stale":
            stale += 1
            if let cur = r.current, let s = AttStatus(rawValue: cur.status) {
                row.status = s
                row.original = s
                row.note = cur.note
                row.originalNote = cur.note
                byStudent[m.studentId] = row
            }
        default: break
        }
    }
    return Applied(rows: rows.compactMap { byStudent[$0.studentId] }, staleCount: stale)
}

let editWindowClosed = "ATTENDANCE_EDIT_WINDOW_CLOSED"
let readOnlyPlanLimit = "READONLY_PLAN_LIMIT"

/// Lý do T04 chỉ xem; `nil` = sửa được. Có mạng thì theo `canEdit`. `fromCache`: `canEdit` là của lúc lưu, nên bản lưu trước
/// ngày học (server trả `false` cho buổi tương lai) tính lại theo ngày tenant, còn bản lưu khi đã trong hạn thì vẫn đúng là bị khóa.
func readOnlyOf(_ dto: SessionAttendanceDTO, now: Date, fromCache: Bool) -> ReadOnly? {
    let until = dto.editableUntil.flatMap(parseInstant)
    // Giờ của API mang độ lệch múi giờ tenant, nên phần ngày của chuỗi là ngày tenant.
    let today = offset(dto.startsAt).map { dayString(now, $0) }
    let savedOn = dto.serverTime?.prefix(10) ?? ""
    if dto.sessionStatus == "cancelled" { return .cancelled }
    if let until, now > until, fromCache || !dto.canEdit { return .expired }
    if dto.canEdit { return nil }
    if let today, today < dto.sessionDate { return .notYet }
    if until == nil { return .expired }
    if fromCache, savedOn < dto.sessionDate { return nil }
    return .planLimit
}

/// Múi giờ của chuỗi ISO `…+07:00`; `nil` khi sai định dạng.
private func offset(_ iso: String) -> TimeZone? {
    guard parseInstant(iso) != nil else { return nil }
    let suffix = iso.suffix(6)
    guard !iso.hasSuffix("Z"), let hours = Int(suffix.prefix(3)), let minutes = Int(suffix.suffix(2)) else { return .gmt }
    return TimeZone(secondsFromGMT: hours * 3600 + (suffix.hasPrefix("-") ? -minutes : minutes) * 60)
}

/// Phản hồi 200 của một lô. Kết quả theo từng phần tử: "cửa sổ sửa đóng" làm cả buổi không sửa được nữa, "lớp chỉ đọc vì
/// vượt gói" (`READONLY_PLAN_LIMIT`) giữ cả lô chờ nâng cấp (`rejected`); phần tử `rejected` mã khác (học sinh không còn
/// trong lớp…) không làm hỏng lô: lô vẫn xong (`done`) và các học sinh đó được báo riêng (`rejectedStudentIds`).
enum BatchVerdict: Equatable, Sendable {
    case done
    case rejected(String)
}

func verdictOf(_ results: [MutationResultDTO]) -> BatchVerdict {
    let codes = Set(results.filter { $0.result == "rejected" }.compactMap(\.errorCode))
    return [editWindowClosed, readOnlyPlanLimit].first { codes.contains($0) }.map { .rejected($0) } ?? .done
}

/// Học sinh có phần tử `rejected` (không ghi được) trong phản hồi.
func rejectedStudentIds(_ results: [MutationResultDTO]) -> [String] {
    results.filter { $0.result == "rejected" }.map(\.studentId)
}

/// Quyết định với lô khi gọi API lỗi: giữ lại thử sau, hoặc dừng (lỗi không thử lại được).
enum ErrorDecision: Equatable, Sendable {
    /// `countAttempt`: lỗi từ server (5xx…) mới tính vào số lần thử; mất mạng thì không.
    case keep(countAttempt: Bool)
    case drop(String)
}

let maxAttempts = 10
private let outOfAttempts = "MAX_ATTEMPTS"
private let noCodePrefix = "HTTP_"

func decideOnError(_ e: APIError, attempts: Int) -> ErrorDecision {
    switch e.kind {
    case .offline, .timeout: return .keep(countAttempt: false)
    case .http where e.status == 401 || e.status == 429: return .keep(countAttempt: false)
    case .http where !e.retryable:
        return .drop(e.code.flatMap { $0.isEmpty ? nil : $0 } ?? "\(noCodePrefix)\(e.status ?? 0)")
    default:
        return attempts + 1 >= maxAttempts ? .drop(outOfAttempts) : .keep(countAttempt: true)
    }
}

/// Lỗi vĩnh viễn mà lô không còn ý nghĩa nữa (buổi đã hủy, quá hạn sửa, `NOT_FOUND`): xóa lô. 404 không kèm mã lỗi
/// (`HTTP_404`, vd. proxy trả) thì không xóa. Các lỗi khác (403, 422…, đủ `maxAttempts` lần lỗi server) giữ lô ở trạng
/// thái `failed` để giáo viên gửi lại hoặc sửa.
func isDeletableError(_ code: String) -> Bool {
    ["SESSION_CANCELLED", editWindowClosed, "NOT_FOUND"].contains(code)
}

/// Lô `failed` mà API chưa từng từ chối: hết lượt thử vì lỗi server, hoặc 4xx không mã (proxy trả). Gửi lại cùng khóa được.
func isResendable(_ errorCode: String?) -> Bool {
    errorCode == outOfAttempts || errorCode?.hasPrefix(noCodePrefix) == true
}

/// `2026-11-09T17:45:00.123+07:00`: có mili giây, đúng mẫu `date-time` của hợp đồng.
func formatIso(_ date: Date, _ tz: TimeZone) -> String {
    let f = ISO8601DateFormatter()
    f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    f.timeZone = tz
    return f.string(from: date)
}

/// Hành động chính của sheet Chi tiết buổi (T05a).
enum SheetAction: String, Sendable { case attend = "Attend", edit = "Edit", none = "None" }

func sheetAction(status: String, pending: Bool) -> SheetAction {
    if status == "cancelled" { return .none }
    return status == "taught" || pending ? .edit : .attend
}

/// Server đã có điểm danh của buổi; lô còn chờ gửi thì chưa có gì để xem.
func hasHistory(_ status: String) -> Bool { status == "taught" }

/// Lý do chân sheet Chi tiết buổi: lớp chỉ xem ưu tiên hơn dữ liệu cũ vì có mạng vẫn không sửa được.
func sessionSheetNote(readOnly: Bool, usingSaved: Bool, hasChange: Bool) -> String {
    if readOnly && hasChange { return String(localized: "classSettings.readOnly") }
    if usingSaved && hasChange { return String(localized: "session.sheet.locked") }
    return String(localized: "session.sheet.note")
}

/// "T2-T4-T6" từ thứ ISO của quy tắc lặp; không có quy tắc thì `nil`.
func repeatLabel(_ weekdays: [Int]) -> String? {
    let days = Set(weekdays.filter { (1...7).contains($0) }).sorted()
    return days.isEmpty ? nil : days.map { $0 == 7 ? "CN" : "T\($0 + 1)" }.joined(separator: "-")
}

/// Lần sửa cuối của buổi: giờ và tên người ghi, lấy từ CÙNG một dòng.
struct LastEdit: Equatable, Sendable {
    let at: Date
    let by: String?
}

/// Dòng mới nhất theo `syncedAt ?? clientUpdatedAt`; hòa giờ thì lấy `studentId` nhỏ nhất (cả hai nền tảng cùng kết quả).
/// `by` là `nil` khi server không trả tên; không lấy tên của dòng khác.
func lastEdit(_ items: [AttendanceItemDTO]) -> LastEdit? {
    let c = items.compactMap { i in (i.syncedAt ?? i.clientUpdatedAt).flatMap(parseInstant).map { (at: $0, id: i.studentId, by: i.recordedByName) } }
    return c.max { $0.at != $1.at ? $0.at < $1.at : $0.id > $1.id }.map { LastEdit(at: $0.at, by: $0.by) }
}

/// Lý do phụ huynh báo (`AbsenceReason`); giá trị lạ → `nil` (UI chỉ hiện "PH đã báo vắng trước").
enum ParentReason: String, Sendable {
    case sick, family, other
}
