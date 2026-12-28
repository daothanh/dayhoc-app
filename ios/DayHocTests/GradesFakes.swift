import Foundation
@testable import DayHoc

func gradeItem(
    _ id: String = "g1", name: String = "Kiểm tra 15 phút", kind: String = "test", date: String = "2026-11-05", scale: Double = 10,
    weight: Double = 1, graded: Int = 0, left: Int = 0, comments: Int = 0
) -> GradeItemDTO {
    GradeItemDTO(id: id, name: name, kind: kind, date: date, scale: scale, weight: weight, gradedCount: graded, gradedLeftCount: left,
                 commentCount: comments, scaleLocked: graded > 0)
}

func gradeRow(
    _ id: String, _ score: Double? = nil, _ comment: String? = nil, status: String = "active", editable: Bool? = nil, willNotify: Bool = false,
    average: Double? = nil, name: String? = nil
) -> GradebookRowDTO {
    GradebookRowDTO(studentId: id, fullName: name ?? "Em \(id)", status: status, editable: editable ?? (status != "left"), score: score, comment: comment,
                    willNotify: willNotify, average: average)
}

func refusal(_ status: Int, _ code: String, _ details: String = "{}") -> APIError {
    APIError(status: status, body: Data(#"{"code":"\#(code)","details":\#(details)}"#.utf8), retryAfterHeader: nil)
}

/// Một em trong `details.conflicts`.
func stale(_ id: String, _ fields: [String], _ score: Double?, _ comment: String?) -> String {
    let names = fields.map { "\"\($0)\"" }.joined(separator: ",")
    return #"{"studentId":"\#(id)","reason":"stale","fields":[\#(names)],"current":{"score":\#(score.map { "\($0)" } ?? "null"),"comment":\#(comment.map { "\"\($0)\"" } ?? "null")}}"#
}

func cellsStale(_ conflicts: [String]) -> APIError {
    refusal(409, "CONFLICT_STALE", #"{"reason":"cells_stale","conflicts":[\#(conflicts.joined(separator: ","))]}"#)
}

let noNetwork = APIError(URLError(.cannotFindHost))
/// Đã rời máy rồi mới đứt.
let replyLost = APIError(kind: .timeout)

/// Máy chủ giả: cùng khóa thì phát lại câu trả lời cũ, như thật.
@MainActor
final class FakeGrades: GradesDataSource {
    struct Write: Equatable { let op: String, key: String, body: GradeItemBody?, force: Bool }
    struct Put: Equatable { let key: String, body: GradesBody }

    var items: [GradeItemDTO]
    private(set) var writes: [Write] = []
    private(set) var listCalls = 0
    var onList: () async throws -> Void = {}
    /// Trả lời thay cho lần ghi kế tiếp, theo thứ tự; `nil` = làm thật.
    var answers: [APIError?] = []
    /// Lần ghi kế tiếp được làm nhưng mất phản hồi.
    var loseNext = false
    var onWrite: () async -> Void = {}
    private var done: [String: Any] = [:]

    /// Bảng điểm của mọi đầu điểm.
    var rows: [GradebookRowDTO] = []
    private(set) var puts: [Put] = []
    private(set) var bookCalls = 0
    var onBook: () async throws -> Void = {}
    var parents = 0
    var notifyAt: String?

    init(_ items: [GradeItemDTO] = []) { self.items = items }

    func list(classId: String) async throws -> GradeItemListDTO {
        listCalls += 1
        let now = items
        try await onList()
        return GradeItemListDTO(items: now)
    }

    func create(classId: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await write(Write(op: "create", key: key, body: body, force: false)) {
            let new = patched(gradeItem("g\(items.count + 1)"), body)
            items.append(new)
            return .success(new)
        }!
    }

    func update(_ id: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await write(Write(op: "update", key: key, body: body, force: false)) {
            let i = items.firstIndex { $0.id == id }!
            if items[i].scaleLocked, body.scale != nil { return .failure(hasGrades(items[i])) }
            items[i] = patched(items[i], body)
            return .success(items[i])
        }!
    }

    func delete(_ id: String, key: String, force: Bool) async throws {
        _ = try await write(Write(op: "delete", key: key, body: nil, force: force)) {
            let i = items.firstIndex { $0.id == id }!
            if items[i].gradedCount > 0, !force { return .failure(hasGrades(items[i])) }
            items.remove(at: i)
            return .success(nil)
        }
    }

    func gradebook(_ id: String) async throws -> GradebookDTO {
        bookCalls += 1
        try await onBook()
        guard let item = items.first(where: { $0.id == id }) else { throw refusal(404, "NOT_FOUND") }
        return GradebookDTO(item: item, rows: rows)
    }

    /// So gốc từng phần rồi ghi cả lô hoặc không ghi gì, như máy chủ thật.
    func putGrades(_ id: String, key: String, body: GradesBody) async throws -> PutGradesResultDTO {
        puts.append(Put(key: key, body: body))
        return try await answer(key) { put(id, body) }
    }

    private func put(_ id: String, _ body: GradesBody) -> Result<PutGradesResultDTO, APIError> {
        guard let item = items.first(where: { $0.id == id }) else { return .failure(refusal(404, "NOT_FOUND")) }
        if body.expectedScale != item.scale { return .failure(refusal(409, "CONFLICT_STALE", #"{"reason":"scale_changed","scale":\#(item.scale)}"#)) }
        var conflicts: [String] = []
        var next = rows
        for cell in body.cells {
            guard let i = next.firstIndex(where: { $0.studentId == cell.studentId && $0.status != "left" }) else {
                conflicts.append(#"{"studentId":"\#(cell.studentId)","reason":"not_enrolled","fields":[],"current":null}"#)
                continue
            }
            let row = next[i]
            var fields: [String] = []
            if let s = cell.score { if row.score != s.value, row.score != s.base { fields.append("score") } else { next[i].score = s.value } }
            if let c = cell.comment { if row.comment != c.value, row.comment != c.base { fields.append("comment") } else { next[i].comment = c.value } }
            if !fields.isEmpty { conflicts.append(stale(row.studentId, fields, row.score, row.comment)) }
        }
        if !conflicts.isEmpty { return .failure(cellsStale(conflicts)) }
        rows = next
        return .success(PutGradesResultDTO(rows: rows, parentsToNotify: parents, notifyAt: notifyAt))
    }

    private func write(_ w: Write, _ work: () -> Result<GradeItemDTO?, APIError>) async throws -> GradeItemDTO? {
        writes.append(w)
        return try await answer(w.key, work)
    }

    private func answer<T>(_ key: String, _ work: () -> Result<T, APIError>) async throws -> T {
        await onWrite()
        if !answers.isEmpty, let answer = answers.removeFirst() { throw answer }
        let answer = done[key] as? Result<T, APIError> ?? work()
        done[key] = answer
        if loseNext {
            loseNext = false
            throw replyLost
        }
        return try answer.get()
    }

    private func hasGrades(_ d: GradeItemDTO) -> APIError {
        refusal(409, "GRADE_ITEM_HAS_GRADES", #"{"gradedCount":\#(d.gradedCount),"gradedLeftCount":\#(d.gradedLeftCount),"commentCount":\#(d.commentCount)}"#)
    }

    private func patched(_ d: GradeItemDTO, _ b: GradeItemBody) -> GradeItemDTO {
        var d = d
        d.name = b.name ?? d.name
        d.kind = b.kind ?? d.kind
        d.date = b.date ?? d.date
        d.scale = b.scale ?? d.scale
        d.weight = b.weight ?? d.weight
        return d
    }
}
