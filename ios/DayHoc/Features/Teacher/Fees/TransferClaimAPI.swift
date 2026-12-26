import Foundation

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (danh sách, xử lý báo chuyển khoản). Chỉ khai trường app dùng.

/// Nguồn dữ liệu của mục "Phụ huynh báo đã chuyển" (T11) và màn xử lý lần báo (T11c); test thay bằng bản giả.
protocol TransferClaimDataSource: Sendable {
    /// Lần báo đang chờ của cả không gian, mới trước.
    func pendingClaims(page: Int) async throws -> PendingClaimPageDTO
    /// Mọi lần báo của một hóa đơn, mới trước.
    func claims(invoiceId: String) async throws -> [ClaimDTO]
    func invoice(id: String) async throws -> TeacherInvoiceDTO
    func studentDebt(studentId: String) async throws -> StudentDebtDTO
    /// Mọi khoản thu của hóa đơn, gồm cả đã hủy.
    func payments(invoiceId: String) async throws -> [DebtPaymentDTO]
    /// Server chỉ xử lý một lần báo một lần. Từ chối: 409 `CONFLICT_STALE` (đã xử lý), `INVOICE_NOT_PAYABLE` (lần báo vẫn chờ).
    /// Không tự gửi lại: đứt giữa chừng thì tải lại lần báo để biết kết quả. Trả trạng thái mới của lần báo.
    func resolve(claimId: String, key: String, _ body: ResolveClaimRequest) async throws -> String
}

/// Trần của server.
let claimsPageSize = 100

struct PendingClaimPageDTO: Decodable, Equatable, Sendable {
    let items: [PendingClaimDTO]
    let total: Int
}

/// Một dòng ở mục báo chuyển khoản của T11. `amount` là số phụ huynh khai.
struct PendingClaimDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let invoiceId: String
    let amount: Int
    let createdAt: String
    let periodMonth: String
    let studentName: String
}

struct ClaimActorDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
}

/// `status` `pending` | `confirmed` | `rejected`, lạ coi như `pending`. `amount` là số phụ huynh khai, không phải số đã ghi.
struct ClaimDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    var status: String
    let amount: Int
    var note: String?
    let receiptFileId: String
    var claimedBy: ClaimActorDTO?
    var createdAt: String
    var resolvedAt: String?
    var resolvedBy: ClaimActorDTO?
    var rejectReason: String?
    /// Khoản thu sinh ra khi `confirmed`.
    var paymentId: String?
}

/// Trường `nil` không có trong JSON.
struct ResolveClaimRequest: Encodable, Equatable, Sendable {
    let decision: String
    var amount: Int?
    var paidOn: String?
    var reason: String?
}

private struct ItemsDTO<Item: Decodable>: Decodable { let items: [Item] }

/// Chỉ đọc trạng thái: đọc thừa trường thì một thay đổi nhỏ của server biến lần xử lý thành công thành "chưa rõ".
private struct ResolveClaimResultDTO: Decodable {
    struct Claim: Decodable { let status: String }

    let claim: Claim
}

struct TransferClaimAPI: TransferClaimDataSource {
    let api: APIClient

    func pendingClaims(page: Int) async throws -> PendingClaimPageDTO {
        try await api.request("GET", "payment-claims", query: [
            URLQueryItem(name: "status", value: "pending"), URLQueryItem(name: "page", value: String(page)),
            URLQueryItem(name: "pageSize", value: String(claimsPageSize)),
        ])
    }

    func claims(invoiceId: String) async throws -> [ClaimDTO] {
        let list: ItemsDTO<ClaimDTO> = try await api.request("GET", "invoices/\(invoiceId)/payment-claims")
        return list.items
    }

    func invoice(id: String) async throws -> TeacherInvoiceDTO { try await api.request("GET", "invoices/\(id)") }

    func studentDebt(studentId: String) async throws -> StudentDebtDTO { try await api.request("GET", "receivables/\(studentId)") }

    func payments(invoiceId: String) async throws -> [DebtPaymentDTO] {
        let list: ItemsDTO<DebtPaymentDTO> = try await api.request("GET", "invoices/\(invoiceId)/payments")
        return list.items
    }

    func resolve(claimId: String, key: String, _ body: ResolveClaimRequest) async throws -> String {
        let result: ResolveClaimResultDTO = try await api.postMoney("payment-claims/\(claimId)/resolve", payload: JSONEncoder().encode(body), key: key)
        return result.claim.status
    }
}
