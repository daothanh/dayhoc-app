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
