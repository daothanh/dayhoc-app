import Foundation
import os
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh") ?? .gmt
private let a = OutboxOwner(userId: "u1", tenantId: "t1")

/// D2, D3, D4, D6: lưu lịch và danh sách học sinh, Hôm nay và Lịch mở bằng bản lưu.
/// Cùng ca kiểm thử với `OfflineScheduleTest` bên Android.
@MainActor
struct OfflineScheduleTests {
    private let server = OfflineServer()
    private let cache = MemoryJsonCache()
    private let roster = OwnedRoster()
    private let owner = OSAllocatedUnfairLock<OutboxOwner?>(initialState: a)

    /// Thứ Tư 11/11/2026 17:45 giờ VN.
    private let wed = Date(timeIntervalSince1970: 1_794_393_900)
    private var thu: Date { wed + 86_400 }

    private func offline(wait: Duration = .seconds(5), fromCache: Bool = false) -> OfflineSchedule {
        OfflineSchedule(api: server, attendance: server, cache: cache, roster: roster, owner: { [owner] in owner.withLock { $0 } },
                        alreadyWaited: { fromCache }, cacheWait: wait)
    }
    private func today(at: Date? = nil, offline o: OfflineSchedule? = nil) -> TodayModel {
        let at = at ?? wed
        return TodayModel(source: server, now: { at }, timeZone: vn, savedSchedule: o ?? offline())
    }
    private func schedule() -> ScheduleModel {
        let at = wed
        return ScheduleModel(source: server, now: { at }, timeZone: vn, savedSchedule: offline())
    }
    private func save(at: Date? = nil) async {
        cache.setNow(at ?? wed)
        await offline().refresh(now: at ?? wed, vn)
    }
    private func rosterIds() async -> Set<String> { Set(await roster.map.keys.map(\.sessionId)) }

    @Test func luu7NgayTruocToi7NgaySauVaDanhSachHomNayNgayMai() async throws {
        #expect(dayString(wed, vn) == "2026-11-11" && formatTime(wed, vn) == "17:45")
        await save()
        #expect(await server.calls == ["2026-11-04…2026-11-18"])
        // Buổi hủy và buổi xa hơn ngày mai không tải.
        #expect(await server.rosterCalls == ["taught", "now", "tomorrow"])
        let saved = try #require(await offline().load(now: wed))
        #expect(saved.from == "2026-11-04" && saved.to == "2026-11-18")
        #expect(saved.at == wed)
        #expect(saved.sessions.count == 6)
    }

    @Test func banLuuKhongCoSoTien() async {
        let m = today()
        await m.refresh()
        #expect(m.data?.overdue?.totalAmount == 64_000_000)
        await eventually { await roster.map.count == 3 }
        let all = cache.entries.values.map(\.json).joined() + (await roster.map.values.joined())
        #expect(all.contains("Toán 9A"))
        #expect(all.range(of: "amount|debt|fee|overdue|64000000", options: [.regularExpression, .caseInsensitive]) == nil)
    }

    @Test func moiLanLamMoiDeuTaiLaiDanhSach() async {
        await save()
        await save(at: wed + 1)
        #expect(await server.rosterCalls == ["taught", "now", "tomorrow", "taught", "now", "tomorrow"])
    }

    @Test func taiTruocChamKhongChanHomNay() async {
        let gate = AsyncGate()
        await server.setRosterGate(gate)
        let m = today()
        await m.refresh()
        #expect(!m.syncing)
        #expect(m.data?.sessions.count == 3)
        await gate.open()
    }

    @Test func dongBoXongKhiLuotTruocConTreoThiTaiLaiKetQuaCuKhongHien() async {
        let (t, s) = (today(), schedule())
        let gate = AsyncGate()
        await server.setGate(gate)
        async let oldToday: Void = t.refresh()
        async let oldSchedule: Void = s.refresh()
        try? await Task.sleep(for: .milliseconds(100))

        await server.setGate(nil)
        await server.markTaught("now")
        await t.refresh()
        await s.refresh()
        await gate.open()
        _ = await (oldToday, oldSchedule)
        #expect(t.data?.sessions.first { $0.id == "now" }?.kind == .taught)
        #expect(s.sessions?.first { $0.id == "now" }?.kind == .taught)
        // Danh sách lưu sẵn cũng là bản sau khi điểm danh.
        await eventually { await roster.get(sessionId: "now", owner: a) != nil }
        #expect(await roster.get(sessionId: "now", owner: a)?.contains(#""present""#) == true)
    }

    @Test func motBuoiLoiQuyenThiBoQuaMatMangThiDungBanCuConNguyen() async {
        await server.setForbiddenRoster("taught")
        await save()
        #expect(await rosterIds() == ["now", "tomorrow"])
        await server.setDown(APIError(kind: .offline))
        await save(at: thu)
        #expect(await offline().load(now: thu)?.at == wed)
    }

