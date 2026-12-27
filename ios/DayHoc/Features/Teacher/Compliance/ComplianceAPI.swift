import Foundation

// DTO viết tay theo contracts/openapi.json (tag compliance). Chỉ khai trường T13 dùng; `percent`, `completedCount`,
// `nextItemKey` của checklist tính cả mục chưa làm được nên không đọc.

/// Nguồn Tuân thủ & thuế (T13); test thay bằng bản giả.
protocol ComplianceService: Sendable {
    /// [year] `nil` = năm hiện tại theo múi giờ tenant ở server. Mặc định một dòng sổ: T13 chỉ cần lũy kế.
    func revenueBook(year: Int?, page: Int, pageSize: Int) async throws -> RevenueBookDTO
    /// Gọi lại trên cảnh báo đã đóng vẫn thành công nên không cần `Idempotency-Key`.
    func dismissAlert(id: String) async throws
    func checklist() async throws -> ChecklistDTO
    func updateItem(itemKey: String, key: String, body: UpdateItemRequest) async throws -> ChecklistDTO
}

struct ComplianceAPI: ComplianceService {
    let api: APIClient

    func revenueBook(year: Int?, page: Int, pageSize: Int) async throws -> RevenueBookDTO {
        var query: [URLQueryItem] = []
        if let year { query.append(URLQueryItem(name: "year", value: String(year))) }
        query.append(URLQueryItem(name: "page", value: String(page)))
        query.append(URLQueryItem(name: "pageSize", value: String(pageSize)))
        return try await api.request("GET", "compliance/revenue-book", query: query)
    }

    func dismissAlert(id: String) async throws {
        try await api.send("POST", "compliance/tax-alerts/\(id)/dismiss")
    }

    func checklist() async throws -> ChecklistDTO {
        try await api.request("GET", "compliance/checklist")
    }

    func updateItem(itemKey: String, key: String, body: UpdateItemRequest) async throws -> ChecklistDTO {
        try await api.request("PATCH", "compliance/checklist/\(itemKey)", body: body, headers: ["Idempotency-Key": key])
    }
}

struct RevenueBookDTO: Decodable, Sendable {
    let year: Int
    let cumulativeAmount: Int
    let thresholds: [TaxThresholdDTO]
    let alerts: [TaxAlertDTO]
    let entries: RevenueEntryPageDTO

    init(year: Int, cumulativeAmount: Int, thresholds: [TaxThresholdDTO], alerts: [TaxAlertDTO], entries: RevenueEntryPageDTO) {
        self.year = year
        self.cumulativeAmount = cumulativeAmount
        self.thresholds = thresholds
        self.alerts = alerts
        self.entries = entries
    }

    private enum CodingKeys: String, CodingKey { case year, cumulativeAmount, thresholds, alerts, entries }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        year = try c.decode(Int.self, forKey: .year)
        cumulativeAmount = try c.decode(Int.self, forKey: .cumulativeAmount)
        thresholds = try c.decodeIfPresent([TaxThresholdDTO].self, forKey: .thresholds) ?? []
        alerts = try c.decodeIfPresent([TaxAlertDTO].self, forKey: .alerts) ?? []
        entries = try c.decode(RevenueEntryPageDTO.self, forKey: .entries)
    }
}

/// [status] below | warning | exceeded, đọc qua [level]. [progressPercent] quá 100 khi vượt ngưỡng.
struct TaxThresholdDTO: Decodable, Equatable, Sendable {
    let thresholdAmount: Int
    let warnAmount: Int
    let progressPercent: Double
    let status: String
}

struct TaxAlertDTO: Decodable, Equatable, Sendable {
    let id: String
    let thresholdAmount: Int
    var dismissedAt: String?
}

struct ChecklistDTO: Decodable, Equatable, Sendable {
    let items: [ChecklistItemDTO]

    init(items: [ChecklistItemDTO]) {
        self.items = items
    }

    private enum CodingKeys: String, CodingKey { case items }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        items = try c.decodeIfPresent([ChecklistItemDTO].self, forKey: .items) ?? []
    }
}

/// [status] todo | done | not_applicable; giá trị lạ coi như chưa xong.
struct ChecklistItemDTO: Decodable, Equatable, Sendable {
    let itemKey: String
    let title: String
    let description: String
    let status: String
    let data: RegistrationDTO?

    init(itemKey: String, title: String, description: String = "", status: String = "todo", data: RegistrationDTO? = nil) {
        self.itemKey = itemKey
        self.title = title
        self.description = description
        self.status = status
        self.data = data
    }

    var done: Bool { status == DONE }

    private enum CodingKeys: String, CodingKey { case itemKey, title, description, status, data }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        itemKey = try c.decode(String.self, forKey: .itemKey)
        title = try c.decode(String.self, forKey: .title)
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "todo"
        data = try c.decodeIfPresent(RegistrationDTO.self, forKey: .data)
    }
}

/// Số giấy chứng nhận: không ghi log, không đưa vào route.
struct RegistrationDTO: Codable, Equatable, Sendable {
    let registrationNo: String?
}

/// [data] chỉ gửi khi lưu số giấy.
struct UpdateItemRequest: Encodable, Equatable, Sendable {
    let status: String
    var data: RegistrationDTO?
}
