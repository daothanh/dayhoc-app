import SwiftUI

struct DhNavItem: Identifiable {
    let id: Int
    let label: LocalizedStringKey
    /// Ảnh template trong Assets: `nav.<icon>` (chưa chọn) và `nav.<icon>-bold` (đang chọn).
    let icon: String
    /// `true`: `icon` là SF Symbol (`<icon>` / `<icon>.fill`) cho tab chưa có ảnh trong Assets (Con, Thông báo).
    var systemIcon = false
    /// `false`: tab `Disabled` (Figma P05), mờ và không chạm được.
    var enabled = true
    /// Số trên huy hiệu góc icon (số chưa đọc); `nil` hoặc ≤ 0 thì không hiện.
    var badge: Int?
}

/// Chữ trên huy hiệu: `nil` = không hiện, quá 99 thì "99+".
func navBadgeText(_ badge: Int?) -> String? {
    guard let badge, badge > 0 else { return nil }
    return badge > 99 ? "99+" : String(badge)
}

/// Bottom Nav dạng viên nổi (Design System, 22/11/2026): thanh bo tròn nổi trên nội dung, nền blur,
/// tab đang chọn là viên lime trượt, rung nhẹ khi đổi tab. Gắn bằng `.safeAreaInset(edge: .bottom)`
/// để danh sách tự chừa đáy.
struct DhBottomNav: View {
    let items: [DhNavItem]
    @Binding var selected: Int

    @Environment(\.dhColors) private var colors
    @Namespace private var pill

    var body: some View {
        HStack(spacing: 0) {
            ForEach(items) { item in
                let active = item.id == selected
                Button {
                    withAnimation(.easeInOut(duration: 0.22)) { selected = item.id }
                } label: {
                    VStack(spacing: 2) {
                        Group {
                            if item.systemIcon {
                                Image(systemName: active ? "\(item.icon).fill" : item.icon).resizable().scaledToFit()
                            } else {
                                Image(active ? "nav.\(item.icon)-bold" : "nav.\(item.icon)").renderingMode(.template).resizable()
                            }
                        }
                        .frame(width: 24, height: 24)
                        .overlay(alignment: .topTrailing) {
                            if let text = navBadgeText(item.badge) {
                                // Cùng màu chấm chuông App Bar (DhBellButton), viền màu nền để tách khỏi icon.
                                Text(text)
                                    .font(.system(size: 10, weight: .bold))
                                    .foregroundStyle(colors.errorContainer)
                                    .padding(.horizontal, 5)
                                    .frame(minWidth: 16, minHeight: 16)
                                    .background(Capsule().fill(colors.onErrorContainer))
                                    .overlay(Capsule().stroke(colors.surface, lineWidth: 1.5))
                                    .fixedSize()
                                    .offset(x: 10, y: -4)
                                    .accessibilityIdentifier("nav.\(item.id).badge")
                            }
                        }
                        Text(item.label)
                            .font(.system(size: 11, weight: active ? .bold : .regular))
                            .lineLimit(1)
                    }
                    .foregroundStyle(active ? colors.onPrimary : colors.onSurfaceVariant.opacity(item.enabled ? 1 : 0.38))
                    .frame(maxWidth: .infinity, minHeight: 56)
                    .background {
                        if active {
                            Capsule().fill(colors.primary).matchedGeometryEffect(id: "pill", in: pill)
                        }
                    }
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .disabled(!item.enabled)
                .accessibilityAddTraits(active ? [.isSelected] : [])
                .accessibilityIdentifier("nav.\(item.id)")
            }
        }
        .padding(4)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(Capsule().stroke(colors.outlineVariant, lineWidth: 1))
        .shadow(color: .black.opacity(0.1), radius: 12, y: 8)
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, 8)
        .sensoryFeedback(.selection, trigger: selected)
    }
}

/// Nút phụ trung tính (DS v2 `outlinePrimary`): viền `buttonBorder` 2px, chữ onSurface, cao 48.
/// `small` = vẽ cao 40, vùng chạm 44, cho nút nằm trong nội dung; `icon` là ký hiệu SF dẫn trước nhãn (Figma: plus).
struct DhSecondaryButton: View {
    let title: LocalizedStringKey
    var fullWidth = true
    var small = false
    /// Ký hiệu SF dẫn trước nhãn; `nil` thì không có.
    var icon: String?
    /// Định danh cho UI test; `nil` thì không gắn.
    var identifier: String?
    /// Viền đậm (màu chữ) để báo nút đã sẵn sàng; đổi có hoạt ảnh.
    var emphasized = false
    let action: () -> Void

    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: action) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                if let icon {
                    Image(systemName: icon)
                        .font(.system(size: 20))
                }
                Text(title)
                    .dhText(small ? TeachHubTokens.Typo.buttonSmall : TeachHubTokens.Typo.button)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: fullWidth ? .infinity : nil, minHeight: small ? 40 : 48)
            .padding(.horizontal, small ? TeachHubTokens.Dimens.spacingContent : TeachHubTokens.Dimens.spacingPage)
            .foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
            .overlay(
                RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.buttonRadius)
                    .stroke(isEnabled ? (emphasized ? colors.onSurface : colors.buttonBorder) : colors.outlineVariant, lineWidth: 2)
                    .animation(.easeOut(duration: 0.2), value: emphasized)
            )
            .padding(.vertical, small ? 2 : 0)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier ?? "")
    }
}
