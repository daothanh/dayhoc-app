import BackgroundTasks
import Foundation
import os

private struct Unchecked<T>: @unchecked Sendable { let value: T }

/// Gói ngoại tuyến của điểm danh: CSDL mã hóa, SyncEngine, theo dõi mạng và tác vụ nền (US-3.5).
/// Tạo một lần ở `AppEnvironment`; CSDL chỉ mở khi dùng lần đầu.
final class AttendanceServices: Sendable {
    /// Phải khai trong `BGTaskSchedulerPermittedIdentifiers` của Info.plist.
    static let backgroundTaskId = "vn.dayhoc.app.attendance-sync"
    private static let ownerKey = "attendance.owner"
    private static let userKey = "attendance.userId"
    private static let registered = OSAllocatedUnfairLock(initialState: false)

    let store: LocalStore
    let service: any AttendanceService
    let engine: AttendanceSyncEngine
    /// Việc cần báo sau khi điểm danh của em đã nghỉ lên server.
    let followUps: FollowUpStore
    /// Điểm danh của một em còn trên máy, cho màn nghỉ, học lại, rời lớp.
    let pending: any PendingAttendance
    let connectivity: any ConnectivityMonitor
    private let tokenStore: any TokenStore
    nonisolated(unsafe) private let defaults: UserDefaults // UserDefaults an toàn đa luồng; SDK chưa khai Sendable
    private let ownerChanges = Broadcaster<OutboxOwner?>(replayLast: true, buffer: 1)
    /// Số lần gửi đang chạy hoặc đang chờ: nhiều yêu cầu dồn lại, tối đa một lần chạy và một lần chờ.
    private let syncRequests = OSAllocatedUnfairLock(initialState: 0)

    init(api: APIClient, tokenStore: any TokenStore, store: LocalStore = LocalStore(), defaults: UserDefaults = .standard) {
        self.tokenStore = tokenStore
        self.defaults = defaults
        let service = AttendanceAPI(api: api)
        let box = Unchecked(value: defaults)
        let owner: @Sendable () -> OutboxOwner? = { Self.owner(box.value) }
        let followUps = FollowUpStore(store, owner: owner)
        let engine = AttendanceSyncEngine(api: service, outbox: store, roster: store, record: { o, key, item, queued in
            try await followUps.add(o, key: key, item, queuedKeys: queued)
        }, owner: owner)
        self.followUps = followUps
        pending = OutboxPendingAttendance(outbox: store, roster: store, engine: engine, owner: owner)
        self.store = store
        self.service = service
        self.engine = engine
        connectivity = PathConnectivityMonitor { [tokenStore] in
            Task { await Self.sync(engine, tokenStore) }
        }
        ownerChanges.send(Self.owner(defaults))
    }

    // MARK: Chủ dữ liệu

    /// Người dùng và tenant của phiên hiện tại, lưu bền để tác vụ nền (app chưa mở) biết lô nào được gửi.
    /// `nil` = chưa xác định: T04 không cho lưu và SyncEngine không gửi gì (đóng kín).
    var currentOwner: OutboxOwner? { Self.owner(defaults) }

    /// Phát chủ hiện tại ngay và mỗi khi đổi (T03 lọc lô theo chủ).
    func ownerStream() -> AsyncStream<OutboxOwner?> { ownerChanges.stream() }

    static func userId(_ defaults: UserDefaults) -> String? { defaults.string(forKey: userKey) }
    static func owner(_ defaults: UserDefaults) -> OutboxOwner? {
        defaults.data(forKey: ownerKey).flatMap { try? JSONDecoder().decode(OutboxOwner.self, from: $0) }
    }

    /// Mã người dùng từ phản hồi đăng nhập (hoặc `auth/me`), lưu bền để gắn chủ cả khi mở app ngoại tuyến.
    var userId: String? { Self.userId(defaults) }
    func rememberUser(_ id: String) { defaults.set(id, forKey: Self.userKey) }

    /// Gắn chủ (người dùng + tenant đang mở; gắn lại khi đổi tenant). Lô của chủ cũ giữ nguyên trong outbox, không
    /// gửi; chỉ bản chụp danh sách của chủ khác bị xóa. Xong thì gửi ngay điểm danh còn lại của người đó trên máy.
    func adopt(_ owner: OutboxOwner) async {
        defaults.set(try? JSONEncoder().encode(owner), forKey: Self.ownerKey)
        ownerChanges.send(owner)
        followUps.ownerChanged()
        try? await store.purgeForeignRosters(owner: owner)
        requestSync()
    }

    /// Hết phiên: bỏ gắn chủ để SyncEngine không gửi gì; lô giữ nguyên chờ chủ đó đăng nhập lại.
    func unbindOwner() {
        defaults.removeObject(forKey: Self.ownerKey)
        defaults.removeObject(forKey: Self.userKey)
        ownerChanges.send(nil)
        followUps.ownerChanged()
    }

