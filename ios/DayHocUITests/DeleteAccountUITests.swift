import XCTest

/// UI test hermetic tab Thêm (T15) và xóa tài khoản (T16), cùng ca với `DeleteAccountFlowTest` bên Android.
/// `-uiTestMode account`: xem `UITestSupport.swift`.
final class DeleteAccountUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(_ scenario: String? = nil) {
        app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "account"] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launch()
    }

    private func see(_ text: String, _ message: String = "", timeout: TimeInterval = 15, line: UInt = #line) {
        XCTAssertTrue(app.staticTexts[text].firstMatch.waitForExistence(timeout: timeout), "Phải thấy \"\(text)\". \(message)", line: line)
    }

    private func tap(_ button: String, line: UInt = #line) {
        let b = app.buttons[button].firstMatch
        XCTAssertTrue(b.waitForExistence(timeout: 15), "Phải có nút \"\(button)\"", line: line)
        for _ in 0..<4 where !b.isHittable { app.swipeUp() }
        b.tap()
    }

    /// Tab Thêm → Xóa tài khoản → M04.
    private func openWarning() {
        tap("Thêm")
        tap("account.delete")
        see("Xóa tài khoản này?")
    }

    private func openCode() {
        tap("delete.continue")
        see("Nhập mã để xóa tài khoản")
        see("Mã 6 số đã gửi tới co.lan@example.com")
    }

    private func confirm(_ code: String) {
        let field = app.textFields["otp.code"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        // Mã trước còn trong ô thì xóa.
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 6) + code)
        let button = app.buttons["delete.confirm"]
        XCTAssertTrue(button.waitUntilEnabled(), "Đủ 6 số thì nút bật, chưa tự gửi. Ô mã: \(String(describing: field.value))")
        button.tap()
    }

    private func seeDeleted() {
        see("Đã xóa tài khoản", timeout: 20)
        XCTAssertTrue(app.buttons["login.sendOtp"].firstMatch.waitForExistence(timeout: 5), "Xóa xong phải về Đăng nhập")
        XCTAssertTrue(app.staticTexts["Đã xóa tài khoản"].waitForNonExistence(timeout: 10), "Toast tự tắt")
    }

    /// M01 → M04 → M08 → M10.
    func testNothingInTheWayDeletesAndReturnsToLogin() {
        launch()
        tap("Thêm")
        see("Gói Pro dùng thử")
        see("Hết hạn 01/01/2027")
        see("Còn 6 ngày")
        see("co.lan@example.com")
        openWarning()
        see("Còn tiền chưa thu?")
        XCTAssertFalse(app.staticTexts["VỚI VAI TRÒ PHỤ HUYNH"].exists, "Chỉ hiện hậu quả của vai trò đang có")
        openCode()
        XCTAssertFalse(app.buttons["delete.confirm"].isEnabled)
        confirm("123456")
        seeDeleted()
    }

    /// M05: chặn trước khi gửi mã, có lối mở tab Lớp.
    func testActiveClassesBlockAndOpenClassList() {
        launch("classes")
        openWarning()
        tap("delete.continue")
        see("Còn 3 lớp đang hoạt động")
        tap("Mở danh sách lớp")
        see("Toán 9A", "Phải mở tab Lớp")
        XCTAssertFalse(app.staticTexts["Còn 3 lớp đang hoạt động"].exists)
    }

    /// M05 từ không gian Phụ huynh (P01a): sang không gian Giáo viên, tab Lớp.
    func testActiveClassesFromParentOpensTeacherSpace() {
        launch("classes-parent")
        tap("account.delete")
        see("Xóa tài khoản này?")
        tap("delete.continue")
        tap("Mở không gian Giáo viên")
        see("Toán 9A", "Phải mở tab Lớp của giáo viên")
        see("Đã đồng bộ", "Vào thẳng tab Lớp thì nhãn đồng bộ không được kẹt")
    }

    /// M06 → M07: server từ chối điểm danh thì mới hỏi bỏ.
    func testRefusedAttendanceSyncsThenAsksToDrop() {
        launch("attendance-refused")
        openWarning()
        tap("delete.continue")
        see("Còn 1 buổi điểm danh chưa đồng bộ")
        tap("Đồng bộ ngay")
        see("Bỏ điểm danh của 1 buổi?")
        tap("Giữ lại")
        see("Còn 1 buổi điểm danh chưa đồng bộ")
        tap("Đồng bộ ngay")
        tap("Bỏ 1 buổi")
        see("Nhập mã để xóa tài khoản")
    }

    /// Buổi đã hủy: báo rõ rồi mới cho đi tiếp.
    func testCancelledSessionIsToldBeforeContinuing() {
        launch("attendance-cancelled")
        openWarning()
        tap("delete.continue")
        tap("Đồng bộ ngay")
        see("Điểm danh của 1 buổi đã hủy hoặc quá hạn sửa nên không gửi được.")
        tap("Tiếp tục")
        see("Nhập mã để xóa tài khoản")
    }

    /// Server lỗi tạm thời làm lô hết lượt thử: không mời bỏ, "Đồng bộ ngay" gửi lại rồi đi tiếp.
    func testOutOfAttemptsAttendanceIsSentAgain() {
        launch("attendance-stalled")
        openWarning()
        tap("delete.continue")
        see("Còn 1 buổi điểm danh chưa đồng bộ")
        tap("Đồng bộ ngay")
        see("Chưa đồng bộ được. Kiểm tra mạng rồi thử lại.")
        XCTAssertFalse(app.staticTexts["Bỏ điểm danh của 1 buổi?"].exists)
        tap("Đồng bộ ngay")
        see("Nhập mã để xóa tài khoản")
    }

    /// M08 sai mã → M09 mất kết nối → "Kiểm tra lại" cùng khóa → đã xóa.
    func testWrongCodeThenLostReplyThenRecheck() {
        launch()
        openWarning()
        openCode()
        confirm("111111")
        see("Mã không đúng. Còn 4 lần thử.")
        XCTAssertFalse(app.buttons["delete.confirm"].isEnabled)
        confirm("999999")
        see("Chưa xác nhận được", timeout: 20)
        tap("Kiểm tra lại")
        seeDeleted()
    }

    /// M09 hết phiên: không lùi được, "Đăng nhập lại" về Đăng nhập mà không báo đã xóa.
    func testSessionLostOffersSignInAgain() {
        launch()
        openWarning()
        openCode()
        confirm("888888")
        see("Chưa xác nhận được", timeout: 20)
        tap("Kiểm tra lại")
        XCTAssertTrue(app.buttons["Đăng nhập lại"].waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["Quay lại"].exists)
        tap("Đăng nhập lại")
        XCTAssertTrue(app.buttons["login.sendOtp"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Đã xóa tài khoản"].exists)
    }

    /// M03: chưa có vai trò vẫn đăng xuất, xóa tài khoản được. Đăng xuất về Đăng nhập.
    func testRolePickerOffersAccountActions() {
        launch("new")
        see("Đang đăng nhập: co.lan@example.com")
        XCTAssertTrue(app.buttons["account.delete"].isHittable)
        tap("account.logout")
        XCTAssertTrue(app.buttons["login.sendOtp"].firstMatch.waitForExistence(timeout: 10))
    }

    /// Đăng xuất khi còn buổi chưa đồng bộ: hỏi trước (mọi vai trò dùng chung hộp này).
    func testLogoutAsksWhenAttendanceIsUnsynced() {
        launch("attendance-refused")
        tap("Thêm")
        tap("account.logout")
        XCTAssertTrue(app.alerts.firstMatch.waitForExistence(timeout: 10), "Còn buổi chưa đồng bộ thì phải hỏi")
        app.alerts.firstMatch.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.buttons["account.logout"].waitForExistence(timeout: 5), "Ở lại thì vẫn đăng nhập")
    }
}

extension XCUIElement {
    /// Nút bật theo ô vừa gõ: máy CI chậm nên phải chờ, không kiểm ngay.
    func waitUntilEnabled(timeout: TimeInterval = 5) -> Bool {
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: self)
        return XCTWaiter.wait(for: [enabled], timeout: timeout) == .completed
    }
}
