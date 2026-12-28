import XCTest

/// [T20], [T20a] qua điều hướng thật của app: tab Điểm, thêm, sửa, xóa đầu điểm; lớp chỉ xem, lớp lưu trữ; app bị dừng giữa form.
/// Cùng ca với `GradeItemsFlowTest` bên Android. Máy chủ giả: `UITestGrades.swift` (khóa lặp lại chỉ được nhận khi đúng nội dung cũ).
@MainActor
final class GradeItemsUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    // MARK: - Tiện ích

    private func open(_ variants: String = "", kept: Bool = false, offline: Bool = false, user: String = "u1") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "classes", "-uiTestScenario", "grades" + variants, "-attendance.userId", user]
        if kept { app.launchArguments += ["-uiTestKeepData", "1"] }
        if offline { app.launchArguments += ["-uiTestOffline", "1"] }
        app.launch()
        return app
    }

    private func openClass(_ variants: String = "", name: String = "Toán 9A") -> XCUIApplication {
        let app = open(variants)
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts[name])
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 15))
        return app
    }

    private func openGrades(_ variants: String = "", name: String = "Toán 9A") -> XCUIApplication {
        let app = openClass(variants, name: name)
        app.press(app.buttons["Điểm"])
        return app
    }

    private func openAdd(_ variants: String = "") -> XCUIApplication {
        let app = openGrades(variants)
        app.see("Chưa có điểm nào")
        app.press(app.buttons["grades.add"])
        app.see("Thêm đầu điểm · Toán 9A")
        return app
    }

    private func openEdit(_ variants: String) -> XCUIApplication {
        let app = openGrades(variants)
        openForm(app)
        return app
    }

    /// Chạm dòng thì vào bảng điểm, từ đó mới sửa đầu điểm.
    private func openForm(_ app: XCUIApplication) {
        app.press(row(app))
        app.press(app.buttons["gradeEntry.edit"])
        XCTAssertTrue(field(app, "name").waitForExistence(timeout: 15))
    }

    /// Đang ở bảng điểm của đầu điểm vừa tạo hoặc vừa sửa; về danh sách.
    private func backToList(_ app: XCUIApplication, _ progress: String = "Đã nhập 0/3 em") {
        app.see(progress)
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["grades.add"].waitForExistence(timeout: 15))
    }

    private func row(_ app: XCUIApplication) -> XCUIElement { app.buttons["grades.item.g1"] }
    private func field(_ app: XCUIApplication, _ name: String) -> XCUIElement { app.textFields["gradeForm.\(name)"] }
    private func items(_ app: XCUIApplication) -> Int {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'grades.item.'")).count
    }

    private func save(_ app: XCUIApplication, _ title: String) {
        XCTAssertTrue(app.buttons["gradeForm.save"].waitUntil("label == %@", title), "Nút phải là \(title)")
        app.press(app.buttons["gradeForm.save"])
    }

    /// Đợi bản giữ đã xuống đĩa rồi mới tắt hẳn app.
    private func kill(_ app: XCUIApplication) {
        Thread.sleep(forTimeInterval: 1)
        app.terminate()
    }

    // MARK: - Thêm, sửa, xóa

    func testA1AddShowsErrorsThenOpensEntry() {
        let app = openGrades()
        app.see("Chưa có điểm nào")
        XCTAssertFalse(app.buttons["Bài tập"].exists, "Tab Bài tập đã ẩn")
        app.press(app.buttons["grades.add"])
        app.see("Thêm đầu điểm · Toán 9A")
        save(app, "Tạo và nhập điểm")
        app.see("Vui lòng nhập tên")
        app.replaceText(field(app, "scale"), "100.5")
        app.see("Nhập số lớn hơn 0, tối đa 100")
        // Rời ô mới đổi chấm thành phẩy.
        app.hasValue(field(app, "scale"), "100.5")
        app.press(field(app, "name"))
        app.hasValue(field(app, "scale"), "100,5")
        app.replaceText(field(app, "scale"), "10")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        save(app, "Tạo và nhập điểm")
        backToList(app)
        app.seePart("Chưa nhập điểm")
        XCTAssertEqual(items(app), 1)
    }

    func testA2A12LockedScaleAndDeleteDialogCounts() {
        let app = openGrades("+graded")
        app.seePart("19 em có điểm, gồm 1 em đã rời lớp")
        openForm(app)
        app.see("Đã có điểm, không đổi được")
        XCTAssertFalse(field(app, "scale").isEnabled)
        XCTAssertFalse(app.buttons["gradeForm.save"].isEnabled)
        app.press(app.buttons["gradeForm.delete"])
        app.see("Xóa “Kiểm tra 15 phút”?")
        app.seePart("19 em đang có điểm, gồm 1 em đã rời lớp. Phụ huynh sẽ không còn thấy")
        app.press(app.buttons["dialog.stay"])
        app.gone("Xóa “Kiểm tra 15 phút”?")
        app.press(app.buttons["gradeForm.delete"])
        // Máy chủ giả chỉ xóa khi có `force`.
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã xóa đầu điểm")
        app.see("Chưa có điểm nào")
    }

    func testA12GradedMeanwhileAsksAgainWithNewCount() {
        let app = openEdit("+one+race")
        app.seePart("Chưa em nào có điểm")
        app.press(app.buttons["gradeForm.delete"])
        app.press(app.buttons["dialog.confirm"])
        app.seePart("3 em đang có điểm. Phụ huynh sẽ")
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã xóa đầu điểm")
        app.see("Chưa có điểm nào")
    }

    func testLostReplySaysUnsureThenRetriesSameCommand() {
        let app = openAdd("+lost")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        save(app, "Tạo và nhập điểm")
        app.see("Chưa rõ đã lưu chưa")
        app.press(app.buttons["Đóng"])
        app.seePart("Lệnh vừa gửi có thể đã được lưu.")
        app.press(app.alerts.buttons["Tiếp tục sửa"])
        save(app, "Thử lại")
        backToList(app)
        app.seePart("Giữa kỳ")
        XCTAssertEqual(items(app), 1, "Gửi lại đúng lệnh cũ thì không tạo trùng")
    }

    func testA2GradedElsewhereKeepsScaleAndOtherFields() {
        let app = openEdit("+one+race")
        app.replaceText(field(app, "name"), "Tên mới")
        app.replaceText(field(app, "scale"), "100")
        save(app, "Lưu thay đổi")
        app.see("Thang chưa đổi")
        XCTAssertFalse(field(app, "scale").isEnabled)
        app.hasValue(field(app, "scale"), "10")
        app.hasValue(field(app, "name"), "Tên mới")
        save(app, "Lưu thay đổi")
        app.see("Đã lưu đầu điểm")
        backToList(app)
        app.seePart("Tên mới")
    }

    func testA10ClosingEditedFormAsksFirst() {
        let app = openAdd()
        app.replaceText(field(app, "name"), "Giữa kỳ")
        app.press(app.buttons["Đóng"])
        app.press(app.alerts["Bỏ thay đổi?"].buttons["Tiếp tục sửa"])
        app.hasValue(field(app, "name"), "Giữa kỳ")
        app.press(app.buttons["Đóng"])
        app.press(app.alerts["Bỏ thay đổi?"].buttons["Bỏ thay đổi"])
        // Về đúng tab Điểm.
        XCTAssertTrue(app.buttons["grades.add"].waitForExistence(timeout: 15))
        app.see("Chưa có điểm nào")
        kill(app)
        // Đã bỏ thì lần mở sau không mở lại form.
        let next = open(kept: true)
        XCTAssertTrue(next.buttons["nav.2"].waitForExistence(timeout: 30))
        Thread.sleep(forTimeInterval: 2)
        XCTAssertFalse(field(next, "name").exists)
    }

    func testDeletedElsewhereSaysSoThenBackToList() {
        let app = openEdit("+one+gone")
        app.replaceText(field(app, "name"), "Tên mới")
        save(app, "Lưu thay đổi")
        app.see("Đầu điểm này đã bị xóa")
        app.see("Nội dung bạn vừa nhập chưa được lưu.")
        app.press(app.buttons["gradeForm.gone.back"])
        app.see("Chưa có điểm nào")
    }

    func testUnsureSaveThenDeleteFinishes() {
        let app = openEdit("+one+lost")
        app.replaceText(field(app, "name"), "Tên mới")
        save(app, "Lưu thay đổi")
        app.see("Chưa rõ đã lưu chưa")
        app.press(app.buttons["gradeForm.delete"])
        app.press(app.buttons["dialog.confirm"])
        app.see("Đã xóa đầu điểm")
        app.see("Chưa có điểm nào")
    }

    // MARK: - Lớp chỉ xem, lưu trữ (A14)

    func testA14ReadOnlyClassLocksButtonOpensEntryViewOnly() {
        let app = openGrades("+graded+ro", name: "Hóa 10")
        app.seePart("19 em có điểm")
        XCTAssertFalse(app.buttons["grades.add"].isEnabled)
        app.press(row(app))
        app.see("Lớp đang chỉ xem nên chưa nhập điểm được.")
        XCTAssertEqual(app.textFields.count, 0)
        XCTAssertFalse(app.buttons["gradeEntry.edit"].isEnabled)
        XCTAssertFalse(app.buttons["gradeEntry.save"].isEnabled)
    }

    func testA14ArchivedClassOpensViewOnlyGradeBook() {
        let app = open()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.buttons["Đã lưu trữ 1"])
        app.press(app.staticTexts["Toán 8 · HK1"])
        app.seePart("Lớp đã lưu trữ")
        app.seePart("12 em có điểm")
        XCTAssertFalse(app.buttons["grades.add"].exists)
        app.press(app.buttons["grades.item.a1"])
        app.see("12/20 em có điểm")
        XCTAssertEqual(app.textFields.count, 0)
        XCTAssertFalse(app.buttons["gradeEntry.edit"].exists)
        XCTAssertFalse(app.buttons["gradeEntry.save"].exists)
        app.press(app.buttons["Quay lại"].firstMatch)
        app.seePart("12 em có điểm")
        app.press(app.buttons["Quay lại"])
        app.seePart("Lớp lưu trữ không hiện trên lịch")
    }

    // MARK: - App bị dừng, mất mạng (L11)

    func testL11KilledInAddFormReopensOfflineWithContent() {
        let app = openAdd()
        app.replaceText(field(app, "name"), "Giữa kỳ")
        app.replaceText(field(app, "scale"), "8,25")
        kill(app)
        let again = open(kept: true, offline: true)
        again.see("Thêm đầu điểm · Toán 9A")
        again.hasValue(field(again, "name"), "Giữa kỳ")
        again.hasValue(field(again, "scale"), "8,25")
        XCTAssertFalse(again.buttons["gradeForm.save"].isEnabled)
        again.see("Cần có mạng để lưu.")
        postSignal("online")
        save(again, "Tạo và nhập điểm")
        backToList(again)
        again.seePart("Thang 8,25")
    }

    func testL11KilledInEditFormReopensOfflineWithContent() {
        let app = openEdit("+graded")
        app.replaceText(field(app, "name"), "Tên mới")
        kill(app)
        let again = open("+graded", kept: true, offline: true)
        again.see("Sửa đầu điểm")
        again.hasValue(field(again, "name"), "Tên mới")
        XCTAssertFalse(field(again, "scale").isEnabled)
        postSignal("online")
        // Gửi cả thang thì máy chủ giả từ chối vì đã có điểm.
        save(again, "Lưu thay đổi")
        again.see("Đã lưu đầu điểm")
        backToList(again)
        again.seePart("Tên mới")
    }

    func testL11KilledWithUnsureCreateResendsSameCommand() {
        let app = openAdd("+lost")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        save(app, "Tạo và nhập điểm")
        app.see("Chưa rõ đã lưu chưa")
        kill(app)
        let again = open("+lost", kept: true)
        again.see("Chưa rõ đã lưu chưa")
        save(again, "Thử lại")
        backToList(again)
        again.seePart("Giữa kỳ")
        XCTAssertEqual(items(again), 1)
    }

    func testL11OtherUserDoesNotSeePreviousForm() {
        let app = openAdd()
        app.replaceText(field(app, "name"), "Giữa kỳ")
        kill(app)
        let other = open(kept: true, user: "u2")
        XCTAssertTrue(other.buttons["nav.2"].waitForExistence(timeout: 30))
        Thread.sleep(forTimeInterval: 2)
        XCTAssertFalse(field(other, "name").exists)
    }

    // MARK: - Thông báo mở khi form còn dở

    private func billing(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Học phí tháng 11")).firstMatch
    }

    private func reopensWithoutForm(_ app: XCUIApplication, _ variants: String) {
        kill(app)
        let again = open(variants, kept: true)
        XCTAssertTrue(again.buttons["nav.2"].waitForExistence(timeout: 30))
        Thread.sleep(forTimeInterval: 2)
        XCTAssertFalse(field(again, "name").exists, "Form đã bỏ không được mở lại")
    }

    func testOpeningPeriodAfterDiscardForgetsForm() {
        let app = openAdd("+bill")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        postSignal("push")
        app.press(billing(app))
        app.press(app.buttons["notifications.discard.confirm"])
        app.see("Kỳ tháng 11/2026")
        reopensWithoutForm(app, "+bill")
    }

    func testOpeningPeriodWaitsForSaveInFlight() {
        let app = openAdd("+bill+held")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        save(app, "Tạo và nhập điểm")
        postSignal("push")
        app.press(billing(app))
        Thread.sleep(forTimeInterval: 2)
        XCTAssertFalse(app.buttons["notifications.discard.confirm"].exists, "Đang gửi thì chờ, không hỏi")
        XCTAssertFalse(app.staticTexts["Kỳ tháng 11/2026"].exists, "Chưa gửi xong thì chưa mở kỳ")
        postSignal("release")
        app.see("Kỳ tháng 11/2026")
        reopensWithoutForm(app, "+bill")
    }

    func testPushAtLaunchOpensOverRestoredForm() {
        let app = openAdd("+bill+push")
        app.replaceText(field(app, "name"), "Giữa kỳ")
        kill(app)
        let again = open("+bill+push", kept: true)
        XCTAssertTrue(billing(again).waitForExistence(timeout: 30), "Tin của push phải nằm trên form")
        again.press(again.buttons["Quay lại"].firstMatch)
        again.see("Thêm đầu điểm · Toán 9A")
        again.hasValue(field(again, "name"), "Giữa kỳ")
    }

    // MARK: - Bản lưu của danh sách

    func testL11OfflineShowsSavedCopyWithoutEditing() {
        let app = openGrades("+one")
        app.seePart("Chưa nhập điểm")
        postSignal("offline")
        app.see("Đang ngoại tuyến")
        app.seePart("Đang xem bản tải lúc")
        XCTAssertFalse(app.buttons["grades.add"].isEnabled)
        app.see("Cần có mạng để thêm đầu điểm.")
        app.press(row(app))
        app.see("Cần có mạng để xem điểm này.")
        postSignal("online")
        app.see("Đã nhập 0/3 em")
        app.press(app.buttons["gradeEntry.edit"])
        XCTAssertTrue(field(app, "name").waitForExistence(timeout: 15))
    }

    func testL11OfflineWithoutCopySaysSoAndRetries() {
        let app = openClass()
        app.see("Nguyễn Văn An")
        postSignal("offline")
        app.press(app.buttons["Điểm"])
        app.see("Đang ngoại tuyến")
        app.see("Cần có mạng để xem sổ điểm.")
        XCTAssertFalse(app.buttons["grades.add"].isEnabled)
        postSignal("online")
        app.see("Chưa có điểm nào")
    }
}
