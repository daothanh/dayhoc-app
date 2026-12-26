import Foundation
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

private func row(_ n: Int) -> PendingClaimDTO {
    PendingClaimDTO(id: "c\(n)", invoiceId: "i\(n)", amount: 100_000 * n, createdAt: "2026-12-05T01:05:00Z", periodMonth: "2026-10-01", studentName: "Học viên \(n)")
}

/// Mới trước như server: c[n]…c1.
private func rows(_ n: Int) -> [PendingClaimDTO] { (1...n).reversed().map(row) }

/// T11: mục "Phụ huynh báo đã chuyển", cùng ca với `PendingClaimRulesTest` bên Android.
struct PendingClaimRulesTests {
    @Test func claimedAtInTenantZoneAddsYearWhenNotThisYear() {
        #expect(claimedAt("2026-12-05T01:05:00Z", today: "2026-12-07", vn) == "08:05 05/12")
        #expect(claimedAt("2026-12-05T01:05:00Z", today: "2027-01-02", vn) == "08:05 05/12/2026")
        // 23:30 31/12 UTC = 06:30 01/01 giờ Việt Nam.
        #expect(claimedAt("2026-12-31T23:30:00Z", today: "2027-01-02", vn) == "06:30 01/01")
        #expect(claimedAt("sai", today: "2027-01-02", vn) == nil)
    }

    @Test func collapsesBeyondThree() {
        #expect(visibleClaims(rows(3), expanded: false).count == 3)
        #expect(visibleClaims(rows(5), expanded: false).map(\.id) == ["c5", "c4", "c3"])
        #expect(visibleClaims(rows(5), expanded: true).count == 5)
    }
}

/// Cùng ca với `PendingClaimsViewModelTest` bên Android.
@MainActor
struct PendingClaimsModelTests {
    private let source = FakeTransferClaims()

    private func open() async -> PendingClaimsModel {
        let m = PendingClaimsModel(source: source)
        await m.refresh()
        return m
    }

    private func ids(_ m: PendingClaimsModel) -> [String]? { m.items?.map(\.id) }

    @Test func noneThenTwoOldestFirst() async {
        #expect(ids(await open()) == [])
        source.pending = rows(2)
        #expect(ids(await open()) == ["c1", "c2"])
    }

    @Test func loadsEveryPage() async {
        source.pending = rows(101)
        let m = await open()
        #expect(source.pendingPages == [1, 2])
        #expect(ids(m) == (1...101).map { "c\($0)" })
    }

    @Test func listChangedBetweenPagesReloadsOnceOnly() async {
        source.pending = rows(101)
        // Báo thêm lúc đang tải: trang 2 trùng một dòng và thiếu dòng mới nhất.
        source.afterPage = { [source] in if source.pendingPages.count == 1 { source.pending = rows(102) } }
        #expect(ids(await open()) == (1...102).map { "c\($0)" })
        #expect(source.pendingPages == [1, 2, 1, 2])

        // Đổi liên tục thì dừng ở lần hai.
        source.pendingPages = []
        source.afterPage = { [source] in source.pending = rows(source.pending.count + 1) }
        _ = await open()
        #expect(source.pendingPages == [1, 2, 1, 2])
    }

    @Test func firstFailureShowsInSectionAndRetries() async {
        source.fail = APIError(kind: .offline)
        let m = await open()
        #expect(m.failed)
        source.fail = nil
        source.pending = rows(1)
        await m.refresh()
        #expect(!m.failed)
        #expect(ids(m) == ["c1"])
    }

    @Test func refreshFailureKeepsListAndTellsOnce() async {
        source.pending = rows(2)
        let m = await open()
        source.fail = APIError(kind: .timeout)
        await m.refresh()
        #expect(m.items?.count == 2)
        #expect(!m.failed)
        #expect(m.refreshError)
        m.refreshErrorShown()
        #expect(!m.refreshError)
    }

    @Test func lateOldLoadDoesNotOverwriteNewer() async {
        source.pending = rows(2)
        let m = await open()
        let gate = FeesGate()
        source.gate = gate
        async let old: Void = m.refresh()
        for _ in 0..<2_000 where gate.waiting == 0 { try? await Task.sleep(for: .milliseconds(5)) }
        source.gate = nil
        source.pending = rows(1)
        await m.refresh()
        gate.release()
        await old
        #expect(ids(m) == ["c1"])
    }
}
