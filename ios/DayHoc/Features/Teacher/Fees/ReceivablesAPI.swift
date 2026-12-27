import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (receivables_list, receivables_get, hủy khoản thu, gửi lời nhắc).
// Chỉ khai trường màn Công nợ dùng; JSONDecoder bỏ qua trường lạ.

/// Nguồn dữ liệu của mục Công nợ (T11) và Công nợ của học sinh (T11d); test thay bằng bản giả.
protocol ReceivablesDataSource: Sendable {
    /// Mỗi dòng một học viên còn nợ. `summary` không theo `agingBucket` và `overdue`. `overdue` chỉ nhận `"true"`, `nil` = không lọc.
    func receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?) async throws -> ReceivablesDTO
    /// Học viên hết nợ vẫn xem được; không thuộc tenant thì 404.
    func studentDebt(studentId: String) async throws -> StudentDebtDTO
    /// Ghi khoản thu. `body` là chuỗi JSON đã lưu trong dấu, gửi y nguyên. Cùng `key` thì server chỉ ghi một lần và trả lại kết quả cũ.
    func recordPayment(invoiceId: String, key: String, body: String) async throws -> PaymentResultDTO
    /// Hủy khoản đã hủy vẫn 200 và giữ lý do ban đầu. Không đọc body: màn tải lại `studentDebt` để có số mới.
    func voidPayment(id: String, _ body: VoidPaymentRequest, key: String) async throws
    /// 201 = đã xếp hàng gửi, chưa chắc phụ huynh đã nhận. Từ chối: 409 `INVOICE_NOT_REMINDABLE`, `REMINDER_TOO_SOON` (`remindRejection`).
    func remind(invoiceId: String, key: String) async throws
    /// Bật hoặc tắt nhắc nợ của một ghi danh; đặt lại đúng giá trị cũ cũng 200 nên không cần khóa.
    func setDunning(_ enrollmentId: String, _ enabled: Bool) async throws
    /// Hóa đơn của khoản thu nằm ngoài `debtInvoicesMax` hóa đơn của `studentDebt`.
    func invoice(id: String) async throws -> TeacherInvoiceDTO
}

/// Chỉ đọc mã khoản thu: màn tải lại `studentDebt` để có số mới.
struct PaymentResultDTO: Decodable, Equatable, Sendable {
    struct Payment: Decodable, Equatable, Sendable { let id: String }

    let payment: Payment
}

/// `reason` 1–300 ký tự.
struct VoidPaymentRequest: Encodable, Equatable, Sendable { let reason: String }

/// Trần của server: gần như mọi giáo viên chỉ cần một trang.
let receivablesPageSize = 100

struct ReceivablesDTO: Decodable, Equatable, Sendable {
    let items: [ReceivableRowDTO]
    let total: Int
    let summary: ReceivablesSummaryDTO
}

/// `oldestDueDate` `nil` = chưa rõ hạn (server cũ), không có nghĩa là chưa quá hạn.
struct ReceivableRowDTO: Decodable, Equatable, Sendable, Identifiable {
    let studentId: String
    let studentName: String
    var classNames: [String] = []
    let outstandingAmount: Int
    var oldestDueDate: String?
    var overdueDays = 0

    var id: String { studentId }
}

extension ReceivableRowDTO {
    private enum CodingKeys: String, CodingKey { case studentId, studentName, classNames, outstandingAmount, oldestDueDate, overdueDays }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        studentId = try c.decode(String.self, forKey: .studentId)
        studentName = try c.decode(String.self, forKey: .studentName)
        classNames = try c.decodeIfPresent([String].self, forKey: .classNames) ?? []
        outstandingAmount = try c.decode(Int.self, forKey: .outstandingAmount)
        oldestDueDate = try c.decodeIfPresent(String.self, forKey: .oldestDueDate)
        overdueDays = try c.decodeIfPresent(Int.self, forKey: .overdueDays) ?? 0
    }
}

/// `overdue` `nil` khi server cũ.
struct ReceivablesSummaryDTO: Decodable, Equatable, Sendable {
    let totalAmount: Int
    let buckets: [AgingBucketDTO]
    var overdue: OverdueDebtDTO?
}

/// `agingBucket` `0-30` | `31-60` | `over-60`.
struct AgingBucketDTO: Decodable, Equatable, Sendable {
    let agingBucket: String
    let studentCount: Int
    let totalAmount: Int
}

struct OverdueDebtDTO: Decodable, Equatable, Sendable {
    let studentCount: Int
    let totalAmount: Int
}

/// Công nợ của một học viên (`StudentReceivableHistory`), mới nhất trước; số bản ghi có trần, xem `StudentDebtRules`.
struct StudentDebtDTO: Decodable, Equatable, Sendable {
    let studentId: String
    let studentName: String
    /// Nợ ròng: nợ trên hóa đơn cộng số dư sổ, không âm.
    var outstandingAmount: Int
    var invoiceOutstandingAmount: Int
    /// Số dư sổ: dương = nợ cũ chưa vào hóa đơn, âm = trả thừa.
    var ledgerBalanceAmount: Int
    /// Hạn gốc của khoản nợ cũ nhất. `nil` dù còn nợ = chưa rõ hạn (đọc xen giữa lúc ghi thu, server cũ), không phải chưa quá hạn.
    var oldestDueDate: String?
    var overdueDays = 0
    /// Công tắc nhắc nợ của tenant; `nil` = server cũ không trả.
    var tenantDunningEnabled: Bool?
    var dunningEnabled = false
    var enrollments: [DebtEnrollmentDTO] = []
    var invoices: [DebtInvoiceDTO] = []
    var payments: [DebtPaymentDTO] = []
    var reminders: [DebtReminderDTO] = []
}

