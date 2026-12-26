import SwiftUI

/// Giữ `DeleteAccountModel` suốt đời màn Xóa tài khoản, phủ lên không gian của mọi vai trò.
struct DeleteAccountHost: View {
    let app: AppModel
    @State private var model: DeleteAccountModel

    init(app: AppModel) {
        self.app = app
        _model = State(initialValue: DeleteAccountModel(source: app.deleteAccountSource, deletion: app.deletion))
    }

    var body: some View {
        DeleteAccountView(
            model: model,
            inTeacherSpace: app.memberships.active?.role == Roles.teacher,
            onClose: {
                // Không đợi `onDisappear`: hiệu ứng đóng còn chạy thì mã vẫn có thể gửi đi.
                model.close()
                app.deletingAccount = false
            },
            onOpenClasses: app.openClasses,
            onSignInAgain: app.dropSession
        )
        .task { await model.load() }
        .onDisappear { model.close() }
        .onChange(of: app.deletion.sessionLost) { _, lost in if lost { model.sessionExpired() } }
    }
}

/// [T16] Xóa tài khoản (Figma M04…M09). Xóa xong thì `AppModel` tự về Đăng nhập.
struct DeleteAccountView: View {
    let model: DeleteAccountModel
    /// Đang mở không gian Giáo viên: M05 dẫn thẳng tới danh sách lớp, không thì mở không gian đó trước.
    let inTeacherSpace: Bool
    let onClose: () -> Void
    let onOpenClasses: () async -> Void
    /// M09 hết phiên: bỏ phiên, giữ dữ liệu trên máy, về Đăng nhập.
    let onSignInAgain: () -> Void

    @State private var leaving = false
    @Environment(\.openURL) private var openURL
    @Environment(\.dhColors) private var colors

