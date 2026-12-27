import XCTest

/// [T06a] Thêm học sinh từ danh bạ. Bộ chọn của máy được thay bằng danh sách giả (`UITestLaunch.contacts`).
@MainActor
final class AddStudentContactsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Android: `luu dung o em sai so nut van la luu va nhom danh ba tren da them`.
    func testSaveStopsAtBadNumberAndKeepsSaveButton() {
        let app = openFromContacts()
        app.see("TỪ DANH BẠ (3)")
        app.see("Liên hệ có 2 số, đang dùng 0912345678")
        app.see("Chưa có số điện thoại")
        XCTAssertFalse(app.buttons["addStudent.contacts"].exists, "Có nháp thì chỉ còn nút ở thanh đáy")

        app.press(app.buttons["addStudent.saveAll"])
        XCTAssertTrue(app.buttons["Lưu 2 học sinh"].waitForExistence(timeout: 15))
        app.see("Số điện thoại chưa đúng.")
        let drafts = app.staticTexts["TỪ DANH BẠ (1)"].firstMatch, added = app.staticTexts["ĐÃ THÊM (1)"].firstMatch
        XCTAssertTrue(drafts.waitForExistence(timeout: 10))
        XCTAssertTrue(added.waitForExistence(timeout: 10))
        attach(app, "danh-ba-dung-o-em-sai-so")
        XCTAssertLessThan(drafts.frame.minY, added.frame.minY)

        // Chọn lại đúng những người đó: chỉ báo, không thêm bản thứ hai.
        app.press(app.buttons["addStudent.contactsMore"])
        app.see("3 em đã có trong danh sách.")
        XCTAssertTrue(drafts.exists)

        app.buttons["Quay lại"].tap()
        XCTAssertTrue(app.alerts["Bỏ thay đổi?"].waitForExistence(timeout: 5))
    }

    /// Android: `bam luu tu cuoi danh sach thi cuon len loi kiem tra tuc thi`, ở cỡ chữ lớn nhất.
    func testSaveFromBottomScrollsUpToTheErrorAtLargestText() {
        let app = openFromContacts("-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL")
        // Bỏ hai em đúng số, chỉ còn em sai số ở cuối.
        for name in ["Lê Chi", "Phạm Dũng"] { app.press(app.buttons["Bỏ \(name)"]) }
        let name = app.textFields["onboarding.studentName"]
        for _ in 0..<2 {
            app.swipeUp()
            app.swipeUp()
            XCTAssertFalse(name.isHittable, "Đang ở cuối màn")
            app.buttons["addStudent.saveAll"].tap()
            app.see("Số điện thoại chưa đúng.")
            XCTAssertTrue(name.waitUntil("isHittable == true"), "Màn cuộn lên ô của em bị dừng")
        }
        attach(app, "ax5-danh-ba")
    }

    private func attach(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func openFromContacts(_ extra: String...) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "classes", "-uiTestScenario", "contacts"] + extra
        app.launch()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts["Toán 9A"].firstMatch)
        app.press(app.buttons["classDetail.addStudent"])
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Chọn từ danh bạ'")).firstMatch)
        XCTAssertTrue(app.buttons["addStudent.saveAll"].waitForExistence(timeout: 15), "Vào màn là mở bộ chọn ngay")
        return app
    }
}