    @Test func doiChuGiuaLucTaiTruocThiKhongGhiDanhSach() async {
        await server.setOnRoster { [owner] in owner.withLock { $0 = OutboxOwner(userId: "u2", tenantId: "t2") } }
        await save()
        #expect(await roster.map.isEmpty)
    }

    /// Đổi vai trò, đăng xuất khi lịch còn đang tải: không ghi cả lịch.
    @Test func doiChuKhiLichDangTaiThiKhongGhiGi() async {
        let gate = AsyncGate()
        await server.setGate(gate)
        async let saving: Void = save()
        try? await Task.sleep(for: .milliseconds(50))
        owner.withLock { $0 = nil }
        await gate.open()
        await saving
        #expect(cache.entries.isEmpty)
        #expect(await server.rosterCalls.isEmpty)
    }

    @Test func d1_15MatMangMoHomNayBangBanLuuKhongSoNoBuoiThieuDanhSachCanMang() async throws {
        await save()
        await roster.remove(sessionId: "now")
        await server.setDown(APIError(kind: .offline))
        let m = today(at: wed + 60)
        await m.refresh()
        #expect(m.offline && !m.failed && !m.syncing)
        let d = try #require(m.data)
        #expect(dayString(d.date, vn) == "2026-11-11")
        #expect(d.updatedAt == wed)
        #expect(d.overdue == nil)
        #expect(d.setupSteps.isEmpty)
        #expect(Set(d.sessions.map(\.id)) == ["taught", "now", "cancelled"])
        let now = try #require(d.sessions.first { $0.id == "now" })
        #expect(now.enrolled == 18)
        #expect(now.needsNetwork && now.showsNeedsNetwork)
        #expect(d.sessions.first { $0.id == "cancelled" }?.needsNetwork == false)
        let taught = try #require(d.sessions.first { $0.id == "taught" })
        #expect(taught.attended == 2 && taught.total == 3)
    }

    @Test func buoiDaDayThieuDanhSachVanHienDaDiemDanhChiCanMangKhiCham() async {
        await save()
        await roster.remove(sessionId: "taught")
        await server.setDown(APIError(kind: .offline))
        let m = today()
        await m.refresh()
        let taught = m.data?.sessions.first { $0.id == "taught" }
        #expect(taught?.needsNetwork == true)
        #expect(taught?.showsNeedsNetwork == false)
    }

    @Test func d1_28TaiHomTruocHomSauMatMangVanThayVaDiemDanhDuoc() async throws {
        let before = today()
        await before.refresh()
        await eventually { await rosterIds().contains("tomorrow") }
        await server.setDown(APIError(kind: .offline))

        let m = today(at: thu)
        await m.refresh()
        let s = try #require(m.data?.sessions.single)
        #expect(s.id == "tomorrow" && !s.needsNetwork)
        #expect((m.data?.date).map { dayString($0, vn) } == "2026-11-12")

        // Hôm trước server trả `canEdit = false` cho buổi này; tới ngày thì điểm danh được.
        #expect(await roster.get(sessionId: "tomorrow", owner: a)?.contains(#""canEdit":false"#) == true)
        let (outbox, at) = (InMemoryOutbox(), thu)
        let attendance = AttendanceModel(
            sessionId: "tomorrow", service: server, outbox: outbox, roster: roster, device: FixedDevice(),
            engine: AttendanceSyncEngine(api: server, outbox: outbox, roster: roster, record: { _, _, item, _ in item }) { a },
            connectivity: FakeConnectivity(), ownerProvider: { a }, notify: { _ in }, onEnqueued: {}, now: { at }, timeZone: vn
        )
        await attendance.load()
        #expect(attendance.readOnly == nil)
        #expect(attendance.canSave)
    }

    @Test func dangMoQuaNuaDemKhiMatMangThiDoiSangBuoiCuaNgayMoi() async {
        var at = wed
        let m = TodayModel(source: server, now: { at }, timeZone: vn, savedSchedule: offline())
        await m.refresh()
        await eventually { await roster.map.count == 3 }
        await server.setDown(APIError(kind: .offline))
        at = thu
        await m.refresh()
        #expect(m.data?.sessions.map(\.id) == ["tomorrow"])
    }

    @Test func dangCoDuLieuThiMatMangBoSoNoCoMangLaiThiSoMoiThay() async {
        let m = today()
        await m.refresh()
        #expect(m.data?.overdue?.totalAmount == 64_000_000)
        await eventually { await roster.map.count == 3 }
        await server.setDown(APIError(kind: .offline))
        await m.refresh()
        #expect(m.usingSaved)
        #expect(m.data != nil && m.data?.overdue == nil)
        #expect(m.data?.sessions.contains { $0.needsNetwork } == false)

        await server.setDown(nil)
        await m.refresh()
        #expect(!m.usingSaved)
        #expect(m.data?.overdue?.totalAmount == 64_000_000)
    }

