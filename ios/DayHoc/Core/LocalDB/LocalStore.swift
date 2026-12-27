import Foundation
import os

/// CSDL cục bộ mã hóa toàn file bằng SQLCipher (Technical Spec 6.4 mục 7): outbox điểm danh, bản chụp danh sách
/// học sinh, dấu của lần ghi thu chưa rõ kết quả và bản lưu để mở khi mất mạng. Khóa 32 byte ngẫu nhiên sinh lần đầu, giữ trong Keychain; không mở được CSDL chưa mã hóa.
/// `wipe` dọn dữ liệu của một người khi đăng xuất (mã thiết bị giữ theo lần cài đặt).
actor LocalStore: OutboxStore, RosterCache, DeviceIdProvider, PaymentAttemptStore, FollowUpCache, JsonCache {
    private static let log = Logger(subsystem: "vn.dayhoc.app", category: "localdb")
    private let directory: URL
    private let key: DatabaseKey
    nonisolated(unsafe) private let defaults: UserDefaults // UserDefaults an toàn đa luồng; SDK chưa khai Sendable
    private let openFile: @Sendable (String, Data) throws -> SQLiteDB
    /// Chờ rồi thử lại khi đọc danh sách lô gặp lỗi tạm.
    private let retry: Duration
    private var db: SQLiteDB?
    private let changes = Broadcaster<[OutboxBatch]>(replayLast: true, buffer: 1)
    /// Tạo mã thiết bị phải có khóa: hai luồng gọi cùng lúc không được sinh hai mã.
    private static let deviceIdLock = NSLock()

    private static let rosterTTL: Int64 = 14 * 24 * 3600 * 1000

    /// - Parameter openFile: mở tệp CSDL; test thay để giả lỗi đĩa.
    init(
        directory: URL? = nil, key: DatabaseKey = DatabaseKey(), defaults: UserDefaults = .standard, retry: Duration = .seconds(5),
        openFile: @escaping @Sendable (String, Data) throws -> SQLiteDB = { try SQLiteDB(path: $0, key: $1) }
    ) {
        self.retry = retry
        self.openFile = openFile
        self.directory = directory ?? URL.applicationSupportDirectory
        self.key = key
        self.defaults = defaults
    }

    private var path: String { directory.appending(path: "dayhoc_local.db").path }

    // MARK: Mở CSDL

    /// Người có dữ liệu phải dọn mà chưa dọn xong; lưu bền để app bị tắt giữa chừng cũng không sót.
    private nonisolated var pendingWipes: Set<String> { Set(defaults.stringArray(forKey: "localdb.pendingWipes") ?? []) }

    /// `recordWipe` gọi từ ngoài actor nên đọc rồi ghi phải có khóa.
    private static let wipesLock = NSLock()

    private nonisolated func updatePendingWipes(_ change: (inout Set<String>) -> Void) {
        Self.wipesLock.withLock {
            var users = pendingWipes
            change(&users)
            users.isEmpty ? defaults.removeObject(forKey: "localdb.pendingWipes") : defaults.set(users.sorted(), forKey: "localdb.pendingWipes")
        }
    }

    /// Đã `recordWipe`, `wipe` chưa xong: mở CSDL trong lúc đó vẫn dọn nhưng giữ dấu, vì còn có thể ghi muộn.
    private let wiping = OSAllocatedUnfairLock<Set<String>>(initialState: [])

    /// Ghi bền là phải dọn dữ liệu của `userId`, không đợi CSDL: app bị tắt trước khi `wipe` chạy xong cũng không sót.
    /// Sau đó phải gọi `wipe`.
    nonisolated func recordWipe(userId: String?) {
        wiping.withLock { _ = $0.insert(userId ?? "") }
        updatePendingWipes { $0.insert(userId ?? "") }
    }

    private var exists: Bool { db != nil || FileManager.default.fileExists(atPath: path) }

    /// Mở và dọn bù phần chưa xong trước khi cho dùng. Chỉ khi chắc chắn tệp hỏng mới xóa và tạo lại một lần, nếu không máy
    /// không bao giờ lưu được điểm danh nữa. Lỗi khác (hết chỗ, đọc đĩa, Keychain) thì ném và giữ tệp, lần gọi sau thử lại.
    private func open() throws -> SQLiteDB {
        do {
            return try prepare()
        } catch let e as SQLiteError where e.isCorruptFile {
            removeFiles()
            return try prepare()
        }
    }

    private func prepare() throws -> SQLiteDB {
        let ready = try db ?? withLaterTables(openChecked())
        db = ready
        let left = pendingWipes
        if !left.isEmpty {
            for user in left {
                try ready.run("DELETE FROM outbox_batches WHERE ownerUserId IN (?, '')", [.text(user)])
                try ready.run("DELETE FROM roster_cache WHERE ownerUserId IN (?, '')", [.text(user)])
                try ready.run("DELETE FROM payment_attempts WHERE ownerUserId = ?", [.text(user)])
                try ready.run("DELETE FROM attendance_follow_ups WHERE ownerUserId = ?", [.text(user)])
                try ready.run("DELETE FROM json_cache WHERE ownerUserId IN (?, '')", [.text(user)])
            }
            let waiting = wiping.withLock { $0 }
            updatePendingWipes { $0.subtract(left.subtracting(waiting)) }
        }
        return ready
    }

    /// Máy cài bản cũ chỉ có hai bảng đầu: thêm các bảng này, dữ liệu cũ giữ nguyên.
    private func withLaterTables(_ opened: SQLiteDB) throws -> SQLiteDB {
        try opened.run("""
            CREATE TABLE IF NOT EXISTS payment_attempts(
              ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL, invoiceId TEXT NOT NULL, studentId TEXT NOT NULL,
              invoiceCode TEXT, idempotencyKey TEXT NOT NULL, bodyJson TEXT NOT NULL, createdAt INTEGER NOT NULL,
              PRIMARY KEY(ownerUserId, tenantId, invoiceId))
            """)
        try opened.run("CREATE TABLE IF NOT EXISTS attendance_follow_ups(ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL, json TEXT NOT NULL, PRIMARY KEY(ownerUserId, tenantId))")
        try opened.run("""
            CREATE TABLE IF NOT EXISTS json_cache(
              kind TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL, json TEXT NOT NULL,
              cachedAt INTEGER NOT NULL, PRIMARY KEY(kind, ownerUserId, tenantId))
            """)
        return opened
    }

    private func openChecked() throws -> SQLiteDB {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var data = try key.load()
        if data == nil {
            // Khóa mất chắc chắn (Keychain bị xóa/không hợp lệ): CSDL cũ không giải mã được nữa, bỏ rồi tạo mới.
            removeFiles()
            data = try key.create()
        }
        let opened = try openFile(path, data!)
        try opened.run("""
            CREATE TABLE IF NOT EXISTS outbox_batches(
              idempotencyKey TEXT PRIMARY KEY, sessionId TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL,
              deviceId TEXT NOT NULL, deviceTime TEXT NOT NULL, mutationsJson TEXT NOT NULL, markSessionTaught INTEGER NOT NULL,
              createdAt INTEGER NOT NULL, attempts INTEGER NOT NULL, state TEXT NOT NULL, errorCode TEXT)
            """)
        try opened.run("""
            CREATE TABLE IF NOT EXISTS roster_cache(
              sessionId TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL, json TEXT NOT NULL,
              cachedAt INTEGER NOT NULL, PRIMARY KEY(sessionId, ownerUserId, tenantId))
            """)
        try addOutboxContext(opened)
        // Tệp hỏng một phần vẫn mở được: đọc thử để `open` thấy lỗi mà tạo lại.
        _ = try opened.query("SELECT count(*) FROM outbox_batches") { $0.int(0) }
        // Bản sao lưu iCloud/máy tính không được mang tên học sinh đi.
        for suffix in ["", "-wal", "-shm"] {
            var url = URL(fileURLWithPath: path + suffix)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            do { try url.setResourceValues(values) } catch {
                Self.log.error("Không đặt được isExcludedFromBackup: \(error.localizedDescription, privacy: .public)")
            }
        }
        return opened
    }

    /// Chép dữ liệu còn trong bản chụp của lô cũ trước khi việc đổi tenant có thể dọn bản chụp đó.
    private func addOutboxContext(_ db: SQLiteDB) throws {
        let columns = try db.query("PRAGMA table_info(outbox_batches)") { $0.text(1) }
        guard !columns.contains("contextJson") else { return }
        try db.run("BEGIN")
        do {
            try db.run("ALTER TABLE outbox_batches ADD COLUMN contextJson TEXT")
            let batches = try db.query("""
                SELECT b.idempotencyKey, b.mutationsJson, r.json
                FROM outbox_batches b JOIN roster_cache r USING (sessionId, ownerUserId, tenantId)
                """) { ($0.text(0), $0.text(1), $0.text(2)) }
            let decoder = JSONDecoder()
            let encoder = JSONEncoder()
            for (key, body, saved) in batches {
                guard let key, let body, let saved,
                      let mutations = try? decoder.decode([OutboxMutation].self, from: Data(body.utf8)),
                      let roster = try? decoder.decode(SessionAttendanceDTO.self, from: Data(saved.utf8)) else { continue }
                let context = AttendanceBatchContext(roster, mutations: mutations)
                let json = String(decoding: try encoder.encode(context), as: UTF8.self)
                try db.run("UPDATE outbox_batches SET contextJson = ? WHERE idempotencyKey = ?", [.text(json), .text(key)])
            }
            try db.run("COMMIT")
        } catch {
            try? db.run("ROLLBACK")
            throw error
        }
    }

    private func removeFiles() {
        db?.close()
        db = nil
        for suffix in ["", "-wal", "-shm", "-journal"] { try? FileManager.default.removeItem(atPath: path + suffix) }
    }

    /// Xóa dữ liệu của `userId` ở mọi tenant (đăng xuất, xóa tài khoản). Máy còn điểm danh hoặc dấu ghi thu của người khác thì giữ CSDL và
    /// khóa cho họ, không thì xóa cả hai. Dọn lỗi thì cũng giữ, không ném: lần mở sau dọn bù trước khi cho dùng.
    /// Gọi sau khi đã hủy việc đồng bộ nền.
    func wipe(userId: String?) {
        recordWipe(userId: userId)
        defer { wiping.withLock { _ = $0.remove(userId ?? "") } }
        if exists {
            do {
                let left = try open().query("SELECT (SELECT count(*) FROM outbox_batches) + (SELECT count(*) FROM payment_attempts)") { $0.int(0) }.first ?? 0
                if left > 0 {
                    updatePendingWipes { $0.remove(userId ?? "") }
                    return publishCurrent()
                }
            } catch {
                Self.log.error("Chưa dọn được CSDL cục bộ, giữ tệp để dọn bù: \(error.localizedDescription, privacy: .public)")
                return
            }
        }
        removeFiles()
        key.delete()
        updatePendingWipes { $0 = [] }
        changes.send([])
    }

    /// Gắn chủ mới: chỉ bản chụp danh sách (có tên học sinh) của chủ khác bị xóa. Lô của chủ cũ giữ nguyên trong
    /// outbox, không gửi, chờ chủ đó đăng nhập lại.
    func purgeForeignRosters(owner: OutboxOwner) throws {
        try open().run("DELETE FROM roster_cache WHERE ownerUserId != ? OR tenantId != ?", [.text(owner.userId), .text(owner.tenantId)])
    }

    // MARK: Outbox

    func all() throws -> [OutboxBatch] {
        try open().query("""
            SELECT idempotencyKey, sessionId, ownerUserId, tenantId, deviceId, deviceTime, mutationsJson, markSessionTaught,
                   createdAt, attempts, state, errorCode, contextJson FROM outbox_batches ORDER BY createdAt, idempotencyKey
            """) { r in
            let owner = OutboxOwner(userId: r.text(2) ?? "", tenantId: r.text(3) ?? "")
            let mutations = r.text(6).flatMap { try? JSONDecoder().decode([OutboxMutation].self, from: Data($0.utf8)) }
            // Dòng hỏng (không đọc được nội dung): đánh dấu lỗi riêng, không làm sập các lô khác.
            return OutboxBatch(
                idempotencyKey: r.text(0) ?? "", sessionId: r.text(1) ?? "", owner: owner,
                deviceId: r.text(4) ?? "", deviceTime: r.text(5) ?? "", mutations: mutations ?? [],
                markSessionTaught: r.int(7) != 0, createdAt: r.int(8), attempts: Int(r.int(9)),
                state: mutations == nil ? .failed : OutboxState(rawValue: r.text(10) ?? "") ?? .failed,
                errorCode: mutations == nil ? "CORRUPT" : r.text(11),
                context: r.text(12).flatMap { try? JSONDecoder().decode(AttendanceBatchContext.self, from: Data($0.utf8)) }
            )
        }
    }

    func enqueue(_ b: OutboxBatch) throws {
        let json = String(decoding: try JSONEncoder().encode(b.mutations), as: UTF8.self)
        let context = try b.context.map { String(decoding: try JSONEncoder().encode($0), as: UTF8.self) }
        try open().run("""
            INSERT OR REPLACE INTO outbox_batches VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, [.text(b.idempotencyKey), .text(b.sessionId), .text(b.owner.userId), .text(b.owner.tenantId),
                  .text(b.deviceId), .text(b.deviceTime), .text(json), .int(b.markSessionTaught ? 1 : 0),
                  .int(b.createdAt), .int(Int64(b.attempts)), .text(b.state.rawValue), b.errorCode.map { .text($0) } ?? .null,
                  context.map { .text($0) } ?? .null])
        publishCurrent()
    }

    func remove(_ key: String) throws {
        try open().run("DELETE FROM outbox_batches WHERE idempotencyKey = ?", [.text(key)])
        publishCurrent()
    }

    func addAttempt(_ key: String) throws {
        try open().run("UPDATE outbox_batches SET attempts = attempts + 1 WHERE idempotencyKey = ?", [.text(key)])
    }

    func markFailed(_ key: String, code: String) throws {
        try open().run("UPDATE outbox_batches SET state = 'failed', errorCode = ? WHERE idempotencyKey = ?", [.text(code), .text(key)])
        publishCurrent()
    }

    /// Dòng hỏng (`CORRUPT`) không bao giờ về pending: nội dung không đọc được nên không gửi được.
    func retryFailed(sessionId: String) throws {
        let db = try open()
        for b in try all() where b.sessionId == sessionId && b.state == .failed && b.errorCode != "CORRUPT" {
            try db.run("UPDATE outbox_batches SET state = 'pending', errorCode = NULL, attempts = 0 WHERE idempotencyKey = ?", [.text(b.idempotencyKey)])
        }
        publishCurrent()
    }

    /// Đăng ký đồng bộ trước khi trả về; người nghe mới nhận ngay danh sách hiện tại.
    nonisolated func batches() -> AsyncStream<[OutboxBatch]> {
        let stream = changes.stream()
        // Lỗi mở tạm thời (Keychain bận, hết chỗ) thì thử lại: màn đang theo dõi không bị thiếu lô mãi.
        Task { while !(await self.publishSnapshot()) { try await Task.sleep(for: self.retry) } }
        return stream
    }

    /// Chưa có CSDL (chưa đăng nhập, vừa đăng xuất) thì phát danh sách rỗng, không tạo CSDL mới. `false` = chưa đọc được.
    private func publishSnapshot() -> Bool {
        guard exists else { changes.send([]); return true }
        guard let list = try? all() else { return false }
        changes.send(list)
        return true
    }

    /// Lỗi đọc sau khi ghi không được làm hỏng thao tác ghi đã xong.
    private func publishCurrent() {
        if let list = try? all() { changes.send(list) }
    }

    // MARK: Bản chụp danh sách

    func get(sessionId: String, owner: OutboxOwner) -> String? {
        try? open().query("SELECT json FROM roster_cache WHERE sessionId = ? AND ownerUserId = ? AND tenantId = ?",
                          [.text(sessionId), .text(owner.userId), .text(owner.tenantId)]) { $0.text(0) }.first ?? nil
    }

    func put(sessionId: String, owner: OutboxOwner, json: String) {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        // Tải trước chạy nền: đã đăng xuất hoặc đổi tenant thì bỏ. `wipe` không chen được vào giữa hàm của actor.
        guard AttendanceServices.owner(defaults) == owner, let db = try? open() else { return }
        try? db.run("INSERT OR REPLACE INTO roster_cache VALUES(?,?,?,?,?)",
                    [.text(sessionId), .text(owner.userId), .text(owner.tenantId), .text(json), .int(now)])
        try? db.run("DELETE FROM roster_cache WHERE cachedAt < ?", [.int(now - Self.rosterTTL)])
    }

    func remove(sessionId: String) {
        try? open().run("DELETE FROM roster_cache WHERE sessionId = ?", [.text(sessionId)])
    }

    // MARK: Bản lưu khi mất mạng

    /// Người đang đăng nhập; `nil` thì không đọc, không ghi bản lưu.
    nonisolated func userId() -> String? { AttendanceServices.userId(defaults) }

    func cached(kind: String, userId: String, tenantId: String) -> CachedJson? {
        guard exists, let db = try? open() else { return nil }
        return try? db.query(
            "SELECT json, cachedAt FROM json_cache WHERE kind = ? AND ownerUserId = ? AND tenantId = ?",
            [.text(kind), .text(userId), .text(tenantId)]
        ) { CachedJson(json: $0.text(0) ?? "", cachedAt: $0.int(1)) }.first ?? nil
    }

    func cache(kind: String, userId: String, tenantId: String, json: String) {
        // Tải trước chạy nền: đã đăng xuất hoặc đổi tenant thì bỏ; xóa luôn bản lưu của người khác.
        guard self.userId() == userId,
              tenantId.isEmpty || AttendanceServices.owner(defaults) == OutboxOwner(userId: userId, tenantId: tenantId),
              let db = try? open() else { return }
        try? db.run("DELETE FROM json_cache WHERE ownerUserId != ?", [.text(userId)])
        try? db.run("DELETE FROM roster_cache WHERE ownerUserId != ?", [.text(userId)])
        try? db.run("INSERT OR REPLACE INTO json_cache VALUES(?,?,?,?,?)",
                    [.text(kind), .text(userId), .text(tenantId), .text(json), .int(Int64(Date().timeIntervalSince1970 * 1000))])
    }

    func keepTenants(userId: String, tenantIds: Set<String>) {
        guard self.userId() == userId, exists, let db = try? open() else { return }
        let placeholders = Array(repeating: "?", count: tenantIds.count).joined(separator: ",")
        for table in ["json_cache", "roster_cache"] {
            try? db.run(
                "DELETE FROM \(table) WHERE ownerUserId = ? AND tenantId != '' AND tenantId NOT IN (\(placeholders))",
                [.text(userId)] + tenantIds.sorted().map { .text($0) }
            )
        }
    }

    // MARK: Dấu ghi thu chưa rõ kết quả

    func paymentAttempts(owner: OutboxOwner, studentId: String) throws -> [PaymentAttempt] {
        try open().query("""
            SELECT invoiceId, studentId, invoiceCode, idempotencyKey, bodyJson, createdAt FROM payment_attempts
            WHERE ownerUserId = ? AND tenantId = ? AND studentId = ? ORDER BY createdAt, invoiceId
            """, [.text(owner.userId), .text(owner.tenantId), .text(studentId)]) { r in
            PaymentAttempt(invoiceId: r.text(0) ?? "", studentId: r.text(1) ?? "", invoiceCode: r.text(2),
                           idempotencyKey: r.text(3) ?? "", bodyJson: r.text(4) ?? "", createdAt: r.int(5))
        }
    }

    func addPaymentAttempt(owner: OutboxOwner, _ a: PaymentAttempt) throws {
        try open().run("INSERT INTO payment_attempts VALUES(?,?,?,?,?,?,?,?)",
                       [.text(owner.userId), .text(owner.tenantId), .text(a.invoiceId), .text(a.studentId),
                        a.invoiceCode.map { .text($0) } ?? .null, .text(a.idempotencyKey), .text(a.bodyJson), .int(a.createdAt)])
    }

    func removePaymentAttempt(_ idempotencyKey: String) throws {
        try open().run("DELETE FROM payment_attempts WHERE idempotencyKey = ?", [.text(idempotencyKey)])
    }

    /// Số dấu của người này ở mọi tenant (hỏi trước khi đăng xuất). Chưa có CSDL thì 0, không tạo tệp.
    func paymentAttemptCount(userId: String) throws -> Int {
        guard exists else { return 0 }
        return try open().query("SELECT count(*) FROM payment_attempts WHERE ownerUserId = ?", [.text(userId)]) { Int($0.int(0)) }.first ?? 0
    }

    // MARK: Việc cần báo sau điểm danh

    /// Chưa có CSDL thì trống, không tạo tệp.
    func followUps(owner: OutboxOwner) throws -> String? {
        guard exists else { return nil }
        return try open().query("SELECT json FROM attendance_follow_ups WHERE ownerUserId = ? AND tenantId = ?",
                                [.text(owner.userId), .text(owner.tenantId)]) { $0.text(0) }.first ?? nil
    }

    func updateFollowUps<T: Sendable>(owner: OutboxOwner, _ change: @Sendable (String?) -> (json: String?, result: T)) throws -> T {
        let out = change(try followUps(owner: owner))
        if let json = out.json {
            try open().run("INSERT OR REPLACE INTO attendance_follow_ups VALUES(?,?,?)", [.text(owner.userId), .text(owner.tenantId), .text(json)])
        }
        return out.result
    }

    // MARK: Mã thiết bị

    nonisolated func deviceId() -> String {
        Self.deviceIdLock.lock()
        defer { Self.deviceIdLock.unlock() }
        if let id = defaults.string(forKey: "attendance.deviceId") { return id }
        let id = UUID().uuidString.lowercased()
        defaults.set(id, forKey: "attendance.deviceId")
        return id
    }
}
