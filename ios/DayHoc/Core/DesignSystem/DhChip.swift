import SwiftUI

/// C06 Chip trạng thái (Figma Display/Tag): Outline · Filled · Success · Dashed · Counter.
/// Điểm danh (A03): `warning` (Muộn) và `danger` (Vắng) viền theo tông; `warningFilled` (Vắng CP),
/// `dangerFilled` (Vắng KP) đặc.
enum DhChipStyle { case outline, filled, success, dashed, counter, warning, danger, warningFilled, dangerFilled }

struct DhChip: View {
    let text: String
    var style: DhChipStyle = .outline

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // Chữ lớn: nhãn dài xuống dòng thay vì đẩy tràn màn.
        let stacked = typeSize >= .xxxLarge
        // Bán kính lớn = viên thuốc; nhiều dòng thì bo nhỏ để góc không cắt chữ.
        let shape = RoundedRectangle(cornerRadius: stacked ? TeachHubTokens.Dimens.cardRadius : 999)
        let content: Color = switch style {
        case .filled, .counter, .warningFilled, .dangerFilled: colors.onInverseSurface
        case .success: colors.success
        case .warning: colors.warning
        case .danger: colors.onErrorContainer
        default: colors.onSurface
        }
        let container: Color = switch style {
        case .filled: colors.onSurface
        case .counter, .dangerFilled: colors.onErrorContainer
        case .warningFilled: colors.warning
        default: colors.surface
        }
        HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
            if style == .success {
                Image("ic_check").renderingMode(.template).resizable().frame(width: 12, height: 12)
            }
            Text(text).dhText(TeachHubTokens.Typo.label).lineLimit(stacked ? nil : 1)
        }
        .foregroundStyle(content)
        .padding(.leading, style == .success ? TeachHubTokens.Dimens.spacingInline : TeachHubTokens.Dimens.spacingControl)
        .padding(.trailing, TeachHubTokens.Dimens.spacingControl)
        .frame(minWidth: 24, minHeight: 24)
        // Chip không co: thiếu chỗ thì phần khác (tiêu đề App Bar) co trước.
        .fixedSize(horizontal: !stacked, vertical: true)
        .background(container, in: shape)
        .overlay {
            switch style {
            case .outline: shape.stroke(colors.outlineVariant, lineWidth: 1.5)
            case .success: shape.stroke(colors.success, lineWidth: 1.5)
            case .warning: shape.stroke(colors.warning, lineWidth: 1.5)
            case .danger: shape.stroke(colors.error, lineWidth: 1.5)
            case .dashed: shape.strokeBorder(colors.outlineVariant, style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
            default: EmptyView()
            }
        }
    }
}

/// Chữ của một buổi và các chip bên phải. Chữ lớn thì chip xuống dòng dưới chữ.
struct DhTextWithChips<Label: View, Chips: View>: View {
    @ViewBuilder let chips: Chips
    @ViewBuilder let text: Label

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let stacked = typeSize >= .xxxLarge
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline))
            : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingControl))
        layout {
            VStack(alignment: .leading, spacing: 0) { text }
                .frame(maxWidth: .infinity, alignment: .leading)
            if stacked {
                // Đủ chỗ thì các chip nằm cùng hàng, không thì mỗi chip một hàng.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: TeachHubTokens.Dimens.spacingControl) { chips }
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) { chips }
                }
            } else {
                chips
            }
        }
    }
}
