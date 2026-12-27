import Foundation
import Observation

/// Logic thuần của push (không import Firebase) để test được.
enum PushPayload {
    /// Backend luôn gửi `data.notificationId`: có thì chạm vào thông báo sẽ mở màn Thông báo.
    static func opensNotifications(_ userInfo: [AnyHashable: Any]) -> Bool {
        notificationId(userInfo) != nil
    }

    static func notificationId(_ userInfo: [AnyHashable: Any]) -> String? {
        (userInfo["notificationId"] as? String).flatMap { $0.isEmpty ? nil : $0 }
    }
}

/// Chống gửi lại cùng một token trong một phiên: chỉ `claim` được khi (người dùng, token) khác lần đã đăng ký.
struct PushRegistrationState {
    private var registered: String?

    mutating func claim(userId: String, token: String) -> Bool {
        let key = "\(userId)|\(token)"
        guard registered != key else { return false }
        registered = key
        return true
    }

    /// Gửi lỗi hoặc đăng xuất: lần sau được thử lại.
    mutating func reset() { registered = nil }
}

/// Cầu nối giữa AppDelegate (UIKit/Firebase) và AppModel. Là singleton vì UIKit tạo delegate trước AppModel;
/// token và lần chạm đến sớm vẫn được giữ lại cho đến khi AppModel gắn móc.
@Observable @MainActor
final class PushController {
    static let shared = PushController()

    private(set) var fcmToken: String?
    /// Có lần chạm vào thông báo chờ mở màn Thông báo; không gian giáo viên tiêu thụ một lần.
    private(set) var openNotificationsRequested = false
    /// `type` của push vừa chạm; `nil` = không rõ.
    private(set) var openNotificationsType: String?
    /// `notificationId` của push vừa chạm; màn Thông báo tìm tin rồi lấy đi.
    private(set) var openNotificationId: String?

    @ObservationIgnored var onToken: (() -> Void)?
    @ObservationIgnored var onForegroundPush: (() -> Void)?
    /// `nil` (chưa gắn) coi như đã đăng nhập: chạm lúc app khởi động nguội đến trước AppModel.
    @ObservationIgnored var isLoggedIn: (() -> Bool)?

    func receive(token: String?) {
        fcmToken = token
        if token != nil { onToken?() }
    }

    func foregroundPushArrived() { onForegroundPush?() }

    func tapped(opensNotifications: Bool, type: String? = nil, notificationId: String? = nil) {
        guard opensNotifications, isLoggedIn?() ?? true else { return }
        openNotificationsType = type
        openNotificationId = notificationId
        openNotificationsRequested = true
    }

    /// Có lần chạm push dành cho `role`; loại không rõ vai trò thì không gian nào đang mở cũng nhận.
    /// Push của vai trò khác để nguyên cho không gian đó mở khi người dùng chuyển sang.
    /// shortcut: chưa tự đổi vai trò như Android (PushTapEffect), port khi có người hai vai trò gặp.
    func openRequested(for role: String) -> Bool {
        openNotificationsRequested && [nil, role].contains(notificationRole(openNotificationsType))
    }

    func consumeOpenRequest() -> Bool {
        defer { openNotificationsRequested = false }
        return openNotificationsRequested
    }

    func takeNotificationId() -> String? {
        defer { openNotificationId = nil }
        return openNotificationId
    }

    /// Hết phiên: tin của tài khoản cũ không được mở ở tài khoản sau.
    func clearOpenRequest() {
        openNotificationsRequested = false
        openNotificationId = nil
    }
}

struct PushRegisterBody: Encodable, Sendable {
    let userId: String
    let deviceToken: String
    var platform = "ios"
}

struct PushUnregisterBody: Encodable, Sendable {
    let userId: String
    let deviceToken: String
}
