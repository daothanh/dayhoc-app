import XCTest

/// UI test [T07] → [T07g] → [T07e]: mở học phí riêng, sửa giá và giảm trừ rồi lưu. Cùng ca chính với `FeeOverrideFlowTest` bên Android.
/// `-uiTestMode students`, scenario `fee` (xem `UITestStudents.swift`): Trần Bình học Toán 9A theo buổi 200.000 đ.
final class FeeOverrideUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testEditPriceAndDiscountThenSave() {
        let app = openFee("fee")
        app.press(app.buttons["studentProfile.class.e1"])
        app.press(app.buttons["class.feeOverride"])
        XCTAssertTrue(app.buttons["feeOverride.preview"].waitForExistence(timeout: 15))

        // Giảm trừ trước, giá sau: bàn phím mở thì thanh dưới dâng lên che nút thêm giảm trừ.
        app.press(app.buttons["feeOverride.discountAdd"])
        XCTAssertTrue(app.textFields["discount.name"].waitForExistence(timeout: 15))
        app.textFields["discount.name"].enter("Anh em cùng học")
        app.textFields["discount.value"].enter("20")
        app.press(app.buttons["discount.add"])

        app.textFields["feeOverride.amount"].enter("150000")

        app.press(app.buttons["feeOverride.preview"])
        app.see("Xác nhận học phí riêng")
        // Giá 150.000 giảm 20%.
        app.seePart("120.000 đ/buổi")
        app.press(app.buttons["feeOverride.save"])
        app.see("Đã lưu học phí riêng của Trần Bình")
    }

    private func openFee(_ scenario: String) -> XCUIApplication {
        let app = XCUIApplication.openStudents(scenario)
        app.press(app.staticTexts["Trần Bình"])
        XCTAssertTrue(app.buttons["studentProfile.edit"].waitForExistence(timeout: 15))
        return app
    }
}
