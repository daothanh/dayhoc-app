import Foundation

// DTO viết tay theo contracts/openapi.json (tag reports). `month` dạng `YYYY-MM`; `nil` = tháng hiện tại theo múi giờ tenant ở server.

/// Nguồn dữ liệu Tổng quan (T12) và Khoản thu của tháng (T12b); test thay bằng bản giả.
protocol ReportsDataSource: Sendable {
    func monthOverview(month: String?) async throws -> MonthOverviewDTO
    func revenueByClass(month: String?) async throws -> RevenueByClassDTO
    /// 12 tháng gần nhất, cột cuối là tháng hiện tại của server.
    func revenue12m() async throws -> Revenue12mDTO
    /// Từng khoản thu và khoản hủy của tháng, mới nhất trước.
    func payments(month: String, page: Int, pageSize: Int) async throws -> RevenueEntryPageDTO
    /// Kỳ thu của đúng một tháng: rỗng hoặc một phần tử.
    func periodsOf(month: String) async throws -> BillingPeriodPageDTO
}

let reportsPageSize = 20

struct ReportsAPI: ReportsDataSource {
    let api: APIClient

    func monthOverview(month: String?) async throws -> MonthOverviewDTO {
        var query: [URLQueryItem] = []
        if let month { query.append(URLQueryItem(name: "month", value: month)) }
        return try await api.request("GET", "reports/month-overview", query: query)
    }

    func revenueByClass(month: String?) async throws -> RevenueByClassDTO {
        var query: [URLQueryItem] = []
        if let month { query.append(URLQueryItem(name: "month", value: month)) }
        return try await api.request("GET", "reports/revenue-by-class", query: query)
    }

    func revenue12m() async throws -> Revenue12mDTO {
        try await api.request("GET", "reports/revenue-12m")
    }

    func payments(month: String, page: Int, pageSize: Int) async throws -> RevenueEntryPageDTO {
        try await api.request("GET", "reports/payments", query: [
            URLQueryItem(name: "month", value: month),
            URLQueryItem(name: "page", value: String(page)),
            URLQueryItem(name: "pageSize", value: String(pageSize)),
        ])
    }

    func periodsOf(month: String) async throws -> BillingPeriodPageDTO {
        try await api.request("GET", "billing-periods", query: [URLQueryItem(name: "month", value: month)])
    }
}

struct MonthOverviewDTO: Decodable, Equatable, Sendable {
    let month: String
    let billedAmount: Int
    let collectedAmount: Int
    let outstandingAmount: Int
    let activeStudentCount: Int
}

struct RevenueByClassDTO: Decodable, Sendable {
    let month: String
    let items: [ClassRevenueDTO]

    init(month: String, items: [ClassRevenueDTO]) {
        self.month = month
        self.items = items
    }

    private enum CodingKeys: String, CodingKey { case month, items }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        month = try c.decode(String.self, forKey: .month)
        items = try c.decodeIfPresent([ClassRevenueDTO].self, forKey: .items) ?? []
    }
}

/// [classId] `nil` = dòng "Khác". [attendancePercent] `nil` = chưa có buổi đã dạy.
struct ClassRevenueDTO: Decodable, Equatable, Sendable {
    let classId: String?
    let className: String?
    let archived: Bool
    let collectedAmount: Int
    let attendancePercent: Double?

    init(classId: String?, className: String?, archived: Bool, collectedAmount: Int, attendancePercent: Double?) {
        self.classId = classId
        self.className = className
        self.archived = archived
        self.collectedAmount = collectedAmount
        self.attendancePercent = attendancePercent
    }

    private enum CodingKeys: String, CodingKey { case classId, className, archived, collectedAmount, attendancePercent }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        classId = try c.decodeIfPresent(String.self, forKey: .classId)
        className = try c.decodeIfPresent(String.self, forKey: .className)
        archived = try c.decodeIfPresent(Bool.self, forKey: .archived) ?? false
        collectedAmount = try c.decode(Int.self, forKey: .collectedAmount)
        attendancePercent = try c.decodeIfPresent(Double.self, forKey: .attendancePercent)
    }
}

/// Cũ nhất trước.
struct Revenue12mDTO: Decodable, Sendable {
    let months: [MonthRevenueDTO]
}

struct MonthRevenueDTO: Decodable, Equatable, Sendable {
    let month: String
    let collectedAmount: Int
}

/// [totalAmount] là tổng của mọi trang.
struct RevenueEntryPageDTO: Decodable, Sendable {
    let items: [RevenueEntryDTO]
    let total: Int
    let page: Int
    let totalAmount: Int
}

/// [kind] lạ coi như khoản thu. Dòng hủy: [amount] âm, [entryDate] là ngày của khoản thu gốc.
struct RevenueEntryDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let kind: String
    let invoiceId: String
    let invoiceCode: String?
    let studentName: String
    let method: String
    let entryDate: String
    let amount: Int

    var reversal: Bool { kind == "reversal" }
}
