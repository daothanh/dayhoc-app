import SwiftUI

/// Banner thông tin của DS (Figma B09): viền nét đứt màu mực, icon info, tiêu đề đậm, mô tả nhạt.
/// Dùng cho ghi chú trong nội dung, không phải cảnh báo lỗi. `warning`: tông cảnh báo, icon tam giác (Figma I08).
struct DhInfoBanner: View {
    let title: LocalizedStringKey
    var description: String?
    /// Nút phụ nhỏ bên phải (Figma A01 F); `nil` thì không có.
    var actionTitle: LocalizedStringKey?
    var onAction: () -> Void = {}
    var warning = false
    /// VoiceOver đọc thay chữ nút khi chữ nút quá ngắn để hiểu.
    var actionDescription: String?
    var actionEnabled = true

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let tone = warning ? colors.warning : colors.onSurface
        VStack(alignment: .trailing, spacing: TeachHubTokens.Dimens.spacingControl) {
            HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent) {
                Image(systemName: warning ? "exclamationmark.triangle" : "info.circle")
                    .font(.system(size: 20))
                    .foregroundStyle(tone)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .dhText(TeachHubTokens.Typo.bodyBold)
                        .foregroundStyle(colors.onSurface)
                    if let description {
                        Text(description)
                            .dhText(TeachHubTokens.Typo.caption)
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if !typeSize.isAccessibilitySize { actionButton }
            }
            // Cỡ chữ trợ năng: nút xuống dòng để chữ còn chỗ.
            if typeSize.isAccessibilitySize { actionButton }
        }
        .padding(TeachHubTokens.Dimens.spacingContent)
        .background(warning ? colors.warning.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius))
        .overlay(
            RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius)
                .strokeBorder(tone, style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
        )
    }

    @ViewBuilder private var actionButton: some View {
        if let actionTitle {
            DhSecondaryButton(title: actionTitle, fullWidth: false, small: true, action: onAction)
                .disabled(!actionEnabled)
                .accessibilityLabel(actionDescription.map { Text(verbatim: $0) } ?? Text(actionTitle))
        }
    }
}

/// C12 Banner Offline (Figma A25): full-width dưới App Bar, nền cảnh báo nhạt, đường đứt phía dưới.
struct DhOfflineBanner: View {
    let title: LocalizedStringKey
    let description: LocalizedStringKey

    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent) {
            Image(systemName: "wifi.slash")
                .font(.system(size: 20))
                .foregroundStyle(colors.warning)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                Text(description).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(TeachHubTokens.Dimens.spacingContent)
        .background(colors.warning.opacity(0.12))
        .overlay(alignment: .bottom) {
            Rectangle()
                .stroke(colors.warning, style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
                .frame(height: 1.5)
        }
    }
}
