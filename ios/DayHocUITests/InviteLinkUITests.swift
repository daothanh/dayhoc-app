import XCTest

/// UI test hermetic link mời phụ huynh (P05c) và hỏi trước khi bỏ nội dung chưa lưu, cùng ca với `InviteLinkFlowTest` bên Android.
/// `-uiTestMode invite`, dữ liệu ở `UITestInvites.swift`. Mã trong link là mã giả.
final class InviteLinkUITests: XCTestCase {
    private let link = "https://dayhoc.app/i/#t=UITEST-ma-gia-khong-dung-duoc"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testD118LinkBeforeLoginThenConnectShowsChild() {
        let app = launch("login")
        let email = app.textFields["login.email"]
        XCTAssertTrue(email.waitForExistence(timeout: 20))
        // Link thật của hệ thống, app mở nguội.
        app.open(URL(string: link)!)
        XCTAssertTrue(contains(app, "Đăng nhập để xem lời mời"))
        tap(app, email)
        email.typeText("ph@example.com")
        tap(app, app.buttons["login.sendOtp"])
        let otp = app.textFields["otp.code"]
        XCTAssertTrue(otp.waitForExistence(timeout: 15))
        otp.tap()
        otp.typeText("123456")

        see(app, "Cô Minh Hạnh")
        see(app, "mời anh/chị theo dõi việc học của Nam.")
        XCTAssertTrue(contains(app, "16/11/2099"))
        XCTAssertTrue(contains(app, "ph@example.com"))
        connect(app)
        see(app, "Nguyễn Nam ▾")
        gone(app.staticTexts["Lời mời từ"])
    }

    func testD119TeacherFormKeptUntilConnected() {
        let app = launch("lost")
        openClassForm(app)
        openLink()
        see(app, "Cô Minh Hạnh")
        // Ở lại: về form, chưa nhận.
        connect(app)
        see(app, "Bỏ thay đổi?")
        app.buttons["invite.discard.stay"].tap()
        gone(app.staticTexts["Lời mời từ"])
        XCTAssertEqual(className(app).value as? String, "Hóa 10 nâng cao")

        // Chọn bỏ mà mất phản hồi: chưa bỏ gì. Gửi lại cùng khóa thì vào (khác khóa máy chủ giả trả 410).
        openLink()
        connect(app)
        see(app, "Bỏ thay đổi?")
        app.buttons["invite.discard.confirm"].tap()
        XCTAssertTrue(contains(app, "Chưa rõ đã kết nối chưa"))
        connect(app)
        see(app, "Nguyễn Nam ▾")
        XCTAssertFalse(className(app).exists)
    }

    func testD120ExpiredLinkAddsNoRole() {
        let app = launch("expired")
        waitTeacher(app)
        openLink()
        see(app, "Link mời không dùng được")
        XCTAssertTrue(contains(app, "Nhờ giáo viên gửi link mới"))
        app.buttons["Đóng"].firstMatch.tap()
        gone(app.staticTexts["Link mời không dùng được"])
        waitTeacher(app)
    }

    func testD129D137DeclineConsentKeepsRoleAcceptConnects() {
        let app = launch("consent")
        waitTeacher(app)
        openLink()
        connect(app)
        let accept = app.buttons["parent.consent.accept"]
        XCTAssertTrue(accept.waitForExistence(timeout: 10))
        XCTAssertFalse(accept.isEnabled)
        app.buttons["Quay lại"].firstMatch.tap()
        see(app, "Lời mời từ")
        XCTAssertFalse(app.staticTexts["Chưa kết nối được. Thử lại."].exists)
        connect(app)
        XCTAssertTrue(accept.waitForExistence(timeout: 10))
        tap(app, app.descendants(matching: .any)["parent.consent.check"].firstMatch)
        tap(app, accept)
        see(app, "Nguyễn Nam ▾")
    }

    func testOfflinePreviewKeepsInviteAndRetries() {
        let app = launch("offline")
        waitTeacher(app)
        openLink()
        see(app, "Chưa mở được lời mời")
        app.buttons["Thử lại"].firstMatch.tap()
        see(app, "Cô Minh Hạnh")
        app.buttons["invite.later"].tap()
        gone(app.staticTexts["Cô Minh Hạnh"])
        waitTeacher(app)
    }

