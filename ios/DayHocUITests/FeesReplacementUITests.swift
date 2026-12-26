import XCTest

/// UI test hermetic hóa đơn thay thế trên T10 (backend#239, P5–P7), cùng ca với `FeesReplacementFlowTest` bên Android.
/// `-uiTestMode fees-replacement-list`, biến thể qua `-uiTestScenario` (xem `UITestSupport.swift`).
final class FeesReplacementUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testOldPeriodBannerOpensInvoiceThenDisappearsAfterIssue() {
        let app = openFees("")
        XCTAssertTrue(app.staticTexts["Còn 1 hóa đơn thay thế chưa chốt"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Kỳ 11/2026 · Học viên Chi. Mở để xem lại và chốt."].waitForExistence(timeout: 10))
        openFromBannerAndIssue(app, "Mở hóa đơn thay thế của Học viên Chi, kỳ 11/2026")
    }

    func testClosedNewestPeriodShowsBannerLabelAndDisabledIssueAll() {
        let app = openFees("closed")
        XCTAssertTrue(app.staticTexts["Kỳ 12/2026 · Học viên Chi. Mở để xem lại và chốt."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Đã chốt"].exists)
        XCTAssertTrue(app.staticTexts["Thay thế · Bản nháp"].exists)
        XCTAssertFalse(app.buttons["fees.issue"].isEnabled)
        openFromBannerAndIssue(app, "Mở hóa đơn thay thế của Học viên Chi, kỳ 12/2026")
    }

    func testOldPeriodFailsBannerWithoutNameT10StillShown() {
        let app = openFees("failed")
        XCTAssertTrue(app.staticTexts["Kỳ 11/2026. Mở để xem lại và chốt."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Học viên Một"].exists)
        app.buttons["Mở hóa đơn thay thế, kỳ 11/2026"].tap()
        XCTAssertTrue(app.staticTexts["Chưa mở được hóa đơn thay thế. Thử lại sau."].waitForExistence(timeout: 10))
    }

    /// Bấm "Mở" ở banner (tìm hóa đơn lâu) rồi chạm một dòng: lượt tìm bị bỏ, quay lại danh sách cũng không tự mở hóa đơn kia.
    func testRowTapCancelsSlowBannerOpen() {
        let app = openFees("slow-open")
        let open = app.buttons["Mở hóa đơn thay thế của Học viên Chi, kỳ 11/2026"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        app.staticTexts["Học viên Một"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Một"].waitForExistence(timeout: 10), "Phải mở đúng dòng vừa chạm")
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Kỳ tháng 12/2026"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Hóa đơn · Học viên Chi"].waitForExistence(timeout: 15), "Không được tự mở hóa đơn đã thôi tìm")
    }

    func testIssueAllTellsReplacementCountAndDuePassed() { checkIssueAll("overdue", warned: true) }

    func testIssueAllWithoutWarningBeforeDue() { checkIssueAll("all", warned: false) }

    private func checkIssueAll(_ scenario: String, warned: Bool) {
        let app = openFees(scenario)
        XCTAssertTrue(app.staticTexts["Kỳ tháng 12/2026"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Còn 1 hóa đơn thay thế chưa chốt"].exists)
        XCTAssertTrue(app.staticTexts["Thay thế · Bản nháp"].exists)
        app.buttons["fees.issue"].tap()
        XCTAssertTrue(app.staticTexts["Chốt & gửi 2 hóa đơn?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Gồm 1 hóa đơn thay thế."].exists)
        // Số tính lại của GET /billing-periods/{id}; danh sách kỳ còn ghi 9.000.000 đ.
        XCTAssertTrue(app.staticTexts["Tổng 1.050.000 đ. Phụ huynh nhận hóa đơn kèm mã VietQR, trừ hóa đơn 0 đ. Sau khi gửi không sửa được nữa."].exists)
        XCTAssertEqual(app.staticTexts["Hóa đơn còn phải trả sẽ hiện quá hạn với phụ huynh và không có nhắc tự động."].exists, warned)
        app.buttons["fees.confirm"].tap()
        XCTAssertTrue(app.staticTexts["Đã chốt 2 hóa đơn"].waitForExistence(timeout: 10))
    }

    private func openFromBannerAndIssue(_ app: XCUIApplication, _ action: String) {
        app.buttons[action].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Chi"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["SO VỚI HÓA ĐƠN ĐÃ HỦY"].waitForExistence(timeout: 10))
        let issue = app.buttons["invoice.issue"]
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: issue)
        XCTAssertEqual(XCTWaiter().wait(for: [enabled], timeout: 10), .completed)
        issue.tap()
        XCTAssertTrue(app.staticTexts["Chốt & gửi hóa đơn này?"].waitForExistence(timeout: 5))
        app.buttons["invoice.issue.confirm"].tap()
        XCTAssertTrue(app.staticTexts["Đã gửi hóa đơn thay thế kèm VietQR"].waitForExistence(timeout: 10))
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Kỳ tháng 12/2026"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Còn 1 hóa đơn thay thế chưa chốt"].waitForNonExistence(timeout: 10))
    }

    private func openFees(_ scenario: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-replacement-list", "-uiTestScenario", scenario]
        app.launch()
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        return app
    }
}
