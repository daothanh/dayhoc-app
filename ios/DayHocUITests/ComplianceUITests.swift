import XCTest

/// UI test hermetic Tuân thủ & thuế (T13) và Sổ doanh thu (T13b), cùng luồng chính với `ComplianceFlowTest` bên Android.
/// `-uiTestMode compliance`: "bây giờ" ở server là 2026, lũy kế 412.350.000 đ gần ngưỡng 500 triệu.
final class ComplianceUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testOpenComplianceThenBookThenSaveNumber() {
        let app = launch()
        let tab = app.buttons["nav.4"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()

        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Tuân thủ & thuế")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Phải có dòng Tuân thủ & thuế")
        app.seePart("Gần ngưỡng 500 triệu")
        row.tap()

        XCTAssertTrue(app.staticTexts["DOANH THU NĂM 2026"].waitForExistence(timeout: 10), "Phải mở Tuân thủ & thuế năm 2026")
        app.see("412.350.000 đ")
        app.see("Đã xong 0/2")
        app.seePart("Tiếp theo: Đăng ký hộ kinh doanh")

        // Sổ doanh thu đúng năm đang xem.
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Sổ doanh thu")).firstMatch)
        XCTAssertTrue(app.staticTexts["Lũy kế năm 2026"].waitForExistence(timeout: 10))
        app.seePart("Hủy khoản thu · Học viên Một")
        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["DOANH THU NĂM 2026"].waitForExistence(timeout: 10), "Quay lại phải về Tuân thủ & thuế")

        // Đánh dấu xong "Đăng ký hộ kinh doanh".
        app.press(element(app, "todo.registered"))
        app.see("Đã xong 1/2")

        // Lưu số giấy chứng nhận.
        app.press(element(app, "todo.number"))
        let field = app.textFields["reg.field"]
        XCTAssertTrue(field.waitForExistence(timeout: 10), "Phải mở sheet nhập số giấy")
        field.enter("MAU-0000-0001")
        app.press(app.buttons["reg.save"])
        app.see("Đã xong 2/2")
        app.seePart("Đã lưu: MAU-0000-0001")

        // Sửa dở rồi đóng: hỏi trước, tiếp tục sửa thì chữ còn nguyên.
        app.press(element(app, "todo.number"))
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.enter("X")
        app.press(app.buttons["Đóng"])
        app.press(app.buttons["dialog.stay"])
        XCTAssertTrue(field.waitUntil("value == %@", "MAU-0000-0001X"), "Tiếp tục sửa phải giữ chữ đang nhập")
        app.press(app.buttons["Đóng"])
        app.press(app.buttons["dialog.confirm"])
        XCTAssertTrue(app.staticTexts["DOANH THU NĂM 2026"].waitForExistence(timeout: 10))

        // Bỏ số đã lưu: hỏi, giữ lại thì về sheet, xác nhận thì bỏ.
        app.press(element(app, "todo.number"))
        app.press(app.buttons["Bỏ số đã lưu"])
        app.press(app.buttons["Giữ lại"])
        XCTAssertTrue(field.waitForExistence(timeout: 10), "Giữ lại phải về ô nhập số giấy")
        app.press(app.buttons["Bỏ số đã lưu"])
        app.press(app.buttons["Bỏ số"])
        app.see("Đã xong 1/2")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Quay lại phải về tab Thêm")
    }

    /// Thông báo thuế mở T13; Back về danh sách thông báo.
    func testTaxNotificationOpensComplianceAndBackReturnsToList() {
        let app = launch()
        XCTAssertTrue(app.buttons["nav.0"].waitForExistence(timeout: 20))
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Thông báo")).firstMatch)
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "400 triệu")).firstMatch
        app.press(row)
        XCTAssertTrue(app.staticTexts["DOANH THU NĂM 2026"].waitForExistence(timeout: 10), "Phải mở Tuân thủ & thuế")
        app.press(app.buttons["Quay lại"])
        XCTAssertTrue(row.waitForExistence(timeout: 10), "Quay lại phải về danh sách thông báo")
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "compliance"]
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        return app
    }
}
