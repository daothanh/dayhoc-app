import SwiftUI

/// C08 List Row: phần đầu tuỳ ý (vd radio, Figma I21), tiêu đề + phụ đề, phần cuối tuỳ ý; Pressed đổi nền sang Fill.
/// `highlighted` (Figma "Highlighted"): nền primaryContainer, viền primary 2, bo 12, không kẻ chân.
struct DhListRow<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    var subtitle: String?
    var onTap: (() -> Void)?
    var highlighted = false
    /// Cỡ chữ trợ năng: phần cuối (số tiền) xuống dưới để tên không bị ép.
    var stacksTrailing = false
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        if let onTap {
            Button(action: onTap) { DhListRowBody(title: title, subtitle: subtitle, highlighted: highlighted, stacksTrailing: stacksTrailing, leading: leading, trailing: trailing) }
                .buttonStyle(DhPressableStyle())
        } else {
            DhListRowBody(title: title, subtitle: subtitle, highlighted: highlighted, stacksTrailing: stacksTrailing, leading: leading, trailing: trailing)
        }
    }
}

extension DhListRow where Leading == EmptyView {
    init(title: LocalizedStringKey, subtitle: String? = nil, onTap: (() -> Void)? = nil, stacksTrailing: Bool = false, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, subtitle: subtitle, onTap: onTap, stacksTrailing: stacksTrailing, leading: { EmptyView() }, trailing: trailing)
    }
}

private struct DhListRowBody<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    let subtitle: String?
    let highlighted: Bool
    let stacksTrailing: Bool
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    @Environment(\.dhColors) private var colors
    @Environment(\.isPressedByParentButton) private var pressed
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let layout = stacksTrailing && typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline))
            : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingContent))
        layout {
            leading()
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                if let subtitle {
                    Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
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
