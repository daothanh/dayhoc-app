import XCTest

/// Sổ điểm và form đầu điểm ở chữ lớn (XXXL khoảng 130%, AX5 trên 300%): không tràn ngang, gạch chân các tab thẳng hàng, nút vẫn chạm được.
/// Cùng ca với `GradesLargeTextTest` bên Android; chữ có bị cắt không thì xem ảnh đính kèm.
@MainActor
final class GradesLargeTextUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    private static let sizes = ["XXXL": "UICTContentSizeCategoryXXXL", "AX5": "UICTContentSizeCategoryAccessibilityXXXL"]

    private func openGrades(_ variants: String, _ size: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "classes", "-uiTestScenario", "grades" + variants, "-UIPreferredContentSizeCategoryName", Self.sizes[size]!]
        app.launch()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts["Toán 9A"])
        app.press(app.buttons["Điểm"])
        return app
    }

    private func inside(_ app: XCUIApplication, _ e: XCUIElement) {
        XCTAssertTrue(e.waitForExistence(timeout: 15), "\(e)")
        let screen = app.windows.firstMatch.frame
        XCTAssertTrue(e.frame.minX >= 0 && e.frame.maxX <= screen.maxX, "\(e) tràn ngang: \(e.frame)")
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func book(_ size: String) {
        let app = openGrades("+many", size)
        let long = app.buttons["grades.item.g3"]
        XCTAssertTrue(long.waitForExistence(timeout: 15))
        let tabs = ["Học sinh", "Điểm", "Cài đặt"].map { app.buttons[$0].firstMatch }
        tabs.forEach { inside(app, $0) }
        XCTAssertEqual(Set(tabs.map { $0.frame.maxY.rounded() }).count, 1, "Gạch chân các tab phải thẳng hàng")
        shot(app, "\(size)-so-diem")
        app.reveal(long)
        inside(app, long)
        inside(app, app.buttons["grades.add"])
        XCTAssertTrue(app.buttons["grades.add"].isHittable)
        shot(app, "\(size)-so-diem-cuon")
    }

    private func form(_ size: String) {
        let app = openGrades("+graded", size)
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        app.press(app.buttons["gradeEntry.edit"])
        let (scale, weight) = (app.textFields["gradeForm.scale"], app.textFields["gradeForm.weight"])
        XCTAssertTrue(scale.waitForExistence(timeout: 15))
        postSignal("offline")
        app.see("Cần có mạng để lưu.")
        inside(app, app.buttons["gradeForm.save"])
        XCTAssertGreaterThanOrEqual(weight.frame.minY, scale.frame.maxY, "Chữ lớn thì hai ô số xếp dọc")
        for e in [app.textFields["gradeForm.name"], app.buttons["Thi thử"], app.buttons["gradeForm.date"], scale, weight] {
            app.reveal(e, above: app.buttons["gradeForm.save"])
            inside(app, e)
        }
        shot(app, "\(size)-form")
        XCTAssertFalse(app.buttons["gradeForm.delete"].isEnabled)
        postSignal("online")
        app.pressAboveBar(app.buttons["gradeForm.delete"], bar: app.buttons["gradeForm.save"])
        for id in ["dialog.stay", "dialog.confirm"] {
            inside(app, app.buttons[id])
            XCTAssertTrue(app.buttons[id].isHittable)
        }
        shot(app, "\(size)-hop-xoa")
    }

    private func entry(_ size: String) {
        let app = openGrades("+entry+left+staleboth", size)
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        let (first, second, save) = (app.textFields["gradeEntry.score.s1"], app.textFields["gradeEntry.score.s2"], app.buttons["gradeEntry.save"])
        inside(app, first)
        inside(app, app.buttons["gradeEntry.edit"])
        inside(app, app.buttons["Quay lại"].firstMatch)
        XCTAssertGreaterThanOrEqual(first.frame.minY, app.buttons["gradeEntry.student.s1"].frame.maxY - 1, "Chữ lớn thì ô điểm xuống dưới tên")
        shot(app, "\(size)-nhap-diem")
        app.reveal(first)
        first.tap()
        first.enter("12")
        app.press(app.buttons["gradeEntry.next"])
        XCTAssertTrue(second.waitUntil("hasKeyboardFocus == true"))
        XCTAssertTrue(second.isHittable)
        shot(app, "\(size)-nhap-diem-ban-phim")
        app.press(app.buttons["gradeEntry.done"])
        app.press(save)
        XCTAssertTrue(first.waitUntil("hasKeyboardFocus == true"), "Bấm Lưu thì về ô sai")
        shot(app, "\(size)-nhap-diem-o-sai")
        first.typeText(XCUIKeyboardKey.delete.rawValue + XCUIKeyboardKey.delete.rawValue + "8")
        app.press(app.buttons["gradeEntry.done"])
        app.reveal(second, above: save)
        app.replaceText(second, "8")
        app.press(app.buttons["gradeEntry.done"])
        app.reveal(app.buttons["gradeEntry.student.s2"], above: save)
        app.buttons["gradeEntry.student.s2"].tap()
        let comment = app.descendants(matching: .any)["gradeEntry.comment.s2"]
        app.reveal(comment, above: save)
        app.replaceText(comment, "Trình bày sạch, cần xem lại hằng đẳng thức")
        app.press(app.buttons["gradeEntry.done"])
        app.press(save)
        app.see("Vừa được sửa ở máy khác")
        shot(app, "\(size)-man-chon")
        inside(app, save)
        for id in ["score.theirs", "score.mine", "comment.theirs", "comment.mine"] {
            let choice = app.buttons["gradeConflict.s2.\(id)"]
            app.reveal(choice, above: save)
            inside(app, choice)
        }
        shot(app, "\(size)-man-chon-cuon")
    }

    private func seesNameAndCell(_ app: XCUIApplication, _ n: Int, _ name: String, slack: CGFloat = 0) {
        let (student, cell) = (app.buttons["gradeEntry.student.s\(n)"], app.textFields["gradeEntry.score.s\(n)"])
        XCTAssertTrue(cell.waitUntil("hasKeyboardFocus == true"))
        Thread.sleep(forTimeInterval: 1.5)
        shot(app, name)
        let (top, bottom) = (app.staticTexts["gradeEntry.scale"].frame.maxY, app.buttons["gradeEntry.done"].frame.minY)
        XCTAssertGreaterThanOrEqual(student.frame.minY, top - slack, "Tên em \(n) bị đầu cột che")
        XCTAssertLessThanOrEqual(cell.frame.maxY, bottom, "Ô của em \(n) bị bàn phím che")
    }

    /// Ghi nhầm em là lỗi nặng: mỗi lần chuyển ô phải thấy cả tên em lẫn ô điểm.
    func testNameAndCellStayVisibleTogetherAtLargestText() {
        let app = openGrades("+entry+longname", "AX5")
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        app.press(app.textFields["gradeEntry.score.s1"])
        for n in 1...3 {
            if n > 1 { app.buttons["gradeEntry.next"].tap() }
            seesNameAndCell(app, n, "AX5-go-diem-\(n)")
        }
        app.press(app.buttons["gradeEntry.done"])
        XCTAssertTrue(app.buttons["Quay lại"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["gradeEntry.save"].exists)
    }

    /// Đang mở nhận xét của chính em đó: chạm ô điểm, hoặc bấm Lưu mà ô sai, vẫn thấy cả tên lẫn ô; chữ nhận xét còn nguyên.
    func testNameAndCellStayVisibleWithOwnCommentOpenAtLargestText() {
        let app = openGrades("+entry+longname", "AX5")
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        let (student, cell, save) = (app.buttons["gradeEntry.student.s2"], app.textFields["gradeEntry.score.s2"], app.buttons["gradeEntry.save"])
        let comment = app.descendants(matching: .any)["gradeEntry.comment.s2"]
        let typed = "Trình bày sạch, cần xem lại hằng đẳng thức"
        app.pressAboveBar(student, bar: save)
        app.reveal(comment, above: save)
        app.replaceText(comment, typed)
        app.press(app.buttons["gradeEntry.done"])
        app.press(cell)
        seesNameAndCell(app, 2, "AX5-nhan-xet-roi-o-diem")
        XCTAssertTrue(student.label.contains("nhận xét: \(typed)"), student.label)
        cell.typeText("12")
        app.press(app.buttons["gradeEntry.done"])
        app.pressAboveBar(student, bar: save)
        app.hasValue(comment, typed)
        app.press(save)
        seesNameAndCell(app, 2, "AX5-nhan-xet-roi-luu-o-sai")
        XCTAssertTrue(student.label.contains("nhận xét: \(typed)"), student.label)
    }

    /// Dòng lỗi hiện ra trong lúc gõ đẩy ô xuống. Chỉ màn thấp (iPhone SE 3) mới bắt được lỗi này; ở đó tên ba dòng cộng lỗi hai dòng
    /// cao hơn chỗ trống, nên cho khuất tới nửa dòng tên đầu.
    func testCellStaysVisibleWhenErrorAppearsWhileTypingAtLargestText() {
        let app = openGrades("+entry+longname", "AX5")
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        app.press(app.textFields["gradeEntry.score.s2"])
        seesNameAndCell(app, 2, "AX5-truoc-loi")
        app.textFields["gradeEntry.score.s2"].typeText("12")
        app.seePart("Nhập điểm từ 0 đến 10")
        seesNameAndCell(app, 2, "AX5-co-loi", slack: 24)
    }

    func testEntryAtXXXL() { entry("XXXL") }
    func testEntryAtLargestText() { entry("AX5") }
    func testBookAtXXXL() { book("XXXL") }
    func testBookAtLargestText() { book("AX5") }
    func testFormAtXXXL() { form("XXXL") }
    func testFormAtLargestText() { form("AX5") }

    /// Dòng báo nằm trong phần cuộn và tự cuộn tới, không che hết form.
    func testProblemIsReachableAtLargestText() {
        let app = openGrades("+one+lost", "AX5")
        app.pressAboveBar(app.buttons["grades.item.g1"], bar: app.buttons["grades.add"])
        app.press(app.buttons["gradeEntry.edit"])
        app.replaceText(app.textFields["gradeForm.name"], "Tên mới")
        app.press(app.buttons["gradeForm.save"])
        let banner = app.staticTexts["Chưa rõ đã lưu chưa"]
        inside(app, banner)
        XCTAssertTrue(banner.isHittable)
        shot(app, "AX5-chua-ro")
        app.press(app.buttons["gradeForm.save"])
        app.see("Đã lưu đầu điểm")
    }
}
