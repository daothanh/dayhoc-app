import XCTest

/// Mở app khi mất mạng (D1), cùng ca với `OfflineStartTest` bên Android. Kịch bản `offline-start` (`UITestSupport.swift`): máy chủ giả
/// chỉ trả lời khi có mạng và chỉ nhận một lô điểm danh; `-uiTestKeepData` giữ dữ liệu trên máy qua lần tắt hẳn app.
@MainActor
final class OfflineStartUITests: XCTestCase {
    override func setUp() async throws { continueAfterFailure = false }

    /// D1-15: tắt hẳn app, mất mạng, mở lại, điểm danh buổi chưa mở lần nào; có mạng lại thì gửi đúng một lần.
    func testKilledThenOfflineAttendanceSyncsOnce() {
        saveThenKill()
        let app = open(offline: true)
        app.see("Đang ngoại tuyến")
        app.seePart("Cập nhật lúc")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Vai trò Giáo viên")).firstMatch.exists)
        // D1-17: không còn số nợ của lần có mạng.
        XCTAssertFalse(app.descendants(matching: .any)["today.overdue"].exists)

        app.press(app.buttons["Điểm danh"])
        app.press(app.buttons["Lưu điểm danh"])
        app.seePart("Chờ đồng bộ")

        postSignal("online")
        app.see("Có mặt 2/2")
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Chờ đồng bộ")).firstMatch.exists)
        app.gone("Đang ngoại tuyến")
        XCTAssertTrue(app.descendants(matching: .any)["today.overdue"].waitForExistence(timeout: 15), "Có mạng thì tải số nợ mới")
        // Mất rồi có mạng lần nữa: không còn gì để gửi, gửi lại thì máy chủ giả báo lỗi.
        postSignal("offline")
        app.see("Đang ngoại tuyến")
        postSignal("online")
        app.gone("Đang ngoại tuyến")
        app.see("Có mặt 2/2")
        XCTAssertFalse(app.staticTexts["Đồng bộ lỗi"].exists)
    }

    /// D1-17: mất mạng thì khóa dời, hủy và nói lý do; có mạng thì mở.
    func testOfflineLocksScheduleChanges() {
        let app = saved()
        postSignal("online")
        app.gone("Đang ngoại tuyến")
        openSheet(app)
        XCTAssertTrue(change(app, "Dời buổi").exists && change(app, "Hủy buổi").exists)
        XCTAssertFalse(app.staticTexts["Cần có mạng để dời, hủy hoặc tạo buổi bù."].exists)
        app.terminate()

        let next = open(offline: true)
        next.seePart("Cập nhật lúc")
        openSheet(next)
        next.see("Cần có mạng để dời, hủy hoặc tạo buổi bù.")
        XCTAssertFalse(change(next, "Dời buổi").exists || change(next, "Hủy buổi").exists, "Dời, hủy không còn là nút")
    }

    /// D1-16: người khác đăng nhập thì không vào được bằng dữ liệu của người trước.
    func testOtherUserCannotOpenSavedCopy() {
        saveThenKill()
        let app = open(offline: true, user: "u2")
        XCTAssertTrue(app.buttons["Thử lại"].waitForExistence(timeout: 20))
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Hóa 10")).firstMatch.exists)
        XCTAssertFalse(app.buttons["nav.0"].exists)
    }

    /// Phụ huynh chưa có bản lưu nào (Figma M23): vào được không gian, nói lý do và có Thử lại; có mạng thì tự tải, không phải bấm.
    func testParentOfflineShowsReasonThenRetries() {
        // Chưa đồng ý điều khoản nên danh sách con chưa về máy.
        let first = open(mode: "parent")
        first.see("Một bước nữa")
        first.terminate()

        let app = open(offline: true, mode: "parent-consented")
        app.see("Đang ngoại tuyến")
        app.see("Ngoại tuyến")
        app.press(app.buttons["Thử lại"])
        app.see("Đang ngoại tuyến")
        postSignal("online")
        app.see("Nguyễn Nam ▾")
        app.gone("Đang ngoại tuyến")
    }

    // MARK: - Tiện ích

    /// `attendance.userId` qua tham số khởi động: người đã đăng nhập trên máy.
    private func open(offline: Bool = false, mode: String = "attendance-note", user: String = "u1") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode, "-uiTestScenario", "offline-start", "-attendance.userId", user]
        if offline { app.launchArguments += ["-uiTestKeepData", "1", "-uiTestOffline", "1"] }
        app.launch()
        return app
    }

    /// Có mạng rồi mất mạng trong lúc mở: nút "Điểm danh" còn tức là danh sách học sinh đã lưu xong trên máy.
    private func saved() -> XCUIApplication {
        let app = open()
        XCTAssertTrue(app.descendants(matching: .any)["today.overdue"].waitForExistence(timeout: 30))
        for _ in 0..<5 {
            postSignal("offline")
            app.see("Đang ngoại tuyến")
            app.seePart("Cập nhật lúc")
            if app.buttons["Điểm danh"].exists { return app }
            postSignal("online")
            app.gone("Đang ngoại tuyến")
        }
        XCTFail("Danh sách học sinh chưa được lưu")
        return app
    }

    private func saveThenKill() { saved().terminate() }

    private func openSheet(_ app: XCUIApplication) {
        app.press(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Hóa 10")).firstMatch)
        app.seePart("Dời buổi")
    }

    /// Dòng bấm được; khi khóa thì chỉ còn chữ.
    private func change(_ app: XCUIApplication, _ title: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@ AND enabled == true", title)).firstMatch
    }
}
