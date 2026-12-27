import Foundation

/// Các phụ thuộc dùng chung của app, tạo một lần ở `DayHocApp` và truyền qua init (ADR Mục 3).
struct AppEnvironment: Sendable {
    let api: APIClient
    let auth: AuthRepository
    /// Luồng Google Sign-In; `nil` ở test và UI test vì không dựng SDK/UI.
    let google: (any GoogleIdTokenProvider)?
    /// CSDL ngoại tuyến, SyncEngine và tác vụ nền của điểm danh; CSDL chỉ mở khi dùng lần đầu.
    let attendance: AttendanceServices
    /// Trạng thái mạng của máy, dùng chung (một bộ theo dõi; có mạng lại thì điểm danh tự đồng bộ).
    let connectivity: any ConnectivityMonitor

    init(
        api: APIClient, tokenStore: any TokenStore, google: (any GoogleIdTokenProvider)? = nil, connectivity: (any ConnectivityMonitor)? = nil,
        attendance: AttendanceServices? = nil
    ) {
        self.api = api
        auth = AuthRepository(api: api, tokenStore: tokenStore)
        self.google = google
        let attendance = attendance ?? AttendanceServices(api: api, tokenStore: tokenStore)
        self.attendance = attendance
        self.connectivity = connectivity ?? attendance.connectivity
    }

    /// Phản hồi API có tên học sinh, số tiền: không ghi ra Cache.db, nơi không mã hóa và không ai dọn.
    static func sessionConfiguration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 30
        configuration.urlCache = nil
        return configuration
    }

    /// Bản chạy thật: `API_URL` lấy từ Info.plist (giá trị đặt trong `Config/*.xcconfig`).
    @MainActor
    static func live() -> AppEnvironment {
        let info = Bundle.main.infoDictionary ?? [:]
        guard let raw = info["API_URL"] as? String, let baseURL = URL(string: raw) else {
            fatalError("Thiếu API_URL trong Info.plist, xem Config/*.xcconfig")
        }
        let version = info["CFBundleShortVersionString"] as? String ?? "0"
        // Bản cũ đã ghi phản hồi ra Cache.db.
        URLCache.shared.removeAllCachedResponses()
        let tokenStore = KeychainTokenStore()
        let api = APIClient(
            baseURL: baseURL,
            session: URLSession(configuration: sessionConfiguration()),
            tokenStore: tokenStore,
            clientInfo: "teachhub-app/\(version) (ios)"
        )
        return AppEnvironment(api: api, tokenStore: tokenStore, google: GoogleSignInProvider())
    }
}
