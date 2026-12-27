import SwiftUI

/// Ô tiền: hiện "500.000", `onInput` nhận chữ vừa gõ hoặc dán. Ô luôn hiện đúng `digits` app đang giữ: `TextField` nối thẳng vào
/// model giữ nguyên chữ vừa gõ khi model không nhận số đó, người dùng thấy một số mà app gửi số khác.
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

    /// Chữ vừa gõ mà model không nhận, hiện đúng một nhịp vẽ rồi trả về số cũ: `TextField` chỉ vẽ lại khi giá trị có đổi.
    // shortcut: xóa riêng dấu chấm có thể còn hiện "5000" tới lần sửa sau (số app giữ vẫn đúng), dùng UITextField khi cần hiện lại chắc chắn.
    @State private var refused: String?

    /// Lần gõ vừa xử lý. `TextField` có lúc báo cùng một chữ hai lần; hiểu lại "300.00" khi ô đã thành "30.000" thì ra 300.
    @State private var last: (text: String, digits: String, refused: Bool)?

    private var shown: String { refused ?? thousands(digits()) }

    var body: some View {
        DhTextField(
            label: label, text: Binding(get: { shown }, set: { type($0) }), prompt: prompt, helper: helper, error: error, identifier: identifier,
            suffix: "đ", invalid: invalid
        )
        .keyboardType(.numberPad)
        .onChange(of: refused) { refused = nil }
    }

    private func type(_ text: String) {
        let before = digits()
        guard text != shown else { return }
        if let last, last.text == text, last.digits == before {
            if last.refused { refused = text }
            return
        }
        onInput(typedAmount(text, shown: shown))
        let now = digits()
        refused = now == before ? text : nil
        last = (text, now, now == before)
    }
}
