import SwiftUI

/// Gốc giao diện: đổi màn theo `AppModel.route`; bản cài quá cũ thì chặn bằng màn cập nhật.
struct RootView: View {
    let model: AppModel
    private var api: APIClient { model.api }

    var body: some View {
        content
            .overlay(alignment: .bottom) {
                DhToast(
                    text: Binding(get: { model.toast }, set: { model.toast = $0 }),
                    id: model.toastId,
                    action: Binding(get: { model.toastAction }, set: { model.toastAction = $0 })
                )
            }
            .sheet(item: Binding(get: { model.addingRole }, set: { model.addingRole = $0 })) { picker in
                RolePickerView(model: picker, api: api) { model.addingRole = nil }
            }
            .fullScreenCover(isPresented: Binding(get: { model.deletingAccount }, set: { model.deletingAccount = $0 })) {
                DeleteAccountHost(app: model)
            }
            // Đăng xuất xóa điểm danh chưa gửi trên máy này, ở mọi vai trò.
            .alert(
                model.unsyncedPrompt?.count.map { Text("logout.pending.title \($0)") } ?? Text("logout.pending.titleUnknown"),
                isPresented: Binding(get: { model.unsyncedPrompt != nil }, set: { if !$0 { model.unsyncedPrompt = nil } })
            ) {
                Button("logout.pending.stay", role: .cancel) {}
                Button("logout.pending.confirm", role: .destructive) { Task { await model.logout() } }
            } message: {
                Text("logout.pending.body")
            }
            .environment(\.accountEmail, model.accountEmail)
            .environment(\.tenantTimeZone, tenantTimeZone(model.memberships.active))
            .dhTheme()
            .task { await model.start() }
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
                LoginView(model: login)
            case .rolePicker(let picker):
                RolePickerView(model: picker, api: api, onLogout: model.requestLogout, onDeleteAccount: { model.deletingAccount = true })
            case .teacher:
                // Đổi sang tenant khác: dựng lại không gian (Lịch, sheet) theo múi giờ và dữ liệu của tenant mới.
                TeacherSpaceView(app: model).id(model.memberships.active?.tenantId)
            case .onboarding(let onboarding):
                OnboardingView(model: onboarding, onFinished: model.finishOnboarding)
            case .parent:
                ParentSpaceView(app: model)
            case .student:
                PlaceholderSpaceView(app: model)
            }
        }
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
