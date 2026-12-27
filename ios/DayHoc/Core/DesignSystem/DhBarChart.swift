import SwiftUI

/// Một cột: `fraction` 0 tới 1 so với cột cao nhất (0 = không vẽ cột), `description` là câu VoiceOver đọc.
struct DhBar {
    let label: String
    let fraction: CGFloat
    let description: String
}

// Kích thước riêng của biểu đồ, không có token (overview-ui.md mục 6).
private let chartHeight: CGFloat = 120
private let minBar: CGFloat = 2
private let barRadius: CGFloat = 4

/// Biểu đồ cột: cột `highlighted` tô đậm, cột `picked` có viền và nhãn đậm. Chạm hoặc rê ngang chọn cột gần nhất;
/// VoiceOver đọc từng cột, chạm đúp để chọn. Chữ lớn thì bỏ nhãn dưới cột vì không đủ chỗ.
struct DhBarChart: View {
    let bars: [DhBar]
    let highlighted: Int?
    let picked: Int?
    let onPick: (Int) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var typeSize

    private var strong: Color { colorScheme == .dark ? colors.primary : colors.onSurface }

    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingInline) {
            GeometryReader { geo in
                HStack(alignment: .bottom, spacing: TeachHubTokens.Dimens.spacingInline) {
                    ForEach(bars.indices, id: \.self) { bar($0) }
                }
                .contentShape(Rectangle())
                // Chạm đã có nút của từng cột; chỉ bắt rê ngang để không chặn cuộn dọc của màn.
                .simultaneousGesture(
                    DragGesture(minimumDistance: 10).onChanged { v in
                        guard abs(v.translation.width) > abs(v.translation.height) else { return }
                        onPick(nearest(v.location.x, width: geo.size.width, count: bars.count))
                    }
                )
            }
            .frame(height: chartHeight)
            if typeSize < .xxxLarge {
                HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                    ForEach(bars.indices, id: \.self) { i in
                        let on = i == highlighted || i == picked
                        Text(bars[i].label)
                            .dhText(on ? TeachHubTokens.Typo.label : TeachHubTokens.Typo.caption)
                            .foregroundStyle(on ? colors.onSurface : colors.onSurfaceVariant)
                            .lineLimit(1)
                            .frame(maxWidth: .infinity)
                            .multilineTextAlignment(.center)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func bar(_ i: Int) -> some View {
        let bar = bars[i]
        Button { onPick(i) } label: {
            VStack {
                Spacer(minLength: 0)
                if bar.fraction > 0 {
                    RoundedRectangle(cornerRadius: barRadius)
                        .fill(i == highlighted ? strong : colors.outline)
                        .overlay { if i == picked { RoundedRectangle(cornerRadius: barRadius).stroke(colors.onSurface, lineWidth: 2) } }
                        .frame(height: max(chartHeight * bar.fraction, minBar))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: bar.description))
        .accessibilityAddTraits(i == picked ? .isSelected : [])
    }
}

/// Cột gần chỗ chạm nhất; rê ra ngoài thì giữ cột ngoài cùng.
func nearest(_ x: CGFloat, width: CGFloat, count: Int) -> Int {
    guard width > 0, count > 0 else { return 0 }
    return min(max(Int(x / width * CGFloat(count)), 0), count - 1)
}
