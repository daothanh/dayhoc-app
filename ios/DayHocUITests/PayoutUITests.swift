import XCTest

/// UI test hermetic T15 → T17 (M01, M11…M17), cùng ca với `PayoutFlowTest` bên Android. `-uiTestMode account`: xem `UITestSupport.swift`.
final class PayoutUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(_ scenario: String? = nil, _ extra: String...) {
        app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "account"] + (scenario.map { ["-uiTestScenario", $0] } ?? []) + extra
        app.launch()
        tap("Thêm")
    }

    /// Theo nhãn VoiceOver, vì dòng gộp nhãn không phải `staticText`.
    private func see(_ text: String, line: UInt = #line) {
        XCTAssertTrue(app.descendants(matching: .any)[text].firstMatch.waitForExistence(timeout: 15), "Phải thấy \"\(text)\"", line: line)
    }

    /// Nút theo nhãn hoặc định danh; ngoài màn thì cuộn tới.
    private func tap(_ button: String, line: UInt = #line) {
        let b = app.buttons[button].firstMatch
        XCTAssertTrue(b.waitForExistence(timeout: 15), "Phải có nút \"\(button)\"", line: line)
        for _ in 0..<10 where !b.isHittable { scrollDown() }
        XCTAssertTrue(b.isHittable, "Phải bấm được \"\(button)\"", line: line)
        // Máy CI chậm: nút bật sau khi gõ xong một nhịp, chạm lúc chưa bật thì không có gì xảy ra.
        XCTAssertTrue(b.waitUntilEnabled(), "Nút \"\(button)\" phải bật", line: line)
        b.tap()
    }

    private func scrollDown() {
        let window = app.windows.firstMatch
        window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4)).press(
            forDuration: 0.05, thenDragTo: window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2))
        )
    }

    private func type(_ field: String, _ text: String, line: UInt = #line) {
        let f = app.textFields[field]
        XCTAssertTrue(f.waitForExistence(timeout: 10), line: line)
        for _ in 0..<6 where !f.isHittable { app.swipeUp() }
        f.tap()
        f.typeText(text)
    }

    private func enterCode(_ heading: String, _ code: String) {
        see(heading)
        see("Mã 6 số đã gửi tới co.lan@example.com")
        type("otp.code", String(repeating: XCUIKeyboardKey.delete.rawValue, count: 6) + code)
    }

    private func pickVietcombank() {
        tap("payout.bank")
        XCTAssertTrue(app.buttons["payout.bank.970407"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["payout.bank.970400"].exists, "Ngân hàng không nhận VietQR thì không cho chọn")
        type("payout.banksSearch", "ngoai thuong")
        XCTAssertTrue(app.buttons["payout.bank.970407"].waitForNonExistence(timeout: 5))
        tap("payout.bank.970436")
    }

    private func fillFirstAccount() {
        tap("Tài khoản nhận tiền, Chưa có. Cần có để gửi hóa đơn.")
        see("Chưa có tài khoản nhận tiền")
        tap("Thêm tài khoản")
        see("Đây sẽ là tài khoản nhận tiền chính.")
        tap("payout.submit")
        see("Số tài khoản gồm 6 đến 19 chữ số.")
        pickVietcombank()
        type("payout.number", "0123456789")
        type("payout.name", "Nguyen Thi Lan")
        tap("payout.submit")
        see("Kiểm tra từng số trước khi lưu")
        see("Số tài khoản, 0 1 2 3 4 5 6 7 8 9")
        see("Tên chủ tài khoản, NGUYEN THI LAN")
        see("Mã xác nhận sẽ gửi tới co.lan@example.com.")
    }

    func testAddFirstAccountReviewsFullNumberThenAsksForCode() {
        launch()
        fillFirstAccount()
        tap("Sửa lại")
        XCTAssertTrue(app.textFields["payout.number"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.textFields["payout.number"].value as? String, "0123456789")
        tap("payout.submit")
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để thêm tài khoản nhận tiền", "123456")
        tap("payout.confirm")
        see("Đã thêm tài khoản nhận tiền")
        see("Đang có 1/5 tài khoản")
        XCTAssertTrue(app.buttons["Vietcombank, tài khoản chính, NGUYEN THI LAN, số cuối 6 7 8 9"].exists)
        tap("Quay lại")
        XCTAssertTrue(app.buttons["Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9"].waitForExistence(timeout: 10), "Tab Thêm phải hiện tài khoản mới")
    }

    func testWrongCodeThenLostReplyResendsSameRequest() {
        launch()
        fillFirstAccount()
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để thêm tài khoản nhận tiền", "111111")
        tap("payout.confirm")
        see("Mã không đúng. Còn 4 lần thử.")
        XCTAssertFalse(app.buttons["payout.confirm"].isEnabled)
        enterCode("Nhập mã để thêm tài khoản nhận tiền", "999999")
        tap("payout.confirm")
        see("Chưa rõ đã lưu chưa do lỗi kết nối. Thử lại sẽ không tạo tài khoản trùng.")
        tap("Thử lại")
        see("Đang có 1/5 tài khoản")
    }

    func testDeletingPrimaryNamesTheSuccessor() {
        launch("payout-two")
        tap("Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9")
        tap("Vietcombank, tài khoản chính, NGUYEN THI LAN, số cuối 6 7 8 9")
        see("Sửa tài khoản nhận tiền")
        XCTAssertFalse(app.buttons["payout.submit"].isEnabled)
        XCTAssertFalse(app.staticTexts["Đặt làm tài khoản nhận tiền chính"].exists)
        tap("Xóa tài khoản nhận tiền này")
        see("Xóa tài khoản nhận tiền chính?")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Techcombank · LE LAN · •••• 1111")).firstMatch.exists)
        tap("Tiếp tục")
        enterCode("Nhập mã để xóa tài khoản nhận tiền", "123456")
        tap("payout.confirm")
        see("Đã xóa tài khoản nhận tiền")
        see("Đang có 1/5 tài khoản")
        // Tài khoản lên thay đúng như đã nêu; xóa nốt thì có cảnh báo (D1-33).
        tap("Techcombank, tài khoản chính, LE LAN, số cuối 1 1 1 1")
        tap("Xóa tài khoản nhận tiền này")
        see("Đây là tài khoản duy nhất. Xóa xong bạn sẽ không chốt và gửi hóa đơn được cho tới khi thêm tài khoản mới.")
        tap("payout.deleteConfirm")
        see("Chưa có tài khoản nhận tiền")
    }

    func testMakePrimaryShowsWhichAccountIsReplaced() {
        launch("payout-two")
        tap("Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9")
        tap("Techcombank, LE LAN, số cuối 1 1 1 1")
        tap("Đặt làm tài khoản nhận tiền chính, Nhận tiền của hóa đơn chốt sau này")
        see("Đặt làm tài khoản nhận tiền chính?")
        see("Thay cho Vietcombank · •••• 6789")
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để đổi tài khoản nhận tiền chính", "123456")
        tap("payout.confirm")
        see("Đã đổi tài khoản nhận tiền chính")
        XCTAssertTrue(app.buttons["Techcombank, tài khoản chính, LE LAN, số cuối 1 1 1 1"].waitForExistence(timeout: 10))
    }

    func testLoadFailureCanRetry() {
        launch("payout-failed")
        tap("Tài khoản nhận tiền")
        see("Chưa tải được tài khoản nhận tiền")
        tap("Thử lại")
        see("Chưa có tài khoản nhận tiền")
    }

    /// Chưa rõ kết quả mà chạm push: màn Thông báo phủ lên, quay lại vẫn gửi tiếp đúng yêu cầu cũ (khóa khác thì server giả báo sai mã).
    func testPushWhileUnknownKeepsPendingRequest() {
        launch("payout-push")
        fillFirstAccount()
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để thêm tài khoản nhận tiền", "999999")
        tap("payout.confirm")
        XCTAssertTrue(app.staticTexts["Thông báo"].waitForExistence(timeout: 15), "Push phải mở màn Thông báo")
        tap("Quay lại")
        see("Chưa rõ đã lưu chưa do lỗi kết nối. Thử lại sẽ không tạo tài khoản trùng.")
        tap("Thử lại")
        see("Đang có 1/5 tài khoản")
        // Chuông ở tab vẫn mở được sau khi rời T17.
        tap("Quay lại")
        let bell = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Thông báo")).firstMatch
        XCTAssertTrue(bell.waitForExistence(timeout: 10))
        bell.tap()
        tap("Quay lại")
        XCTAssertTrue(app.buttons["Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9"].waitForExistence(timeout: 10))
    }

    /// Chỉ đổi tên thì không qua màn xem lại: ô phải hiện đúng tên sẽ lưu.
    func testNameFieldStopsAtFiftyCharacters() {
        launch("payout-two")
        tap("Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9")
        tap("Techcombank, LE LAN, số cuối 1 1 1 1")
        type("payout.name", String(repeating: "A", count: 60))
        let name = app.textFields["payout.name"]
        let stopped = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in (name.value as? String)?.count == 50 }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [stopped], timeout: 5), .completed, "Ô tên phải dừng ở 50 ký tự")
    }

    func testLargestTextEmptyListFitsScreen() {
        launch(nil, "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL")
        tap("Tài khoản nhận tiền, Chưa có. Cần có để gửi hóa đơn.")
        let add = app.buttons["Thêm tài khoản"].firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        let window = app.windows.firstMatch.frame
        XCTAssertGreaterThanOrEqual(add.frame.minX, window.minX)
        XCTAssertLessThanOrEqual(add.frame.maxX, window.maxX)
        tap("Thêm tài khoản")
        see("Đây sẽ là tài khoản nhận tiền chính.")
    }

    /// Cỡ chữ lớn nhất: mọi bước cuộn tới được, nút đáy bấm được.
    func testLargestTextReachesEveryStep() {
        launch("payout-two", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL")
        tap("Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9")
        tap("Techcombank, LE LAN, số cuối 1 1 1 1")
        type("payout.number", "1234567890123456789")
        tap("payout.submit")
        see("Số tài khoản, 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9")
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để lưu thay đổi", "123456")
        tap("payout.confirm")
        XCTAssertTrue(app.buttons["Techcombank, LE LAN, số cuối 6 7 8 9"].waitForExistence(timeout: 10))
        tap("Techcombank, LE LAN, số cuối 6 7 8 9")
        // Nút nằm dưới thanh "Lưu" vẫn báo `isHittable`: phải cuộn được ra khỏi thanh.
        let delete = app.buttons["Xóa tài khoản nhận tiền này"].firstMatch
        let bar = app.staticTexts["Chỉ đổi tên thì không cần mã xác nhận."].firstMatch
        XCTAssertTrue(delete.waitForExistence(timeout: 15) && bar.exists)
        for _ in 0..<6 where delete.frame.midY >= bar.frame.minY { scrollDown() }
        XCTAssertLessThan(delete.frame.midY, bar.frame.minY, "Phải cuộn được nút Xóa ra khỏi thanh đáy")
        delete.tap()
        tap("payout.deleteConfirm")
        XCTAssertTrue(app.buttons["Techcombank, LE LAN, số cuối 6 7 8 9"].waitForNonExistence(timeout: 10))
    }
}
