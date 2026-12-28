import XCTest

/// Sổ điểm và form đầu điểm ở chữ lớn (XXXL khoảng 130%, AX5 trên 300%): không tràn ngang, gạch chân các tab thẳng hàng, nút vẫn chạm được.
/// Cùng ca với `GradesLargeTextTest` bên Android; chữ có bị cắt không thì xem ảnh đính kèm.
@MainActor
final class GradesLargeTextUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    private static let sizes = ["XXXL": "UICTContentSizeCategoryXXXL", "AX5": "UICTContentSizeCategoryAccessibilityXXXL"]

    private func openGrades(_ variants: String, _ size: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "classes", "-uiTestScenario", "grades" + variants, "-UIPreferredContentSizeCategoryName", Self.sizes[size]!]
        app.launch()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts["Toán 9A"])
        app.press(app.buttons["Điểm"])
        return app
    }

    private func inside(_ app: XCUIApplication, _ e: XCUIElement) {
        XCTAssertTrue(e.waitForExistence(timeout: 15), "\(e)")
        let screen = app.windows.firstMatch.frame
        XCTAssertTrue(e.frame.minX >= 0 && e.frame.maxX <= screen.maxX, "\(e) tràn ngang: \(e.frame)")
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func book(_ size: String) {
        let app = openGrades("+many", size)
        let long = app.buttons["grades.item.g3"]
        XCTAssertTrue(long.waitForExistence(timeout: 15))
        let tabs = ["Học sinh", "Điểm", "Cài đặt"].map { app.buttons[$0].firstMatch }
        tabs.forEach { inside(app, $0) }
        XCTAssertEqual(Set(tabs.map { $0.frame.maxY.rounded() }).count, 1, "Gạch chân các tab phải thẳng hàng")
        shot(app, "\(size)-so-diem")
        app.reveal(long)
        inside(app, long)
        inside(app, app.buttons["grades.add"])
        XCTAssertTrue(app.buttons["grades.add"].isHittable)
        shot(app, "\(size)-so-diem-cuon")
    }

    private func form(_ size: String) {
        let app = openGrades("+graded", size)
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        let (scale, weight) = (app.textFields["gradeForm.scale"], app.textFields["gradeForm.weight"])
        XCTAssertTrue(scale.waitForExistence(timeout: 15))
        postSignal("offline")
        app.see("Cần có mạng để lưu.")
        inside(app, app.buttons["gradeForm.save"])
        XCTAssertGreaterThanOrEqual(weight.frame.minY, scale.frame.maxY, "Chữ lớn thì hai ô số xếp dọc")
        for e in [app.textFields["gradeForm.name"], app.buttons["Thi thử"], app.buttons["gradeForm.date"], scale, weight] {
            app.reveal(e, above: app.buttons["gradeForm.save"])
            inside(app, e)
        }
        shot(app, "\(size)-form")
        XCTAssertFalse(app.buttons["gradeForm.delete"].isEnabled)
        postSignal("online")
        app.pressAboveBar(app.buttons["gradeForm.delete"], bar: app.buttons["gradeForm.save"])
        for id in ["dialog.stay", "dialog.confirm"] {
            inside(app, app.buttons[id])
            XCTAssertTrue(app.buttons[id].isHittable)
        }
        shot(app, "\(size)-hop-xoa")
    }

    func testBookAtXXXL() { book("XXXL") }
    func testBookAtLargestText() { book("AX5") }
    func testFormAtXXXL() { form("XXXL") }
    func testFormAtLargestText() { form("AX5") }

    /// Dòng báo nằm trong phần cuộn và tự cuộn tới, không che hết form.
    func testProblemIsReachableAtLargestText() {
        let app = openGrades("+one+lost", "AX5")
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        app.replaceText(app.textFields["gradeForm.name"], "Tên mới")
        app.press(app.buttons["gradeForm.save"])
        let banner = app.staticTexts["Chưa rõ đã lưu chưa"]
        inside(app, banner)
        XCTAssertTrue(banner.isHittable)
        shot(app, "AX5-chua-ro")
        app.press(app.buttons["gradeForm.save"])
        app.see("Đã lưu đầu điểm")
    }
}
