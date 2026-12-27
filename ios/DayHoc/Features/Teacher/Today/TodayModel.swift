import Foundation
import Observation

/// Buổi gần nhất sau hôm nay, dùng cho mô tả Empty.
struct NextSession: Equatable, Sendable {
    let className: String
    let day: Date
    let time: String
}

struct TodayData: Equatable, Sendable {
    let date: Date
    var sessions: [TodaySession]
    let next: NextSession?
    var setupSteps: [OnboardingStep]
    /// `nil` khi không lấy được công nợ: ẩn cả section "Cần xử lý".
    var overdue: OverdueDebtDTO?
    var unread: Int
    /// Lúc tải dữ liệu này từ server.
    let updatedAt: Date
}

/// [T03] Hôm nay của giáo viên. Sessions và classes là bắt buộc; onboarding, receivables, notifications
/// và attendance lỗi thì phần đó ẩn hoặc rơi về chip không số. Không tải được thì hiện bản lưu.
/// Cùng ca kiểm thử với `TodayViewModelTest` bên Android.
@Observable @MainActor
final class TodayModel {
    private(set) var data: TodayData?
    /// Lần tải đầu, chưa có dữ liệu: hiện skeleton.
    private(set) var loading = true
    /// Tải lại khi đã có dữ liệu (kéo xuống, quay lại màn).
    private(set) var refreshing = false
    /// Đếm lần làm mới lỗi không do mạng khi đã có dữ liệu (5xx, sai định dạng): màn báo toast mỗi lần tăng.
    private(set) var refreshFailures = 0
    /// Lần tải đầu lỗi: hiện trạng thái lỗi + Thử lại.
    private(set) var failed = false
    /// Tải lại lỗi do mạng khi đang có dữ liệu cũ: giữ dữ liệu, hiện banner ngoại tuyến.
    private(set) var offline = false
    /// Như `offline` nhưng có mạng mà server lỗi hoặc trả lời chậm.
    private(set) var stale = false
    /// Cùng `failed`: mất mạng mà máy chưa lưu gì.
    private(set) var nothingSaved = false

    /// Đang hiện dữ liệu cũ: không có số nợ, không dời, hủy, tạo buổi (D4).
    var usingSaved: Bool { offline || stale }

    /// Mã buổi có lô điểm danh chưa đồng bộ trong outbox (đọc cục bộ, không đợi mạng), và trong đó buổi có lô lỗi.
    /// Chỉ tính lô của chủ hiện tại (T03 không hiện lô của người khác).
    var pendingSessions: Set<String> { Set(ownBatches.map(\.sessionId)) }
    /// Lô lỗi chia hai: `failedSessions` có lô lỗi khác lớp chỉ đọc ("Đồng bộ lỗi"), `awaitingUpgradeSessions` mọi lô lỗi
    /// đều do lớp chỉ đọc vì vượt gói ("Chờ nâng cấp").
    var failedSessions: Set<String> { classifyFailed(ownBatches).failed }
    var awaitingUpgradeSessions: Set<String> { classifyFailed(ownBatches).awaitingUpgrade }
    private var batches: [OutboxBatch] = []
    private var owner: OutboxOwner?
    private var ownBatches: [OutboxBatch] { owner.map { o in batches.filter { $0.owner == o } } ?? [] }

    var syncing: Bool { loading || refreshing }

    private let source: any TodayDataSource
    private let now: () -> Date
    private let tz: TimeZone
    /// Bản lưu để mở khi mất mạng; `nil` = không dùng.
    private let savedSchedule: OfflineSchedule?
    /// Vai trò đang mở: chuông đếm tin của đúng vai trò này.
    private let membershipId: String?
    /// Lỗi khi lấy số chưa đọc (`MembershipStore.onRoleError`).
    private let onNotificationsError: (APIError) -> Void
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var outboxTask: Task<Void, Never>?
    @ObservationIgnored private var ownerTask: Task<Void, Never>?
    @ObservationIgnored private var saveJob: Task<Void, Never>?

