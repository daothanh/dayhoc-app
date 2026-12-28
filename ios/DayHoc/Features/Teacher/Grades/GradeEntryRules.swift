import Foundation

let gradeCommentMax = 500

/// Giới hạn một lần lưu của máy chủ: số em và số byte của body.
private let gradeCellsMax = 500
private let gradeBodyMax = 1024 * 1024

/// Điểm đang gõ. `base`: giá trị đã thấy trước khi sửa, gửi kèm để máy chủ biết có lệch không.
struct ScoreEdit: Codable, Equatable, Sendable {
    var base: Double?
    var text: String
}

struct CommentEdit: Codable, Equatable, Sendable {
    var base: String?
    var text: String
}

/// Một em: `row` là bản mới nhất của máy chủ, `score` và `comment` là phần đang sửa.
struct GradeCell: Codable, Equatable, Sendable, Identifiable {
    var row: GradebookRowDTO
    var score: ScoreEdit?
    var comment: CommentEdit?

    var id: String { row.studentId }
    var left: Bool { row.status == "left" }
    var scoreText: String { score?.text ?? row.score.map(formatDecimal) ?? "" }
    var commentText: String { comment?.text ?? row.comment ?? "" }

    /// Chữ không đọc được thành số cũng là đã sửa, để không bị bỏ qua khi lưu.
    var scoreDirty: Bool {
        guard let score else { return false }
        let typed = decimalOf(score.text)
        return !score.text.isEmpty && typed == nil || typed != score.base
    }

    var commentDirty: Bool { comment.map { cleanNote($0.text) != cleanNote($0.base) } ?? false }
    var dirty: Bool { scoreDirty || commentDirty }

    func error(_ scale: Double) -> GradeFieldError? { scoreDirty ? scoreError(scoreText, scale: scale) : nil }
}

/// `nil` = lưu được; ô trống là chưa có điểm.
func scoreError(_ text: String, scale: Double) -> GradeFieldError? {
    if text.isEmpty { return nil }
    if let comma = text.firstIndex(of: ","), text[comma...].count > 3 { return .decimals }
    guard let n = decimalOf(text), n <= scale else { return .range }
    return nil
}

/// Tối đa 500 đơn vị UTF-16 như máy chủ đếm, không cắt đôi một ký tự.
func commentInput(_ text: String) -> String {
    if text.utf16.count <= gradeCommentMax { return text }
    var (out, count) = ("", 0)
    for ch in text {
        count += ch.utf16.count
        if count > gradeCommentMax { break }
        out.append(ch)
    }
    return out
}

/// Body lưu: chỉ phần đã sửa kèm giá trị gốc. `nil` = không có gì để lưu.
func gradesBody(_ cells: [GradeCell], scale: Double) -> GradesBody? {
    let dirty = cells.filter(\.dirty).map { c in
        GradesBody.Cell(
            studentId: c.id,
            score: c.scoreDirty ? c.score.map { .init(base: $0.base, value: decimalOf($0.text)) } : nil,
            comment: c.commentDirty ? c.comment.map { .init(base: cleanNote($0.base), value: cleanNote($0.text)) } : nil
        )
    }
    return dirty.isEmpty ? nil : GradesBody(expectedScale: scale, cells: dirty)
}

func tooBig(_ body: GradesBody) -> Bool {
    body.cells.count > gradeCellsMax || ((try? body.payload.count) ?? .max) > gradeBodyMax
}

/// Bảng sau khi tải lại: ô chưa lưu giữ chữ và giá trị gốc (L8). `sent`: em nằm trong lần gửi chưa rõ kết quả, giữ cả khi đã gõ lại như cũ.
/// Em vừa rời lớp mà còn ô chưa lưu thì giữ dòng, lần lưu tới máy chủ sẽ báo tên (A17).
func mergeRows(_ cells: [GradeCell], _ fresh: [GradebookRowDTO], sent: Set<String> = []) -> [GradeCell] {
    let kept = cells.filter { $0.dirty || sent.contains($0.id) }
    let edited = Dictionary(kept.map { ($0.id, $0) }) { $1 }
    let ids = Set(fresh.map(\.studentId))
    return fresh.map { r in
        guard var old = edited[r.studentId] else { return GradeCell(row: r) }
        let was = old.row
        old.row = r
        if !r.editable { (old.row.status, old.row.editable) = (was.status, was.editable) }
        return old
    } + kept.filter { !ids.contains($0.id) }
}

