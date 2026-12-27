import XCTest

/// UI test hermetic xử lý báo chuyển khoản (T11c, T11b) và các lối vào, cùng ca với `TransferClaimFlowTest`, `TransferClaimEntryFlowTest` bên Android.
/// `-uiTestMode fees-claims`, dữ liệu ở `UITestClaims.swift`.
final class TransferClaimUITests: XCTestCase {
    private let confirmTitle = "Xác nhận đã nhận 1.200.000 đồng"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testConfirmExactFromInvoiceThenBackShowsNewNumbers() {
        let app = openFromInvoice()
        see(app, "Bằng số còn nợ")
        // T11b mở rồi đóng về đúng chỗ.
        tap(app, app.buttons["Xem ảnh lớn"])
        see(app, "Biên lai · Học viên Một")
        XCTAssertTrue(app.images["transfer.viewer.image"].waitForExistence(timeout: 10))
        app.buttons["Đóng"].tap()
        gone(app.staticTexts["Biên lai · Học viên Một"])

        tap(app, app.buttons[confirmTitle])
        see(app, "Đã nhận 1.200.000 đ của Học viên Một?")
        XCTAssertTrue(contains(app, "vào hóa đơn TH-GIA1 (T11/2026). Hóa đơn thành “Đã thu”."))
        app.buttons["transfer.dialog.confirm"].tap()
        see(app, "Đã ghi thu 1.200.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận.")
        see(app, "Hóa đơn · Học viên Một")
        gone(app.buttons["transfer.open"])
    }

    func testOverclaimedWithOtherInvoiceIsBlockedAndGuided() {
        let app = openFromDebt("split")
        see(app, "Thừa 500.000 đ so với số còn nợ")
        see(app, "Ghi 1.200.000 đ ở hóa đơn này")
        typeAmount(app, "1700000")
        see(app, "Còn hóa đơn khác chưa thu. Ghi riêng từng hóa đơn.")
        app.buttons["Xác nhận đã nhận 1.700.000 đồng"].tap()
        XCTAssertFalse(app.buttons["transfer.dialog.confirm"].waitForExistence(timeout: 1))
        // Sang hóa đơn kia: về đúng T11d đang có.
        tap(app, app.buttons["transfer.debt"])
        see(app, "HÓA ĐƠN CÒN NỢ (2)")
        app.buttons["Quay lại"].tap()
        see(app, "Tổng công nợ")
    }

    func testOverclaimedWithoutOtherInvoiceCanBeRecorded() {
        let app = openFromInvoice("over")
        see(app, "Phụ huynh khai thừa 500.000 đ")
        typeAmount(app, "1700000")
        app.buttons["Xác nhận đã nhận 1.700.000 đồng"].tap()
        XCTAssertTrue(contains(app, "thừa 500.000 đ sẽ trừ vào hóa đơn phát hành sau."))
        app.buttons["transfer.dialog.confirm"].tap()
        see(app, "Đã ghi thu 1.700.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận.")
    }

    func testNotReceivedNeedsReasonThenBackToDebt() {
        let app = openFromDebt()
        tap(app, app.buttons["transfer.reject"])
        see(app, "Chưa nhận được tiền?")
        app.buttons["transfer.reject.submit"].tap()
        XCTAssertTrue(contains(app, "Bắt buộc nhập"))
        tap(app, app.buttons["Chưa thấy tiền về tài khoản"])
        XCTAssertTrue(contains(app, "27/300"))
        app.buttons["transfer.reject.submit"].tap()
        see(app, "Đã báo chưa nhận được. Phụ huynh có thể báo lại bằng ảnh mới.")
        // Hóa đơn mở lại, ghi thu tay được.
        XCTAssertTrue(app.buttons["Đánh dấu đã thu"].waitForExistence(timeout: 10))
    }

    func testResolvedElsewhereShowsRealResult() {
        let app = openFromInvoice("elsewhere")
        confirm(app)
        see(app, "Đã xác nhận")
        see(app, "700.000 đ")
        XCTAssertTrue(contains(app, "Giáo viên Một"))
        XCTAssertFalse(app.buttons["transfer.reject"].exists)
    }

