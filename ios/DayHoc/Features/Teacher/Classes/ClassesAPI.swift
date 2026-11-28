import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (tag classes, schedule). Chỉ khai trường màn T06L, T06c dùng.

/// `weekday` theo ISO 8601: 1 = Thứ Hai … 7 = Chủ Nhật; `startTime` là `HH:mm`.
struct ClassRuleDTO: Decodable, Equatable, Sendable {
    let weekday: Int
    let startTime: String
    let durationMin: Int
}

struct ClassListItemDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    let subject: String
    let grade: Int
    /// `offline` | `online`.
    let mode: String
    var capacity: Int?
    var enrolledCount = 0
    var scheduleRules: [ClassRuleDTO] = []

    enum CodingKeys: String, CodingKey { case id, name, subject, grade, mode, capacity, enrolledCount, scheduleRules }

    init(id: String, name: String, subject: String, grade: Int, mode: String, capacity: Int? = nil, enrolledCount: Int = 0, scheduleRules: [ClassRuleDTO] = []) {
        self.id = id
        self.name = name
        self.subject = subject
        self.grade = grade
        self.mode = mode
        self.capacity = capacity
        self.enrolledCount = enrolledCount
        self.scheduleRules = scheduleRules
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        subject = try c.decode(String.self, forKey: .subject)
        grade = try c.decode(Int.self, forKey: .grade)
        mode = try c.decode(String.self, forKey: .mode)
        capacity = try c.decodeIfPresent(Int.self, forKey: .capacity)
        enrolledCount = try c.decodeIfPresent(Int.self, forKey: .enrolledCount) ?? 0
        scheduleRules = try c.decodeIfPresent([ClassRuleDTO].self, forKey: .scheduleRules) ?? []
    }
}

struct ClassPageDTO: Decodable, Equatable, Sendable {
    let items: [ClassListItemDTO]
    var total = 0
}

struct FeeRulesDTO: Decodable, Equatable, Sendable {
    var chargeExcused = true
    var chargeUnexcused = true
    var deductCancelled = false
    var installments = 1

    init(chargeExcused: Bool = true, chargeUnexcused: Bool = true, deductCancelled: Bool = false, installments: Int = 1) {
        self.chargeExcused = chargeExcused
        self.chargeUnexcused = chargeUnexcused
        self.deductCancelled = deductCancelled
        self.installments = installments
    }

    enum CodingKeys: String, CodingKey { case chargeExcused, chargeUnexcused, deductCancelled, installments }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        chargeExcused = try c.decodeIfPresent(Bool.self, forKey: .chargeExcused) ?? true
        chargeUnexcused = try c.decodeIfPresent(Bool.self, forKey: .chargeUnexcused) ?? true
        deductCancelled = try c.decodeIfPresent(Bool.self, forKey: .deductCancelled) ?? false
        installments = try c.decodeIfPresent(Int.self, forKey: .installments) ?? 1
    }
}

/// `GET /classes/{id}`: đủ trường để điền form sửa lớp. Tên khác `ClassDTO` của onboarding và `ClassDetailDTO` riêng của điểm danh.
struct ClassEditDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    let subject: String
    let grade: Int
    let mode: String
    var location: String?
    var capacity: Int?
    let startDate: String
    var endDate: String?
    /// `per_session` | `monthly` | `course`; `nil` = lớp chưa có học phí.
    var feeType: String?
    var feeAmount: Int?
    var feeRules: FeeRulesDTO?
    var scheduleRules: [ClassRuleDTO] = []

    enum CodingKeys: String, CodingKey {
        case id, name, subject, grade, mode, location, capacity, startDate, endDate, feeType, feeAmount, feeRules, scheduleRules
    }

    init(
        id: String, name: String, subject: String, grade: Int, mode: String, location: String? = nil, capacity: Int? = nil,
        startDate: String, endDate: String? = nil, feeType: String? = nil, feeAmount: Int? = nil, feeRules: FeeRulesDTO? = nil,
        scheduleRules: [ClassRuleDTO] = []
    ) {
        self.id = id
        self.name = name
        self.subject = subject
        self.grade = grade
        self.mode = mode
        self.location = location
        self.capacity = capacity
        self.startDate = startDate
        self.endDate = endDate
        self.feeType = feeType
        self.feeAmount = feeAmount
        self.feeRules = feeRules
        self.scheduleRules = scheduleRules
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        subject = try c.decode(String.self, forKey: .subject)
        grade = try c.decode(Int.self, forKey: .grade)
        mode = try c.decode(String.self, forKey: .mode)
        location = try c.decodeIfPresent(String.self, forKey: .location)
        capacity = try c.decodeIfPresent(Int.self, forKey: .capacity)
        startDate = try c.decode(String.self, forKey: .startDate)
        endDate = try c.decodeIfPresent(String.self, forKey: .endDate)
        feeType = try c.decodeIfPresent(String.self, forKey: .feeType)
        feeAmount = try c.decodeIfPresent(Int.self, forKey: .feeAmount)
        feeRules = try c.decodeIfPresent(FeeRulesDTO.self, forKey: .feeRules)
        scheduleRules = try c.decodeIfPresent([ClassRuleDTO].self, forKey: .scheduleRules) ?? []
    }
}

