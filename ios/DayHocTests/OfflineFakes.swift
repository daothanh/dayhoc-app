import Foundation
import os
@testable import DayHoc

/// `JsonCache` trong bộ nhớ, cùng luật với `LocalStore`: chỉ ghi cho người đang đăng nhập.
final class MemoryJsonCache: JsonCache, Sendable {
    struct Key: Hashable { let kind: String, userId: String, tenantId: String }
    private struct State {
        var user: String? = "u1"
        var now: Int64 = 1
        var entries: [Key: CachedJson] = [:]
    }

    private let state = OSAllocatedUnfairLock(initialState: State())

    var entries: [Key: CachedJson] { state.withLock { $0.entries } }
    func setUser(_ id: String?) { state.withLock { $0.user = id } }
    func setNow(_ at: Date) { state.withLock { $0.now = Int64(at.timeIntervalSince1970 * 1000) } }

    func userId() -> String? { state.withLock { $0.user } }
    func cached(kind: String, userId: String, tenantId: String) async -> CachedJson? {
        entries[Key(kind: kind, userId: userId, tenantId: tenantId)]
    }

    func cache(kind: String, userId: String, tenantId: String, json: String) async {
        state.withLock { s in
            guard s.user == userId else { return }
            s.entries = s.entries.filter { $0.key.userId == userId }
            s.entries[Key(kind: kind, userId: userId, tenantId: tenantId)] = CachedJson(json: json, cachedAt: s.now)
        }
    }

    func keepTenants(userId: String, tenantIds: Set<String>) async {
        state.withLock { s in
            s.entries = s.entries.filter { $0.key.userId != userId || $0.key.tenantId.isEmpty || tenantIds.contains($0.key.tenantId) }
        }
    }
}

/// Danh sách học sinh theo buổi và chủ.
actor OwnedRoster: RosterCache {
    struct Key: Hashable {
        let sessionId, userId, tenantId: String
        init(_ sessionId: String, _ owner: OutboxOwner) { (self.sessionId, userId, tenantId) = (sessionId, owner.userId, owner.tenantId) }
    }

    private(set) var map: [Key: String] = [:]
    func get(sessionId: String, owner: OutboxOwner) -> String? { map[Key(sessionId, owner)] }
    func put(sessionId: String, owner: OutboxOwner, json: String) { map[Key(sessionId, owner)] = json }
    func remove(sessionId: String) { map = map.filter { $0.key.sessionId != sessionId } }
}

/// Một server cho Hôm nay, Lịch và danh sách học sinh (`OfflineScheduleTest.Server` bên Android).
actor OfflineServer: ScheduleDataSource, TodayDataSource, AttendanceService {
    private var down: APIError?
    private var gate: AsyncGate?
    private var rosterGate: AsyncGate?
    private var forbiddenRoster: String?
    private var onRoster: @Sendable () -> Void = {}
    private var taught: Set<String> = []
    private(set) var calls: [String] = []
    private(set) var rosterCalls: [String] = []

    func setDown(_ error: APIError?) { down = error }
    func setGate(_ g: AsyncGate?) { gate = g }
    func setRosterGate(_ g: AsyncGate?) { rosterGate = g }
    func setForbiddenRoster(_ id: String) { forbiddenRoster = id }
    func setOnRoster(_ f: @escaping @Sendable () -> Void) { onRoster = f }
    func markTaught(_ id: String) { taught.insert(id) }

    private func s(_ id: String, _ name: String, _ day: String, _ status: String = "planned", hour: String = "17") -> SessionDTO {
        SessionDTO(id: id, classId: "c1", className: name, startsAt: "\(day)T\(hour):30:00+07:00", endsAt: "\(day)T\(hour):59:00+07:00",
                   status: taught.contains(id) ? "taught" : status)
    }

    private var all: [SessionDTO] {
        [s("past", "Lý 8", "2026-11-05", "taught"), s("taught", "Toán 7", "2026-11-11", "taught", hour: "15"), s("now", "Toán 9A", "2026-11-11"),
         s("cancelled", "Sử 6", "2026-11-11", "cancelled", hour: "20"), s("tomorrow", "Hóa 9", "2026-11-12"), s("next", "Văn 9", "2026-11-18")]
    }

    private func answer() async throws {
        await gate?.wait()
        if let down { throw down }
    }

    func sessions(from: String, to: String) async throws -> [SessionDTO] {
        let now = all
        try await answer()
        calls.append("\(from)…\(to)")
        return now.filter { from <= $0.startsAt.prefix(10) && $0.startsAt.prefix(10) <= to }
    }

    func classes() async throws -> [ClassInfoDTO] {
        try await answer()
        return [ClassInfoDTO(id: "c1", name: "Toán 9A", enrolledCount: 18)]
    }

    func get(sessionId: String) async throws -> SessionAttendanceDTO {
        let session = all.first { $0.id == sessionId }
        try await answer()
        await rosterGate?.wait()
        rosterCalls.append(sessionId)
        guard let session, sessionId != forbiddenRoster else { throw httpError(403, "FORBIDDEN") }
        onRoster()
        let done = session.status == "taught"
        let date = String(session.startsAt.prefix(10))
        return SessionAttendanceDTO(
            sessionId: sessionId, classId: "c1", className: session.className, sessionDate: date, startsAt: session.startsAt, sessionStatus: session.status,
            // Như server: buổi tương lai chưa điểm danh được.
            canEdit: date <= "2026-11-11", editableUntil: "2026-11-\((Int(date.suffix(2)) ?? 0) + 7)T23:59:59+07:00",
            items: [item("s1", "An", done ? "present" : nil), item("s2", "Bình", done ? "late" : nil), item("s3", "Chi", done ? "excused" : nil)],
            serverTime: "2026-11-11T17:45:00+07:00"
        )
    }

    func onboarding() async throws -> OnboardingDTO { try await answer(); return OnboardingDTO(steps: [], currentStep: nil) }
    func receivables() async throws -> ReceivablesDTO {
        try await answer()
        return ReceivablesDTO(items: [], total: 0, summary: ReceivablesSummaryDTO(
            totalAmount: 90_000_000, buckets: [], overdue: OverdueDebtDTO(studentCount: 2, totalAmount: 64_000_000)))
    }
    func unreadCount(membershipId: String?) async throws -> Int { try await answer(); return 3 }
    func attendance(sessionId: String) async throws -> AttendanceDTO {
        try await answer()
        return AttendanceDTO(items: [], summary: .init())
    }

    func reschedule(_ id: String, startsAt: String, key: String) async throws { throw InjectedError() }
    func cancel(_ id: String, key: String) async throws { throw InjectedError() }
    func makeup(_ id: String, startsAt: String, key: String) async throws { throw InjectedError() }
    func sync(key: String, body: SyncRequestDTO) async throws -> SyncResultDTO { throw InjectedError() }
    func repeatWeekdays(classId: String) async throws -> [Int] { [] }
    func history(sessionId: String, cursor: String?) async throws -> AttendanceHistoryDTO { throw InjectedError() }
}

/// Đợi tới khi `done`, tối đa 5 giây.
@MainActor func eventually(_ done: () async -> Bool) async {
    for _ in 0..<500 {
        if await done() { return }
        try? await Task.sleep(for: .milliseconds(10))
    }
}
