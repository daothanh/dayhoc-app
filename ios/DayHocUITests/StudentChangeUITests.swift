import XCTest

/// UI test [T07] → [T07a]/[T07g] → [T07h]/[T07i] → [T07] (Đợt 2 phần C), cùng ca với `StudentChangeFlowTest` bên Android.
/// `-uiTestMode students`, scenario `change…` (xem `UITestStudents.swift`): hôm nay là 27/12/2026 theo máy chủ giả.
final class StudentChangeUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// D2-46.
    func testLeaveShowsNumbersAsksThenProfileIsLeft() {
        let app = openLeave("change")
        app.seePart("Tháng 12, dự kiến")
        app.seePart("1.800.000")
        // Thiếu lý do: nói rõ, chưa gửi.
        app.press(submit(app))
        XCTAssertTrue(app.buttons["change.reason"].waitUntil("value CONTAINS %@", "Chọn lý do"))
        XCTAssertFalse(app.buttons["dialog.confirm"].exists)
        pickReason(app)
        XCTAssertEqual(submit(app).label, "Nghỉ hẳn từ 27/12")
        app.press(submit(app))
        app.see("Cho Trần Bình nghỉ hẳn?")
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã cho Trần Bình nghỉ hẳn từ 27/12")
        app.see("Đã nghỉ")
        app.seePart("Đã nghỉ từ 27/12")
    }

    /// Máy chủ giả chỉ trả lại kết quả khi gửi lại đúng khóa cũ; khóa mới bị 409.
    func testLostReplyResendsWithTheSameKey() {
        let app = openLeave("change-lost")
        pickReason(app)
        app.press(submit(app))
        app.press(app.buttons["dialog.confirm"])
        app.see("Chưa rõ đã lưu chưa do lỗi kết nối. Bấm lại để kiểm tra.")
        app.press(submit(app))
        app.see("Đã cho Trần Bình nghỉ hẳn từ 27/12")
    }

    func testConflictSaysProfileChangedElsewhere() {
        let app = openLeave("change-conflict")
        pickReason(app)
        app.press(submit(app))
        app.press(app.buttons["dialog.confirm"])
        app.seePart("Hồ sơ của Trần Bình vừa thay đổi ở máy khác")
        XCTAssertTrue(submit(app).exists, "Vẫn ở form")
    }

    /// D2-29.
    func testPendingChangeCanBeCancelled() {
        let app = openProfile("change-pending")
        app.seePart("Nghỉ hẳn từ 28/12")
        app.press(app.buttons["Hủy lịch"])
        app.see("Hủy lịch nghỉ của Trần Bình?")
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã hủy lịch")
        app.gone("Hủy lịch")
    }

    /// D2-43. Máy chủ giả bỏ đúng ghi danh nhận được khỏi hồ sơ.
    func testLeavingOneClassSendsThatEnrollment() {
        let app = openProfile("change")
        app.press(app.buttons["studentProfile.class.e2"])
        app.press(app.buttons["class.leave"])
        app.see("Cho Trần Bình rời Lý 9")
        app.seePart("1.800.000")
        XCTAssertEqual(submit(app).label, "Rời lớp từ 27/12")
        app.press(submit(app))
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã cho Trần Bình rời Lý 9 từ 27/12")
        XCTAssertTrue(app.buttons["studentProfile.class.e2"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(app.buttons["studentProfile.class.e1"].exists)
    }

    func testPauseDoesNotAskThenReturn() {
        let app = openProfile("change")
        app.press(app.buttons["studentProfile.status"])
        app.press(app.buttons["status.pause"])
        app.press(submit(app))
        app.see("Đã cho Trần Bình tạm nghỉ từ 27/12")
        app.press(app.buttons["studentProfile.status"])
        app.seePart("Về lại Toán 9A, Lý 9")
        app.press(app.buttons["status.return"])
        XCTAssertTrue(submit(app).waitUntil("label == %@", "Học lại từ 27/12"))
        app.press(submit(app))
        app.see("Đã cho Trần Bình học lại từ 27/12")
        app.see("Đang học")
    }

    func testLeftStudentPicksClassToReturn() {
        let app = openProfile("change-left")
        app.seePart("Đã nghỉ từ 20/12")
        app.press(app.buttons["Học lại"])
        app.see("Chọn lớp để xem ngày và học phí.")
        let pick = app.buttons["change.class.c1"]
        XCTAssertTrue(pick.waitUntil("label CONTAINS %@", "Đã từng học"))
        app.press(pick)
        app.seePart("200.000")
        app.press(submit(app))
        app.see("Đã cho Trần Bình học lại từ 27/12")
    }

    /// Danh sách 15 lớp đẩy ô ngày xuống dưới màn: bị chặn thì ô và lý do phải vào màn.
    func testBlockedDateScrollsIntoView() {
        let app = openProfile("change-blocked")
        app.press(app.buttons["Học lại"])
        app.press(app.buttons["change.class.c1"])
        let date = app.buttons["change.date"]
        XCTAssertTrue(date.waitUntil("value CONTAINS %@", "Lớp đã dạy ngày này."))
        XCTAssertTrue(date.waitUntil("isHittable == true"), "Ô ngày phải nằm trong màn")
        XCTAssertTrue(submit(app).waitUntil("enabled == false"))
    }

    /// D2-35.
    func testWaitingAttendanceMustBeSentFirst() {
        let app = openLeave("change-waiting")
        app.seePart("Còn điểm danh chưa gửi có Trần Bình")
        XCTAssertTrue(submit(app).waitUntil("enabled == false"))
        app.press(app.buttons["Gửi ngay"])
        app.see("Còn nợ", part: true)
        XCTAssertTrue(submit(app).waitUntil("enabled == true"))
    }

    func testOldServerHasNoStatusActions() {
        let app = openProfile(nil)
        app.seePart("Toán 9A")
        XCTAssertTrue(app.buttons["studentProfile.debt"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["studentProfile.status"].exists)
        XCTAssertFalse(app.buttons["studentProfile.class.e1"].exists)
    }

    // MARK: - Tiện ích

    private func submit(_ app: XCUIApplication) -> XCUIElement { app.buttons["change.submit"] }

    private func openProfile(_ scenario: String?) -> XCUIApplication {
        let app = XCUIApplication.openStudents(scenario)
        app.press(app.staticTexts["Trần Bình"])
        XCTAssertTrue(app.buttons["studentProfile.edit"].waitForExistence(timeout: 15))
        return app
    }

    private func openLeave(_ scenario: String) -> XCUIApplication {
        let app = openProfile(scenario)
        app.press(app.buttons["studentProfile.status"])
        app.press(app.buttons["status.leave"])
        XCTAssertTrue(submit(app).waitForExistence(timeout: 15))
        return app
    }

    private func pickReason(_ app: XCUIApplication) {
        app.press(app.buttons["change.reason"])
        app.press(app.buttons["Bận lịch"])
        XCTAssertTrue(app.buttons["change.reason"].waitUntil("value CONTAINS %@", "Bận lịch"))
    }
}
