import XCTest

/// UI test hermetic cho "Hoàn tác" 5 giây sau khi lưu điểm danh trên máy (#17, Figma A08), cùng ca với
/// `AttendanceUndoFlowsTest` bên Android. Mode `attendance-offline`: gửi lô luôn mất mạng nên lô nằm lại outbox.
/// Ca "lô đã gửi trước khi bấm" kiểm ở `AttendanceSyncEngineTests` (máy chủ giả không gửi được lô ở mode này).
@MainActor
final class AttendanceUndoUITests: XCTestCase {
    private static let savedLocal = "Đã lưu trên máy · sẽ đồng bộ khi có mạng"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Đánh An "Vắng KP", ghi chú cho Bình, lưu (mất mạng) → toast có "Hoàn tác" → bấm → T04 mở lại với giá trị đã nhập.
    func testUndoReopensAttendanceWithEnteredValues() {
        let app = saveOffline()
        app.buttons["Hoàn tác"].tap()

        XCTAssertTrue(saveButton(app).waitForExistence(timeout: 10), "Hoàn tác phải mở lại màn điểm danh")
        let an = row(app, "Nguyễn Văn An")
        XCTAssertTrue(an.label.contains("Vắng KP"), "Trạng thái đã nhập phải còn: \(an.label)")
        let binh = row(app, "Trần Thị Bình")
        XCTAssertTrue(binh.label.contains("Đến muộn"), "Ghi chú đã nhập phải còn: \(binh.label)")
        XCTAssertTrue(binh.label.contains("Vừa đổi"), "Giá trị là thay đổi chưa lưu: \(binh.label)")
    }

    /// Không bấm: sau 5 giây toast và nút "Hoàn tác" biến mất, lô vẫn chờ gửi (thẻ buổi "Chờ đồng bộ").
    func testUndoDisappearsAfterFiveSeconds() {
        let app = saveOffline()
        XCTAssertTrue(app.buttons["Hoàn tác"].waitForNonExistence(timeout: 8), "Nút Hoàn tác phải tự ẩn sau 5 giây")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Chờ đồng bộ")).firstMatch.exists)
    }

    /// Bấm "Hoàn tác" mà mở lại T04 không tải được: không bỏ lô, về Hôm nay buổi vẫn "Chờ đồng bộ".
    func testUndoWithFailedLoadKeepsBatchQueued() {
        let app = saveOffline(mode: "attendance-undo-loadfail")
        app.buttons["Hoàn tác"].tap()

        let failed = app.staticTexts["Không tải được danh sách học sinh. Kiểm tra mạng rồi thử lại."]
        XCTAssertTrue(failed.waitForExistence(timeout: 15), "Mở lại T04 phải báo tải lỗi")
        app.buttons["Quay lại"].tap()
        let pending = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Chờ đồng bộ")).firstMatch
        XCTAssertTrue(pending.waitForExistence(timeout: 10), "Lô phải còn trong outbox (thẻ buổi Chờ đồng bộ)")
    }

    // MARK: - Tiện ích

    private func saveOffline(mode: String = "attendance-offline") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode]
        app.launch()
        let attend = app.buttons["Điểm danh"]
        XCTAssertTrue(attend.waitForExistence(timeout: 20), "Không thấy buổi đang dạy trên Hôm nay")
        attend.tap()
        XCTAssertTrue(app.buttons["Lưu điểm danh"].waitForExistence(timeout: 10), "Không mở được màn điểm danh")

        row(app, "Nguyễn Văn An").tap()
        let absent = app.buttons["Vắng KP"]
        XCTAssertTrue(absent.waitForExistence(timeout: 5))
        absent.tap()
        row(app, "Trần Thị Bình").tap()
        let field = app.descendants(matching: .any)["attendance.note"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("Đến muộn")
        saveButton(app).tap()

        let toast = app.staticTexts[Self.savedLocal]
        XCTAssertTrue(toast.waitForExistence(timeout: 10), "Lưu mất mạng phải báo đã lưu trên máy")
        XCTAssertTrue(app.buttons["Hoàn tác"].exists, "Toast lưu trên máy phải có nút Hoàn tác")
        return app
    }

    /// Nút lưu: nhãn đổi theo trạng thái ("Lưu · báo 1 phụ huynh" khi có học sinh vắng).
    private func saveButton(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Lưu")).firstMatch
    }

    /// Hàng học sinh: nút có nhãn bắt đầu bằng tên (nhãn gộp tên, dòng phụ, chip).
    private func row(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        let e = app.buttons.matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", name, "\(name),")).firstMatch
        XCTAssertTrue(e.waitForExistence(timeout: 10), "Không thấy hàng \(name)")
        return e
    }
}
