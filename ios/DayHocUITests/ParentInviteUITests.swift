import XCTest

/// UI test hermetic nhập mã mời (#45), cùng ca với `ParentSpaceFlowTest.nhap_ma_moi_tu_man_trong_them_con` bên Android.
/// `-uiTestMode parent-invite`: đã đồng ý điều khoản, chưa có con tới khi `POST /invites/redeem-code` (xem `UITestSupport.swift`).
final class ParentInviteUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Màn trống P05 → "Dán link hoặc nhập mã mời" → nhập mã → "Tiếp tục" → toast "Đã thêm …", tab Con có con mới.
    func testEnterCodeAddsChild() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-invite"]
        app.launch()

        XCTAssertTrue(app.staticTexts["Chưa kết nối với lớp nào"].waitForExistence(timeout: 20), "Chưa có con thì phải ở màn trống P05")
        app.buttons["Dán link hoặc nhập mã mời"].tap()
        let next = app.buttons["parent.invite.continue"]
        XCTAssertTrue(next.waitForExistence(timeout: 10))
        XCTAssertFalse(next.isEnabled, "Ô trống thì chưa bấm được")
        let input = app.textFields["parent.invite.input"]
        input.tap()
        input.typeText("7k3q-z9xm")
        XCTAssertTrue(next.waitUntilEnabled())
        next.tap()

        XCTAssertTrue(app.staticTexts["Đã thêm Nguyễn Nam"].waitForExistence(timeout: 10), "Thêm xong phải báo toast")
        XCTAssertTrue(app.staticTexts["Nguyễn Nam ▾"].waitForExistence(timeout: 10), "Tab Con phải hiện con mới")
    }
}
