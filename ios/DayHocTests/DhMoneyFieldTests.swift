import SwiftUI
import Testing
import UIKit
@testable import DayHoc

@MainActor @Observable private final class Amount {
    var digits: String
    init(_ digits: String) { self.digits = digits }
    func set(_ text: String) {
        digits = amountInput(text, old: digits, max: 1_000_000_000)
    }
}

private struct Host: View {
    let amount: Amount
    var body: some View {
        // Vẽ chậm như máy CI: nhịp vẽ dài hơn khoảng cách hai phím.
        let _ = Thread.sleep(forTimeInterval: 0.005)
        DhMoneyField(label: nil, digits: { amount.digits }, onInput: { amount.set($0) })
    }
}

/// Ô thật trong cửa sổ: từng có lỗi gõ 123000 ra 12.300 hoặc 112.300 khi máy vẽ chậm hơn tay gõ.
@MainActor @Suite(.serialized) struct DhMoneyFieldTests {
    private func textField(in view: UIView) -> UITextField? {
        (view as? UITextField) ?? view.subviews.lazy.compactMap { textField(in: $0) }.first
    }

    private func turn(_ seconds: Double) { RunLoop.main.run(until: Date(timeIntervalSinceNow: seconds)) }

    private func open(_ amount: Amount, _ body: (UITextField) throws -> Void) throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: Host(amount: amount))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        turn(0.2)
        let field = try #require(textField(in: window))
        field.becomeFirstResponder()
        turn(0.1)
        try body(field)
    }

    /// Phím thật hỏi delegate trước; `insertText` và `deleteBackward` gọi bằng code thì không, như đọc chính tả.
    private func press(_ field: UITextField, _ key: String) {
        let at = caretOffset(field)
        if key.isEmpty, at == 0 { return }
        let range = key.isEmpty ? NSRange(location: at - 1, length: 1) : NSRange(location: at, length: 0)
        #expect(field.delegate?.textField?(field, shouldChangeCharactersIn: range, replacementString: key) == false)
    }

    private func caret(_ field: UITextField, _ offset: Int) {
        let at = field.position(from: field.beginningOfDocument, offset: offset)!
        field.selectedTextRange = field.textRange(from: at, to: at)
    }

    private func caretOffset(_ field: UITextField) -> Int { field.offset(from: field.beginningOfDocument, to: field.selectedTextRange!.start) }

    @Test(arguments: [0, 0.004, 0.016]) func everyKeyIsKeptAtAnyTypingSpeed(gap: Double) throws {
        let amount = Amount("500000")
        try open(amount) { field in
            for _ in 0..<12 { press(field, ""); if gap > 0 { turn(gap) } }
            #expect(amount.digits == "" && field.text == "")
            for key in "123000" {
                press(field, String(key))
                #expect(field.text == thousands(amount.digits), "dấu chấm phải có ngay, không chờ nhịp vẽ")
                if gap > 0 { turn(gap) }
            }
            #expect(amount.digits == "123000")
        }
    }

    @Test func editingInTheMiddleKeepsTheCaret() throws {
        let amount = Amount("1234567")
        try open(amount) { field in
            caret(field, 5) // 1.234|.567
            press(field, "9")
            #expect("\(field.text ?? "") \(caretOffset(field))" == "12.349.567 7")
            press(field, "")
            #expect("\(field.text ?? "") \(caretOffset(field))" == "1.234.567 6")
        }
    }

    @Test func backspaceAfterADotDeletesTheDigitBeforeIt() throws {
        let amount = Amount("123456")
        try open(amount) { field in
            caret(field, 4) // 123.|456
            press(field, "")
            #expect("\(amount.digits) \(field.text ?? "") \(caretOffset(field))" == "12456 12.456 3")
        }
    }

    @Test func refusedKeyLeavesTheNumberTheAppHolds() throws {
        let amount = Amount("1000000000")
        try open(amount) { field in
            press(field, "5")
            #expect(amount.digits == "1000000000" && field.text == "1.000.000.000")
        }
    }

    @Test func textChangedWithoutAskingIsStillFormatted() throws {
        let amount = Amount("1230")
        try open(amount) { field in
            field.insertText("0")
            #expect(amount.digits == "12300" && field.text == "12.300")
        }
    }

    @Test func numberChangedByTheAppIsShown() throws {
        let amount = Amount("500000")
        try open(amount) { field in
            amount.digits = "250000"
            turn(0.1)
            #expect(field.text == "250.000")
        }
    }
}
