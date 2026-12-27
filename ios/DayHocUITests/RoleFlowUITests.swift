import XCTest

/// UI test hermetic chip vai trò (C20) → T00 → "Thêm vai trò" (T01c), cùng ca với `RoleFlowTest` bên Android (D1-13, D1-14).
/// `classes`: chỉ có vai trò Giáo viên; `role-picker`: chưa có vai trò; `role-student`: Giáo viên và Học sinh (xem `UITestSupport.swift`).
final class RoleFlowUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testSingleRoleChipOpensAddRoleWithoutStudentThenBack() {
        let app = launch("classes")
        openSwitcher(app)
        XCTAssertTrue(app.staticTexts["Cô Lan"].exists, "T00 phải có dòng vai trò đang dùng")
        capture(app, "T00")

        app.buttons["Thêm vai trò"].tap()
        XCTAssertTrue(app.staticTexts["Bạn là…?"].waitForExistence(timeout: 10), "Phải mở màn chọn vai trò")
        XCTAssertTrue(app.staticTexts["Đang có"].exists, "Vai trò Giáo viên phải ghi Đang có")
        XCTAssertTrue(app.buttons["role.parent"].exists)
        XCTAssertFalse(app.buttons["role.student"].exists, "Chưa có vai trò Học sinh thì không thấy thẻ")
        capture(app, "T01c")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Bạn là…?"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(chip(app, "Giáo viên").isHittable, "Quay lại phải thấy lại chip")
    }

    /// Kiểm khói năm tab; chạy cả với cấu hình Release để bắt lỗi chỉ có ở bản tối ưu (xem README).
    func testFiveTeacherTabsOpen() {
        let app = launch("fees")
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 20))
        for i in 0..<5 {
            let tab = app.buttons["nav.\(i)"]
            tab.tap()
            let selected = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isSelected == true"), object: tab)
            XCTAssertEqual(XCTWaiter().wait(for: [selected], timeout: 10), .completed, "Tab \(i) phải mở")
            capture(app, "tab-\(i)")
        }
        XCTAssertEqual(app.state, .runningForeground)
    }

    func testNewUserDoesNotSeeStudent() {
        let app = launch("role-picker")
        XCTAssertTrue(app.staticTexts["Bạn là…?"].waitForExistence(timeout: 15))
        for role in ["tenant_owner", "parent", "centerOwner"] {
            XCTAssertTrue(app.buttons["role.\(role)"].exists, "Phải có thẻ \(role)")
        }
        XCTAssertFalse(app.buttons["role.student"].exists, "Người mới không thấy thẻ Học sinh")
        capture(app, "T01c-moi")
    }

    func testOwnedStudentCanBeSwitchedTo() {
        let app = launch("role-student")
        openSwitcher(app)
        app.buttons.containing(.staticText, identifier: "Học sinh").firstMatch.tap()
        XCTAssertTrue(chip(app, "Học sinh").waitForExistence(timeout: 10), "Phải sang không gian Học sinh")
    }

    func testOwnedStudentOpensFromAddRole() {
        let app = launch("role-student")
        openSwitcher(app)
        app.buttons["Thêm vai trò"].tap()

        let student = app.buttons["role.student"]
        XCTAssertTrue(student.waitForExistence(timeout: 10), "Đã có vai trò Học sinh thì vẫn thấy thẻ")
        XCTAssertTrue(student.label.contains("Đang có"))
        student.tap()
        app.buttons["role.continue"].tap()
        XCTAssertTrue(chip(app, "Học sinh").waitForExistence(timeout: 10), "Phải mở không gian Học sinh")
    }

    private func launch(_ mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode]
        app.launch()
        return app
    }

    private func chip(_ app: XCUIApplication, _ role: String) -> XCUIElement { app.buttons["Vai trò \(role)"] }

    private func openSwitcher(_ app: XCUIApplication) {
        XCTAssertTrue(chip(app, "Giáo viên").waitForExistence(timeout: 15), "Không thấy chip vai trò")
        chip(app, "Giáo viên").tap()
        XCTAssertTrue(app.buttons["Thêm vai trò"].waitForExistence(timeout: 10), "Chạm chip phải mở Chuyển vai trò")
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
