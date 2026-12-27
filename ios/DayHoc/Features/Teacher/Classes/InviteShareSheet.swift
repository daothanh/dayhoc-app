import SwiftUI
import UIKit

/// [T06b] Sheet chia sẻ link mời (Figma D15): Zalo · Messenger · Sao chép · Khác.
/// iOS không cho chọn sẵn app trong bảng chia sẻ: Zalo = chép lời mời rồi mở Zalo để dán; Messenger mở màn chia sẻ link
/// của Messenger. Máy chưa cài thì báo và giữ sheet. "Khác" mở bảng chia sẻ hệ thống.
struct InviteShareSheet: View {
    let invite: ShareInvite
    /// `nil` = "Gửi link mời phụ huynh <em>".
    var title: String?
    let onMessage: (String) -> Void
    /// Chỉ gọi khi đã đưa link đi bằng một cách: ✕, vuốt đóng, app chưa cài, hủy bảng chia sẻ hệ thống thì không gọi.
    var onShared: (ShareWay) -> Void = { _ in }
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
            DhSheetHeader(title: title.map { "\($0)" } ?? "inviteShare.title \(invite.studentName)", onClose: onClose)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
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
                        onShared(.copied)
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
        .padding(.bottom, TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.surface)
        .sheet(isPresented: $systemShare, onDismiss: onClose) {
            ActivityView(items: [text]) { onShared($0 == .copyToPasteboard ? .copied : .sent) }.presentationDetents([.medium, .large])
        }
    }

    /// Ô icon 44 nền primary bo 14 + nhãn Caption bên dưới (Figma Actions/Icon Button).
    private func target(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                Image(icon)
                    .renderingMode(.template)
                    .foregroundStyle(colors.onPrimary)
                    .frame(width: 44, height: 44)
                    .background(colors.primary, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.controlRadius))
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
                onShared(copyFirst ? .copied : .sent)
                onClose()
            } else {
                note = String(localized: "inviteShare.notInstalled \(name)")
            }
        }
    }
}
