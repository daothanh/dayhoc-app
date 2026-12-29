import XCTest

/// Tín hiệu Darwin tới app đang chạy; xem `UITestSignals`.
func postSignal(_ name: String) {
    CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(), CFNotificationName("vn.dayhoc.uitest.\(name)" as CFString), nil, nil, true)
}

extension XCUIElement {
    func waitUntil(_ format: String, _ args: any CVarArg..., timeout: TimeInterval = 15) -> Bool {
        let ready = NSCompoundPredicate(andPredicateWithSubpredicates: [NSPredicate(format: "exists == true"), withVaList(args) { NSPredicate(format: format, arguments: $0) }])
        return XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: ready, object: self)], timeout: timeout) == .completed
    }

    /// Gõ khi ô đã nhận bàn phím: máy CI chậm mở bàn phím trễ, gõ sớm thì XCTest báo lỗi. Chạm trượt thì chạm lại một lần.
    func enter(_ text: String) {
        if !waitUntil("hasKeyboardFocus == true", timeout: 5) {
            tap()
            XCTAssertTrue(waitUntil("hasKeyboardFocus == true"), "Ô phải nhận bàn phím: \(self)")
        }
        typeText(text)
    }
}

extension XCUIApplication {
    /// Mode `students`, đang ở chi tiết lớp Toán 9A.
    static func openStudents(_ scenario: String?) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTestMode", "students"] + (scenario.map { ["-uiTestScenario", $0] } ?? [])
        app.launchEnvironment["TZ"] = "UTC"
        app.launch()
        XCTAssertTrue(app.buttons["nav.2"].waitForExistence(timeout: 30))
        app.buttons["nav.2"].tap()
        app.press(app.staticTexts["Toán 9A"])
        return app
    }

    /// Chờ bấm được và đứng yên rồi mới chạm; nằm dưới màn thì cuộn tới.
    func press(_ element: XCUIElement) {
        XCTAssertTrue(element.waitUntil("enabled == true"), "\(element)")
        reveal(element)
        element.tap()
    }

    func reveal(_ element: XCUIElement) {
        for i in 0..<10 {
            settle(element)
            if element.isHittable, !underTabBar(element) { return }
            // Kéo ở nửa trên màn: nửa dưới có thể là bàn phím.
            let (high, low) = (coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2)), coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.48)))
            if i < 4 { low.press(forDuration: 0.05, thenDragTo: high) } else { high.press(forDuration: 0.05, thenDragTo: low) }
        }
        settle(element)
    }

    /// Kéo tới khi phần tử nằm trên thanh nút đứng yên ở đáy: chữ lớn thì thanh che nửa dưới màn mà phần tử sau nó vẫn báo `isHittable`.
    func reveal(_ element: XCUIElement, above bar: XCUIElement) {
        for _ in 0..<12 {
            settle(element)
            if element.isHittable, element.frame.midY < bar.frame.minY - 12 { return }
            coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6)).press(forDuration: 0.05, thenDragTo: coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4)))
        }
        XCTFail("Phải cuộn tới được \(element)")
    }

    func pressAboveBar(_ element: XCUIElement, bar: XCUIElement) {
        XCTAssertTrue(element.waitUntil("enabled == true"), "\(element)")
        reveal(element, above: bar)
        element.tap()
    }

    private func settle(_ element: XCUIElement) {
        var last = CGRect.null
        for _ in 0..<20 where element.frame != last {
            last = element.frame
            Thread.sleep(forTimeInterval: 0.2)
        }
    }

    /// Nội dung cuộn nằm sau thanh tab vẫn báo `isHittable`, chạm vào thì trúng tab.
    private func underTabBar(_ element: XCUIElement) -> Bool {
        let tab = buttons["nav.0"]
        guard tab.exists, tab.isHittable, !element.identifier.hasPrefix("nav.") else { return false }
        return element.frame.midY > tab.frame.minY
    }

    func replaceText(_ field: XCUIElement, _ text: String) {
        XCTAssertTrue(field.waitUntil("enabled == true"), "\(field)")
        reveal(field)
        // Chạm cuối ô để con trỏ ở sau chữ cũ.
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5)).tap()
        field.enter(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 40) + text)
    }

    func hasValue(_ field: XCUIElement, _ value: String) { XCTAssertTrue(field.waitUntil("value == %@", value), "Ô phải là \(value): \(field)") }

    func see(_ text: String, part: Bool = false) {
        let query = descendants(matching: .any).matching(NSPredicate(format: part ? "label CONTAINS %@" : "label == %@", text))
        XCTAssertTrue(query.firstMatch.waitForExistence(timeout: 15), "Phải thấy: \(text)")
    }

    func seePart(_ text: String) { see(text, part: true) }

    func gone(_ text: String) {
        XCTAssertTrue(descendants(matching: .any).matching(NSPredicate(format: "label == %@", text)).firstMatch.waitForNonExistence(timeout: 15), "Phải hết: \(text)")
    }
}
