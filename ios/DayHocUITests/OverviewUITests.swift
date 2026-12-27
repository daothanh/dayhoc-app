import XCTest

/// UI test hermetic Tổng quan (T12) và Khoản thu của tháng (T12b), cùng luồng với `OverviewFlowTest` bên Android.
/// `-uiTestMode fees-overview`: "bây giờ" ở server là 11/2026 (xem `UITestSupport.swift`).
final class OverviewUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testViewMonthThenOpenPaymentsAndBack() {
        let app = launch()
        let tab = app.buttons["nav.3"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        let overview = app.buttons["Tổng quan"]
        XCTAssertTrue(overview.waitForExistence(timeout: 10))
        overview.tap()

        XCTAssertTrue(app.staticTexts["Tháng 11/2026"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Tháng sau"].isEnabled, "Đang ở tháng mới nhất thì không tiến được")
        app.seePart("Phải thu tháng 11 năm 2026, 72.400.000 đồng, còn bản nháp")
        app.seePart("Học sinh đang học, 46, hiện tại")

        // Đi tháng trước, số theo tháng đổi.
        app.press(app.buttons["Tháng trước"])
        XCTAssertTrue(app.staticTexts["Tháng 10/2026"].waitForExistence(timeout: 10))
        app.seePart("Đã thu tháng 10 năm 2026, 61.000.000 đồng")

        // Mở khoản thu của tháng.
        let collected = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Đã thu tháng 10 năm 2026")).firstMatch
        XCTAssertTrue(collected.waitForExistence(timeout: 10))
        collected.tap()
        XCTAssertTrue(app.staticTexts["Khoản thu 10/2026"].waitForExistence(timeout: 10), "Phải mở Khoản thu tháng 10")
        XCTAssertTrue(app.staticTexts["23 dòng, mới nhất trước"].exists)
        app.seePart("Hủy khoản thu, Học viên 2, trừ 600.000 đồng")
        app.seePart("28/11 · Hình thức khác")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Tháng 10/2026"].waitForExistence(timeout: 10), "Quay lại phải về Tổng quan")
    }

    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-overview"]
        // Máy CI chạy giờ UTC: ngày hạn phải theo múi giờ của lớp học, không theo máy.
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        return app
    }
}