    /// Buổi còn điểm danh chưa đồng bộ của người đang đăng nhập, ở mọi tenant: đăng xuất và xóa tài khoản đều xóa hết.
    func unsyncedSessions() async throws -> OutboxSessions {
        guard let userId else { return OutboxSessions() }
        return OutboxSessions(try await store.all().filter { $0.owner.userId == userId })
    }

    /// Số lần ghi thu chưa rõ kết quả của người đang đăng nhập, ở mọi tenant: đăng xuất xóa hết.
    func unsurePayments() async throws -> Int {
        guard let userId else { return 0 }
        return try await store.paymentAttemptCount(userId: userId)
    }

    /// Gửi điểm danh của người đang đăng nhập ở mọi tenant, kể cả khi đang ở vai trò khác (trước khi xóa tài khoản);
    /// trả các buổi bị bỏ.
    func syncAllTenants() async throws -> Set<String> {
        guard let userId else { return [] }
        let box = Unchecked(value: defaults)
        return try await engine.flushAllOf(userId: userId) { box.value.string(forKey: Self.userKey) }
    }

    /// Ghi dấu cần dọn ngay khi chắc chắn phải `wipe`, trước mọi việc phải chờ: app bị tắt lúc đó thì lần mở sau dọn bù.
    func recordWipe(userId: String?) { store.recordWipe(userId: userId) }

    /// Đăng xuất, xóa tài khoản: hủy tác vụ nền, đợi lần gửi đang chạy xong rồi xóa dữ liệu của `userId`, giữ điểm danh của
    /// người khác. Bỏ gắn chủ trong cùng khóa nên lần gửi sau thấy chưa có chủ. Hết phiên thì không gọi (giữ lô).
    func wipe(userId: String?) async {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.backgroundTaskId)
        let store = store
        // Đợi khóa có thể lâu (đang gửi).
        recordWipe(userId: userId)
        await engine.exclusive { [self] in
            unbindOwner()
            await store.wipe(userId: userId)
        }
    }

    // MARK: Đồng bộ

    private static func sync(_ engine: AttendanceSyncEngine, _ tokenStore: any TokenStore) async -> FlushResult {
        guard tokenStore.load() != nil else { return .done }
        let result = (try? await engine.flush().result) ?? .retry
        if result == .retry { scheduleBackground() }
        return result
    }

    /// Mở app, quay lại màn, có mạng trở lại: gửi ngay; còn dở thì hẹn tác vụ nền. Đã có một lần đang chờ thì không
    /// xếp thêm (tối đa một chạy + một chờ).
    func requestSync() {
        let admitted = syncRequests.withLock { n -> Bool in
            if n >= 2 { return false }
            n += 1
            return true
        }
        guard admitted else { return }
        let (engine, tokenStore, requests) = (engine, tokenStore, syncRequests)
        Task {
            _ = await Self.sync(engine, tokenStore)
            requests.withLock { $0 -= 1 }
        }
    }

    /// Không còn lớp chỉ đọc (đã nâng cấp): gửi lại lô điểm danh bị từ chối `READONLY_PLAN_LIMIT`.
    func resumeReadOnly() {
        let engine = engine
        Task { if (try? await engine.resumeReadOnly().result) == .retry { Self.scheduleBackground() } }
    }

    /// Vừa lưu một lô vào outbox: hẹn chạy nền khi có mạng và thử gửi ngay (cờ ngoại tuyến có thể đã cũ).
    func onEnqueued() {
        Self.scheduleBackground()
        requestSync()
    }

    static func scheduleBackground() {
        // Hẹn tác vụ chưa đăng ký thì BGTaskScheduler dừng app (UI test, test host không đăng ký).
        guard registered.withLock({ $0 }) else { return }
        let request = BGProcessingTaskRequest(identifier: backgroundTaskId)
        request.requiresNetworkConnectivity = true
        request.earliestBeginDate = Date(timeIntervalSinceNow: 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    /// Gọi một lần lúc khởi động app, trước khi app chạy xong `didFinishLaunching`; gọi lần hai bị bỏ qua
    /// (đăng ký trùng làm app thoát).
    func registerBackgroundTask() {
        guard Self.registered.withLock({ done -> Bool in
            if done { return false }
            done = true
            return true
        }) else { return }
        let (engine, tokenStore) = (engine, tokenStore)
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.backgroundTaskId, using: nil) { task in
            let box = Unchecked(value: task)
            let work = Task {
                let result = await Self.sync(engine, tokenStore)
                box.value.setTaskCompleted(success: result == .done)
            }
            box.value.expirationHandler = { work.cancel() }
        }
    }
}
