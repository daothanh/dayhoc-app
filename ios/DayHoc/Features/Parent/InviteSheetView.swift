import SwiftUI

/// [P05a] Sheet "Dán link hoặc nhập mã mời" (Figma B18, lỗi B28, tạm khóa B29). Một ô nhập; "Tiếp tục" tắt khi ô trống,
/// đang gửi thì "Đang kiểm tra…". Bị khóa thì banner đếm ngược, ô và nút tắt tới hết giờ. Cùng màn với `InviteSheet` bên Android.
struct InviteSheetView: View {
    let model: ParentModel
    /// Nhận mã trong link vừa dán; sheet đóng, thẻ lời mời mở.
    let onLink: (String) -> Void
    let onClose: () -> Void

    @State private var text = ""
    @Environment(\.dhColors) private var colors

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let remaining = model.lockedUntil.map { max(Int($0.timeIntervalSince(context.date).rounded(.up)), 0) } ?? 0
            let locked = remaining > 0
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "parent.invite.title", onClose: onClose)
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        if locked {
                            DhInfoBanner(
                                title: "parent.invite.lockedTitle",
                                description: String(localized: "parent.invite.lockedBody \(formatCountdown(remaining))"),
                                warning: true
                            )
                        }
                        DhTextField(
                            label: "parent.invite.label",
                            text: $text,
                            helper: model.inviteError == nil ? "parent.invite.hint" : nil,
                            error: model.inviteError.map(errorKey),
                            identifier: "parent.invite.input"
                        )
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { submit(locked) }
                        .disabled(locked || model.redeeming)
                        DhPrimaryButton(
                            title: "parent.invite.continue",
                            loadingTitle: "parent.invite.checking",
                            isLoading: model.redeeming,
                            identifier: "parent.invite.continue"
                        ) { submit(locked) }
                        .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || locked)
                    }
                }
                .scrollBounceBehavior(.basedOnSize)
            }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .onChange(of: text) { if model.inviteError != nil { model.clearInviteError() } }
        // Mở hay đóng sheet đều bắt đầu sạch, không mang lỗi của lần trước.
        .onAppear { model.clearInviteError() }
        .onDisappear { model.clearInviteError() }
        .presentationDetents([.medium, .large])
        .presentationBackground(colors.surface)
    }

    private func submit(_ locked: Bool) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !locked else { return }
        if case .token(let token) = parseInviteInput(text) {
            onClose()
            onLink(token)
        } else {
            Task { await model.redeem(text) }
        }
    }

    private func errorKey(_ e: InviteError) -> LocalizedStringKey {
        switch e {
        case .format: "parent.invite.format"
        case .invalid: "parent.invite.invalid"
        case .network: "error.offline"
        case .generic: "parent.invite.generic"
        }
    }
}
