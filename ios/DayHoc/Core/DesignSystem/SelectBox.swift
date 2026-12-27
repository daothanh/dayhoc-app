import SwiftUI

/// Ô chọn (Select, Figma I05): chạm mở bộ chọn; icon đầu tùy chọn (lịch cho ô ngày) và mũi tên xuống.
struct SelectBox: View {
    let value: String?
    var placeholder: LocalizedStringKey?
    var invalid = false
    /// Ký hiệu SF dẫn trước giá trị.
    var icon: String?

    @Environment(\.dhColors) private var colors
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        HStack(spacing: 6) {
            if let icon {
                Image(systemName: icon).font(.system(size: 18)).foregroundStyle(colors.onSurfaceVariant)
            }
            Group {
                if let value {
                    Text(value).foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
                } else if let placeholder {
                    Text(placeholder).foregroundStyle(colors.placeholder)
                }
            }
            .dhText(TeachHubTokens.Typo.body)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            Spacer(minLength: 0)
            Image(systemName: "chevron.down").foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
        .frame(maxWidth: .infinity, minHeight: 48)
        .background(isEnabled ? colors.surface : colors.surfaceContainerLow, in: shape)
        .overlay(shape.stroke(invalid ? colors.error : isEnabled ? colors.outline : colors.outlineVariant))
        .contentShape(shape)
    }
}
