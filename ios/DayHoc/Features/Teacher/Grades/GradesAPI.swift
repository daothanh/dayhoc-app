import Foundation

// DTO viết tay theo contracts/openapi.json (tag grades).

struct GradeItemListDTO: Codable, Equatable, Sendable {
    let items: [GradeItemDTO]
}

struct GradeItemDTO: Codable, Hashable, Sendable, Identifiable {
    let id: String
    var name: String
    /// `homework` | `test` | `mock_exam`; loại lạ vẫn hiện, chỉ thiếu tên loại.
    var kind: String
    /// `YYYY-MM-DD`.
    var date: String
    var scale: Double
    var weight: Double
    /// Số em có điểm, gồm `gradedLeftCount` em đã rời lớp; em chỉ có nhận xét không tính.
    var gradedCount = 0
    var gradedLeftCount = 0
    var commentCount = 0
    /// Đã có điểm: không đổi được `scale`.
    var scaleLocked = false
}

extension GradeItemDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        kind = try c.decode(String.self, forKey: .kind)
        date = try c.decode(String.self, forKey: .date)
        scale = try c.decode(Double.self, forKey: .scale)
        weight = try c.decode(Double.self, forKey: .weight)
        gradedCount = try c.decodeIfPresent(Int.self, forKey: .gradedCount) ?? 0
        gradedLeftCount = try c.decodeIfPresent(Int.self, forKey: .gradedLeftCount) ?? 0
        commentCount = try c.decodeIfPresent(Int.self, forKey: .commentCount) ?? 0
        scaleLocked = try c.decodeIfPresent(Bool.self, forKey: .scaleLocked) ?? false
    }
}

/// Body tạo (đủ trường) hoặc sửa: chỉ trường khác `nil` được gửi.
struct GradeItemBody: Codable, Hashable, Sendable {
    var name: String?
    var kind: String?
    var date: String?
    var scale: Double?
    var weight: Double?

    var isEmpty: Bool { self == GradeItemBody() }

    /// Khóa xếp thứ tự: gửi lại sau khi mở lại app vẫn ra đúng chuỗi cũ.
    var payload: Data {
        get throws {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .sortedKeys
            return try encoder.encode(self)
        }
    }
}

/// Test thay bằng bản giả. Lệnh ghi chỉ ném `APIError` và không tự gửi lại, để biết lần gửi đã rời máy chưa.
protocol GradesDataSource: Sendable {
    /// Ngày mới nhất trước, không phân trang; lớp chỉ đọc hoặc đã lưu trữ vẫn xem được.
    func list(classId: String) async throws -> GradeItemListDTO
    func create(classId: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO
    /// Đổi `scale` khi đã có điểm → 409 `GRADE_ITEM_HAS_GRADES`.
    func update(_ id: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO
    /// Có điểm mà thiếu `force` → 409 `GRADE_ITEM_HAS_GRADES`.
    func delete(_ id: String, key: String, force: Bool) async throws
}

struct GradesAPI: GradesDataSource {
    let api: APIClient

    func list(classId: String) async throws -> GradeItemListDTO { try await api.request("GET", "classes/\(classId)/grade-items") }

    func create(classId: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await item(api.sendWrite("POST", "classes/\(classId)/grade-items", payload: body.payload, key: key, expected: 201))
    }

    func update(_ id: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await item(api.sendWrite("PATCH", "grade-items/\(id)", payload: body.payload, key: key, expected: 200))
    }

    func delete(_ id: String, key: String, force: Bool) async throws {
        let query = force ? [URLQueryItem(name: "force", value: "true")] : []
        _ = try await api.sendWrite("DELETE", "grade-items/\(id)", query: query, payload: nil, key: key, expected: 204)
    }

    private func item(_ data: Data) throws -> GradeItemDTO {
        do { return try JSONDecoder().decode(GradeItemDTO.self, from: data) } catch { throw APIError(kind: .invalidResponse) }
    }
}
