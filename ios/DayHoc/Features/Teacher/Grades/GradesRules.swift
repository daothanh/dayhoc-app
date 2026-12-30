import Foundation

let gradeNameMax = 120
let gradeScaleMax = 100
let gradeWeightMax = 10

/// Theo thứ tự ô chọn ở form (Figma G05).
let gradeKinds: [(kind: String, title: LocalizedStringResource)] = [
    ("homework", "grades.kind.homework"), ("test", "grades.kind.test"), ("mock_exam", "grades.kind.mockExam"),
]

/// "19:40, 12/11" cho câu "Đang xem bản tải lúc …".
func savedAtText(_ at: Date, _ tz: TimeZone) -> String {
    "\(formatTime(at, tz)), \(dayMonth(dayString(at, tz)))"
}

/// Hai dòng phụ của một đầu điểm: "Kiểm tra · 05/11/2026 · hệ số 1" và "Thang 10 · 19 em có điểm, gồm 1 em đã rời lớp".
func gradeItemSubtitle(_ d: GradeItemDTO) -> String {
    let kind = gradeKinds.first { $0.kind == d.kind }.map { String(localized: $0.title) }
    let graded = if d.gradedCount == 0 {
        String(localized: "grades.item.none")
    } else if d.gradedLeftCount == 0 {
        String(localized: "grades.item.graded \(d.gradedCount)")
    } else {
        String(localized: "grades.item.gradedLeft \(d.gradedCount) \(d.gradedLeftCount)")
    }
    return [kind, gradeDay(d.date), String(localized: "grades.item.weight \(formatDecimal(d.weight))")].compactMap(\.self).joined(separator: " · ")
        + "\n" + String(localized: "grades.item.scale \(formatDecimal(d.scale))") + " · " + graded
}

/// "05/11/2026"; sai định dạng thì giữ nguyên.
func gradeDay(_ iso: String) -> String { parseIsoDate(iso).map(dmyFormat.string) ?? iso }

/// Dòng phụ của "Xóa đầu điểm": số em có điểm, gồm em đã rời lớp.
func gradedNow(_ d: GradeItemDTO) -> String {
    if d.gradedCount == 0 { return String(localized: "gradeForm.delete.none") }
    if d.gradedLeftCount == 0 { return String(localized: "gradeForm.delete.graded \(d.gradedCount)") }
    return String(localized: "gradeForm.delete.gradedLeft \(d.gradedCount) \(d.gradedLeftCount)")
}

/// Nội dung hộp thoại xóa (Figma G07).
func deleteBody(_ d: GradeItemDTO) -> String {
    let counted = gradedNow(d) + "."
    if d.gradedCount > 0 { return counted + " " + String(localized: "gradeForm.delete.warning") }
    if d.commentCount > 0 { return counted + " " + String(localized: "gradeForm.delete.comments \(d.commentCount)") }
    return counted
}

/// Nội dung form; số giữ dạng chữ đang gõ, `date` là `YYYY-MM-DD`.
struct GradeFields: Codable, Hashable, Sendable {
    var name = ""
    var kind = "test"
    var date: String
    var scale = "10"
    var weight = "1"
}

func gradeFields(of d: GradeItemDTO, today: String) -> GradeFields {
    GradeFields(name: d.name, kind: d.kind, date: parseIsoDate(d.date) == nil ? today : d.date, scale: formatDecimal(d.scale), weight: formatDecimal(d.weight))
}

/// Theo thứ tự trên form: ô đầu tiên có lỗi được cuộn tới.
enum GradeField: CaseIterable { case name, scale, weight }

enum GradeFieldError { case nameEmpty, nameLong, range, decimals }

func gradeErrors(_ f: GradeFields) -> [GradeField: GradeFieldError] {
    var errors: [GradeField: GradeFieldError] = [:]
    let name = f.name.trimmingCharacters(in: .whitespacesAndNewlines)
    // Máy chủ đếm theo UTF-16.
    if name.isEmpty { errors[.name] = .nameEmpty } else if name.utf16.count > gradeNameMax { errors[.name] = .nameLong }
    errors[.scale] = decimalError(f.scale, max: gradeScaleMax)
    errors[.weight] = decimalError(f.weight, max: gradeWeightMax)
    return errors
}

