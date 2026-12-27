import Foundation

// DTO viết tay theo openapi.json (tag payout-accounts). Server không bao giờ trả số tài khoản đầy đủ.

struct PayoutAccountListDTO: Decodable, Sendable { let items: [PayoutAccountDTO] }

struct PayoutAccountDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    var bankBin: String
    /// `******6789`.
    var accountNoMasked: String
    var accountName: String
    var isPrimary = false
}

extension PayoutAccountDTO {
    private enum CodingKeys: String, CodingKey { case id, bankBin, accountNoMasked, accountName, isPrimary }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        bankBin = try c.decode(String.self, forKey: .bankBin)
        accountNoMasked = try c.decode(String.self, forKey: .accountNoMasked)
        accountName = try c.decode(String.self, forKey: .accountName)
        isPrimary = try c.decodeIfPresent(Bool.self, forKey: .isPrimary) ?? false
    }
}

/// In ra (log, thông báo lỗi, `dump`) chỉ có tên kiểu: số tài khoản và mã không được lọt ra ngoài.
protocol Redacted: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {}

extension Redacted {
    var description: String { "\(Self.self)" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: []) }
}

/// `id` do app sinh một lần cho cả lần nhập: xin mã mới rồi gửi lại cũng không tạo tài khoản trùng.
struct CreatePayoutRequest: Encodable, Equatable, Sendable, Redacted {
    let id: String
    let bankBin: String
    let accountNo: String
    let accountName: String
    let otpCode: String
}

/// Trường `nil` thì bỏ khỏi body; gửi trường nào xem `editBody`.
struct UpdatePayoutRequest: Encodable, Equatable, Sendable, Redacted {
    var bankBin: String?
    var accountNo: String?
    var accountName: String?
    var isPrimary: Bool?
    var otpCode: String?
}

struct DeletePayoutRequest: Encodable, Equatable, Sendable, Redacted { var otpCode: String? }

/// Một lệnh ghi.
enum PayoutWrite: Equatable, Sendable, Redacted {
    case create(CreatePayoutRequest)
    case update(id: String, UpdatePayoutRequest)
    case delete(id: String, DeletePayoutRequest)
}

struct PayoutAPI: Sendable {
    let api: APIClient

    /// Tài khoản chính đứng đầu, rồi cũ nhất trước.
    func list() async throws -> [PayoutAccountDTO] {
        let res: PayoutAccountListDTO = try await api.request("GET", "payout-accounts")
        return res.items
    }

    /// Gửi đúng một lần, `nil` = xong: 401 `OTP_INVALID` không được kéo theo gửi lại, vì mỗi lần gửi tốn một lượt nhập.
    func send(_ write: PayoutWrite, key: String, token: String) async throws -> SendFailure? {
        let headers = ["Idempotency-Key": key]
        switch write {
        case .create(let body):
            return try await api.sendOnce("POST", "payout-accounts", body: body, headers: headers, token: token, expected: 201)
        case .update(let id, let body):
            return try await api.sendOnce("PATCH", "payout-accounts/\(id)", body: body, headers: headers, token: token, expected: 200)
        case .delete(let id, let body):
            return try await api.sendOnce("DELETE", "payout-accounts/\(id)", body: body, headers: headers, token: token, expected: 204)
        }
    }
}
