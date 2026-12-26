import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (billing_list, billing_get, billing_issue, billing_invoice,
// billing_adjust, billing_voidInvoice).
// Chỉ khai trường màn Học phí dùng; JSONDecoder bỏ qua trường lạ.

/// Nguồn dữ liệu của tab Học phí giáo viên; test thay bằng bản giả. Lệnh ghi nhận `key` = `Idempotency-Key`.
protocol FeesDataSource: Sendable {
    /// Kỳ mới nhất trước; `nil` khi chưa có kỳ nào (kỳ do tác vụ nền tạo).
    func latestPeriod() async throws -> BillingPeriodDTO?
    /// `status`: một giá trị `InvoiceStatus`, `nil` = mọi trạng thái.
    func invoices(periodId: String, page: Int, status: String?) async throws -> InvoicePageDTO
    func issue(periodId: String, _ body: IssueRequest, key: String) async throws -> IssueResultDTO
    func invoice(id: String) async throws -> TeacherInvoiceDTO
    /// Chỉ bản nháp; trả hóa đơn đã tính lại.
    func adjust(invoiceId: String, _ body: AdjustmentRequest, key: String) async throws -> TeacherInvoiceDTO
    /// Chỉ hóa đơn `issued` chưa có khoản thu.
    func voidInvoice(invoiceId: String, _ body: VoidInvoiceRequest, key: String) async throws -> VoidInvoiceResultDTO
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

/// Hóa đơn của giáo viên (`Invoice`). `remainingAmount` 0 khi bản nháp hoặc đã hủy; `code` `nil` khi bản nháp.
struct TeacherInvoiceDTO: Decodable, Equatable, Sendable {
    let id: String
    let periodMonth: String
    var code: String?
    var status: String
    let studentName: String
    var totalAmount: Int
    var paidAmount = 0
    var carriedAmount = 0
    var remainingAmount = 0
    let dueDate: String
    var voidedAt: String?
    var voidReason: String?
    var installmentNo: Int?
    var installmentCount: Int?
    var lines: [InvoiceLineDTO] = []
    var periodId: String?
    /// Hóa đơn đã hủy mà hóa đơn này thay thế.
    var replacesInvoiceId: String?
    /// Hóa đơn thay thế, khi hóa đơn này đã hủy kèm tạo lại.
    var replacementInvoiceId: String?
}

/// `amount` có dấu (giảm trừ âm, buổi không tính 0). `kind` lạ hiện như dòng thường (`LineKind.other`).
struct InvoiceLineDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let kind: String
    let description: String
    let amount: Int
    var charged = true
    var notChargedReason: String?
    var sessionDate: String?
    var className: String?
    var adjustmentReason: String?
}

/// `kind` luôn gửi: `manual_adjustment` (giảm trừ, số âm) hoặc `surcharge` (phụ thu, số dương).
struct AdjustmentRequest: Encodable, Equatable, Sendable {
    let amount: Int
    let description: String
    let adjustmentReason: String
    let kind: String
}

/// `createReplacementDraft` `nil` (chỉ hủy) thì không có trong body. Server cũ trả 422 khi nhận `true`, hóa đơn chưa bị hủy.
struct VoidInvoiceRequest: Encodable, Equatable, Sendable {
    let reason: String
    var createReplacementDraft: Bool?
}

struct VoidInvoiceResultDTO: Decodable, Sendable {
    let invoice: TeacherInvoiceDTO
    var replacementInvoiceId: String?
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

    func invoice(id: String) async throws -> TeacherInvoiceDTO {
        try await api.request("GET", "invoices/\(id)")
    }

    func adjust(invoiceId: String, _ body: AdjustmentRequest, key: String) async throws -> TeacherInvoiceDTO {
        try await api.request("POST", "invoices/\(invoiceId)/adjustments", body: body, headers: ["Idempotency-Key": key])
    }

    func voidInvoice(invoiceId: String, _ body: VoidInvoiceRequest, key: String) async throws -> VoidInvoiceResultDTO {
        try await api.request("POST", "invoices/\(invoiceId)/void", body: body, headers: ["Idempotency-Key": key])
    }
}
