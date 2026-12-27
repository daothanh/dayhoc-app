import Foundation
import os
import Testing
@testable import DayHoc

private let teacherJSON = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"}"#
private let parentJSON = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"#
private func list(_ items: String..., last: String? = nil) -> Stub {
    Stub(json: #"{"items":[\#(items.joined(separator: ","))]\#(last.map { #","lastMembershipId":"\#($0)""# } ?? "")}"#)
}
private let offlineStub = Stub(failure: URLError(.notConnectedToInternet))

/// D1: vào app bằng vai trò lưu trên máy. Cùng ca kiểm thử với `MembershipCacheTest` bên Android.
@MainActor
struct MembershipCacheTests {
    private let tokens = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))
    private let defaults = UserDefaults(suiteName: UUID().uuidString)!
    private let cache = MemoryJsonCache()
    private let respond = OSAllocatedUnfairLock<@Sendable () -> Stub>(initialState: { list(teacherJSON, parentJSON, last: "m1") })
    private let server: MockServer

    init() {
        server = MockServer { [respond] request in
            request.url?.path.hasSuffix("active-membership") == true ? .noContent : respond.withLock { $0 }()
        }
    }

    private func reply(_ f: @escaping @Sendable () -> Stub) { respond.withLock { $0 = f } }
    private var loads: Int { server.requests(to: "me/memberships").count }
    private func newStore(wait: Duration = .seconds(5)) -> MembershipStore {
        MembershipStore(api: server.makeClient(tokenStore: tokens), defaults: defaults, cache: cache, wait: wait)
    }

    /// Đã vào app lúc có mạng, đang ở vai trò Phụ huynh (`m2`); trả store của lần mở app sau.
    private func seeded(wait: Duration = .seconds(5)) async throws -> MembershipStore {
        let first = newStore()
        try await first.open()
        first.select(try #require(first.items.last))
        return newStore(wait: wait)
    }

    /// Server trả lời khi mở khóa; mỗi lời gọi chặn một luồng của `MockServer`, không chặn test.
    private func late(_ stub: Stub) -> DispatchSemaphore {
        let go = DispatchSemaphore(value: 0)
        reply {
            _ = go.wait(timeout: .now() + 10)
            go.signal()
            return stub
        }
        return go
    }

    @Test(arguments: [URLError.Code.notConnectedToInternet, .timedOut, nil])
    func matMangHoacServerLoiThiVaoDungVaiTroDungGanNhat(code: URLError.Code?) async throws {
        let store = try await seeded()
        reply { code.map { Stub(failure: URLError($0)) } ?? .error(503, "UNAVAILABLE") }
        try await store.open()
        #expect(store.active?.id == "m2")
        #expect(store.stale && store.loaded)
        #expect(store.items.map(\.id) == ["m1", "m2"])
        #expect(store.items.first?.tenantId == "t1")
    }

    @Test(arguments: [(401, "UNAUTHENTICATED"), (403, "FORBIDDEN"), (404, "NOT_FOUND")])
    func biTuChoiThiKhongDungBanLuu(status: Int, code: String) async throws {
        let store = try await seeded()
        reply { .error(status, code) }
        await #expect(throws: APIError.self) { try await store.open() }
        #expect(!store.loaded && !store.stale && store.items.isEmpty)
        #expect((tokens.load() == nil) == (status == 401), "chỉ 401 mới hết phiên")
    }

    @Test func chuaCoBanLuuThiBaoLoi() async {
        reply { offlineStub }
        await #expect { try await newStore().open() } throws: { ($0 as? APIError)?.kind == .offline }
    }

    @Test func banLuuHongThiNhuChuaCo() async {
        await cache.cache(kind: "memberships", userId: "u1", tenantId: "", json: "{hỏng")
        reply { offlineStub }
        await #expect { try await newStore().open() } throws: { ($0 as? APIError)?.kind == .offline }
    }

    @Test func serverImLangThiVaoBanMoiVeSauTuThay() async throws {
        #expect(APIError.cacheWait == .seconds(5))
        let store = try await seeded(wait: .milliseconds(150))
        let go = late(list(teacherJSON, last: "m1"))
        try await store.open()
        #expect(store.stale && store.active?.id == "m2")
        go.signal()
        await eventually { !store.stale }
        #expect(store.items.map(\.id) == ["m1"] && store.active?.id == "m1")
        #expect(store.removed?.id == "m2")
        #expect(store.refreshes == 1)
    }

    @Test func serverImLangRoiTra401ThiBaoHetPhien() async throws {
        let store = try await seeded(wait: .milliseconds(150))
        let go = late(.error(401, "UNAUTHENTICATED"))
        try await store.open()
        #expect(tokens.load() != nil)
        go.signal()
        await eventually { tokens.load() == nil }
        #expect(tokens.load() == nil)
    }

    @Test func chuaCoBanLuuThiChoMangKhongCatSom() async throws {
        let store = newStore(wait: .milliseconds(50))
        let go = late(list(teacherJSON))
        async let opening: Void = store.open()
        try await Task.sleep(for: .milliseconds(300))
        #expect(!store.loaded)
        go.signal()
        try await opening
        #expect(store.loaded && !store.stale)
    }

    @Test func coMangLaiThiTaiNgayVaiTroBiGoThiBaoHetThiThoiTai() async throws {
        let store = try await seeded()
        reply { offlineStub }
        try await store.open()
        let (online, send) = AsyncStream.makeStream(of: Bool.self)
        let keeping = Task { await store.keepFresh(online: online, every: .milliseconds(200)) }
        defer { keeping.cancel() }
        send.yield(false)
        let before = loads
        await eventually { loads > before }
        #expect(store.stale)

        reply { list(teacherJSON) }
        send.yield(true)
        await eventually { !store.stale }
        #expect(store.active?.id == "m1" && store.removed?.id == "m2")
        let done = loads
        try await Task.sleep(for: .milliseconds(600))
        #expect(loads == done)
        // Bản lưu cũng đã thay: mất mạng lần nữa không thấy vai trò cũ.
        reply { offlineStub }
        let next = newStore()
        try await next.open()
        #expect(next.items.map(\.id) == ["m1"])
    }

    @Test func serverHetLoiThiTuThayDuMangKhongDoi() async throws {
        let store = try await seeded()
        reply { .error(503, "UNAVAILABLE") }
        try await store.open()
        let (online, send) = AsyncStream.makeStream(of: Bool.self)
        let keeping = Task { await store.keepFresh(online: online, every: .milliseconds(100)) }
        defer { keeping.cancel() }
        let before = loads
        send.yield(true)
        await eventually { loads > before }
        reply { list(teacherJSON, parentJSON) }
        await eventually { !store.stale }
        #expect(!store.stale && store.removed == nil)
    }

    @Test func nguoiKhacDangNhapKhongThayVaiTroCuaNguoiTruoc() async throws {
        _ = try await seeded()
        cache.setUser("u2")
        reply { offlineStub }
        await #expect { try await newStore().open() } throws: { ($0 as? APIError)?.kind == .offline }
        reply { list(parentJSON) }
        try await newStore().open()
        #expect(cache.entries.keys.map(\.userId) == ["u2"])
    }

    @Test func dangXuatGiuaLucTaiThiKetQuaMuonKhongHienLaiVaKhongLuu() async throws {
        let store = newStore()
        let go = late(list(teacherJSON))
        let opening = Task { try await store.open() }
        await eventually { loads == 1 }
        cache.setUser(nil)
        store.clear()
        go.signal()
        try await opening.value
        #expect(!store.loaded && store.items.isEmpty && store.active == nil)
        #expect(cache.entries.isEmpty)
    }

    /// Đăng xuất trong lúc còn chờ mạng: hết hạn chờ cũng không hiện bản lưu của người vừa ra.
    @Test func dangXuatKhiDangChoThiKhongHienBanLuu() async throws {
        let store = try await seeded(wait: .milliseconds(200))
        let go = late(list(teacherJSON))
        defer { go.signal() }
        let opening = Task { try await store.open() }
        try await Task.sleep(for: .milliseconds(50))
        store.clear()
        await #expect(throws: APIError.self) { try await opening.value }
        #expect(!store.loaded && store.items.isEmpty)
    }

    @Test func lanTaiCuVeMuonKhongGhiDeLanTaiSau() async throws {
        let store = newStore()
        let go = late(list(teacherJSON))
        let old = Task { try await store.load() }
        await eventually { loads == 1 }
        reply { list(teacherJSON, parentJSON, last: "m1") }
        try await store.load()
        go.signal()
        try await old.value
        #expect(store.items.count == 2 && store.removed == nil)
        let saved = await cache.cached(kind: "memberships", userId: "u1", tenantId: "")
        #expect(saved?.json.contains("m2") == true)
    }

    @Test func hetVaiTroOTenantNaoThiXoaBanLuuCuaTenantDo() async throws {
        try await newStore().open()
        await cache.cache(kind: "schedule", userId: "u1", tenantId: "t1", json: "{}")
        await cache.cache(kind: "schedule", userId: "u1", tenantId: "t2", json: "{}")
        try await newStore().open()
        #expect(Set(cache.entries.keys.map { "\($0.kind)/\($0.tenantId)" }) == ["memberships/", "schedule/t1"])
        reply { list(parentJSON) }
        try await newStore().open()
        #expect(cache.entries.keys.map(\.kind) == ["memberships"])
    }

    @Test func banMoiThayBanLuuThiBaoTaiLaiMotLanDangXuatThiKhong() async throws {
        let store = try await seeded()
        reply { offlineStub }
        try await store.open()
        #expect(store.refreshes == 0)
        reply { list(teacherJSON, parentJSON) }
        try await store.load()
        try await store.load()
        #expect(store.refreshes == 1)
        reply { offlineStub }
        store.clear()
        try await store.open()
        store.clear()
        #expect(store.refreshes == 1 && !store.stale)
    }
}
