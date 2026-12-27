import SwiftUI
import UIKit

/// Ô tiền: hiện "500.000", `onInput` nhận chữ vừa gõ hoặc dán. Ô luôn hiện đúng `digits` app đang giữ, kể cả khi model không nhận số vừa gõ.
struct DhMoneyField: View {
    let label: LocalizedStringKey?
    /// Đọc thẳng từ model, không phải bản chụp lúc vẽ: gõ nhanh hơn nhịp vẽ thì bản chụp là số cũ.
    let digits: () -> String
    var prompt: LocalizedStringResource?
    var helper: LocalizedStringKey?
    var error: LocalizedStringKey?
    var identifier: String?
    var invalid = false
    let onInput: (String) -> Void

    var body: some View {
        DhTextField(
            label: label, text: .constant(""), helper: helper, error: error, identifier: identifier, suffix: "đ", invalid: invalid,
            input: AnyView(
                MoneyInput(shown: thousands(digits()), digits: digits, prompt: prompt.map { String(localized: $0) }, onInput: onInput)
                    .accessibilityLabel(label.map { Text($0) } ?? Text(verbatim: ""))
            )
        )
    }
}

/// `TextField` chỉ chèn dấu chấm ở nhịp vẽ sau; máy vẽ chậm thì lần chèn đó đè lên phím vừa gõ, 123000 thành 12.300 hay 112.300.
/// Ở đây mỗi phím được định dạng xong ngay trong lượt nhận phím.
private struct MoneyInput: UIViewRepresentable {
    /// Chỉ để SwiftUI gọi `updateUIView` khi số đổi từ ngoài; giá trị hiện luôn lấy từ `digits`.
    let shown: String
    let digits: () -> String
    let prompt: String?
    let onInput: (String) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.isEnabled) private var isEnabled

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextField {
        let field = UITextField()
        field.delegate = context.coordinator
        field.keyboardType = .numberPad
        field.font = .preferredFont(forTextStyle: .body)
        field.adjustsFontForContentSizeCategory = true
        field.setContentHuggingPriority(.required, for: .vertical)
        field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        // Đọc chính tả, tự điền: có lúc đổi chữ mà không hỏi `shouldChangeCharactersIn`.
        field.addTarget(context.coordinator, action: #selector(Coordinator.changed), for: .editingChanged)
        return field
    }

    func updateUIView(_ field: UITextField, context: Context) {
        context.coordinator.input = self
        field.isEnabled = isEnabled
        field.textColor = UIColor(colors.onSurface)
        field.attributedPlaceholder = prompt.map { NSAttributedString(string: $0, attributes: [.foregroundColor: UIColor(colors.placeholder)]) }
        context.coordinator.sync(field)
    }

    @MainActor final class Coordinator: NSObject, UITextFieldDelegate {
        var input: MoneyInput

        init(_ input: MoneyInput) { self.input = input }

        func sync(_ field: UITextField) {
            let shown = thousands(input.digits())
            if field.text != shown { field.text = shown }
        }

        func textField(_ field: UITextField, shouldChangeCharactersIn range: NSRange, replacementString string: String) -> Bool {
            let old = (field.text ?? "") as NSString
            var range = range
            // Xóa lùi ngay sau dấu chấm: dấu chấm là của app, xóa chữ số trước nó.
            if string.isEmpty, range.length == 1, range.location > 0, old.substring(with: range) == "." { range.location -= 1; range.length = 2 }
            let after = old.substring(from: NSMaxRange(range)).filter(\.isNumber).count
            input.onInput(typedAmount(old.replacingCharacters(in: range, with: string), shown: old as String))
            sync(field)
            // Con trỏ giữ nguyên số chữ số đứng sau nó.
            var end = field.endOfDocument, left = after
            while left > 0, let before = field.position(from: end, offset: -1), let step = field.textRange(from: before, to: end) {
                if field.text(in: step) != "." { left -= 1 }
                end = before
            }
            field.selectedTextRange = field.textRange(from: end, to: end)
            return false
        }

        @objc func changed(_ field: UITextField) {
            let shown = thousands(input.digits())
            guard let text = field.text, text != shown else { return }
            input.onInput(typedAmount(text, shown: shown))
            sync(field)
        }
    }
}
