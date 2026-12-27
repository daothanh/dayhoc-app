import Foundation
import Observation

/// Thông báo hiện ở T03 (toast) sau khi T04 đóng, hoặc ngay trên T04 khi ở lại.
enum AttendanceNotice: Equatable, Sendable {
    /// `followUp`: học phí của một em đã nghỉ sẽ tự điều chỉnh ở kỳ sau.
    case saved(parentsToNotify: Int, followUp: AttendanceFollowUp? = nil)
    /// Lô mới nằm trong outbox. `undoKey`: khóa lô khi lô chưa từng gửi, toast có "Hoàn tác" (A08); `nil` = lô có thể
    /// đã tới server, không hoàn tác.
    case savedLocal(sessionId: String, undoKey: String?)
    /// Một số học sinh vừa được sửa trên thiết bị khác; T04 ở lại với bản của server.
    case stale
}

/// `planLimit`: lớp chỉ đọc vì vượt gói (`canEdit = false` khi còn hạn sửa, hoặc lô bị từ chối `READONLY_PLAN_LIMIT`).
enum ReadOnly: Equatable, Sendable { case expired, cancelled, planLimit, notYet }

/// Mã lỗi do chính T04 đặt (không phải mã của server).
enum AttendanceLocalError {
    /// Chưa xác định được tài khoản đang dùng: không lưu.
    static let ownerMissing = "OWNER_MISSING"
    /// Không xóa được lô đã lưu trên máy khi bỏ thay đổi.
    static let discardFailed = "DISCARD_FAILED"
    /// "Nâng cấp": màn gói chưa có, báo "đang hoàn thiện".
    static let comingSoon = "COMING_SOON"
    /// "Hoàn tác" khi lô đã (có thể) tới server.
    static let undoSent = "UNDO_SENT"
}

/// Lỗi lưu: `code` có thì hiện thông báo riêng; `retry` = có nút "Thử lại" (lô giữ nguyên khóa).
struct SaveError: Equatable, Sendable {
    let code: String?
    let retry: Bool
}

/// [T04] Điểm danh. Một đường gửi duy nhất: lập lô, ghi outbox trước, rồi nhờ SyncEngine gửi và chờ kết quả của buổi
/// này. Lô giữ nguyên `Idempotency-Key` và body khi thử lại; đổi trạng thái thì lô mới.
/// Cùng ca kiểm thử với `AttendanceViewModelTest` bên Android (đã sửa theo thiết kế outbox mới).
@Observable @MainActor
final class AttendanceModel {
    private(set) var loading = true
    private(set) var loadFailed = false
    private(set) var className: String?
    private(set) var startsAt: Date?
    private(set) var rows: [AttRow] = []
    var expandedId: String?
    /// Buổi đã điểm danh (hoặc đã có lô chờ): chỉ gửi học sinh đổi, nút "Lưu thay đổi".
    private(set) var editMode = false
    private(set) var readOnly: ReadOnly?
    private(set) var lastEditedAt: Date?
    private(set) var lastEditedBy: String?
    private(set) var saving = false
    private(set) var offline = false
    var confirmDiscard = false
    private(set) var error: SaveError?
    /// Mã lỗi của lô đã bị server từ chối vĩnh viễn (đang nằm trong outbox với trạng thái `failed`).
    private(set) var failedCode: String?
    /// Đã lưu, nhưng có em không ghi được hoặc lệch học phí: hộp phải đọc trước khi rời màn.
    private(set) var followUp: AttendanceFollowUp?
    /// T04 xong việc: màn đóng lại về T03.
    private(set) var done = false

    var counts: Counts { countsOf(rows) }
    var dirty: Bool { rows.contains(where: \.changed) }
    var label: SaveLabel { saveLabel(rows, editMode: editMode, offline: offline) }
    /// Lần đầu luôn lưu được (kể cả đủ mặt); chế độ sửa cần có thay đổi; lớp không có học sinh thì không lưu.
    var canSave: Bool { readOnly == nil && !saving && followUp == nil && !rows.isEmpty && (!editMode || dirty || failedCode != nil) }
    /// Back / vuốt back: không đi khi đang lưu; có thay đổi chưa lưu thì phải hỏi trước.
    var canLeaveFreely: Bool { (!dirty || readOnly != nil) && !saving && followUp == nil }