/// Bảng sau khi máy chủ nhận `body`: giá trị vừa gửi thành giá trị gốc, phần sửa thêm từ lúc gửi giữ nguyên (A21).
func afterGradesSaved(_ cells: [GradeCell], _ body: GradesBody, _ rows: [GradebookRowDTO]) -> [GradeCell] {
    let sent = body.byStudent
    return mergeRows(cells.map { c in
        var c = c
        if let part = sent[c.id]?.score { c.score?.base = part.value }
        if let part = sent[c.id]?.comment { c.comment?.base = part.value }
        return c
    }, rows)
}

/// Bảng đã được tải lại sau khi máy chủ nhận `body`: có phần đã gửi không còn ở giá trị gốc.
func seesSent(_ cells: [GradeCell], _ body: GradesBody) -> Bool {
    let sent = body.byStudent
    return cells.contains { c in
        guard let s = sent[c.id] else { return false }
        return s.score.map { $0.base != c.row.score } == true || s.comment.map { $0.base != cleanNote(c.row.comment) } == true
    }
}

/// Số đếm của đầu điểm theo bảng vừa lưu, để form sửa biết thang đã khóa.
func counted(_ item: GradeItemDTO, _ rows: [GradebookRowDTO]) -> GradeItemDTO {
    let graded = rows.filter { $0.score != nil }
    var item = item
    item.gradedCount = graded.count
    item.gradedLeftCount = graded.filter { $0.status == "left" }.count
    item.commentCount = rows.filter { $0.comment != nil }.count
    item.scaleLocked = !graded.isEmpty
    return item
}

/// Mọi em còn học đều không sửa được: lớp chỉ xem do gói hoặc đã lưu trữ.
func lockedRows(_ rows: [GradebookRowDTO]) -> Bool {
    let studying = rows.filter { $0.status != "left" }
    return !studying.isEmpty && !studying.contains(where: \.editable)
}

enum GradePart: String, Codable, Sendable { case score, comment }

enum Side: String, Codable, Sendable { case mine, theirs }

/// Một em vừa được sửa ở máy khác: `parts` cần chọn, `choices` đã chọn.
struct GradeConflict: Codable, Equatable, Sendable {
    let studentId: String
    let parts: [GradePart]
    var choices: [GradePart: Side] = [:]
}

private struct ErrorDetails<T: Decodable>: Decodable { let details: T }

/// `details` của body lỗi; sai dạng thì `nil`.
private func details<T: Decodable>(_ e: APIError) -> T? {
    e.body.flatMap { try? JSONDecoder().decode(ErrorDetails<T>.self, from: $0) }?.details
}

/// `details.conflicts`; sai dạng thì rỗng.
func conflictsOf(_ e: APIError) -> [GradeConflictDTO] {
    struct Conflicts: Decodable { let conflicts: [GradeConflictDTO] }
    return (details(e) as Conflicts?)?.conflicts ?? []
}

/// `details.scale` của 409 `scale_changed`.
func newScale(_ e: APIError) -> Double? {
    struct Scale: Decodable { let scale: Double }
    return (details(e) as Scale?)?.scale
}

/// Giá trị của máy khác thành giá trị gốc mới của phần lệch; em đã rời lớp thì bỏ ô, còn điểm hoặc nhận xét cũ thì thành dòng chỉ xem.
func applyConflicts(_ cells: [GradeCell], _ found: [GradeConflictDTO]) -> (cells: [GradeCell], conflicts: [GradeConflict], left: [String]) {
    let byId = Dictionary(found.map { ($0.studentId, $0) }) { $1 }
    var conflicts: [GradeConflict] = []
    var left: [String] = []
    let next = cells.compactMap { c -> GradeCell? in
        guard let f = byId[c.id] else { return c }
        var c = c
        if f.reason == "not_enrolled" {
            left.append(c.row.fullName)
            // Máy chủ không kèm giá trị thì giữ theo lần tải gần nhất.
            if let current = f.current { (c.row.score, c.row.comment) = (current.score, current.comment) }
            (c.row.status, c.row.editable) = ("left", false)
            return c.row.score == nil && c.row.comment == nil ? nil : GradeCell(row: c.row)
        }
        (c.row.score, c.row.comment) = (f.current?.score, f.current?.comment)
        var parts: [GradePart] = []
        if f.fields.contains("score") {
            c.score?.base = c.row.score
            if c.scoreDirty { parts.append(.score) }
        }
        if f.fields.contains("comment") {
            c.comment?.base = c.row.comment
            if c.commentDirty { parts.append(.comment) }
        }
        if !parts.isEmpty { conflicts.append(GradeConflict(studentId: c.id, parts: parts)) }
        return c
    }
    return (next.filter { !$0.left } + next.filter(\.left), conflicts, left)
}

