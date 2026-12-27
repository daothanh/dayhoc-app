import SwiftUI

@main
struct DayHocApp: App {
    /// Khi chạy test, app chỉ làm host: không đọc Keychain, không gọi API thật.
    private static let isTestHost = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var model: AppModel? = DayHocApp.makeModel()

    var body: some Scene {
        WindowGroup {
            Group {
                if let model { RootView(model: model) }
            }
            // Link mời, còn lại là Google Sign-In mở lại app bằng URL scheme. Link có mã bí mật: không ghi log.
            .onOpenURL { url in
                if model?.invites.open(url.absoluteString) != true { _ = GoogleSignInSupport.handle(url) }
            }
            .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                model?.invites.open(activity.webpageURL?.absoluteString)
            }
        }
    }

    /// UI test (`-uiTestMode <mode>`): khởi động thẳng với máy chủ giả trong tiến trình, xóa trạng thái đã lưu
    /// để mỗi bài test độc lập. Không có launch argument thì giữ nguyên hành vi cũ.
    private static func makeModel() -> AppModel? {
        #if DEBUG
        if let mode = UITestLaunch.mode {
            UITestLaunch.resetPersistedState()
            let model = AppModel(env: .uiTest(mode: mode))
            UITestSignals.observe { model.invites.open($0) }
            return model
        }
        #endif
        guard !isTestHost else { return nil }
        let model = AppModel(env: .live())
        // Phải đăng ký trước khi app chạy xong khởi động.
        model.attendance.registerBackgroundTask()
        return model
    }
}
