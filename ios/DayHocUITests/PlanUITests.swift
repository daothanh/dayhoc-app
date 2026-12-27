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

    /// Tạo lớp thứ tư: "Để sau" giữ nguyên form, bật dùng thử thì lớp tự lưu.
    func testCreateClassOverLimitThenTrialSavesIt() {
        let app = openMore()
        app.buttons["nav.2"].tap()
        app.press(app.buttons["+ Tạo lớp mới"])
        let name = app.textFields["classForm.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 15))
        name.enter("Toán nâng cao")
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Chọn môn")).firstMatch)
        app.press(app.buttons["Toán"].firstMatch)
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Chọn khối")).firstMatch)
        app.press(app.buttons["9"].firstMatch)
        app.press(app.buttons["Xóa buổi 1"])
        app.press(app.buttons["classForm.submit"])
        app.see("Gói Miễn phí mở tối đa 3 lớp")
        app.press(app.buttons["planLimit.later"])
        app.gone("Gói Miễn phí mở tối đa 3 lớp")
        XCTAssertTrue(name.waitUntil("value == %@", "Toán nâng cao"), "Để sau phải giữ nguyên form")
        app.press(app.buttons["classForm.submit"])
        app.press(app.buttons["planLimit.primary"])
        app.seePart("Đã bật Pro")
        app.see("Toán nâng cao")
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
