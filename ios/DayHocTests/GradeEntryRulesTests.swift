import Foundation
import Testing
@testable import DayHoc

private func cell(_ id: String = "a", _ score: Double? = nil, typed: String? = nil, comment: String? = nil, written: String? = nil, willNotify: Bool = false) -> GradeCell {
    GradeCell(
        row: gradeRow(id, score, comment, willNotify: willNotify), score: typed.map { ScoreEdit(base: score, text: $0) },
        comment: written.map { CommentEdit(base: comment, text: $0) }
    )
}

private func json(_ body: GradesBody?) throws -> String { String(decoding: try #require(body).payload, as: UTF8.self) }

/// Cùng ca kiểm thử với `GradeEntryRulesTest` bên Android.
struct GradeEntryRulesTests {
    @Test("A3 giới hạn điểm theo thang và số lẻ")
    func scoreLimits() {
        #expect(scoreError("", scale: 10) == nil)
        for ok in ["0", "10", "8,5", "8,25", "8,"] { #expect(scoreError(ok, scale: 10) == nil, "\(ok)") }
        for bad in ["10,01", "12", ",", "85"] { #expect(scoreError(bad, scale: 10) == .range, "\(bad)") }
        #expect(scoreError("8,255", scale: 10) == .decimals)
        #expect(scoreError("85", scale: 100) == nil)
        #expect(scoreError("7,25", scale: 7.25) == nil)
    }

    @Test("A4 ô trống khác 0, gõ lại như cũ thì không tính là sửa")
    func dirtiness() {
        #expect(cell(typed: "0").scoreDirty)
        #expect(!cell(typed: "").scoreDirty)
        #expect(cell("a", 0, typed: "").scoreDirty)
        #expect(!cell("a", 8, typed: "8,").scoreDirty)
        #expect(!cell("a", 8.5, typed: "8,50").scoreDirty)
        #expect(cell(typed: ",").scoreDirty)
        #expect(!cell(comment: "Tốt", written: " Tốt ").commentDirty)
        #expect(!cell(written: "  ").commentDirty)
        #expect(cell(comment: "Tốt", written: "").commentDirty)
    }

    @Test("Chỉ gửi phần đã sửa kèm giá trị gốc")
    func bodyHasOnlyEdits() throws {
        let cells = [cell("a", typed: "8,5"), cell("b", 7, typed: ""), cell("c", 5, comment: "Cũ", written: " Mới "), cell("d", 9)]
        let sent = try json(gradesBody(cells, scale: 10))
        #expect(sent == #"{"cells":[{"score":{"base":null,"value":8.5},"studentId":"a"},{"score":{"base":7,"value":null},"studentId":"b"},"#
            + #"{"comment":{"base":"Cũ","value":"Mới"},"studentId":"c"}],"expectedScale":10}"#)
        // Mở lại app: giải mã rồi mã hóa lại vẫn đúng chuỗi, không thì cùng khóa khác nội dung.
        #expect(try json(JSONDecoder().decode(GradesBody.self, from: Data(sent.utf8))) == sent)
        #expect(gradesBody([cell("d", 9)], scale: 10) == nil)
    }

    @Test("Lô tối đa 500 em và 1 MB tính theo byte")
    func batchLimits() throws {
        func body(_ n: Int, _ comment: String) throws -> GradesBody { try #require(gradesBody((0..<n).map { cell("\($0)", written: comment) }, scale: 10)) }
        #expect(try !tooBig(body(500, "a")))
        #expect(try tooBig(body(501, "a")))
        #expect(try !tooBig(body(500, String(repeating: "a", count: 500))))
        // "ệ" chiếm 3 byte: cùng số ký tự nhưng vượt 1 MB khi có cả giá trị gốc.
        let heavy = (0..<400).map { cell("\($0)", comment: String(repeating: "ệ", count: 500), written: String(repeating: "ộ", count: 500)) }
        #expect(try tooBig(#require(gradesBody(heavy, scale: 10))))
    }

    @Test("Tải lại bảng giữ ô chưa lưu với giá trị gốc, phần khác theo máy chủ")
    func mergeKeepsEdits() {
        let old = [cell("a", 7, typed: "8"), cell("b", 5, typed: "5,0"), cell("c")]
        let merged = mergeRows(old, [gradeRow("a", 9, average: 6), gradeRow("b", 6), gradeRow("d", 1)])
        #expect(merged.map(\.id) == ["a", "b", "d"])
        #expect(merged[0].score == ScoreEdit(base: 7, text: "8"))
        #expect(merged[0].row.score == 9 && merged[0].row.average == 6)
        #expect(merged[1].scoreText == "6")
    }

    @Test("A17 em rời lớp lúc đang nhập vẫn còn dòng tới khi máy chủ báo")
    func mergeKeepsLeavers() {
        let merged = mergeRows([cell("a", typed: "8"), cell("b", typed: "9")], [gradeRow("a", 5, status: "left")])
        #expect(merged.map(\.id) == ["a", "b"] && merged.allSatisfy(\.row.editable))
        #expect(merged[0].row.status == "active")
    }

    @Test("A6 lệch thì giá trị gốc mới là current, chỉ hỏi phần trong fields")
    func conflictsRebase() {
        let cells = [cell("a", 7, typed: "8", comment: "Cũ", written: "Tôi"), cell("b", typed: "6")]
        let r = applyConflicts(cells, [GradeConflictDTO(studentId: "a", fields: ["score"], current: .init(score: 9, comment: "Cũ"))])
        #expect(r.conflicts == [GradeConflict(studentId: "a", parts: [.score])])
        #expect(r.cells[0].score == ScoreEdit(base: 9, text: "8"))
        #expect(r.cells[0].comment == CommentEdit(base: "Cũ", text: "Tôi"))
        #expect(openChoices(r.cells, r.conflicts) == 1)
        let theirs = [GradeConflict(studentId: "a", parts: [.score], choices: [.score: .theirs])]
        #expect(openChoices(r.cells, theirs) == 0)
        #expect(resolved(r.cells, theirs)[0].scoreText == "9" && resolved(r.cells, theirs)[0].commentText == "Tôi")
        #expect(resolved(r.cells, [GradeConflict(studentId: "a", parts: [.score], choices: [.score: .mine])])[0].scoreDirty)
    }

    @Test("A17 em vừa rời lớp thì bỏ ô, còn điểm cũ thì thành dòng chỉ xem")
    func conflictsDropLeavers() {
        let r = applyConflicts([cell("a", typed: "8"), cell("b", 5, typed: "6")], [
            GradeConflictDTO(studentId: "a", reason: "not_enrolled"), GradeConflictDTO(studentId: "b", reason: "not_enrolled", current: .init(score: 5)),
        ])
        #expect(r.left == ["Em a", "Em b"])
        #expect(r.cells.map(\.id) == ["b"])
        #expect(r.cells[0].left && !r.cells[0].row.editable && r.cells[0].scoreText == "5")
    }

    @Test("Đọc conflicts lạ hoặc hỏng thì không sập")
    func oddConflicts() {
        #expect(conflictsOf(refusal(409, "CONFLICT_STALE")) == [])
        #expect(conflictsOf(refusal(409, "CONFLICT_STALE", #"{"conflicts":"x"}"#)) == [])
        let e = refusal(409, "CONFLICT_STALE", #"{"conflicts":[{"studentId":"a","reason":"stale","fields":["score","moi"],"current":{"score":1,"comment":null},"la":1}]}"#)
        #expect(conflictsOf(e) == [GradeConflictDTO(studentId: "a", fields: ["score", "moi"], current: .init(score: 1))])
    }

    @Test("A9 nút báo phụ huynh chỉ khi điểm từ trống sang có ở em sẽ được báo")
    func notifyLabel() {
        #expect(willNotify([cell(typed: "8", willNotify: true)]))
        #expect(!willNotify([cell(typed: "8")]))
        #expect(!willNotify([cell("a", 7, typed: "8", willNotify: true)]))
        #expect(!willNotify([cell(written: "Tốt", willNotify: true)]))
        #expect(!willNotify([cell(willNotify: true)]))
    }

    @Test("Chú thích thanh lưu")
    func saveNote() {
        let two = [cell("a", typed: "8"), cell("b", written: "Tốt"), cell("c")]
        #expect(unsavedNote(two, noParents: false, short: false) == "2 em chưa lưu · Phụ huynh đã kết nối xem được ngay")
        #expect(unsavedNote(two, noParents: true, short: false) == "2 em chưa lưu")
        #expect(unsavedNote(two, noParents: false, short: true) == "2 em chưa lưu")
        #expect(unsavedNote(two + [cell("d", 5, typed: "")], noParents: false, short: false) == "3 em chưa lưu, xóa điểm 1 em")
        #expect(unsavedNote([cell()], noParents: false, short: false) == nil)
    }

    @Test("Thông báo lưu xong, giờ báo phụ huynh từ máy chủ")
    func savedMessage() throws {
        let now = try #require(parseInstant("2026-11-12T15:30:00Z")) // 22:30
        let zone = try #require(TimeZone(identifier: "Asia/Ho_Chi_Minh"))
        func text(_ parents: Int, _ at: String?) -> String { savedText(SavedSoFar(students: ["a", "b"], parents: parents, notifyAt: at), now: now, zone) }
        #expect(text(0, nil) == "Đã lưu điểm 2 em")
        #expect(text(12, nil) == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh")
        #expect(text(12, "2026-11-12T16:00:00Z") == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh lúc 23:00")
        #expect(text(12, "2026-11-13T00:00:00Z") == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh lúc 07:00 ngày mai")
        #expect(text(12, "2026-11-14T00:00:00Z") == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh lúc 07:00 14/11")
        // Giờ đã qua, hoặc sai định dạng: chỉ nói sẽ báo.
        #expect(text(12, "2026-11-12T15:00:00Z") == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh")
        #expect(text(12, "mai") == "Đã lưu điểm 2 em · sẽ báo 12 phụ huynh")
    }

    @Test("Gộp hai lần gửi thành một thông báo")
    func mergeSaved() {
        let both = SavedSoFar(students: ["a", "b"], parents: 3, notifyAt: "2026-11-13T00:00:00Z") + SavedSoFar(students: ["b", "c"], parents: 1)
        #expect(both == SavedSoFar(students: ["a", "b", "c"], parents: 4, notifyAt: "2026-11-13T00:00:00Z"))
    }

    @Test("A5 trung bình luôn một số lẻ, đúng số của máy chủ")
    func average() {
        #expect(averageText(7) == "Trung bình 7,0")
        #expect(averageText(6.3) == "Trung bình 6,3")
        #expect(averageText(nil) == "Chưa có điểm")
    }

    @Test("A14 lớp khóa khi mọi em còn học đều không sửa được")
    func locked() {
        #expect(lockedRows([gradeRow("a", editable: false), gradeRow("b", status: "left")]))
        #expect(!lockedRows([gradeRow("a"), gradeRow("b", status: "left")]))
        #expect(!lockedRows([gradeRow("b", status: "left")]))
        #expect(!lockedRows([]))
    }

    @Test("Nhận xét tối đa 500, không cắt đôi emoji")
    func commentLimit() {
        #expect(commentInput(String(repeating: "a", count: 600)) == String(repeating: "a", count: 500))
        #expect(commentInput(String(repeating: "a", count: 499) + "😀") == String(repeating: "a", count: 499))
    }

    @Test("DTO thiếu khóa mới thì mặc định an toàn")
    func defaults() throws {
        let row = try JSONDecoder().decode(GradebookRowDTO.self, from: Data(#"{"studentId":"a","fullName":"An"}"#.utf8))
        #expect(row == gradeRow("a", editable: false, name: "An"))
        #expect(try JSONDecoder().decode(PutGradesResultDTO.self, from: Data(#"{"rows":[]}"#.utf8)) == PutGradesResultDTO(rows: []))
    }
}
