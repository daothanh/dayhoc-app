import SwiftUI

/// Công tắc của DS (Figma Toggle): bật = rãnh lime, núm mực; tắt = rãnh surface viền outline, núm mực.
/// Cả nhãn lẫn công tắc là một phần tử VoiceOver có trait công tắc (đọc tên, phụ đề, trạng thái một lần).
/// Kích thước công tắc chưa có token nên khai tại đây. Khóa (`.disabled`): công tắc mờ như Switch Material bên Android.
struct DhSwitchStyle: ToggleStyle {
    let colors: DhColors

    func makeBody(configuration: Configuration) -> some View {
        DhSwitchBody(configuration: configuration, colors: colors)
    }
}

private struct DhSwitchBody: View {
    let configuration: ToggleStyleConfiguration
    let colors: DhColors

    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        HStack {
            configuration.label
            Spacer(minLength: TeachHubTokens.Dimens.spacingContent)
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
        .contentShape(Rectangle())
        .onTapGesture { if isEnabled { configuration.isOn.toggle() } }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isToggle)
        .accessibilityValue(configuration.isOn ? Text("switch.on") : Text("switch.off"))
        .accessibilityAction { if isEnabled { configuration.isOn.toggle() } }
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

/// Vòng xoay chờ của DS, màu mực (lime trên nền sáng không đọc được).
struct DhSpinner: View {
    @Environment(\.dhColors) private var colors

    var body: some View {
        ProgressView().tint(colors.onSurface)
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
/// Độ mờ lớp phủ theo hộp thoại hệ thống; token màu chưa có kênh alpha (tool/gen_tokens.py chỉ sinh màu đặc).
struct DhDialog<Content: View>: View {
    let onDismiss: () -> Void
    @ViewBuilder let content: () -> Content

    @Environment(\.dhColors) private var colors

    var body: some View {
        ZStack {
            Color.black.opacity(0.4)
                .ignoresSafeArea()
                .onTapGesture(perform: onDismiss)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent, content: content)
                .padding(TeachHubTokens.Dimens.spacingPageLarge)
                .background(colors.surface, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.dialogRadius))
                .padding(.horizontal, TeachHubTokens.Dimens.spacingPageLarge)
                .accessibilityAddTraits(.isModal)
        }
    }
}
