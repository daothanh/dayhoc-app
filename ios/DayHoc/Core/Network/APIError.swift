import Foundation

/// Lỗi gọi API (spec Mục 5.6). Màn hình đổi sang chuỗi tiếng Việt theo `code`;
/// `message` của server chỉ là dự phòng nên không giữ.
struct APIError: Error, Equatable {
    enum Kind: Equatable {
        /// Mất mạng, không tới được máy chủ.
        case offline
        case timeout
        /// Máy chủ trả mã HTTP lỗi.
        case http
        /// Phản hồi sai hình dạng hợp đồng.
        case invalidResponse
    }

    let kind: Kind
    /// HTTP status; `nil` khi không có phản hồi.
    var status: Int?
    /// `code` trong body lỗi, xem `teachhub-backend/contracts/error_codes.json`.
    var code: String?
    /// Thời gian chờ của 429: `details.retryAfterSec`, không có thì header `Retry-After`.
    var retryAfterSec: Int?
    /// Số lần còn được nhập lại của `OTP_INVALID`: `details.attemptsLeft`.
    var attemptsLeft: Int?
    /// Lý do chi tiết: `details.reason`, vd `EMAIL_REQUIRES_OTP` của SSO Google.
    var reason: String?
    /// Lỗi theo trường của 422: `{ "endDate": ["…"] }`.
    var fieldErrors: [String: [String]] = [:]
    /// Body lỗi gốc, để feature đọc `details` riêng (vd `candidates` của học viên trùng).
    var body: Data?
    /// Request chắc chắn chưa rời máy (không có mạng, không phân giải hay kết nối được máy chủ): lệnh ghi chưa tới server.
    /// Đứt giữa chừng, hết giờ… là `false`.
    var neverLeftDevice = false

    init(kind: Kind, status: Int? = nil, code: String? = nil, retryAfterSec: Int? = nil) {
        self.kind = kind
        self.status = status
        self.code = code
        self.retryAfterSec = retryAfterSec
    }

    /// Lệnh ghi có thể đã tới server (mất mạng, hết giờ, 5xx, server đang xử lý cùng khóa, 2xx không giải mã được):
    /// thử lại phải giữ nguyên `Idempotency-Key`. 401 và 429 bị chặn trước khi server tra khóa nên không nói gì về
    /// lần gửi trước. Lỗi khác là server đã từ chối hẳn.
    var retryable: Bool {
        switch kind {
        case .offline, .timeout, .invalidResponse: true
        case .http: (status ?? 0) >= 500 || status == 401 || status == 429 || code == "IDEMPOTENCY_IN_PROGRESS"
        }
    }

    /// Được dùng dữ liệu đã lưu: mất mạng, hết giờ, 5xx. 401 thì không bao giờ: chưa làm mới được phiên vì mạng thì
    /// `APIClient` ném lỗi mạng, còn 401 là phiên bị từ chối.
    var allowsCache: Bool {
        switch kind {
        case .offline, .timeout: true
        case .http: (status ?? 0) >= 500
        case .invalidResponse: false
        }
    }

    /// Đã có dữ liệu lưu thì chỉ chờ mạng chừng này (D1).
    static let cacheWait: Duration = .seconds(5)

    /// Thông báo đầu tiên của server theo trường, nếu có.
    var firstFieldError: String? { fieldErrors.values.lazy.compactMap(\.first).first }

    /// Số nguyên trong `details.<key>` của body lỗi (vd `limit`, `current`, `attempted` của 402 giới hạn gói).
    func detailInt(_ key: String) -> Int? {
        guard let body else { return nil }
        let details = (try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["details"] as? [String: Any]
        return details?[key] as? Int
    }

    init(status: Int, body: Data, retryAfterHeader: String?) {
        let parsed = try? JSONDecoder().decode(ErrorBody.self, from: body)
        self.init(
            kind: .http,
            status: status,
            code: parsed?.code,
            retryAfterSec: parsed?.details?.retryAfterSec ?? retryAfterHeader.flatMap { Int($0) }
        )
        attemptsLeft = parsed?.details?.attemptsLeft
        reason = parsed?.details?.reason
        fieldErrors = parsed?.errors ?? [:]
        self.body = body
    }

    init(_ error: URLError) {
        self.init(kind: error.code == .timedOut ? .timeout : .offline)
        neverLeftDevice = [
            .notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed, .dataNotAllowed, .internationalRoamingOff,
        ].contains(error.code)
    }
}

/// `ErrorBody` trong openapi.json; chỉ đọc các trường app dùng.
private struct ErrorBody: Decodable {
    struct Details: Decodable {
        let retryAfterSec: Int?
        /// `OTP_INVALID` trả số lần còn được nhập; server cũ không có thì bỏ qua.
        let attemptsLeft: Int?
        /// Lý do chi tiết, vd `EMAIL_REQUIRES_OTP` khi SSO Google gặp email phải dùng OTP.
        let reason: String?
    }

    let code: String
    let details: Details?
    let errors: [String: [String]]?
}
