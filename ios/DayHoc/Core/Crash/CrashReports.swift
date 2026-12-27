import FirebaseCore
import FirebaseCrashlytics
import Foundation

/// Crashlytics gửi kèm `reason` của NSException và câu của `fatalError`, `precondition`. `reason` của thư viện hệ thống có thể
/// chứa dữ liệu người dùng nên bị bỏ. Câu Swift không lọc được: chỉ viết câu cố định, không dùng `try!` hay
/// `Dictionary(uniqueKeysWithValues:)` trên dữ liệu (câu lỗi của chúng kèm giá trị).
enum CrashReports {
    /// Bản Debug tắt gửi bằng `FirebaseCrashlyticsCollectionEnabled` trong Info-Debug.plist.
    static func configureFirebase() {
        DHScrubExceptionsAfter {
            FirebaseApp.configure()
            _ = Crashlytics.crashlytics()
        }
    }

    static func withoutReason(_ e: NSException) -> NSException { DHExceptionWithoutReason(e) }
}
