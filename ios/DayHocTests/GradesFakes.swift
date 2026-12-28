import Foundation
@testable import DayHoc

func gradeItem(
    _ id: String = "g1", name: String = "Kiểm tra 15 phút", kind: String = "test", date: String = "2026-11-05", scale: Double = 10,
    weight: Double = 1, graded: Int = 0, left: Int = 0, comments: Int = 0
) -> GradeItemDTO {
    GradeItemDTO(id: id, name: name, kind: kind, date: date, scale: scale, weight: weight, gradedCount: graded, gradedLeftCount: left,
                 commentCount: comments, scaleLocked: graded > 0)
}

func refusal(_ status: Int, _ code: String, _ details: String = "{}") -> APIError {
    APIError(status: status, body: Data(#"{"code":"\#(code)","details":\#(details)}"#.utf8), retryAfterHeader: nil)
}

let noNetwork = APIError(URLError(.cannotFindHost))
/// Đã rời máy rồi mới đứt.
let replyLost = APIError(kind: .timeout)

/// Máy chủ giả: cùng khóa thì phát lại câu trả lời cũ, như thật.
@MainActor
final class FakeGrades: GradesDataSource {
    struct Write: Equatable { let op: String, key: String, body: GradeItemBody?, force: Bool }

    var items: [GradeItemDTO]
    private(set) var writes: [Write] = []
    private(set) var listCalls = 0
    var onList: () async throws -> Void = {}
    /// Trả lời thay cho lần ghi kế tiếp, theo thứ tự; `nil` = làm thật.
    var answers: [APIError?] = []
    /// Lần ghi kế tiếp được làm nhưng mất phản hồi.
    var loseNext = false
    var onWrite: () async -> Void = {}
    private var done: [String: Result<GradeItemDTO?, APIError>] = [:]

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

    private func write(_ w: Write, _ work: () -> Result<GradeItemDTO?, APIError>) async throws -> GradeItemDTO? {
        writes.append(w)
        await onWrite()
        if !answers.isEmpty, let answer = answers.removeFirst() { throw answer }
        let answer = done[w.key] ?? work()
        done[w.key] = answer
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