/// Phần còn phải hỏi của `c`: gõ lại cho giống máy khác thì thôi hỏi.
func liveParts(_ cell: GradeCell, _ c: GradeConflict) -> [GradePart] { c.parts.filter { $0 == .score ? cell.scoreDirty : cell.commentDirty } }

private func liveChoices(_ cells: [GradeCell], _ conflicts: [GradeConflict]) -> [Side?] {
    if conflicts.isEmpty { return [] }
    let byId = Dictionary(cells.map { ($0.id, $0) }) { $1 }
    return conflicts.flatMap { c in (byId[c.studentId].map { liveParts($0, c) } ?? []).map { c.choices[$0] } }
}

func hasQuestions(_ cells: [GradeCell], _ conflicts: [GradeConflict]) -> Bool { !liveChoices(cells, conflicts).isEmpty }

/// Số chỗ chưa chọn.
func openChoices(_ cells: [GradeCell], _ conflicts: [GradeConflict]) -> Int { liveChoices(cells, conflicts).filter { $0 == nil }.count }

/// Bảng sau khi áp lựa chọn: lấy của máy khác thì bỏ phần đang sửa.
func resolved(_ cells: [GradeCell], _ conflicts: [GradeConflict]) -> [GradeCell] {
    if conflicts.isEmpty { return cells }
    let byId = Dictionary(conflicts.map { ($0.studentId, $0.choices) }) { $1 }
    return cells.map { c in
        var c = c
        if byId[c.id]?[.score] == .theirs { c.score = nil }
        if byId[c.id]?[.comment] == .theirs { c.comment = nil }
        return c
    }
}

/// Lần lưu này có ít nhất một tin "điểm mới" (L12).
func willNotify(_ cells: [GradeCell]) -> Bool { cells.contains { $0.row.willNotify && $0.scoreDirty && $0.score?.base == nil } }

/// Chú thích trên nút Lưu. `noParents`: biết chắc lớp chưa có phụ huynh nào kết nối; `short`: chữ lớn.
func unsavedNote(_ cells: [GradeCell], noParents: Bool, short: Bool) -> String? {
    let dirty = cells.filter(\.dirty)
    if dirty.isEmpty { return nil }
    let cleared = dirty.filter { $0.scoreDirty && $0.score?.base != nil && $0.scoreText.isEmpty }.count
    if cleared > 0 { return String(localized: "gradeEntry.unsavedCleared \(dirty.count) \(cleared)") }
    let note = String(localized: "gradeEntry.unsaved \(dirty.count)")
    return noParents || short ? note : note + " · " + String(localized: "gradeEntry.parentsSee")
}

/// Luôn một số lẻ như máy chủ tính: "7,0".
func averageText(_ average: Double?) -> String {
    guard let average else { return String(localized: "gradeEntry.noAverage") }
    return String(localized: "gradeEntry.average \(String(format: "%.1f", average).replacing(".", with: ","))")
}

/// Kết quả các lần gửi đã được nhận mà chưa báo người dùng.
struct SavedSoFar: Codable, Equatable, Sendable {
    var students: Set<String>
    var parents: Int
    var notifyAt: String?

    static func + (a: SavedSoFar, b: SavedSoFar) -> SavedSoFar {
        SavedSoFar(students: a.students.union(b.students), parents: a.parents + b.parents, notifyAt: b.notifyAt ?? a.notifyAt)
    }
}

/// "Đã lưu điểm 15 em · sẽ báo 12 phụ huynh lúc 07:00 ngày mai"; giờ đã qua thì không ghi giờ.
func savedText(_ saved: SavedSoFar, now: Date, _ tz: TimeZone) -> String {
    let (n, parents) = (saved.students.count, saved.parents)
    if parents == 0 { return String(localized: "gradeEntry.saved \(n)") }
    guard let at = saved.notifyAt.flatMap(parseInstant), at > now else { return String(localized: "gradeEntry.savedNotify \(n) \(parents)") }
    let (day, today, time) = (dayString(at, tz), dayString(now, tz), formatTime(at, tz))
    if day == today { return String(localized: "gradeEntry.savedNotifyAt \(n) \(parents) \(time)") }
    if day == shiftIsoDate(today, by: 1) { return String(localized: "gradeEntry.savedNotifyTomorrow \(n) \(parents) \(time)") }
    return String(localized: "gradeEntry.savedNotifyDate \(n) \(parents) \(time) \(dayMonth(day))")
}
