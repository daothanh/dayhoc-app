import XCTest

/// UI test [T06] → Mời phụ huynh cả lớp → chia sẻ → rời màn, cùng ca với `InviteAllFlowTest` bên Android.
/// `-uiTestMode students`, scenario `invites*` (xem `UITestStudents.swift`).
final class InviteAllUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// D2-03, D2-45: một người lỗi thì chỉ tạo lại người đó; còn link chưa chia sẻ thì hỏi khi rời màn.
    func testOneFailsRetryThatOneThenLeavingAsks() {
        let app = open("invites-fail")
        app.see("SẼ TẠO LINK (5)")
        app.see("ĐÃ MỜI, CHƯA KÍCH HOẠT (1)")
        app.see("CHƯA CÓ PHỤ HUYNH (1)")
        app.press(app.buttons["Tạo 5 link mời"])
        app.see("ĐÃ CHIA SẺ 0/4 LINK")
        app.see("Chưa tạo được link")
        app.press(app.buttons["Tạo lại link cho phụ huynh Đỗ Hà"])
        app.see("ĐÃ CHIA SẺ 0/5 LINK")

        // Đóng bảng bằng ✕: chưa tính là đã chia sẻ.
        let title = "Gửi link cho Lê Thị Mẫu · Mẹ của Lê Chi"
        app.press(app.buttons["Chia sẻ link cho phụ huynh Lê Chi"])
        app.see(title)
        app.press(app.buttons["Đóng"])
        app.gone(title)
        app.see("ĐÃ CHIA SẺ 0/5 LINK")

        app.press(app.buttons["Chia sẻ link cho phụ huynh Lê Chi"])
        app.see(title)
        app.press(app.buttons["Sao chép"])
        app.see("ĐÃ CHIA SẺ 1/5 LINK")
        app.see("Dán gửi trước khi sao chép link khác.")

        // Vuốt từ mép không được bỏ qua câu hỏi: link chỉ lấy được một lần.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.6)).press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.6)))
        app.see("ĐÃ CHIA SẺ 1/5 LINK")

        app.press(app.buttons["Xong"])
        app.see("Còn 4 link chưa chia sẻ")
        app.seePart("Nguyễn Nam, Vũ Giang và 2 em khác")
        app.press(app.buttons["Ở lại"])
        app.gone("Còn 4 link chưa chia sẻ")
        app.press(app.buttons["Quay lại"])
        app.press(app.buttons["Rời màn"])
        XCTAssertTrue(app.buttons["classDetail.inviteAll"].waitForExistence(timeout: 15))
    }

    /// Android mở bảng chọn app rồi tính là đã chia sẻ; iOS biết hủy hay không nên dùng "Sao chép" để kết thúc.
    func testEverythingSharedLeavesWithoutAsking() {
        let app = open("invites-one")
        app.press(app.buttons["Tạo 1 link mời"])
        app.press(app.buttons["Chia sẻ link cho phụ huynh Lê Chi"])
        app.press(app.buttons["Sao chép"])
        app.see("Đã chia sẻ hết link")
        app.see("Đã sao chép")
        app.press(app.buttons["Xong"])
        XCTAssertTrue(app.buttons["classDetail.inviteAll"].waitForExistence(timeout: 15))
    }

    /// Mất mạng: không tạo được, link đã có vẫn chia sẻ được.
    func testOfflineCannotCreateButCanShare() {
        let app = open("invites")
        app.see("SẼ TẠO LINK (5)")
        app.press(app.buttons["Tạo link mới cho phụ huynh Trần Bình"])
        app.see("ĐÃ CHIA SẺ 0/1 LINK")
        postSignal("offline")
        app.see("Cần có mạng để tạo link.")
        XCTAssertTrue(app.buttons["Tạo 5 link mời"].waitUntil("enabled == false"))
        app.press(app.buttons["Chia sẻ link cho phụ huynh Trần Bình"])
        app.press(app.buttons["Sao chép"])
        app.see("Đã chia sẻ hết link")
    }

    /// Đang tạo mà bấm Quay lại: dừng, link vừa tạo xong vẫn chia sẻ được.
    func testBackWhileCreatingStops() {
        let app = open("invites-held")
        app.press(app.buttons["inviteAll.create"])
        app.see("ĐÃ TẠO 0/5 LINK")
        app.press(app.buttons["Quay lại"])
        postSignal("release")
        app.see("ĐÃ CHIA SẺ 0/1 LINK")
        app.see("Chưa tạo")
    }

    func testReadOnlyClassHidesEntry() {
        let app = XCUIApplication.openStudents("invites-readonly")
        app.see("Tất cả 8")
        XCTAssertFalse(app.buttons["classDetail.inviteAll"].exists)
    }

    private func open(_ scenario: String) -> XCUIApplication {
        let app = XCUIApplication.openStudents(scenario)
        app.press(app.buttons["classDetail.inviteAll"])
        XCTAssertTrue(app.buttons["inviteAll.create"].waitForExistence(timeout: 15))
        return app
    }
}
