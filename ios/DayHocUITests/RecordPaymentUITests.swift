import XCTest

/// UI test hermetic Đánh dấu đã thu (T11a) và lần ghi chưa rõ kết quả, cùng ca với `ReceivablesFlowTest` bên Android, thêm ca app bị tắt giữa lúc gửi.
/// `-uiTestMode fees-debts`: học viên Một còn nợ 800.000 đ ở hóa đơn TH-i1 (xem `UITestSupport.swift`).
final class RecordPaymentUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testRecordFullReportsAmountAndInvoiceBecomesPaid() {
        let app = openStudent()
        openSheet(app)
        XCTAssertTrue(app.staticTexts["Học viên Một · Học phí T11/2026 · TH-i1"].exists)
        XCTAssertTrue(contains(app, "Chọn \"Một phần\" để nhập số khác."))
        waitValue(app.textFields["record.amount"], "800.000")
        shot(app, "sheet-du")
        submit(app, "Ghi đã thu 800.000 đ")
        XCTAssertTrue(app.staticTexts["Đã ghi thu 800.000 đ"].waitForExistence(timeout: 10), "Phải báo toast")
        XCTAssertTrue(app.staticTexts["Đã hết nợ"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["debt.record.i1"].exists)
    }

    /// Để trống bị chặn; ô tiền xóa từng số đúng dù đang hiện dấu chấm; quá dài thì ô hiện đúng số app đang giữ.
    func testRecordPartWithEmptyAmountThenEditingGroupedNumber() {
        let app = openStudent()
        openSheet(app)
        app.buttons["Một phần"].tap()
        let field = app.textFields["record.amount"]
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "Sang Một phần thì bàn phím tự mở")
        submit(app, "Ghi đã thu")
        XCTAssertTrue(contains(app, "Nhập số tiền lớn hơn 0"))
        type(field, String(repeating: "9", count: 15))
        waitValue(field, "9.999.999.999.999", "Ô phải hiện đúng số app giữ")
        XCTAssertTrue(contains(app, "Tối đa 100.000.000.000 đ"))
        type(field, String(repeating: XCUIKeyboardKey.delete.rawValue, count: 13))
        type(field, "300000")
        waitValue(field, "300.000")
        field.typeText(XCUIKeyboardKey.delete.rawValue)
        waitValue(field, "30.000", "Xóa một số không được hiểu là phần lẻ")
        field.typeText("0")
        XCTAssertTrue(contains(app, "Còn thiếu 500.000 đ"))
        shot(app, "mot-phan")
        app.buttons["Tiền mặt"].tap()
        submit(app, "Ghi đã thu 300.000 đ")
        XCTAssertTrue(app.staticTexts["Đã ghi thu 300.000 đ"].waitForExistence(timeout: 10))
        XCTAssertTrue(contains(app, "TH-i1 · Đã trả 500.000 đ / 1.000.000 đ"))
        XCTAssertTrue(contains(app, "Tiền mặt"))
    }

    /// Mất phản hồi: sheet khóa nội dung, sang mục Khoản thu, thấy khoản đó rồi xác nhận.
    func testLostReplyThenReconcileInPayments() {
        let app = openStudent(scenario: "record-lost")
        recordPart(app)
        XCTAssertTrue(contains(app, "Chưa rõ lần ghi này đã vào chưa"))
        XCTAssertTrue(contains(app, "Lần ghi trước: 300.000 đ · Chuyển khoản"))
        XCTAssertFalse(app.textFields["record.amount"].exists, "Không sửa được lần ghi chưa rõ")
        shot(app, "chua-ro")
        app.buttons["Xem khoản thu"].tap()
        let seen = app.buttons["unsure.seen.i1"]
        XCTAssertTrue(seen.waitForExistence(timeout: 10))
        waitEnabled(seen)
        wait(seen, NSPredicate(format: "hittable == true"), "Phải cuộn tới mục Khoản thu")
        XCTAssertTrue(contains(app, "Có khoản 300.000 đ của TH-i1 trong danh sách dưới đây không?"))
        XCTAssertFalse(app.buttons["debt.record.i1"].exists)
        XCTAssertFalse(app.buttons["debt.remind.i1"].exists)
        shot(app, "doi-chieu")
        seen.tap()
        XCTAssertTrue(app.staticTexts["Đã xong. Khoản 300.000 đ đã được ghi."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["debt.record.i1"].waitForExistence(timeout: 5))
    }

    /// AC31: app bị tắt lúc đang gửi, mở lại vẫn còn dấu; gửi lại không tạo khoản thứ hai.
    func testKilledWhileSendingThenReopenedAndResentIsOnePayment() {
        let app = openStudent(scenario: "record-hang")
        recordPart(app)
        XCTAssertTrue(contains(app, "Đang ghi…"))
        shot(app, "dang-ghi")
        app.terminate()

        let again = openStudent(scenario: "record-hang", keepData: true)
        XCTAssertTrue(contains(again, "Chưa rõ lần ghi 300.000 đ đã vào chưa"), "Mở lại phải còn dấu")
        XCTAssertFalse(again.buttons["debt.record.i1"].exists)
        XCTAssertFalse(again.buttons["debt.remind.i1"].exists)
        XCTAssertTrue(again.buttons["unsure.seen.i1"].waitForExistence(timeout: 5) && again.buttons["unsure.discard.i1"].waitForExistence(timeout: 5), "Phải đủ ba lối ra")
        shot(again, "mo-lai")
        again.buttons["unsure.resend.i1"].tap()
        XCTAssertTrue(again.staticTexts["Đã ghi thu 300.000 đ"].waitForExistence(timeout: 10))
        XCTAssertTrue(contains(again, "TH-i1 · Đã trả 500.000 đ / 1.000.000 đ"), "Chỉ được tính một lần")
        XCTAssertTrue(again.buttons["debt.record.i1"].waitForExistence(timeout: 5))
    }

    /// AC32: chưa vào sổ, đối chiếu không thấy thì bỏ lần ghi, phải xác nhận.
    func testReopenedThenDiscardNeedsConfirmation() {
        let app = openStudent(scenario: "record-unsaved")
        recordPart(app)
        XCTAssertTrue(contains(app, "Chưa rõ lần ghi này đã vào chưa"))
        app.terminate()

        let again = openStudent(keepData: true)
        let discard = again.buttons["unsure.discard.i1"]
        XCTAssertTrue(discard.waitForExistence(timeout: 10))
        waitEnabled(discard)
        for _ in 0..<4 where !discard.isHittable { again.swipeUp() }
        discard.tap()
        XCTAssertTrue(again.staticTexts["Bỏ lần ghi 300.000 đ?"].waitForExistence(timeout: 5))
        XCTAssertTrue(contains(again, "học sinh sẽ bị tính thu hai lần"))
        shot(again, "xac-nhan-bo")
        again.buttons["unsure.discard.back"].tap()
        XCTAssertTrue(discard.exists, "Quay lại thì dấu còn")
        discard.tap()
        again.buttons["unsure.discard.confirm"].tap()
        XCTAssertTrue(again.staticTexts["Đã bỏ lần ghi 300.000 đ."].waitForExistence(timeout: 10))
        XCTAssertTrue(contains(again, "TH-i1 · Đã trả 200.000 đ / 1.000.000 đ"))
        XCTAssertTrue(again.buttons["debt.record.i1"].waitForExistence(timeout: 5))
    }

    /// AC12: máy khác vừa thu 300.000 đ. Không ghi, cho xem số mới rồi mới ghi được.
    func testChangedDebtShowsNewNumberBeforeRecording() {
        let app = openStudent(scenario: "record-stale")
        openSheet(app)
        submit(app, "Ghi đã thu 800.000 đ")
        XCTAssertTrue(contains(app, "Số còn nợ vừa đổi từ 800.000 đ thành 500.000 đ."))
        waitValue(app.textFields["record.amount"], "500.000")
        shot(app, "so-no-doi")
        submit(app, "Ghi đã thu 500.000 đ")
        XCTAssertTrue(app.staticTexts["Đã ghi thu 500.000 đ"].waitForExistence(timeout: 10))
    }

    func testPushForPendingClaimKeepsDraftAndDisablesRecording() {
        let app = openStudent(scenario: "record-claim")
        openSheet(app)
        app.buttons["Một phần"].tap()
        let amount = app.textFields["record.amount"]
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        type(amount, "300000")
        let note = app.descendants(matching: .any)["record.note"].firstMatch
        reach(app, note).tap()
        note.typeText("Thu mot phan")
        let submit = app.buttons["record.submit"]
        XCTAssertTrue(submit.isEnabled)

        postSignal("push")
        XCTAssertTrue(app.staticTexts["Thông báo"].waitForExistence(timeout: 10))
        app.buttons["Quay lại"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Thông báo"].waitForNonExistence(timeout: 10))

        wait(submit, NSPredicate(format: "exists == true AND enabled == false"))
        XCTAssertTrue(contains(app, "Chưa ghi thu hoặc nhắc được cho tới khi bạn xử lý lần báo này."))
        waitValue(amount, "300.000")
        waitValue(note, "Thu mot phan")
    }

    /// AC34: đăng xuất khi còn dấu thì cảnh báo; "Ở lại" giữ nguyên.
    func testLogoutWarnsAboutUnsurePayment() {
        let app = openStudent(scenario: "record-unsaved")
        recordPart(app)
        XCTAssertTrue(contains(app, "Chưa rõ lần ghi này đã vào chưa"))
        app.buttons["Đóng"].tap()
        XCTAssertTrue(contains(app, "Chưa rõ lần ghi 300.000 đ đã vào chưa"))
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.buttons["nav.4"].waitForExistence(timeout: 10))
        app.buttons["nav.4"].tap()
        let logout = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Đăng xuất'")).firstMatch
        XCTAssertTrue(logout.waitForExistence(timeout: 10))
        for _ in 0..<4 where !logout.isHittable { app.swipeUp() }
        logout.tap()
        let alert = app.alerts["Còn 1 lần ghi thu chưa rõ kết quả"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        XCTAssertTrue(alert.staticTexts.matching(NSPredicate(format: "label CONTAINS 'không gửi lại được nữa'")).firstMatch.exists)
        shot(app, "dang-xuat")
        alert.buttons["Ở lại"].tap()
        XCTAssertTrue(logout.waitForExistence(timeout: 5), "Vẫn đang đăng nhập")
    }

    /// Cỡ chữ lớn nhất: cuộn tới được ô cuối, nút ghi và nút gửi lại luôn thấy.
    func testLargestTextReachesEverything() {
        let app = openStudent(scenario: "record-lost", largeText: true)
        let record = app.buttons["debt.record.i1"]
        reach(app, record).tap()
        let submit = app.buttons["record.submit"]
        XCTAssertTrue(submit.waitForExistence(timeout: 10))
        reach(app, app.descendants(matching: .any)["record.note"].firstMatch)
        XCTAssertTrue(submit.isHittable)
        shot(app, "chu-lon-sheet")
        submit.tap()
        XCTAssertTrue(contains(app, "Chưa rõ lần ghi này đã vào chưa"))
        shot(app, "chu-lon-chua-ro")
        app.buttons["unsure.viewPayments"].tap()
        let discard = app.buttons["unsure.discard.i1"]
        XCTAssertTrue(discard.waitForExistence(timeout: 10))
        reach(app, discard)
        shot(app, "chu-lon-doi-chieu")
    }

    /// Cỡ chữ lớn nhất: nút "Gửi lại" ở chân sheet bấm được mà không phải cuộn.
    func testLargestTextResendsFromSheet() {
        let app = openStudent(scenario: "record-lost", largeText: true)
        reach(app, app.buttons["debt.record.i1"]).tap()
        XCTAssertTrue(app.buttons["record.submit"].waitForExistence(timeout: 10))
        app.buttons["record.submit"].tap()
        let resend = app.buttons["unsure.resend"]
        XCTAssertTrue(resend.waitForExistence(timeout: 10))
        XCTAssertLessThan(app.buttons["unsure.viewPayments"].frame.maxY, app.windows.firstMatch.frame.maxY)
        resend.tap()
        XCTAssertTrue(app.staticTexts["Đã ghi thu 800.000 đ"].waitForExistence(timeout: 10))
    }

    // MARK: - Tiện ích

    private func openStudent(scenario: String? = nil, keepData: Bool = false, largeText: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "fees-debts"] + (scenario.map { ["-uiTestScenario", $0] } ?? []) + (keepData ? ["-uiTestKeepData", "1"] : [])
            + (largeText ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] : [])
        app.launchEnvironment["TZ"] = "UTC" // như máy CI: ngày và giờ phải theo múi giờ của tenant
        app.launch()
        XCTAssertTrue(app.buttons["nav.3"].waitForExistence(timeout: 30), "Không vào được màn chính giáo viên")
        app.buttons["nav.3"].tap()
        app.buttons["Công nợ"].tap()
        let row = app.staticTexts["Học viên Một"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        if largeText { reach(app, row) }
        row.tap()
        XCTAssertTrue(app.buttons["debt.invoice.i1"].waitForExistence(timeout: 10))
        return app
    }

    private func openSheet(_ app: XCUIApplication) {
        app.buttons["debt.record.i1"].tap()
        XCTAssertTrue(app.buttons["record.submit"].waitForExistence(timeout: 10), "Phải mở sheet Đánh dấu đã thu")
    }

    /// Bấm nút ghi khi nó mang đúng chữ `title`.
    private func submit(_ app: XCUIApplication, _ title: String) {
        let button = app.buttons.matching(NSPredicate(format: "identifier == 'record.submit' AND label == %@", title)).firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 10), "Nút phải là \(title)")
        button.tap()
    }

    private func recordPart(_ app: XCUIApplication) {
        openSheet(app)
        app.buttons["Một phần"].tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        type(app.textFields["record.amount"], "300000")
        submit(app, "Ghi đã thu 300.000 đ")
    }

    private func contains(_ app: XCUIApplication, _ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch.waitForExistence(timeout: 10)
    }

    private func waitEnabled(_ element: XCUIElement) {
        wait(element, NSPredicate(format: "enabled == true"))
    }

    private func waitValue(_ field: XCUIElement, _ value: String, _ message: String = "") {
        wait(field, NSPredicate(format: "value == %@", value), "\(message) Đang chờ ô hiện \(value).")
    }

    private func wait(_ element: XCUIElement, _ predicate: NSPredicate, _ message: String = "") {
        let done = XCTNSPredicateExpectation(predicate: predicate, object: element)
        XCTAssertEqual(XCTWaiter().wait(for: [done], timeout: 10), .completed, message)
    }

    /// Từng phím như người gõ: dồn nhiều phím một lúc thì ô định dạng của SwiftUI làm rơi phím.
    private func type(_ field: XCUIElement, _ keys: String) {
        for key in keys { field.typeText(String(key)) }
    }

    /// Cuộn tới khi cả phần tử nằm trong cửa sổ.
    @discardableResult
    private func reach(_ app: XCUIApplication, _ element: XCUIElement) -> XCUIElement {
        XCTAssertTrue(element.waitForExistence(timeout: 20))
        let window = app.windows.firstMatch
        let from = window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)), to = window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
        for _ in 0..<14 where !element.isHittable || element.frame.maxY > window.frame.maxY { from.press(forDuration: 0.05, thenDragTo: to) }
        XCTAssertTrue(element.isHittable, "Phải cuộn tới được \(element)")
        return element
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }
}
