import SwiftUI

/// Giữ `NotificationsModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
/// Số chưa đọc đổi thì đẩy sang Hôm nay để chấm chuông đúng ngay khi đóng màn.
/// Tin báo chuyển khoản mở T11c; push chạm lúc màn này đang mở cũng do nó nhận.
struct NotificationsHost: View {
    let app: AppModel
    let context: FeesContext
    let onClose: () -> Void
    /// Mở kỳ học phí (T10) từ thông báo `billing_ready`; `nil` = kỳ mới nhất.
    let onOpenPeriod: (String?) -> Void
    /// Điểm danh mở từ thông báo, có em cần xử lý tiền: sang Công nợ.
    let onOpenDebts: (AttendanceFollowUp) -> Void

    @State private var model: NotificationsModel
    @State private var claim: TransferClaimRoute?
    /// [T14] mở từ thông báo gói; Back về danh sách.
    @State private var plan = false
    /// [T13] mở từ thông báo thuế; Back về danh sách.
    @State private var tax: ComplianceRoute?
    /// [T04] mở từ thông báo buổi học; Back về danh sách.
    @State private var attendance: AttendanceRoute?
    /// Kỳ vừa chạm khi còn lệnh đang gửi: gửi xong mới mở (hoặc hỏi), như `AppModel.pushTurn`.
    @State private var waitingPeriod: PeriodTarget?
    /// Kỳ chờ người dùng đồng ý bỏ nội dung chưa lưu ở màn bên dưới.
    @State private var askPeriod: PeriodTarget?
    @Environment(\.dhColors) private var colors
    /// Push chạm khi đang xem một lần báo: màn Thông báo khác chồng lên, không đóng việc đang làm.
    @State private var over = false

    init(
        app: AppModel, context: FeesContext, onClose: @escaping () -> Void,
        onOpenPeriod: @escaping (String?) -> Void = { _ in }, onOpenDebts: @escaping (AttendanceFollowUp) -> Void = { _ in }
    ) {
        self.app = app
        self.context = context
        self.onClose = onClose
        self.onOpenPeriod = onOpenPeriod
        self.onOpenDebts = onOpenDebts
        let today = app.today
        let memberships = app.memberships
        let m = NotificationsModel(source: NotificationsAPI(api: app.api), timeZone: today.timeZone, membershipId: memberships.active?.id)
        m.onUnreadChange = { [weak today] in today?.setUnread($0) }
        m.onError = { [weak memberships] in memberships?.onRoleError($0) }
        _model = State(initialValue: m)
    }

    var body: some View {
        NotificationsView(
            model: model,
            onClose: onClose,
            onOpen: open,
            onError: { app.toast = String(localized: "notifications.refreshFailed") }
        )
        .navigationDestination(item: $claim) { route in
            TransferClaimHost(context: context, route: route, onClose: { claim = nil })
        }
        .navigationDestination(isPresented: $plan) {
            PlanHost(app: app, onBack: { plan = false }, onMessage: { app.toast = $0 })
        }
        .navigationDestination(item: $tax) { route in
            ComplianceHost(app: app, context: context, year: route.year, onBack: { tax = nil })
        }
        .navigationDestination(item: $attendance) { route in
            AttendanceHost(
                app: app, route: route, timeZone: model.timeZone, onClose: { attendance = nil },
                onUndo: { attendance = $0 }, onOpenDebts: onOpenDebts
            )
        }
        .overlay {
            if let target = askPeriod { discardDialog(UnsavedChanges.shared.prompt ?? .form, target) }
        }
        .onChange(of: UnsavedChanges.shared.saving, openWaitingPeriod)
        .onChange(of: app.push.openRequested(for: Roles.teacher), initial: true, takePush)
        .notificationsCover(app: app, context: context, isPresented: $over, onOpenPeriod: onOpenPeriod, onOpenDebts: onOpenDebts)
    }

    private func open(_ item: NotificationItem) {
        waitingPeriod = nil
        if let target = item.claim, claim == nil {
            claim = TransferClaimRoute(invoiceId: target.invoiceId, claimId: target.claimId)
        } else if item.plan {
            plan = true
        } else if let year = item.tax, tax == nil {
            tax = ComplianceRoute(year: year)
        } else if let sessionId = item.attendance, attendance == nil {
            attendance = AttendanceRoute(sessionId: sessionId, endsAt: nil)
        } else if let target = item.period {
            waitingPeriod = target
            openWaitingPeriod()
        }
    }

    /// Mở kỳ là đóng mọi màn bên dưới: đang gửi thì chờ, còn gì chưa lưu thì hỏi trước.
    private func openWaitingPeriod() {
        guard let target = waitingPeriod, !UnsavedChanges.shared.saving else { return }
        waitingPeriod = nil
        if UnsavedChanges.shared.prompt == nil { onOpenPeriod(target.periodId) } else { askPeriod = target }
    }

    private func discardDialog(_ prompt: DiscardPrompt, _ target: PeriodTarget) -> some View {
        DhDialog(onDismiss: { askPeriod = nil }, buttons: {
            DhDialogButtons(
                dismissTitle: prompt.stay, onDismiss: { askPeriod = nil }, confirmTitle: prompt.discard,
                onConfirm: {
                    askPeriod = nil
                    onOpenPeriod(target.periodId)
                },
                dismissIdentifier: "notifications.discard.stay", confirmIdentifier: "notifications.discard.confirm"
            )
        }) {
            Text(prompt.title).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text(prompt.body).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }

    private func takePush() {
        // Không gian giáo viên đã nhận lần chạm trước khi mở màn này: vẫn còn mã tin để lấy. Chỉ chừa push của vai trò khác.
        guard !over, !app.push.openNotificationsRequested || app.push.openRequested(for: Roles.teacher) else { return }
        if claim != nil || plan || tax != nil || attendance != nil {
            over = app.push.consumeOpenRequest()
        } else {
            _ = app.push.consumeOpenRequest()
            if let id = app.push.takeNotificationId() { Task { await model.openPushed(id) } }
        }
    }
}

extension EnvironmentValues {
    /// `AppModel.coverCloses`; màn chi tiết dùng làm `id` của `.task` tải dữ liệu.
    @Entry var coverCloses = 0
}

extension View {
    /// Màn Thông báo phủ lên mọi thứ đang mở (hóa đơn, điểm danh, sheet đang nhập, lần báo đang gửi…), đóng thì về đúng chỗ cũ.
    func notificationsCover(
        app: AppModel, context: FeesContext, isPresented: Binding<Bool>,
        onOpenPeriod: @escaping (String?) -> Void = { _ in }, onOpenDebts: @escaping (AttendanceFollowUp) -> Void = { _ in }
    ) -> some View {
        windowCover(isPresented: isPresented.wrappedValue, onDismiss: { app.coverCloses += 1 }) {
            NotificationsCover(app: app, context: context, onClose: { isPresented.wrappedValue = false }, onOpenPeriod: onOpenPeriod, onOpenDebts: onOpenDebts)
        }
    }
}

private struct NotificationsCover: View {
    let app: AppModel
    let context: FeesContext
    let onClose: () -> Void
    let onOpenPeriod: (String?) -> Void
    let onOpenDebts: (AttendanceFollowUp) -> Void

    var body: some View {
        NavigationStack {
            NotificationsHost(app: app, context: context, onClose: onClose, onOpenPeriod: onOpenPeriod, onOpenDebts: onOpenDebts)
        }
        .overlay(alignment: .bottom) { AppToast(model: app) }
        .environment(\.coverCloses, app.coverCloses)
    }
}
