import SwiftUI

/// [P05c] Thẻ lời mời (Figma M19, M20), phủ kín lên màn đang mở trong một cửa sổ riêng: màn, sheet và form bên dưới giữ nguyên tới khi
/// nhận xong. "Kết nối" khi bên dưới còn nội dung chưa lưu thì hỏi trước bằng hộp thoại của chính màn đó. Mỗi lời mời một `id` mới.
struct InviteView: View {
    let flow: InviteFlow
    let state: InviteUIState
    /// `nil` = chưa biết đang đăng nhập bằng tài khoản nào: chưa cho kết nối, máy có thể dùng chung.
    let email: String?
    let emailFailed: Bool
    let loadEmail: () async -> Void

    @State private var askDiscard = false
    @State private var discardAgreed = false
    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    private var unsaved: UnsavedChanges { .shared }

    var body: some View {
        let consent = state.phase == .consent
        VStack(spacing: 0) {
            DhAppBar(
                title: "invite.title",
                onBack: consent ? flow.declineConsent : flow.close,
                backIcon: consent ? "ic_arrow_back" : "ic_close",
                backLabel: consent ? "back" : "session.sheet.close",
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            content.frame(maxHeight: .infinity, alignment: .top)
            if state.phase == .loading || state.phase == .card { actions }
        }
        .dhScreen()
        .overlay {
            if askDiscard, let prompt = unsaved.prompt { discardDialog(prompt) }
        }
        .task { flow.load() }
        // Lỗi lúc mở app đã qua: có lời mời thì tự tải lại tài khoản.
        .task { await loadEmail() }
    }

    @ViewBuilder private var content: some View {
        switch state.phase {
        case .consent:
            ConsentContent(termsVersion: state.termsVersion, accepting: state.connecting, error: state.consentError, onAccept: flow.agree) { EmptyView() }
        case .invalid:
            ScrollView {
                DhEmptyState(
                    title: "invite.invalid.title", description: String(localized: "invite.invalid.body"),
                    actionTitle: "session.sheet.close", illustration: .error, action: flow.close
                )
            }
        case .failed:
            ScrollView {
                DhEmptyState(
                    title: "invite.failed.title", description: failedText, actionTitle: "retry", illustration: .student,
                    loading: state.loading, action: flow.load
                )
            }
        case .loading, .card:
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if let preview = state.preview { card(preview) } else { InviteSkeleton() }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
    }

    private var failedText: String {
        switch state.previewError {
        case .rateLimited: String(localized: "invite.rateLimited")
        case .generic: String(localized: "invite.failed.generic")
        case .offline, nil: String(localized: "invite.failed.offline")
        }
    }

    @ViewBuilder private func card(_ preview: InvitePreviewDTO) -> some View {
        DhCard {
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                DhAvatar(name: preview.teacherName, size: 56)
                Text("invite.from").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                Text(preview.teacherName).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
                Text("invite.body \(preview.studentGivenName)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
        }
        DhListGroup {
            if let expiry = formatInviteExpiry(preview.expiresAt, .autoupdatingCurrent) {
                // Chữ rất lớn: ngày xuống dòng dưới, không bẻ giữa chừng.
                let stacked = typeSize.isAccessibilitySize
                DhListRow(title: "invite.expiry", subtitle: stacked ? expiry : nil) {
                    if !stacked { Text(expiry).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface) }
                }
                .accessibilityElement(children: .combine)
            }
            let failed = email == nil && emailFailed
            DhListRow(title: "invite.signedIn", subtitle: email ?? String(localized: failed ? "invite.accountFailed" : "loading")) {
                if failed { DhTextButton(title: "retry") { Task { await loadEmail() } } }
            }
        }
        Text("invite.wrongAccount").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }

    private var actions: some View {
        DhBottomActionBar {
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                DhPrimaryButton(
                    title: "invite.connect",
                    loadingTitle: state.connecting ? "invite.connecting" : "invite.waitSaving",
                    // Màn bên dưới đang gửi dữ liệu: chờ xong mới biết còn gì chưa lưu để hỏi.
                    isLoading: state.connecting || unsaved.saving,
                    identifier: "invite.connect"
                ) {
                    if unsaved.prompt != nil, !discardAgreed { askDiscard = true } else { flow.connect() }
                }
                .disabled(email == nil || state.phase != .card)
                if let error = state.error {
                    let text = errorText(error)
                    Text(text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .announced(text)
                }
                DhSecondaryButton(title: "invite.later", identifier: "invite.later", action: flow.close).disabled(state.connecting)
            }
        }
    }

    private func errorText(_ e: ConnectError) -> String {
        switch e {
        case .notConnected: String(localized: "invite.error.notConnected")
        case .unsure: String(localized: "invite.error.unsure")
        case .rateLimited: String(localized: "invite.rateLimited")
        case .notOpened: String(localized: "invite.error.notOpened")
        }
    }

    private func discardDialog(_ prompt: DiscardPrompt) -> some View {
        // Ở lại: về màn đó, chưa nhận lời mời.
        DhDialog(onDismiss: flow.close, buttons: {
            DhDialogButtons(
                dismissTitle: prompt.stay, onDismiss: flow.close, confirmTitle: prompt.discard,
                onConfirm: {
                    askDiscard = false
                    discardAgreed = true
                    flow.connect()
                },
                dismissIdentifier: "invite.discard.stay", confirmIdentifier: "invite.discard.confirm"
            )
        }) {
            Text(prompt.title).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text(prompt.body).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }
}

private struct InviteSkeleton: View {
    var body: some View {
        DhCard {
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                DhSkeletonBar(width: 56, height: 56, radius: 28)
                DhSkeletonBar(width: 80, height: 9)
                DhSkeletonBar(width: 180, height: 20)
                DhSkeletonBar(width: 220, height: 12)
            }
            .frame(maxWidth: .infinity)
        }
        .accessibilityElement()
        .accessibilityLabel(Text("loading"))
        DhSkeletonRow().accessibilityHidden(true)
    }
}