    func testPastedLinkInParentSpaceGoesThroughTheCard() {
        let app = launch("parent")
        see(app, "Chưa kết nối với lớp nào")
        app.buttons["Dán link hoặc nhập mã mời"].tap()
        let input = app.textFields["parent.invite.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap()
        input.typeText(link)
        app.buttons["parent.invite.continue"].tap()
        see(app, "Cô Minh Hạnh")
        gone(input)
        connect(app)
        see(app, "Nguyễn Nam ▾")
    }

    func testUnknownAccountLocksConnectUntilRetried() {
        let app = launch("account")
        waitTeacher(app)
        openLink()
        XCTAssertTrue(contains(app, "Chưa tải được tài khoản"))
        XCTAssertFalse(app.buttons["invite.connect"].isEnabled)
        let email = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "ph@example.com")).firstMatch
        for _ in 0..<10 where !email.waitForExistence(timeout: 1) {
            let retry = app.buttons["Thử lại"].firstMatch
            if retry.exists { retry.tap() }
        }
        connect(app)
        see(app, "Nguyễn Nam ▾")
    }

    func testNewInviteReloadsTheAccountByItself() {
        let app = launch("account-start")
        waitTeacher(app)
        openLink()
        XCTAssertTrue(contains(app, "ph@example.com"))
        XCTAssertTrue(enabled(app.buttons["invite.connect"]))
    }

    func testFormBelowStillSendingMakesConnectWait() {
        let app = launch("saving")
        tap(app, app.buttons["role.centerOwner"])
        let name = app.textFields.element(boundBy: 0), count = app.textFields.element(boundBy: 1)
        tap(app, name)
        name.typeText("Trung tâm giả")
        tap(app, count)
        count.typeText("3")
        tap(app, app.buttons["Gửi đăng ký"])
        openLink()
        see(app, "Cô Minh Hạnh")
        XCTAssertTrue(contains(app, "Chờ lưu xong…"))
        XCTAssertFalse(app.buttons["invite.connect"].isEnabled)
        postSignal("release")
        XCTAssertTrue(enabled(app.buttons["invite.connect"]))
        app.buttons["invite.connect"].tap()
        see(app, "Nguyễn Nam ▾")
    }

    /// Push mở màn Thông báo phủ lên form: form không còn trên màn hình nhưng vẫn mất nếu nhận lời mời.
    func testFormCoveredByNotificationsStillAsks() {
        let app = launch()
        openClassForm(app)
        tapPush()
        see(app, "Thông báo")
        openLink()
        connect(app)
        see(app, "Bỏ thay đổi?")
        app.buttons["invite.discard.stay"].tap()
        gone(app.staticTexts["Lời mời từ"])
        app.buttons["Quay lại"].firstMatch.tap()
        gone(app.staticTexts["Thông báo"])
        XCTAssertEqual(className(app).value as? String, "Hóa 10 nâng cao")
    }

    /// Chỉ có ở iOS: Thông báo là cửa sổ riêng, hết phiên phải đóng nó và trả bàn phím cho màn Đăng nhập.
    func testExpiredSessionClosesNotificationsAndLoginAcceptsTyping() {
        let app = launch()
        waitTeacher(app)
        tapPush()
        see(app, "Thông báo")
        postSignal("expire")
        // Lần tải tiếp theo của màn Thông báo nhận 401.
        tapPush()
        let email = app.textFields["login.email"]
        XCTAssertTrue(email.waitForExistence(timeout: 15))
        gone(app.staticTexts["Thông báo"])
        tap(app, email)
        email.typeText("ph@example.com")
        let typed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", "ph@example.com"), object: email)
        XCTAssertEqual(XCTWaiter().wait(for: [typed], timeout: 10), .completed)
    }

    /// Chỉ có ở iOS: trước đây chạm push làm SwiftUI đóng sheet Ghi khoản thu, mất số đã gõ.
    func testPushKeepsTheOpenRecordPaymentSheet() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "fees-debts"]
        app.launch()
        tap(app, app.buttons["nav.3"])
        app.buttons["Công nợ"].tap()
        tap(app, app.staticTexts["Học viên Một"])
        tap(app, app.buttons["debt.record.i1"])
        let amount = app.textFields["record.amount"]
        tap(app, app.buttons["Một phần"])
        XCTAssertTrue(enabled(amount))
        tap(app, amount)
        amount.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 12) + "123000")
        // Máy chậm nhận phím trễ: chờ ô đủ số rồi mới gửi thông báo.
        let typed = expectation(for: NSPredicate { field, _ in ((field as? XCUIElement)?.value as? String)?.filter(\.isNumber) == "123000" }, evaluatedWith: amount)
        wait(for: [typed], timeout: 10)
        tapPush()
        see(app, "Thông báo")
        XCTAssertFalse(amount.isHittable)
        app.buttons["Quay lại"].firstMatch.tap()
        gone(app.staticTexts["Thông báo"])
        XCTAssertTrue(amount.waitForExistence(timeout: 5))
        XCTAssertEqual((amount.value as? String)?.filter(\.isNumber), "123000", "Số đang nhập phải còn")
    }

    // MARK: - Tiện ích

    private func launch(_ scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "invite"] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launch()
        return app
    }

    /// Link tới lúc app đang mở; xem `UITestSignals`.
    private func openLink() { postSignal("link") }

    private func tapPush() { postSignal("push") }

    private func waitTeacher(_ app: XCUIApplication) { XCTAssertTrue(app.buttons["nav.3"].waitForExistence(timeout: 20)) }

    private func openClassForm(_ app: XCUIApplication) {
        waitTeacher(app)
        app.buttons["nav.2"].tap()
        tap(app, app.buttons["Tạo lớp"].firstMatch)
        tap(app, className(app))
        className(app).typeText("Hóa 10 nâng cao")
    }

    private func className(_ app: XCUIApplication) -> XCUIElement { app.textFields["classForm.name"] }

    private func connect(_ app: XCUIApplication) {
        let button = app.buttons["invite.connect"]
        XCTAssertTrue(button.waitForExistence(timeout: 10))
        XCTAssertTrue(enabled(button))
        button.tap()
    }

    private func enabled(_ element: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == true AND enabled == true"), object: element)], timeout: timeout) == .completed
    }

    private func tap(_ app: XCUIApplication, _ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 20), "\(element)")
        for _ in 0..<5 where !element.isHittable { app.swipeUp() }
        var last = CGRect.null
        for _ in 0..<20 where element.frame != last {
            last = element.frame
            Thread.sleep(forTimeInterval: 0.2)
        }
        element.tap()
    }

    private func see(_ app: XCUIApplication, _ text: String) {
        let hit = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == true"), object: app.descendants(matching: .any)[text].firstMatch)
        XCTAssertEqual(XCTWaiter().wait(for: [hit], timeout: 15), .completed, "Phải thấy: \(text)")
    }

    private func contains(_ app: XCUIApplication, _ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch.waitForExistence(timeout: 15)
    }

    private func gone(_ element: XCUIElement) {
        XCTAssertTrue(element.waitForNonExistence(timeout: 10), "\(element)")
    }
}
