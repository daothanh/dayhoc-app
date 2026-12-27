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
}