    private var expired: Bool { model.step == .unconfirmed(signedIn: false) }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                title: model.step == .code ? "delete.confirmTitle" : "deleteAccount",
                onBack: expired ? nil : { if !model.back() { onClose() } },
                leading: { EmptyView() }, trailing: { EmptyView() }
            )
            .accessibilityAddTraits(.isHeader)
            ScrollView {
                VStack(alignment: .leading, spacing: model.step == .code ? TeachHubTokens.Dimens.spacingPage : TeachHubTokens.Dimens.spacingContent) {
                    content
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom, spacing: 0) { actions }
        }
        .dhScreen()
        .overlay { if let drop = model.drop { dropDialog(drop) } }
    }

    @ViewBuilder private var content: some View {
        switch model.step {
        case .warning: warning
        case .unsynced(let count):
            let told = model.unsendable > 0
            DhEmptyState(
                title: "delete.unsynced.title \(count)",
                description: told ? String(localized: "delete.unsendable \(model.unsendable)") : String(localized: "delete.unsynced.body"),
                actionTitle: told ? "role.continue" : "delete.syncNow",
                illustration: .pending,
                loading: model.checking,
                loadingTitle: told ? "delete.checking" : "delete.syncing",
                error: model.syncFailed ? String(localized: "delete.syncFailed") : nil
            ) { Task { if told { await model.continueWithoutUnsendable() } else { await model.syncNow() } } }
        case .activeClasses(let count):
            DhEmptyState(
                title: count.map { "delete.classes.title \($0)" } ?? "delete.classes.titleUnknown",
                description: String(localized: "delete.classes.body"),
                actionTitle: inTeacherSpace ? "delete.openClasses" : "delete.openTeacherSpace",
                illustration: .notebook,
                loading: leaving
            ) {
                leaving = true
                Task {
                    await onOpenClasses()
                    leaving = false
                }
            }
        case .hasStaff:
            DhEmptyState(
                title: "delete.staff.title", description: String(localized: "delete.staff.body"),
                actionTitle: "delete.openSite", illustration: .notebook
            ) { openURL(DayHocLinks.home) }
        case .code:
            OtpForm(title: "delete.codeHeading", otp: model.otp, busy: model.deleting, onCode: model.enterCode, onSendCode: model.resendCode)
            if model.rejected { errorText("delete.rejected") }
        case .unconfirmed(let signedIn):
            DhEmptyState(
                title: "delete.unknown.title",
                description: String(localized: signedIn ? "delete.unknown.body"
                    : model.roles?.isEmpty == true ? "delete.unknown.expiredNoRole" : "delete.unknown.expired"),
                actionTitle: signedIn ? "delete.recheck" : "delete.signInAgain",
                illustration: .error,
                loading: model.checking,
                loadingTitle: signedIn ? "delete.checking" : nil,
                error: model.unsendable > 0 ? String(localized: "delete.unsendableRecheck \(model.unsendable)")
                    : model.syncFailed ? String(localized: "delete.syncFailed") : nil
            ) { if signedIn { Task { await model.recheck() } } else { onSignInAgain() } }
        }
    }

    /// M04: chỉ hiện hậu quả của vai trò đang có.
    @ViewBuilder private var warning: some View {
        Text("delete.title").dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
        if let email = model.email { Text("delete.lead \(email)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface) }
        if let roles = model.roles {
            ForEach(Roles.all.filter(roles.contains), id: \.self) { role in
                let (title, points) = consequences(role)
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                    SectionLabel(key: title)
                    DhListGroup {
                        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                            ForEach(points, id: \.key) { point in
                                HStack(alignment: .firstTextBaseline, spacing: TeachHubTokens.Dimens.spacingControl) {
                                    Text(verbatim: "•").accessibilityHidden(true)
                                    Text(point)
                                }
                                .dhText(TeachHubTokens.Typo.body)
                                .foregroundStyle(colors.onSurface)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(TeachHubTokens.Dimens.spacingContent)
                    }
                }
                if role == Roles.teacher {
                    DhInfoBanner(title: "delete.money.title", description: String(localized: "delete.money.body"), warning: true)
                }
            }
        } else if model.failure == nil {
            DhSkeletonCard()
        }
    }

    @ViewBuilder private var actions: some View {
        switch model.step {
        case .warning:
            DhBottomActionBar {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    if let failure = model.failure {
                        errorText(failure == .network ? "delete.needsNetwork" : "delete.checkFailed")
                        DhPrimaryButton(title: "retry") { Task { await model.retry() } }
                    } else {
                        DhPrimaryButton(
                            title: "role.continue", loadingTitle: "delete.checking", isLoading: model.checking, identifier: "delete.continue"
                        ) { Task { await model.proceed() } }
                        .disabled(model.roles == nil)
                    }
                    DhSecondaryButton(title: "delete.keep", action: onClose)
                }
            }
        case .code:
            DhBottomActionBar {
                Text("delete.finalNote").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    .multilineTextAlignment(.center)
                    .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                DhPrimaryButton(
                    title: "deleteAccount", loadingTitle: "delete.running", isLoading: model.deleting, identifier: "delete.confirm"
                ) { Task { await model.delete() } }
                .disabled(!model.otp.canSubmit)
            }
        default: EmptyView()
        }
    }

    private func dropDialog(_ drop: DeleteAccountModel.DropRequest) -> some View {
        let count = drop.sessions.count
        return DhDialog(onDismiss: model.keepAttendance) {
            DhDialogButtons(
                dismissTitle: "delete.drop.keep", onDismiss: model.keepAttendance,
                confirmTitle: "delete.drop.confirm \(count)", onConfirm: { Task { await model.dropAttendance() } }
            )
        } content: {
            Text("delete.drop.title \(count)").dhText(TeachHubTokens.Typo.h2).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text(drop.awaitingUpgrade ? "delete.drop.bodyUpgrade \(count)" : "delete.drop.body \(count)")
                .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }

    private func errorText(_ key: LocalizedStringResource) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .announced(String(localized: key))
    }
}

/// Nhãn khối và các hậu quả khi mất vai trò (Figma M04; Học sinh theo Q1).
func consequences(_ role: String) -> (title: LocalizedStringResource, points: [LocalizedStringResource]) {
    switch role {
    case Roles.teacher:
        ("delete.as.teacher", ["delete.teacher.records", "delete.teacher.people", "delete.teacher.payout", "delete.teacher.kept"])
    case Roles.parent: ("delete.as.parent", ["delete.parent.links", "delete.parent.kept"])
    default: ("delete.as.student", ["delete.student"])
    }
}