    init(
        source: any TodayDataSource,
        now: @escaping () -> Date = { .now },
        timeZone: TimeZone = .autoupdatingCurrent,
        outbox: AsyncStream<[OutboxBatch]>? = nil,
        owner: AsyncStream<OutboxOwner?>? = nil,
        membershipId: String? = nil,
        onNotificationsError: @escaping (APIError) -> Void = { _ in },
        savedSchedule: OfflineSchedule? = nil
    ) {
        self.source = source
        self.now = now
        tz = timeZone
        self.savedSchedule = savedSchedule
        self.membershipId = membershipId
        self.onNotificationsError = onNotificationsError
        if let outbox {
            outboxTask = Task { [weak self] in
                for await list in outbox {
                    guard let self else { return }
                    self.batches = list
                }
            }
        }
        if let owner {
            ownerTask = Task { [weak self] in
                for await o in owner {
                    guard let self else { return }
                    self.owner = o
                }
            }
        }
    }

    deinit {
        outboxTask?.cancel()
        ownerTask?.cancel()
        saveJob?.cancel()
    }

    var timeZone: TimeZone { tz }

    /// Màn Thông báo đóng/đổi số chưa đọc: cập nhật chấm chuông không cần tải lại cả màn.
    func setUnread(_ count: Int) { data?.unread = count }

    /// Lần đầu và mọi lần quay lại màn: tải mới. Lần gọi mới hủy lần đang chạy (đổi tab, về nền rồi quay lại),
    /// nên không có lần nào thoát sớm làm skeleton kẹt; lần bị hủy không ghi gì.
    func refresh() async {
        task?.cancel()
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        let first = data == nil
        loading = first
        refreshing = !first
        failed = false
        nothingSaved = false
        // Có bản lưu thì chờ mạng chừng này rồi hiện bản lưu, không chặn người dùng.
        let slow = savedSchedule.map { saved in
            Task {
                try await Task.sleep(for: saved.wait)
                guard let kept = await savedData(), !Task.isCancelled else { return }
                data = kept
                loading = false
                refreshing = true
                stale = !offline
            }
        }
        defer { slow?.cancel() }
        do {
            let fresh = try await fetch()
            try Task.checkCancellation()
            data = fresh
            offline = false
            stale = false
            loading = false
            refreshing = false
            saveJob?.cancel()
            saveJob = Task { [savedSchedule, now, tz] in await savedSchedule?.refresh(now: now(), tz) }
        } catch {
            // Bị hủy (lần tải mới đã thay chỗ): không đụng trạng thái, lần mới tự đặt.
            if Task.isCancelled || error is CancellationError { return }
            slow?.cancel()
            let api = error as? APIError
            let network = api?.kind == .offline
            let useSaved = api?.allowsCache == true
            let kept = useSaved ? await savedData() : data
            if Task.isCancelled { return }
            loading = false
            refreshing = false
            if kept == nil {
                data = nil
                failed = true
                nothingSaved = network
                offline = false
                stale = false
            } else if useSaved {
                data = kept
                offline = network
                stale = !network
            } else {
                refreshFailures += 1
            }
        }
    }

    /// Dữ liệu hôm nay đang có, không thì bản lưu trên máy; bỏ số nợ và việc thiết lập vì cần mạng. `nil` = không có gì cho hôm nay.
    private func savedData() async -> TodayData? {
        let current = now()
        let today = dayString(current, tz)
        if var kept = data, dayString(kept.date, tz) == today {
            kept.sessions = await savedSchedule?.withRosters(kept.sessions) ?? kept.sessions
            kept.setupSteps = []
            kept.overdue = nil
            return kept
        }
        guard let savedSchedule, let saved = await savedSchedule.load(now: current), saved.from <= today, today <= saved.to else { return nil }
        let next = saved.sessions.filter { $0.status == "planned" && dayString($0.start, tz) > today }.min { $0.start < $1.start }
        return TodayData(
            date: current,
            sessions: sortSessions(await savedSchedule.withRosters(saved.sessions.filter { dayString($0.start, tz) == today })),
            next: next.map { NextSession(className: $0.className, day: $0.start, time: formatTime($0.start, tz)) },
            setupSteps: [],
            overdue: nil,
            unread: 0,
            updatedAt: saved.at
        )
    }

