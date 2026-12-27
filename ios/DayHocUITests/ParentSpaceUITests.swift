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

    /// C18 có 4 con: nút cuối hiện ngay, không phải cuộn.
    func testPickerWithFourChildrenShowsAddChild() {
        let app = openPicker(children: 4)
        let add = app.buttons["parent.addChild"]
        XCTAssertTrue(add.waitForExistence(timeout: 5) && add.isHittable, "Nút Kết nối thêm con phải thấy ngay")
        XCTAssertLessThanOrEqual(add.frame.maxY, app.windows.firstMatch.frame.maxY)
    }

    /// C18 có 15 con: cuộn tới được nút cuối và bấm được.
    func testPickerWithManyChildrenScrollsToAddChild() {
        let app = openPicker(children: 15)
        let add = app.buttons["parent.addChild"]
        for _ in 0..<5 where !add.isHittable { app.swipeUp() }
        XCTAssertTrue(add.isHittable, "Phải cuộn tới được nút Kết nối thêm con")
        add.tap()
        XCTAssertTrue(app.descendants(matching: .any)["parent.invite.input"].firstMatch.waitForExistence(timeout: 10), "Phải mở ô nhập mã mời")
    }

    /// D2-36: em đang nghỉ có nhãn, không có tuần học, xem được học phí.
    func testChildAwayStillOpensFees() {
        let app = openPicker(scenario: "away")
        app.seePart("Tạm nghỉ")
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Con 2'")).firstMatch)
        app.see("Tạm nghỉ từ 20/12")
        app.press(app.buttons["parent.child.header"])
        app.see("Chọn con")
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Nguyễn Nam'")).firstMatch)
        app.see("Đã nghỉ từ 27/12")
        XCTAssertFalse(app.descendants(matching: .any).matching(NSPredicate(format: "label ==[c] 'Tuần này'")).firstMatch.exists)
        app.press(app.buttons["parent.openFees"])
        app.see("Học phí T11/2026")
    }

    private func openPicker(children: Int) -> XCUIApplication { openPicker(scenario: "children-\(children)") }

    private func openPicker(scenario: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented", "-uiTestScenario", scenario]
        app.launch()
        let header = app.buttons["parent.child.header"]
        XCTAssertTrue(header.waitForExistence(timeout: 20), "Phải vào tab Con")
        header.tap()
        XCTAssertTrue(app.staticTexts["Chọn con"].waitForExistence(timeout: 10), "Phải mở sheet Chọn con")
        return app
    }
}
