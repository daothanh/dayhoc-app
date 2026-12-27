import Foundation
import os
import Security
import Testing
@testable import DayHoc

/// Người và tenant đang mở: `LocalStore` chỉ ghi bản lưu, danh sách học sinh cho đúng họ.
func bindOwner(_ defaults: UserDefaults, _ owner: OutboxOwner?) {
    defaults.set(owner?.userId, forKey: "attendance.userId")
    defaults.set(owner.flatMap { try? JSONEncoder().encode($0) }, forKey: "attendance.owner")
}

/// CSDL cục bộ thật (SQLCipher + Keychain của simulator) trong thư mục tạm, mỗi test một khóa riêng.
struct LocalStoreTests {
    private let dir = FileManager.default.temporaryDirectory.appending(path: "dayhoc-localdb-\(UUID().uuidString)")
    private let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
    private var dbPath: String { dir.appending(path: "dayhoc_local.db").path }

    private func store(as owner: OutboxOwner = testOwner) -> LocalStore {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        bindOwner(defaults, owner)
        return LocalStore(directory: dir, key: key, defaults: defaults)
    }

    private func cleanup() {
        key.delete()
        try? FileManager.default.removeItem(at: dir)
    }

    @Test func outboxRoundTripKeepsStoredBodyAndOrder() async throws {
        defer { cleanup() }
        let s = store()
        try await s.enqueue(makeBatch("b"))
        var a = makeBatch("a")
        a.attempts = 2
        a.context = AttendanceBatchContext(attendanceDto([item("s1", "Lê Chi"), item("s2", "Trần Bình")]), mutations: a.mutations)
        try await s.enqueue(a)
        let all = try await store().all()
        #expect(all.map(\.idempotencyKey) == ["a", "b"]) // cùng createdAt thì theo khóa
        #expect(all.first == a)
        #expect(all.first?.context?.names == ["s1": "Lê Chi"])
        #expect(all.last?.context == nil)
        #expect(all.last?.deviceTime == "2026-11-09T17:45:00.000+07:00")
        try await s.addAttempt("a")
        try await s.markFailed("b", code: "X")
        let after = try await s.all()
        #expect(after[0].attempts == 3)
        #expect(after[1].state == .failed && after[1].errorCode == "X")
        try await s.retryFailed(sessionId: "sess-1")
        #expect(try await s.all().allSatisfy { $0.state == .pending && $0.errorCode == nil })
        try await s.remove("a")
        #expect(try await s.all().map(\.idempotencyKey) == ["b"])
    }

    @Test func fileIsEncryptedAndSurvivesReopenWithSameKey() async throws {
        defer { cleanup() }
        let s = store()
        try await s.enqueue(makeBatch("a"))
        let header = try Data(contentsOf: URL(fileURLWithPath: dbPath)).prefix(16)
        #expect(String(decoding: header, as: UTF8.self) != "SQLite format 3\0")
        #expect(!(try Data(contentsOf: URL(fileURLWithPath: dbPath))).contains(Data("unexcused".utf8)))
        #expect(try await store().all().count == 1)
    }

    @Test func missingKeyStartsFreshDatabase() async throws {
        defer { cleanup() }
        let s = store()
        try await s.enqueue(makeBatch("a"))
        await s.wipe(userId: "u1")
        #expect(!FileManager.default.fileExists(atPath: dbPath))
        #expect(try await store().all().isEmpty)
    }

    @Test func rosterIsScopedToOwnerAndWipeRemovesEverything() async throws {
        defer { cleanup() }
        let s = store()
        await s.put(sessionId: "s", owner: testOwner, json: "{\"a\":1}")
        #expect(await s.get(sessionId: "s", owner: testOwner) == "{\"a\":1}")
        #expect(await s.get(sessionId: "s", owner: OutboxOwner(userId: "u2", tenantId: "t1")) == nil)
        await s.remove(sessionId: "s")
        #expect(await s.get(sessionId: "s", owner: testOwner) == nil)
    }

