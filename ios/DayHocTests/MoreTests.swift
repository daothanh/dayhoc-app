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
    private let tax = TaxSource()

    private func model() -> MoreModel {
        MoreModel(
            timeZone: zone, loadPayouts: { [unowned self] in try await payouts() }, loadBanks: { [unowned self] in try await banks() },
            settings: settings, compliance: tax
        ) { [unowned self] in
            calls += 1
            return PlanUsageDTO(plan: try await reply())
        }
    }

    @Test func planNameAndExpiryInTenantTimeZone() {
        let end = "2026-12-31T17:30:00Z"
        #expect(planView(PlanDTO(code: "pro", status: "trialing", currentPeriodEnd: end, daysLeft: 6), zone) == PlanView(kind: .trial, until: "01/01/2027", daysLeft: 6))
        #expect(planView(PlanDTO(code: "pro", status: "active", currentPeriodEnd: end, daysLeft: 6), zone) == PlanView(kind: .pro, until: "01/01/2027", daysLeft: 6))
        #expect(planView(PlanDTO(), zone) == PlanView(kind: .free))
        #expect(planView(PlanDTO(code: "free", status: "expired", currentPeriodEnd: end, daysLeft: 0), zone) == PlanView(kind: .free))
    }

    @Test func oddOrMissingFieldsDoNotCrash() throws {
        #expect(planView(PlanDTO(code: "pro", status: "paused", currentPeriodEnd: "hôm nào đó"), zone) == PlanView(kind: .pro))
        #expect(planView(PlanDTO(code: "vip", status: "???"), zone) == PlanView(kind: .free))
        #expect(try JSONDecoder().decode(PlanUsageDTO.self, from: Data(#"{"plan":{}}"#.utf8)).plan == PlanDTO())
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
        #expect(m.plan == PlanView(kind: .pro))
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

    /// Cùng ca với `dong tuan thu theo nguong cao nhat, chua toi hoac loi thi khong co phu de` bên Android.
    @Test func taxRowShowsHighestAlertingThresholdOrNothing() async {
        let m = model()
        func tax() async -> TaxThresholdDTO? {
            await m.refresh()
            return m.tax
        }
        self.tax.book = Self.book(399_999_999)
        #expect(await tax() == nil)
        self.tax.book = Self.book(850_000_000)
        let warning = await tax()
        #expect(warning?.thresholdAmount == 1_000_000_000)
        #expect(warning?.status == "warning")
        self.tax.book = Self.book(512_350_000)
        let exceeded = await tax()
        #expect(exceeded?.thresholdAmount == 500_000_000)
        #expect(exceeded?.status == "exceeded")
        self.tax.error = APIError(kind: .offline)
        #expect(await tax() == nil)
    }

    private static func book(_ total: Int) -> RevenueBookDTO {
        let thresholds = [500_000_000, 1_000_000_000].map { t -> TaxThresholdDTO in
            let warn = t / 10 * 8
            let progress = (Double(total) * 1000 / Double(t)).rounded() / 10
            let status = total >= t ? "exceeded" : (total >= warn ? "warning" : "below")
            return TaxThresholdDTO(thresholdAmount: t, warnAmount: warn, progressPercent: progress, status: status)
        }
        return RevenueBookDTO(year: 2026, cumulativeAmount: total, thresholds: thresholds, alerts: [],
                              entries: RevenueEntryPageDTO(items: [], total: 0, page: 1, totalAmount: total))
    }
}

private final class TaxSource: ComplianceService, @unchecked Sendable {
    var book: RevenueBookDTO?
    var error: APIError?

    func revenueBook(year: Int?, page: Int, pageSize: Int) async throws -> RevenueBookDTO {
        if let error { throw error }
        return book ?? RevenueBookDTO(year: 2026, cumulativeAmount: 0, thresholds: [], alerts: [],
                                      entries: RevenueEntryPageDTO(items: [], total: 0, page: 1, totalAmount: 0))
    }

    func dismissAlert(id: String) async throws {}
    func checklist() async throws -> ChecklistDTO { ChecklistDTO(items: []) }
    func updateItem(itemKey: String, key: String, body: UpdateItemRequest) async throws -> ChecklistDTO { ChecklistDTO(items: []) }
}
