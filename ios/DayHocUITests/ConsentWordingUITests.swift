import Vision
import XCTest

/// Câu đồng ý và nhãn "Lý do cá nhân" trên màn thật, cùng ca với `ConsentWordingTest` và `AttendanceNoteFlowsTest` bên Android.
@MainActor
final class ConsentWordingUITests: XCTestCase {
    private static let ax5 = "UICTContentSizeCategoryAccessibilityXXXL"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testConsentReadableAndAcceptable() throws { try consent("UICTContentSizeCategoryL") }
    func testConsentReadableAndAcceptableAtAX5() throws { try consent(Self.ax5) }

    private func consent(_ size: String) throws {
        let app = launch("parent", size)
        let accept = app.buttons["parent.consent.accept"]
        XCTAssertTrue(accept.waitForExistence(timeout: 20))
        let check = app.descendants(matching: .any)["parent.consent.check"].firstMatch
        XCTAssertFalse(check.isSelected, "Ô không được tick sẵn")
        XCTAssertFalse(accept.isEnabled)
        XCTAssertEqual(check.label, "Tôi là cha mẹ hoặc người giám hộ và đồng ý cho xử lý dữ liệu cá nhân của tôi và con như trong phần chi tiết.")
        shot(app, "dong-y-\(size)")

        app.pressAboveBar(app.buttons["Xem chi tiết"], bar: accept)
        app.seePart("Dữ liệu được lưu tại Singapore")
        app.seePart("hello@dayhoc.app")
        shot(app, "chi-tiet-\(size)")
        let version = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Phiên bản điều khoản'")).firstMatch
        let bottom = app.windows.firstMatch.frame.maxY
        // Kéo tới khi hết cuộn: khung trợ năng của dòng cuối có thể bị xén theo vùng nhìn thấy.
        var last = CGRect.null
        for _ in 0..<15 where version.frame != last {
            last = version.frame
            app.swipeUp()
        }
        XCTAssertTrue(version.isHittable && version.frame.maxY <= bottom, "Phải cuộn tới hết tấm chi tiết")
        shot(app, "chi-tiet-cuoi-\(size)")
        try assertDrawn("Phiên bản điều khoản: 2026-12-01", in: version)
        app.buttons["Đóng"].firstMatch.tap()
        XCTAssertTrue(version.waitForNonExistence(timeout: 10))

        XCTAssertFalse(accept.isEnabled, "Xem chi tiết không được tự tick")
        app.pressAboveBar(check, bar: accept)
        XCTAssertTrue(accept.waitUntil("enabled == true"))
        XCTAssertTrue(accept.isHittable)
        shot(app, "dong-y-da-tick-\(size)")
        accept.tap()
        XCTAssertTrue(app.buttons["parent.child.header"].waitForExistence(timeout: 10))
    }

    /// Chữ to hơn mặc định một nấc (khoảng 115%).
    func testAbsenceReasonAt115() throws { try absence("UICTContentSizeCategoryXL") }
    func testAbsenceReasonAtAX5() throws { try absence(Self.ax5) }

    private func absence(_ size: String) throws {
        let app = launch("parent-consented", size)
        app.press(app.buttons["parent.absence.report"])
        let send = app.buttons["absence.send"], reason = app.buttons["Lý do cá nhân"]
        XCTAssertTrue(reason.waitForExistence(timeout: 10))
        app.pressAboveBar(reason, bar: send)
        XCTAssertTrue(send.waitUntil("enabled == true"))
        shot(app, "bao-vang-\(size)")
        try assertDrawn("Lý do cá nhân", in: reason)
        send.tap()
        app.press(app.buttons["Về trang của con"])
        app.seePart(" · Lý do cá nhân")
        shot(app, "tab-con-\(size)")
    }

    func testParentReasonAndNoteInAttendance() throws { try attendance("UICTContentSizeCategoryL") }
    func testParentReasonAndNoteInAttendanceAtAX5() throws { try attendance(Self.ax5) }

    private func attendance(_ size: String) throws {
        let app = launch("attendance-note", size, scenario: "parent-reported")
        app.press(app.buttons["Điểm danh"].firstMatch)
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Nguyễn Văn An'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        XCTAssertTrue(row.label.contains("PH đã báo vắng trước · Lý do cá nhân"), row.label)
        XCTAssertTrue(row.label.contains("Sẽ học bù thứ Bảy"), row.label)
        if size == Self.ax5 { app.swipeUp() }
        shot(app, "diem-danh-\(size)")
        try assertDrawn("Lý do cá nhân", in: row)
        // Ghi chú giữ một dòng (Figma A28): chữ lớn nhất thì chỉ thấy phần đầu.
        try assertDrawn(size == Self.ax5 ? "Sẽ học" : "Sẽ học bù thứ Bảy", in: row)
    }

    // MARK: - Tiện ích

    private func launch(_ mode: String, _ size: String, scenario: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", mode, "-UIPreferredContentSizeCategoryName", size] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launch()
        return app
    }

    /// Nhãn trợ năng luôn đủ chữ dù hình bị cắt "…", nên đọc chữ từ ảnh chụp.
    private func assertDrawn(_ text: String, in element: XCUIElement) throws {
        let request = VNRecognizeTextRequest()
        request.recognitionLanguages = ["vi-VT"]
        try VNImageRequestHandler(cgImage: XCTUnwrap(element.screenshot().image.cgImage)).perform([request])
        let drawn = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: " ")
        let plain = { (s: String) in s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "vi")).filter { $0.isLetter || $0.isNumber } }
        XCTAssertTrue(plain(drawn).contains(plain(text)), "Hình phải đủ chữ \(text), đọc được: \(drawn)")
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }
}
