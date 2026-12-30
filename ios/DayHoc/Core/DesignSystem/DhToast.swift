import SwiftUI

/// Nút trên toast (vd. "Hoàn tác", Figma A08): chỉ hiện khi toast đang hiện đúng `text`, nên toast khác đè lên thì nút mất.
struct DhToastAction {
    let text: String
    let label: String
    let run: () -> Void
    /// Toast tự ẩn mà không bấm nút.
    var onExpire: () -> Void = {}
}

/// Thời gian toast có nút "Hoàn tác" (Figma A08).
let dhToastActionSeconds: Double = 5

/// Toast không có nút. UI test để lâu hơn: máy CI chậm có khi dò màn hình mất quá 2,5 giây.
private let toastSeconds: Double = UITestLaunch.mode == nil ? 2.5 : 6

/// Toast của DS ở đáy màn (Figma toast A08): nền mực, chữ sáng, tự ẩn sau 2,5 giây; có nút thì 5 giây.
/// `id`: đổi mỗi lần hiện toast mới (kể cả cùng chữ) để chạy lại đồng hồ; không có thì theo chữ.
struct DhToast: View {
    @Binding var text: String?
    var id: AnyHashable?
    var action: Binding<DhToastAction?> = .constant(nil)
    /// Màn tự đặt toast ngay trên thanh nút của nó thì dùng lề nhỏ.
    var bottomInset = TeachHubTokens.Dimens.toastBottomInset

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let text {
            let button = action.wrappedValue.flatMap { $0.text == text ? $0 : nil }
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                Text(text)
                    .font(.footnote.weight(.medium))
                if let button {
                    Button {
                        self.text = nil
                        action.wrappedValue = nil
                        button.run()
                    } label: {
                        Text(button.label)
                            .dhText(TeachHubTokens.Typo.buttonSmall)
                            .underline()
                            .frame(minWidth: TeachHubTokens.Dimens.touchTarget, minHeight: TeachHubTokens.Dimens.touchTarget)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .foregroundStyle(colors.onInverseSurface)
            .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
            // Có nút: vùng chạm của nút đã đủ cao.
            .padding(.vertical, button == nil ? TeachHubTokens.Dimens.spacingControl : 0)
            .background(colors.onSurface, in: Capsule())
            .padding(.bottom, bottomInset)
            .transition(.opacity)
            .task(id: id ?? AnyHashable(text)) {
                try? await Task.sleep(for: .seconds(button == nil ? toastSeconds : dhToastActionSeconds))
                guard !Task.isCancelled else { return }
                self.text = nil
                if action.wrappedValue?.text == text { action.wrappedValue = nil }
                button?.onExpire()
            }
        }
    }
}
