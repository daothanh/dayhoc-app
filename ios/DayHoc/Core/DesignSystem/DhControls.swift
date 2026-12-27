import SwiftUI

/// Công tắc của DS (Figma Toggle): bật = rãnh lime, núm mực; tắt = rãnh surface viền outline, núm mực.
/// Cả nhãn lẫn công tắc là một phần tử VoiceOver có trait công tắc (đọc tên, phụ đề, trạng thái một lần).
/// Kích thước công tắc chưa có token nên khai tại đây. Khóa (`.disabled`): công tắc mờ như Switch Material bên Android.
struct DhSwitchStyle: ToggleStyle {
    let colors: DhColors
    /// Đang đổi: vòng xoay thay công tắc.
    var busy = false

    func makeBody(configuration: Configuration) -> some View {
        DhSwitchBody(configuration: configuration, colors: colors, busy: busy)
    }
}

private struct DhSwitchBody: View {
    let configuration: ToggleStyleConfiguration
    let colors: DhColors
    let busy: Bool

    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        HStack {
            configuration.label
            Spacer(minLength: TeachHubTokens.Dimens.spacingContent)
            if busy { DhSpinner().frame(width: 44, height: 26) } else { capsule }
        }
        .contentShape(Rectangle())
        .onTapGesture { if isEnabled { configuration.isOn.toggle() } }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isToggle)
        .accessibilityValue(configuration.isOn ? Text("switch.on") : Text("switch.off"))
        .accessibilityAction { if isEnabled { configuration.isOn.toggle() } }
    }

    private var capsule: some View {
        Capsule()
            .fill(configuration.isOn ? colors.primary : colors.surface)
            .overlay(Capsule().stroke(configuration.isOn ? colors.primary : colors.outline, lineWidth: 1.5))
            .frame(width: 44, height: 26)
            .overlay(alignment: configuration.isOn ? .trailing : .leading) {
                Circle().fill(colors.onSurface).frame(width: 18, height: 18).padding(TeachHubTokens.Dimens.spacingInline)
            }
            .animation(.easeOut(duration: 0.15), value: configuration.isOn)
            .opacity(isEnabled ? 1 : 0.38)
    }
}

/// Nút chữ của DS: Button S màu `secondary`, vùng chạm cao 44.
struct DhTextButton: View {
    let title: LocalizedStringKey
    var underline = false
    let action: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: action) {
            Text(title)
                .dhText(TeachHubTokens.Typo.buttonSmall)
                .underline(underline)
                .foregroundStyle(colors.secondary)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// Vòng xoay chờ của DS, màu mực (lime trên nền sáng không đọc được). `color` cho nền khác `surface`.
struct DhSpinner: View {
    var color: Color?

    @Environment(\.dhColors) private var colors

    var body: some View {
        ProgressView().tint(color ?? colors.onSurface)
    }
}

/// Nhóm List Row trong một khung bo `cardRadius` viền outlineVariant (Figma I17, I18: các khối của tab Cài đặt).
struct DhListGroup<Content: View>: View {
    @ViewBuilder let content: () -> Content

    @Environment(\.dhColors) private var colors

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius)
        VStack(spacing: 0, content: content)
            .frame(maxWidth: .infinity)
            .background(colors.surface, in: shape)
            .clipShape(shape)
            .overlay(shape.stroke(colors.outlineVariant, lineWidth: 1.5))
    }
}

/// Đầu sheet: tiêu đề H2 và nút ✕ "Đóng" (Figma I20, I21, T06b).
struct DhSheetHeader: View {
    let title: LocalizedStringKey
    let onClose: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack(spacing: 0) {
            Text(title)
                .dhText(TeachHubTokens.Typo.h2)
                .foregroundStyle(colors.onSurface)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
            DhIconButton(icon: "ic_close", label: "session.sheet.close", action: onClose)
        }
    }
}

/// Hộp thoại của DS (Figma I13, J07): lớp phủ tối, nền surface bo `dialogRadius`, nội dung xếp dọc cách `spacingContent`.
/// Không vừa màn thì `content` cuộn, `buttons` ghim đáy dưới một đường kẻ.
/// Độ mờ lớp phủ theo hộp thoại hệ thống; token màu chưa có kênh alpha (tool/gen_tokens.py chỉ sinh màu đặc).
struct DhDialog<Buttons: View, Content: View>: View {
    let onDismiss: () -> Void
    @ViewBuilder let buttons: () -> Buttons
    @ViewBuilder let content: () -> Content

