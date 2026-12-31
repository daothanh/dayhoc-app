import XCTest

/// UI test hermetic báo vắng (#22), cùng ca với `ParentSpaceFlowTest.bao_vang_roi_huy_tren_tab_Con` bên Android.
/// `-uiTestMode parent-consented`: đã đồng ý điều khoản, một con, một buổi ngày mai (xem `UITestSupport.swift`).
final class ParentAbsenceUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// "Báo vắng" → P04 chọn sẵn buổi tới → Lý do cá nhân → Gửi → P04a → về tab Con thấy báo vắng → Hủy → xác nhận → hết.
    func testReportThenCancelAbsence() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "parent-consented"]
        app.launch()

        let report = app.buttons["parent.absence.report"]
        XCTAssertTrue(report.waitForExistence(timeout: 20), "Không thấy nút Báo vắng ở tab Con")
        report.tap()
        XCTAssertTrue(app.staticTexts["Báo vắng cho Nguyễn Nam"].waitForExistence(timeout: 10))
        let send = app.buttons["absence.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 10))
        XCTAssertFalse(send.isEnabled, "Chưa chọn lý do thì chưa gửi được")
        app.buttons["Lý do cá nhân"].tap()
        XCTAssertTrue(send.isEnabled)
        send.tap()

        let back = app.buttons["Về trang của con"]
        XCTAssertTrue(back.waitForExistence(timeout: 10), "Gửi xong phải vào P04a")
        back.tap()

        // Buổi giả là ngày mai: "T2"…"T7", hoặc "CN" khi chạy vào thứ Bảy.
        let banner = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH %@ OR label BEGINSWITH %@", "Đã báo vắng T", "Đã báo vắng CN")).firstMatch
        XCTAssertTrue(banner.waitForExistence(timeout: 10), "Tab Con phải hiện báo vắng vừa gửi")
        app.buttons["Hủy"].tap()
        let confirm = app.buttons["absence.cancel.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: banner)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 10), .completed, "Hủy xong báo vắng phải biến mất")
    }
}
