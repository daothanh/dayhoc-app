import XCTest

/// UI test hermetic Công nợ chỉ xem (T11, T11d), cùng ca với `ReceivablesFlowTest` bên Android, thêm hai lối vào từ Hôm nay và hồ sơ.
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

    // MARK: - Tiện ích

    private func launch(_ mode: String, scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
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
