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

    /// backend#249, cùng ca với `ParentSpaceFlowTest.tra_mot_phan_van_thay_ma_va_so_con_no` bên Android: giáo viên ghi thu một phần, mở lại
    /// hóa đơn thì mã VietQR và số tiền theo số còn nợ.
    func testPartialPaymentKeepsQrWithRemainingAmount() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented", "-uiTestScenario", "partial"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Tuần này"].waitForExistence(timeout: 20), "Phải vào tab Con trước")
        app.buttons["nav.2"].tap()
        let card = app.staticTexts["Học phí T11/2026"]
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        card.tap()
        let qr = app.descendants(matching: .any)["invoice.qr"]
        XCTAssertTrue(qr.waitForExistence(timeout: 10), "Phải có mã VietQR")
        XCTAssertEqual(qr.label, "Mã VietQR chuyển khoản 2.500.000 đ, nội dung TH 25K7Q9")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn T11/2026"].waitForNonExistence(timeout: 10))
        card.tap()
        XCTAssertTrue(app.staticTexts["Đã trả một phần"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Hãy chuyển khoản số còn lại với nội dung bên dưới."].exists)
        XCTAssertEqual(qr.label, "Mã VietQR chuyển khoản 2.000.000 đ, nội dung TH 25K7Q9")
        app.buttons["invoice.copy.amount"].tap()
        XCTAssertTrue(app.staticTexts["Đã sao chép số tiền"].waitForExistence(timeout: 5))
        let label = app.staticTexts["Số tiền"].frame
        let amounts = app.staticTexts.matching(identifier: "2.000.000 đ").allElementsBoundByIndex
        XCTAssertTrue(amounts.contains { abs($0.frame.minX - label.minX) < 1 }, "Dòng Số tiền phải ghi số còn nợ")
    }

    /// D1-34: hóa đơn cũ không có tên ngân hàng thì tra danh mục theo mã.
    func testOldInvoiceLooksUpBankName() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented", "-uiTestScenario", "no-bank-name"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Tuần này"].waitForExistence(timeout: 20), "Phải vào tab Con trước")
        app.buttons["nav.2"].tap()
        let card = app.staticTexts["Học phí T11/2026"]
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        card.tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Vietcombank · 0000000000001")).firstMatch.waitForExistence(timeout: 10))
    }

    /// backend#239 P8, cùng ca với `ParentSpaceFlowTest.hoa_don_khong_thu_dong_nao_va_hoa_don_da_huy` bên Android.
    func testPaidWithoutPaymentAndVoidedInvoice() {
        for scenario in ["paid-zero", "void"] {
            let app = XCUIApplication()
            app.launchArguments += ["-uiTestMode", "parent-consented", "-uiTestScenario", scenario]
            app.launch()
            XCTAssertTrue(app.staticTexts["Tuần này"].waitForExistence(timeout: 20), "Phải vào tab Con trước")
            app.buttons["nav.2"].tap()
            let card = app.staticTexts["Học phí T11/2026"]
            XCTAssertTrue(card.waitForExistence(timeout: 10))
            card.tap()
            if scenario == "void" {
                let note = "Nếu đã chuyển khoản theo hóa đơn này, hãy báo giáo viên trước khi chuyển tiếp."
                XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", note)).firstMatch.waitForExistence(timeout: 10))
            } else {
                XCTAssertTrue(app.staticTexts["Hóa đơn đã thanh toán đủ"].waitForExistence(timeout: 10))
                XCTAssertTrue(app.staticTexts["Bạn không cần chuyển khoản cho hóa đơn này."].exists)
                XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "đã xác nhận")).firstMatch.exists)
            }
            app.terminate()
        }
    }

    /// #46b, cùng ca với `ParentSpaceFlowTest.bao_da_chuyen_khoan_kem_anh_bien_lai` bên Android: P03 → "Tôi đã chuyển khoản" → chọn ảnh
    /// (ảnh giả của UI test thay PhotosPicker) → Gửi → toast, hóa đơn tải lại thành chờ xác nhận, nút tắt. Máy chủ giả từ chối PUT có token.
    func testClaimTransferWithReceiptPhoto() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented"]
        app.launch()

        XCTAssertTrue(app.staticTexts["Tuần này"].waitForExistence(timeout: 20), "Phải vào tab Con trước")
        app.buttons["nav.2"].tap()
        let card = app.staticTexts["Học phí T11/2026"]
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        card.tap()

        let open = app.buttons["claim.open"]
        XCTAssertTrue(open.waitForExistence(timeout: 10), "Phải có nút Tôi đã chuyển khoản")
        open.tap()
        XCTAssertTrue(app.staticTexts["Báo đã chuyển khoản"].waitForExistence(timeout: 5), "Phải mở sheet")
        let send = app.buttons["claim.send"]
        XCTAssertFalse(send.isEnabled, "Chưa có ảnh thì chưa gửi được")
        XCTAssertEqual(app.textFields["claim.amount"].value as? String, "2.500.000")
        app.buttons["claim.pick"].tap()
        XCTAssertTrue(app.staticTexts["Ảnh biên lai đã chọn"].waitForExistence(timeout: 5))
        XCTAssertTrue(send.isEnabled)
        send.tap()

        XCTAssertTrue(app.staticTexts["Đã báo chuyển khoản cho giáo viên"].waitForExistence(timeout: 10), "Gửi xong phải báo toast")
        XCTAssertTrue(app.staticTexts["Chờ giáo viên xác nhận"].waitForExistence(timeout: 10), "Hóa đơn phải tải lại thành chờ xác nhận")
        XCTAssertFalse(app.descendants(matching: .any)["invoice.qr"].exists, "Chờ xác nhận thì ẩn QR")
        XCTAssertFalse(app.buttons["claim.open"].isEnabled, "Đã báo thì nút tắt")
    }
}
