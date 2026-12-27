import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (attendance_get, attendance_sync, Class).
// Trường tùy chọn của server có giá trị mặc định nil; trường lạ bị bỏ qua.

struct SessionAttendanceDTO: Codable, Equatable, Sendable {
    let sessionId: String
    let classId: String
    let className: String
    let sessionDate: String
    let startsAt: String
    /// Không có `endsAt` trong hợp đồng: giờ kết thúc lấy từ thẻ buổi ở T03.
    let sessionStatus: String
    let canEdit: Bool
    var editableUntil: String?
    var items: [AttendanceItemDTO]
    /// Giờ server lúc trả lời, theo múi giờ tenant.
    var serverTime: String?
}

extension SessionAttendanceDTO {
    /// Ghi giá trị đã lưu của từng em (theo `studentId`) vào bản chụp.
    func withMarks(_ marks: [String: CurrentDTO]) -> SessionAttendanceDTO {
        var out = self
        for i in out.items.indices {
            if let m = marks[out.items[i].studentId] { (out.items[i].status, out.items[i].note) = (m.status, m.note) }
        }
        return out
    }
}

/// `status == nil`: chưa điểm danh, app hiểu là "Có mặt".
struct AttendanceItemDTO: Codable, Equatable, Sendable {
    let studentId: String
    let fullName: String
    var status: String?
    var note: String?
    var clientUpdatedAt: String?
    var syncedAt: String?
    var recordedByName: String?
    var parentReport: ParentReportDTO?
}

/// `reason`: sick | family | other (`AbsenceReason`).
struct ParentReportDTO: Codable, Equatable, Sendable {
    let reason: String
    var note: String?
    var reportedAt: String?
}

/// Mới nhất trước.
struct AttendanceHistoryDTO: Decodable, Equatable, Sendable {
    var items: [AttendanceHistoryItemDTO] = []
    var nextCursor: String?
}

/// [before] `nil` = lần điểm danh đầu; [changedByName] `nil` = không rõ người sửa.
struct AttendanceHistoryItemDTO: Decodable, Equatable, Sendable {
    let id: String
    let studentName: String
    let changedAt: String
    let after: AttendanceMarkDTO
    var changedByName: String?
    var before: AttendanceMarkDTO?
}

struct AttendanceMarkDTO: Decodable, Equatable, Sendable {
    let status: String
    var note: String?
}

struct SyncRequestDTO: Codable, Equatable, Sendable {
    let deviceId: String
    let deviceTime: String
    let sessionId: String
    let markSessionTaught: Bool
    let mutations: [OutboxMutation]
}

struct SyncResultDTO: Decodable, Equatable, Sendable {
    let sessionId: String
    let sessionStatus: String
    let results: [MutationResultDTO]
    var parentsToNotify = 0
    /// Học phí lệch của em đã nghỉ khi buổi thuộc tháng đã gửi hóa đơn; trống ở server cũ.
    var adjustments: [AttendanceAdjustmentDTO] = []

    enum CodingKeys: String, CodingKey { case sessionId, sessionStatus, results, parentsToNotify, adjustments }

    init(sessionId: String, sessionStatus: String, results: [MutationResultDTO], parentsToNotify: Int = 0) {
        self.sessionId = sessionId
        self.sessionStatus = sessionStatus
        self.results = results
        self.parentsToNotify = parentsToNotify
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionId = try c.decode(String.self, forKey: .sessionId)
        sessionStatus = try c.decode(String.self, forKey: .sessionStatus)
        results = try c.decode([MutationResultDTO].self, forKey: .results)
        parentsToNotify = try c.decodeIfPresent(Int.self, forKey: .parentsToNotify) ?? 0
        adjustments = try c.decodeIfPresent([AttendanceAdjustmentDTO].self, forKey: .adjustments) ?? []
    }
}

/// `amount` âm = trừ, dương = thu thêm; `appliesToMonth` `YYYY-MM`, `nil` = em không còn kỳ sau.
struct AttendanceAdjustmentDTO: Decodable, Equatable, Sendable {
    let studentId: String
    let amount: Int
    var appliesToMonth: String?
}

/// `result`: applied | duplicate | stale | rejected.
struct MutationResultDTO: Decodable, Equatable, Sendable {
    let clientMutationId: String
    let studentId: String
    let result: String
    var errorCode: String?
    var current: CurrentDTO?
}

struct CurrentDTO: Decodable, Equatable, Sendable {
    let status: String
    var note: String?
    var clientUpdatedAt: String?
}

private struct ClassDetailDTO: Decodable, Sendable {
    struct Rule: Decodable, Sendable { let weekday: Int }
    var scheduleRules: [Rule] = []
}

/// Nguồn dữ liệu điểm danh; test thay bằng bản giả.
protocol AttendanceService: Sendable {
    func get(sessionId: String) async throws -> SessionAttendanceDTO
    /// `key` = `Idempotency-Key`: UUID mỗi lô, giữ nguyên khi thử lại hoặc phát lại từ outbox.
    func sync(key: String, body: SyncRequestDTO) async throws -> SyncResultDTO
    /// Thứ ISO (1 = Thứ Hai … 7 = Chủ Nhật) của quy tắc lặp của lớp.
    func repeatWeekdays(classId: String) async throws -> [Int]
    /// Lịch sử sửa điểm danh của một buổi (T05d), mới nhất trước; `cursor` `nil` = trang đầu.
    func history(sessionId: String, cursor: String?) async throws -> AttendanceHistoryDTO
}

struct AttendanceAPI: AttendanceService {
    let api: APIClient

    func get(sessionId: String) async throws -> SessionAttendanceDTO {
        try await api.request("GET", "sessions/\(sessionId)/attendance")
    }

    func sync(key: String, body: SyncRequestDTO) async throws -> SyncResultDTO {
        try await api.request("POST", "attendance/sync", body: body, headers: ["Idempotency-Key": key])
    }

    func repeatWeekdays(classId: String) async throws -> [Int] {
        let detail: ClassDetailDTO = try await api.request("GET", "classes/\(classId)")
        return detail.scheduleRules.map(\.weekday)
    }

    func history(sessionId: String, cursor: String?) async throws -> AttendanceHistoryDTO {
        var query = [URLQueryItem(name: "limit", value: "30")]
        if let cursor { query.append(URLQueryItem(name: "cursor", value: cursor)) }
        return try await api.request("GET", "sessions/\(sessionId)/attendance/history", query: query)
    }
}