/// Giá trị JSON để dựng body PATCH: phải gửi được `null` để xóa trường (Encodable tự sinh bỏ trường `nil`).
enum JSONValue: Encodable, Equatable, Sendable {
    case null
    case string(String)
    case int(Int)
    case bool(Bool)
    case object([String: JSONValue])

    func encode(to encoder: any Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .null: try c.encodeNil()
        case .string(let v): try c.encode(v)
        case .int(let v): try c.encode(v)
        case .bool(let v): try c.encode(v)
        case .object(let v): try c.encode(v)
        }
    }
}

/// Body JSON dạng object. `description` sắp theo khóa: `IdempotencyKeys` so chữ ký giữa các lần thử lại.
struct JSONBody: Encodable, Equatable, Sendable, CustomStringConvertible {
    var fields: [String: JSONValue]

    init(_ fields: [String: JSONValue] = [:]) { self.fields = fields }

    subscript(key: String) -> JSONValue? { fields[key] }
    var keys: Set<String> { Set(fields.keys) }
    var description: String { fields.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: ",") }

    func encode(to encoder: any Encoder) throws { try fields.encode(to: encoder) }
}

/// Nguồn dữ liệu của tab Lớp và form lớp; test thay bằng bản giả.
protocol ClassesDataSource: Sendable {
    /// `status` = `active` | `archived`.
    func list(status: String) async throws -> ClassPageDTO
    func get(_ id: String) async throws -> ClassEditDTO
    /// Body có `id` do app sinh: gửi lại sau khi mất mạng không tạo lớp thứ hai.
    func create(_ body: JSONBody, key: String) async throws
    func update(_ id: String, _ body: JSONBody, key: String) async throws
    func putRules(_ id: String, _ rules: [RuleDTO], key: String) async throws
    func archive(_ id: String, key: String) async throws
}

struct ClassesAPI: ClassesDataSource {
    let api: APIClient

    func list(status: String) async throws -> ClassPageDTO {
        // shortcut: chỉ tải trang đầu 100 lớp (tối đa của API); thêm phân trang khi có giáo viên vượt mức này.
        try await api.request("GET", "classes", query: [
            URLQueryItem(name: "status", value: status), URLQueryItem(name: "pageSize", value: "100"),
        ])
    }

    func get(_ id: String) async throws -> ClassEditDTO { try await api.request("GET", "classes/\(id)") }

    func create(_ body: JSONBody, key: String) async throws {
        try await api.send("POST", "classes", body: body, headers: ["Idempotency-Key": key])
    }

    func update(_ id: String, _ body: JSONBody, key: String) async throws {
        try await api.send("PATCH", "classes/\(id)", body: body, headers: ["Idempotency-Key": key])
    }

    func putRules(_ id: String, _ rules: [RuleDTO], key: String) async throws {
        try await api.send("PUT", "classes/\(id)/schedule-rules", body: RulesRequest(rules: rules), headers: ["Idempotency-Key": key])
    }

    func archive(_ id: String, key: String) async throws {
        try await api.send("POST", "classes/\(id)/archive", headers: ["Idempotency-Key": key])
    }
}
