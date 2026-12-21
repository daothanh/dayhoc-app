import XCTest

/// UI test hermetic cho ghi chú từng học sinh khi điểm danh (#18, Figma A28), cùng ca với `AttendanceNoteFlowsTest` bên Android.
/// Mode `attendance-note`: máy chủ giả lưu đúng `status`/`note` của body gửi lên, mở lại T04 thấy lại giá trị đã gửi.
/// Mode `attendance-long`: 40 học sinh tên dài, học sinh 1 có ghi chú dài. Xem `UITestSupport.swift`.
@MainActor
final class AttendanceNoteUITests: XCTestCase {
    private static let longName = "Tôn Nữ Khánh Linh Phương Nguyễn Hoàng Bảo Ngọc Anh Thư"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Gõ ghi chú có khoảng trắng hai đầu → bộ đếm "20/500"; lưu → máy chủ nhận ghi chú đã cắt (mở lại: "16/500"), học sinh 2 không có ghi chú.
    func testNoteIsTrimmedAndSent() {
        let app = open(mode: "attendance-note")
        row(app, "Nguyễn Văn An").tap()
        let field = app.descendants(matching: .any)["attendance.note"]
        XCTAssertTrue(field.waitForExistence(timeout: 5), "Hàng mở phải có ô Ghi chú")
        XCTAssertTrue(app.staticTexts["Ghi chú"].exists)
        field.tap()
        field.typeText("  Đến muộn 15 phút  ")
        XCTAssertEqual(helper(app).label, "20/500")
        app.buttons["Lưu điểm danh"].tap()

        // Lưu xong T04 đóng; buổi thành "đã dạy", bấm thẻ để mở lại với dữ liệu máy chủ đã ghi.
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Hóa 10")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Điểm danh"].waitForNonExistence(timeout: 10), "Buổi phải thành đã điểm danh")
        card.tap()
        let s1 = row(app, "Nguyễn Văn An")
        XCTAssertTrue(s1.label.contains("Đến muộn 15 phút"), "Hàng thu hiện ghi chú: \(s1.label)")
        s1.tap()
        XCTAssertEqual(helper(app).label, "16/500", "Máy chủ nhận ghi chú đã cắt khoảng trắng")
        row(app, "Trần Thị Bình").tap()
        XCTAssertEqual(helper(app).label, "0/500", "Học sinh 2 không có ghi chú")
    }

    /// 40 học sinh tên dài, học sinh 1 có ghi chú dài: tên và ghi chú mỗi thứ một dòng, chip trạng thái vẫn trong màn.
    func testLongNamesAndNoteKeepLayout() {
        let app = open(mode: "attendance-long")
        let width = app.windows.firstMatch.frame.maxX
        let s1 = row(app, "\(Self.longName) 1")
        let short = row(app, "An 2")
        let s3 = row(app, "\(Self.longName) 3")
        // Hàng bấm được gộp tên, ghi chú và chip thành một phần tử: so chiều cao hàng thay cho từng dòng chữ.
        XCTAssertTrue(s1.label.contains("Muộn"), "Chip trạng thái phải có trong hàng: \(s1.label)")
        XCTAssertTrue(s1.label.contains("Đến muộn 15 phút"), "Hàng thu hiện ghi chú")
        XCTAssertLessThanOrEqual(s1.frame.maxX, width)
        XCTAssertEqual(s3.frame.height, short.frame.height, accuracy: 1, "Tên dài phải một dòng")
        XCTAssertLessThan(s1.frame.height - short.frame.height, 24, "Ghi chú dài phải một dòng")
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "\(Self.longName) 3,")).count, 1)
    }

    // MARK: - Tiện ích

    private func open(mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode]
        app.launch()
        let attend = app.buttons["Điểm danh"]
        XCTAssertTrue(attend.waitForExistence(timeout: 20), "Không thấy buổi đang dạy trên Hôm nay")
        attend.tap()
        XCTAssertTrue(app.buttons["Lưu điểm danh"].waitForExistence(timeout: 10), "Không mở được màn điểm danh")
        return app
    }

    /// Hàng học sinh: nút có nhãn bắt đầu bằng tên (nhãn gộp tên, dòng phụ, chip).
    private func row(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        let e = app.buttons.matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", name, "\(name),")).firstMatch
        XCTAssertTrue(e.waitForExistence(timeout: 10), "Không thấy hàng \(name)")
        return e
    }

    private func helper(_ app: XCUIApplication) -> XCUIElement {
        let e = app.staticTexts["attendance.note.helper"]
        XCTAssertTrue(e.waitForExistence(timeout: 5))
        return e
    }
}
