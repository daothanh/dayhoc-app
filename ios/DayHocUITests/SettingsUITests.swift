import XCTest

/// Cài đặt chung (T18, T19) từ tab Thêm và hộp Thông tư 29. Cùng luồng với `SettingsFlowTest`, `ClassWarningFlowTest` bên Android.
@MainActor
final class SettingsUITests: XCTestCase {
    override func setUp() { continueAfterFailure = false }

    private func openMore() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "account"]
        app.launch()
        XCTAssertTrue(app.buttons["nav.4"].waitForExistence(timeout: 30), "Không thấy tab Thêm")
        app.buttons["nav.4"].tap()
        return app
    }

    private func row(_ app: XCUIApplication, _ title: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
    }

    func testAddOffsetThenTurnDunningOff() {
        let app = openMore()
        app.press(row(app, "Nhắc nợ tự động"))
        app.see("Quá hạn 3 ngày")
        app.press(row(app, "Quá hạn 3 ngày"))
        app.see("Học phí của em Nam đã quá hạn.")
        app.press(app.buttons["Đóng"].firstMatch)

        app.press(app.buttons["+ Thêm mốc nhắc"])
        XCTAssertTrue(app.textFields["dunning.days"].waitForExistence(timeout: 15))
        app.textFields["dunning.days"].enter("3")
        app.press(app.buttons["Thêm mốc"])
        XCTAssertTrue(app.textFields["dunning.days"].exists, "Mốc trùng thì sheet không đóng")
        app.textFields["dunning.days"].enter("0")
        app.press(app.buttons["Thêm mốc"])
        app.see("Quá hạn 30 ngày")

        app.press(app.switches["settings.toggle"])
        app.press(app.buttons["settings.save"])
        app.press(app.buttons["dialog.confirm"])
        app.seePart("Đã tắt nhắc nợ")
        app.press(app.buttons["Quay lại"])
        XCTAssertTrue(row(app, "Nhắc nợ tự động, Đang tắt").waitForExistence(timeout: 15))
    }

    func testChangeQuietHoursThenLeaveAsksFirst() {
        let app = openMore()
        app.press(row(app, "Giờ yên lặng"))
        app.press(app.buttons["Bắt đầu, 21:30"])
        app.pickerWheels.element(boundBy: 0).adjust(toPickerWheelValue: "22")
        app.press(app.buttons["Chọn"])
        app.see("Bắt đầu, 22:30")
        app.press(app.buttons["Quay lại"])
        app.press(app.buttons["dialog.stay"])
        app.press(app.buttons["settings.save"])
        app.seePart("Đã lưu giờ yên lặng")
        app.press(app.buttons["Quay lại"])
        app.seePart("22:30 đến 07:00 hôm sau")
    }

    func testClassWarningRetriesThenStaysAcknowledged() {
        let app = XCUIApplication.openStudents("class-warning")
        app.see("Lớp tiểu học môn văn hóa bị hạn chế")
        app.press(app.buttons["classWarning.confirm"])
        app.see("Chưa lưu được xác nhận. Thử lại.")
        app.press(app.buttons["classWarning.confirm"])
        app.gone("Lớp tiểu học môn văn hóa bị hạn chế")
    }

    /// Tạo lớp tiểu học tới lúc hộp Thông tư 29 hiện.
    private func createPrimaryClass() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "students", "-uiTestScenario", "class-warning"]
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.buttons["+ Tạo lớp mới"])
        let name = app.textFields["classForm.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 15))
        name.enter("Toán 4")
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Chọn môn")).firstMatch)
        app.press(app.buttons["Toán"].firstMatch)
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Chọn khối")).firstMatch)
        app.press(app.buttons["4"].firstMatch)
        app.press(app.buttons["Xóa buổi 1"])
        app.press(app.buttons["classForm.submit"])
        app.seePart("Đã tạo lớp Toán 4.")
        return app
    }

    /// Trả lời xong (máy chủ giả vẫn báo chưa xác nhận): vào thẳng lớp vừa tạo, không hỏi lại ngay.
    func testCreatePrimaryClassOpensItWithoutAskingTwice() {
        let app = createPrimaryClass()
        app.press(app.buttons["classWarning.confirm"])
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 15), "Phải vào lớp vừa tạo")
        app.see("Toán 4")
        XCTAssertFalse(app.buttons["classWarning.confirm"].waitForExistence(timeout: 3), "Vừa hỏi ở màn tạo thì không hỏi lại")
    }

    func testCreatePrimaryClassEditOpensForm() {
        let app = createPrimaryClass()
        app.press(app.buttons["classWarning.edit"])
        XCTAssertTrue(app.buttons["Lưu thay đổi"].waitForExistence(timeout: 15), "Phải mở màn sửa lớp")
        XCTAssertTrue(app.textFields["classForm.name"].waitUntil("value == %@", "Toán 4"))
        app.buttons["Đóng"].tap()
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 15), "Đóng màn sửa phải về chi tiết lớp vừa tạo")
    }
}
