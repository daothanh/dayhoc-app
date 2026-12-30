import Foundation

// Luật thuần của điểm phía phụ huynh. Cùng ca kiểm thử với `GradesRulesTest` (parent) bên Android.

extension FamilyGradeClassDTO {
    /// Con đã rời lớp hoặc lớp đã lưu trữ. Trạng thái lạ coi như đang học.
    var old: Bool { status == "left" || status == "archived" }
}

/// Khối Điểm ở tab Con: lớp cũ xếp sau, lớp cũ không có gì thì ẩn.
func gradeClasses(_ classes: [FamilyGradeClassDTO]) -> [FamilyGradeClassDTO] {
    classes.filter { !$0.old } + classes.filter { $0.old && !$0.items.isEmpty }
}

/// Ngày của bài gần nhất không sau `today` (đều là `YYYY-MM-DD`).
func latestGradeDay(_ items: [FamilyGradeDTO], today: String) -> String? {
    items.map(\.date).filter { dayParts($0) != nil && $0 <= today }.max()
}

enum OpenedGrade: Equatable {
    case found
    /// Đầu điểm của tin đã bị xóa.
    case itemGone
    /// Lớp không còn dòng nào để xem.
    case classGone
}

/// Lớp `classId` và đầu điểm `itemId` (`nil` = không mở từ tin) còn không; `nil` = chưa có bản mới từ máy chủ nên chưa biết.
func openedGrade(_ s: FamilyGradesState, classId: String, itemId: String?) -> OpenedGrade? {
    guard let classes = s.classes, !(s.loading || s.offline || s.stale) else { return nil }
    let items = classes.first { $0.classId == classId }?.items ?? []
    if items.isEmpty { return .classGone }
    return itemId == nil || items.contains { $0.id == itemId } ? .found : .itemGone
}

func oldClassLabel(_ c: FamilyGradeClassDTO) -> String? {
    switch c.status {
    case "left": String(localized: "parent.grades.left")
    case "archived": String(localized: "parent.grades.archived")
    default: nil
    }
}

/// "Trung bình 7,0 · bài gần nhất 05/11", lớp cũ: "Đã rời lớp · Trung bình 7,0".
func gradeClassSubtitle(_ c: FamilyGradeClassDTO, today: String) -> String {
    let average = c.average.map { String(localized: "parent.grades.averageOf \(formatAverage($0))") } ?? String(localized: "parent.grades.none")
    let latest = c.old || c.average == nil ? nil : latestGradeDay(c.items, today: today).flatMap(dayParts)
    return [oldClassLabel(c), average, latest.map { String(localized: "parent.grades.latest \("\($0[2])/\($0[1])")") }].compactMap { $0 }.joined(separator: " · ")
}

/// "Kiểm tra · 05/11/2026 · hệ số 2"; hệ số 1 không ghi, ngày hỏng giữ nguyên chữ.
func gradeSubtitle(_ g: FamilyGradeDTO) -> String {
    let day = dayParts(g.date).map { "\($0[2])/\($0[1])/\($0[0])" } ?? g.date
    return [gradeKindName(g.kind), day, g.weight == 1 ? nil : String(localized: "grades.item.weight \(formatDecimal(g.weight))")]
        .compactMap { $0 }.joined(separator: " · ")
}
