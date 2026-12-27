import SwiftUI

/// C08 List Row: phần đầu tuỳ ý (vd radio, Figma I21), tiêu đề + phụ đề, phần cuối tuỳ ý; Pressed đổi nền sang Fill.
/// `highlighted` (Figma "Highlighted"): nền primaryContainer, viền primary 2, bo 12, không kẻ chân.
struct DhListRow<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    var subtitle: String?
    var onTap: (() -> Void)?
    var highlighted = false
    /// Dưới phụ đề; dùng khi chữ lớn làm phần cuối không đủ chỗ.
    var below: AnyView?
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        if let onTap {
            Button(action: onTap) { DhListRowBody(title: title, subtitle: subtitle, highlighted: highlighted, below: below, leading: leading, trailing: trailing) }
                .buttonStyle(DhPressableStyle())
        } else {
            DhListRowBody(title: title, subtitle: subtitle, highlighted: highlighted, below: below, leading: leading, trailing: trailing)
        }
    }
}

extension DhListRow where Leading == EmptyView {
    init(title: LocalizedStringKey, subtitle: String? = nil, onTap: (() -> Void)? = nil, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, subtitle: subtitle, onTap: onTap, leading: { EmptyView() }, trailing: trailing)
    }
}

private struct DhListRowBody<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    let subtitle: String?
    let highlighted: Bool
    let below: AnyView?
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    @Environment(\.dhColors) private var colors
    @Environment(\.isPressedByParentButton) private var pressed

    var body: some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            leading()
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                if let subtitle {
                    Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                below
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(TeachHubTokens.Dimens.spacingControl)
        .frame(minHeight: 56)
        .background {
            let shape = RoundedRectangle(cornerRadius: highlighted ? TeachHubTokens.Dimens.fieldRadius : 0)
            shape.fill(pressed ? colors.surfaceContainerLow : (highlighted ? colors.primaryContainer : colors.surface))
                .overlay { if highlighted { shape.stroke(colors.primary, lineWidth: 2) } }
        }
        .overlay(alignment: .bottom) { if !highlighted { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) } }
        .contentShape(Rectangle())
    }
}
