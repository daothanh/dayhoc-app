import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (schedule_sessions, schedule_reschedule, schedule_cancel, schedule_makeup).

/// Nguồn dữ liệu của tab Lịch; test thay bằng bản giả. Lệnh ghi nhận `key` = `Idempotency-Key`.
protocol ScheduleDataSource: Sendable {
    /// `from`, `to`: ngày `yyyy-MM-dd` theo múi giờ tenant, gồm cả hai đầu, tối đa 62 ngày.
    func sessions(from: String, to: String) async throws -> [SessionDTO]
    func classes() async throws -> [ClassInfoDTO]
    func reschedule(_ id: String, startsAt: String, key: String) async throws
    func cancel(_ id: String, key: String) async throws
    /// `id` là buổi gốc đã hủy; server tạo buổi bù mới (201).
    func makeup(_ id: String, startsAt: String, key: String) async throws
}

/// Thời lượng bỏ trống: server giữ thời lượng buổi gốc.
private struct StartsAtRequest: Encodable, Sendable { let startsAt: String }
private struct CancelRequest: Encodable, Sendable {}

struct ScheduleAPI: ScheduleDataSource {
    let api: APIClient

    func sessions(from: String, to: String) async throws -> [SessionDTO] {
        try await TodayAPI(api: api).sessions(from: from, to: to)
    }

    func classes() async throws -> [ClassInfoDTO] { try await TodayAPI(api: api).classes() }

    func reschedule(_ id: String, startsAt: String, key: String) async throws {
        try await api.send("POST", "sessions/\(id)/reschedule", body: StartsAtRequest(startsAt: startsAt), headers: ["Idempotency-Key": key])
    }

    func cancel(_ id: String, key: String) async throws {
        try await api.send("POST", "sessions/\(id)/cancel", body: CancelRequest(), headers: ["Idempotency-Key": key])
    }

    func makeup(_ id: String, startsAt: String, key: String) async throws {
        try await api.send("POST", "sessions/\(id)/makeup", body: StartsAtRequest(startsAt: startsAt), headers: ["Idempotency-Key": key])
    }
}
