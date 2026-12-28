import SwiftUI

/// Điểm đến của T04 trong NavigationStack: `sessionId` và giờ kết thúc buổi (API T04 không trả giờ kết thúc).
/// Mở từ thông báo thì không có giờ kết thúc: `endsAt` `nil`, tiêu đề chỉ hiện giờ bắt đầu.
/// `undoKey`: "Hoàn tác" lô vừa lưu trên máy; T04 bỏ lô (chỉ khi chưa gửi) sau khi tải xong rồi hiện lại giá trị.
struct AttendanceRoute: Hashable, Identifiable {
    let sessionId: String
    let endsAt: Date?
    var undoKey: String?
    var id: String { sessionId }
}

/// Giữ `AttendanceModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct AttendanceHost: View {
    let app: AppModel
    let route: AttendanceRoute
    let timeZone: TimeZone
    let onClose: () -> Void
    let onOpenDebts: (AttendanceFollowUp) -> Void

    @State private var model: AttendanceModel
    /// [T14] Gói của bạn.
    @State private var plan = false

    /// `onUndo`: bấm "Hoàn tác" trên toast: mở lại T04 với khóa lô (T04 tự bỏ lô nếu vẫn chưa gửi).
    init(app: AppModel, route: AttendanceRoute, timeZone: TimeZone, onClose: @escaping () -> Void, onUndo: @escaping (AttendanceRoute) -> Void,
         onOpenDebts: @escaping (AttendanceFollowUp) -> Void) {
        self.app = app
        self.route = route
        self.timeZone = timeZone
        self.onClose = onClose
        self.onOpenDebts = onOpenDebts
        let services = app.attendance
        _model = State(initialValue: AttendanceModel(
            sessionId: route.sessionId,
            service: services.service,
            outbox: services.store,
            roster: services.store,
            device: services.store,
            engine: services.engine,
            connectivity: services.connectivity,
            ownerProvider: { await app.currentOwner() },
            notify: { notice in
                let text = switch notice {
                case .saved(_, let followUp?): followUpTexts(followUp).first?.title ?? String(localized: "attendance.saved")
                case .saved(let n, _) where n > 0: String(localized: "attendance.saved.notified \(n)")
                case .saved: String(localized: "attendance.saved")
                case .savedLocal: String(localized: "attendance.saved.local")
                case .stale: String(localized: "attendance.stale")
                }
                // Chỉ lô chưa từng gửi mới có "Hoàn tác" (quyết định của Owner).
                if case .savedLocal(_, let key?) = notice {
                    app.toastAction = DhToastAction(text: text, label: String(localized: "attendance.undo")) {
                        onUndo(AttendanceRoute(sessionId: route.sessionId, endsAt: route.endsAt, undoKey: key))
                    }
                }
                app.toast = text
            },
            onEnqueued: { services.onEnqueued() },
            // `deviceTime` mang offset của máy (như SyncEngine); múi giờ tenant chỉ để hiển thị.
            timeZone: .autoupdatingCurrent,
            undoKey: route.undoKey,
            onFollowUpRead: { try? await services.followUps.done($0) }
        ))
    }

    var body: some View {
        AttendanceView(model: model, endsAt: route.endsAt, timeZone: timeZone, onClose: onClose, onOpenDebts: onOpenDebts, onOpenPlan: { plan = true })
            .navigationDestination(isPresented: $plan) {
                PlanHost(app: app, onBack: { plan = false }, onMessage: { app.toast = $0 })
            }
    }
}
