import Foundation

/// Học phí của em đã nghỉ bị lệch vì sửa điểm danh; `month` `YYYY-MM` = tự vào hóa đơn tháng đó, `nil` = giáo viên tự xử lý (C12).
struct FeeShift: Codable, Equatable, Sendable {
    let studentId: String
    let name: String
    var amount: Int
    var month: String?
}

/// Việc giáo viên cần biết sau khi một buổi đã lưu. `notSaved`: em không còn trong lớp nên không ghi được (C9).
struct AttendanceFollowUp: Codable, Equatable, Sendable {
    let sessionId: String
    let sessionDate: String
    var shifts: [FeeShift] = []
    var notSaved: [String] = []

    /// Chỉ báo thoáng qua là đủ: không ai phải làm gì.
    var brief: Bool { notSaved.isEmpty && shifts.count == 1 && shifts[0].month != nil }
    /// Có em phải tự xử lý tiền với phụ huynh.
    var byHand: [FeeShift] { shifts.filter { $0.month == nil } }
}

/// `nil` = không có gì phải báo.
func followUpOf(sessionDate: String, _ result: SyncResultDTO, nameOf: (String) -> String?) -> AttendanceFollowUp? {
    let shifts = result.adjustments.filter { $0.amount != 0 }.compactMap { a in
        nameOf(a.studentId).map { FeeShift(studentId: a.studentId, name: $0, amount: a.amount, month: a.appliesToMonth) }
    }
    let notSaved = rejectedStudentIds(result.results).compactMap(nameOf)
    return shifts.isEmpty && notSaved.isEmpty ? nil : AttendanceFollowUp(sessionId: result.sessionId, sessionDate: sessionDate, shifts: shifts, notSaved: notSaved)
}

struct FollowUpText: Equatable {
    let title: String
    var body = ""
}

/// Câu cho hộp ở T04 và thẻ ở Hôm nay; có thể gồm cả phần không ghi được lẫn phần lệch học phí.
func followUpTexts(_ f: AttendanceFollowUp) -> [FollowUpText] {
    var out: [FollowUpText] = []
    let day = dayMonth(f.sessionDate)
    if !f.notSaved.isEmpty {
        let names = f.notSaved.joined(separator: ", ")
        out.append(FollowUpText(title: String(localized: "followup.notSavedTitle \(names) \(day)"), body: String(localized: "followup.notSavedBody \(names)")))
    }
    if f.shifts.count == 1, let one = f.shifts.first {
        let amount = formatVnd(abs(one.amount))
        if let m = one.month.map(monthNo) {
            out.append(FollowUpText(title: one.amount < 0
                ? String(localized: "followup.appliesMinus \(one.name) \(m)") : String(localized: "followup.appliesPlus \(one.name) \(m)")))
        } else {
            out.append(FollowUpText(
                title: String(localized: "followup.oneTitle \(one.name) \(amount)"),
                body: one.amount < 0 ? String(localized: "followup.oneMinus \(day) \(amount)") : String(localized: "followup.onePlus \(day) \(amount)")
            ))
        }
    } else if !f.shifts.isEmpty {
        var lines = f.shifts.map { s in
            let amount = formatVnd(abs(s.amount))
            return if let m = s.month.map(monthNo) {
                s.amount < 0 ? String(localized: "followup.lineAppliesMinus \(s.name) \(amount) \(m)") : String(localized: "followup.lineAppliesPlus \(s.name) \(amount) \(m)")
            } else {
                s.amount < 0 ? String(localized: "followup.lineMinus \(s.name) \(amount)") : String(localized: "followup.linePlus \(s.name) \(amount)")
            }
        }
        if !f.byHand.isEmpty { lines.append(String(localized: "followup.byHand")) }
        out.append(FollowUpText(title: String(localized: "followup.manyTitle \(Set(f.shifts.map(\.studentId)).count)"), body: lines.joined(separator: "\n")))
    }
    return out
}

