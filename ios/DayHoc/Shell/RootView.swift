import SwiftUI

/// Gốc giao diện: đổi màn theo `AppModel.route`; bản cài quá cũ thì chặn bằng màn cập nhật.
struct RootView: View {
    let model: AppModel
    private var api: APIClient { model.api }
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        content
            .overlay(alignment: .bottom) {
                AppToast(model: model)
            }
            .sheet(item: Binding(get: { model.addingRole }, set: { model.addingRole = $0 })) { picker in
                RolePickerView(model: picker, api: api) { model.addingRole = nil }
            }
            .fullScreenCover(isPresented: Binding(get: { model.deletingAccount }, set: { model.deletingAccount = $0 })) {
                DeleteAccountHost(app: model)
            }
            // Một hộp cho cả điểm danh chưa gửi lẫn lần ghi thu chưa rõ sẽ mất khi đăng xuất, ở mọi vai trò.
            .alert(
                Text(verbatim: model.unsyncedPrompt?.title ?? ""),
                isPresented: Binding(get: { model.unsyncedPrompt != nil }, set: { if !$0 { model.unsyncedPrompt = nil } }),
                presenting: model.unsyncedPrompt
            ) { _ in
                Button("logout.pending.stay", role: .cancel) {}
                Button("logout.pending.confirm", role: .destructive) { Task { await model.logout() } }
            } message: { prompt in
                Text(verbatim: prompt.body)
            }
            .windowCover(isPresented: model.inviteShown, level: 2) {
                if let invite = model.invites.state {
                    InviteView(
                        flow: model.invites, state: invite, email: model.accountEmail, emailFailed: model.accountEmailFailed,
                        loadEmail: model.loadAccountEmail
                    )
                    .id(invite.id)
                }
            }
            // Chạm push của vai trò kia: đổi vai trò, còn nội dung chưa lưu thì hỏi trước.
            .onChange(of: model.pushTurn, initial: true) { _, turn in
                switch turn {
                case .drop: model.push.clearOpenRequest()
                case .open(let id): Task { await model.openPushRole(id) }
                case .ask, nil: break
                }
            }
            .windowCover(isPresented: pushAsk != nil, level: 2, clear: true) {
                if let ask = pushAsk {
                    PushSwitchDialog(
                        role: ask.role, sent: ask.sent, onStay: model.push.clearOpenRequest,
                        onSwitch: { Task { await model.openPushRole(ask.id, discard: true) } }
                    )
                }
            }
            .environment(\.accountEmail, model.accountEmail)
            .environment(\.tenantTimeZone, tenantTimeZone(model.memberships.active))
            .dhTheme()
            .task { await model.start() }
            // Đã vào bằng vai trò lưu trên máy: tải lại tới khi có bản mới.
            .task(id: model.memberships.stale && scenePhase == .active) {
                guard model.memberships.stale, scenePhase == .active else { return }
                await model.memberships.keepFresh(online: model.connectivity.updates())
            }
    }

    private var pushAsk: (id: String, role: String, sent: Bool)? {
        if case .ask(let id, let role, let sent) = model.pushTurn { (id, role, sent) } else { nil }
    }

    @ViewBuilder
    private var content: some View {
        if model.updateRequired {
            UpdateRequiredView()
        } else {
            switch model.route {
            case .launching:
                SplashView(failed: nil) {}
            case .failed(let offline):
                SplashView(failed: offline ? "error.offline" : "splash.loadFailed") {
                    Task { await model.retry() }
                }
            case .login(let login):
                LoginView(model: login, inviteWaiting: model.invites.state != nil)
            case .rolePicker(let picker):
                RolePickerView(model: picker, api: api, onLogout: model.requestLogout, onDeleteAccount: { model.deletingAccount = true })
            case .teacher:
                // Đổi sang vai trò hoặc tenant khác: dựng lại không gian (Lịch, sheet) theo vai trò, múi giờ và dữ liệu mới.
                TeacherSpaceView(app: model).id(model.memberships.active?.id ?? model.memberships.active?.tenantId)
            case .onboarding(let onboarding):
                OnboardingView(app: model, model: onboarding, onFinished: model.finishOnboarding)
            case .parent:
                ParentSpaceView(app: model).id(model.parentSpace)
            case .student:
                PlaceholderSpaceView(app: model)
            }
        }
    }
}

/// Hỏi trước khi đổi sang vai trò của push vừa chạm. Ở lại thì bỏ lần chạm, tin vẫn chưa đọc.
private struct PushSwitchDialog: View {
    let role: String
    let sent: Bool
    let onStay: () -> Void
    let onSwitch: () -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        let name = String(localized: Roles.name(role))
        DhDialog(onDismiss: onStay, buttons: {
            DhDialogButtons(
                dismissTitle: "discardChanges.keep", onDismiss: onStay, confirmTitle: "push.switch.confirm", onConfirm: onSwitch,
                dismissIdentifier: "push.switch.stay", confirmIdentifier: "push.switch.confirm"
            )
        }) {
            Text("push.switch.title \(name)").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text(sent ? DiscardPrompt.sent.body : "push.switch.body \(name)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }
}

/// Toast của app; màn phủ toàn màn hình tự gắn thêm một cái vì che mất cái ở gốc.
struct AppToast: View {
    let model: AppModel

    var body: some View {
        DhToast(
            text: Binding(get: { model.toast }, set: { model.toast = $0 }),
            id: model.toastId,
            action: Binding(get: { model.toastAction }, set: { model.toastAction = $0 })
        )
    }
}

/// [T00s] Splash (Figma B00a/B00b): nền lime, ký hiệu logo, tên app, khẩu hiệu;
/// lỗi tải vai trò thì có nút thử lại.
private struct SplashView: View {
    let failed: LocalizedStringKey?
    let retry: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            DhBrandMark(size: 160)
            Text("app.name").font(.largeTitle.bold())
            Text("login.slogan")
            Text("login.tagline").multilineTextAlignment(.center)
            if let failed {
                Text(failed)
                    .multilineTextAlignment(.center)
                    .padding(.top, TeachHubTokens.Dimens.spacingSection)
                // Nền lime: nút viền ink để tách khỏi nền.
                Button(action: retry) {
                    Text("retry")
                        .font(.body.weight(.semibold))
                        .frame(minWidth: 160, minHeight: 48)
                        .overlay(Capsule().stroke(colors.onPrimary, lineWidth: 2))
                }
                .buttonStyle(.plain)
                .padding(.top, TeachHubTokens.Dimens.spacingContent)
            }
        }
        .foregroundStyle(colors.onPrimary)
        .padding(TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(colors.primary.ignoresSafeArea())
    }
}

/// Bản cài thấp hơn `minSupportedVersion` (Technical Spec 5.1): chặn mọi màn.
/// shortcut: chưa có nút mở App Store vì app chưa lên store; thêm khi phát hành.
private struct UpdateRequiredView: View {
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            Text("update.title").font(.title2.bold()).multilineTextAlignment(.center)
            Text("update.body").foregroundStyle(colors.onSurfaceVariant).multilineTextAlignment(.center)
        }
        .padding(TeachHubTokens.Dimens.spacingSection)
        .dhScreen()
    }
}
