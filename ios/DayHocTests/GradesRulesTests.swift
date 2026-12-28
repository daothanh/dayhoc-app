import Foundation
import Testing
@testable import DayHoc

private let form = GradeFields(name: "Kiểm tra 15 phút", date: "2026-11-12")

private func with(_ f: GradeFields = form, _ edit: (inout GradeFields) -> Void) -> GradeFields {
    var f = f
    edit(&f)
    return f
}

private func json(_ body: GradeItemBody?) throws -> String? { try body.map { try String(decoding: $0.payload, as: UTF8.self) } }

/// Cùng ca kiểm thử với `GradesRulesTest` bên Android.
struct GradesRulesTests {
    @Test("Dòng đầu điểm có loại, ngày, hệ số, thang, số em gồm em đã rời lớp")
    func subtitle() {
        #expect(gradeItemSubtitle(gradeItem()) == "Kiểm tra · 05/11/2026 · hệ số 1\nThang 10 · Chưa nhập điểm")
        #expect(gradeItemSubtitle(gradeItem(kind: "mock_exam", date: "2026-10-31", scale: 100, weight: 1.5, graded: 17))
            == "Thi thử · 31/10/2026 · hệ số 1,5\nThang 100 · 17 em có điểm")
        #expect(gradeItemSubtitle(gradeItem(kind: "homework", scale: 8.25, graded: 19, left: 1))
            == "Bài tập · 05/11/2026 · hệ số 1\nThang 8,25 · 19 em có điểm, gồm 1 em đã rời lớp")
        // Chỉ có nhận xét vẫn là chưa nhập điểm.
        #expect(gradeItemSubtitle(gradeItem(comments: 3)).hasSuffix("Chưa nhập điểm"))
    }

    @Test("Loại lạ, ngày hỏng và trường lạ không làm hỏng danh sách")
    func unknownValues() throws {
        #expect(gradeItemSubtitle(gradeItem(kind: "quiz_v9", date: "abc")) == "abc · hệ số 1\nThang 10 · Chưa nhập điểm")
        let text = #"{"items":[{"id":"g1","classId":"c1","name":"A","kind":"quiz_v9","date":"2026-11-05","scale":10,"weight":1.5,"moi":true}]}"#
        let d = try JSONDecoder().decode(GradeItemListDTO.self, from: Data(text.utf8)).items.single
        #expect(d == GradeItemDTO(id: "g1", name: "A", kind: "quiz_v9", date: "2026-11-05", scale: 10, weight: 1.5))
        #expect(d?.scaleLocked == false)
    }

    @Test("Hộp thoại xóa nêu số em, em đã rời lớp, nhận xét")
    func deleteText() {
        #expect(deleteBody(gradeItem()) == "Chưa em nào có điểm.")
        #expect(deleteBody(gradeItem(comments: 3)) == "Chưa em nào có điểm. 3 nhận xét đã ghi cũng bị xóa.")
        let warning = "Phụ huynh sẽ không còn thấy điểm và nhận xét này, trung bình của các em được tính lại. Xóa rồi không lấy lại được."
        #expect(deleteBody(gradeItem(graded: 15, comments: 3)) == "15 em đang có điểm. \(warning)")
        #expect(deleteBody(gradeItem(graded: 19, left: 1)) == "19 em đang có điểm, gồm 1 em đã rời lớp. \(warning)")
    }

    @Test("A1 mặc định Kiểm tra, thang 10, hệ số 1 và giới hạn từng ô")
    func defaultsAndLimits() {
        let blank = GradeFields(date: "2026-11-12")
        #expect([blank.name, blank.kind, blank.scale, blank.weight] == ["", "test", "10", "1"])
        #expect(gradeErrors(with { $0.name = "  " }) == [.name: .nameEmpty])
        #expect(gradeErrors(with { $0.name = String(repeating: "a", count: 120) + " " }).isEmpty)
        #expect(gradeErrors(with { $0.name = String(repeating: "a", count: 121) })[.name] == .nameLong)
        for ok in ["100", "0,01", "8,25", "5,", ",5"] { #expect(gradeErrors(with { $0.scale = ok }).isEmpty, "\(ok)") }
        for bad in ["", ",", "0", "0,00", "100,01", "101"] { #expect(gradeErrors(with { $0.scale = bad })[.scale] == .range, "\(bad)") }
        #expect(gradeErrors(with { $0.scale = "9,125" })[.scale] == .decimals)
        #expect(gradeErrors(with { $0.weight = "10" }).isEmpty)
        #expect(gradeErrors(with { $0.weight = "10,5" })[.weight] == .range)
        // Cuộn tới ô lỗi đầu tiên theo thứ tự trên form.
        #expect(firstGradeError(with { ($0.name, $0.scale, $0.weight) = ("", "0", "0") }) == .name)
        #expect(firstGradeError(with { ($0.scale, $0.weight) = ("0", "0") }) == .scale)
        #expect(firstGradeError(with { $0.weight = "0" }) == .weight)
    }

    @Test("Ô số nhận chấm và phẩy, luôn hiện phẩy")
    func decimals() {
        #expect(decimalInput("8.25") == "8,25")
        #expect(decimalInput("8,2,5") == "8,25")
        #expect(decimalInput("1a0 -") == "10")
        #expect(decimalInput("1.000") == "1,000")
    }

    @Test("Lúc đang gõ chỉ viết lại ô số khi có ký tự phải bỏ, dấu chấm để tới khi rời ô")
    func decimalsWhileTyping() {
        for kept in ["", "8", "8.", "8.5", "8,5", "100.5"] { #expect(!dropsDecimalInput(kept), "\(kept)") }
        for dropped in ["8,5,", "8.5.", "8a", "8 ", "123456789"] { #expect(dropsDecimalInput(dropped), "\(dropped)") }
    }

    @Test("Tạo gửi đủ trường, sửa chỉ gửi trường đổi")
    func bodies() throws {
        #expect(try json(gradeBody(nil, form)) == #"{"date":"2026-11-12","kind":"test","name":"Kiểm tra 15 phút","scale":10,"weight":1}"#)
        let base = gradeItem()
        let same = gradeFields(of: base, today: "2026-11-12")
        #expect(try json(gradeBody(base, same)) == "{}")
        // Cùng giá trị nhưng gõ khác thì không phải là đổi.
        #expect(try json(gradeBody(base, with(same) { ($0.name, $0.scale) = (" Kiểm tra 15 phút ", "10,0") })) == "{}")
        #expect(try json(gradeBody(base, with(same) { ($0.kind, $0.weight) = ("homework", "2,5") })) == #"{"kind":"homework","weight":2.5}"#)
        #expect(gradeBody(base, with(same) { $0.weight = "0" }) == nil)
        // Loại lạ của máy chủ: giữ nguyên khi giáo viên không đổi.
        let odd = gradeItem(kind: "quiz_v9")
        #expect(try json(gradeBody(odd, gradeFields(of: odd, today: "2026-11-12"))) == "{}")
    }

    @Test("Chỉ 404, 422, 409 không phải đang xử lý mới cho biết kết quả lần gửi trước")
    func settling() {
        for (status, code) in [(404, "NOT_FOUND"), (422, "VALIDATION_FAILED"), (409, "CONFLICT_STALE"), (409, "GRADE_ITEM_HAS_GRADES")] {
            #expect(settlesLostWrite(httpError(status, code)), "\(code)")
        }
        for (status, code) in [(401, "TOKEN_EXPIRED"), (402, "READONLY_PLAN_LIMIT"), (403, "FORBIDDEN"), (409, "IDEMPOTENCY_IN_PROGRESS"),
                               (429, "RATE_LIMITED"), (500, ""), (503, "SERVICE_UNAVAILABLE")] {
            #expect(!settlesLostWrite(httpError(status, code)), "\(status)")
        }
        #expect(!settlesLostWrite(APIError(kind: .offline)))
        #expect(!settlesLostWrite(APIError(kind: .timeout)))
    }

    @Test("Giờ tải bản lưu theo múi giờ lớp")
    func savedAt() throws {
        let at = try Date("2026-11-12T12:40:00Z", strategy: .iso8601)
        #expect(savedAtText(at, TimeZone(identifier: "Asia/Ho_Chi_Minh")!) == "19:40, 12/11")
    }
}
