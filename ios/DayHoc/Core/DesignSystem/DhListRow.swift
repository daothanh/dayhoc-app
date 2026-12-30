import SwiftUI

/// C08 List Row: phần đầu tuỳ ý (vd radio, Figma I21), tiêu đề + phụ đề, phần cuối tuỳ ý; Pressed đổi nền sang Fill.
/// `highlighted` (Figma "Highlighted"): nền primaryContainer, viền primary 2, bo 12, không kẻ chân.
struct DhListRow<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    var subtitle: String?
    var onTap: (() -> Void)?
    var highlighted = false
    /// Nội dung bổ sung dưới phụ đề, trong khi phần cuối vẫn ở cạnh bên.
    var below: AnyView?
    /// Từ cỡ chữ này, phần cuối xuống dưới phụ đề.
    var stackTrailingAt: DynamicTypeSize?
    var alignment = VerticalAlignment.center
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        let row = DhListRowBody(title: title, subtitle: subtitle, highlighted: highlighted, below: below,
                                stackTrailingAt: stackTrailingAt, alignment: alignment, leading: leading, trailing: trailing)
        if let onTap {
            Button(action: onTap) { row }
                .buttonStyle(DhPressableStyle())
        } else {
            row
        }
    }
}

extension DhListRow where Leading == EmptyView {
    init(title: LocalizedStringKey, subtitle: String? = nil, onTap: (() -> Void)? = nil,
         stackTrailingAt: DynamicTypeSize? = nil, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, subtitle: subtitle, onTap: onTap, stackTrailingAt: stackTrailingAt, leading: { EmptyView() }, trailing: trailing)
    }
}

private struct DhListRowBody<Leading: View, Trailing: View>: View {
    let title: LocalizedStringKey
    let subtitle: String?
    let highlighted: Bool
    let below: AnyView?
    let stackTrailingAt: DynamicTypeSize?
    let alignment: VerticalAlignment
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    @Environment(\.dhColors) private var colors
    @Environment(\.isPressedByParentButton) private var pressed
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let stacked = stackTrailingAt.map { typeSize >= $0 } ?? false
        HStack(alignment: alignment, spacing: TeachHubTokens.Dimens.spacingContent) {
            leading()
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                if let subtitle {
                    Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                below
                if stacked { trailing().padding(.top, TeachHubTokens.Dimens.spacingInline) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !stacked { trailing() }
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
