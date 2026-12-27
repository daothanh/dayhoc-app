import Foundation

enum SyncEvent: Equatable, Sendable {
    /// Lô đã gửi xong (applied/duplicate/stale): T03 tải lại. `rejected` = số học sinh server không ghi được (từng phần tử).
    case synced(sessionId: String, rejected: Int = 0)
    /// Lô bị xóa vì lỗi không còn ý nghĩa (buổi đã hủy, quá hạn sửa, không thấy buổi); `code` theo `error_codes.json`.
    case dropped(sessionId: String, code: String)
}

enum FlushResult: Equatable, Sendable {
    /// Không còn lô chờ gửi (lô lỗi vĩnh viễn không tính).
    case done
    /// Còn lô chưa gửi được (mất mạng, 5xx, lỗi bất ngờ): hẹn thử lại.
    case retry
}

/// Kết quả của một lô trong lần flush, để T04 biết lô vừa lưu đi tới đâu.
enum BatchOutcome: Equatable, Sendable {
    case synced(SyncResultDTO, followUp: AttendanceFollowUp? = nil)
    /// Còn trong outbox: `network` = mất mạng/hết giờ; ngược lại là lỗi server (5xx…).
    case kept(network: Bool)
    /// Server từ chối vĩnh viễn, lô giữ lại với trạng thái `failed`.
    case failed(String)
    /// Lô bị xóa (buổi đã hủy, quá hạn sửa, không thấy buổi); `result` có khi server trả 200 kèm phần tử `rejected`.
    case deleted(String, result: SyncResultDTO? = nil)
}

struct FlushReport: Equatable, Sendable {
    let result: FlushResult
    /// Theo `Idempotency-Key`.
    let outcomes: [String: BatchOutcome]

    init(result: FlushResult, outcomes: [String: BatchOutcome] = [:]) {
        self.result = result
        self.outcomes = outcomes
    }
}

enum EngineError: Error, Equatable {
    /// Chủ hiện tại không phải chủ của lô (chưa gắn, hết phiên, đã đăng xuất): không ghi, không gửi.
    case ownerMismatch
}

/// Kết quả "Hoàn tác" (A08).
enum CancelResult: Equatable, Sendable {
    /// Lô chưa từng gửi đã được bỏ khỏi outbox.
    case cancelled(OutboxBatch)
    /// Lô đã (có thể) tới server, đã lỗi hoặc không còn trong outbox: không hoàn tác.
    case alreadySent
    /// Chưa có chủ hoặc lô của chủ khác: không đụng.
    case ownerMismatch
}