/// Nơi giữ sổ việc cần báo (JSON) của từng chủ.
protocol FollowUpCache: Sendable {
    func followUps(owner: OutboxOwner) async throws -> String?
    /// Đọc và ghi trong một lần, không ai chen vào giữa; `change` trả `nil` ở `json` thì không ghi.
    func updateFollowUps<T: Sendable>(owner: OutboxOwner, _ change: @Sendable (String?) -> (json: String?, result: T)) async throws -> T
}

/// Việc cần báo của các buổi vừa gửi, giữ tới khi giáo viên đọc xong hộp ở T04 hoặc bấm "Đã hiểu" ở Hôm nay.
struct FollowUpStore: Sendable {
    /// `counted`: khóa đã cộng vào `items`, cần giữ khi lô còn trong outbox, kể cả khi thẻ về 0 hoặc đã đọc.
    private struct Book: Codable {
        var items: [AttendanceFollowUp] = []
        var counted: [String] = []

        /// Dữ liệu không đọc được (dạng cũ) thì coi như trống.
        init(json: String?) {
            if let json, let saved = try? JSONDecoder().decode(Book.self, from: Data(json.utf8)) { self = saved }
        }

        var json: String? { (try? JSONEncoder().encode(self)).map { String(decoding: $0, as: UTF8.self) } }
    }

    private let cache: any FollowUpCache
    private let owner: @Sendable () -> OutboxOwner?
    private let hub = Broadcaster<Void>(buffer: 1)

    init(_ cache: any FollowUpCache, owner: @escaping @Sendable () -> OutboxOwner?) {
        self.cache = cache
        self.owner = owner
    }

    /// Phát mỗi khi việc của chủ hiện tại có thể đã đổi; màn đọc lại `items()`.
    func changes() -> AsyncStream<Void> { hub.stream() }
    func ownerChanged() { hub.send(()) }

    func items() async -> [AttendanceFollowUp] {
        guard let owner = owner() else { return [] }
        return Book(json: (try? await cache.followUps(owner: owner)) ?? nil).items
    }

    /// Cộng lô `key` vào việc chưa đọc của cùng buổi: server trả chênh lệch theo từng lô, sửa đi rồi sửa lại thì về 0.
    /// Lô đã cộng thì không cộng nữa. Trả việc đang lưu của buổi; `nil` = không còn gì phải báo.
    func add(_ o: OutboxOwner, key: String, _ item: AttendanceFollowUp, queuedKeys: Set<String>? = nil) async throws -> AttendanceFollowUp? {
        let merged = try await cache.updateFollowUps(owner: o) { json -> (json: String?, result: AttendanceFollowUp?) in
            var book = Book(json: json)
            let same = book.items.first { $0.sessionId == item.sessionId }
            if book.counted.contains(key) { return (nil, same) }
            var sum = item
            sum.shifts = []
            for s in (same?.shifts ?? []) + item.shifts {
                if let i = sum.shifts.firstIndex(where: { $0.studentId == s.studentId && $0.month == s.month }) {
                    sum.shifts[i].amount += s.amount
                } else {
                    sum.shifts.append(s)
                }
            }
            sum.shifts.removeAll { $0.amount == 0 }
            sum.notSaved = (same?.notSaved ?? []) + item.notSaved.filter { same?.notSaved.contains($0) != true }
            let left = sum.shifts.isEmpty && sum.notSaved.isEmpty ? nil : sum
            book.items.removeAll { $0.sessionId == item.sessionId }
            if let left { book.items.append(left) }
            if let queuedKeys { book.counted.removeAll { !queuedKeys.contains($0) } }
            book.counted.append(key)
            return (book.json, left)
        }
        hub.send(())
        return merged
    }

    /// Đã đọc.
    func done(_ item: AttendanceFollowUp) async throws {
        guard let owner = owner() else { return }
        try await cache.updateFollowUps(owner: owner) { json in
            var book = Book(json: json)
            book.items.removeAll { $0 == item }
            return (book.json, ())
        }
        hub.send(())
    }
}