extension StudentDebtDTO {
    private enum CodingKeys: String, CodingKey {
        case studentId, studentName, outstandingAmount, invoiceOutstandingAmount, ledgerBalanceAmount, oldestDueDate, overdueDays
        case tenantDunningEnabled, dunningEnabled, enrollments, invoices, payments, reminders
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        studentId = try c.decode(String.self, forKey: .studentId)
        studentName = try c.decode(String.self, forKey: .studentName)
        outstandingAmount = try c.decode(Int.self, forKey: .outstandingAmount)
        invoiceOutstandingAmount = try c.decode(Int.self, forKey: .invoiceOutstandingAmount)
        ledgerBalanceAmount = try c.decode(Int.self, forKey: .ledgerBalanceAmount)
        oldestDueDate = try c.decodeIfPresent(String.self, forKey: .oldestDueDate)
        overdueDays = try c.decodeIfPresent(Int.self, forKey: .overdueDays) ?? 0
        tenantDunningEnabled = try c.decodeIfPresent(Bool.self, forKey: .tenantDunningEnabled)
        dunningEnabled = try c.decodeIfPresent(Bool.self, forKey: .dunningEnabled) ?? false
        enrollments = try c.decodeIfPresent([DebtEnrollmentDTO].self, forKey: .enrollments) ?? []
        invoices = try c.decodeIfPresent([DebtInvoiceDTO].self, forKey: .invoices) ?? []
        payments = try c.decodeIfPresent([DebtPaymentDTO].self, forKey: .payments) ?? []
        reminders = try c.decodeIfPresent([DebtReminderDTO].self, forKey: .reminders) ?? []
    }
}

/// Ghi danh đang mở.
struct DebtEnrollmentDTO: Decodable, Equatable, Sendable {
    let enrollmentId: String
    let className: String
    /// Phụ huynh nhận lời nhắc tự động của lớp này.
    var dunningEnabled: Bool
}

struct DebtInvoiceDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    var code: String?
    let periodMonth: String
    let status: String
    let totalAmount: Int
    var paidAmount: Int
    let remainingAmount: Int
    let dueDate: String
    /// Phần nợ đã chuyển sang hóa đơn kỳ sau.
    var carriedAmount = 0
    /// Giờ phát hành ISO; `nil` = server cũ không trả.
    var issuedAt: String?
}

extension DebtInvoiceDTO {
    private enum CodingKeys: String, CodingKey {
        case id, code, periodMonth, status, totalAmount, paidAmount, remainingAmount, dueDate, carriedAmount, issuedAt
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        code = try c.decodeIfPresent(String.self, forKey: .code)
        periodMonth = try c.decode(String.self, forKey: .periodMonth)
        status = try c.decode(String.self, forKey: .status)
        totalAmount = try c.decode(Int.self, forKey: .totalAmount)
        paidAmount = try c.decode(Int.self, forKey: .paidAmount)
        remainingAmount = try c.decode(Int.self, forKey: .remainingAmount)
        dueDate = try c.decode(String.self, forKey: .dueDate)
        carriedAmount = try c.decodeIfPresent(Int.self, forKey: .carriedAmount) ?? 0
        issuedAt = try c.decodeIfPresent(String.self, forKey: .issuedAt)
    }
}

/// `method` `bank_transfer` | `cash`; `voidedAt` khác `nil` = đã hủy.
struct DebtPaymentDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let invoiceId: String
    let amount: Int
    let method: String
    var note: String?
    let paidOn: String
    var voidedAt: String?
    var voidReason: String?
    var invoiceCode: String?
}

/// `status`: `pending` | `sent` | `cancelled`; `kind` `auto` | `manual`, thiếu (server cũ) hoặc lạ coi như `auto`;
/// `offsetDays` so với hạn, âm = trước hạn.
struct DebtReminderDTO: Decodable, Equatable, Sendable {
    let invoiceId: String
    var invoiceCode: String?
    let offsetDays: Int
    let scheduledFor: String
    var status: String
    var sentAt: String?
    var kind: String?
}

struct ReceivablesAPI: ReceivablesDataSource {
    let api: APIClient

    func receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?) async throws -> ReceivablesDTO {
        var query = [
            URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "pageSize", value: String(receivablesPageSize)),
            URLQueryItem(name: "sortField", value: sortField), URLQueryItem(name: "sortOrder", value: sortOrder),
        ]
        if let agingBucket { query.append(URLQueryItem(name: "agingBucket", value: agingBucket)) }
        if let overdue { query.append(URLQueryItem(name: "overdue", value: overdue)) }
        return try await api.request("GET", "receivables", query: query)
    }

    func studentDebt(studentId: String) async throws -> StudentDebtDTO {
        try await api.request("GET", "receivables/\(studentId)")
    }

    func recordPayment(invoiceId: String, key: String, body: String) async throws -> PaymentResultDTO {
        try await api.postMoney("invoices/\(invoiceId)/payments", payload: Data(body.utf8), key: key)
    }

    func voidPayment(id: String, _ body: VoidPaymentRequest, key: String) async throws {
        try await api.send("POST", "payments/\(id)/void", body: body, headers: ["Idempotency-Key": key])
    }

    func remind(invoiceId: String, key: String) async throws {
        try await api.send("POST", "invoices/\(invoiceId)/reminders", headers: ["Idempotency-Key": key])
    }

    func setDunning(_ enrollmentId: String, _ enabled: Bool) async throws {
        try await api.send("PUT", "enrollments/\(enrollmentId)/dunning", body: DunningRequest(enabled: enabled))
    }

    func invoice(id: String) async throws -> TeacherInvoiceDTO { try await api.request("GET", "invoices/\(id)") }
}
