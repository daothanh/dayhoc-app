import XCTest

/// UI test hermetic Công nợ (T11, T11d), hủy khoản thu (T11e), gửi lời nhắc (T11f), cùng ca với `ReceivablesFlowTest` bên Android, thêm hai lối vào từ Hôm nay và hồ sơ.
/// `-uiTestMode fees-debts`: học viên Một quá hạn 2 ngày, học viên Hai chưa tới hạn (xem `UITestSupport.swift`).
final class ReceivablesUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// T11 → T11d → T10a → chạm lại dòng công nợ: về đúng T11d đang có, một lần Quay lại là về danh sách.
    func testOpenStudentDebtThenInvoiceThenBackToSameScreen() {
        let app = openDebts()
        XCTAssertTrue(app.staticTexts["CÒN NỢ (2)"].waitForExistence(timeout: 10), "Phải có danh sách còn nợ")
        XCTAssertTrue(app.staticTexts["2 học sinh còn nợ"].exists)
        XCTAssertTrue(app.staticTexts["Quá hạn 2 ngày · Toán 9A"].exists)
        app.staticTexts["Học viên Một"].tap()

        XCTAssertTrue(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"].waitForExistence(timeout: 10), "Phải mở công nợ của học sinh")
        XCTAssertTrue(contains(app, "TH-i1 · Đã trả 200.000 đ / 1.000.000 đ"))
        XCTAssertTrue(contains(app, "Tiền mặt · 01/12/2026 · TH-i1"))
        XCTAssertTrue(contains(app, "Lý do hủy: Ghi nhầm"))
        XCTAssertTrue(contains(app, "TH-i1 · quá hạn 1 ngày"))

        app.buttons["debt.invoice.i1"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Một"].waitForExistence(timeout: 10), "Phải mở chi tiết hóa đơn")
        let row = app.buttons["invoice.debt"]
        XCTAssertTrue(row.waitForExistence(timeout: 5), "Phải có dòng công nợ của học sinh")
        row.tap()
        XCTAssertTrue(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"].waitForExistence(timeout: 10), "Phải về công nợ của học sinh")
        waitGone(app.staticTexts["Hóa đơn · Học viên Một"])
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Tổng công nợ"].waitForExistence(timeout: 10), "Không được chồng thêm màn")
    }

    func testFilterOverdueAndSort() {
        let app = openDebts()
        XCTAssertTrue(app.staticTexts["CÒN NỢ (2)"].waitForExistence(timeout: 10))
        app.buttons["Quá hạn"].tap()
        XCTAssertTrue(app.staticTexts["QUÁ HẠN (1)"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Học viên Một"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Học viên Hai"].exists)
        app.buttons["31–60 ngày"].tap()
        XCTAssertTrue(app.staticTexts["Không có học sinh nào nợ 31–60 ngày."].waitForExistence(timeout: 10))
        app.buttons["Tất cả"].tap()
        XCTAssertTrue(app.staticTexts["Học viên Hai"].waitForExistence(timeout: 10))

        app.buttons["debts.sort"].tap()
        let byName = app.buttons["Tên (A → Z)"]
        XCTAssertTrue(byName.waitForExistence(timeout: 5), "Phải mở menu sắp xếp")
        byName.tap()
        XCTAssertTrue(app.buttons["Sắp xếp: Tên"].waitForExistence(timeout: 10))
        let one = app.staticTexts["Học viên Một"], two = app.staticTexts["Học viên Hai"]
        XCTAssertTrue(two.waitForExistence(timeout: 10) && one.exists)
        XCTAssertLessThan(two.frame.minY, one.frame.minY, "Danh sách phải theo thứ tự mới của máy chủ")
    }

    func testNobodyOwesShowsEmptyStateWithoutCardOrChips() {
        let app = openDebts(scenario: "none")
        XCTAssertTrue(app.staticTexts["Không còn công nợ"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Tổng công nợ"].exists)
        XCTAssertFalse(app.buttons["Quá hạn"].exists)
    }

    func testNetworkErrorThenRetry() {
        let app = openDebts(scenario: "flaky")
        XCTAssertTrue(app.staticTexts["Không tải được công nợ"].waitForExistence(timeout: 10))
        app.buttons["Thử lại"].tap()
        XCTAssertTrue(app.staticTexts["CÒN NỢ (2)"].waitForExistence(timeout: 10))
        app.staticTexts["Học viên Một"].tap()
        XCTAssertTrue(app.staticTexts["Không tải được công nợ của học sinh"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Học viên Một"].exists, "Tên học sinh vẫn ở thanh đầu khi tải lỗi")
        app.buttons["Thử lại"].tap()
        XCTAssertTrue(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"].waitForExistence(timeout: 10))
    }

    /// Quay về danh sách mà tải lại lỗi: giữ số cũ, báo toast.
    func testRefreshFailureKeepsListAndShowsToast() {
        let app = openDebts(scenario: "refresh-failed")
        XCTAssertTrue(app.staticTexts["CÒN NỢ (2)"].waitForExistence(timeout: 10))
        app.staticTexts["Học viên Hai"].tap()
        XCTAssertTrue(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Khoản này chưa vào hóa đơn nào nên chưa ghi thu được trên app."].exists)
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Không làm mới được, thử lại sau."].waitForExistence(timeout: 10), "Tải lại lỗi phải báo")
        XCTAssertTrue(app.staticTexts["CÒN NỢ (2)"].exists)
    }

    /// Hôm nay: dòng "Học sinh quá hạn" mở thẳng Công nợ với chip Quá hạn.
    func testTodayOverdueRowOpensDebtsWithOverdueChip() {
        let app = launch("fees-debts")
        let row = app.buttons["today.overdue"]
        XCTAssertTrue(row.waitForExistence(timeout: 20), "Hôm nay phải có dòng Học sinh quá hạn")
        XCTAssertEqual(row.label, "Học sinh quá hạn, 1 học sinh, tổng 800.000 đồng")
        row.tap()
        XCTAssertTrue(app.staticTexts["QUÁ HẠN (1)"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Quá hạn"].isSelected)
    }

    /// Hồ sơ học sinh: dòng "Công nợ hiện tại" mở T11d, quay lại về hồ sơ.
    func testProfileDebtRowOpensStudentDebt() {
        let app = launch("classes")
        let tab = app.buttons["nav.2"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
        XCTAssertTrue(app.staticTexts["Toán 9A"].waitForExistence(timeout: 10))
        XCTAssertGreaterThanOrEqual(app.buttons["Đang mở 3"].frame.height, 44, "Vùng chạm của DhSegmented")
        app.staticTexts["Toán 9A"].tap()
        let student = app.staticTexts["Nguyễn Văn An"]
        XCTAssertTrue(student.waitForExistence(timeout: 10), "Phải có học sinh trong lớp")
        student.tap()
        let debt = app.buttons["studentProfile.debt"]
        XCTAssertTrue(debt.waitForExistence(timeout: 10), "Hồ sơ phải có dòng công nợ")
        XCTAssertEqual(debt.label, "Công nợ hiện tại, 800.000 đồng, xem hóa đơn, khoản thu, lời nhắc")
        XCTAssertGreaterThanOrEqual(debt.frame.height, 44)
        debt.tap()
        XCTAssertTrue(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"].waitForExistence(timeout: 10))
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(debt.waitForExistence(timeout: 10), "Quay lại phải về hồ sơ")
    }

    /// Công tắc nhắc nợ của một em ở T11d: một lớp lỗi thì nêu lớp, thử lại được.
    func testDunningSwitchOneClassFailsThenRetry() {
        let app = openStudent(scenario: "dunning-fails")
        let toggle = app.descendants(matching: .any)["studentDunning.switch"].firstMatch
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang bật"))
        XCTAssertEqual(toggle.label, "Nhắc nợ tự động cho mọi lớp của Học viên Một")
        app.press(toggle)
        app.see("Chưa tắt hết")
        app.see("Lớp Lý 9 chưa lưu được nên phụ huynh của Học viên Một vẫn nhận lời nhắc.")
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang bật"))
        app.press(app.buttons["Thử lại"])
        app.see("Đã tắt nhắc nợ cho Học viên Một")
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang tắt"))
        app.gone("Chưa tắt hết")
    }

    /// T10 → T10a → T11d → chạm đúng hóa đơn đó: về T10a đang có, một lần Quay lại là về danh sách hóa đơn.
    func testInvoiceThenDebtThenSameInvoiceDoesNotStack() {
        let app = launch("fees-debts")
        XCTAssertTrue(app.buttons["nav.3"].waitForExistence(timeout: 20))
        app.buttons["nav.3"].tap()
        XCTAssertTrue(app.staticTexts["Học viên Một"].waitForExistence(timeout: 10), "Phải có danh sách hóa đơn")
        app.staticTexts["Học viên Một"].tap()
        XCTAssertTrue(app.buttons["invoice.debt"].waitForExistence(timeout: 10))
        app.buttons["invoice.debt"].tap()
        XCTAssertTrue(app.buttons["debt.invoice.i1"].waitForExistence(timeout: 10))
        app.buttons["debt.invoice.i1"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Một"].waitForExistence(timeout: 10))
        waitGone(app.staticTexts["HÓA ĐƠN CÒN NỢ (1)"])
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Kỳ tháng 11/2026"].waitForExistence(timeout: 10), "Không được chồng thêm màn")
    }

    // MARK: - T11e, T11f

    /// Thiếu lý do → mất mạng → thử lại → đã hủy; T11 và Kỳ này (AC-19) có số mới.
    func testVoidPaymentMissingReasonNetworkErrorThenRetry() {
        let app = openDebts(scenario: "write-flaky")
        let student = app.staticTexts["Học viên Một"]
        XCTAssertTrue(student.waitForExistence(timeout: 10))
        student.tap()
        openVoidDialog(app, amount: "200.000 đ")
        XCTAssertTrue(app.staticTexts["Hóa đơn TH-i1 (T11/2026) sẽ nợ trở lại số tiền này."].exists)
        XCTAssertTrue(contains(app, "có thể nhận lời nhắc nợ tiếp theo"))
        XCTAssertTrue(app.staticTexts["Không hoàn tác được."].exists)
        let confirm = app.buttons["debt.void.confirm"]
        confirm.tap()
        XCTAssertTrue(contains(app, "Bắt buộc nhập"), "Thiếu lý do phải báo dưới ô")

        typeReason(app)
        tapWhenStill(confirm)
        XCTAssertTrue(contains(app, "Chưa rõ đã hủy chưa"), "Mất mạng phải giữ hộp và nói chưa rõ")
        tapWhenStill(confirm)
        XCTAssertTrue(app.staticTexts["Đã hủy khoản thu 200.000 đ"].waitForExistence(timeout: 10), "Phải báo toast")
        XCTAssertTrue(contains(app, "Lý do hủy: Nhầm học sinh"))
        XCTAssertFalse(app.buttons["Thao tác khác"].exists, "Khoản đã hủy không còn menu")
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(contains(app, "1.500.000 đ"), "Danh sách phải có tổng mới")
        app.buttons["Kỳ này"].tap()
        XCTAssertTrue(contains(app, "Chưa trả"), "Kỳ này phải có trạng thái mới của hóa đơn")
    }

    func testVoidDialogOverpaidWhenAutoReminderOff() {
        let app = openStudent(scenario: "overpaid")
        openVoidDialog(app, amount: "1.300.000 đ")
        XCTAssertTrue(app.staticTexts["Hóa đơn TH-i1 (T11/2026) sẽ được tính lại số còn nợ."].waitForExistence(timeout: 5))
        XCTAssertTrue(contains(app, "Phần trả thừa 300.000 đ bị rút khỏi số dư của học sinh."))
        XCTAssertTrue(app.staticTexts["Phụ huynh không nhận báo riêng về việc hủy."].exists)
        app.buttons["Giữ lại"].tap()
        waitGone(app.staticTexts["Hủy khoản thu 1.300.000 đ?"])
    }

    func testVoidWhenInvoiceCannotLoadStillWorks() {
        let app = openStudent(scenario: "overpaid-old")
        openVoidDialog(app, amount: "1.300.000 đ")
        XCTAssertTrue(contains(app, "Hóa đơn TH-i1 sẽ được tính lại số còn nợ. Nếu khoản này có phần trả thừa"))
        typeReason(app)
        tapWhenStill(app.buttons["debt.void.confirm"])
        XCTAssertTrue(app.staticTexts["Đã hủy khoản thu 1.300.000 đ"].waitForExistence(timeout: 10))
    }

    func testRemindThenLimitedTo24Hours() {
        let app = openStudent()
        let remind = app.buttons["debt.remind.i1"]
        XCTAssertTrue(remind.waitForExistence(timeout: 10))
        remind.tap()
        XCTAssertTrue(app.staticTexts["Gửi lời nhắc cho phụ huynh em Học viên Một?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Hóa đơn T11/2026 (TH-i1) còn nợ 800.000 đ, quá hạn 2 ngày."].exists)
        app.buttons["Gửi nhắc"].tap()
        XCTAssertTrue(app.staticTexts["Đã ghi nhận lời nhắc cho phụ huynh em Học viên Một"].waitForExistence(timeout: 10))
        XCTAssertTrue(contains(app, "Nhắc tay"))

        remind.tap()
        let send = app.buttons["Gửi nhắc"]
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        send.tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn này vừa được nhắc tay. Nhắc lại được từ 15:30 08/12/2026."].waitForExistence(timeout: 10))
        app.buttons["Đóng"].tap()
        waitGone(app.staticTexts["Chưa gửi lời nhắc"])
    }

    func testPendingInvoiceShowsBannerWithoutRecordOrRemindButtons() {
        let app = openStudent("Học viên Hai")
        XCTAssertTrue(contains(app, "Phụ huynh đã báo chuyển khoản"))
        XCTAssertTrue(contains(app, "Chưa ghi thu hoặc nhắc được cho tới khi bạn xử lý lần báo này."))
        XCTAssertFalse(app.buttons["debt.remind.i2"].exists)
        XCTAssertFalse(app.buttons["debt.record.i2"].exists)
    }

    // MARK: - Tiện ích

    private func openStudent(_ name: String = "Học viên Một", scenario: String? = nil) -> XCUIApplication {
        let app = openDebts(scenario: scenario)
        let row = app.staticTexts[name]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        return app
    }

    private func openVoidDialog(_ app: XCUIApplication, amount: String) {
        let more = app.buttons["debt.payment.more.p1"]
        XCTAssertTrue(more.waitForExistence(timeout: 10), "Khoản chưa hủy phải có menu Thao tác khác")
        XCTAssertEqual(app.buttons.matching(identifier: "Thao tác khác").count, 1, "Khoản đã hủy không có menu")
        for _ in 0..<3 where !more.isHittable { app.swipeUp() }
        more.tap()
        let action = app.buttons["Hủy khoản thu"]
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        action.tap()
        XCTAssertTrue(app.staticTexts["Hủy khoản thu \(amount)?"].waitForExistence(timeout: 5))
    }

    private func typeReason(_ app: XCUIApplication) {
        let reason = app.descendants(matching: .any)["debt.void.reason"].firstMatch
        XCTAssertTrue(reason.waitForExistence(timeout: 5))
        reason.tap()
        reason.typeText("Nhầm học sinh")
    }

    /// Bàn phím vừa mở hoặc đóng thì nút còn trượt: đợi đứng yên rồi mới chạm.
    private func tapWhenStill(_ button: XCUIElement) {
        var last = CGRect.null
        for _ in 0..<20 {
            let now = button.frame
            if now == last, button.isHittable { break }
            last = now
            Thread.sleep(forTimeInterval: 0.25)
        }
        button.tap()
    }

    private func launch(_ mode: String, scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        // Máy CI chạy giờ UTC: ngày hạn, giờ nhắc phải theo múi giờ của lớp học, không theo máy.
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        return app
    }

    private func openDebts(scenario: String? = nil) -> XCUIApplication {
        let app = launch("fees-debts", scenario: scenario)
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        app.buttons["Công nợ"].tap()
        return app
    }

    private func contains(_ app: XCUIApplication, _ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch.waitForExistence(timeout: 5)
    }

    private func waitGone(_ element: XCUIElement) {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 5), .completed)
    }
}