    private let sessionId: String
    private let service: any AttendanceService
    private let outbox: any OutboxStore
    private let roster: any RosterCache
    /// Đã có bản chụp thì chỉ chờ server chừng này.
    private let cacheWait: Duration
    private let device: any DeviceIdProvider
    private let engine: AttendanceSyncEngine
    private let connectivity: any ConnectivityMonitor
    /// Chủ dữ liệu; `nil` = chưa xác định: không cho lưu (đóng kín).
    private let ownerProvider: @Sendable () async -> OutboxOwner?
    private let notify: (AttendanceNotice) -> Void
    private let onEnqueued: () -> Void
    /// Bỏ thẻ ở Hôm nay của việc vừa đọc ở hộp.
    private let onFollowUpRead: (AttendanceFollowUp) async -> Void
    private let now: () -> Date
    private let tz: TimeZone
    private let newId: () -> String
    private let collapseDelay: Duration
    private let sleeper: @Sendable (Duration) async throws -> Void

    /// Lô vừa lưu vào outbox của lần bấm Lưu hiện tại (giữ khóa khi thử lại).
    private var enqueued: OutboxBatch?
    /// Lô đã lập nhưng giáo viên đổi trạng thái sau đó: xóa khi lưu lại.
    private var superseded: [String] = []
    /// Buổi vừa tải kèm phần còn chờ gửi: lưu lại khi lần gửi nền đã bỏ bản chụp trong lúc màn này mở.
    private var loaded: SessionAttendanceDTO?
    /// Đóng màn sau khi đọc hộp `followUp`; `nil` = ở lại xem bản mới hơn của server.
    private var savedNotice: AttendanceNotice?
    private var collapseTask: Task<Void, Never>?
    /// "Hoàn tác" (A08): khóa lô cần bỏ khi tải xong lần đầu; bỏ được thì giá trị của lô thành thay đổi chưa lưu.
    private var undoKey: String?
    /// Mutation của lô vừa "Hoàn tác", giữ tới khi áp được (tải lại sau lỗi vẫn còn).
    private var restore: [OutboxMutation] = []

    init(
        sessionId: String,
        service: any AttendanceService,
        outbox: any OutboxStore,
        roster: any RosterCache,
        device: any DeviceIdProvider,
        engine: AttendanceSyncEngine,
        connectivity: any ConnectivityMonitor,
        ownerProvider: @escaping @Sendable () async -> OutboxOwner?,
        notify: @escaping (AttendanceNotice) -> Void,
        onEnqueued: @escaping () -> Void,
        now: @escaping () -> Date = { .now },
        timeZone: TimeZone = .autoupdatingCurrent,
        newId: @escaping () -> String = { UUID().uuidString.lowercased() },
        collapseDelay: Duration = .milliseconds(300),
        sleeper: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
        undoKey: String? = nil,
        onFollowUpRead: @escaping (AttendanceFollowUp) async -> Void = { _ in },
        cacheWait: Duration = APIError.cacheWait
    ) {
        self.cacheWait = cacheWait
        self.onFollowUpRead = onFollowUpRead
        self.undoKey = undoKey
        self.sessionId = sessionId
        self.service = service
        self.outbox = outbox
        self.roster = roster
        self.device = device
        self.engine = engine
        self.connectivity = connectivity
        self.ownerProvider = ownerProvider
        self.notify = notify
        self.onEnqueued = onEnqueued
        self.now = now
        tz = timeZone
        self.newId = newId
        self.collapseDelay = collapseDelay
        self.sleeper = sleeper
        offline = !connectivity.isOnline
    }

    /// Theo dõi mạng cho tới khi màn đóng (gắn vào `.task` của view).
    func observeConnectivity() async {
        for await online in connectivity.updates() { offline = !online }
    }

