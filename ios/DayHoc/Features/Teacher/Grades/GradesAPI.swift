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

struct GradebookDTO: Codable, Equatable, Sendable {
    let item: GradeItemDTO
    let rows: [GradebookRowDTO]
}

struct GradebookRowDTO: Codable, Equatable, Sendable {
    let studentId: String
    let fullName: String
    /// `active` | `paused` | `left`.
    var status = "active"
    /// `false`: em đã rời lớp, lớp lưu trữ hoặc chỉ xem do gói.
    var editable = false
    var score: Double?
    var comment: String?
    /// Điểm từ trống sang có thì có phụ huynh được báo.
    var willNotify = false
    /// Trung bình thang 10 do máy chủ tính.
    var average: Double?
}

extension GradebookRowDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        studentId = try c.decode(String.self, forKey: .studentId)
        fullName = try c.decode(String.self, forKey: .fullName)
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "active"
        editable = try c.decodeIfPresent(Bool.self, forKey: .editable) ?? false
        score = try c.decodeIfPresent(Double.self, forKey: .score)
        comment = try c.decodeIfPresent(String.self, forKey: .comment)
        willNotify = try c.decodeIfPresent(Bool.self, forKey: .willNotify) ?? false
        average = try c.decodeIfPresent(Double.self, forKey: .average)
    }
}

/// Body lưu cả lô, do `gradesBody` dựng: chỉ phần đã sửa kèm giá trị gốc.
struct GradesBody: Codable, Equatable, Sendable {
    /// `null` là trống, nên luôn ghi đủ hai khóa.
    struct Change<Value: Codable & Equatable & Sendable>: Codable, Equatable, Sendable {
        let base: Value?
        let value: Value?

        func encode(to encoder: any Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(base, forKey: .base)
            try c.encode(value, forKey: .value)
        }
    }

    struct Cell: Codable, Equatable, Sendable {
        let studentId: String
        var score: Change<Double>?
        var comment: Change<String>?
    }

    let expectedScale: Double
    let cells: [Cell]

    /// Các ô đã gửi, theo mã học sinh.
    var byStudent: [String: Cell] { Dictionary(cells.map { ($0.studentId, $0) }) { $1 } }

    /// Khóa xếp thứ tự: gửi lại sau khi mở lại app vẫn ra đúng chuỗi cũ.
    var payload: Data {
        get throws {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .sortedKeys
            return try encoder.encode(self)
        }
    }
}

struct PutGradesResultDTO: Codable, Equatable, Sendable {
    let rows: [GradebookRowDTO]
    var parentsToNotify = 0
    /// Giờ gửi khi đang giờ yên lặng; `nil` = gửi ngay hoặc không có tin.
    var notifyAt: String?
}

extension PutGradesResultDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        rows = try c.decode([GradebookRowDTO].self, forKey: .rows)
        parentsToNotify = try c.decodeIfPresent(Int.self, forKey: .parentsToNotify) ?? 0
        notifyAt = try c.decodeIfPresent(String.self, forKey: .notifyAt)
    }
}

/// Một phần tử của `details.conflicts` (409 `cells_stale`).
struct GradeConflictDTO: Decodable, Equatable {
    struct Values: Decodable, Equatable {
        var score: Double?
        var comment: String?
    }

    let studentId: String
    /// `stale` | `not_enrolled`.
    var reason = "stale"
    /// `score` | `comment`.
    var fields: [String] = []
    var current: Values?
}

extension GradeConflictDTO {
    private enum CodingKeys: CodingKey { case studentId, reason, fields, current }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        studentId = try c.decode(String.self, forKey: .studentId)
        reason = try c.decodeIfPresent(String.self, forKey: .reason) ?? "stale"
        fields = try c.decodeIfPresent([String].self, forKey: .fields) ?? []
        current = try c.decodeIfPresent(Values.self, forKey: .current)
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
    /// Em còn trong lớp xếp theo tên, rồi em đã rời lớp có điểm hoặc nhận xét. Đầu điểm đã xóa → 404.
    func gradebook(_ id: String) async throws -> GradebookDTO
    /// Ghi cả lô hoặc không ghi gì. 409 theo `details.reason`: `cells_stale`, `scale_changed`, `class_archived`.
    func putGrades(_ id: String, key: String, body: GradesBody) async throws -> PutGradesResultDTO
}

struct GradesAPI: GradesDataSource {
    let api: APIClient

    func list(classId: String) async throws -> GradeItemListDTO { try await api.request("GET", "classes/\(classId)/grade-items") }

    func create(classId: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await answer(api.sendWrite("POST", "classes/\(classId)/grade-items", payload: body.payload, key: key, expected: 201))
    }

    func update(_ id: String, key: String, body: GradeItemBody) async throws -> GradeItemDTO {
        try await answer(api.sendWrite("PATCH", "grade-items/\(id)", payload: body.payload, key: key, expected: 200))
    }

    func delete(_ id: String, key: String, force: Bool) async throws {
        let query = force ? [URLQueryItem(name: "force", value: "true")] : []
        _ = try await api.sendWrite("DELETE", "grade-items/\(id)", query: query, payload: nil, key: key, expected: 204)
    }

    func gradebook(_ id: String) async throws -> GradebookDTO { try await api.request("GET", "grade-items/\(id)/gradebook") }

    func putGrades(_ id: String, key: String, body: GradesBody) async throws -> PutGradesResultDTO {
        try await answer(api.sendWrite("PUT", "grade-items/\(id)/grades", payload: body.payload, key: key, expected: 200))
    }

    private func answer<T: Decodable>(_ data: Data) throws -> T {
        do { return try JSONDecoder().decode(T.self, from: data) } catch { throw APIError(kind: .invalidResponse) }
    }
}
