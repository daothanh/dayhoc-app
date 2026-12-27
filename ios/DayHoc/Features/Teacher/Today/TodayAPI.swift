import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (sessions, classes, receivables, notifications).
// Chỉ khai trường màn Hôm nay dùng; trường lạ bị bỏ qua.

struct SessionDTO: Decodable, Equatable, Sendable {
    let id: String
    let classId: String
    let className: String
    /// ISO 8601 có offset.
    let startsAt: String
    let endsAt: String
    /// `planned` | `taught` | `cancelled`.
    let status: String
    /// Buổi bù cho một buổi đã hủy (`makeupOf`).
    var isMakeup = false
}

extension SessionDTO {
    private enum CodingKeys: String, CodingKey { case id, classId, className, startsAt, endsAt, status, isMakeup }

    // Ở extension để giữ init memberwise; `isMakeup` thiếu thì false.
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        classId = try c.decode(String.self, forKey: .classId)
        className = try c.decode(String.self, forKey: .className)
        startsAt = try c.decode(String.self, forKey: .startsAt)
        endsAt = try c.decode(String.self, forKey: .endsAt)
        status = try c.decode(String.self, forKey: .status)
        isMakeup = try c.decodeIfPresent(Bool.self, forKey: .isMakeup) ?? false
    }
}

struct ClassInfoDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    var location: String?
    var enrolledCount: Int = 0
    /// Lớp chỉ đọc vì vượt gói.
    var readOnly = false

    enum CodingKeys: String, CodingKey { case id, name, location, enrolledCount, readOnly }

    init(id: String, name: String, location: String? = nil, enrolledCount: Int = 0, readOnly: Bool = false) {
        self.id = id
        self.name = name
        self.location = location
        self.enrolledCount = enrolledCount
        self.readOnly = readOnly
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        location = try c.decodeIfPresent(String.self, forKey: .location)
        enrolledCount = try c.decodeIfPresent(Int.self, forKey: .enrolledCount) ?? 0
        readOnly = try c.decodeIfPresent(Bool.self, forKey: .readOnly) ?? false
    }
}

/// Sĩ số = số học viên của buổi; có mặt = present + late (đi muộn vẫn có mặt).
struct AttendanceDTO: Decodable, Equatable, Sendable {
    struct Row: Decodable, Equatable, Sendable { let studentId: String }
    struct Summary: Decodable, Equatable, Sendable {
        var present = 0
        var late = 0
    }

    let items: [Row]
    let summary: Summary
}

private struct Page<Item: Decodable & Sendable>: Decodable, Sendable { let items: [Item] }
private struct NotificationInfo: Decodable, Sendable { var unreadCount = 0 }

/// Nguồn dữ liệu của màn Hôm nay; test thay bằng bản giả.
protocol TodayDataSource: Sendable {
    func onboarding() async throws -> OnboardingDTO
    func sessions(from: String, to: String) async throws -> [SessionDTO]
    func classes() async throws -> [ClassInfoDTO]
    /// Chỉ dùng `summary.overdue`: cùng luật và đơn vị đếm với chip Quá hạn của T11.
    func receivables() async throws -> ReceivablesDTO
    func unreadCount(membershipId: String?) async throws -> Int
    func attendance(sessionId: String) async throws -> AttendanceDTO
}

struct TodayAPI: TodayDataSource {
    let api: APIClient

    func onboarding() async throws -> OnboardingDTO { try await api.request("GET", "onboarding") }

    func sessions(from: String, to: String) async throws -> [SessionDTO] {
        let page: Page<SessionDTO> = try await api.request(
            "GET", "sessions", query: [URLQueryItem(name: "from", value: from), URLQueryItem(name: "to", value: to)]
        )
        return page.items
    }

    func classes() async throws -> [ClassInfoDTO] {
        // shortcut: chỉ trang đầu 100 lớp đang mở, nâng cấp khi một giáo viên có hơn 100 lớp
        let page: Page<ClassInfoDTO> = try await api.request(
            "GET", "classes",
            query: [URLQueryItem(name: "status", value: "active"), URLQueryItem(name: "pageSize", value: "100")]
        )
        return page.items
    }

    func receivables() async throws -> ReceivablesDTO {
        try await api.request("GET", "receivables", query: [URLQueryItem(name: "pageSize", value: "1")])
    }

    func unreadCount(membershipId: String?) async throws -> Int {
        var query = [URLQueryItem(name: "limit", value: "1")]
        if let membershipId { query.append(URLQueryItem(name: "membershipId", value: membershipId)) }
        let info: NotificationInfo = try await api.request("GET", "notifications", query: query)
        return info.unreadCount
    }

    func attendance(sessionId: String) async throws -> AttendanceDTO {
        try await api.request("GET", "sessions/\(sessionId)/attendance")
    }
}
