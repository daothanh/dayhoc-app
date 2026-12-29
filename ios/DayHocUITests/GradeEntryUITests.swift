import XCTest

/// [T20b], [T20c] qua điều hướng thật và kho mã hóa thật của app; chỉ máy chủ là giả (`UITestGrades.swift`).
/// Cùng ca với `GradeEntryFlowTest` bên Android. Nội dung từng lệnh gửi đi đã kiểm ở `GradeEntryTests`; ở đây máy chủ giả so giá trị gốc như thật.
@MainActor
final class GradeEntryUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    // MARK: - Tiện ích

    private func launch(_ variants: String, kept: Bool = false, offline: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "classes", "-uiTestScenario", "grades+entry" + variants, "-attendance.userId", "u1"]
        if kept { app.launchArguments += ["-uiTestKeepData", "1"] }
        if offline { app.launchArguments += ["-uiTestOffline", "1"] }
        app.launch()
        return app
    }

    private func openEntry(_ variants: String = "", _ progress: String = "Đã nhập 1/3 em") -> XCUIApplication {
        let app = launch(variants)
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts["Toán 9A"])
        app.press(app.buttons["Điểm"])
        app.press(app.buttons["grades.item.g1"])
        app.see(progress)
        return app
    }

    private func score(_ app: XCUIApplication, _ n: Int) -> XCUIElement { app.textFields["gradeEntry.score.s\(n)"] }
    private func comment(_ app: XCUIApplication, _ n: Int) -> XCUIElement { app.descendants(matching: .any)["gradeEntry.comment.s\(n)"] }
    private func student(_ app: XCUIApplication, _ n: Int) -> XCUIElement { app.descendants(matching: .any)["gradeEntry.student.s\(n)"] }
    private func done(_ app: XCUIApplication) { if app.buttons["gradeEntry.done"].exists { app.press(app.buttons["gradeEntry.done"]) } }

    private func save(_ app: XCUIApplication, _ title: String = "Lưu và báo phụ huynh") {
        XCTAssertTrue(app.buttons["gradeEntry.save"].waitUntil("label == %@", title), "Nút phải là \(title)")
        app.press(app.buttons["gradeEntry.save"])
    }

    private func focused(_ e: XCUIElement) { XCTAssertTrue(e.waitUntil("hasKeyboardFocus == true"), "Phải có con trỏ: \(e)") }

    private func kill(_ app: XCUIApplication) {
        Thread.sleep(forTimeInterval: 1.5)
        app.terminate()
    }

    // MARK: - Nhập và lưu

    func testA3EnterWholeClassNextGoesDownLastClosesKeyboardThenSave() {
        let app = openEntry()
        XCTAssertFalse(app.buttons["gradeEntry.save"].isEnabled)
        app.replaceText(score(app, 1), "8.5")
        app.hasValue(score(app, 1), "8.5")
        app.press(app.buttons["gradeEntry.next"])
        focused(score(app, 2))
        // Rời ô mới đổi chấm thành phẩy.
        app.hasValue(score(app, 1), "8,5")
        app.press(app.buttons["gradeEntry.next"])
        focused(score(app, 3))
        score(app, 3).typeText("0")
        XCTAssertFalse(app.buttons["gradeEntry.next"].exists, "Em cuối chỉ còn Xong")
        XCTAssertLessThanOrEqual(score(app, 3).frame.maxY, app.buttons["gradeEntry.save"].frame.minY, "Ô đang gõ nằm trên thanh Lưu")
        app.press(app.buttons["gradeEntry.done"])
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 10))
        app.see("Đã nhập 3/3 em")
        save(app)
        app.see("Đã lưu điểm 2 em · sẽ báo 2 phụ huynh")
        // Chưa đổi gì nữa: Quay lại không hỏi.
        app.press(app.buttons["Quay lại"].firstMatch)
        app.seePart("3 em có điểm")
        XCTAssertTrue(app.buttons["grades.add"].exists)
    }

    func testDotTypedThenSavedStraightAwayReachesServerWhole() {
        let app = openEntry()
        app.replaceText(score(app, 1), "8.5")
        app.hasValue(score(app, 1), "8.5")
        save(app)
        app.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
        // Mở lại bảng: số đang hiện là của máy chủ.
        app.press(app.buttons["Quay lại"].firstMatch)
        app.press(app.buttons["grades.item.g1"])
        app.see("Đã nhập 2/3 em")
        app.hasValue(score(app, 1), "8,5")
    }

    func testA3NextScrollsToHiddenStudentsAndSaveScrollsBackToBadCell() {
        let app = openEntry("+big", "Đã nhập 1/25 em")
        app.replaceText(score(app, 1), "12")
        for n in 2...25 {
            app.buttons["gradeEntry.next"].tap()
            focused(score(app, n))
            XCTAssertLessThanOrEqual(score(app, n).frame.maxY, app.buttons["gradeEntry.save"].frame.minY, "Em \(n) nằm sau thanh Lưu")
        }
        XCTAssertFalse(score(app, 1).exists && score(app, 1).isHittable)
        save(app)
        focused(score(app, 1))
        app.hasValue(score(app, 1), "12")
    }

    func testA3BadCellTurnsRedAndIsNotSent() {
        let app = openEntry()
        app.replaceText(score(app, 2), "12")
        app.seePart("Nhập điểm từ 0 đến 10")
        done(app)
        save(app, "Lưu")
        focused(score(app, 2))
        app.replaceText(score(app, 2), "8,255")
        app.seePart("Tối đa 2 số sau dấu phẩy")
    }

    func testA3BadCellUnderStickyHeaderIsScrolledTo() {
        let app = openEntry("+big", "Đã nhập 1/25 em")
        app.replaceText(score(app, 1), "12")
        done(app)
        // Kéo vừa đủ để em đầu nằm dưới đầu cột dính.
        let from = score(app, 3).coordinate(withNormalizedOffset: CGVector(dx: -1.5, dy: 0.5))
        from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -70)), withVelocity: .slow, thenHoldForDuration: 0.3)
        save(app)
        focused(score(app, 1))
        Thread.sleep(forTimeInterval: 1)
        XCTAssertGreaterThanOrEqual(score(app, 1).frame.minY, app.staticTexts["gradeEntry.scale"].frame.maxY)
    }

    func testCommentOpensOneAtATimeAndSavesQuietly() {
        let app = openEntry()
        app.press(student(app, 2))
        app.see("Phụ huynh của em đọc được nhận xét này.")
        app.replaceText(comment(app, 2), "Tiến bộ")
        app.see("7/500")
        app.press(student(app, 1))
        XCTAssertTrue(comment(app, 2).waitForNonExistence(timeout: 10))
        XCTAssertTrue(comment(app, 1).exists)
        app.press(score(app, 3))
        XCTAssertTrue(comment(app, 1).waitForNonExistence(timeout: 10))
        done(app)
        save(app, "Lưu")
        app.see("Đã lưu điểm 1 em")
        XCTAssertTrue(student(app, 2).label.contains("nhận xét: Tiến bộ"))
    }

    func testPastedCommentOverLimitIsCutInPlace() {
        let app = openEntry()
        app.press(student(app, 1))
        let field = comment(app, 1)
        app.press(field)
        focused(field)
        UIPasteboard.general.string = String(repeating: "Tiến bộ ", count: 70)
        field.typeKey("v", modifierFlags: .command)
        let kept = String(String(repeating: "Tiến bộ ", count: 70).prefix(500))
        app.hasValue(field, kept)
        app.see("500/500")
        done(app)
        save(app, "Lưu")
        app.see("Đã lưu điểm 1 em")
        // Máy chủ bỏ khoảng trắng thừa ở cuối.
        XCTAssertTrue(field.waitUntil("value == %@ OR value == %@", kept, kept.trimmingCharacters(in: .whitespaces)))
    }

    /// Không chứng minh được lỗi tự sửa chính tả đến muộn: bỏ phần chặn trong `CleanedInput` thì ca này vẫn xanh (6/6 lần).
    func testFailedSaveKeepsTypedCommentWhenFieldReopens() {
        let app = openEntry("+lost")
        app.press(student(app, 1))
        app.replaceText(comment(app, 1), "Cần đọc kĩ đề")
        // Bấm Lưu ngay khi con trỏ còn ở cuối từ đang gõ.
        save(app, "Lưu")
        app.see("Chưa rõ đã lưu chưa")
        XCTAssertTrue(comment(app, 1).waitUntil("enabled == true"))
        let shown = comment(app, 1).value as? String ?? ""
        XCTAssertTrue(shown.hasPrefix("Cần đọc"), shown)
        save(app, "Thử lại")
        app.see("Đã lưu điểm 1 em")
        app.hasValue(comment(app, 1), shown)
        XCTAssertTrue(student(app, 1).label.contains("nhận xét: \(shown)"))
    }

    func testSavedToastDoesNotCoverSaveButton() {
        let app = openEntry()
        app.replaceText(score(app, 1), "8")
        save(app)
        let toast = app.staticTexts["Đã lưu điểm 1 em · sẽ báo 2 phụ huynh"]
        XCTAssertTrue(toast.waitForExistence(timeout: 15))
        XCTAssertLessThanOrEqual(toast.frame.maxY, app.buttons["gradeEntry.save"].frame.minY)
    }

    // MARK: - Lệch

    func testA6A17ConflictAndLeaverChooseThenResend() {
        let app = openEntry("+stale")
        app.replaceText(score(app, 1), "8")
        app.replaceText(score(app, 2), "9,25")
        app.replaceText(score(app, 3), "5")
        save(app)
        app.see("Vừa được sửa ở máy khác")
        app.see("Phạm Dũng vừa rời lớp")
        app.see("Còn 1 chỗ chưa chọn")
        XCTAssertFalse(app.buttons["gradeEntry.save"].isEnabled)
        app.press(app.buttons["gradeConflict.s2.score.mine"])
        app.seePart("2 em chưa lưu")
        app.press(app.buttons["Quay lại"].firstMatch)
        app.hasValue(score(app, 2), "9,25")
        save(app)
        app.see("Vừa được sửa ở máy khác")
        XCTAssertTrue(app.buttons["gradeConflict.s2.score.mine"].isSelected)
        save(app)
        app.see("Đã lưu điểm 2 em · sẽ báo 2 phụ huynh")
        app.hasValue(score(app, 2), "9,25")
    }

    // MARK: - Chưa rõ kết quả

    func testA7A21LostReplyThenEditThenRetry() {
        let app = openEntry("+lost")
        app.replaceText(score(app, 1), "8")
        save(app)
        app.see("Chưa rõ đã lưu chưa")
        app.replaceText(score(app, 1), "9")
        save(app, "Thử lại")
        // Lần đầu 2 phụ huynh; phần sửa thêm không báo nữa. Không lệch với chính mình.
        app.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
        app.hasValue(score(app, 1), "9")
        app.gone("Chưa rõ đã lưu chưa")
    }

    func testA10LeavingWithUnsavedCellsAsks() {
        let app = openEntry()
        app.replaceText(score(app, 1), "8")
        done(app)
        app.seePart("1 em chưa lưu")
        app.press(app.buttons["Quay lại"].firstMatch)
        app.press(app.alerts["Bỏ thay đổi?"].buttons["Tiếp tục sửa"])
        app.hasValue(score(app, 1), "8")
        app.press(app.buttons["gradeEntry.edit"])
        app.press(app.alerts["Bỏ thay đổi?"].buttons["Bỏ thay đổi"])
        app.see("Lưu thay đổi")
        app.press(app.buttons["Đóng"])
        app.see("Đã nhập 1/3 em")
        XCTAssertTrue(score(app, 1).waitUntil("value != %@", "8"))
    }

    // MARK: - Chỉ xem

    func testA13LeaverIsViewOnlyTapReadsComment() {
        let app = openEntry("+left")
        app.see("Chỉ xem, không sửa được.")
        XCTAssertEqual(app.textFields.count, 3)
        app.press(student(app, 99))
        app.see("Vắng buổi thi, có báo trước")
        XCTAssertEqual(app.textFields.count, 3)
    }

    func testA14ClassTurnsReadOnlyWhileEntering() {
        let app = openEntry("+lock")
        app.replaceText(score(app, 1), "8")
        save(app)
        app.see("Chưa lưu được")
        app.seePart("Lớp vừa chuyển sang chỉ xem.")
        XCTAssertFalse(app.buttons["gradeEntry.save"].isEnabled)
        app.hasValue(score(app, 1), "8")
        XCTAssertFalse(score(app, 1).isEnabled)
    }

    // MARK: - Đổi thang

    func testA20ScaleChangedToFive() {
        let app = openEntry("+scale5")
        app.replaceText(score(app, 1), "8")
        save(app)
        app.see("Thang điểm vừa đổi từ 10 thành 5")
        app.see("Chưa lưu em nào. Xem lại điểm bạn nhập, sửa ô báo đỏ rồi lưu lại.")
        app.see("Điểm, thang 5")
        app.replaceText(score(app, 1), "4")
        save(app)
        app.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
        app.gone("Thang điểm vừa đổi từ 10 thành 5")
    }

    func testA20ScaleChangedToHundredKeepsCells() {
        let app = openEntry("+scale100")
        app.replaceText(score(app, 1), "8,5")
        save(app)
        app.see("Thang điểm vừa đổi từ 10 thành 100")
        app.hasValue(score(app, 1), "8,5")
        app.see("Chưa lưu em nào. Xem lại điểm bạn nhập rồi lưu lại.")
        app.replaceText(score(app, 1), "85")
        save(app)
        app.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
        app.hasValue(score(app, 1), "85")
    }

    // MARK: - App bị dừng, mất mạng, đầu điểm bị xóa

    func testA22KilledThenReopenedOfflineKeepsCellsAndEditing() {
        let app = openEntry()
        app.replaceText(score(app, 1), "8")
        kill(app)
        let again = launch("", kept: true, offline: true)
        XCTAssertTrue(score(again, 1).waitForExistence(timeout: 30))
        again.hasValue(score(again, 1), "8")
        again.replaceText(score(again, 1), "9")
        again.hasValue(score(again, 1), "9")
        done(again)
        again.see("Cần có mạng để lưu. Điểm bạn nhập vẫn còn.")
        postSignal("online")
        XCTAssertTrue(again.buttons["gradeEntry.save"].waitUntil("enabled == true"))
        save(again)
        again.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
        again.press(again.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(again.buttons["grades.add"].waitForExistence(timeout: 15), "Về đúng tab Điểm của lớp")
    }

    func testA22KilledWhileUnsureReopensUnsureAndResends() {
        let app = openEntry("+lost")
        app.replaceText(score(app, 1), "8")
        save(app)
        app.see("Chưa rõ đã lưu chưa")
        kill(app)
        let again = launch("+lost", kept: true)
        again.see("Chưa rõ đã lưu chưa")
        save(again, "Thử lại")
        // Khác khóa thì máy chủ giả đã ghi rồi, không còn phụ huynh nào để báo.
        again.see("Đã lưu điểm 1 em · sẽ báo 2 phụ huynh")
    }

    func testL11KilledInEditFormReturnsToEntryBelow() {
        let app = openEntry()
        app.press(app.buttons["gradeEntry.edit"])
        app.replaceText(app.textFields["gradeForm.name"], "Tên mới")
        kill(app)
        let again = launch("", kept: true)
        XCTAssertTrue(again.textFields["gradeForm.name"].waitForExistence(timeout: 30))
        again.hasValue(again.textFields["gradeForm.name"], "Tên mới")
        again.press(again.buttons["gradeForm.save"])
        again.see("Đã lưu đầu điểm")
        again.see("Đã nhập 1/3 em")
        again.see("Tên mới")
        again.seePart("Toán 9A · 12/11/2026")
    }

    func testL11OfflineShowsSavedCopyWithoutInputs() {
        let app = openEntry()
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["grades.add"].waitForExistence(timeout: 15))
        postSignal("offline")
        app.press(app.buttons["grades.item.g1"])
        app.seePart("Đang xem bản tải lúc")
        app.see("Cần có mạng để nhập và lưu điểm.")
        XCTAssertEqual(app.textFields.count, 0)
        XCTAssertFalse(app.buttons["gradeEntry.edit"].isEnabled)
        app.seePart("Trần Bình")
    }

    func testItemDeletedElsewhereSaysSoThenBackToBook() {
        let app = openEntry("+gone")
        app.replaceText(score(app, 1), "8")
        save(app)
        app.see("Đầu điểm này đã bị xóa")
        app.see("Điểm bạn vừa nhập chưa được lưu.")
        app.press(app.buttons["gradeForm.gone.back"])
        app.see("Chưa có điểm nào")
        XCTAssertFalse(app.staticTexts["Đầu điểm này đã bị xóa"].exists)
    }
}
