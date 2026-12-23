import XCTest

/// UI test hermetic vào không gian phụ huynh (NA-11a), cùng ca với `ParentSpaceFlowTest` bên Android.
/// App khởi động với `-uiTestMode parent`: vai trò Phụ huynh, chưa đồng ý điều khoản, một con (xem `UITestSupport.swift`).
final class ParentSpaceUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// P01a → tick + "Đồng ý & tiếp tục" → tab Con có tên con, lớp, thẻ "Tuần này"; tab Lịch khóa.
    func testConsentThenChildTab() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent"]
        app.launch()

        XCTAssertTrue(app.staticTexts["Một bước nữa"].waitForExistence(timeout: 20), "Chưa đồng ý thì phải vào P01a")
        let accept = app.buttons["parent.consent.accept"]
        XCTAssertFalse(accept.isEnabled, "Chưa tick thì chưa bấm được")
        // Trait công tắc: XCUITest thấy là switch, không phải button.
        app.descendants(matching: .any)["parent.consent.check"].firstMatch.tap()
        XCTAssertTrue(accept.isEnabled)
        accept.tap()

        XCTAssertTrue(app.staticTexts["Nguyễn Nam ▾"].waitForExistence(timeout: 10), "Đồng ý xong phải vào tab Con")
        XCTAssertTrue(app.staticTexts["Toán 9A · Cô Minh Hạnh"].exists)
        XCTAssertTrue(app.staticTexts["Tuần này"].exists)
        XCTAssertTrue(app.staticTexts["Có mặt 1/1"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["nav.1"].isEnabled, "Tab Lịch khóa")
    }
}
