import SwiftUI

/// Tab gạch chân (Figma D07 C, T10): cao tối thiểu `touchTarget` (44), mục chọn đậm + gạch 2. Nền màn để dính lên đầu khi cuộn.
/// VoiceOver đọc là nút, kèm "đã chọn" và "Tab x trên y". Đệm chữ 10, gạch 2, kẻ chân 1: DS chưa có token.
struct DhTabs: View {
    let labels: [LocalizedStringKey]
    let selected: Int
    let onSelect: (Int) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            // Chữ lớn: nhãn xuống dòng, gạch chân vẫn thẳng hàng.
            HStack(alignment: .bottom, spacing: 0) {
                ForEach(labels.indices, id: \.self) { i in
                    let on = i == selected
                    Button { onSelect(i) } label: {
                        VStack(spacing: 0) {
                            Spacer(minLength: 0)
                            Text(labels[i])
                                .dhText(on ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body)
                                .foregroundStyle(on ? colors.onSurface : colors.onSurfaceVariant)
                                .multilineTextAlignment(.center)
                                .padding(.vertical, 10)
                            Rectangle().fill(on ? colors.onSurface : .clear).frame(height: 2)
                        }
                        .frame(maxWidth: .infinity, minHeight: TeachHubTokens.Dimens.touchTarget)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                    .accessibilityHint(Text("a11y.tab \(i + 1) \(labels.count)"))
                }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            // Spacer trong nhãn không được giãn theo chỗ trống của màn.
            .fixedSize(horizontal: false, vertical: true)
            Rectangle().fill(colors.outlineVariant).frame(height: 1)
        }
        .background(colors.scaffoldBackground)
    }
}

/// Chip lọc (Figma D07 E, T10): chọn = nền primary; không chọn = nền surface viền mảnh 1.5 (DS chưa có token độ dày viền).
/// Vùng chạm cao tối thiểu `touchTarget` mà không đổi hình viên; VoiceOver đọc là nút kèm "đã chọn".
struct DhFilterPill: View {
    let text: String
    let selected: Bool
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: onTap) {
            Text(text)
                .dhText(TeachHubTokens.Typo.label)
                .foregroundStyle(selected ? colors.onPrimary : colors.onSurface)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
                .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
                .background(selected ? colors.primary : colors.surface, in: Capsule())
                .overlay { if !selected { Capsule().stroke(colors.outlineVariant, lineWidth: 1.5) } }
                .frame(minHeight: TeachHubTokens.Dimens.touchTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
