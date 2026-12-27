import Foundation

/// Nội dung bản lưu: chỉ buổi và lớp, không có số tiền. `from`, `to`: ngày theo múi giờ tenant, gồm cả hai đầu.
struct ScheduleSnapshot: Codable, Sendable {
    let from: String
    let to: String
    let sessions: [SessionDTO]
    let classes: [ClassInfoDTO]
}

/// Lịch lưu trên máy của lần tải gần nhất, lúc `at`.
struct SavedSchedule: Sendable {
    let from: String
    let to: String
    let at: Date
    let sessions: [TodaySession]
}

/// Lịch 7 ngày trước đến 7 ngày sau và danh sách học sinh các buổi hôm nay, ngày mai, lưu để mở khi mất mạng (D2, D3).
/// Gắn với người dùng và tenant đang mở; lỗi đọc, ghi, tải đều bỏ qua, bản cũ giữ nguyên.
struct OfflineSchedule: Sendable {
    let api: any ScheduleDataSource
    let attendance: any AttendanceService
    let cache: any JsonCache
    let roster: any RosterCache
    let owner: @Sendable () -> OutboxOwner?
    /// Vừa vào app bằng vai trò đã lưu: mạng đã được chờ rồi, không chờ đủ lần nữa.
    let alreadyWaited: @MainActor @Sendable () -> Bool
    var cacheWait: Duration = APIError.cacheWait

    private static let cacheKind = "schedule"
    private static let days = 7

    /// Chờ mạng chừng này rồi hiện bản lưu.
    @MainActor var wait: Duration { alreadyWaited() ? .milliseconds(500) : cacheWait }

    /// Tải trước, gọi khi đang có mạng.
    func refresh(now: Date, _ tz: TimeZone) async {
        guard let me = owner() else { return }
        let from = dayString(addDays(now, -Self.days, tz), tz)
        let to = dayString(addDays(now, Self.days, tz), tz)
        guard let sessions = try? await api.sessions(from: from, to: to), let classes = try? await api.classes(),
              let data = try? JSONEncoder().encode(ScheduleSnapshot(from: from, to: to, sessions: sessions, classes: classes)),
              !Task.isCancelled, owner() == me else { return }
        await cache.cache(kind: Self.cacheKind, userId: me.userId, tenantId: me.tenantId, json: String(decoding: data, as: UTF8.self))
        let soon = [dayString(now, tz), dayString(addDays(now, 1, tz), tz)]
        for s in sessions where s.status != "cancelled" && parseInstant(s.startsAt).map({ soon.contains(dayString($0, tz)) }) == true {
            do {
                let dto = try await attendance.get(sessionId: s.id)
                if Task.isCancelled || owner() != me { return }
                await roster.put(dto, owner: me)
            } catch {
                // Mất mạng, bị hủy thì dừng; lỗi riêng của một buổi thì bỏ qua buổi đó.
                if Task.isCancelled || (error as? APIError)?.allowsCache == true { return }
            }
        }
    }

    func load(now: Date) async -> SavedSchedule? {
        guard let me = owner(),
              let entry = await cache.cached(kind: Self.cacheKind, userId: me.userId, tenantId: me.tenantId),
              let saved = try? JSONDecoder().decode(ScheduleSnapshot.self, from: Data(entry.json.utf8)), saved.from <= saved.to
        else { return nil }
        let classes = Dictionary(saved.classes.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return SavedSchedule(
            from: saved.from, to: saved.to, at: Date(timeIntervalSince1970: Double(entry.cachedAt) / 1000),
            sessions: saved.sessions.compactMap { $0.toSession(classes[$0.classId], now: now) }
        )
    }

    /// Buổi chưa có danh sách học sinh trên máy thì cần mạng; buổi đã điểm danh thì đếm số có mặt từ danh sách đó.
    func withRosters(_ sessions: [TodaySession]) async -> [TodaySession] {
        let me = owner()
        var out = sessions
        for i in out.indices where out[i].status != "cancelled" {
            var list: SessionAttendanceDTO?
            if let me { list = await roster.snapshot(sessionId: out[i].id, owner: me) }
            out[i].needsNetwork = list == nil
            if let items = list?.items, out[i].status == "taught", out[i].attended == nil, items.contains(where: { $0.status != nil }) {
                out[i].attended = items.count { $0.status == AttStatus.present.rawValue || $0.status == AttStatus.late.rawValue }
                out[i].total = items.count
            }
        }
        return out
    }
}
