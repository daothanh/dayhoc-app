import XCTest

/// UI test hermetic tab Học phí giáo viên (T10, T10b), cùng ca với `FeesFlowTest` bên Android.
/// `-uiTestMode fees`: kỳ 11/2026 đang soạn ba bản nháp; `fees-empty`: chưa có kỳ (xem `UITestSupport.swift`).
final class TeacherFeesUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Tab Học phí → thẻ kỳ + hóa đơn → "Chốt & gửi 3 hóa đơn" → hộp thoại → "Chốt & gửi" → toast, kỳ thành "Đã chốt".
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

        XCTAssertTrue(app.staticTexts["Đã chốt 3 hóa đơn"].waitForExistence(timeout: 10), "Gửi xong phải báo toast")
        XCTAssertTrue(app.staticTexts["Đã chốt"].waitForExistence(timeout: 10), "Kỳ tải lại thành Đã chốt")
        XCTAssertFalse(app.buttons["fees.issue"].isEnabled, "Hết bản nháp thì nút tắt")
    }

    /// Chưa có kỳ: trạng thái trống A30, nút tắt.
    func testNoPeriodShowsEmptyStateAndDisabledButton() {
        let app = openFees("fees-empty")
        let month = Calendar(identifier: .gregorian).component(.month, from: Date())
        XCTAssertTrue(app.staticTexts["Chưa có hóa đơn kỳ tháng \(month)"].waitForExistence(timeout: 10), "Phải hiện trạng thái trống")
        XCTAssertFalse(app.buttons["fees.issue"].isEnabled)
    }

    /// T10a (`fees-invoice`): mở bản nháp → thấy dòng buổi → thêm giảm trừ → toast, tổng mới → quay lại thấy dòng tô nổi.
    /// Cùng ca với `InvoiceDetailFlowTest.mo_hoa_don_nhap_them_giam_tru_roi_quay_lai_thay_dong_to_noi` bên Android.
    func testOpenDraftInvoiceAddDiscountThenBackHighlightsRow() {
        let app = openFees("fees-invoice")
        XCTAssertTrue(app.staticTexts["Học viên Một"].waitForExistence(timeout: 10), "Phải có danh sách hóa đơn")
        app.staticTexts["Học viên Một"].tap()

        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Một"].waitForExistence(timeout: 10), "Phải mở chi tiết hóa đơn")
        XCTAssertTrue(app.staticTexts["T11/2026 · Toán 9A"].exists)
        XCTAssertTrue(app.staticTexts["TỪNG BUỔI"].exists)
        XCTAssertTrue(app.staticTexts["Vắng có phép · Không tính"].exists)
        app.buttons["Xem 2 buổi khác"].tap()
        XCTAssertTrue(app.staticTexts["07/11 · Toán 9A"].waitForExistence(timeout: 5), "Mở rộng phải thấy đủ 7 buổi")

        app.buttons["invoice.discount"].tap()
        XCTAssertTrue(app.staticTexts["Thêm giảm trừ"].waitForExistence(timeout: 5), "Phải mở sheet giảm trừ")
        let amount = app.textFields["adjust.amount"]
        amount.tap()
        amount.typeText("100000")
        app.buttons["Giảm trừ anh chị em"].tap()
        app.buttons["adjust.save"].tap()

        XCTAssertTrue(app.staticTexts["Đã lưu điều chỉnh"].waitForExistence(timeout: 10), "Lưu xong phải báo toast")
        XCTAssertTrue(app.staticTexts["1.100.000 đ"].waitForExistence(timeout: 5), "Tổng phải trừ 100.000 đ")
        XCTAssertTrue(app.staticTexts["− 100.000 đ"].exists, "Phải có dòng giảm trừ")

        app.buttons["Quay lại"].tap()
        let highlighted = app.buttons.matching(NSPredicate(format: "value == %@", "Vừa cập nhật")).firstMatch
        XCTAssertTrue(highlighted.waitForExistence(timeout: 10), "Quay lại T10 phải tô dòng vừa sửa")
        XCTAssertTrue(highlighted.label.contains("Học viên Một"))
        XCTAssertTrue(app.staticTexts["1.100.000 đ"].waitForExistence(timeout: 5), "Danh sách phải tải lại tổng mới")
    }

    /// T10a: lưu lỗi kết nối → báo ngay trong sheet, lưu lại thì thành công.
    /// Cùng ca với `InvoiceDetailFlowTest.luu_giam_tru_loi_mang_thi_bao_trong_sheet_luu_lai_cung_khoa` bên Android.
    func testAdjustNetworkErrorShowsInsideSheetThenRetrySaves() {
        let app = openFees("fees-invoice")
        XCTAssertTrue(app.staticTexts["Học viên Một"].waitForExistence(timeout: 10), "Phải có danh sách hóa đơn")
        app.staticTexts["Học viên Một"].tap()
        let discount = app.buttons["invoice.discount"]
        XCTAssertTrue(discount.waitForExistence(timeout: 10), "Phải mở chi tiết hóa đơn")
        discount.tap()
        let amount = app.textFields["adjust.amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 5), "Phải mở sheet giảm trừ")
        amount.tap()
        // Máy chủ giả trả 503 cho lần lưu đầu của số tiền này.
        amount.typeText("503")
        app.buttons["Giảm trừ anh chị em"].tap()
        app.buttons["adjust.save"].tap()

        let error = app.staticTexts["invoice.writeError"]
        XCTAssertTrue(error.waitForExistence(timeout: 10), "Lỗi phải hiện trong sheet")
        XCTAssertTrue(error.isHittable, "Lỗi không được bị che")
        XCTAssertTrue(app.staticTexts["Thêm giảm trừ"].exists, "Sheet phải còn mở")

        app.buttons["adjust.save"].tap()
        XCTAssertTrue(app.staticTexts["Đã lưu điều chỉnh"].waitForExistence(timeout: 10), "Lưu lại phải thành công")
    }

    /// T10a: hóa đơn đã gửi chưa thu → menu "Hủy hóa đơn" → nhập lý do → toast, banner đã hủy → quay lại thấy "Đã hủy".
    func testVoidIssuedInvoiceWithReason() {
        let app = openFees("fees-invoice")
        XCTAssertTrue(app.staticTexts["Học viên Hai"].waitForExistence(timeout: 10), "Phải có danh sách hóa đơn")
        app.staticTexts["Học viên Hai"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Hai"].waitForExistence(timeout: 10), "Phải mở chi tiết hóa đơn")

        app.buttons["invoice.more"].tap()
        let action = app.buttons["Hủy hóa đơn"]
        XCTAssertTrue(action.waitForExistence(timeout: 5), "Menu phải có Hủy hóa đơn")
        action.tap()
        XCTAssertTrue(app.staticTexts["Hủy hóa đơn này?"].waitForExistence(timeout: 5), "Phải hỏi lại trước khi hủy")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Học viên Hai · 600.000 đ.")).firstMatch.exists)
        app.buttons["void.choice.only"].tap()
        let reason = app.textFields["void.reason"]
        reason.tap()
        reason.typeText("Sai số buổi học")
        app.buttons["void.confirm"].tap()

        XCTAssertTrue(app.staticTexts["Đã hủy hóa đơn"].waitForExistence(timeout: 10), "Hủy xong phải báo toast")
        XCTAssertTrue(app.staticTexts["Hóa đơn đã hủy"].waitForExistence(timeout: 5), "Phải hiện banner đã hủy")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Không có hóa đơn thay thế.")).firstMatch.exists)
        XCTAssertFalse(app.buttons["invoice.more"].exists, "Đã hủy thì không còn menu hủy")

        app.buttons["Quay lại"].tap()
        let highlighted = app.buttons.matching(NSPredicate(format: "value == %@", "Vừa cập nhật")).firstMatch
        XCTAssertTrue(highlighted.waitForExistence(timeout: 10), "Quay lại T10 phải tô dòng vừa hủy")
        XCTAssertTrue(highlighted.label.contains("Đã hủy"))
    }

    /// Server không tính được chênh lệch của tháng trước thì nêu lớp và buổi để giáo viên tự thêm.
    func testDraftWithUnresolvedAdjustment() {
        let app = openFees("fees-invoice", scenario: "unresolved")
        app.press(app.staticTexts["Học viên Một"])
        app.seePart("Hệ thống chưa tự tính được chênh lệch tháng 10")
        app.seePart("Toán 9A, buổi 05/10, 07/10. Hãy tự thêm giảm trừ hoặc phụ thu.")
    }

    private func openFees(_ mode: String, scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launch()
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        return app
    }
}
