import XCTest

/// [T14] Gói của bạn: từ tab Thêm mở màn Gói rồi dùng thử Pro.
@MainActor
final class PlanUITests: XCTestCase {
    override func setUp() { continueAfterFailure = false }

    private func openMore() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "account", "-uiTestScenario", "plan"]
        app.launch()
        XCTAssertTrue(app.buttons["nav.4"].waitForExistence(timeout: 30), "Không thấy tab Thêm")
        app.buttons["nav.4"].tap()
        return app
    }

    func testOpenPlanThenStartTrial() {
        let app = openMore()
        app.press(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Gói Miễn phí")).firstMatch)
        XCTAssertTrue(app.buttons["plan.trial"].waitForExistence(timeout: 15), "Không thấy nút dùng thử")
        app.see("Dùng thử Pro 14 ngày")
        app.press(app.buttons["plan.trial"])
        app.see("Đang dùng thử Pro")
        app.seePart("Đã bật Pro dùng thử, còn 14 ngày")
        app.press(app.buttons["Quay lại"])
        XCTAssertTrue(app.buttons["nav.4"].waitForExistence(timeout: 15), "Phải về tab Thêm")
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Còn 14 ngày")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Về tab Thêm phải thấy gói vừa đổi")
    }

    /// Thông báo gói mở màn Gói; Back về danh sách thông báo.
    func testNotificationOpensPlanAndBackReturnsToList() {
        let app = openMore()
        app.buttons["nav.0"].tap()
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Thông báo")).firstMatch)
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Gói Pro còn 7 ngày")).firstMatch)
        XCTAssertTrue(app.buttons["plan.trial"].waitForExistence(timeout: 15), "Phải mở màn Gói")
        app.press(app.buttons["Quay lại"])
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Gói Pro còn 7 ngày")).firstMatch.waitForExistence(timeout: 10))
    }
}
