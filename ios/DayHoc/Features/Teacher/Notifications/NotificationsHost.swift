import SwiftUI

/// Giữ `NotificationsModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
/// Số chưa đọc đổi thì đẩy sang Hôm nay để chấm chuông đúng ngay khi đóng màn.
struct NotificationsHost: View {
    let onClose: () -> Void
    let onError: () -> Void

    @State private var model: NotificationsModel

    init(app: AppModel, onClose: @escaping () -> Void, onError: @escaping () -> Void) {
        self.onClose = onClose
        self.onError = onError
        let today = app.today
        let m = NotificationsModel(source: NotificationsAPI(api: app.api), timeZone: today.timeZone)
        m.onUnreadChange = { [weak today] in today?.setUnread($0) }
        _model = State(initialValue: m)
    }

    var body: some View {
        NotificationsView(model: model, onClose: onClose, onError: onError)
    }
}
