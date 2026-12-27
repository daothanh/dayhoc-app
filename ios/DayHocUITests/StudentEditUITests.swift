import XCTest

/// UI test [T07] → [T07f] → [T07] và công tắc nhắc nợ của một em, cùng ca với `StudentEditFlowTest` bên Android.
/// `-uiTestMode students` (xem `UITestStudents.swift`); máy chủ giả thay danh sách phụ huynh như server.
final class StudentEditUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// D2-01, D2-44.
    func testChangingInvitedPhoneWarnsAndKeepsTheOtherGuardian() {
        let app = openForm()
        XCTAssertFalse(save(app).isEnabled)
        let phone = app.textFields["studentEdit.phone.1"]
        app.replaceText(phone, "0900 000 014")
        app.see("Link đã gửi sẽ hết hiệu lực khi lưu")
        app.see("Bạn đổi số điện thoại nên cần mời lại Trần Văn Mẫu.")
        app.replaceText(phone, "0900 000 004")
        app.gone("Link đã gửi sẽ hết hiệu lực khi lưu")
        app.replaceText(phone, "0900 000 014")
        app.press(save(app))
        app.see("Đã lưu hồ sơ. Hãy mời lại Trần Văn Mẫu.")
        app.see("Chưa mời")
        app.see("Đã kích hoạt")
        // Mở lại form: số mới đã lưu, người kia còn nguyên.
        app.press(app.buttons["studentProfile.edit"])
        app.hasValue(app.textFields["studentEdit.phone.1"], "0900000014")
        app.hasValue(app.textFields["studentEdit.email.0"], "phuhuynh1@example.com")
    }

    /// D2-02.
    func testRemovingActivatedGuardianAsksAndCanBeUndone() {
        let app = openForm()
        app.press(app.buttons["Gỡ phụ huynh Trần Thị Mẫu"])
        app.see("Sẽ gỡ khi bạn lưu")
        app.press(app.buttons["Hoàn tác gỡ phụ huynh Trần Thị Mẫu"])
        app.gone("Sẽ gỡ khi bạn lưu")
        XCTAssertTrue(save(app).waitUntil("enabled == false"))

        app.press(app.buttons["Gỡ phụ huynh Trần Thị Mẫu"])
        app.press(save(app))
        app.see("Gỡ Trần Thị Mẫu khỏi hồ sơ?")
        app.seePart("sẽ không xem được thông tin của Trần Bình")
        app.seePart("Khi đó không còn phụ huynh nào nhận hóa đơn")
        app.press(app.buttons["Xem lại"])
        app.gone("Gỡ Trần Thị Mẫu khỏi hồ sơ?")
        XCTAssertTrue(save(app).exists, "Xem lại phải ở lại form")
        app.press(save(app))
        app.press(app.buttons["Gỡ và lưu"])
        app.see("Đã lưu hồ sơ")
        app.see("Trần Văn Mẫu", part: true)
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Trần Thị Mẫu")).firstMatch.exists)
    }

    /// Ô sai, mất mạng, mất phản hồi rồi rời màn thì T07 tải lại.
    func testFieldErrorOfflineAndLostReply() {
        let app = openForm(scenario: "save-lost")
        let name = app.textFields["studentEdit.fullName.1"]
        app.replaceText(name, "")
        app.press(save(app))
        app.see("Nhập họ tên phụ huynh")
        XCTAssertTrue(name.waitUntil("hasKeyboardFocus == true"), "Con trỏ phải về ô sai")
        name.typeText("Trần Văn Mới")

        postSignal("offline")
        app.see("Cần có mạng để lưu.")
        XCTAssertTrue(save(app).waitUntil("enabled == false"))
        postSignal("online")
        app.gone("Cần có mạng để lưu.")

        app.press(save(app))
        app.seePart("Chưa rõ đã lưu chưa")
        app.press(app.buttons["Đóng"])
        app.see("Rời màn này?")
        app.press(app.buttons["Rời màn"])
        app.see("Hồ sơ học sinh")
        app.seePart("Trần Văn Mới")
    }

    func testGuardiansChangedElsewhereReloadsAndKeepsStudentFields() {
        let app = openForm(scenario: "save-conflict")
        app.replaceText(app.textFields["studentEdit.schoolClass"], "Lớp 10")
        app.replaceText(app.textFields["studentEdit.fullName.0"], "Trần Thị A")
        app.press(save(app))
        app.see("Phụ huynh của Trần Bình vừa được sửa ở máy khác")
        app.press(app.buttons["Tải lại"])
        app.see("PHỤ HUYNH (1/2)")
        app.hasValue(app.textFields["studentEdit.schoolClass"], "Lớp 10")
        app.hasValue(app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@", "studentEdit.fullName.")).firstMatch, "Trần Thị Mẫu")
    }

    /// D2-21.
    func testDunningOneClassFailsThenRetry() {
        let app = openProfile(scenario: "dunning-fails")
        let toggle = app.descendants(matching: .any)["studentDunning.switch"].firstMatch
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang bật"))
        XCTAssertEqual(toggle.label, "Nhắc nợ tự động cho mọi lớp của Trần Bình")
        app.press(toggle)
        app.see("Chưa tắt hết")
        app.seePart("Lớp Lý 9 chưa lưu được")
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang bật"))
        app.press(app.buttons["Thử lại"])
        app.see("Đã tắt nhắc nợ cho Trần Bình")
        app.gone("Chưa tắt hết")
        XCTAssertTrue(toggle.waitUntil("value == %@", "đang tắt"))
        postSignal("offline")
        XCTAssertTrue(toggle.waitUntil("enabled == false"))
    }

    // MARK: - Tiện ích

    private func save(_ app: XCUIApplication) -> XCUIElement { app.buttons["studentEdit.save"] }

    private func openProfile(scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication.openStudents(scenario)
        app.press(app.staticTexts["Trần Bình"])
        app.see("Hồ sơ học sinh")
        return app
    }

    private func openForm(scenario: String? = nil) -> XCUIApplication {
        let app = openProfile(scenario: scenario)
        app.press(app.buttons["studentProfile.edit"])
        app.see("Sửa hồ sơ học sinh")
        return app
    }
}
