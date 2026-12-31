import SwiftUI

/// C05 Segmented Control (Figma Selection/Segmented Control): 2–4 ô chia đều, cao 40, viền 1.5. Chữ lớn hoặc `wrap` (nhãn dài, không vừa một dòng ở màn hẹp) thì nhãn xuống dòng, thanh cao theo.
/// Ô chọn nền lime (`primary`), chữ Button S. Vùng chạm cao `touchTarget` (44), lấn ra ngoài trên và dưới mỗi phía 2 nên bố cục không đổi.
struct DhSegmented: View {
    let options: [String]
    let selectedIndex: Int
    var wrap = false
    let onSelect: (Int) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    private let inset = (TeachHubTokens.Dimens.touchTarget - 40) / 2

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius)
        HStack(spacing: 0) {
            ForEach(Array(options.enumerated()), id: \.offset) { i, label in
                let selected = i == selectedIndex
                Button { onSelect(i) } label: {
                    Text(label)
                        .dhText(TeachHubTokens.Typo.buttonSmall)
                        .lineLimit(wrap || typeSize >= .xxxLarge ? nil : 1)
                        .minimumScaleFactor(0.8)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(selected ? colors.onPrimary : colors.onSurface)
                        .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                        .padding(.vertical, TeachHubTokens.Dimens.spacingInline)
                        .frame(maxWidth: .infinity, minHeight: TeachHubTokens.Dimens.touchTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        // Hình vẽ tách khỏi vùng chạm: cắt bo góc không được cắt vùng chạm.
        .background {
            HStack(spacing: 0) {
                ForEach(options.indices, id: \.self) { $0 == selectedIndex ? colors.primary : colors.surface }
            }
            .clipShape(shape)
            .overlay(shape.stroke(colors.outlineVariant, lineWidth: 1.5))
            .padding(.vertical, inset)
        }
        .padding(.vertical, -inset)
    }
}
