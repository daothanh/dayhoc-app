import SwiftUI

extension EnvironmentValues {
    /// Email đang đăng nhập, chỉ để hiện; `nil` khi chưa tải được thì ẩn dòng đó. RootView đặt.
    @Entry var accountEmail: String?
}

/// Khối "Tài khoản": Đăng xuất, Xóa tài khoản. Dùng ở không gian của mọi vai trò (Figma M01, M02).
struct AccountSection: View {
    let onLogout: () async -> Void
    let onDelete: () -> Void

    @State private var busy = false
    @Environment(\.accountEmail) private var email

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
            SectionLabel(key: "account.section")
            DhListGroup {
                DhListRow(title: "logout", subtitle: email, onTap: { logout($busy, onLogout) }) {
                    if busy { DhSpinner() } else { DhChevron() }
                }
                .accessibilityIdentifier("account.logout")
                DhListRow(title: "deleteAccount", subtitle: String(localized: "deleteAccount.hint"), onTap: onDelete) { DhChevron() }
                    .accessibilityIdentifier("account.delete")
            }
            .disabled(busy)
        }
    }
}

/// Bản hai nút chữ cạnh nhau, chật thì xuống hàng, cho màn chưa vào không gian nào (Figma M03, P01a).
struct AccountTextButtons: View {
    let onLogout: () async -> Void
    let onDelete: () -> Void

    @State private var busy = false

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: TeachHubTokens.Dimens.spacingPageLarge) { buttons }
            VStack(spacing: 0) { buttons }
        }
        .frame(maxWidth: .infinity)
        .disabled(busy)
    }

    @ViewBuilder private var buttons: some View {
        DhTextButton(title: "logout") { logout($busy, onLogout) }.accessibilityIdentifier("account.logout")
        DhTextButton(title: "deleteAccount", action: onDelete).accessibilityIdentifier("account.delete")
    }
}

/// Có hộp thoại "còn buổi chưa đồng bộ" thì chưa đăng xuất: trả nút về bình thường.
@MainActor
private func logout(_ busy: Binding<Bool>, _ action: @escaping () async -> Void) {
    guard !busy.wrappedValue else { return }
    busy.wrappedValue = true
    Task {
        await action()
        busy.wrappedValue = false
    }
}
