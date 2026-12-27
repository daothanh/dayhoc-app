import XCTest

/// UI test chạm thông báo mở đúng buổi học (T04) và kỳ học phí (T10), Back về danh sách.
/// `-uiTestMode fees-claims`, kịch bản `notif-targets` trong `UITestClaims.swift`.
final class NotificationTargetUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testAbsenceNotificationOpensAttendanceAndBackReturnsToList() {
        let app = launch()
        openNotifications(app)
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "báo vắng")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Phải có thông báo báo vắng")
        app.press(row)
        XCTAssertTrue(app.staticTexts["Toán 9A"].waitForExistence(timeout: 10), "Phải mở điểm danh buổi Toán 9A")
        app.press(app.buttons["Quay lại"])
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Quay lại phải về danh sách thông báo")
    }

    func testBillingNotificationOpensFeesPeriod() {
        let app = launch()
        openNotifications(app)
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Học phí tháng 11")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Phải có thông báo học phí sẵn sàng")
        app.press(row)
        XCTAssertTrue(app.staticTexts["Kỳ tháng 11/2026"].waitForExistence(timeout: 10), "Phải mở kỳ tháng 11/2026")
    }

    /// Mở kỳ là đóng mọi màn bên dưới: đang sửa số tiền thì hỏi trước.
    func testBillingNotificationAsksBeforeDroppingUnsavedWork() {
        let app = launch()
        app.press(app.buttons["nav.3"])
        app.press(app.staticTexts["Học viên Một"].firstMatch)
        app.press(app.buttons["transfer.open"])
        let amount = app.textFields["transfer.amount"]
        app.replaceText(amount, "1000000")
        XCTAssertTrue(app.buttons["Xác nhận đã nhận 1.000.000 đồng"].waitForExistence(timeout: 10))

        postSignal("push-claim")
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Học phí tháng 11")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 20), "Push mở danh sách thông báo phủ lên")
        app.press(row)
        app.press(app.buttons["notifications.discard.stay"])
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["Xác nhận đã nhận 1.000.000 đồng"].waitForExistence(timeout: 10), "Ở lại thì số đang nhập phải còn")

        postSignal("push-claim")
        XCTAssertTrue(row.waitForExistence(timeout: 20))
        app.press(row)
        app.press(app.buttons["notifications.discard.confirm"])
        XCTAssertTrue(app.staticTexts["Kỳ tháng 11/2026"].waitForExistence(timeout: 10), "Đồng ý bỏ thì mở kỳ")
    }

    /// Push của vai trò kia: đổi vai trò ngay khi không có gì để mất, đang nhập dở thì hỏi trước.
    func testPushOfTheOtherRoleSwitchesAndAsksWhenDirty() {
        let app = launch("two-roles")
        app.press(app.buttons["nav.3"])
        app.press(app.staticTexts["Học viên Một"].firstMatch)
        app.press(app.buttons["transfer.open"])
        app.replaceText(app.textFields["transfer.amount"], "1000000")
        let typed = app.buttons["Xác nhận đã nhận 1.000.000 đồng"]
        XCTAssertTrue(typed.waitForExistence(timeout: 10))

        postSignal("push-parent")
        XCTAssertTrue(app.staticTexts["Chuyển sang vai trò Phụ huynh?"].waitForExistence(timeout: 10))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "push-switch"
        shot.lifetime = .keepAlways
        add(shot)
        app.press(app.buttons["push.switch.stay"])
        XCTAssertTrue(app.staticTexts["Chuyển sang vai trò Phụ huynh?"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(typed.exists, "Ở lại thì số đang nhập phải còn")

        // Màn Thông báo phủ lên trên: hộp hỏi vẫn ở trên cùng, đổi xong thì màn phủ cũng đóng.
        postSignal("push-claim")
        XCTAssertTrue(app.staticTexts["Bằng số còn nợ"].waitForExistence(timeout: 20), "Lần báo của push phủ lên, số chưa sửa")
        postSignal("push-parent")
        app.press(app.buttons["push.switch.confirm"])
        XCTAssertTrue(app.buttons["Vai trò Phụ huynh"].waitForExistence(timeout: 10), "Phải sang không gian phụ huynh")
        XCTAssertTrue(app.buttons["nav.3"].isSelected, "Mở tab Thông báo của phụ huynh")

        // Không có gì để mất: sang lại vai trò giáo viên và mở đúng lần báo, không hỏi.
        postSignal("push-claim")
        XCTAssertTrue(app.staticTexts["Bằng số còn nợ"].waitForExistence(timeout: 20))
    }

    private func openNotifications(_ app: XCUIApplication) {
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 20))
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Thông báo")).firstMatch)
    }

    private func launch(_ scenario: String = "notif-targets") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-claims", "-uiTestScenario", scenario]
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        return app
    }
}