/// Gửi outbox theo thứ tự tạo, dùng đúng `Idempotency-Key` và body đã lưu nên gửi trùng không tạo bản ghi trùng
/// (US-3.5 AC2). Một lần flush chạy tại một thời điểm; lần gọi đến lúc đang bận xếp hàng chờ rồi chạy lại (đọc lại
/// outbox), nên lô vừa vào outbox không bao giờ bị bỏ sót. Lô lỗi chặn các lô sau của cùng buổi, không chặn buổi khác.
/// Chỉ gửi lô của chủ hiện tại.
actor AttendanceSyncEngine {
    private let api: any AttendanceService
    private let outbox: any OutboxStore
    private let roster: any RosterCache
    private let owner: @Sendable () -> OutboxOwner?
    private let now: @Sendable () -> Date
    private let newId: @Sendable () -> String
    /// Lưu việc cần báo sau khi buổi đã ghi, trả bản đã gộp với việc chưa đọc của cùng buổi; `key` = khóa lô, mỗi khóa chỉ cộng một lần;
    /// `nil` = không còn gì phải báo.
    private let record: @Sendable (OutboxOwner, _ key: String, AttendanceFollowUp, _ queuedKeys: Set<String>) async throws -> AttendanceFollowUp?
    private let hub = Broadcaster<SyncEvent>()
    private var busy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    /// Khóa lô đã đưa cho `api.sync` mà có thể đã tới server (hết giờ, lỗi server, 200 rồi lỗi CSDL…): không cho
    /// "Hoàn tác". Chỉ trong bộ nhớ: tiến trình chết thì toast 5 giây cũng mất.
    private var attempted: Set<String> = []

    /// Lô chưa từng được gửi (hay chỉ lỗi không kết nối được): T03 mới hiện "Hoàn tác".
    func neverAttempted(_ idempotencyKey: String) -> Bool { !attempted.contains(idempotencyKey) }

    init(
        api: any AttendanceService, outbox: any OutboxStore, roster: any RosterCache,
        now: @escaping @Sendable () -> Date = { .now },
        newId: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() },
        record: @escaping @Sendable (OutboxOwner, _ key: String, AttendanceFollowUp, _ queuedKeys: Set<String>) async throws -> AttendanceFollowUp? = { _, _, item, _ in item },
        owner: @escaping @Sendable () -> OutboxOwner?
    ) {
        self.api = api
        self.outbox = outbox
        self.roster = roster
        self.now = now
        self.newId = newId
        self.record = record
        self.owner = owner
    }

    /// Mỗi lần gọi một luồng riêng, đăng ký ngay; nhiều nơi nghe cùng lúc được và luồng không chết khi một nơi dừng.
    nonisolated func events() -> AsyncStream<SyncEvent> { hub.stream() }

    private func acquire() async {
        if !busy { busy = true; return }
        await withCheckedContinuation { waiters.append($0) }
    }

    private func release() {
        if waiters.isEmpty { busy = false } else { waiters.removeFirst().resume() }
    }

    /// `own`: khóa lô mà T04 vừa lưu và đang chờ kết quả; thông báo "bỏ lô" của lô đó do T04 tự hiện.
    /// Tác vụ bị hủy thì ném `CancellationError` (lô vẫn pending trong outbox) để người gọi không báo "đã lưu".
    func flush(own: String? = nil) async throws -> FlushReport {
        await acquire()
        defer { release() }
        return try await flushLocked(own)
    }

    /// Gửi mọi lô của `userId` ở mọi tenant, kể cả khi đang ở vai trò không gắn chủ (trước khi xóa tài khoản).
    /// Người dùng chủ động bấm nên lô hết lượt thử cũng gửi lại, đúng khóa và nội dung cũ.
    /// `currentUser` = người đang đăng nhập: đổi người giữa chừng thì dừng, token không còn là của `userId`.
    /// Trả các buổi có lô bị bỏ (buổi đã hủy, quá hạn sửa, không thấy buổi).
    func flushAllOf(userId: String, currentUser: @Sendable () -> String?) async throws -> Set<String> {
        await acquire()
        defer { release() }
        let batches = try await outbox.all()
        let sessions = Dictionary(batches.map { ($0.idempotencyKey, $0.sessionId) }) { a, _ in a }
        if currentUser() == userId {
            for var b in batches where b.owner.userId == userId && b.state == .failed && isResendable(b.errorCode) {
                (b.state, b.errorCode, b.attempts) = (.pending, nil, 0)
                try await outbox.enqueue(b)
            }
        }
        let report = try await flushLocked(nil, stillValid: { currentUser() == userId }) { $0.userId == userId }
        return Set(report.outcomes.compactMap { key, outcome in
            if case .deleted = outcome { sessions[key] } else { nil }
        })
    }

    /// Ghi outbox rồi gửi trong cùng một lần giữ khóa: không lần flush nào (hay đăng xuất) chen vào giữa.
    func enqueueAndFlush(_ batch: OutboxBatch) async throws -> FlushReport {
        await acquire()
        defer { release() }
        guard owner() == batch.owner else { throw EngineError.ownerMismatch }
        try await outbox.enqueue(batch)
        return try await flushLocked(batch.idempotencyKey)
    }

    /// Chỉ ghi outbox (ngoại tuyến), vẫn trong khóa của engine.
    func enqueue(_ batch: OutboxBatch) async throws {
        await acquire()
        defer { release() }
        guard owner() == batch.owner else { throw EngineError.ownerMismatch }
        try await outbox.enqueue(batch)
    }

    /// Xóa các lô trong khóa của engine; lỗi thì ném ra (không nuốt).
    func remove(keys: [String]) async throws {
        await acquire()
        defer { release() }
        for key in keys { try await outbox.remove(key) }
    }

    /// "Hoàn tác" (A08): bỏ lô `idempotencyKey` chỉ khi còn chờ, của chủ hiện tại và chưa từng gửi. Lô đang gửi thì chờ
    /// lần flush đó xong rồi mới xét, nên lô đã (có thể) lên server không bao giờ bị bỏ.
    func cancelPending(idempotencyKey: String) async throws -> CancelResult {
        await acquire()
        defer { release() }
        guard let me = owner() else { return .ownerMismatch }
        guard let b = try await outbox.all().first(where: { $0.idempotencyKey == idempotencyKey }),
              b.state == .pending, !attempted.contains(idempotencyKey)
        else { return .alreadySent }
        guard b.owner == me else { return .ownerMismatch }
        try await outbox.remove(b.idempotencyKey)
        return .cancelled(b)
    }

    /// "Gửi lại": lô lỗi của buổi về chờ gửi, trong khóa của engine; trả các lô đang chờ của buổi (T04 theo dõi lô cuối).
    @discardableResult
    func retryFailed(sessionId: String) async throws -> [OutboxBatch] {
        await acquire()
        defer { release() }
        try Task.checkCancellation()
        try await rearmReadOnly { $0.sessionId == sessionId }
        try await outbox.retryFailed(sessionId: sessionId)
        return try await outbox.all().filter { $0.sessionId == sessionId && $0.state == .pending }
    }

    /// Lớp hết chỉ đọc (đã nâng cấp): lô `READONLY_PLAN_LIMIT` của chủ hiện tại về chờ gửi rồi gửi. Không có lô nào thì
    /// không gọi mạng. Lớp vẫn chỉ đọc thì server lại từ chối và lô lại `failed` (không lặp: chỉ chạy khi được gọi).
    func resumeReadOnly() async throws -> FlushReport {
        await acquire()
        defer { release() }
        let sessions = try await rearmReadOnly { _ in true }
        if sessions.isEmpty { return FlushReport(result: .done) }
        for s in sessions { try await outbox.retryFailed(sessionId: s) }
        return try await flushLocked(nil)
    }

    /// Server lưu phản hồi 200 theo `Idempotency-Key` và phát lại y nguyên, nên lô bị từ chối `READONLY_PLAN_LIMIT` gửi
    /// lại cùng khóa vẫn bị từ chối: thay bằng lô cùng nội dung, khóa mới và `deviceTime` lúc gửi lại (giữ
    /// `clientMutationId`, `clientUpdatedAt`: phần server đã nhận ra `duplicate`, LWW theo giờ sửa gốc). Ghi lô mới trước
    /// rồi mới xóa lô cũ: dừng giữa chừng thì gửi trùng (ra `duplicate`), không mất. Trả các buổi đã đổi.
    private func rearmReadOnly(_ match: (OutboxBatch) -> Bool) async throws -> Set<String> {
        guard let me = owner() else { return [] }
        let hit = try await outbox.all().filter {
            $0.owner == me && $0.state == .failed && $0.errorCode == readOnlyPlanLimit && match($0)
        }
        for b in hit {
            var fresh = OutboxBatch(
                idempotencyKey: newId(), sessionId: b.sessionId, owner: b.owner, deviceId: b.deviceId,
                deviceTime: formatIso(now(), .autoupdatingCurrent), mutations: b.mutations,
                markSessionTaught: b.markSessionTaught, createdAt: b.createdAt, context: b.context
            )
            fresh.state = .pending
            try await outbox.enqueue(fresh)
            try await outbox.remove(b.idempotencyKey)
        }
        return Set(hit.map(\.sessionId))
    }

    /// Chạy `body` khi không có flush nào đang chạy và chặn flush mới trong lúc đó (đăng xuất xóa CSDL).
    func exclusive<T: Sendable>(_ body: @Sendable () async throws -> T) async rethrows -> T {
        await acquire()
        defer { release() }
        return try await body()
    }

    private func flushLocked(_ own: String?) async throws -> FlushReport {
        // Chưa có chủ (chưa gắn, hết phiên, đã đăng xuất): không đụng CSDL, không gửi gì.
        guard let me = owner() else { return FlushReport(result: .done) }
        return try await flushLocked(own, stillValid: { owner() == me }) { $0 == me }
    }

    private func flushLocked(_ own: String?, stillValid: () -> Bool, mine: (OutboxOwner) -> Bool) async throws -> FlushReport {
        var outcomes: [String: BatchOutcome] = [:]
        var retry = false
        do {
            try Task.checkCancellation()
            let batches = try await outbox.all().filter { mine($0.owner) }
            var blocked = Set(batches.filter { $0.state == .failed }.map(\.sessionId))
            for b in batches where b.state == .pending && !blocked.contains(b.sessionId) {
                let key = b.idempotencyKey
                // Trước mỗi lần gửi: chủ không đổi và lô còn trong outbox (T04 có thể đã bỏ nó).
                if !stillValid() { return FlushReport(result: .done, outcomes: outcomes) }
                let queued = try await outbox.all()
                if !queued.contains(where: { $0.idempotencyKey == key }) { continue }
                if !stillValid() { return FlushReport(result: .done, outcomes: outcomes) }
                try Task.checkCancellation()

                let result: SyncResultDTO
                attempted.insert(key)
                do {
                    result = try await api.sync(key: key, body: b.request)
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    let apiError = error as? APIError ?? APIError(kind: .invalidResponse)
                    // Chỉ lỗi chắc chắn chưa rời máy mới cho "Hoàn tác" lại; đứt giữa chừng, hết giờ… vẫn coi như đã gửi.
                    if apiError.neverLeftDevice { attempted.remove(key) }
                    switch decideOnError(apiError, attempts: b.attempts) {
                    case .drop(let code):
                        do { try await terminal(b, code, nil, own, &outcomes, &blocked) } catch { return failed(error, outcomes) }
                    case .keep(let countAttempt):
                        if countAttempt { try await outbox.addAttempt(key) }
                        retry = true
                        outcomes[key] = .kept(network: !countAttempt)
                        // Mất mạng/401/429: mọi lô sau cũng sẽ lỗi, dừng và hẹn lại; lỗi server thì chỉ chặn buổi này.
                        if !countAttempt { return FlushReport(result: .retry, outcomes: outcomes) }
                        blocked.insert(b.sessionId)
                    }
                    continue
                }

                // Sau 200: lỗi DB không tính lần thử và giữ lô pending; gửi lại cùng khóa server trả `duplicate`.
                do {
                    switch verdictOf(result.results) {
                    case .done:
                        let saved = await roster.snapshot(sessionId: b.sessionId, owner: b.owner)
                        let followUp = (saved?.sessionDate ?? b.context?.sessionDate).flatMap { day in
                            followUpOf(sessionDate: day, result) { id in
                                saved?.items.first { $0.studentId == id }?.fullName ?? b.context?.names[id]
                            }
                        }
                        // Ghi việc cần báo trước khi xóa lô: dừng giữa chừng thì gửi lại, khóa đã cộng không cộng nữa.
                        let shown = if let followUp {
                            try await record(b.owner, key, followUp, Set(queued.filter { $0.owner == b.owner }.map(\.idempotencyKey)))
                        } else { AttendanceFollowUp?.none }
                        try await releaseRoster(b, saved, result)
                        try await outbox.remove(key)
                        outcomes[key] = .synced(result, followUp: shown)
                        // Lô của chính T04 thì T04 tự báo; thẻ ở Hôm nay nêu tên thì không báo thêm "n học sinh không ghi được".
                        let named = key == own || followUp?.notSaved.isEmpty == false
                        hub.send(.synced(sessionId: b.sessionId, rejected: named ? 0 : rejectedStudentIds(result.results).count))
                    case .rejected(let code):
                        try await terminal(b, code, result, own, &outcomes, &blocked)
                    }
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    retry = true
                    blocked.insert(b.sessionId)
                    outcomes[key] = nil
                }
            }
            return FlushReport(result: retry ? .retry : .done, outcomes: outcomes)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // Đọc/ghi outbox lỗi bất ngờ: không làm sập tiến trình, hẹn thử lại.
            return failed(error, outcomes)
        }
    }

    private func failed(_ error: any Error, _ outcomes: [String: BatchOutcome]) -> FlushReport {
        FlushReport(result: .retry, outcomes: outcomes)
    }

    /// Buổi còn lô khác thì giữ bản chụp (lô sau cần tên em, ngày buổi) và ghi vào đó phần lô `b` đã lên server.
    private func releaseRoster(_ b: OutboxBatch, _ saved: SessionAttendanceDTO?, _ result: SyncResultDTO?) async throws {
        guard try await outbox.all().contains(where: { $0.sessionId == b.sessionId && $0.idempotencyKey != b.idempotencyKey }) else {
            return await roster.remove(sessionId: b.sessionId)
        }
        guard let saved, let result else { return }
        let byId = Dictionary(result.results.map { ($0.clientMutationId, $0) }) { a, _ in a }
        var marks: [String: CurrentDTO] = [:]
        for m in b.mutations {
            switch byId[m.clientMutationId]?.result {
            case "applied", "duplicate": marks[m.studentId] = CurrentDTO(status: m.status, note: m.note)
            case "stale": marks[m.studentId] = byId[m.clientMutationId]?.current
            default: break
            }
        }
        await roster.put(saved.withMarks(marks), owner: b.owner)
    }

    private func terminal(
        _ b: OutboxBatch, _ code: String, _ result: SyncResultDTO?, _ own: String?,
        _ outcomes: inout [String: BatchOutcome], _ blocked: inout Set<String>
    ) async throws {
        if isDeletableError(code) {
            try await releaseRoster(b, await roster.snapshot(sessionId: b.sessionId, owner: b.owner), result)
            try await outbox.remove(b.idempotencyKey)
            outcomes[b.idempotencyKey] = .deleted(code, result: result)
            if b.idempotencyKey != own { hub.send(.dropped(sessionId: b.sessionId, code: code)) }
        } else {
            try await outbox.markFailed(b.idempotencyKey, code: code)
            outcomes[b.idempotencyKey] = .failed(code)
            blocked.insert(b.sessionId)
        }
    }
}
