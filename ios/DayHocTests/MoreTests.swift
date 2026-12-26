import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `MoreTest` bên Android.
@MainActor
final class MoreTests {
    private let zone = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
    private var calls = 0
    private var reply: () async throws -> PlanDTO = { PlanDTO() }

    private func model() -> MoreModel {
        MoreModel(timeZone: zone) { [unowned self] in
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
}
