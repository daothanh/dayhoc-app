import XCTest

/// UI test hermetic hủy kèm hóa đơn thay thế (backend#239), cùng ca với `InvoiceReplacementFlowTest` bên Android.
/// `-uiTestMode fees-replacement`, biến thể qua `-uiTestScenario` (xem `UITestSupport.swift`).
final class InvoiceReplacementUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testVoidAndReplaceCompareThenIssueSeparately() {
        let app = openInvoice()
        openVoidDialog(app)

        // Thiếu lựa chọn và lý do: báo tại chỗ, không gửi.
        app.buttons["void.confirm"].tap()
        XCTAssertTrue(app.staticTexts["void.choice.error"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Bắt buộc nhập"].exists)
        let replace = app.buttons["void.choice.replace"]
        XCTAssertEqual(replace.value as? String, "Chưa chọn, 1 trên 2")
        replace.tap()
        XCTAssertTrue(app.staticTexts["Sửa điểm danh trước khi hủy"].waitForExistence(timeout: 5))
        XCTAssertTrue(replace.isSelected)
        XCTAssertEqual(app.buttons["void.confirm"].label, "Hủy và tạo")
        typeReason(app)
        app.buttons["void.confirm"].tap()

        // Hóa đơn thay thế thế chỗ hóa đơn cũ với model mới.
        XCTAssertTrue(app.staticTexts["Đã hủy hóa đơn cũ. Xem lại hóa đơn thay thế rồi gửi."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["SO VỚI HÓA ĐƠN ĐÃ HỦY"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Còn 1 khoản chưa thêm lại"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Thay thế"].exists)
        XCTAssertTrue(contains(app, "Ít hơn").exists)

        // Mở hóa đơn cũ rồi theo link quay về đúng màn hóa đơn thay thế đang có.
        app.buttons["invoice.original"].tap()
        let link = app.buttons["invoice.replacement"]
        XCTAssertTrue(link.waitForExistence(timeout: 10))
        XCTAssertTrue(link.label.contains("Tính lại cho kỳ 12/2026"))
        link.tap()
        let issue = app.buttons["invoice.issue"]
        XCTAssertTrue(issue.waitForExistence(timeout: 10))
        XCTAssertTrue(link.waitForNonExistence(timeout: 5))

        XCTAssertTrue(issue.isEnabled)
        issue.tap()
        XCTAssertTrue(app.staticTexts["Chốt & gửi hóa đơn này?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Hóa đơn cũ có 1 khoản giảm trừ, phụ thu chưa thêm lại."].exists)
        app.buttons["invoice.issue.confirm"].tap()
        XCTAssertTrue(app.staticTexts["Đã gửi hóa đơn thay thế kèm VietQR"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["invoice.issue"].exists)

        // Lùi một lần là về T10.
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Kỳ tháng 12/2026"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Quay lại"].exists)
    }

    func testRefusedNewerPeriodKeepsDialogThenVoidOnly() {
        let app = openInvoice("refused")
        openVoidDialog(app)
        app.buttons["void.choice.replace"].tap()
        typeReason(app)
        app.buttons["void.confirm"].tap()
        let error = app.staticTexts["invoice.writeError"]
        XCTAssertTrue(error.waitForExistence(timeout: 10))
        XCTAssertTrue(error.label.contains("Đã có kỳ học phí mới hơn"))
        XCTAssertFalse(app.staticTexts["Sửa điểm danh trước khi hủy"].exists)
        let only = app.buttons["void.choice.only"]
        for _ in 0..<3 where !only.isHittable { app.staticTexts["Lý do hủy *"].swipeDown() }
        only.tap()
        XCTAssertTrue(error.waitForNonExistence(timeout: 5))
        XCTAssertEqual(app.buttons["void.confirm"].label, "Chỉ hủy")
        app.buttons["void.confirm"].tap()
        XCTAssertTrue(contains(app, "Không có hóa đơn thay thế.").waitForExistence(timeout: 10))
    }

    func testZeroWithoutIncurredLocksButton() {
        let app = openInvoice("blocked")
        XCTAssertTrue(contains(app, "Các khoản của kỳ này cộng lại bằng 0 đ").waitForExistence(timeout: 10))
        let issue = app.buttons["invoice.issue"]
        XCTAssertFalse(issue.isEnabled)
        XCTAssertTrue((issue.value as? String)?.contains("cộng lại bằng 0 đ") == true, "VoiceOver phải đọc lý do khóa")
        XCTAssertTrue(contains(app, "sửa điểm danh không được tính bù").exists)
    }

    func testZeroWithIncurredSettlesWithoutVietQR() {
        let app = openInvoice("covered")
        XCTAssertTrue(contains(app, "Phải thu 700.000 đ, đã trừ hết vào tiền trả thừa kỳ trước.").waitForExistence(timeout: 10))
        XCTAssertTrue(contains(app, "Ít hơn").waitForExistence(timeout: 10))
        let issue = app.buttons["invoice.issue"]
        XCTAssertEqual(issue.label, "Chốt hóa đơn này")
        issue.tap()
        XCTAssertTrue(app.staticTexts["Chốt hóa đơn này?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Sau khi chốt không sửa, không hủy được nữa."].exists)
        // Nhãn ngắn: hai nút ngang hàng (cỡ chữ mặc định).
        XCTAssertEqual(app.buttons["Xem lại"].frame.midY, app.buttons["invoice.issue.confirm"].frame.midY, accuracy: 1)
        app.buttons["invoice.issue.confirm"].tap()
        XCTAssertTrue(app.staticTexts["Đã chốt hóa đơn thay thế. Phụ huynh không phải trả thêm."].waitForExistence(timeout: 10))
    }

    func testDueBannerOnlyWhenDuePassed() {
        for (scenario, shown) in [("overdue", true), ("draft", false)] {
            let app = openInvoice(scenario)
            XCTAssertTrue(contains(app, "Ít hơn").waitForExistence(timeout: 10))
            app.buttons["invoice.issue"].tap()
            XCTAssertTrue(app.staticTexts["Chốt & gửi hóa đơn này?"].waitForExistence(timeout: 5))
            XCTAssertEqual(app.staticTexts["Phụ huynh sẽ thấy hóa đơn quá hạn và không có nhắc tự động."].exists, shown)
            app.terminate()
        }
    }

    /// Cùng ý với `DhDialogButtonsTest` bên Android: chữ lớn thì xếp dọc, nút chính ở trên, không ngắt dòng; đổi lựa chọn thì nút đứng yên.
    func testDialogButtonsStackWithLargeText() {
        let app = openInvoice(contentSize: "UICTContentSizeCategoryXXXL")
        openVoidDialog(app)
        let confirm = app.buttons["void.confirm"], keep = app.buttons["void.keep"]
        XCTAssertLessThanOrEqual(confirm.frame.maxY, keep.frame.minY)
        XCTAssertEqual(confirm.frame.height, keep.frame.height, accuracy: 1)
        XCTAssertLessThan(confirm.frame.height, 60, "Nhãn phải nằm trên một dòng")
        XCTAssertTrue(confirm.isHittable && keep.isHittable, "Nút ghim đáy, không bị đẩy khỏi màn")
        let top = keep.frame.minY
        app.buttons["void.choice.only"].tap()
        XCTAssertEqual(app.buttons["void.confirm"].label, "Chỉ hủy")
        XCTAssertEqual(keep.frame.minY, top, accuracy: 1)
    }

    private func contains(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func typeReason(_ app: XCUIApplication) {
        let reason = app.descendants(matching: .any)["void.reason"].firstMatch
        reason.tap()
        reason.typeText("Sai số buổi")
    }

    private func openVoidDialog(_ app: XCUIApplication) {
        app.buttons["invoice.more"].tap()
        let action = app.buttons["Hủy hóa đơn"]
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        action.tap()
        XCTAssertTrue(app.staticTexts["Hủy hóa đơn này?"].waitForExistence(timeout: 5))
    }

    private func openInvoice(_ scenario: String = "", contentSize: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-replacement", "-uiTestScenario", scenario]
        if let contentSize { app.launchArguments += ["-UIPreferredContentSizeCategoryName", contentSize] }
        app.launch()
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        let row = app.staticTexts["Học viên Một"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        XCTAssertTrue(app.staticTexts["Hóa đơn · Học viên Một"].waitForExistence(timeout: 10))
        return app
    }
}
