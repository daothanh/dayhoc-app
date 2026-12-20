import Foundation

/// Luật thuần của form [T06c] Tạo lớp (ba khối Thông tin · Lịch · Học phí; sửa lớp tách ba màn theo `ClassSection`), cùng ca kiểm thử với
/// `ClassFormRulesTest` bên Android. Figma luôn chọn sẵn một kiểu học phí; `amount` trống = lớp chưa có học phí.
struct ClassFields: Equatable {
    var name = ""
    var subject = ""
    var grade: Int?
    var online = false
    var location = ""
    var capacity = ""
    var startDate: Date?
    var endDate: Date?
    var rows: [ScheduleRow] = []
    var feeType = FeeTypes.perSession
    var amount = ""
    var chargeExcused = true
    var chargeUnexcused = true
    var deductCancelled = false
    var installments = 1
}

/// Lỗi theo trường, theo thứ tự trên màn (nút lưu cuộn tới lỗi đầu tiên).
enum FormError: CaseIterable, Sendable {
    case name, subject, grade, location, capacity, startDate, endDate, rows, amount, courseNeedsSchedule
}

/// Ba màn sửa lớp tách từ form (Figma J02 Thông tin, J03 Lịch học, J05 Học phí).
enum ClassSection: Hashable, Sendable { case info, schedule, fee }

extension FormError {
    var section: ClassSection {
        switch self {
        case .rows: .schedule
        case .amount, .courseNeedsSchedule: .fee
        default: .info
        }
    }
}

/// Lỗi của một màn sửa (`section` `nil` = form tạo lớp đủ ba khối): màn này không chặn lưu vì lỗi nằm ở màn khác.
func formErrors(_ f: ClassFields, section: ClassSection?) -> [FormError] {
    formErrors(f).filter { section == nil || $0.section == section }
}

func formErrors(_ f: ClassFields) -> [FormError] {
    var e: [FormError] = []
    if f.name.trimmingCharacters(in: .whitespaces).isEmpty { e.append(.name) }
    if f.subject.trimmingCharacters(in: .whitespaces).isEmpty { e.append(.subject) }
    if f.grade == nil { e.append(.grade) }
    if !f.online, f.location.trimmingCharacters(in: .whitespaces).isEmpty { e.append(.location) }
    if !f.capacity.trimmingCharacters(in: .whitespaces).isEmpty, Int(f.capacity).map({ (1...500).contains($0) }) != true {
        e.append(.capacity)
    }
    if f.startDate == nil { e.append(.startDate) }
    if let s = f.startDate, let end = f.endDate, end < s { e.append(.endDate) }
    if !f.rows.isEmpty, !rowsValid(f.rows) { e.append(.rows) }
    let hasAmount = !f.amount.trimmingCharacters(in: .whitespaces).isEmpty
    if hasAmount, !(1...1_000_000_000).contains(parseVnd(f.amount) ?? 0) { e.append(.amount) }
    // Server tính tổng buổi của khóa từ ngày kết thúc và lịch (US-1.2).
    if f.feeType == FeeTypes.course, hasAmount, f.endDate == nil || f.rows.isEmpty { e.append(.courseNeedsSchedule) }
    return e
}

func fieldsOf(_ d: ClassEditDTO, nextKey: () -> Int) -> ClassFields {
    var f = ClassFields()
    f.name = d.name
    f.subject = d.subject
    f.grade = d.grade
    f.online = d.mode == "online"
    f.location = d.location ?? ""
    f.capacity = d.capacity.map(String.init) ?? ""
    f.startDate = parseIsoDate(d.startDate)
    f.endDate = d.endDate.flatMap(parseIsoDate)
    f.rows = d.scheduleRules.sorted { ($0.weekday, minutesOf($0.startTime)) < ($1.weekday, minutesOf($1.startTime)) }
        .map { ScheduleRow(id: nextKey(), weekday: $0.weekday, start: $0.startTime, duration: $0.durationMin) }
    f.feeType = d.feeType ?? FeeTypes.perSession
    f.amount = d.feeAmount.map(String.init) ?? ""
    f.chargeExcused = d.feeRules?.chargeExcused ?? true
    f.chargeUnexcused = d.feeRules?.chargeUnexcused ?? true
    f.deductCancelled = d.feeRules?.deductCancelled ?? false
    f.installments = d.feeRules?.installments ?? 1
    return f
}

func rulesOf(_ f: ClassFields) -> [RuleDTO] {
    f.rows.compactMap { r in r.weekday.map { RuleDTO(weekday: $0, startTime: r.start, durationMin: r.duration) } }
        .sorted { ($0.weekday, minutesOf($0.startTime)) < ($1.weekday, minutesOf($1.startTime)) }
}