    func load() async {
        loading = true
        loadFailed = false
        let owner = await ownerProvider()
        var cached: SessionAttendanceDTO?
        if let owner { cached = await roster.snapshot(sessionId: sessionId, owner: owner) }
        let dto: SessionAttendanceDTO
        var fromCache = false
        do {
            // Đã có bản chụp thì không chờ server im lặng quá lâu.
            if cached == nil {
                dto = try await service.get(sessionId: sessionId)
            } else {
                let request = Task { [service, sessionId] in try await service.get(sessionId: sessionId) }
                defer { request.cancel() }
                dto = try await value(of: request, within: cacheWait)
            }
            if let owner { await roster.put(dto, owner: owner) }
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            // Mất mạng, server lỗi: mở bằng bản chụp đã tải trước hoặc của lần mở trước (nếu có) để vẫn điểm danh được.
            guard let cached, (error as? APIError)?.allowsCache == true else {
                loading = false
                loadFailed = true
                return
            }
            dto = cached
            fromCache = true
        }
        // "Hoàn tác": chỉ bỏ lô khi đã có danh sách để hiện lại; tải lỗi thì lô vẫn nằm trong outbox, chờ gửi.
        var undoError: SaveError?
        if let key = undoKey {
            undoKey = nil
            do {
                switch try await engine.cancelPending(idempotencyKey: key) {
                case .cancelled(let b): restore = b.mutations
                case .alreadySent: undoError = SaveError(code: AttendanceLocalError.undoSent, retry: false)
                case .ownerMismatch: undoError = SaveError(code: AttendanceLocalError.ownerMissing, retry: false)
                }
            } catch {
                undoError = SaveError(code: AttendanceLocalError.discardFailed, retry: false)
            }
        }
        // Đọc outbox lỗi: không biết còn lô nào của buổi này, nên không cho điểm danh (tránh ghi đè mù).
        let batches: [OutboxBatch]
        do {
            batches = try await outbox.all().filter { $0.owner == owner && $0.sessionId == sessionId }
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            loading = false
            loadFailed = true
            return
        }
        let marks = batches.filter { $0.state == .pending }.flatMap(\.mutations).map { ($0.studentId, CurrentDTO(status: $0.status, note: $0.note)) }
        loaded = dto.withMarks(Dictionary(marks) { _, last in last })
        className = dto.className
        startsAt = parseInstant(dto.startsAt)
        rows = restoreEdits(overlayPending(rowsOf(dto.items), batches: batches), mutations: restore)
        restore = []
        editMode = dto.sessionStatus == "taught" || batches.contains { $0.state == .pending }
            || (fromCache && dto.items.contains { $0.status != nil })
        // Bản lưu có thể cũ hơn lần server từ chối vì vượt gói: lô còn chờ nâng cấp thì vẫn chỉ xem.
        let planLimited = batches.contains { $0.errorCode == readOnlyPlanLimit }
        readOnly = readOnlyOf(dto, now: now(), fromCache: fromCache)
            ?? (fromCache && (planLimited || readOnly == .planLimit) ? .planLimit : nil)
        lastEditedAt = lastEdit(dto.items)?.at
        lastEditedBy = lastEdit(dto.items)?.by
        failedCode = planLimited ? readOnlyPlanLimit : batches.first { $0.state == .failed }?.errorCode
        if let undoError { error = undoError }
        loading = false
        // Server vừa cho sửa lại (đã nâng cấp) mà lô còn chờ vì lớp chỉ đọc: gửi luôn.
        if !fromCache && planLimited && readOnly == nil { await resend() }
    }

    func toggle(_ studentId: String) {
        collapseTask?.cancel()
        guard readOnly == nil else { return }
        expandedId = expandedId == studentId ? nil : studentId
    }

    func select(_ studentId: String, _ status: AttStatus) {
        edit(studentId) { $0.status = status }
        collapseTask?.cancel()
        collapseTask = Task { [collapseDelay, sleeper] in
            try? await sleeper(collapseDelay)
            guard !Task.isCancelled, self.expandedId == studentId else { return }
            self.expandedId = nil
        }
    }

    /// Ghi chú của hàng đang mở (tối đa `noteMax` ký tự). Đang gõ thì không tự thu hàng.
    func editNote(_ studentId: String, _ text: String) {
        guard readOnly == nil else { return }
        collapseTask?.cancel()
        edit(studentId) { $0.note = String(text.prefix(noteMax)) }
    }

    private func edit(_ studentId: String, _ change: (inout AttRow) -> Void) {
        // Nội dung đổi: lô đã lập (đang chờ hoặc lỗi) không còn đúng, lần lưu sau lập lô mới.
        if let b = enqueued { superseded.append(b.idempotencyKey) }
        enqueued = nil
        failedCode = nil
        error = nil
        if let i = rows.firstIndex(where: { $0.studentId == studentId }) { change(&rows[i]) }
    }

