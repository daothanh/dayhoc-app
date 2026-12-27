import Foundation

/// Buổi còn điểm danh của một em lưu trên máy, chưa lên server. Lô cũ có thể thiếu ngày và tên lớp.
struct WaitingSession: Equatable, Sendable {
    let sessionId: String
    var className: String?
    var date: String?
    /// Lớp chỉ đọc vì vượt gói: gửi lại vẫn bị từ chối, chỉ bỏ được.
    var planLimited = false

    /// Không rõ ngày thì coi như chặn: cho nghỉ rồi thì điểm danh này không ghi được nữa.
    func blocks(_ effectiveOn: String) -> Bool { date.map { $0 >= effectiveOn } ?? true }
}

/// Điểm danh chưa gửi trên máy này, cho màn đổi trạng thái học của em (C9).
protocol PendingAttendance: Sendable {
    func of(_ studentId: String) async throws -> [WaitingSession]
    /// Gửi hết phần còn chờ; gọi lại `of` để biết còn gì.
    func send() async throws
    /// Bỏ điểm danh bị từ chối vì vượt gói của các buổi này.
    func discard(_ sessionIds: Set<String>) async throws
}

struct OutboxPendingAttendance: PendingAttendance {
    let outbox: any OutboxStore
    let roster: any RosterCache
    let engine: AttendanceSyncEngine
    let owner: @Sendable () -> OutboxOwner?

    private func mine() async throws -> [OutboxBatch] {
        guard let me = owner() else { return [] }
        return try await outbox.all().filter { $0.owner == me }
    }

    func of(_ studentId: String) async throws -> [WaitingSession] {
        let bySession = Dictionary(grouping: try await mine().filter { $0.mutations.contains { $0.studentId == studentId } }, by: \.sessionId)
        var out: [WaitingSession] = []
        for (id, batches) in bySession {
            let context = batches.compactMap(\.context).last
            let saved = await roster.snapshot(sessionId: id, owner: batches[0].owner)
            out.append(WaitingSession(
                sessionId: id, className: saved?.className ?? context?.className, date: saved?.sessionDate ?? context?.sessionDate,
                planLimited: batches.contains(where: planLimited)
            ))
        }
        return out.sorted { ($0.date ?? "", $0.sessionId) < ($1.date ?? "", $1.sessionId) }
    }

    func send() async throws {
        try Task.checkCancellation()
        // Giáo viên chủ động gửi nên lô đã lỗi cũng thử lại; lô vượt gói thì để giáo viên quyết.
        for id in Set(try await mine().filter { $0.state == .failed && !planLimited($0) }.map(\.sessionId)) { try await engine.retryFailed(sessionId: id) }
        _ = try await engine.flush()
    }

    func discard(_ sessionIds: Set<String>) async throws {
        try await engine.exclusive {
            try Task.checkCancellation()
            for batch in try await mine() where sessionIds.contains(batch.sessionId) && planLimited(batch) {
                try await outbox.remove(batch.idempotencyKey)
            }
        }
    }

    private func planLimited(_ b: OutboxBatch) -> Bool { b.state == .failed && b.errorCode == readOnlyPlanLimit }
}

extension RosterCache {
    /// Bản chụp của buổi; `nil` = máy không còn, hoặc không đọc được.
    func snapshot(sessionId: String, owner: OutboxOwner) async -> SessionAttendanceDTO? {
        guard let json = await get(sessionId: sessionId, owner: owner) else { return nil }
        return try? JSONDecoder().decode(SessionAttendanceDTO.self, from: Data(json.utf8))
    }

    func put(_ dto: SessionAttendanceDTO, owner: OutboxOwner) async {
        guard let data = try? JSONEncoder().encode(dto) else { return }
        await put(sessionId: dto.sessionId, owner: owner, json: String(decoding: data, as: UTF8.self))
    }
}