private func info(_ f: ClassFields) -> [String: JSONValue] {
    func text(_ s: String) -> JSONValue { s.isEmpty ? .null : .string(s) }
    return [
        "name": .string(f.name.trimmingCharacters(in: .whitespaces)),
        "subject": .string(f.subject.trimmingCharacters(in: .whitespaces)),
        "grade": f.grade.map(JSONValue.int) ?? .null,
        "mode": .string(f.online ? "online" : "offline"),
        "location": text(f.location.trimmingCharacters(in: .whitespaces)),
        "capacity": Int(f.capacity).map(JSONValue.int) ?? .null,
        "startDate": f.startDate.map { .string(isoDate($0)) } ?? .null,
        "endDate": f.endDate.map { .string(isoDate($0)) } ?? .null,
    ]
}

/// Body `POST /classes` (bỏ trường trống: tạo lớp không cần gửi `null`).
func createBody(id: String, _ f: ClassFields) -> JSONBody {
    var fields = info(f).filter { $0.value != .null }
    fields["id"] = .string(id)
    return JSONBody(fields)
}

/// Body `PATCH /classes/{id}` chỉ các trường thông tin đã đổi; không đổi gì thì `nil`. Xóa trường thì gửi `null`.
func infoPatch(old: ClassFields, new: ClassFields) -> JSONBody? {
    let a = info(old)
    let changed = info(new).filter { a[$0.key] != $0.value }
    return changed.isEmpty ? nil : JSONBody(changed)
}

private struct Fee: Equatable {
    var type: String?
    var amount: Int?
    var excused = true
    var unexcused = true
    var deduct = false
    var installments = 1
}

/// Chỉ so các quy tắc thuộc kiểu học phí đang chọn (công tắc của kiểu khác không gửi).
private func fee(_ f: ClassFields) -> Fee {
    if f.amount.trimmingCharacters(in: .whitespaces).isEmpty { return Fee() }
    let amount = parseVnd(f.amount)
    switch f.feeType {
    case FeeTypes.perSession: return Fee(type: f.feeType, amount: amount, excused: f.chargeExcused, unexcused: f.chargeUnexcused)
    case FeeTypes.monthly: return Fee(type: f.feeType, amount: amount, deduct: f.deductCancelled)
    default: return Fee(type: f.feeType, amount: amount, installments: f.installments)
    }
}

/// Body `PATCH /classes/{id}` cho học phí; không đổi thì `nil`. Xóa số tiền = bỏ học phí: `feeType`, `feeAmount` cùng `null`.
func feePatch(old: ClassFields, new: ClassFields) -> JSONBody? {
    let n = fee(new)
    if fee(old) == n { return nil }
    guard let type = n.type else { return JSONBody(["feeType": .null, "feeAmount": .null]) }
    let rules: [String: JSONValue] = switch type {
    case FeeTypes.perSession: ["chargeExcused": .bool(n.excused), "chargeUnexcused": .bool(n.unexcused)]
    case FeeTypes.monthly: ["deductCancelled": .bool(n.deduct)]
    default: ["installments": .int(n.installments)]
    }
    return JSONBody(["feeType": .string(type), "feeAmount": n.amount.map(JSONValue.int) ?? .null, "feeRules": .object(rules)])
}

/// Buổi đang soạn `mine` chồng giờ với buổi `theirs` của lớp `name`.
struct Clash: Equatable {
    let name: String
    let mine: RuleDTO
    let theirs: ClassRuleDTO
}

/// Lớp khác (đang mở) đầu tiên có buổi chồng giờ với lịch đang soạn: cảnh báo, không chặn lưu (Figma I08).
func clashWith(_ rows: [ScheduleRow], others: [ClassListItemDTO], selfId: String?) -> Clash? {
    for o in others where o.id != selfId {
        for r in rows {
            guard let day = r.weekday else { continue }
            let s = minutesOf(r.start)
            let hit = o.scheduleRules.first { x in
                guard x.weekday == day, x.startTime.split(separator: ":").count == 2 else { return false }
                let xs = minutesOf(x.startTime)
                return s < xs + x.durationMin && xs < s + r.duration
            }
            if let hit { return Clash(name: o.name, mine: RuleDTO(weekday: day, startTime: r.start, durationMin: r.duration), theirs: hit) }
        }
    }
    return nil
}

/// Số buổi theo lịch từ `start` tới hết `end` (banner xem trước "16 buổi đến hết 24/01/2027"). Server còn trừ ngày lễ.
func sessionCount(_ rules: [RuleDTO], start: Date, end: Date) -> Int {
    let cal = Calendar(identifier: .gregorian)
    var d = cal.startOfDay(for: start)
    let last = cal.startOfDay(for: end)
    var n = 0
    while d <= last {
        let wd = isoWeekday(d)
        n += rules.filter { $0.weekday == wd }.count
        guard let next = cal.date(byAdding: .day, value: 1, to: d) else { break }
        d = next
    }
    return n
}
