import XCTest

/// UI test hermetic tab Học phí giáo viên (T10, T10b), cùng ca với `FeesFlowTest` bên Android.
/// `-uiTestMode fees`: kỳ 11/2026 đang soạn ba bản nháp; `fees-empty`: chưa có kỳ (xem `UITestSupport.swift`).
final class TeacherFeesUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Tab Học phí → thẻ kỳ + hóa đơn → "Chốt & gửi 3 hóa đơn" → hộp thoại → "Chốt & gửi" → toast, kỳ thành "Đã gửi".
    func testOpenFeesThenIssueDrafts() {
        let app = openFees("fees")

        XCTAssertTrue(app.staticTexts["Kỳ tháng 11/2026"].waitForExistence(timeout: 10), "Phải có thẻ kỳ tháng 11")
        XCTAssertTrue(app.staticTexts["Học viên Một"].waitForExistence(timeout: 5), "Phải có danh sách hóa đơn")
        XCTAssertTrue(app.staticTexts["Chốt 30/11 · Hạn thanh toán 05/12"].exists)
        XCTAssertTrue(app.staticTexts["3.000.000 đ"].exists)

        let issue = app.buttons["fees.issue"]
        XCTAssertTrue(issue.isEnabled, "Còn bản nháp thì nút Chốt & gửi bật")
        issue.tap()
        XCTAssertTrue(app.staticTexts["Chốt & gửi 3 hóa đơn?"].waitForExistence(timeout: 5), "Phải mở hộp thoại xác nhận")
        app.buttons["fees.confirm"].tap()

        XCTAssertTrue(app.staticTexts["Đã gửi 3 hóa đơn kèm VietQR"].waitForExistence(timeout: 10), "Gửi xong phải báo toast")
        XCTAssertTrue(app.staticTexts["Đã gửi"].waitForExistence(timeout: 10), "Kỳ tải lại thành Đã gửi")
        XCTAssertFalse(app.buttons["fees.issue"].isEnabled, "Hết bản nháp thì nút tắt")
    }

    /// Chưa có kỳ: trạng thái trống A30, nút tắt.
    func testNoPeriodShowsEmptyStateAndDisabledButton() {
        let app = openFees("fees-empty")
        let month = Calendar(identifier: .gregorian).component(.month, from: Date())
        XCTAssertTrue(app.staticTexts["Chưa có hóa đơn kỳ tháng \(month)"].waitForExistence(timeout: 10), "Phải hiện trạng thái trống")
        XCTAssertFalse(app.buttons["fees.issue"].isEnabled)
    }

    private func openFees(_ mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode]
        app.launch()
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        return app
    }
}