    func save() async {
        guard canSave else { return }
        saving = true
        error = nil
        do {
            guard let owner = await ownerProvider() else { return fail(SaveError(code: AttendanceLocalError.ownerMissing, retry: true)) }
            if failedCode != nil, let existing = enqueued {
                // Lô chỉ đọc được đổi khóa khi gửi lại: theo dõi lô mới.
                let batch = try await engine.retryFailed(sessionId: sessionId).last { $0.owner == owner } ?? existing
                failedCode = nil
                return await submit(batch, fresh: false)
            }
            let existing = enqueued
            let batch: OutboxBatch
            if let existing {
                batch = existing
            } else {
                try await discardSuperseded(owner)
                batch = await buildBatch(owner)
            }
            if offline {
                do {
                    try await engine.enqueue(batch)
                } catch EngineError.ownerMismatch {
                    return fail(SaveError(code: AttendanceLocalError.ownerMissing, retry: true))
                }
                enqueued = batch
                await finishLocal(batch)
            } else {
                await submit(batch, fresh: existing == nil)
            }
        } catch {
            if Task.isCancelled || error is CancellationError { saving = false; return }
            fail(SaveError(code: nil, retry: true))
        }
    }

    /// "Gửi lại" lô lỗi đang có trong outbox khi mở T04.
    func resend() async {
        guard failedCode != nil, !saving else { return }
        saving = true
        error = nil
        do {
            guard let owner = await ownerProvider() else { return fail(SaveError(code: AttendanceLocalError.ownerMissing, retry: true)) }
            let batch = try await engine.retryFailed(sessionId: sessionId).last { $0.owner == owner }
            failedCode = nil
            guard let batch else { saving = false; return }
            enqueued = batch
            await submit(batch, fresh: false)
        } catch {
            if Task.isCancelled || error is CancellationError { saving = false; return }
            fail(SaveError(code: nil, retry: true))
        }
    }

    private func fail(_ e: SaveError) {
        saving = false
        error = e
    }

    /// `fresh`: lô chưa có trong outbox, ghi và gửi trong cùng một lần giữ khóa của engine.
    private func submit(_ batch: OutboxBatch, fresh: Bool) async {
        let key = batch.idempotencyKey
        let report: FlushReport
        do {
            report = fresh ? try await engine.enqueueAndFlush(batch) : try await engine.flush(own: key)
        } catch {
            if Task.isCancelled || error is CancellationError { saving = false; return }
            return fail(SaveError(code: error as? EngineError == .ownerMismatch ? AttendanceLocalError.ownerMissing : nil, retry: true))
        }
        enqueued = batch
        switch report.outcomes[key] {
        case .synced(let result, let followUp):
            let applied = applyResults(rows, mutations: batch.mutations, results: result.results)
            enqueued = nil
            if applied.staleCount == 0 {
                if let followUp, !followUp.brief {
                    savedNotice = .saved(parentsToNotify: result.parentsToNotify)
                    self.followUp = followUp
                    saving = false
                } else {
                    if let followUp { await onFollowUpRead(followUp) }
                    notify(.saved(parentsToNotify: result.parentsToNotify, followUp: followUp))
                    saving = false
                    done = true
                }
            } else {
                // Server có bản mới hơn cho một số học sinh: hiện bản của server, ở lại để giáo viên xem.
                rows = applied.rows
                editMode = true
                saving = false
                self.followUp = followUp
                notify(.stale)
            }
        case .kept(network: true): await finishLocal(batch)
        case .kept(network: false): fail(SaveError(code: nil, retry: true))
        case .failed(let code):
            failed(code)
        case .deleted(let code, let result):
            enqueued = nil
            // Chỉ xem: buổi đã hủy hoặc quá hạn sửa; các mục server đã nhận trước khi từ chối vẫn được áp.
            if let result { rows = applyResults(rows, mutations: batch.mutations, results: result.results).rows }
            saving = false
            expandedId = nil
            if code == editWindowClosed { readOnly = .expired } else if code == "SESSION_CANCELLED" { readOnly = .cancelled }
            error = SaveError(code: code, retry: false)
        case nil:
            // Engine không báo gì cho lô này (chủ đổi, lô bị bỏ…): đọc lại outbox để biết lô đang ở đâu.
            let now: OutboxBatch?
            do {
                now = try await outbox.all().first { $0.idempotencyKey == key }
            } catch {
                return fail(SaveError(code: nil, retry: true))
            }
            if let now {
                if now.state == .failed {
                    failed(now.errorCode)
                } else {
                    await finishLocal(batch)
                }
            } else {
                enqueued = nil
                notify(.saved(parentsToNotify: 0))
                saving = false
                done = true
            }
        }
    }

