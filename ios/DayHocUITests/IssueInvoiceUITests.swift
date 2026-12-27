import XCTest

/// UI test hermetic chốt từng hóa đơn nháp (Đợt 2, mục G) và thiếu tài khoản nhận tiền khi chốt (M18),
/// cùng ca với `IssueInvoiceFlowTest`, `PayoutShortcutFlowTest` bên Android. `-uiTestMode fees-issue`: xem `UITestSupport.swift`.
/// Máy chủ giả kiểm phần test không đọc được: số tiền gửi kèm, dùng lại khóa cũ, chốt lại hóa đơn đã chốt.
final class IssueInvoiceUITests: XCTestCase {
    private var app: XCUIApplication!
    private let send = "Chốt & gửi hóa đơn này"
    private let settle = "Chốt hóa đơn này"
    private let blocked = "Chưa có tài khoản nhận tiền"
    private let added = "Đã thêm tài khoản nhận tiền. Bấm Chốt & gửi để gửi hóa đơn."

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(_ scenario: String = "", _ extra: String...) {
        app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "fees-issue", "-uiTestScenario", scenario] + extra
        app.launch()
        tap("nav.3")
        // Chữ lớn: app bar và phần đầu danh sách chiếm hết màn, dòng đầu chưa được dựng.
        for _ in 0..<5 where !app.staticTexts["Học viên 00"].firstMatch.waitForExistence(timeout: 3) { app.swipeUp() }
        see("Học viên 00")
    }

    private func see(_ text: String, line: UInt = #line) {
        XCTAssertTrue(app.staticTexts[text].firstMatch.waitForExistence(timeout: 20), "Phải thấy \"\(text)\"", line: line)
    }

    private func seePart(_ text: String, line: UInt = #line) {
        let match = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        XCTAssertTrue(match.waitForExistence(timeout: 20), "Phải thấy \"\(text)\"", line: line)
    }

    /// Chờ nút có, bật và bấm được rồi mới bấm.
    private func tap(_ button: String, line: UInt = #line) {
        let b = app.buttons[button].firstMatch
        XCTAssertTrue(b.waitForExistence(timeout: 20), "Phải có nút \"\(button)\"", line: line)
        let ready = expectation(for: NSPredicate(format: "isEnabled == true AND isHittable == true"), evaluatedWith: b)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 20), .completed, "Phải bấm được \"\(button)\"", line: line)
        b.tap()
    }

    private func waitDisabled(_ button: XCUIElement, line: UInt = #line) {
        XCTAssertTrue(button.waitForExistence(timeout: 20), line: line)
        let off = expectation(for: NSPredicate(format: "isEnabled == false"), evaluatedWith: button)
        XCTAssertEqual(XCTWaiter.wait(for: [off], timeout: 10), .completed, line: line)
    }

    private func openInvoice(_ name: String = "Học viên 00") {
        app.press(app.staticTexts[name].firstMatch)
        see("Hóa đơn · \(name)")
    }

    private func scrollToLastRow() -> XCUIElement {
        let last = app.staticTexts["Học viên 29"]
        for _ in 0..<15 where !(last.exists && last.isHittable) { app.swipeUp() }
        XCTAssertTrue(last.isHittable)
        return last
    }

    private func issue(_ cta: String, confirm: String = "Chốt & gửi", body: String? = nil, line: UInt = #line) {
        tap(cta, line: line)
        see("\(cta)?", line: line)
        if let body { seePart(body, line: line) }
        tap(confirm, line: line)
    }

    // MARK: Chốt từng hóa đơn

    func testIssueOneUpdatesListAndKeepsPosition() {
        launch()
        _ = scrollToLastRow()
        openInvoice("Học viên 29")
        issue(send, body: "Học viên 29 · 1.000.000 đ, gửi kèm mã VietQR tới phụ huynh. Sau khi gửi không sửa được nữa và không hoàn tác được.")
        see("Đã gửi hóa đơn của Học viên 29")
        XCTAssertFalse(app.buttons["invoice.issue"].exists)
        tap("Quay lại")
        XCTAssertTrue(app.buttons["Chốt & gửi 29 hóa đơn"].waitForExistence(timeout: 20))
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "Học viên 29", "Chưa trả")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        XCTAssertTrue(row.isHittable, "Quay về phải đúng vị trí cuộn")
    }

    func testTotalChangedShowsNewTotalThenConfirmsAgain() {
        launch("changed")
        openInvoice()
        issue(send, body: "Học viên 00 · 1.000.000 đ")
        see("Chưa gửi vì số tiền vừa đổi")
        see("Trước là 1.000.000 đ, nay là 900.000 đ. Kiểm tra lại rồi chốt.")
        issue(send, body: "Học viên 00 · 900.000 đ")
        see("Đã gửi hóa đơn của Học viên 00")
        XCTAssertFalse(app.staticTexts["Chưa gửi vì số tiền vừa đổi"].exists)
    }

    func testNewTotalFailsToLoadThenRetry() {
        launch("changed+new-total-failed")
        openInvoice()
        issue(send)
        see("Chưa tải được số mới.")
        waitDisabled(app.buttons["invoice.issue"])
        tap("Thử lại")
        see("Trước là 1.000.000 đ, nay là 900.000 đ. Kiểm tra lại rồi chốt.")
    }

    func testTotalChangedToZeroRemovesButtonAndExplains() {
        launch("changed-zero")
        openInvoice()
        issue(send)
        see("Hóa đơn vừa đổi thành 0 đ nên không gửi")
        XCTAssertFalse(app.buttons["invoice.issue"].exists)
    }

    func testIssueOneThenWholePeriodSkipsIt() {
        launch()
        openInvoice()
        issue(send)
        see("Đã gửi hóa đơn của Học viên 00")
        tap("Quay lại")
        issue("Chốt & gửi 29 hóa đơn", body: "Tổng 29.000.000 đ.")
        see("Đã chốt 29 hóa đơn")
    }

    func testCoveredByCreditSettlesWithoutSending() {
        launch("covered")
        openInvoice()
        see("Phải thu 700.000 đ, đã trừ hết vào tiền trả thừa kỳ trước. Phụ huynh không phải trả thêm.")
        XCTAssertFalse(app.staticTexts["Hóa đơn 0 đ nên không gửi"].exists)
        issue(settle, confirm: "Chốt", body: "Học viên 00 · 0 đ.")
        see("Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm.")
    }

    func testZeroByPreviousAdjustmentSettlesWhenServerAllows() {
        launch("adjusted")
        openInvoice()
        let reason = "Các khoản của kỳ này và điều chỉnh kỳ trước cộng lại bằng 0 đ. Phụ huynh không phải trả gì."
        see(reason)
        XCTAssertFalse(app.staticTexts["Hóa đơn 0 đ nên không gửi"].exists)
        tap(settle)
        see("Chốt hóa đơn này?")
        seePart("Hóa đơn chuyển thành Đã thanh toán.")
        // Một ở thanh nút, một trong hộp thoại.
        XCTAssertEqual(app.staticTexts.matching(identifier: reason).count, 2)
        see("Sau khi chốt không sửa, không hủy được nữa.")
        tap("Chốt")
        see("Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm.")
    }

    func testNothingIncurredHasNoButton() {
        launch("zero")
        openInvoice()
        see("Hóa đơn 0 đ nên không gửi")
        see("Kỳ này không có khoản phải thu. Cần thu thì thêm phụ thu ở mục Điều chỉnh.")
        XCTAssertFalse(app.buttons["invoice.issue"].exists)
    }

    func testLostReplyResendsWithSameKey() {
        launch("lost")
        openInvoice()
        issue(send)
        seePart("Chưa rõ đã gửi chưa do lỗi kết nối.")
        issue(send)
        see("Đã gửi hóa đơn của Học viên 00")
    }

    func testOfflineLocksButtonAndSaysWhy() {
        launch("offline")
        openInvoice()
        see("Cần có mạng để gửi hóa đơn.")
        let button = app.buttons["invoice.issue"]
        waitDisabled(button)
        XCTAssertEqual(button.value as? String, "Cần có mạng để gửi hóa đơn.", "VoiceOver phải đọc lý do khóa")
        app.terminate()

        launch("offline+covered")
        openInvoice()
        see("Cần có mạng để gửi hóa đơn.")
        seePart("Phải thu 700.000 đ, đã trừ hết")
        waitDisabled(app.buttons["invoice.issue"])
    }

    func testSendingLocksBackAndAdjustments() {
        launch("slow")
        openInvoice()
        issue(send)
        XCTAssertTrue(app.buttons["Đang gửi…"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["invoice.discount"].isEnabled)
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên 00"].exists, "Đang gửi thì không lùi")
        see("Đã gửi hóa đơn của Học viên 00")
    }

    // MARK: Chưa có tài khoản nhận tiền (M18)

    private func issueBlocked(_ cta: String, confirm: String = "Chốt & gửi", line: UInt = #line) {
        issue(cta, confirm: confirm, line: line)
        see(blocked, line: line)
        see("Chưa gửi hóa đơn nào. Thêm tài khoản để phụ huynh quét mã VietQR, rồi quay lại đây bấm \(confirm == "Chốt" ? cta : confirm).", line: line)
    }

    /// Mở thẳng form, không qua danh sách.
    private func openForm() {
        tap("Thêm tài khoản")
        see("Thêm tài khoản nhận tiền")
        see("Đây sẽ là tài khoản nhận tiền chính.")
    }

    private func addAccount() {
        tap("payout.bank")
        tap("payout.bank.970436")
        XCTAssertTrue(app.buttons["payout.bank.970436"].waitForNonExistence(timeout: 10))
        type("payout.number", "0123456789")
        type("payout.name", "Nguyen Thi Lan")
        tap("payout.submit")
        tap("Đúng rồi, gửi mã")
        see("Mã 6 số đã gửi tới co.lan@example.com")
        type("otp.code", "123456")
        tap("payout.confirm")
    }

    private func type(_ field: String, _ text: String) {
        let f = app.textFields[field]
        XCTAssertTrue(f.waitForExistence(timeout: 10))
        f.tap()
        f.enter(text)
    }

    func testWholePeriodBlockedAddAccountReturnsToSamePlace() {
        launch("no-payout")
        let last = scrollToLastRow()
        issueBlocked("Chốt & gửi 30 hóa đơn")
        tap("Để sau")
        XCTAssertTrue(app.staticTexts[blocked].waitForNonExistence(timeout: 5))

        issueBlocked("Chốt & gửi 30 hóa đơn")
        openForm()
        tap("Quay lại")
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts[added].exists)

        issueBlocked("Chốt & gửi 30 hóa đơn")
        openForm()
        addAccount()
        see(added)
        XCTAssertTrue(last.isHittable, "Quay về phải đúng vị trí cuộn")
        // Không tự chốt thay giáo viên.
        issue("Chốt & gửi 30 hóa đơn")
        see("Đã chốt 30 hóa đơn")
    }

    /// Chạm push lúc đang nhập tài khoản mở từ hóa đơn: Thông báo phủ lên, đóng thì form còn nguyên.
    func testPushWhileAddingAccountKeepsForm() {
        launch("no-payout")
        openInvoice()
        issueBlocked(send)
        openForm()
        type("payout.number", "0123456789")
        postSignal("push")
        see("Thông báo")
        tap("Quay lại")
        let number = app.textFields["payout.number"]
        XCTAssertTrue(number.waitUntil("value == %@ AND isHittable == true", "0123456789"), "Không được mất số đang nhập")
        see("Thêm tài khoản nhận tiền")
        // Lùi hỏi trước khi bỏ, rồi về đúng hóa đơn.
        tap("Quay lại")
        see("Bỏ nội dung đang nhập?")
        tap("Bỏ")
        see("Hóa đơn · Học viên 00")
    }

    /// Cỡ chữ lớn nhất: banner số vừa đổi nằm trong phần cuộn và tự vào tầm nhìn, thanh đáy chỉ còn nút.
    func testLargestTextShowsNewTotalInScroll() {
        launch("changed", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL")
        openInvoice()
        tap("invoice.issue")
        tap("invoice.issue.confirm")
        let banner = app.staticTexts["Chưa gửi vì số tiền vừa đổi"].firstMatch
        XCTAssertTrue(banner.waitUntil("isHittable == true"))
        let (window, button) = (app.windows.firstMatch.frame, app.buttons["invoice.issue"].frame)
        XCTAssertLessThan(button.height, window.height / 3)
        XCTAssertLessThan(banner.frame.minY, button.minY)
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên 00"].firstMatch.isHittable)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "ax5-so-vua-doi"
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testReplacementBlockedAddAccountReturnsToInvoice() {
        launch("no-payout+replacement")
        openInvoice()
        issueBlocked(send)
        openForm()
        addAccount()
        see(added)
        see("Hóa đơn · Học viên 00")
        issue(send)
        see("Đã gửi hóa đơn thay thế kèm VietQR")
        // Lùi một lần là về T10, không còn màn thêm tài khoản và không báo lại.
        tap("Quay lại")
        see("Kỳ tháng 12/2026")
        XCTAssertFalse(app.staticTexts[added].exists)
    }

    func testPlainDraftBlockedAddAccountReturnsToInvoice() {
        launch("no-payout")
        openInvoice()
        issueBlocked(send)
        openForm()
        addAccount()
        see(added)
        see("Hóa đơn · Học viên 00")
        issue(send)
        see("Đã gửi hóa đơn của Học viên 00")
    }

    /// Server đòi tài khoản nhận tiền cả khi hóa đơn 0 đ; lời nhắc dùng đúng nhãn nút chốt.
    func testZeroInvoiceBlockedNamesSettleButton() {
        for (scenario, done) in [
            ("no-payout+covered", "Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm."),
            ("no-payout+covered+replacement", "Đã chốt hóa đơn thay thế. Phụ huynh không phải trả thêm."),
        ] {
            launch(scenario)
            openInvoice()
            issueBlocked(settle, confirm: "Chốt")
            openForm()
            addAccount()
            see("Đã thêm tài khoản nhận tiền. Bấm Chốt hóa đơn này để tiếp tục.")
            see("Hóa đơn · Học viên 00")
            issue(settle, confirm: "Chốt")
            see(done)
            app.terminate()
        }
    }
}
