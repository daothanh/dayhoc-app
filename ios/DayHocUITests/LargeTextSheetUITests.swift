import XCTest

/// Sheet nửa màn ở cỡ chữ lớn nhất của nhóm trợ năng: cuộn tới được nút hoặc dòng cuối, không bị che.
final class LargeTextSheetUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testInviteSheetReachesContinue() {
        let app = launch("parent-invite")
        reach(app, app.buttons["Dán link hoặc nhập mã mời"]).tap()
        let input = app.textFields["parent.invite.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        reach(app, input).tap()
        input.typeText("7k3q-z9xm")
        reach(app, app.buttons["parent.invite.continue"]).tap()
        XCTAssertTrue(app.staticTexts["Đã thêm Nguyễn Nam"].waitForExistence(timeout: 10))
    }

    func testAddStudentSheetReachesExcel() {
        let app = launch("classes")
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 20))
        app.buttons["nav.2"].tap()
        let row = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Toán 9A'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        let add = app.buttons["classDetail.addStudent"]
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        add.tap()
        let excel = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Excel'")).firstMatch
        XCTAssertTrue(excel.waitForExistence(timeout: 5))
        reach(app, excel)
    }

    func testConsentDetailsReachVersion() {
        let app = launch("parent")
        let open = app.buttons["Xem chi tiết"]
        XCTAssertTrue(open.waitForExistence(timeout: 20))
        reach(app, open).tap()
        let version = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'hiên bản'")).firstMatch
        XCTAssertTrue(version.waitForExistence(timeout: 10))
        reach(app, version)
    }

    /// App bar và thẻ buổi của Hôm nay không tràn ngang; ẩn chữ chip đồng bộ nhưng VoiceOver vẫn đọc.
    func testTodayFitsWidth() {
        let app = launch("attendance-note")
        let bell = app.buttons["Thông báo"], sync = app.images["Đã đồng bộ"]
        XCTAssertTrue(bell.waitForExistence(timeout: 20))
        XCTAssertTrue(sync.waitForExistence(timeout: 20))
        let chip = app.staticTexts["Đang dạy"].firstMatch
        XCTAssertTrue(chip.waitForExistence(timeout: 10))
        let width = app.windows.firstMatch.frame
        let role = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Giáo viên'")).firstMatch
        for (name, e) in [("chuông", bell), ("đồng bộ", sync), ("chip buổi", chip), ("chip vai trò", role), ("nút Điểm danh", app.buttons["Điểm danh"].firstMatch)] {
            XCTAssertTrue(e.frame.minX >= 0 && e.frame.maxX <= width.maxX, "\(name) tràn ngang: \(e.frame)")
        }
    }

    private func launch(_ mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode, "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        return app
    }

    /// Cuộn tới khi cả phần tử nằm trong cửa sổ.
    @discardableResult
    private func reach(_ app: XCUIApplication, _ element: XCUIElement) -> XCUIElement {
        XCTAssertTrue(element.waitForExistence(timeout: 20))
        let window = app.windows.firstMatch
        let bottom = window.frame.maxY
        // Vuốt ở nửa trên màn: nửa dưới có thể là bàn phím.
        let from = window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)), to = window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2))
        for _ in 0..<8 where !element.isHittable || element.frame.maxY > bottom { from.press(forDuration: 0.05, thenDragTo: to) }
        XCTAssertTrue(element.isHittable && element.frame.maxY <= bottom, "Phải cuộn tới được \(element)")
        return element
    }
}
