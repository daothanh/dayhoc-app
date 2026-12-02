import SwiftUI
import UIKit

/// [T06b] Sheet chia sẻ link mời (Figma D15): Zalo · Messenger · Sao chép · Khác.
/// iOS không cho chọn sẵn app trong bảng chia sẻ: Zalo = chép lời mời rồi mở Zalo để dán; Messenger mở màn chia sẻ link
/// của Messenger. Máy chưa cài thì báo và giữ sheet. "Khác" mở bảng chia sẻ hệ thống.
struct InviteShareSheet: View {
    let invite: ShareInvite
    let onMessage: (String) -> Void
    let onClose: () -> Void

    @State private var systemShare = false
    /// Lỗi hiện ngay trong sheet (toast của app nằm dưới sheet, không thấy được).
    @State private var note: String?
    @Environment(\.dhColors) private var colors

    private var text: String {
        String(localized: "classDetail.shareText \(invite.studentName) \(invite.url) \(invite.shortCode)")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingPage) {
            HStack(spacing: 0) {
                Text("inviteShare.title \(invite.studentName)")
                    .dhText(TeachHubTokens.Typo.h2)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button(action: onClose) {
                    Image("ic_close")
                        .renderingMode(.template)
                        .foregroundStyle(colors.onSurface)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("session.sheet.close"))
            }
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top) {
                    target("ic_chat_dots", "Zalo") { openApp("zalo://", name: "Zalo", copyFirst: true) }
                    Spacer(minLength: 0)
                    target("ic_messenger", "Messenger") {
                        let link = invite.url.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? invite.url
                        openApp("fb-messenger://share?link=\(link)", name: "Messenger", copyFirst: false)
                    }
                    Spacer(minLength: 0)
                    target("ic_copy", String(localized: "inviteShare.copy")) {
                        UIPasteboard.general.string = text
                        onMessage(String(localized: "inviteShare.copied"))
                        onClose()
                    }
                    Spacer(minLength: 0)
                    target("ic_dots_three", String(localized: "inviteShare.more")) { systemShare = true }
                }
                if let note {
                    Text(verbatim: note)
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.error)
                } else {
                    Text("inviteShare.caption \(invite.studentName)")
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.top, TeachHubTokens.Dimens.spacingSection)
        .padding(.bottom, 24)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.surface)
        .sheet(isPresented: $systemShare, onDismiss: onClose) {
            ActivityView(items: [text]).presentationDetents([.medium, .large])
        }
    }

    /// Ô icon 44 nền primary bo 14 + nhãn Caption bên dưới (Figma Actions/Icon Button).
    private func target(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(icon)
                    .renderingMode(.template)
                    .foregroundStyle(colors.onPrimary)
                    .frame(width: 44, height: 44)
                    .background(colors.primary, in: RoundedRectangle(cornerRadius: 14))
                Text(verbatim: label)
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .fixedSize()
            }
        }
        .buttonStyle(.plain)
    }

    private func openApp(_ url: String, name: String, copyFirst: Bool) {
        guard let u = URL(string: url) else { return }
        if copyFirst { UIPasteboard.general.string = text }
        UIApplication.shared.open(u) { ok in
            if ok {
                if copyFirst { onMessage(String(localized: "inviteShare.pasteIn \(name)")) }
                onClose()
            } else {
                note = String(localized: "inviteShare.notInstalled \(name)")
            }
        }
    }
}
