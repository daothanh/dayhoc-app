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
    /// Đang gửi dời / hủy / tạo buổi bù.
    private(set) var busy = false
    private(set) var notice: ScheduleNotice?

    private let source: any ScheduleDataSource
    private let now: () -> Date
    let timeZone: TimeZone
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var task: Task<Void, Never>?

    // shortcut: dùng múi giờ máy thay cho múi giờ tenant, đổi khi membership có timezone
    init(source: any ScheduleDataSource, now: @escaping () -> Date = { .now }, timeZone: TimeZone = .autoupdatingCurrent) {
        self.source = source
        self.now = now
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
        failed = false
        offline = false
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

    private func load() async {
        let target = week
        loading = true
        failed = false
        do {
            let list = try await fetch(target)
            try Task.checkCancellation()
            guard week == target else { return }
            sessions = list
            loading = false
            offline = false
        } catch {
            if Task.isCancelled || error is CancellationError || week != target { return }
            loading = false
            if sessions == nil {
                failed = true
            } else if let kind = (error as? APIError)?.kind, kind == .offline || kind == .timeout {
                offline = true
            }
        }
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
        return dtos.compactMap { dto -> TodaySession? in
            guard let start = parseInstant(dto.startsAt), let end = parseInstant(dto.endsAt) else { return nil }
            let cls = byClass[dto.classId]
            return TodaySession(
                id: dto.id,
                className: dto.className,
                start: start,
                end: end,
                kind: classify(status: dto.status, start: start, end: end, now: current),
                enrolled: cls?.enrolledCount,
                location: cls?.location.flatMap { $0.isEmpty ? nil : $0 },
                attended: nil,
                total: nil,
                status: dto.status,
                classId: dto.classId,
                isMakeup: dto.isMakeup
            )
        }.sorted { $0.start < $1.start }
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
