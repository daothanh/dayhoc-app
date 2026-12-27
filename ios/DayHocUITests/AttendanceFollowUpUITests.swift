import XCTest

/// UI test lưu điểm danh làm lệch học phí đã chốt (W17), cùng ca với `AttendanceFollowUpFlowTest` bên Android.
/// `-uiTestMode attendance-note`, scenario `follow-up-…`.
final class AttendanceFollowUpUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// D2-51.
    func testNoLaterPeriodOpensDebts() {
        let app = save("follow-up-hand")
        app.see("Đã lưu. Học phí Nguyễn Văn An lệch 200.000 đ")
        app.seePart("Em không còn kỳ sau để trừ. Hãy tự xử lý với phụ huynh.")
        app.press(app.buttons["followup.openDebts"])
        XCTAssertTrue(app.buttons["Lưu điểm danh"].waitForNonExistence(timeout: 10))
        // Công nợ của đúng em đó (máy chủ giả đặt tên s1 là "Học viên Một"), quay lại không còn màn điểm danh.
        app.see("Học viên Một")
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Lưu điểm danh"].exists)
    }

    /// D2-51.
    func testLaterPeriodOnlyToasts() {
        let app = save("follow-up-later")
        app.see("Đã lưu. Nguyễn Văn An: sẽ trừ vào hóa đơn tháng 12.")
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["followup.close"].exists)
    }

    func testStudentNoLongerInClassIsNamed() {
        let app = save("follow-up-gone")
        app.seePart("Chưa lưu điểm danh của Trần Thị Bình buổi")
        app.press(app.buttons["followup.close"])
        XCTAssertTrue(app.buttons["Lưu điểm danh"].waitForNonExistence(timeout: 10))
    }

    func testTodayCardStaysUntilRead() {
        let app = launch("follow-up-card")
        app.seePart("Đã lưu. Học phí 2 em bị lệch")
        app.press(app.buttons["followup.read"])
        XCTAssertTrue(app.buttons["followup.read"].waitForNonExistence(timeout: 10))
    }

    private func launch(_ scenario: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "attendance-note", "-uiTestScenario", scenario]
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 30))
        return app
    }

    private func save(_ scenario: String) -> XCUIApplication {
        let app = launch(scenario)
        app.press(app.buttons["Điểm danh"])
        app.press(app.buttons["Lưu điểm danh"])
        return app
    }
}
