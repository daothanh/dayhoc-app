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
    let sessions: [TodaySession]
    let next: NextSession?
    let setupSteps: [OnboardingStep]
    /// `nil` khi không lấy được công nợ: ẩn cả section "Cần xử lý".
    let overdue: OverdueDebtDTO?
    var unread: Int
}

/// [T03] Hôm nay của giáo viên. Sessions và classes là bắt buộc; onboarding, receivables, notifications
/// và attendance lỗi thì phần đó ẩn hoặc rơi về chip không số. Chưa có cache bền (NA-07).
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
    /// Vai trò đang mở: chuông đếm tin của đúng vai trò này.
    private let membershipId: String?
    /// Lỗi khi lấy số chưa đọc (`MembershipStore.onRoleError`).
    private let onNotificationsError: (APIError) -> Void
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var outboxTask: Task<Void, Never>?
    @ObservationIgnored private var ownerTask: Task<Void, Never>?

    init(
        source: any TodayDataSource,
        now: @escaping () -> Date = { .now },
        timeZone: TimeZone = .autoupdatingCurrent,
        outbox: AsyncStream<[OutboxBatch]>? = nil,
        owner: AsyncStream<OutboxOwner?>? = nil,
        membershipId: String? = nil,
        onNotificationsError: @escaping (APIError) -> Void = { _ in }
    ) {
        self.source = source
        self.now = now
        tz = timeZone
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
        do {
            let fresh = try await fetch()
            try Task.checkCancellation()
            data = fresh
            offline = false
            loading = false
            refreshing = false
        } catch {
            // Bị hủy (lần tải mới đã thay chỗ): không đụng trạng thái, lần mới tự đặt.
            if Task.isCancelled || error is CancellationError { return }
            loading = false
            refreshing = false
            if first {
                failed = true
            } else if let kind = (error as? APIError)?.kind, kind == .offline || kind == .timeout {
                offline = true
            } else {
                refreshFailures += 1
            }
        }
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
        let list: [TodaySession] = dtos.compactMap { dto in
            guard let start = parseInstant(dto.startsAt), let end = parseInstant(dto.endsAt) else { return nil }
            let cls = byClass[dto.classId]
            let att = attendance[dto.id]
            return TodaySession(
                id: dto.id,
                className: dto.className,
                start: start,
                end: end,
                kind: classify(status: dto.status, start: start, end: end, now: current),
                enrolled: cls?.enrolledCount,
                location: cls?.location.flatMap { $0.isEmpty ? nil : $0 },
                attended: att.map { $0.summary.present + $0.summary.late },
                total: att?.items.count,
                status: dto.status,
                classId: dto.classId,
                readOnly: cls?.readOnly == true,
                isMakeup: dto.isMakeup
            )
        }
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
            unread: unread ?? data?.unread ?? 0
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
