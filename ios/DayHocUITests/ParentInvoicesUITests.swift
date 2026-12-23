import XCTest

/// UI test hermetic tab Học phí (#46a), cùng ca với `ParentSpaceFlowTest.hoc_phi_mo_hoa_don_thay_QR_sao_chep_noi_dung` bên Android.
/// `-uiTestMode parent-consented`: đã đồng ý điều khoản, một con, một hóa đơn chưa trả có VietQR (xem `UITestSupport.swift`).
final class ParentInvoicesUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Tab Học phí → thẻ hóa đơn → P03 có mã VietQR → "Sao chép" nội dung → toast.
    func testOpenInvoiceShowsQrAndCopiesTransferNote() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented"]
        app.launch()

        XCTAssertTrue(app.staticTexts["Tuần này"].waitForExistence(timeout: 20), "Phải vào tab Con trước")
        let fees = app.buttons["nav.2"]
        XCTAssertTrue(fees.isEnabled, "Tab Học phí đã mở")
        fees.tap()

        let card = app.staticTexts["Học phí T11/2026"]
        XCTAssertTrue(card.waitForExistence(timeout: 10), "Danh sách phải có hóa đơn tháng 11")
        card.tap()

        XCTAssertTrue(app.staticTexts["Hóa đơn T11/2026"].waitForExistence(timeout: 10), "Phải mở chi tiết hóa đơn")
        XCTAssertTrue(app.descendants(matching: .any)["invoice.qr"].waitForExistence(timeout: 10), "Phải có mã VietQR")
        let copy = app.buttons["invoice.copy.note"]
        for _ in 0..<5 where !copy.isHittable { app.swipeUp() }
        copy.tap()
        XCTAssertTrue(app.staticTexts["Đã sao chép nội dung chuyển khoản"].waitForExistence(timeout: 5), "Sao chép xong phải báo toast")
    }
}
