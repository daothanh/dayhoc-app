import SwiftUI

/// Hàng 6 ô mã (Figma B02): một ô nhập trong suốt phủ lên hàng ô để nhận gõ và dán mã, còn các ô chỉ vẽ ký tự.
/// VoiceOver đọc cả hàng là một ô nhập "Mã 6 số". Đủ số thì làm gì do màn quyết định.
struct DhOtpField: View {
    @Binding var code: String
    var length = 6
    let locked: Bool
    let error: Bool
    let enabled: Bool

    @FocusState private var focused: Bool

    var body: some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            ForEach(0..<length, id: \.self) { index in
                DhOtpCell(char: index < code.count ? Array(code)[index] : nil, state: state(at: index))
            }
        }
        .accessibilityHidden(true)
        .frame(maxWidth: .infinity)
        .background {
            TextField("otp.fieldLabel", text: $code, prompt: Text(verbatim: ""))
                .keyboardType(.numberPad)
                .textContentType(.oneTimeCode)
                .focused($focused)
                .foregroundStyle(.clear)
                .tint(.clear)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .disabled(!enabled)
                .opacity(0.02)
                .accessibilityLabel(Text("otp.fieldLabel"))
                .accessibilityIdentifier("otp.code")
        }
        // Figma B02: ô đầu ở trạng thái Focus kèm con trỏ, nên xin focus và mở bàn phím ngay khi nhập được.
        .onChange(of: enabled, initial: true) { _, on in if on { focused = true } }
    }

    private func state(at index: Int) -> DhOtpCellState {
        if locked { return .locked }
        if error { return .error }
        if index < code.count { return .filled }
        return focused && index == code.count ? .focus : .empty
    }
}
