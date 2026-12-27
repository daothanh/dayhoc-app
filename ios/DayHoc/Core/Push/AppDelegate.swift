import FirebaseCore
import FirebaseMessaging
import OSLog
import UIKit
import UserNotifications

private let log = Logger(subsystem: "vn.dayhoc.app", category: "push")

/// Firebase chỉ bật khi bản build có `GoogleService-Info.plist` (CI không có) và không phải chạy test.
enum FirebasePush {
    private static let inTest = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil || UITestLaunch.mode != nil

    /// Gọi một lần lúc khởi động; trả về `true` nếu đã cấu hình.
    static func configureIfPossible() -> Bool {
        guard !inTest else { return false }
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else {
            log.info("Thiếu GoogleService-Info.plist: bỏ qua push, Crashlytics")
            return false
        }
        CrashReports.configureFirebase()
        return true
    }

    static var isConfigured: Bool { FirebaseApp.app() != nil }

    static func deleteToken() async {
        guard isConfigured else { return }
        // shortcut: deleteToken() deprecated từ SDK 12.19 (hướng FID); backend vẫn nhận FCM token, đổi khi SDK bỏ hẳn.
        try? await Messaging.messaging().deleteToken()
    }
}

/// APNs + FCM. Swizzling của Firebase để mặc định (bật); `apnsToken` vẫn gán tay cho chắc.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate, MessagingDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        if FirebasePush.configureIfPossible() {
            UNUserNotificationCenter.current().delegate = self
            Messaging.messaging().delegate = self
        }
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Messaging.messaging().apnsToken = deviceToken
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: any Error) {
        log.error("Đăng ký APNs lỗi: \(error.localizedDescription)")
    }

    nonisolated func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        Task { @MainActor in PushController.shared.receive(token: fcmToken) }
    }

    /// Đang mở app: vẫn hiện banner + âm + vào danh sách, và tải lại chấm chuông.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        await MainActor.run { PushController.shared.foregroundPushArrived() }
        return [.banner, .sound, .list]
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let userInfo = response.notification.request.content.userInfo
        let opens = PushPayload.opensNotifications(userInfo)
        let type = userInfo["type"] as? String
        let id = PushPayload.notificationId(userInfo)
        await MainActor.run { PushController.shared.tapped(opensNotifications: opens, type: type, notificationId: id) }
    }
}

/// Xin quyền một lần rồi đăng ký APNs. Đã từ chối thì không hỏi lại.
enum PushPermission {
    @MainActor
    static func requestAndRegister() async {
        guard FirebasePush.isConfigured else { return }
        let center = UNUserNotificationCenter.current()
        var status = await center.notificationSettings().authorizationStatus
        if status == .notDetermined {
            _ = try? await center.requestAuthorization(options: [.alert, .badge, .sound])
            status = await center.notificationSettings().authorizationStatus
        }
        guard status == .authorized || status == .provisional || status == .ephemeral else { return }
        UIApplication.shared.registerForRemoteNotifications()
    }
}
