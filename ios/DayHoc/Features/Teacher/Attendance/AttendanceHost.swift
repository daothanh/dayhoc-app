import SwiftUI

/// Điểm đến của T04 trong NavigationStack: `sessionId` và giờ kết thúc buổi (API T04 không trả giờ kết thúc).
/// `restore`: mutation của lô vừa "Hoàn tác", T04 hiện lại thành thay đổi chưa lưu.
struct AttendanceRoute: Hashable, Identifiable {
    let sessionId: String
    let endsAt: Date
    var restore: [OutboxMutation] = []
    var id: String { sessionId }
}

/// Giữ `AttendanceModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct AttendanceHost: View {
    let route: AttendanceRoute
    let timeZone: TimeZone
    let onClose: () -> Void

    @State private var model: AttendanceModel

    /// `onUndone`: lô vừa lưu trên máy đã được "Hoàn tác": mở lại T04 với route kèm giá trị cũ.
    init(app: AppModel, route: AttendanceRoute, timeZone: TimeZone, onClose: @escaping () -> Void, onUndone: @escaping (AttendanceRoute) -> Void) {
        self.route = route
        self.timeZone = timeZone
        self.onClose = onClose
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
                case .saved(_, let names) where !names.isEmpty:
                    String(localized: "attendance.saved.rejected \(names.joined(separator: ", "))")
                case .saved(let n, _) where n > 0: String(localized: "attendance.saved.notified \(n)")
                case .saved: String(localized: "attendance.saved")
                case .savedLocal: String(localized: "attendance.saved.local")
                case .stale: String(localized: "attendance.stale")
                }
                if case .savedLocal(_, let key) = notice {
                    // Chỉ lô còn chờ gửi mới hoàn tác được (quyết định của Owner); lô đã lên server thì báo và thôi.
                    app.toastAction = ToastAction(text: text, label: String(localized: "attendance.undo")) {
                        Task { @MainActor in
                            do {
                                if let b = try await services.engine.cancelPending(idempotencyKey: key) {
                                    onUndone(AttendanceRoute(sessionId: route.sessionId, endsAt: route.endsAt, restore: b.mutations))
                                } else {
                                    app.toast = String(localized: "attendance.undo.tooLate")
                                }
                            } catch {
                                // Xóa outbox lỗi: lô vẫn còn, sẽ được gửi; báo chứ không nuốt.
                                app.toast = String(localized: "attendance.error.discard")
                            }
                        }
                    }
                }
                app.toast = text
            },
            onEnqueued: { services.onEnqueued() },
            timeZone: timeZone,
            restore: route.restore
        ))
    }

    var body: some View {
        AttendanceView(model: model, endsAt: route.endsAt, timeZone: timeZone, onClose: onClose)
    }
}