func firstGradeError(_ f: GradeFields) -> GradeField? {
    let errors = gradeErrors(f)
    return GradeField.allCases.first { errors[$0] != nil }
}

private func decimalError(_ text: String, max: Int) -> GradeFieldError? {
    if let comma = text.firstIndex(of: ","), text[comma...].count > 3 { return .decimals }
    guard let n = decimalOf(text), n > 0, n <= Double(max) else { return .range }
    return nil
}

func decimalOf(_ text: String) -> Double? { Double(text.replacing(",", with: ".")) }

/// Chữ của ô số: nhận cả chấm và phẩy, luôn trả về phẩy; phẩy thứ hai trở đi bị bỏ.
func decimalInput(_ text: String) -> String {
    var out = ""
    for ch in text.replacing(".", with: ",") where ("0"..."9").contains(ch) || (ch == "," && !out.contains(",")) { out.append(ch) }
    // Dư chỗ để số quá lớn hoặc quá nhiều số lẻ vẫn thấy lỗi, không bị cắt thành số hợp lệ.
    return String(out.prefix(8))
}

/// Có ký tự phải bỏ khỏi ô số ngay lúc đang gõ (phẩy thứ hai, chữ); dấu chấm thì không, rời ô mới đổi thành phẩy.
func dropsDecimalInput(_ typed: String) -> Bool { decimalInput(typed) != typed.replacing(".", with: ",") }

/// Body tạo (`base` `nil`: đủ trường) hoặc sửa (chỉ trường đổi). `nil` = form còn lỗi.
func gradeBody(_ base: GradeItemDTO?, _ f: GradeFields) -> GradeItemBody? {
    guard gradeErrors(f).isEmpty else { return nil }
    let name = f.name.trimmingCharacters(in: .whitespacesAndNewlines)
    let (scale, weight) = (decimalOf(f.scale), decimalOf(f.weight))
    return GradeItemBody(
        name: name == base?.name ? nil : name, kind: f.kind == base?.kind ? nil : f.kind, date: f.date == base?.date ? nil : f.date,
        scale: scale == base?.scale ? nil : scale, weight: weight == base?.weight ? nil : weight
    )
}

/// Form sau khi lệnh `sent` (soạn từ bản `base`, `nil` = tạo) được lưu thành `server`: ô giáo viên sửa thêm từ lúc gửi giữ nguyên, ô khác
/// lấy theo máy chủ để không ghi đè điều máy khác vừa đổi.
func afterSaved(_ f: GradeFields, base: GradeItemDTO?, sent: GradeItemBody, server: GradeItemDTO) -> GradeFields {
    var was = base ?? server
    was.name = sent.name ?? was.name
    was.kind = sent.kind ?? was.kind
    was.date = sent.date ?? was.date
    was.scale = sent.scale ?? was.scale
    was.weight = sent.weight ?? was.weight
    guard let edited = gradeBody(was, f) else { return f }
    var now = gradeFields(of: server, today: f.date)
    if edited.name != nil { now.name = f.name }
    if edited.kind != nil { now.kind = f.kind }
    if edited.date != nil { now.date = f.date }
    if edited.scale != nil { now.scale = f.scale }
    if edited.weight != nil { now.weight = f.weight }
    return now
}

/// Câu trả lời chắc chắn cho một lệnh mà lần gửi trước chưa rõ kết quả: máy chủ đã tra khóa rồi mới từ chối. Mất mạng, 401, 402, 403,
/// 429, 5xx, `IDEMPOTENCY_IN_PROGRESS` không nói gì về lần gửi trước.
func settlesLostWrite(_ e: APIError) -> Bool {
    e.kind == .http && (e.status == 404 || e.status == 422 || e.status == 409 && e.code != "IDEMPOTENCY_IN_PROGRESS")
}