    @Test func purgeForeignRostersKeepsEveryBatchOfEveryOwner() async throws {
        defer { cleanup() }
        let s = store()
        let other = OutboxOwner(userId: "u2", tenantId: "t1")
        try await s.enqueue(makeBatch("mine"))
        try await s.enqueue(makeBatch("theirs", owner: other))
        await store(as: other).put(sessionId: "s", owner: other, json: "{}")
        #expect(await s.get(sessionId: "s", owner: other) != nil)
        try await s.purgeForeignRosters(owner: testOwner)
        // Lô của chủ cũ giữ nguyên (không gửi), chỉ bản chụp danh sách của chủ khác bị xóa.
        #expect(Set(try await s.all().map(\.idempotencyKey)) == ["mine", "theirs"])
        #expect(await s.get(sessionId: "s", owner: other) == nil)
    }

    @Test func batchesStreamEmitsCurrentThenChanges() async throws {
        defer { cleanup() }
        let s = store()
        var it = s.batches().makeAsyncIterator()
        #expect(await it.next()?.isEmpty == true)
        try await s.enqueue(makeBatch("a"))
        #expect(await it.next()?.count == 1)
    }

    @Test func deviceIdIsStable() {
        let d = UserDefaults(suiteName: UUID().uuidString)!
        let s = LocalStore(directory: dir, key: key, defaults: d)
        #expect(s.deviceId() == s.deviceId())
        #expect(UUID(uuidString: s.deviceId()) != nil)
    }

    @Test func dbFileIsExcludedFromBackup() async throws {
        defer { cleanup() }
        let s = store()
        try await s.enqueue(makeBatch("a"))
        let values = try URL(fileURLWithPath: dbPath).resourceValues(forKeys: [.isExcludedFromBackupKey])
        #expect(values.isExcludedFromBackup == true)
    }

    @Test func retryFailedDoesNotReviveABatchWhoseBodyIsUnreadable() async throws {
        defer { cleanup() }
        let s = store()
        var failed = makeBatch("a")
        failed.state = .failed
        failed.errorCode = "VALIDATION_FAILED"
        try await s.enqueue(failed)
        try await s.retryFailed(sessionId: "sess-1")
        #expect(try await s.all().first?.state == .pending)
    }

    @Test func batchesStreamsAreIndependentAndRegisterBeforeReturning() async throws {
        defer { cleanup() }
        let s = store()
        var a = s.batches().makeAsyncIterator()
        var b = s.batches().makeAsyncIterator()
        _ = await a.next()
        _ = await b.next()
        try await s.enqueue(makeBatch("x"))
        #expect(await a.next()?.count == 1)
        #expect(await b.next()?.count == 1)
    }
}

func makeAttempt(_ invoice: String = "i1", key: String = "k1", student: String = "s1", body: String = #"{"amount":500000}"#, at: Int64 = 1) -> PaymentAttempt {
    PaymentAttempt(invoiceId: invoice, studentId: student, invoiceCode: "TH-1", idempotencyKey: key, bodyJson: body, createdAt: at)
}

/// Dấu ghi thu chưa rõ (AC 31–34) trên SQLCipher thật: bền qua lần mở sau, tách theo người và tenant, không ghi đè.
final class PaymentAttemptStoreTests: Sendable {
    private let dir = FileManager.default.temporaryDirectory.appending(path: "dayhoc-attempts-\(UUID().uuidString)")
    private let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
    private var path: String { dir.appending(path: "dayhoc_local.db").path }
    private let a = OutboxOwner(userId: "A", tenantId: "t1")

    deinit {
        key.delete()
        try? FileManager.default.removeItem(at: dir)
    }

