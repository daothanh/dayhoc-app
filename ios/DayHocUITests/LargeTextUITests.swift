import XCTest

/// Chữ cỡ trợ năng lớn nhất (AX5): app bar, thanh tab, thẻ buổi, chip không cắt chữ, không tràn ngang; cỡ thường giữ
/// bố cục cũ. Cùng ca với `LargeTextTest` bên Android. Chữ trong thẻ gộp vào một nút nên kiểm bằng ảnh đính kèm.
@MainActor
final class LargeTextUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testLargestTextPutsTitleBelowRoleChipAndKeepsEverythingOnScreen() {
        let app = launch("attendance-note", large: true)
        let title = app.staticTexts["Hôm nay"].firstMatch, sync = app.images["Đã đồng bộ"]
        XCTAssertTrue(sync.waitForExistence(timeout: 30))
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        let role = roleChip(app)
        // Chip cao 32 nhưng vùng chạm (khung trợ năng) nới thêm 6 mỗi phía.
        XCTAssertGreaterThanOrEqual(title.frame.minY, role.frame.maxY - 6, "Tiêu đề xuống hàng dưới chip vai trò")
        XCTAssertFalse(app.staticTexts["Đã đồng bộ"].exists, "Chip đồng bộ chỉ còn biểu tượng")
        for tab in 0..<5 { inside(app, app.buttons["nav.\(tab)"]) }
        for e in [title, role, sync, app.buttons["Thông báo"], app.buttons["Điểm danh"].firstMatch] { inside(app, e) }
        shot(app, "ax5-hom-nay")
    }

    func testNormalTextKeepsOldLayout() {
        let app = launch("attendance-note", large: false)
        let title = app.staticTexts["Hôm nay"].firstMatch
        XCTAssertTrue(app.staticTexts["Đã đồng bộ"].waitForExistence(timeout: 30))
        XCTAssertLessThan(title.frame.minY, roleChip(app).frame.maxY - 6, "Tiêu đề cùng hàng chip vai trò")
        shot(app, "co-thuong-hom-nay")
    }

    func testPendingChipAndCountAtLargestText() {
        saveOffline()
        let app = launch("attendance-offline", large: true, keepData: true)
        let count = app.images["Chờ đồng bộ (1)"]
        XCTAssertTrue(count.waitForExistence(timeout: 30), "VoiceOver đọc đủ câu dù chỉ hiện biểu tượng và số")
        inside(app, count)
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS 'phụ huynh chưa được báo'")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        app.reveal(card)
        XCTAssertLessThanOrEqual(card.frame.maxX, app.windows.firstMatch.frame.maxX)
        shot(app, "ax5-cho-dong-bo")
    }

    func testScheduleDropsTimeColumnAtLargestText() {
        for large in [false, true] {
            let app = launch("attendance-note", large: large)
            XCTAssertTrue(app.buttons["nav.1"].waitForExistence(timeout: 30))
            app.buttons["nav.1"].tap()
            let card = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Hóa 10'")).firstMatch
            XCTAssertTrue(card.waitForExistence(timeout: 15))
            // Cột giờ là chữ "HH:mm" đứng riêng ngoài thẻ.
            let column = app.staticTexts.matching(NSPredicate(format: "label MATCHES '[0-9]{2}:[0-9]{2}'")).firstMatch
            XCTAssertEqual(column.exists, !large, "Cột giờ chỉ có ở cỡ thường")
            inside(app, card)
            shot(app, large ? "ax5-lich" : "co-thuong-lich")
            app.terminate()
        }
    }

    func testInvoiceTitleAndSubtitleWrapAtLargestText() {
        var heights: [CGFloat] = []
        for large in [false, true] {
            let app = XCUIApplication()
            app.launchArguments += ["-uiTestMode", "fees-issue", "-uiTestScenario", "offline"] + size(large)
            app.launch()
            XCTAssertTrue(app.buttons["nav.3"].waitForExistence(timeout: 30))
            app.buttons["nav.3"].tap()
            let row = app.staticTexts["Học viên 00"].firstMatch
            // Chữ lớn: phần đầu danh sách chiếm hết màn, dòng đầu chưa được dựng.
            for _ in 0..<5 where !row.waitForExistence(timeout: 3) { app.swipeUp() }
            app.press(row)
            let subtitle = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'T12/2026'")).firstMatch
            XCTAssertTrue(subtitle.waitForExistence(timeout: 15))
            heights.append(subtitle.frame.height)
            inside(app, subtitle)
            if large {
                // Câu giải thích nằm trong phần cuộn, thanh đáy chỉ còn nút.
                let note = app.staticTexts["Cần có mạng để gửi hóa đơn."].firstMatch
                XCTAssertTrue(note.waitForExistence(timeout: 10))
                app.reveal(note)
                XCTAssertLessThan(note.frame.minY, app.buttons["invoice.issue"].frame.minY)
                XCTAssertLessThan(app.buttons["invoice.issue"].frame.height, app.windows.firstMatch.frame.height / 3)
            }
            shot(app, large ? "ax5-hoa-don" : "co-thuong-hoa-don")
            app.terminate()
        }
        XCTAssertGreaterThan(heights[1], heights[0] * 2, "Phụ đề to theo chữ và xuống dòng được")
    }

    private func size(_ large: Bool) -> [String] {
        large ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] : []
    }

    private func launch(_ mode: String, large: Bool, keepData: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode] + (keepData ? ["-uiTestKeepData", "1"] : []) + size(large)
        app.launch()
        return app
    }

    /// Điểm danh khi mất mạng để lại một lô chờ đồng bộ trong CSDL.
    private func saveOffline() {
        let app = launch("attendance-offline", large: false)
        let attend = app.buttons["Điểm danh"]
        XCTAssertTrue(attend.waitForExistence(timeout: 30))
        attend.tap()
        app.press(app.buttons["Lưu điểm danh"])
        XCTAssertTrue(app.staticTexts["Đã lưu trên máy · sẽ đồng bộ khi có mạng"].waitForExistence(timeout: 10))
        app.terminate()
    }

    private func roleChip(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS 'Giáo viên'")).firstMatch
    }

    private func inside(_ app: XCUIApplication, _ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 10), "\(element)")
        let window = app.windows.firstMatch.frame
        XCTAssertTrue(element.frame.minX >= 0 && element.frame.maxX <= window.maxX, "Tràn ngang: \(element) \(element.frame)")
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
