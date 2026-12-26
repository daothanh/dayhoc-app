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
    /// Push chạm khi đang xem một lần báo: màn Thông báo khác chồng lên, không đóng việc đang làm.
    @State private var over = false

    init(app: AppModel, context: FeesContext, onClose: @escaping () -> Void) {
        self.app = app
        self.context = context
        self.onClose = onClose
        let today = app.today
        let m = NotificationsModel(source: NotificationsAPI(api: app.api), timeZone: today.timeZone)
        m.onUnreadChange = { [weak today] in today?.setUnread($0) }
        _model = State(initialValue: m)
    }

    var body: some View {
        NotificationsView(
            model: model,
            onClose: onClose,
            onOpen: { if let target = $0.claim, claim == nil { claim = TransferClaimRoute(invoiceId: target.invoiceId, claimId: target.claimId) } },
            onError: { app.toast = String(localized: "notifications.refreshFailed") }
        )
        .navigationDestination(item: $claim) { route in
            TransferClaimHost(context: context, route: route, onClose: { claim = nil })
        }
        .onChange(of: app.push.openNotificationsRequested, initial: true, takePush)
        .notificationsCover(app: app, context: context, isPresented: $over)
    }

    private func takePush() {
        if over { return }
        if claim != nil {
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
    /// Màn Thông báo phủ lên mọi thứ đang mở (hóa đơn, điểm danh, lần báo đang gửi…), đóng thì về đúng chỗ cũ.
    func notificationsCover(app: AppModel, context: FeesContext, isPresented: Binding<Bool>) -> some View {
        fullScreenCover(isPresented: isPresented, onDismiss: { app.coverCloses += 1 }) {
            NavigationStack { NotificationsHost(app: app, context: context, onClose: { isPresented.wrappedValue = false }) }
                .overlay(alignment: .bottom) { AppToast(model: app) }
        }
    }
}
