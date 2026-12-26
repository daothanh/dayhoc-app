import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `LineDescriptionTest` bên Android.
struct LineDescriptionTests {
    @Test(arguments: [
        ("session", "Buổi 2026-12-19", "Buổi 19/12"),
        ("session", "Buổi 2027-01-05 (không tính)", "Buổi 05/01 (không tính)"),
        ("session", "Buổi 2026-12-19 (chưa điểm danh, không tính)", "Buổi 19/12 (chưa điểm danh, không tính)"),
        // Dòng buổi không có ngày thì giữ nguyên.
        ("session", "12 buổi", "12 buổi"),
        ("session", "Buổi 19/12", "Buổi 19/12"),
        // Dòng khác và loại lạ giữ nguyên mô tả giáo viên gõ.
        ("discount", "Bù buổi 2026-12-19", "Bù buổi 2026-12-19"),
        ("loai_moi", "Bù buổi 2026-12-19", "Bù buổi 2026-12-19"),
    ])
    func sessionLineShowsDayMonth(kind: String, description: String, expected: String) {
        #expect(lineDescription(kind: kind, description) == expected)
    }
}