    @Test func serverLoiThiBaoChuaLamMoiDuocKhongNoiLaNgoaiTuyen() async {
        await save()
        await server.setDown(httpError(503, ""))
        let m = today()
        await m.refresh()
        #expect(m.stale && !m.offline)
        #expect(m.data?.sessions.count == 3)
    }

    /// Bị từ chối quyền thì không dùng bản lưu (AC: chỉ lỗi mạng, hết giờ, server lỗi).
    @Test(arguments: [401, 403, 404]) func bitTuChoiThiKhongDungBanLuu(status: Int) async {
        await save()
        await server.setDown(httpError(status, "X"))
        let (m, s) = (today(), schedule())
        await m.refresh()
        await s.refresh()
        #expect(m.failed && m.data == nil && !m.nothingSaved)
        #expect(s.failed && s.sessions == nil && !s.nothingSaved)
    }

    @Test func serverImLangThiHienBanLuuXongThiTuAn() async {
        #expect(offline().wait == .seconds(5))
        #expect(offline(fromCache: true).wait == .milliseconds(500))
        await save()
        let gate = AsyncGate()
        await server.setGate(gate)
        let m = today(offline: offline(wait: .milliseconds(200)))
        async let loading: Void = m.refresh()
        try? await Task.sleep(for: .milliseconds(20))
        #expect(m.data == nil)
        await eventually { m.data != nil }
        #expect(m.stale && m.refreshing && !m.loading)
        await gate.open()
        await loading
        #expect(!m.usingSaved && !m.syncing)
        #expect(m.data?.unread == 3)
    }

    @Test func chuaLuuGiThiNoiCanMangLoiKhacThiBaoLoiThuong() async {
        await server.setDown(APIError(kind: .offline))
        let m = today()
        await m.refresh()
        #expect(m.failed && m.nothingSaved)
        await server.setDown(httpError(403, "FORBIDDEN"))
        await m.refresh()
        #expect(m.failed && !m.nothingSaved)
    }

    @Test(arguments: [OutboxOwner(userId: "u2", tenantId: "t1"), OutboxOwner(userId: "u1", tenantId: "t2"), nil])
    func d1_16NguoiKhacHoacTenantKhacKhongThay(other: OutboxOwner?) async {
        await save()
        await server.setDown(APIError(kind: .offline))
        owner.withLock { $0 = other }
        #expect(await offline().load(now: wed) == nil)
        let m = today()
        await m.refresh()
        #expect(m.data == nil)
    }

    @Test func banLuuQua7NgayThiNhuChuaLuuGiChoHomNay() async {
        await save()
        await server.setDown(APIError(kind: .offline))
        let m = today(at: wed + 8 * 86_400)
        await m.refresh()
        #expect(m.nothingSaved)
    }

    @Test func lichMatMangHienBanLuuNgoaiKhoangThiBietLaCanMang() async {
        await save()
        await server.setDown(APIError(kind: .offline))
        let s = schedule()
        await s.refresh()
        #expect(s.offline)
        #expect(s.updatedAt == wed)
        #expect(s.sessions?.map(\.id) == ["taught", "now", "cancelled", "tomorrow"])
        #expect(s.savedDays?.contains("2026-11-15") == true)

        s.shiftWeek(1)
        #expect(s.offline, "banner không nháy khi đổi tuần")
        await s.idle()
        #expect(s.sessions?.map(\.id) == ["next"])
        #expect(s.sessions?.first?.needsNetwork == true)
        #expect(s.savedDays?.contains("2026-11-18") == true)
        #expect(s.savedDays?.contains("2026-11-19") == false)

        await server.setDown(nil)
        await s.refresh()
        #expect(!s.usingSaved)
        #expect(s.savedDays == nil)
    }

    @Test func lichDangCoCaTuanThiMatMangVanGiuCaTuan() async {
        let s = schedule()
        await s.refresh()
        let full = s.sessions?.map(\.id)
        await server.setDown(APIError(kind: .timeout))
        await s.refresh()
        #expect(s.stale)
        #expect(s.savedDays == nil)
        #expect(full?.count == 4 && s.sessions?.map(\.id) == full)
    }

    @Test func lichChuaLuuGi() async {
        await server.setDown(APIError(kind: .offline))
        let s = schedule()
        await s.refresh()
        #expect(s.failed && s.nothingSaved)
    }

    @Test func gioCapNhatKemNgayKhiKhacHomNay() {
        #expect(formatUpdatedAt(wed, now: wed + 60, vn) == "17:45")
        #expect(formatUpdatedAt(wed, now: thu, vn) == "17:45, 11/11")
    }
}
