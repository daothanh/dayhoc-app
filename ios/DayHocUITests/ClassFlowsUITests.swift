import XCTest

/// UI test hermetic cho quản lý lớp: danh sách → chi tiết → tab Cài đặt → các màn sửa (J02–J06), thông báo phụ huynh,
/// lớp chỉ đọc, lưu trữ, thêm học sinh. App khởi động với `-uiTestMode classes` (xem `UITestSupport.swift`): đã đăng nhập,
/// có ba lớp Toán 9A (thường), Lý 8B (đã điểm danh), Hóa 10 (chỉ đọc). Mỗi bài tự khởi động lại app nên độc lập.
final class ClassFlowsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Danh sách → mở lớp: không còn nút "Sửa" trên App Bar; chạm thẻ tóm tắt mở tab Cài đặt.
    func testOpenClassHasNoEditButtonAndSummaryOpensSettings() {
        let app = openClass("Toán 9A")

        XCTAssertFalse(app.buttons["Sửa"].exists, "Chi tiết lớp không còn nút Sửa")
        app.buttons["classDetail.summary"].tap()

        XCTAssertTrue(app.buttons["classSettings.info"].waitForExistence(timeout: 10), "Chạm thẻ tóm tắt phải mở tab Cài đặt")
        XCTAssertTrue(app.buttons["classSettings.schedule"].exists)
        XCTAssertTrue(app.buttons["classSettings.fee"].exists)
    }

    /// J02: đổi tên, bấm đóng → hỏi "Bỏ thay đổi?"; tiếp tục sửa rồi lưu → về chi tiết, toast "Đã lưu thay đổi".
    func testEditInfoAsksBeforeDiscardThenSaves() {
        let app = openSettings("Toán 9A")
        app.buttons["classSettings.info"].tap()

        let name = app.textFields["classForm.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 10), "Không thấy màn sửa thông tin lớp")
        name.tap()
        name.enter(" Nâng cao")

        app.buttons["Đóng"].tap()
        let alert = app.alerts["Bỏ thay đổi?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5), "Đổi tên rồi đóng phải hỏi bỏ thay đổi")
        alert.buttons["Tiếp tục sửa"].tap()
        XCTAssertTrue(name.waitForExistence(timeout: 5), "Tiếp tục sửa phải ở lại form")

        app.buttons["classForm.submit"].tap()
        XCTAssertTrue(app.staticTexts["Đã lưu thay đổi"].waitForExistence(timeout: 10), "Lưu xong phải báo Đã lưu thay đổi")
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 10), "Lưu xong phải về chi tiết lớp")
        XCTAssertTrue(app.staticTexts["Toán 9A Nâng cao"].waitForExistence(timeout: 10), "Tên mới phải hiện trên chi tiết lớp")
    }

    /// J03 → J04: bỏ một buổi, "Xem thay đổi" chạy thử (sheet số buổi + "Áp dụng từ"), "Lưu lịch mới" gửi thật.
    /// Máy chủ giả chỉ đổi lịch ở lệnh thật: thẻ tóm tắt chỉ còn T2 chứng tỏ có lệnh thật sau lần chạy thử.
    func testScheduleEditShowsImpactThenSaves() {
        let app = openSettings("Toán 9A")
        app.buttons["classSettings.schedule"].tap()

        let remove = app.buttons["Xóa buổi 2"]
        XCTAssertTrue(remove.waitForExistence(timeout: 10), "Không thấy màn sửa lịch")
        remove.tap()
        app.buttons["classForm.submit"].tap()

        let confirm = app.buttons["classImpact.scheduleConfirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 10), "Phải mở sheet xác nhận đổi lịch (J04)")
        XCTAssertTrue(app.staticTexts["Xác nhận đổi lịch"].exists)
        XCTAssertTrue(app.staticTexts["Áp dụng từ T4 23/12"].exists, "Sheet phải có dòng Áp dụng từ")
        XCTAssertTrue(app.staticTexts["Bỏ buổi"].exists)
        XCTAssertTrue(app.staticTexts["4 buổi"].exists, "Số buổi bỏ phải là 4")
        XCTAssertTrue(app.staticTexts["3 buổi"].exists, "Số buổi giữ nguyên phải là 3")
        XCTAssertFalse(app.staticTexts["Đổi giờ"].exists, "Dòng bằng 0 phải ẩn")
        XCTAssertTrue(app.staticTexts["Thông báo Đổi lịch tới 3 phụ huynh"].exists, "Có phụ huynh nhận thì hiện dòng Báo phụ huynh")
        XCTAssertTrue(app.staticTexts["Gửi ngay"].exists)
        // Lúc này máy chủ chưa đổi lịch: lệnh vừa gửi là chạy thử.
        confirm.tap()

        XCTAssertTrue(app.staticTexts["Đã lưu thay đổi"].waitForExistence(timeout: 10))
        let summary = app.buttons["classDetail.summary"]
        XCTAssertTrue(summary.waitForExistence(timeout: 10), "Lưu xong phải về chi tiết lớp")
        XCTAssertTrue(
            app.staticTexts["T2 · 17:30–19:00"].waitForExistence(timeout: 10),
            "Lịch mới (chỉ T2) phải hiện sau khi gửi thật"
        )
    }

    /// J05 → J06: đổi học phí, chọn "Bỏ giá riêng, dùng giá lớp", lưu → máy chủ nhận `feeOverrides = clear`
    /// (roster không còn học sinh "Giá riêng").
    func testFeeEditClearsOverrides() {
        let app = openClass("Toán 9A")
        let customFee = app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "Giá riêng"))
        XCTAssertEqual(customFee.count, 2, "Ban đầu có 2 học sinh giá riêng")
        app.buttons["Cài đặt"].tap()
        app.buttons["classSettings.fee"].tap()

        let amount = app.textFields["classForm.amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 10), "Không thấy màn sửa học phí")
        amount.tap()
        amount.enter(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 10) + "180000")
        app.buttons["classForm.submit"].tap()

        let confirm = app.buttons["classImpact.feeConfirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 10), "Phải mở sheet xác nhận đổi học phí (J06)")
        XCTAssertTrue(app.staticTexts["2 học sinh đang có giá riêng. Khi đổi học phí:"].exists)
        app.buttons["Bỏ giá riêng, dùng giá lớp"].tap()
        confirm.tap()

        XCTAssertTrue(app.staticTexts["Đã lưu thay đổi"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 10))
        app.buttons["Học sinh"].tap()
        XCTAssertTrue(app.staticTexts["Nguyễn Văn An"].waitForExistence(timeout: 10))
        XCTAssertEqual(customFee.count, 0, "Máy chủ phải nhận feeOverrides=clear: không còn học sinh giá riêng")
    }

    /// [T07c] Em đã nghỉ có tên trong file: ghi rõ học lại bằng hồ sơ cũ, cùng ca `StudentAddImportFlowsTest` bên Android.
    func testImportMarksReturningStudent() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "classes", "-uiTestScenario", "import-returning"]
        app.launch()
        app.press(app.buttons["nav.2"])
        app.press(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Toán 9A'")).firstMatch)
        app.press(app.buttons["classDetail.addStudent"])
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Excel'")).firstMatch)
        app.press(app.buttons["import.pickFile"])
        app.seePart("Học lại")
        app.seePart("Dùng lại hồ sơ và học phí riêng cũ.")
        app.see("Nếu là em khác trùng tên, bỏ dòng này khỏi file rồi thêm em ở form thêm học sinh.")
    }

    /// J02 lớp đã điểm danh: ngày bắt đầu bị khóa, có chú thích "Đã có buổi điểm danh".
    func testAttendedClassLocksStartDate() {
        let app = openSettings("Lý 8B")
        app.buttons["classSettings.info"].tap()

        let start = app.buttons["classForm.startDate"]
        XCTAssertTrue(start.waitForExistence(timeout: 10), "Không thấy ô ngày bắt đầu")
        XCTAssertFalse(start.isEnabled, "Lớp đã điểm danh phải khóa ngày bắt đầu")
        XCTAssertTrue(app.staticTexts["Đã có buổi điểm danh"].exists)
    }

    /// [T06i] Thông báo cho phụ huynh: tắt Hóa đơn mới phải hỏi, "Giữ bật" giữ nguyên; chạm tên mở xem trước;
    /// tắt một loại thì dòng tóm tắt ở tab Cài đặt đổi theo.
    func testParentNoticesToggleConfirmAndPreview() {
        let app = openSettings("Toán 9A")
        let notify = app.buttons["classSettings.notify"]
        XCTAssertTrue(notify.label.contains("Đang bật cả 5 loại"), "Ban đầu bật cả 5 loại, có: \(notify.label)")
        notify.tap()

        let invoice = app.switches["classSettings.notice.invoice"]
        XCTAssertTrue(invoice.waitForExistence(timeout: 10), "Không thấy màn Thông báo cho phụ huynh")
        let onValue = invoice.value as? String
        invoice.tap()
        let alert = app.alerts["Tắt thông báo hóa đơn?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5), "Tắt Hóa đơn mới phải hỏi lại")
        alert.buttons["Giữ bật"].tap()
        XCTAssertEqual(invoice.value as? String, onValue, "Giữ bật thì công tắc hóa đơn vẫn bật")

        XCTAssertFalse(app.switches["classSettings.notice.homework"].exists, "Bài tập chưa có màn nên không hiện")
        app.buttons["classSettings.preview.absence"].tap()
        XCTAssertTrue(app.staticTexts["Xem trước · Vắng học"].waitForExistence(timeout: 5), "Chạm tên loại phải mở sheet xem trước")
        app.buttons["classSettings.previewClose"].tap()
        XCTAssertTrue(waitUntilGone(app.staticTexts["Xem trước · Vắng học"]))

        let grade = app.switches["classSettings.notice.grade"]
        grade.tap()
        XCTAssertTrue(waitUntil(grade, "value != %@", onValue ?? ""), "Công tắc Điểm mới phải tắt")
        app.buttons["Quay lại"].tap()

        XCTAssertTrue(
            waitUntil(notify, "label CONTAINS %@", "4/5 loại đang bật · đã tắt: Điểm mới"),
            "Tóm tắt phải đổi theo, có: \(notify.label)"
        )
    }

    /// Lớp chỉ xem: banner có "Xem gói" mở màn gói, chip "Chỉ xem", thêm học sinh bị khóa; tab Cài đặt khóa công tắc nhưng vẫn lưu trữ được.
    func testReadOnlyClassLocksEditingButAllowsArchive() {
        let app = openClass("Hóa 10")

        XCTAssertTrue(app.staticTexts["Lớp này chỉ xem"].exists, "Phải có banner chỉ xem")
        app.see("Pro đã hết hạn, dữ liệu còn nguyên.")
        XCTAssertTrue(app.staticTexts["Chỉ xem"].exists, "Phải có chip Chỉ xem")
        app.press(app.buttons["Xem gói của bạn"])
        app.see("Gói của bạn")
        app.press(app.buttons["Quay lại"].firstMatch)
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["classDetail.addStudent"].isEnabled, "Lớp chỉ đọc không thêm được học sinh")

        app.buttons["classDetail.summary"].tap()
        app.see("Lớp này chỉ xem")
        let digest = app.switches["classSettings.digest"]
        XCTAssertTrue(digest.exists, "Không thấy công tắc bản tin tuần")
        XCTAssertFalse(digest.isEnabled, "Công tắc của lớp chỉ đọc phải khóa")
        XCTAssertFalse(app.buttons["classSettings.info"].exists, "Dòng sửa thông tin không còn là nút")
        XCTAssertTrue(app.buttons["classSettings.archive"].isEnabled, "Lớp chỉ đọc vẫn lưu trữ được")
    }

    /// Lưu trữ từ tab Cài đặt: dialog không hứa "khôi phục"; xác nhận → về danh sách, lớp rời tab Đang mở.
    func testArchiveFromSettingsRemovesClassFromActiveList() {
        let app = openSettings("Toán 9A")
        app.buttons["classSettings.archive"].tap()

        XCTAssertTrue(app.staticTexts["Lưu trữ lớp Toán 9A?"].waitForExistence(timeout: 5), "Phải hỏi trước khi lưu trữ")
        let restore = app.staticTexts.containing(NSPredicate(format: "label CONTAINS[c] %@", "khôi phục"))
        XCTAssertEqual(restore.count, 0, "Dialog không được hứa khôi phục")
        app.seePart("Tháng đang học vẫn có thể được tính học phí.")
        app.buttons["classArchive.confirm"].tap()

        XCTAssertTrue(app.staticTexts["Đã lưu trữ lớp"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Đang mở 2"].waitForExistence(timeout: 10), "Về danh sách, còn 2 lớp đang mở")
        XCTAssertTrue(app.buttons["Đã lưu trữ 1"].exists)
        XCTAssertFalse(app.staticTexts["Toán 9A"].exists, "Lớp đã lưu trữ phải rời danh sách đang mở")
        app.press(app.buttons["Đã lưu trữ 1"])
        app.see("Lớp lưu trữ không hiện trên lịch. Tháng đang học vẫn có thể được tính học phí. Điểm danh, điểm số và hóa đơn cũ vẫn giữ nguyên.")
    }

    /// [T06a] Nhập tên học sinh rồi quay lại → hỏi "Bỏ thay đổi?".
    func testAddStudentAsksBeforeDiscard() {
        let app = openClass("Toán 9A")
        app.buttons["classDetail.addStudent"].tap()
        let manual = app.buttons["Nhập thủ công"]
        XCTAssertTrue(manual.waitForExistence(timeout: 5), "Phải mở sheet Thêm học sinh")
        manual.tap()

        let name = app.textFields["onboarding.studentName"]
        XCTAssertTrue(name.waitForExistence(timeout: 10), "Không thấy màn nhập thủ công")
        name.tap()
        name.enter("Đỗ Văn Em")
        app.buttons["Quay lại"].tap()

        XCTAssertTrue(app.alerts["Bỏ thay đổi?"].waitForExistence(timeout: 5), "Có chữ trong ô thì rời màn phải hỏi")
    }

    // MARK: - Tiện ích

    /// Mở app đã đăng nhập, sang tab Lớp, mở lớp `name`.
    private func openClass(_ name: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "classes"]
        app.launch()
        let tab = app.buttons["nav.2"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "Không vào được màn chính giáo viên")
        tab.tap()
        let card = app.staticTexts[name]
        XCTAssertTrue(card.waitForExistence(timeout: 10), "Không thấy lớp \(name)")
        card.tap()
        XCTAssertTrue(app.buttons["classDetail.summary"].waitForExistence(timeout: 10), "Không mở được chi tiết lớp \(name)")
        return app
    }

    /// Mở lớp rồi sang tab Cài đặt.
    private func openSettings(_ name: String) -> XCUIApplication {
        let app = openClass(name)
        app.buttons["Cài đặt"].tap()
        XCTAssertTrue(app.buttons["classSettings.archive"].waitForExistence(timeout: 10), "Không mở được tab Cài đặt")
        return app
    }

    private func waitUntil(_ element: XCUIElement, _ format: String, _ arg: String, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: format, arg), object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }
}