    @Environment(\.dhColors) private var colors
    @State private var contentHeight: CGFloat = 0
    @State private var visibleHeight: CGFloat = 0

    var body: some View {
        ZStack {
            Color.black.opacity(0.4)
                .ignoresSafeArea()
                .onTapGesture(perform: onDismiss)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                ShrinkToFit {
                    ScrollView {
                        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent, content: content)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    // Viền của nhóm và ô nhập vẽ lấn ra ngoài nửa nét.
                    .scrollClipDisabled(!overflows)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { visibleHeight = $0 }
                }
                if overflows { Rectangle().fill(colors.outlineVariant).frame(height: 1) }
                buttons().padding(.top, TeachHubTokens.Dimens.spacingInline)
            }
            .padding(TeachHubTokens.Dimens.spacingPageLarge)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.dialogRadius))
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPageLarge)
            .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
            .accessibilityAddTraits(.isModal)
        }
    }

    private var overflows: Bool { contentHeight > visibleHeight + 1 }
}

/// Cao bằng nội dung của ScrollView bên trong, thiếu chỗ thì co lại để cuộn.
private struct ShrinkToFit: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let ideal = subviews[0].sizeThatFits(ProposedViewSize(width: proposal.width, height: nil))
        return CGSize(width: proposal.width ?? ideal.width, height: min(ideal.height, proposal.height ?? .infinity))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews[0].place(at: bounds.origin, proposal: ProposedViewSize(bounds.size))
    }
}

/// Hai nút cuối hộp thoại: nút phụ và nút chính, chia đôi chiều ngang.
/// Chữ lớn (từ khoảng 130%) hoặc có nhãn không vừa một dòng trong nửa hàng thì xếp dọc, nút chính ở trên.
/// `loading`: đang gửi, khóa cả hai và hiện `loadingTitle`; nhãn này cũng được đo từ đầu để bấm gửi không làm đổi bố cục.
struct DhDialogButtons: View {
    let dismissTitle: LocalizedStringKey
    let onDismiss: () -> Void
    let confirmTitle: LocalizedStringKey
    let onConfirm: () -> Void
    var loading = false
    var loadingTitle: LocalizedStringKey?
    var dismissIdentifier: String?
    var confirmIdentifier: String?

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if typeSize >= .xxxLarge {
            stacked
        } else {
            ViewThatFits(in: .horizontal) {
                EqualPair {
                    dismissButton
                    confirmButton
                    if let loadingTitle {
                        DhPrimaryButton(title: loadingTitle, isLoading: true) {}.hidden()
                    }
                }
                stacked
            }
        }
    }

    private var stacked: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            confirmButton
            dismissButton
        }
    }

    private var dismissButton: some View {
        DhSecondaryButton(title: dismissTitle, identifier: dismissIdentifier, action: onDismiss).disabled(loading)
    }

    private var confirmButton: some View {
        DhPrimaryButton(title: confirmTitle, loadingTitle: loadingTitle, isLoading: loading, identifier: confirmIdentifier, action: onConfirm)
    }
}

/// Hai view đầu chia đôi hàng; bề ngang lý tưởng đủ cho view rộng nhất ở mỗi nửa (view thứ ba chỉ để đo).
private struct EqualPair: Layout {
    private let spacing = TeachHubTokens.Dimens.spacingContent

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let ideal = subviews.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
        let width = proposal.width ?? ideal * 2 + spacing
        return CGSize(width: width, height: subviews.map { $0.sizeThatFits(half(width)).height }.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let size = ProposedViewSize(width: half(bounds.width).width, height: bounds.height)
        for (i, view) in subviews.enumerated() {
            view.place(at: CGPoint(x: i == 0 ? bounds.minX : bounds.midX + spacing / 2, y: bounds.minY), proposal: size)
        }
    }

    private func half(_ width: CGFloat) -> ProposedViewSize { ProposedViewSize(width: (width - spacing) / 2, height: nil) }
}

/// Nhãn khối (Figma DayHoc/Section), đứng trên `DhListGroup`. VoiceOver coi là tiêu đề.
struct SectionLabel: View {
    let key: LocalizedStringResource

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(String(localized: key).uppercased()).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
            .accessibilityAddTraits(.isHeader)
    }
}

extension View {
    /// VoiceOver tự đọc khi hiện.
    func announced(_ text: String) -> some View { onAppear { AccessibilityNotification.Announcement(text).post() } }
}