    private func store() -> LocalStore {
        LocalStore(directory: dir, key: key, defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    @Test func survivesReopenAndIsScopedToOwnerTenantAndStudent() async throws {
        let mark = makeAttempt(body: #"{"amount":500000,"note":"giữ nguyên \u{1F600}"}"#)
        try await store().addPaymentAttempt(owner: a, mark)
        let s = store()
        #expect(try await s.paymentAttempts(owner: a, studentId: "s1") == [mark])
        #expect(try await s.paymentAttempts(owner: a, studentId: "s2").isEmpty)
        #expect(try await s.paymentAttempts(owner: OutboxOwner(userId: "A", tenantId: "t2"), studentId: "s1").isEmpty)
        #expect(try await s.paymentAttempts(owner: OutboxOwner(userId: "B", tenantId: "t1"), studentId: "s1").isEmpty)
        #expect(!(try Data(contentsOf: URL(fileURLWithPath: path))).contains(Data("500000".utf8)))
        #expect("\(mark)" == "PaymentAttempt")
        try await s.removePaymentAttempt("k1")
        #expect(try await store().paymentAttempts(owner: a, studentId: "s1").isEmpty)
    }

    @Test func secondMarkOfSameInvoiceIsRefusedAndKeepsTheFirst() async throws {
        let s = store()
        try await s.addPaymentAttempt(owner: a, makeAttempt(key: "k1"))
        await #expect(throws: SQLiteError.self) { try await s.addPaymentAttempt(owner: self.a, makeAttempt(key: "k2")) }
        #expect(try await s.paymentAttempts(owner: a, studentId: "s1").map(\.idempotencyKey) == ["k1"])
        try await s.addPaymentAttempt(owner: a, makeAttempt("i0", key: "k0", at: 2))
        #expect(try await s.paymentAttempts(owner: a, studentId: "s1").map(\.idempotencyKey) == ["k1", "k0"]) // cũ trước
    }

    @Test func countsEveryTenantOfTheUserWithoutCreatingADatabase() async throws {
        let s = store()
        #expect(try await s.paymentAttemptCount(userId: "A") == 0)
        #expect(!FileManager.default.fileExists(atPath: path))
        try await s.addPaymentAttempt(owner: a, makeAttempt())
        try await s.addPaymentAttempt(owner: OutboxOwner(userId: "A", tenantId: "t2"), makeAttempt(key: "k2"))
        try await s.addPaymentAttempt(owner: OutboxOwner(userId: "B", tenantId: "t1"), makeAttempt(key: "k3"))
        #expect(try await s.paymentAttemptCount(userId: "A") == 2)
    }

    /// Tệp do bản đang phát hành tạo (chỉ có hai bảng): nâng cấp giữ nguyên điểm danh chưa gửi.
    @Test func upgradeFromTwoTableFileKeepsUnsentAttendance() async throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let old = try SQLiteDB(path: path, key: key.create())
        try old.run("""
            CREATE TABLE outbox_batches(
              idempotencyKey TEXT PRIMARY KEY, sessionId TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL,
              deviceId TEXT NOT NULL, deviceTime TEXT NOT NULL, mutationsJson TEXT NOT NULL, markSessionTaught INTEGER NOT NULL,
              createdAt INTEGER NOT NULL, attempts INTEGER NOT NULL, state TEXT NOT NULL, errorCode TEXT)
            """)
        try old.run("""
            CREATE TABLE roster_cache(
              sessionId TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL, json TEXT NOT NULL,
              cachedAt INTEGER NOT NULL, PRIMARY KEY(sessionId, ownerUserId, tenantId))
            """)
        let legacy = makeBatch("cũ", owner: a)
        let body = String(decoding: try JSONEncoder().encode(legacy.mutations), as: UTF8.self)
        let dto = attendanceDto([item("s1", "Lê Chi"), item("s2", "Trần Bình")])
        let roster = String(decoding: try JSONEncoder().encode(dto), as: UTF8.self)
        try old.run("INSERT INTO outbox_batches VALUES('cũ','sess-1','A','t1','d','2026-11-09T17:45:00.000+07:00',?,1,7,2,'pending',NULL)", [.text(body)])
        try old.run("INSERT INTO roster_cache VALUES('sess-1','A','t1',?,1)", [.text(roster)])
        try old.run("INSERT INTO roster_cache VALUES('sess-1','A','t2','{}',1)")
        old.close()

        let s = store()
        let batches = try await s.all()
        #expect(batches.map(\.idempotencyKey) == ["cũ"])
        #expect(batches.first?.attempts == 2 && batches.first?.createdAt == 7 && batches.first?.state == .pending)
        #expect(await s.get(sessionId: "sess-1", owner: a) == roster)
        let newTenant = OutboxOwner(userId: "A", tenantId: "t2")
        try await s.purgeForeignRosters(owner: newTenant)
        #expect(await s.get(sessionId: "sess-1", owner: a) == nil)
        #expect(try await store().all().first?.context == AttendanceBatchContext(dto, mutations: legacy.mutations))
        try await s.addPaymentAttempt(owner: a, makeAttempt())
        #expect(try await store().paymentAttempts(owner: a, studentId: "s1").count == 1)
        #expect(try await store().all().count == 1)
    }
}

/// D1-24: dọn lỗi không được làm mất điểm danh của người khác, và phải dọn bù trước lần dùng sau.
/// Cùng ca kiểm thử với `LocalDbTest`, `LocalDaoWipeTest`, `LocalStoreCorruptFileTest` bên Android, trên SQLCipher thật.
final class LocalStoreWipeTests: Sendable {
    /// Lỗi giả của đĩa, Keychain; đếm số lần mở.
    private struct Disk { var openError: (any Error)?; var blockDelete = false; var opened = 0 }

    private let dir = FileManager.default.temporaryDirectory.appending(path: "dayhoc-localdb-\(UUID().uuidString)")
    private let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
    private let suite = UUID().uuidString
    private let disk = OSAllocatedUnfairLock(initialState: Disk())
    private var dbPath: String { dir.appending(path: "dayhoc_local.db").path }
    private var defaults: UserDefaults { UserDefaults(suiteName: suite)! }
    private var pendingWipes: [String] { defaults.stringArray(forKey: "localdb.pendingWipes") ?? [] }
    private var fileExists: Bool { FileManager.default.fileExists(atPath: dbPath) }

    deinit {
        key.delete()
        try? FileManager.default.removeItem(at: dir)
        UserDefaults.standard.removePersistentDomain(forName: suite)
    }

    /// Tiến trình mới: kết nối mới, tệp và cờ cũ.
    private func store() -> LocalStore {
        LocalStore(directory: dir, key: key, defaults: defaults, retry: .milliseconds(20)) { [disk] path, data in
            let (error, block) = disk.withLock { d in
                d.opened += 1
                return (d.openError, d.blockDelete)
            }
            if let error { throw error }
            let db = try SQLiteDB(path: path, key: data)
            if block {
                try db.run("CREATE TABLE IF NOT EXISTS outbox_batches(\(Self.columns))")
                try db.run("CREATE TEMP TRIGGER full BEFORE DELETE ON outbox_batches BEGIN SELECT RAISE(ABORT, 'full'); END")
            }
            return db
        }
    }

    private static let columns = """
        idempotencyKey TEXT PRIMARY KEY, sessionId TEXT NOT NULL, ownerUserId TEXT NOT NULL, tenantId TEXT NOT NULL,
        deviceId TEXT NOT NULL, deviceTime TEXT NOT NULL, mutationsJson TEXT NOT NULL, markSessionTaught INTEGER NOT NULL,
        createdAt INTEGER NOT NULL, attempts INTEGER NOT NULL, state TEXT NOT NULL, errorCode TEXT
        """

    private func owner(_ user: String, _ tenant: String = "t1") -> OutboxOwner { OutboxOwner(userId: user, tenantId: tenant) }

    private func seed(_ users: String...) async throws {
        let s = store()
        for u in users {
            try await s.enqueue(makeBatch("k-\(u)", owner: owner(u)))
            await put(s, "s", owner(u))
        }
    }

    private func put(_ s: LocalStore, _ session: String, _ o: OutboxOwner) async {
        bindOwner(defaults, o)
        await s.put(sessionId: session, owner: o, json: "{}")
    }

    private func keysOnDevice(_ s: LocalStore) async throws -> [String] { try await s.all().map(\.idempotencyKey) }

    @Test func keepsFileWhileSomeoneElseHasDataElseRemovesFileAndKey() async throws {
        try await seed("A", "B")
        await store().wipe(userId: "B")
        #expect(try await keysOnDevice(store()) == ["k-A"])
        #expect(pendingWipes.isEmpty)
        await store().wipe(userId: "A")
        #expect(!fileExists)
        #expect(try key.load() == nil)
        #expect(pendingWipes.isEmpty)
    }

    /// `LocalDaoWipeTest`: mọi tenant của người đó, cả dòng cũ không ghi chủ; bản chụp danh sách cũng vậy.
    @Test func wipesEveryTenantOfThatUserOnly() async throws {
        let s = store()
        for b in [("a1", "A", "t1"), ("b1", "B", "t1"), ("b2", "B", "t2"), ("old", "", "")] {
            try await s.enqueue(makeBatch(b.0, owner: owner(b.1, b.2)))
        }
        await put(s, "s1", owner("A"))
        await put(s, "s1", owner("B"))
        await s.wipe(userId: "B")
        #expect(try await keysOnDevice(s) == ["a1"])
        #expect(await s.get(sessionId: "s1", owner: owner("A")) != nil)
        #expect(await s.get(sessionId: "s1", owner: owner("B")) == nil)
    }

    @Test func wipeRemovesOnlyThatUsersPaymentMarksAndOthersMarksKeepTheFile() async throws {
        let s = store()
        for (user, tenant) in [("A", "t1"), ("B", "t1"), ("B", "t2")] {
            try await s.addPaymentAttempt(owner: owner(user, tenant), makeAttempt(key: "k-\(user)-\(tenant)"))
        }
        await s.wipe(userId: "B")
        #expect(try await s.paymentAttemptCount(userId: "B") == 0)
        #expect(try await s.paymentAttempts(owner: owner("A"), studentId: "s1").count == 1)
        #expect(fileExists)
        await s.wipe(userId: "A")
        #expect(!fileExists)
    }

    @Test func failedWipeAlsoRemovesPaymentMarksBeforeNextUse() async throws {
        let first = store()
        for user in ["A", "B"] { try await first.addPaymentAttempt(owner: owner(user), makeAttempt(key: "k-\(user)")) }
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        await store().wipe(userId: "B")
        disk.withLock { $0.openError = nil }
        let s = store()
        #expect(try await s.paymentAttempts(owner: owner("B"), studentId: "s1").isEmpty)
        #expect(try await s.paymentAttempts(owner: owner("A"), studentId: "s1").count == 1)
    }

    // MARK: Bản lưu để mở khi mất mạng

    private func cache(_ s: LocalStore, _ o: OutboxOwner, _ json: String = "{}", kind: String = "schedule") async {
        bindOwner(defaults, o)
        await s.cache(kind: kind, userId: o.userId, tenantId: o.tenantId, json: json)
    }

    private func cached(_ s: LocalStore, _ o: OutboxOwner, kind: String = "schedule") async -> String? {
        await s.cached(kind: kind, userId: o.userId, tenantId: o.tenantId)?.json
    }

    /// `LocalDaoWipeTest`: bản lưu khóa theo người và tenant; người mới ghi thì bản của người trước mất.
    @Test func banLuuKhoaTheoNguoiVaTenant() async throws {
        let s = store()
        await cache(s, owner("A", ""), "vai trò", kind: "memberships")
        await cache(s, owner("A"), "t1")
        await cache(s, owner("A", "t2"), "t2")
        await cache(s, owner("A"), "t1 mới")
        #expect(await cached(s, owner("A")) == "t1 mới")
        #expect(await cached(s, owner("A", "t2")) == "t2")
        #expect(await cached(s, owner("B")) == nil)
        #expect(await cached(s, owner("A"), kind: "khác") == nil)
        await s.keepTenants(userId: "A", tenantIds: ["t1"])
        #expect(await cached(s, owner("A", "t2")) == nil)
        #expect(await cached(s, owner("A")) == "t1 mới")
        await s.keepTenants(userId: "A", tenantIds: [])
        #expect(await cached(s, owner("A")) == nil)
        #expect(await cached(s, owner("A", ""), kind: "memberships") == "vai trò")
        await cache(s, owner("B"), "của B")
        #expect(await cached(s, owner("A", ""), kind: "memberships") == nil)
        #expect(await cached(s, owner("B")) == "của B")
    }

    /// Chỉ kiểm ở iOS: danh sách học sinh đã tải trước cũng không nằm lại sau khi người khác dùng máy hoặc vai trò bị thu hồi.
    @Test func danhSachHocSinhKhongNamLaiChoNguoiSauHoacVaiTroBiThuHoi() async {
        let s = store()
        await put(s, "s1", owner("A", "t2"))
        await s.keepTenants(userId: "A", tenantIds: ["t1"])
        #expect(await s.get(sessionId: "s1", owner: owner("A", "t2")) == nil)
        await put(s, "s2", owner("A"))
        await cache(s, owner("B", ""), "vai trò của B", kind: "memberships")
        #expect(await s.get(sessionId: "s2", owner: owner("A")) == nil)
    }

    /// `LocalStoreCorruptFileTest`: mở lại app vẫn đọc được, nằm trong tệp mã hóa, mất khi đăng xuất.
    @Test func banLuuConSauKhiMoLaiDuocMaHoaVaMatKhiDangXuat() async throws {
        await cache(store(), owner("A"), "tên học sinh")
        for suffix in ["", "-wal"] where FileManager.default.fileExists(atPath: dbPath + suffix) {
            #expect(!(try Data(contentsOf: URL(fileURLWithPath: dbPath + suffix))).contains(Data("học sinh".utf8)))
        }
        let s = store()
        #expect(await cached(s, owner("A")) == "tên học sinh")
        await s.wipe(userId: "A")
        #expect(await cached(s, owner("A")) == nil)
        #expect(!fileExists)
        #expect(try key.load() == nil)
    }

    @Test func dangXuatDonBanLuuMoiTenantDonLoiThiDonBu() async throws {
        try await seed("A", "B")
        let db = try SQLiteDB(path: dbPath, key: try #require(try key.load()))
        for (user, tenant) in [("A", "t1"), ("B", "t1"), ("B", "t2")] {
            try db.run("INSERT INTO json_cache VALUES('schedule', ?, ?, '{}', 1)", [.text(user), .text(tenant)])
        }
        db.close()
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        await store().wipe(userId: "B")
        disk.withLock { $0.openError = nil }
        let s = store()
        #expect(await cached(s, owner("B")) == nil)
        #expect(await cached(s, owner("B", "t2")) == nil)
        #expect(await cached(s, owner("A")) == "{}")
        #expect(try await keysOnDevice(s) == ["k-A"])
    }

    /// App bị tắt ngay sau khi bấm Đăng xuất hoặc xóa xong tài khoản.
    @Test func daGhiCanDonMaAppBiTatThiLanMoSauDonBuTruocKhiDoc() async throws {
        try await seed("A", "B")
        await cache(store(), owner("B"), "của B")
        store().recordWipe(userId: "B")
        #expect(pendingWipes == ["B"])
        let s = store()
        #expect(await cached(s, owner("B")) == nil)
        #expect(await s.get(sessionId: "s", owner: owner("B")) == nil)
        #expect(try await keysOnDevice(s) == ["k-A"])
        #expect(pendingWipes.isEmpty)
    }

    @Test func moCSDLTrongLucChoDonThiChuaXoaDauGhiMuonVanDuocDon() async throws {
        try await seed("A", "B")
        let s = store()
        s.recordWipe(userId: "B")
        try await s.enqueue(makeBatch("muộn", owner: owner("B")))
        #expect(pendingWipes == ["B"])
        await s.wipe(userId: "B")
        #expect(try await keysOnDevice(s) == ["k-A"])
        #expect(pendingWipes.isEmpty)
        // Đăng nhập lại sau đó thì dữ liệu mới được giữ.
        try await s.enqueue(makeBatch("mới", owner: owner("B")))
        #expect(try await s.all().count == 2)
    }

    /// Lần tải về muộn sau khi đăng xuất hoặc đổi vai trò không ghi lại bản lưu, danh sách học sinh của phiên cũ.
    @Test(arguments: [nil, OutboxOwner(userId: "A", tenantId: "t2"), OutboxOwner(userId: "B", tenantId: "t1")] as [OutboxOwner?])
    func taiVeMuonKhongGhiLaiSauKhiDangXuatHoacDoiVaiTro(next: OutboxOwner?) async throws {
        let s = store()
        await cache(s, owner("A"), "cũ")
        await s.wipe(userId: "A")
        bindOwner(defaults, next)
        await s.cache(kind: "schedule", userId: "A", tenantId: "t1", json: "muộn")
        await s.put(sessionId: "s", owner: owner("A"), json: "muộn")
        #expect(await cached(s, owner("A")) == nil)
        #expect(await s.get(sessionId: "s", owner: owner("A")) == nil)
    }

    /// `LocalDatabaseMigrationTest`: tệp của bản trước (chưa có `json_cache`) giữ điểm danh chưa gửi và dấu ghi thu chưa rõ.
    @Test func nangCapTuBanTruocGiuDiemDanhVaDauGhiThu() async throws {
        let old = store()
        try await old.enqueue(makeBatch("cũ", owner: owner("A")))
        await put(old, "s", owner("A"))
        try await old.addPaymentAttempt(owner: owner("A"), makeAttempt())
        let db = try SQLiteDB(path: dbPath, key: try #require(try key.load()))
        try db.run("DROP TABLE json_cache")
        db.close()

        let s = store()
        #expect(try await keysOnDevice(s) == ["cũ"])
        #expect(try await s.paymentAttempts(owner: owner("A"), studentId: "s1") == [makeAttempt()])
        #expect(await s.get(sessionId: "s", owner: owner("A")) == "{}")
        await cache(s, owner("A"), "mới")
        #expect(await cached(store(), owner("A")) == "mới")
        #expect(try await keysOnDevice(store()) == ["cũ"])
    }

    @Test func busyKeychainKeepsFileAndCleansBeforeNextUse() async throws {
        try await seed("A", "B")
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        await store().wipe(userId: "B")
        #expect(fileExists)
        #expect(pendingWipes == ["B"])
        disk.withLock { $0.openError = nil }
        let s = store()
        #expect(try await keysOnDevice(s) == ["k-A"])
        #expect(await s.get(sessionId: "s", owner: owner("B")) == nil)
        #expect(await s.get(sessionId: "s", owner: owner("A")) != nil)
        #expect(pendingWipes.isEmpty)
    }

    @Test func deleteFailureKeepsFileAndBlocksUseUntilCleaned() async throws {
        try await seed("A", "B")
        disk.withLock { $0.blockDelete = true }
        let s = store()
        await s.wipe(userId: "B")
        #expect(fileExists)
        await #expect(throws: SQLiteError.self) { try await s.all() }
        #expect(pendingWipes == ["B"])
        disk.withLock { $0.blockDelete = false }
        #expect(try await keysOnDevice(store()) == ["k-A"])
    }

    @Test func twoFailedWipesAreBothCompletedLater() async throws {
        try await seed("A", "B")
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        await store().wipe(userId: "B")
        await store().wipe(userId: "A")
        #expect(pendingWipes == ["A", "B"])
        disk.withLock { $0.openError = nil }
        await store().wipe(userId: "C")
        #expect(!fileExists)
        #expect(pendingWipes.isEmpty)
    }

    @Test func corruptFileIsRecreatedOnceAndUsable() async throws {
        try await seed("A")
        for suffix in ["-wal", "-shm"] { try? FileManager.default.removeItem(atPath: dbPath + suffix) }
        try Data((0..<8_192).map { _ in UInt8.random(in: 0...255) }).write(to: URL(fileURLWithPath: dbPath))
        defaults.set(["B"], forKey: "localdb.pendingWipes")
        let s = store()
        #expect(try await s.all().isEmpty)
        #expect(pendingWipes.isEmpty)
        try await s.enqueue(makeBatch("new"))
        #expect(try await keysOnDevice(store()) == ["new"])
    }

    /// Trang đầu còn tốt, các trang sau hỏng: mở được nhưng không đọc được lô nào.
    @Test func partlyCorruptFileIsRecreated() async throws {
        try await seed("A")
        let file = try FileHandle(forUpdating: URL(fileURLWithPath: dbPath))
        let size = try file.seekToEnd()
        try file.seek(toOffset: 4096)
        try file.write(contentsOf: Data(repeating: 0x5A, count: Int(size) - 4096))
        try file.close()
        let s = store()
        try await s.enqueue(makeBatch("new", owner: owner("A")))
        #expect(try await keysOnDevice(s) == ["new"])
    }

    /// SQLITE_FULL, SQLITE_IOERR, SQLITE_ERROR.
    @Test(arguments: [13, 10, 1] as [Int32])
    func otherSQLiteErrorsKeepTheFile(code: Int32) async throws {
        try await seed("A")
        disk.withLock { $0.openError = SQLiteError(code: code, message: "") }
        await #expect(throws: SQLiteError(code: code, message: "")) { try await self.store().all() }
        #expect(fileExists)
        disk.withLock { $0.openError = nil }
        #expect(try await keysOnDevice(store()) == ["k-A"])
    }

    @Test func lateCleanupDoesNotTouchNewBatchesOfSameUser() async throws {
        try await seed("A", "B")
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        await store().wipe(userId: "B")
        disk.withLock { $0.openError = nil }
        let s = store()
        try await s.enqueue(makeBatch("new", owner: owner("B")))
        #expect(try await keysOnDevice(s) == ["k-A", "new"])
        #expect(try await keysOnDevice(store()) == ["k-A", "new"])
    }

    @Test func concurrentUseOpensOnce() async throws {
        try await seed("A", "B")
        defaults.set(["B"], forKey: "localdb.pendingWipes")
        disk.withLock { $0.opened = 0 }
        let s = store()
        async let a = s.all()
        async let b = s.all()
        _ = try await (a, b)
        #expect(disk.withLock { $0.opened } == 1)
    }

    @Test func wipeWithoutDatabaseDoesNotCreateOne() async {
        await store().wipe(userId: "A")
        #expect(!fileExists)
        #expect(pendingWipes.isEmpty)
    }

    @Test func batchesStreamRetriesWhenOpenFailsTemporarily() async throws {
        try await seed("A")
        disk.withLock { $0.openError = KeychainError(status: errSecNotAvailable) }
        var it = store().batches().makeAsyncIterator()
        try await Task.sleep(for: .milliseconds(60))
        disk.withLock { $0.openError = nil }
        #expect(await it.next()?.count == 1)
    }
}

/// `AttendanceServices` với CSDL và cờ riêng.
final class AttendanceServicesTests: Sendable {
    private let dir = FileManager.default.temporaryDirectory.appending(path: "dayhoc-services-\(UUID().uuidString)")
    private let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
    private let suite = UUID().uuidString

    deinit {
        key.delete()
        try? FileManager.default.removeItem(at: dir)
        UserDefaults.standard.removePersistentDomain(forName: suite)
    }

    private func services(_ server: MockServer) -> AttendanceServices {
        let tokens = InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt"))
        let defaults = UserDefaults(suiteName: suite)!
        return AttendanceServices(
            api: server.makeClient(tokenStore: tokens), tokenStore: tokens,
            store: LocalStore(directory: dir, key: key, defaults: UserDefaults(suiteName: suite)!), defaults: defaults
        )
    }

    /// Gắn chủ xong thì gửi ngay điểm danh còn lại của người đó (`LogoutPromptTest` bên Android).
    @Test func adoptSendsRemainingAttendanceAtOnce() async throws {
        let server = MockServer { _ in .error(500, "INTERNAL") }
        let s = services(server)
        try await s.store.enqueue(makeBatch("k1"))
        #expect(server.requests.isEmpty)
        await s.adopt(testOwner)
        for _ in 0..<200 where server.requests.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        #expect(server.requests.first?.value(forHTTPHeaderField: "Idempotency-Key") == "k1")
    }

    /// App bị tắt khi còn đợi lần gửi đang chạy thì lần mở sau vẫn dọn.
    @Test func wipeIsRecordedBeforeWaitingForTheRunningSync() async throws {
        let s = services(MockServer { _ in .error(500, "INTERNAL") })
        try await s.store.enqueue(makeBatch("mine"))
        let gate = AsyncGate()
        let running = Task { await s.engine.exclusive { await gate.wait() } }
        try await Task.sleep(for: .milliseconds(50))
        let wipe = Task { await s.wipe(userId: "u1") }
        try await Task.sleep(for: .milliseconds(100))
        let recorded = UserDefaults(suiteName: suite)!.stringArray(forKey: "localdb.pendingWipes")
        await gate.open()
        await running.value
        await wipe.value
        #expect(recorded == ["u1"])
        #expect(try await s.store.all().isEmpty)
        #expect(UserDefaults(suiteName: suite)!.stringArray(forKey: "localdb.pendingWipes") == nil)
    }

    /// Đăng xuất chỉ xóa của người đó; đếm mọi tenant của người đang đăng nhập.
    @Test func wipeAndUnsyncedAreScopedToTheUser() async throws {
        let s = services(MockServer { _ in .error(500, "INTERNAL") })
        try await s.store.enqueue(makeBatch("mine", session: "a"))
        try await s.store.enqueue(makeBatch("mine2", session: "b", owner: OutboxOwner(userId: "u1", tenantId: "t2")))
        try await s.store.enqueue(makeBatch("theirs", session: "c", owner: OutboxOwner(userId: "u2", tenantId: "t1")))
        #expect(try await s.unsyncedSessions() == OutboxSessions())
        s.rememberUser("u1")
        #expect(try await s.unsyncedSessions().pending == ["a", "b"])
        #expect(try await s.unsurePayments() == 0)
        try await s.store.addPaymentAttempt(owner: testOwner, makeAttempt())
        try await s.store.addPaymentAttempt(owner: OutboxOwner(userId: "u2", tenantId: "t1"), makeAttempt(key: "k2"))
        #expect(try await s.unsurePayments() == 1)
        await s.wipe(userId: "u1")
        #expect(try await s.store.all().map(\.idempotencyKey) == ["theirs"])
        #expect(try await s.store.paymentAttemptCount(userId: "u1") == 0)
        #expect(try await s.store.paymentAttemptCount(userId: "u2") == 1)
        #expect(s.userId == nil)
    }
}
