import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (billing_list, billing_get, billing_issue).
// Chỉ khai trường màn Học phí dùng; JSONDecoder bỏ qua trường lạ.

/// Nguồn dữ liệu của tab Học phí giáo viên; test thay bằng bản giả. Lệnh ghi nhận `key` = `Idempotency-Key`.
protocol FeesDataSource: Sendable {
    /// Kỳ mới nhất trước; `nil` khi chưa có kỳ nào (kỳ do tác vụ nền tạo).
    func latestPeriod() async throws -> BillingPeriodDTO?
    /// `status`: một giá trị `InvoiceStatus`, `nil` = mọi trạng thái.
    func invoices(periodId: String, page: Int, status: String?) async throws -> InvoicePageDTO
    func issue(periodId: String, _ body: IssueRequest, key: String) async throws -> IssueResultDTO
}

let feesPageSize = 20

/// Tiền là số nguyên VND. `status` drafting | closed; ngày dạng `YYYY-MM-DD`.
struct BillingPeriodDTO: Decodable, Equatable, Sendable {
    let id: String
    let periodMonth: String
    let closeDate: String
    let dueDate: String
    let status: String
    var draftCount: Int
    let issuedCount: Int
    let draftTotalAmount: Int
    let issuedTotalAmount: Int
}

struct BillingPeriodPageDTO: Decodable, Sendable {
    let items: [BillingPeriodDTO]
}

/// Trường của kỳ lấy ở danh sách kỳ; ở đây chỉ đọc trang hóa đơn.
struct BillingPeriodDetailDTO: Decodable, Sendable {
    let invoices: InvoicePageDTO
}

struct InvoicePageDTO: Decodable, Equatable, Sendable {
    let items: [InvoiceSummaryDTO]
    let total: Int
    let page: Int
}

/// `code` `nil` khi còn bản nháp. `status` lạ coi như `issued` (`rowStatus`).
struct InvoiceSummaryDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    var code: String?
    let status: String
    let studentId: String
    let studentName: String
    let totalAmount: Int
}

/// `invoiceIds` luôn có trong body (contract bắt buộc), `nil` = chốt mọi bản nháp của kỳ: mã hóa `null` tường minh.
struct IssueRequest: Encodable, Equatable, Sendable {
    let invoiceIds: [String]?

    private enum CodingKeys: String, CodingKey { case invoiceIds }

    func encode(to encoder: any Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(invoiceIds, forKey: .invoiceIds)
    }
}

struct IssueResultDTO: Decodable, Equatable, Sendable {
    let issuedCount: Int
    var skipped: [IssueSkippedDTO] = []
    let totalAmount: Int
}

/// `reason` ZERO_AMOUNT | NOT_DRAFT.
struct IssueSkippedDTO: Decodable, Equatable, Sendable {
    let invoiceId: String
    let studentName: String
    let reason: String
}

struct FeesAPI: FeesDataSource {
    let api: APIClient

    func latestPeriod() async throws -> BillingPeriodDTO? {
        let page: BillingPeriodPageDTO = try await api.request("GET", "billing-periods", query: [
            URLQueryItem(name: "page", value: "1"), URLQueryItem(name: "pageSize", value: "1"),
        ])
        return page.items.first
    }

    func invoices(periodId: String, page: Int, status: String?) async throws -> InvoicePageDTO {
        var query = [URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "pageSize", value: String(feesPageSize))]
        if let status { query.append(URLQueryItem(name: "status", value: status)) }
        let detail: BillingPeriodDetailDTO = try await api.request("GET", "billing-periods/\(periodId)", query: query)
        return detail.invoices
    }

    func issue(periodId: String, _ body: IssueRequest, key: String) async throws -> IssueResultDTO {
        try await api.request("POST", "billing-periods/\(periodId)/issue", body: body, headers: ["Idempotency-Key": key])
    }
}
