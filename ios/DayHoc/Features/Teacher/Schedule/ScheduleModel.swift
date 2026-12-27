import Foundation
import Observation

/// Kết quả đổi lịch, màn báo một lần rồi gọi `noticeShown()`.
enum ScheduleNotice: Equatable {
    case rescheduled, madeUp, cancelled
    case failed(APIError)
}

/// [T05] Lịch của giáo viên: một tuần mỗi lần tải; dời, hủy, tạo buổi bù (US-2.2).
/// Cùng ca kiểm thử với `ScheduleViewModelTest` bên Android.
@Observable @MainActor
final class ScheduleModel {
    private(set) var selected: Date
    private(set) var week: Date
    /// Buổi của `week`, xếp theo giờ bắt đầu; `nil` khi chưa tải xong tuần này.
    private(set) var sessions: [TodaySession]?
    private(set) var loading = true
    private(set) var failed = false
    /// Tải lại lỗi mạng khi đang có dữ liệu: giữ dữ liệu cũ, hiện banner ngoại tuyến.
    private(set) var offline = false
    /// Như `offline` nhưng có mạng mà server lỗi hoặc trả lời chậm.
    private(set) var stale = false
    /// Cùng `failed`: mất mạng mà máy chưa lưu gì.
    private(set) var nothingSaved = false
    /// Khoảng ngày mà bản lưu trên máy có; `nil` = `sessions` đủ cả tuần.
    private(set) var savedDays: ClosedRange<String>?
    /// Lúc tải `sessions` từ server.
    private(set) var updatedAt: Date?
    /// Đang gửi dời / hủy / tạo buổi bù.
    private(set) var busy = false
    private(set) var notice: ScheduleNotice?

    /// Đang hiện dữ liệu cũ: không dời, hủy, tạo buổi (D4).
    var usingSaved: Bool { offline || stale }

    private let source: any ScheduleDataSource
    private let now: () -> Date
    /// Bản lưu để mở khi mất mạng; `nil` = không dùng.
    private let savedSchedule: OfflineSchedule?
    let timeZone: TimeZone
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var task: Task<Void, Never>?

    init(
        source: any ScheduleDataSource,
        now: @escaping () -> Date = { .now },
        timeZone: TimeZone = .autoupdatingCurrent,
        savedSchedule: OfflineSchedule? = nil
    ) {
        self.source = source
        self.now = now
        self.savedSchedule = savedSchedule
        self.timeZone = timeZone
        let today = now()
        selected = today
        week = weekStart(today, timeZone)
    }

    /// Chạm ô ngày; sang tuần khác thì tải tuần đó.
    func select(_ date: Date) {
        let newWeek = weekStart(date, timeZone)
        let changed = newWeek != week
        selected = date
        guard changed else { return }
        week = newWeek
        sessions = nil
        savedDays = nil
        failed = false
        task?.cancel()
        task = Task { await load() }
    }

    func shiftWeek(_ weeks: Int) { select(addDays(selected, 7 * weeks, timeZone)) }

    /// Lần gọi mới hủy lần đang chạy; lần bị hủy không ghi gì.
    func refresh() async {
        task?.cancel()
        let t = Task { await load() }
        task = t
        await t.value
    }

    /// Đợi lần tải đang chạy xong (test).
    func idle() async { await task?.value }

    func noticeShown() { notice = nil }

    private struct SavedWeek {
        let sessions: [TodaySession]
        let days: ClosedRange<String>?
        let updatedAt: Date?
    }

    private func load() async {
        let target = week
        loading = true
        failed = false
        nothingSaved = false
        // Có bản lưu thì chờ mạng chừng này rồi hiện bản lưu, không chặn người dùng.
        let slow = savedSchedule.map { saved in
            Task {
                try await Task.sleep(for: saved.wait)
                guard let show = await savedWeek(target), !Task.isCancelled, week == target else { return }
                apply(show)
                stale = !offline
            }
        }
        defer { slow?.cancel() }
        do {
            let list = try await fetch(target)
            try Task.checkCancellation()
            guard week == target else { return }
            sessions = list
            loading = false
            offline = false
            stale = false
            savedDays = nil
            updatedAt = now()
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            slow?.cancel()
            let api = error as? APIError
            let network = api?.kind == .offline
            let show = api?.allowsCache == true ? await savedWeek(target) : nil
            if Task.isCancelled || week != target { return }
            loading = false
            if let show {
                apply(show)
                offline = network
                stale = !network
            } else if sessions == nil {
                failed = true
                offline = false
                stale = false
                nothingSaved = network
            }
        }
    }

    /// Buổi của tuần `target` đang có (đủ tuần), không thì từ bản lưu trên máy; `nil` = máy chưa lưu gì.
    private func savedWeek(_ target: Date) async -> SavedWeek? {
        if let sessions, week == target, savedDays == nil {
            let at = updatedAt
            return SavedWeek(sessions: await savedSchedule?.withRosters(sessions) ?? sessions, days: nil, updatedAt: at)
        }
        guard let savedSchedule, let saved = await savedSchedule.load(now: now()) else { return nil }
        let list = await savedSchedule.withRosters(saved.sessions.filter { weekStart($0.start, timeZone) == target })
        return SavedWeek(sessions: list.sorted { $0.start < $1.start }, days: saved.from...saved.to, updatedAt: saved.at)
    }

    private func apply(_ saved: SavedWeek) {
        sessions = saved.sessions
        savedDays = saved.days
        updatedAt = saved.updatedAt
    }

    private func fetch(_ target: Date) async throws -> [TodaySession] {
        let source = source
        let tz = timeZone
        let from = dayString(target, tz)
        let to = dayString(addDays(target, 6, tz), tz)
        async let sessionsTask = source.sessions(from: from, to: to)
        // Sĩ số, địa điểm chỉ để hiển thị: lỗi thì bỏ.
        async let classesTask: [ClassInfoDTO]? = {
            do { return try await source.classes() } catch is CancellationError { throw CancellationError() } catch { return nil }
        }()
        let dtos = try await sessionsTask
        let byClass = Dictionary((try await classesTask ?? []).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let current = now()
        return dtos.compactMap { $0.toSession(byClass[$0.classId], now: current) }.sorted { $0.start < $1.start }
    }

    /// Dời buổi (hoặc tạo buổi bù cho buổi đã hủy khi `makeup`) sang `startsAt`; xong thì `onDone` và tải lại tuần.
    func reschedule(_ s: TodaySession, startsAt: String, makeup: Bool, onDone: () -> Void) async {
        let source = source
        await change(makeup ? .madeUp : .rescheduled, onDone) {
            if makeup {
                try await self.keys.run("makeup:\(s.id)", startsAt) { try await source.makeup(s.id, startsAt: startsAt, key: $0) }
            } else {
                try await self.keys.run("reschedule:\(s.id)", startsAt) { try await source.reschedule(s.id, startsAt: startsAt, key: $0) }
            }
        }
    }

    func cancel(_ s: TodaySession, onDone: () -> Void) async {
        let source = source
        await change(.cancelled, onDone) {
            try await self.keys.run("cancel:\(s.id)", "") { try await source.cancel(s.id, key: $0) }
        }
    }

    private func change(_ ok: ScheduleNotice, _ onDone: () -> Void, _ call: () async throws -> Void) async {
        guard !busy else { return }
        busy = true
        do {
            try await call()
            busy = false
            notice = ok
            onDone()
            await refresh()
        } catch {
            busy = false
            notice = .failed(error as? APIError ?? APIError(kind: .invalidResponse))
        }
    }
}