    func testLostReplyLeavesOnlyReloadThenShowsResult() {
        let app = openFromInvoice("lost")
        confirm(app)
        XCTAssertTrue(contains(app, "Chưa rõ kết quả"))
        XCTAssertFalse(app.buttons["transfer.reject"].exists)
        XCTAssertFalse(app.textFields["transfer.amount"].isEnabled)
        app.buttons["transfer.reload"].tap()
        see(app, "Đã xác nhận")
        see(app, "1.200.000 đ")
    }

    func testSettledInvoiceClosesTheClaim() {
        let app = openFromInvoice("settled")
        XCTAssertTrue(contains(app, "Kiểm tra phụ huynh có trả hai lần"))
        XCTAssertFalse(app.buttons["transfer.confirm"].exists)
        app.buttons["transfer.close"].tap()
        see(app, "Đóng lần báo này?")
        see(app, "Phụ huynh sẽ nhận tin: “Hóa đơn đã được thu đủ, bạn không cần chuyển thêm”. Không mở lại được.")
        app.buttons["transfer.close.confirm"].tap()
        see(app, "Đã đóng lần báo.")
    }

    func testRefusedDateScrollsBackToTheDateField() {
        let app = openFromInvoice("date")
        confirm(app)
        let error = app.staticTexts["transfer.paidOn.error"]
        XCTAssertTrue(error.waitForExistence(timeout: 10))
        for _ in 0..<4 { app.swipeDown() }
        XCTAssertFalse(error.isHittable)
        app.buttons[confirmTitle].tap()
        let shown = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: error)
        XCTAssertEqual(XCTWaiter().wait(for: [shown], timeout: 5), .completed, "Phải đưa về ô ngày sai")
        XCTAssertFalse(app.buttons["transfer.dialog.confirm"].exists)
    }

    func testCarriedDebtLeavesReasonEmpty() {
        let app = openFromInvoice("carried")
        XCTAssertTrue(contains(app, "Nợ đã chuyển sang kỳ sau"))
        XCTAssertTrue(contains(app, "Đã thu, 200.000 đ"))
        XCTAssertFalse(app.staticTexts["Hóa đơn đã thu đủ"].exists)
        app.buttons["transfer.close"].tap()
        XCTAssertTrue(contains(app, "Bắt buộc nhập"))
        XCTAssertFalse(app.buttons["transfer.close.confirm"].exists)
    }

    func testClaimGoneWhileViewingPhotoClosesTheViewer() {
        let app = openFromInvoice("gone")
        tap(app, app.buttons["transfer.debt"])
        see(app, "HÓA ĐƠN CÒN NỢ (2)")
        app.buttons["Quay lại"].tap()
        // Lượt tải lại đang bay, máy chủ trả 404 sau vài giây.
        tap(app, app.buttons["Xem ảnh lớn"])
        see(app, "Biên lai · Học viên Một")
        gone(app.staticTexts["Biên lai · Học viên Một"], timeout: 15)
        see(app, "Không tìm thấy lần báo này.")
        // Cover rỗng vẫn để lọt chữ bên dưới vào cây trợ năng: phải chạm được mới là đã đóng.
        XCTAssertTrue(app.staticTexts["Không tìm thấy lần báo này."].isHittable)
    }

    // MARK: - Lối vào

    func testSectionCollapsesOpensClaimAndUpdatesAfterResolving() {
        let app = openDebts("many")
        see(app, "PHỤ HUYNH BÁO ĐÃ CHUYỂN (5)")
        see(app, "Tổng công nợ")
        // Báo lâu nhất lên trước.
        XCTAssertTrue(app.buttons["debts.claim.c1"].isHittable)
        XCTAssertTrue(app.buttons["debts.claim.x2"].exists)
        XCTAssertFalse(app.buttons["debts.claim.x3"].exists)
        app.buttons["Xem thêm 2 lần báo"].tap()
        XCTAssertTrue(app.buttons["debts.claim.x4"].waitForExistence(timeout: 5))
        let row = app.buttons["debts.claim.c1"]
        XCTAssertTrue(row.label.hasPrefix("Học viên Một, phụ huynh báo đã chuyển 1.200.000 đồng, học phí tháng 11/2026"), row.label)
        row.tap()
        confirm(app)
        see(app, "Đã ghi thu 1.200.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận.")
        see(app, "PHỤ HUYNH BÁO ĐÃ CHUYỂN (4)")
        XCTAssertFalse(app.buttons["debts.claim.c1"].exists)
        // Chip lọc của công nợ không động tới mục này.
        tap(app, app.buttons["Quá hạn"])
        XCTAssertTrue(app.staticTexts["PHỤ HUYNH BÁO ĐÃ CHUYỂN (4)"].waitForExistence(timeout: 5))
    }

    func testClaimsFailureAndDebtsFailureDoNotHideEachOther() {
        let app = openDebts("failed")
        XCTAssertTrue(contains(app, "Chưa tải được báo chuyển khoản"))
        see(app, "Không tải được công nợ")
        XCTAssertFalse(app.staticTexts["Công nợ bên dưới vẫn dùng được."].exists)
        // Nút thứ hai là của công nợ.
        let retry = app.buttons.matching(identifier: "Thử lại")
        tap(app, retry.element(boundBy: 1))
        see(app, "Tổng công nợ")
        XCTAssertTrue(contains(app, "Công nợ bên dưới vẫn dùng được."))
        tap(app, retry.firstMatch)
        see(app, "PHỤ HUYNH BÁO ĐÃ CHUYỂN (1)")
    }

    func testZeroDebtStillShowsClaims() {
        let app = openDebts("none")
        see(app, "Không còn công nợ")
        see(app, "PHỤ HUYNH BÁO ĐÃ CHUYỂN (1)")
    }

    func testNotificationRowOpensClaim() {
        let app = launch(nil)
        let bell = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Thông báo")).firstMatch
        XCTAssertTrue(bell.waitForExistence(timeout: 20))
        bell.tap()
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Phụ huynh báo đã chuyển khoản")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        tap(app, app.buttons["transfer.reject"])
        tap(app, app.buttons["Chưa thấy tiền về tài khoản"])
        app.buttons["transfer.reject.submit"].tap()
        // Về đúng màn Thông báo và báo ở đó.
        see(app, "Đã báo chưa nhận được. Phụ huynh có thể báo lại bằng ảnh mới.")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
    }

    func testPushWhileViewingInvoiceOpensTheClaimThenBackToInvoice() {
        let app = openInvoice("push")
        see(app, "Bằng số còn nợ")
        backTo(app, "Phụ huynh báo đã chuyển khoản")
        // Quay về không tự mở lại.
        XCTAssertFalse(app.staticTexts["Bằng số còn nợ"].waitForExistence(timeout: 2))
        backTo(app, "Hóa đơn · Học viên Một")
    }

    /// Chỉ có ở iOS: màn Thông báo phủ lên, `.task` của hóa đơn bên dưới không tự chạy lại khi nó đóng.
    func testConfirmFromPushRefreshesTheInvoiceBelow() {
        let app = openInvoice("push")
        confirm(app)
        see(app, "Đã ghi thu 1.200.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận.")
        backTo(app, "Hóa đơn · Học viên Một")
        gone(app.buttons["transfer.open"], timeout: 10)
        XCTAssertFalse(app.staticTexts["Chờ giáo viên xác nhận"].exists)
    }

    /// Chỉ có ở iOS: push tới lúc đang xem một lần báo mở thêm lớp trên, không đóng việc đang làm.
    func testPushWhileViewingClaimKeepsTheOneBelow() {
        let app = openFromInvoice()
        typeAmount(app, "1000000")
        XCTAssertTrue(app.buttons["Xác nhận đã nhận 1.000.000 đồng"].waitForExistence(timeout: 10))
        postSignal("push-claim")
        XCTAssertTrue(app.buttons[confirmTitle].waitForExistence(timeout: 20), "Lần báo của push mở mới, số chưa sửa")
        backTo(app, "Phụ huynh báo đã chuyển khoản")
        backTo(app, "Báo chuyển khoản")
        XCTAssertTrue(app.buttons["Xác nhận đã nhận 1.000.000 đồng"].waitForExistence(timeout: 5), "Số đang nhập phải còn")
    }

    /// Chỉ có ở iOS: màn của push phủ lên sheet đang mở; quay về thì sheet và lý do đang nhập phải còn.
    func testPushOverOpenSheetKeepsTheReason() {
        let app = openFromInvoice()
        tap(app, app.buttons["transfer.reject"])
        tap(app, app.buttons["Chưa thấy tiền về tài khoản"])
        XCTAssertTrue(contains(app, "27/300"))
        let submit = app.buttons["transfer.reject.submit"]
        XCTAssertTrue(submit.waitUntil("hittable == true"))
        postSignal("push-claim")
        let covered = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == false"), object: submit)
        XCTAssertEqual(XCTWaiter().wait(for: [covered], timeout: 25), .completed, "Màn của push phải phủ lên sheet")
        backTo(app, "Phụ huynh báo đã chuyển khoản")
        app.buttons["Quay lại"].firstMatch.tap()
        let back = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: submit)
        XCTAssertEqual(XCTWaiter().wait(for: [back], timeout: 10), .completed, "Sheet phải còn mở")
        XCTAssertTrue(contains(app, "27/300"))
    }

    func testPushOfAnotherSpaceStaysOnNotifications() {
        let app = openInvoice("push-other")
        XCTAssertTrue(contains(app, "Phụ huynh báo đã chuyển khoản"))
        XCTAssertFalse(app.staticTexts["Bằng số còn nợ"].waitForExistence(timeout: 2))
    }

    // MARK: - Tiện ích

    private func launch(_ scenario: String?) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-claims"] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        return app
    }

    private func openInvoice(_ scenario: String?) -> XCUIApplication {
        let app = launch(scenario)
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
        tap(app, app.staticTexts["Học viên Một"])
        return app
    }

    private func openFromInvoice(_ scenario: String? = nil) -> XCUIApplication {
        let app = openInvoice(scenario)
        tap(app, app.buttons["transfer.open"])
        see(app, "Báo chuyển khoản")
        return app
    }

    private func openDebts(_ scenario: String? = nil) -> XCUIApplication {
        let app = launch(scenario)
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
        app.buttons["Công nợ"].tap()
        return app
    }

    private func openFromDebt(_ scenario: String? = nil) -> XCUIApplication {
        let app = openDebts(scenario)
        see(app, "Tổng công nợ")
        let row = app.staticTexts.matching(NSPredicate(format: "label ENDSWITH %@", "· Toán 9A")).firstMatch
        for _ in 0..<4 where !row.exists { app.swipeUp() }
        tap(app, row)
        tap(app, app.buttons["transfer.open"])
        see(app, "Báo chuyển khoản")
        return app
    }

    private func confirm(_ app: XCUIApplication) {
        let button = app.buttons[confirmTitle]
        XCTAssertTrue(button.waitForExistence(timeout: 10))
        button.tap()
        let record = app.buttons["transfer.dialog.confirm"]
        XCTAssertTrue(record.waitForExistence(timeout: 5))
        record.tap()
    }

    private func typeAmount(_ app: XCUIApplication, _ digits: String) {
        let field = app.textFields["transfer.amount"]
        tap(app, field)
        field.enter(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 12) + digits)
    }

    /// Cuộn tới khi chạm được, đợi đứng yên rồi mới chạm.
    private func tap(_ app: XCUIApplication, _ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 10), "\(element)")
        for _ in 0..<5 where !element.isHittable { app.swipeUp() }
        var last = CGRect.null
        for _ in 0..<20 where element.frame != last {
            last = element.frame
            Thread.sleep(forTimeInterval: 0.2)
        }
        element.tap()
    }

    private func backTo(_ app: XCUIApplication, _ text: String) {
        app.buttons.matching(identifier: "Quay lại").allElementsBoundByIndex.last { $0.isHittable }?.tap()
        XCTAssertTrue(contains(app, text), text)
    }

    private func see(_ app: XCUIApplication, _ text: String) {
        XCTAssertTrue(app.staticTexts[text].firstMatch.waitForExistence(timeout: 10), text)
    }

    private func contains(_ app: XCUIApplication, _ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@", text, text)).firstMatch.waitForExistence(timeout: 10)
    }

    private func gone(_ element: XCUIElement, timeout: TimeInterval = 5) {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: timeout), .completed)
    }
}
