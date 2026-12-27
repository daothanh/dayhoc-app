import SwiftUI

/// Giữ `NotificationsModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
/// Số chưa đọc đổi thì đẩy sang Hôm nay để chấm chuông đúng ngay khi đóng màn.
/// Tin báo chuyển khoản mở T11c; push chạm lúc màn này đang mở cũng do nó nhận.
struct NotificationsHost: View {
    let app: AppModel
    let context: FeesContext
    let onClose: () -> Void

    @State private var model: NotificationsModel
    @State private var claim: TransferClaimRoute?
    /// [T14] mở từ thông báo gói; Back về danh sách.
    @State private var plan = false
    /// [T13] mở từ thông báo thuế; Back về danh sách.
    @State private var tax: ComplianceRoute?
    /// Push chạm khi đang xem một lần báo: màn Thông báo khác chồng lên, không đóng việc đang làm.
    @State private var over = false

    init(app: AppModel, context: FeesContext, onClose: @escaping () -> Void) {
        self.app = app
        self.context = context
        self.onClose = onClose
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
        .onChange(of: app.push.openNotificationsRequested, initial: true, takePush)
        .notificationsCover(app: app, context: context, isPresented: $over)
    }

    private func open(_ item: NotificationItem) {
        if let target = item.claim, claim == nil {
            claim = TransferClaimRoute(invoiceId: target.invoiceId, claimId: target.claimId)
        } else if item.plan {
            plan = true
        } else if let year = item.tax, tax == nil {
            tax = ComplianceRoute(year: year)
        }
    }

    private func takePush() {
        if over { return }
        if claim != nil || plan || tax != nil {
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
    func notificationsCover(app: AppModel, context: FeesContext, isPresented: Binding<Bool>) -> some View {
        windowCover(isPresented: isPresented.wrappedValue, onDismiss: { app.coverCloses += 1 }) {
            NotificationsCover(app: app, context: context, onClose: { isPresented.wrappedValue = false })
        }
    }
}

private struct NotificationsCover: View {
    let app: AppModel
    let context: FeesContext
    let onClose: () -> Void

    var body: some View {
        NavigationStack { NotificationsHost(app: app, context: context, onClose: onClose) }
            .overlay(alignment: .bottom) { AppToast(model: app) }
            .environment(\.coverCloses, app.coverCloses)
    }
}
