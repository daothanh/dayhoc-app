import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (`GET /v1/classes`). Chỉ khai trường màn T06L dùng.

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

/// Nguồn dữ liệu của tab Lớp; test thay bằng bản giả.
protocol ClassesDataSource: Sendable {
    /// `status` = `active` | `archived`.
    func list(status: String) async throws -> ClassPageDTO
}

struct ClassesAPI: ClassesDataSource {
    let api: APIClient

    func list(status: String) async throws -> ClassPageDTO {
        // shortcut: chỉ tải trang đầu 100 lớp (tối đa của API); thêm phân trang khi có giáo viên vượt mức này.
        try await api.request("GET", "classes", query: [
            URLQueryItem(name: "status", value: status), URLQueryItem(name: "pageSize", value: "100"),
        ])
    }
}