    private func fetch() async throws -> TodayData {
        let source = source
        let membershipId = membershipId
        let current = now()
        let day = dayString(current, tz)
        async let sessionsTask = source.sessions(from: day, to: day)
        async let classesTask = source.classes()
        async let onboardingTask = Self.soft { try await source.onboarding() }
        async let receivablesTask = Self.soft { try await source.receivables() }
        async let unreadTask = Self.capture { try await source.unreadCount(membershipId: membershipId) }

        let dtos = try await sessionsTask
        let byClass = Dictionary(try await classesTask.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        // Buổi đã điểm danh: lấy số có mặt / sĩ số; lỗi thì chip không số.
        var attendance: [String: AttendanceDTO] = [:]
        try await withThrowingTaskGroup(of: (String, AttendanceDTO?).self) { group in
            for s in dtos where s.status == "taught" {
                group.addTask { (s.id, try await Self.soft { try await source.attendance(sessionId: s.id) }) }
            }
            for try await (id, a) in group { attendance[id] = a }
        }
        let list = dtos.compactMap { $0.toSession(byClass[$0.classId], now: current, attendance: attendance[$0.id]) }
        let next = list.isEmpty ? try await nextSession(after: current) : nil
        let onboarding = try await onboardingTask
        let receivables = try await receivablesTask
        let unread: Int?
        switch try await unreadTask {
        case .success(let count):
            unread = count
        case .failure(let error):
            if let api = error as? APIError { onNotificationsError(api) }
            unread = nil
        }
        return TodayData(
            date: current,
            sessions: sortSessions(list),
            next: next,
            setupSteps: onboarding.map(skippedSetupSteps) ?? [],
            overdue: receivables?.summary.overdue,
            unread: unread ?? data?.unread ?? 0,
            updatedAt: current
        )
    }

    private func nextSession(after current: Date) async throws -> NextSession? {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = tz
        guard let from = cal.date(byAdding: .day, value: 1, to: current),
              let to = cal.date(byAdding: .day, value: 14, to: current)
        else { return nil }
        guard let items = try await Self.soft({ try await source.sessions(from: dayString(from, tz), to: dayString(to, tz)) }),
              let s = earliestPlanned(items), let start = parseInstant(s.startsAt)
        else { return nil }
        return NextSession(className: s.className, day: start, time: formatTime(start, tz))
    }

    /// Lỗi API của phần không bắt buộc: bỏ qua, trả `nil`. Hủy tác vụ thì ném lại để không ghi dữ liệu thiếu.
    private nonisolated static func soft<T: Sendable>(_ block: @Sendable () async throws -> T) async throws -> T? {
        switch try await capture(block) {
        case .success(let value): value
        case .failure: nil
        }
    }

    private nonisolated static func capture<T: Sendable>(_ block: @Sendable () async throws -> T) async throws -> Result<T, any Error> {
        do {
            return .success(try await block())
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            return .failure(error)
        }
    }
}

/// Buổi có lô điểm danh trong outbox: `pending` = mọi lô (chờ và lỗi); `failed`, `awaitingUpgrade` như `classifyFailed`;
/// `stalled` = phần của `failed` mà mọi lô lỗi đều gửi lại được (`isResendable`).
struct OutboxSessions: Equatable, Sendable {
    var pending: Set<String> = []
    var failed: Set<String> = []
    var awaitingUpgrade: Set<String> = []
    var stalled: Set<String> = []

    /// Buổi server từ chối (lô lỗi chặn các lô sau của cùng buổi).
    var refused: Set<String> { failed.subtracting(stalled).union(awaitingUpgrade) }
    /// Buổi còn gửi được.
    var waiting: Set<String> { pending.subtracting(refused) }
}

extension OutboxSessions {
    init(_ mine: [OutboxBatch]) {
        let (failed, awaitingUpgrade) = classifyFailed(mine)
        let refused = Set(mine.filter { $0.state == .failed && !isResendable($0.errorCode) }.map(\.sessionId))
        self.init(
            pending: Set(mine.map(\.sessionId)), failed: failed, awaitingUpgrade: awaitingUpgrade, stalled: failed.subtracting(refused)
        )
    }
}

/// Buổi có lô lỗi (đã lọc theo chủ): `awaitingUpgrade` = mọi lô lỗi của buổi đều `READONLY_PLAN_LIMIT`, `failed` = còn lại.
func classifyFailed(_ batches: [OutboxBatch]) -> (failed: Set<String>, awaitingUpgrade: Set<String>) {
    let failed = batches.filter { $0.state == .failed }
    let other = Set(failed.filter { $0.errorCode != readOnlyPlanLimit }.map(\.sessionId))
    return (other, Set(failed.map(\.sessionId)).subtracting(other))
}
