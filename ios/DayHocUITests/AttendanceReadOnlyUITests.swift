import XCTest

/// UI test hermetic cho lô điểm danh bị giữ vì lớp chỉ đọc (vượt gói). App khởi động với `-uiTestMode attendance-readonly`
/// (máy chủ giả từ chối lô `READONLY_PLAN_LIMIT`) hoặc `attendance-failed` (từ chối bằng lỗi khác), xem `UITestSupport.swift`.
/// Lớp Hóa 10 có một buổi đang dạy hôm nay. Outbox và UserDefaults được xóa mỗi lần khởi động nên các bài độc lập.
final class AttendanceReadOnlyUITests: XCTestCase {
    private static let kept = "Điểm danh vẫn lưu trên máy, sẽ gửi khi bạn nâng cấp Pro."

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Lưu ở lớp chỉ đọc → banner "vẫn lưu trên máy" + "Gửi lại" + "Bỏ điểm danh này"; về Hôm nay thẻ hiện "Chờ nâng cấp".
    func testReadOnlyRejectionKeepsBatchAndShowsAwaitingUpgrade() {
        let app = saveAttendance(mode: "attendance-readonly")

        let banner = app.descendants(matching: .any).matching(Self.labelContains(Self.kept)).firstMatch
        XCTAssertTrue(banner.waitForExistence(timeout: 10), "Phải báo điểm danh vẫn lưu trên máy")
        XCTAssertTrue(app.buttons["Gửi lại"].exists)
        XCTAssertTrue(app.buttons["Bỏ điểm danh này"].exists)
        app.press(app.buttons["Xem gói của bạn"])
        app.see("Gói của bạn")
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["Bỏ điểm danh này"].waitForExistence(timeout: 10), "Quay lại thì lô vẫn còn")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Chờ nâng cấp"].waitForExistence(timeout: 10), "Thẻ buổi phải hiện Chờ nâng cấp")
        XCTAssertFalse(app.staticTexts["Đồng bộ lỗi"].exists, "Lô chỉ đọc không phải Đồng bộ lỗi")
    }

    /// Lỗi khác (422) vẫn giữ lô `failed` nhưng thẻ hiện "Đồng bộ lỗi", không phải "Chờ nâng cấp".
    func testOtherRejectionShowsSyncFailed() {
        let app = saveAttendance(mode: "attendance-failed")

        XCTAssertTrue(app.buttons["Gửi lại"].waitForExistence(timeout: 10), "Lô lỗi phải có nút Gửi lại")
        XCTAssertFalse(app.buttons["Bỏ điểm danh này"].exists, "Chỉ lô chỉ đọc mới có nút bỏ")

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.staticTexts["Đồng bộ lỗi"].waitForExistence(timeout: 10), "Thẻ buổi phải hiện Đồng bộ lỗi")
        XCTAssertFalse(app.staticTexts["Chờ nâng cấp"].exists)
    }

    /// "Bỏ điểm danh này": "Ở lại" giữ lô; xác nhận thì xóa lô, màn tải lại (hết nút Gửi lại), Hôm nay hết chip.
    func testDiscardKeptBatch() {
        let app = saveAttendance(mode: "attendance-readonly")
        let discard = app.buttons["Bỏ điểm danh này"]
        XCTAssertTrue(discard.waitForExistence(timeout: 10))

        discard.tap()
        let alert = app.alerts["Bỏ điểm danh chưa gửi?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5), "Bỏ lô phải hỏi lại")
        alert.buttons["Ở lại"].tap()
        XCTAssertTrue(waitUntilGone(alert))
        XCTAssertTrue(discard.exists, "Ở lại thì lô vẫn còn")
        XCTAssertTrue(app.buttons["Gửi lại"].exists)

        discard.tap()
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["Bỏ điểm danh này"].tap()
        XCTAssertTrue(waitUntilGone(app.buttons["Gửi lại"]), "Bỏ lô xong màn tải lại, không còn lô để gửi")
        let locked = app.descendants(matching: .any).matching(Self.labelContains("Nâng cấp Pro để điểm danh buổi này.")).firstMatch
        XCTAssertTrue(locked.waitForExistence(timeout: 10), "Tải lại từ máy chủ: lớp vẫn chỉ đọc")
        XCTAssertFalse(discard.exists)

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.buttons["Điểm danh"].waitForExistence(timeout: 10), "Buổi về lại trạng thái chưa điểm danh")
        XCTAssertFalse(app.staticTexts["Chờ nâng cấp"].exists, "Hết lô thì hết chip")
    }

    /// Tab Lịch: thẻ buổi cũng hiện "Chờ nâng cấp".
    func testScheduleShowsAwaitingUpgrade() {
        let app = saveAttendance(mode: "attendance-readonly")
        let banner = app.descendants(matching: .any).matching(Self.labelContains(Self.kept)).firstMatch
        XCTAssertTrue(banner.waitForExistence(timeout: 10))
        app.buttons["Quay lại"].tap()

        app.buttons["nav.1"].tap()
        XCTAssertTrue(app.staticTexts["Chờ nâng cấp"].waitForExistence(timeout: 10), "Thẻ buổi ở tab Lịch phải hiện Chờ nâng cấp")
        XCTAssertFalse(app.staticTexts["Đồng bộ lỗi"].exists)
    }

    // MARK: - Tiện ích

    /// Mở app ở `mode`, bấm "Điểm danh" trên thẻ buổi Hôm nay rồi "Lưu điểm danh" (mặc định cả lớp có mặt).
    private func saveAttendance(mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode]
        app.launch()
        let attend = app.buttons["Điểm danh"]
        XCTAssertTrue(attend.waitForExistence(timeout: 20), "Không thấy buổi đang dạy trên Hôm nay")
        attend.tap()
        let save = app.buttons["Lưu điểm danh"]
        XCTAssertTrue(save.waitForExistence(timeout: 10), "Không mở được màn điểm danh")
        save.tap()
        return app
    }

    /// Phần tử bất kỳ có nhãn chứa `text` (banner có thể gộp tiêu đề và mô tả thành một nhãn).
    private static func labelContains(_ text: String) -> NSPredicate { NSPredicate(format: "label CONTAINS %@", text) }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }
}
