import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (`/v1/notifications`). Chỉ khai trường màn T03b dùng.

/// Giá trị trong `payload`: chỉ phân biệt chuỗi, số, mảng, còn lại (null, object) là `.other`.
enum PayloadValue: Decodable, Equatable, Sendable {
    case string(String)
    case number(Double)
    case array([PayloadValue])
    case other

    init(from decoder: any Decoder) throws {
        let c = try decoder.singleValueContainer()
        if let s = try? c.decode(String.self) {
            self = .string(s)
        } else if let n = try? c.decode(Double.self) {
            self = .number(n)
        } else if let a = try? c.decode([PayloadValue].self) {
            self = .array(a)
        } else {
            self = .other
        }
    }
}

struct NotificationDTO: Decodable, Equatable, Sendable {
    let id: String
    let type: String
    /// ISO 8601 có offset.
    let createdAt: String
    var readAt: String?
    var payload: [String: PayloadValue] = [:]

    enum CodingKeys: String, CodingKey { case id, type, createdAt, readAt, payload }

    init(id: String, type: String, createdAt: String, readAt: String? = nil, payload: [String: PayloadValue] = [:]) {
        self.id = id
        self.type = type
        self.createdAt = createdAt
        self.readAt = readAt
        self.payload = payload
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        type = try c.decode(String.self, forKey: .type)
        createdAt = try c.decode(String.self, forKey: .createdAt)
        readAt = try? c.decodeIfPresent(String.self, forKey: .readAt)
        payload = (try? c.decodeIfPresent([String: PayloadValue].self, forKey: .payload)) ?? [:]
    }
}

struct NotificationsPageDTO: Decodable, Equatable, Sendable {
    let items: [NotificationDTO]
    var nextCursor: String?
    var unreadCount = 0

    enum CodingKeys: String, CodingKey { case items, nextCursor, unreadCount }

    init(items: [NotificationDTO], nextCursor: String? = nil, unreadCount: Int = 0) {
        self.items = items
        self.nextCursor = nextCursor
        self.unreadCount = unreadCount
    }

    /// Một mục sai hình dạng bị bỏ, không làm hỏng cả trang (luật hợp đồng).
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        items = try c.decode([Lenient<NotificationDTO>].self, forKey: .items).compactMap(\.value)
        nextCursor = try c.decodeIfPresent(String.self, forKey: .nextCursor)
        unreadCount = try c.decodeIfPresent(Int.self, forKey: .unreadCount) ?? 0
    }

    private struct Lenient<T: Decodable>: Decodable {
        let value: T?
        init(from decoder: any Decoder) throws { value = try? T(from: decoder) }
    }
}

private struct ReadBody: Encodable, Sendable {
    let ids: [String]
    let membershipId: String?
}
private struct ReadResult: Decodable, Sendable { let unreadCount: Int }

/// Nguồn dữ liệu của màn Thông báo; test thay bằng bản giả.
protocol NotificationsDataSource: Sendable {
    /// `membershipId` = vai trò đang mở (`/me/memberships`): tin và số chưa đọc theo vai trò này, không phụ thuộc vai trò server lưu. 404 = vai trò đã bị thu hồi.
    func page(membershipId: String?, cursor: String?, limit: Int) async throws -> NotificationsPageDTO
    /// Đánh dấu đã đọc (tối đa 100 mã mỗi lệnh), trả `unreadCount` mới của server.
    func markRead(ids: [String], membershipId: String?) async throws -> Int
}

struct NotificationsAPI: NotificationsDataSource {
    let api: APIClient

    func page(membershipId: String?, cursor: String?, limit: Int) async throws -> NotificationsPageDTO {
        var query = [URLQueryItem(name: "limit", value: String(limit))]
        if let membershipId { query.append(URLQueryItem(name: "membershipId", value: membershipId)) }
        if let cursor { query.append(URLQueryItem(name: "cursor", value: cursor)) }
        return try await api.request("GET", "notifications", query: query)
    }

    func markRead(ids: [String], membershipId: String?) async throws -> Int {
        let result: ReadResult = try await api.request(
            "POST", "notifications/read", body: ReadBody(ids: ids, membershipId: membershipId),
            headers: ["Idempotency-Key": UUID().uuidString]
        )
        return result.unreadCount
    }
}