    /// Lô bị từ chối, nằm lại outbox `failed`. Lớp chỉ đọc: khóa sửa (lô vẫn giữ, rời màn không hỏi bỏ).
    private func failed(_ code: String?) {
        saving = false
        failedCode = code
        error = SaveError(code: code, retry: false)
        if code == readOnlyPlanLimit {
            readOnly = .planLimit
            expandedId = nil
        }
    }

    /// "Nâng cấp" (lớp chỉ đọc): màn gói chưa có, báo "đang hoàn thiện" như banner của chi tiết lớp.
    func upgrade() { error = SaveError(code: AttendanceLocalError.comingSoon, retry: false) }

    private func finishLocal(_ batch: OutboxBatch) async {
        // Hỏi trước khi hẹn gửi: lần gửi vừa hẹn có thể đang chờ mạng khi toast hiện.
        let key = batch.idempotencyKey
        let undoable = await engine.neverAttempted(key)
        onEnqueued()
        notify(.savedLocal(sessionId: sessionId, undoKey: undoable ? key : nil))
        saving = false
        done = true
    }

    /// Đã đọc hộp: lưu xong hẳn thì đóng màn. Bỏ thẻ trước khi về Hôm nay.
    func followUpRead() async {
        guard let read = followUp else { return }
        let notice = savedNotice
        savedNotice = nil
        followUp = nil
        saving = notice != nil
        await onFollowUpRead(read)
        guard let notice else { return }
        notify(notice)
        saving = false
        done = true
    }

    private func buildBatch(_ owner: OutboxOwner) async -> OutboxBatch {
        if let loaded, await roster.snapshot(sessionId: sessionId, owner: owner) == nil { await roster.put(loaded, owner: owner) }
        let stamp = formatIso(now(), tz)
        let key = newId()
        let deviceId = device.deviceId()
        let mutations = buildMutations(rows, editMode: editMode, newId: newId, now: stamp)
        return OutboxBatch(
            idempotencyKey: key, sessionId: sessionId, owner: owner,
            deviceId: deviceId, deviceTime: stamp,
            mutations: mutations, markSessionTaught: true, createdAt: Int64(now().timeIntervalSince1970 * 1000),
            context: loaded.map { AttendanceBatchContext($0, mutations: mutations) }
        )
    }

    /// Lô cũ bị thay (đổi trạng thái sau lỗi) và lô lỗi của buổi này: bỏ để không gửi lại nội dung cũ.
    private func discardSuperseded(_ owner: OutboxOwner) async throws {
        let failed = try await outbox.all().filter { $0.owner == owner && $0.sessionId == sessionId && $0.state == .failed }
        try await engine.remove(keys: superseded + failed.map(\.idempotencyKey))
        superseded = []
    }

    /// "Bỏ điểm danh này" (đã xác nhận): xóa lô lỗi của buổi (chủ hiện tại) khỏi outbox rồi tải lại bản của server.
    /// Xóa lỗi thì giữ lô và báo, không nuốt.
    func discardFailed() async {
        guard failedCode != nil, !saving else { return }
        saving = true
        error = nil
        guard let owner = await ownerProvider() else { return fail(SaveError(code: AttendanceLocalError.ownerMissing, retry: false)) }
        do {
            try await engine.exclusive { [outbox, sessionId] in
                for batch in try await outbox.all() where batch.owner == owner && batch.sessionId == sessionId && batch.state == .failed {
                    try await outbox.remove(batch.idempotencyKey)
                }
            }
        } catch {
            if Task.isCancelled || error is CancellationError { saving = false; return }
            return fail(SaveError(code: AttendanceLocalError.discardFailed, retry: false))
        }
        enqueued = nil
        failedCode = nil
        saving = false
        await load()
    }

    func askDiscard() { if !saving { confirmDiscard = true } }
    func stay() { confirmDiscard = false }

    /// Bỏ mọi lô của màn (lô vừa lưu và lô bị thay khi đổi trạng thái); xóa lỗi thì ở lại và báo, không nuốt.
    func discard() async {
        guard !saving else { return }
        confirmDiscard = false
        saving = true
        do {
            let keys = superseded + [enqueued?.idempotencyKey].compactMap { $0 }
            try await engine.remove(keys: keys)
            superseded = []
            enqueued = nil
            saving = false
            done = true
        } catch {
            if Task.isCancelled || error is CancellationError { saving = false; return }
            fail(SaveError(code: AttendanceLocalError.discardFailed, retry: false))
        }
    }
}
