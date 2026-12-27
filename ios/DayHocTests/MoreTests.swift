import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `MoreTest` bên Android.
@MainActor
final class MoreTests {
    private let zone = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
    private var calls = 0
    private var reply: () async throws -> PlanDTO = { PlanDTO() }
    private var payouts: () async throws -> [PayoutAccountDTO] = { [] }
    private var banks: () async throws -> [BankDTO] = { [BankDTO(bin: "970436", shortName: "Vietcombank")] }
    private let settings = FakeSettingsService()

    private func model() -> MoreModel {
        MoreModel(
            timeZone: zone, loadPayouts: { [unowned self] in try await payouts() }, loadBanks: { [unowned self] in try await banks() },
            settings: settings
        ) { [unowned self] in
            calls += 1
            return PlanUsageDTO(plan: try await reply())
        }
    }

    @Test func loadErrorIsShownAndCanRetry() async {
        reply = { throw APIError(kind: .offline) }
        let m = model()
        #expect(m.plan == nil && !m.failed)
        await m.refresh()
        #expect(m.failed)
        #expect(m.payout == .missing)
        reply = { PlanDTO() }
        await m.refresh()
        #expect(!m.failed)
        #expect(m.plan?.kind == .free)
    }

    @Test func loadsOnceAtATimeAndKeepsPlanWhenReloadFails() async {
        let gate = AsyncGate()
        reply = {
            await gate.wait()
            return PlanDTO(code: "pro", status: "active")
        }
        let m = model()
        let first = Task { await m.refresh() }
        while calls == 0 { await Task.yield() }
        await m.refresh()
        #expect(calls == 1)
        #expect(m.plan == nil)
        await gate.open()
        await first.value
        reply = { throw apiError(500, "X") }
        await m.refresh()
        #expect(m.plan?.kind == .pro)
        #expect(!m.failed)
    }

    @Test func payoutRowShowsPrimaryMissingFailedOrUnknownBank() async {
        let m = model()
        #expect(m.payout == .loading)
        payouts = { [PayoutAccountDTO(id: "a", bankBin: "970436", accountNoMasked: "******6789", accountName: "LAN", isPrimary: true)] }
        await m.refresh()
        #expect(m.payout == .primary(bank: "Vietcombank", bin: "970436", last4: "6789"))
        banks = { throw APIError(kind: .offline) }
        await m.refresh()
        #expect(m.payout == .primary(bank: nil, bin: "970436", last4: "6789"))
        payouts = { throw APIError(kind: .offline) }
        await m.refresh()
        #expect(m.payout == .failed)
        payouts = { [] }
        await m.refresh()
        #expect(m.payout == .missing)
    }

    @Test func latePayoutLoadDoesNotOverwriteNewerOne() async {
        let gate = AsyncGate()
        payouts = {
            await gate.wait()
            return [PayoutAccountDTO(id: "a", bankBin: "970436", accountNoMasked: "******6789", accountName: "LAN", isPrimary: true)]
        }
        let m = model()
        let first = Task { await m.refresh() }
        await runPending()
        payouts = { [] }
        await m.refresh()
        await gate.open()
        await first.value
        #expect(m.payout == .missing)
    }

    /// Rời tab rồi quay lại ngay (`.task` cũ bị hủy, lần mới gặp lần cũ đang tải): vẫn có gói.
    @Test func leavingTheTabMidwayDoesNotLoseTheLoad() async {
        let gate = AsyncGate()
        reply = {
            await gate.wait()
            try Task.checkCancellation()
            return PlanDTO()
        }
        let m = model()
        let first = Task { await m.refresh() }
        while calls == 0 { await Task.yield() }
        first.cancel()
        await m.refresh()
        await gate.open()
        await first.value
        #expect(m.plan?.kind == .free)
    }

    /// Cùng ca với `dong nhac no va gio yen lang, loi thi bo phu de` bên Android.
    @Test func dunningAndQuietRowsLoadAndFailWithoutSubtitle() async {
        let m = model()
        await m.refresh()
        #expect(m.dunning == .loaded(settings.dunning))
        #expect(m.quiet == .loaded(settings.quiet))
        settings.quiet = QuietHoursDTO(start: "9h", end: "07:00")
        await m.refresh()
        #expect(m.quiet == .failed)
        settings.error = APIError(kind: .offline)
        await m.refresh()
        #expect(m.dunning == .failed)
    }
}
