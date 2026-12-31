import XCTest

/// Điểm của con ở mức app: khối Điểm, P20, tin "có điểm mới" từ mọi trạng thái của app, xem khi mất mạng. Cùng ca với `FamilyGradesFlowTest` và
/// `ChildGradesLargeTextTest` bên Android. Dữ liệu ở `UITestFamilyGrades.swift`.
@MainActor
final class FamilyGradesUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    private static let large = ["XXXL": "UICTContentSizeCategoryXXXL", "AX5": "UICTContentSizeCategoryAccessibilityXXXL"]

    private func launch(_ variants: String = "", _ extra: [String] = [], size: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTestMode", "parent-consented", "-uiTestScenario", "family-grades" + variants, "-attendance.userId", "u1"] + extra
        if let size { app.launchArguments += ["-UIPreferredContentSizeCategoryName", Self.large[size]!] }
        app.launch()
        return app
    }

    private func waitTab(_ app: XCUIApplication, _ child: String) {
        app.see("\(child) ▾")
        XCTAssertTrue(app.buttons["nav.0"].waitUntil("hittable == true"), "Phải ở tab Con, không bị màn khác che")
    }

    private func row(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.buttons["parent.grades.class.\(id)"] }
    private func item(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)["parent.grades.item.\(id)"].firstMatch }
    private func back(_ app: XCUIApplication) { app.press(app.buttons["Quay lại"].firstMatch) }
    private func shown(_ app: XCUIApplication, _ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch.exists
    }

    /// Ảnh Dark: đặt simulator sang tối (`simctl ui … appearance dark`) rồi chạy lại.
    private func shot(_ app: XCUIApplication, _ name: String) {
        // Chờ hiệu ứng chuyển màn và cuộn.
        Thread.sleep(forTimeInterval: 0.8)
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    /// A5, L14. Bài gần nhất tính cả bài chỉ có nhận xét.
    func testBlockOpensGradesThenBackToChild() {
        let app = launch()
        app.seePart("Trung bình 7,0 · bài gần nhất 08/11")
        app.seePart("Lớp đã lưu trữ · Trung bình 8,3")
        XCTAssertFalse(row(app, "c9").exists, "Lớp chưa có điểm không chạm được")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Lý 9' AND label CONTAINS 'Chưa có điểm'")).firstMatch.exists, "VoiceOver đọc cả dòng một lần")
        app.reveal(row(app, "c8"))
        shot(app, "H01-tab-con")
        app.press(row(app, "c1"))
        app.see("Điểm Toán 9A")
        app.see("7,0")
        for text in ["8/10", "65/100", "Nhận xét: Trình bày rõ", "Nhận xét: Chưa nộp bài 4", "hệ số 2"] { app.seePart(text) }
        XCTAssertFalse(shown(app, "Mới"), "Mở bằng tay thì không tô dòng nào")
        let label = item(app, "g1").label
        for part in ["Kiểm tra số 1", "8/10", "Trình bày rõ"] { XCTAssertTrue(label.contains(part), "VoiceOver đọc cả dòng một lần: \(label)") }
        shot(app, "H02-mo-tay")
        back(app)
        waitTab(app, "Trần Bình")
    }

    /// L17: đang ở vai trò giáo viên. Bài cuối trong 14 bài phải tự cuộn tới.
    func testPushFromTeacherRoleOpensRightChildAndScrolls() {
        let app = launch("+as-teacher")
        XCTAssertTrue(app.buttons["Vai trò Giáo viên"].waitForExistence(timeout: 30))
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        app.seePart("Mới")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"), "Phải tự cuộn tới bài của tin")
        XCTAssertTrue(item(app, "v13").label.contains("Mới"))
        shot(app, "H02-cuon-toi")
        back(app)
        waitTab(app, "Trần An")
        XCTAssertTrue(app.buttons["Vai trò Phụ huynh"].exists)
    }

    func testPushWhileViewingOtherChild() {
        let app = launch()
        waitTab(app, "Trần Bình")
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        postSignal("push-grade-p5")
        app.see("Điểm Toán 9A")
        XCTAssertTrue(item(app, "g1").waitUntil("label CONTAINS 'Mới'"))
        XCTAssertFalse(shown(app, "Bài văn"))
        shot(app, "H02-mo-tu-tin")
        back(app)
        waitTab(app, "Trần Bình")
    }

    func testTapNoticeOpensGradesBackToChild() {
        let app = launch()
        waitTab(app, "Trần Bình")
        app.press(app.buttons["nav.3"])
        let notice = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Trần An có điểm mới · Văn 6'")).firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 15))
        shot(app, "tin-co-diem-moi")
        app.press(notice)
        app.see("Điểm Văn 6")
        back(app)
        waitTab(app, "Trần An")
    }

    /// A12: đầu điểm đã xóa thì vẫn mở lớp và báo; lớp không còn điểm thì báo và về tab Con.
    func testDeletedItemAndEmptyClass() {
        let app = launch()
        waitTab(app, "Trần Bình")
        postSignal("push-grade-p2")
        app.see("Điểm này không còn nữa")
        app.see("Điểm Toán 9A")
        XCTAssertFalse(shown(app, "Mới"))
        shot(app, "dau-diem-da-xoa")
        app.gone("Điểm này không còn nữa")
        postSignal("push-grade-p3")
        app.see("Điểm này không còn nữa")
        waitTab(app, "Trần Bình")
        XCTAssertFalse(shown(app, "Điểm Lý 9"))
        XCTAssertFalse(shown(app, "Điểm Toán 9A"))
    }

    /// A11.
    func testNoticeOfRemovedChild() {
        let app = launch()
        waitTab(app, "Trần Bình")
        postSignal("push-grade-p4")
        app.see("Không còn xem được thông tin của Lê Khôi")
        waitTab(app, "Trần Bình")
        XCTAssertFalse(shown(app, "Điểm Toán 9A"))
    }

    /// A11: đang xem P20 thì con bị gỡ; app trở lại từ nền thì màn tự đóng, bản lưu mất.
    func testChildRemovedWhileViewing() {
        let app = launch("+removed")
        app.press(row(app, "c1"))
        app.seePart("8/10")
        postSignal("release")
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 15) || app.state == .runningBackgroundSuspended)
        app.activate()
        app.see("Không còn xem được thông tin của Trần Bình")
        waitTab(app, "Trần An")
        app.seePart("Trung bình 9,5")
        XCTAssertFalse(shown(app, "Toán 9A"))
        app.terminate()
        // Mở lại khi mất mạng: chỉ còn con kia.
        let next = launch("", ["-uiTestKeepData", "1", "-uiTestOffline", "1"])
        waitTab(next, "Trần An")
        XCTAssertFalse(shown(next, "Toán 9A"))
    }

    /// L11: tắt hẳn app, mất mạng, mở lại vẫn vào tab Con và xem bản lưu; có mạng lại thì tự tải.
    func testOfflineStartShowsSavedCopy() {
        let first = launch()
        first.seePart("Trung bình 7,0")
        // Con thứ hai cũng có bản lưu.
        postSignal("push-grade-p1")
        first.see("Điểm Văn 6")
        first.seePart("9,5/10")
        first.terminate()

        let app = launch("", ["-uiTestKeepData", "1", "-uiTestOffline", "1"])
        waitTab(app, "Trần Bình")
        app.see("Đang ngoại tuyến")
        app.seePart("Đang xem bản tải lúc")
        app.seePart("Trung bình 7,0")
        shot(app, "tab-con-ngoai-tuyen")
        app.press(row(app, "c8"))
        app.see("Điểm Toán 8 · HK1")
        app.seePart("Đang xem bản tải lúc")
        app.seePart("8,25/10")
        XCTAssertTrue(shown(app, "Lớp đã lưu trữ"))
        shot(app, "H04-lop-cu-ngoai-tuyen")
        postSignal("online")
        app.gone("Đang ngoại tuyến")
        app.see("Điểm Toán 8 · HK1")
        back(app)
        waitTab(app, "Trần Bình")
        XCTAssertFalse(shown(app, "Đang xem bản tải lúc"))
    }

    /// Đăng xuất thì sạch: mở lại khi mất mạng không vào được bằng bản lưu.
    func testLogoutForgetsSavedCopy() {
        let app = launch()
        app.seePart("Trung bình 7,0")
        app.press(app.buttons["account.logout"])
        XCTAssertTrue(app.buttons["nav.0"].waitForNonExistence(timeout: 15))
        app.terminate()
        let next = launch("", ["-uiTestKeepData", "1", "-uiTestOffline", "1"])
        XCTAssertTrue(next.buttons["Thử lại"].waitForExistence(timeout: 20))
        XCTAssertFalse(shown(next, "Trần Bình"))
        XCTAssertFalse(shown(next, "Toán 9A"))
    }

    /// Điểm và tuần lỗi: thẻ tuần vẫn hiện, "Thử lại" ở thẻ tuần tải lại cả điểm.
    func testFailedBlockKeepsWeekAndRetries() {
        let app = launch("+down")
        app.see("Không tải được điểm.")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label ==[c] 'Tuần này'")).firstMatch.exists)
        shot(app, "khoi-diem-loi")
        // Chạm tin lúc điểm lỗi: P20 báo lỗi, thử lại được.
        postSignal("push-grade-p5")
        app.see("Điểm Toán 9A")
        app.see("Không tải được điểm. Kiểm tra mạng rồi thử lại.")
        shot(app, "P20-loi")
        back(app)
        waitTab(app, "Trần Bình")
        app.see("Không tải được điểm.")
        postSignal("release")
        app.press(app.buttons["Thử lại"].firstMatch)
        app.seePart("Trung bình 7,0")
        app.gone("Không tải được điểm.")
    }

    /// Mất mạng lúc chưa có bản lưu điểm: P20 nói lý do, có mạng lại thì tự tải.
    func testOfflineWithoutSavedCopy() {
        let app = launch("+down")
        app.see("Không tải được điểm.")
        postSignal("offline")
        postSignal("push-grade-p5")
        // Mất mạng thì không tìm được tin của push: chạm tin đã tải ở tab Thông báo.
        let notice = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Trần Bình có điểm mới · Toán 9A'")).firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 15))
        // Làm mới danh sách lỗi thì có báo: chờ hết để chỉ còn phần của việc chạm dòng.
        app.gone("Không cập nhật được thông báo. Thử lại sau.")
        app.press(notice)
        app.see("Điểm Toán 9A")
        app.see("Cần có mạng để xem điểm.")
        shot(app, "P20-ngoai-tuyen-chua-luu")
        XCTAssertFalse(shown(app, refreshFailed), "Đánh dấu đã đọc lỗi thì không báo gì")
        postSignal("release")
        postSignal("online")
        app.seePart("8/10")
        // Tin đã tự chạm rồi: mở lại tab Thông báo thì ở lại danh sách.
        back(app)
        waitTab(app, "Trần Bình")
        app.press(app.buttons["nav.3"])
        app.gone("Đang ngoại tuyến")
        stays(app, on: notice)
    }

    private let refreshFailed = "Không cập nhật được thông báo"

    /// Không bị kéo sang màn khác trong 3 giây.
    private func stays(_ app: XCUIApplication, on e: XCUIElement) {
        XCTAssertTrue(e.waitUntil("hittable == true"))
        Thread.sleep(forTimeInterval: 3)
        XCTAssertTrue(e.exists && e.isHittable, "Phải ở lại: \(e)")
    }

    private func openInvoice(_ app: XCUIApplication) {
        waitTab(app, "Trần Bình")
        app.press(app.buttons["nav.2"])
        app.press(app.staticTexts["Học phí T11/2026"])
        app.see("Hóa đơn T11/2026")
    }

    private func openAbsence(_ app: XCUIApplication) {
        waitTab(app, "Trần Bình")
        app.press(app.buttons["parent.absence.report"])
        XCTAssertTrue(app.buttons["absence.send"].waitForExistence(timeout: 15))
    }

    /// Đang xem hóa đơn, không có gì để mất: đóng nó và mở điểm ngay; Back về tab Con và khối Điểm vẫn tự tải.
    func testPushClosesInvoiceAndOpensGrades() {
        let app = launch()
        openInvoice(app)
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"))
        back(app)
        waitTab(app, "Trần An")
        app.seePart("Trung bình 9,5")
        XCTAssertFalse(shown(app, "Hóa đơn T11/2026"))
    }

    /// Sheet báo chuyển khoản mở mà chưa nhập gì cũng đóng.
    func testPushClosesEmptyClaimSheet() {
        let app = launch()
        openInvoice(app)
        app.press(app.buttons["claim.open"])
        app.see("Báo đã chuyển khoản")
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"))
        back(app)
        waitTab(app, "Trần An")
    }

    func testPushClosesUntouchedAbsence() {
        let app = launch("+session")
        openAbsence(app)
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        back(app)
        waitTab(app, "Trần An")
        app.seePart("Trung bình 9,5")
    }

    /// Gửi báo vắng xong khi có điểm chờ: màn xác nhận P04a còn tới khi tự đóng, rồi mới mở điểm.
    func testPushWaitsForAbsenceConfirmation() {
        let app = launch("+session")
        openAbsence(app)
        app.press(app.buttons["Lý do cá nhân"])
        XCTAssertTrue(app.buttons["absence.send"].waitUntil("enabled == true"))
        postSignal("push-grade-p1")
        stays(app, on: app.buttons["absence.send"])
        app.press(app.buttons["absence.send"])
        let done = app.buttons["Về trang của con"]
        XCTAssertTrue(done.waitForExistence(timeout: 10), "Gửi xong phải vào P04a")
        stays(app, on: done)
        app.press(done)
        app.see("Điểm Văn 6")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"))
        back(app)
        waitTab(app, "Trần An")
    }

    /// Sheet báo chuyển khoản đã chọn ảnh: giữ sheet và ảnh, đóng sheet rồi mới mở điểm.
    func testPushWaitsForClaimWithPhoto() {
        let app = launch()
        openInvoice(app)
        app.press(app.buttons["claim.open"])
        app.press(app.buttons["claim.pick"])
        app.see("Ảnh biên lai đã chọn")
        postSignal("push-grade-p1")
        stays(app, on: app.staticTexts["Ảnh biên lai đã chọn"])
        XCTAssertTrue(app.buttons["claim.send"].isEnabled, "Ảnh đã chọn phải còn")
        app.press(app.buttons["Đóng"].firstMatch)
        app.see("Điểm Văn 6")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"))
        back(app)
        waitTab(app, "Trần An")
    }

    /// Đang nhập báo vắng: giữ màn và nội dung, đóng màn rồi mới mở điểm.
    func testPushWaitsForAbsenceBeingFilled() {
        let app = launch("+session")
        openAbsence(app)
        app.press(app.buttons["Lý do cá nhân"])
        XCTAssertTrue(app.buttons["absence.send"].waitUntil("enabled == true"))
        postSignal("push-grade-p1")
        stays(app, on: app.buttons["absence.send"])
        XCTAssertTrue(app.buttons["absence.send"].isEnabled, "Lý do đã chọn phải còn")
        app.press(app.buttons["Đóng"].firstMatch)
        app.press(app.buttons["absence.discard.confirm"])
        app.see("Điểm Văn 6")
        XCTAssertTrue(item(app, "v13").waitUntil("hittable == true"))
        back(app)
        waitTab(app, "Trần An")
        app.seePart("Trung bình 9,5")
    }

    func testLoadingThenShown() {
        let app = launch("+held")
        waitTab(app, "Trần Bình")
        shot(app, "tab-con-dang-tai")
        postSignal("push-grade-p5")
        app.see("Điểm Toán 9A")
        shot(app, "P20-dang-tai")
        postSignal("release")
        app.seePart("8/10")
    }

    func testLeftClassAndCommentOnlyClass() {
        let app = launch()
        postSignal("push-grade-p1")
        app.see("Điểm Văn 6")
        back(app)
        waitTab(app, "Trần An")
        app.seePart("Đã rời lớp · Trung bình 6,5")
        shot(app, "H01-lop-da-roi")
        app.press(row(app, "c5"))
        app.see("Điểm Sử 6")
        app.seePart("Nhận xét: Vẽ đẹp, còn thiếu chú giải")
        shot(app, "P20-chi-nhan-xet")
        back(app)
        app.press(row(app, "c6"))
        app.see("Điểm Hóa 8")
        app.see("Đã rời lớp")
        shot(app, "P20-lop-da-roi")
    }

    /// Có mạng nhưng máy chủ lỗi: xem bản lưu, không nói mất mạng.
    func testServerErrorShowsSavedCopy() {
        let first = launch()
        first.seePart("Trung bình 7,0")
        first.terminate()
        let app = launch("+down", ["-uiTestKeepData", "1"])
        app.seePart("Đang xem bản tải lúc")
        app.seePart("Trung bình 7,0")
        XCTAssertFalse(shown(app, "Đang ngoại tuyến"))
        shot(app, "tab-con-may-chu-loi")
        app.press(row(app, "c1"))
        app.see("Điểm Toán 9A")
        app.seePart("Đang xem bản tải lúc")
        app.seePart("8/10")
        shot(app, "P20-may-chu-loi")
    }

    private func largeText(_ size: String) {
        let app = launch(size: size)
        waitTab(app, "Trần Bình")
        app.reveal(row(app, "c1"))
        inside(app, row(app, "c1"))
        shot(app, "H01-\(size)")
        postSignal("push-grade-p5")
        app.see("Điểm Toán 9A")
        XCTAssertTrue(item(app, "g1").waitUntil("label CONTAINS 'Mới'"))
        inside(app, item(app, "g1"))
        shot(app, "H02-\(size)")
        let long = item(app, "g2")
        app.reveal(long)
        inside(app, long)
        app.swipeUp()
        shot(app, "H02-\(size)-cuoi")
    }

    private func inside(_ app: XCUIApplication, _ e: XCUIElement) {
        let screen = app.windows.firstMatch.frame
        XCTAssertTrue(e.frame.minX >= 0 && e.frame.maxX <= screen.maxX, "\(e) tràn ngang: \(e.frame)")
    }

    func testXXXL() { largeText("XXXL") }
    func testLargestText() { largeText("AX5") }
}
