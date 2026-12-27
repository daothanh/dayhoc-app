import Foundation
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

private func freePlan(trial: Bool = true, classes: Int = 3, students: Int = 20) -> PlanUsageDTO {
    PlanUsageDTO(
        plan: PlanDTO(trialAvailable: trial),
        limits: PlanLimitsDTO(maxActiveClasses: 3, maxActiveStudents: 20),
        usage: PlanCountsDTO(activeClasses: classes, activeStudents: students)
    )
}

private func trialPlan(_ daysLeft: Int = 14) -> PlanUsageDTO {
    PlanUsageDTO(
        plan: PlanDTO(code: "pro", status: "trialing", currentPeriodEnd: "2027-01-05T07:15:00Z", daysLeft: daysLeft),
        usage: PlanCountsDTO(activeClasses: 5, activeStudents: 23)
    )
}

private func expiredPlan() -> PlanUsageDTO {
    PlanUsageDTO(
        plan: PlanDTO(code: "free", status: "expired", currentPeriodEnd: "2026-12-30T07:15:00Z", daysLeft: 0),
        limits: PlanLimitsDTO(maxActiveClasses: 3, maxActiveStudents: 20),
        usage: PlanCountsDTO(activeClasses: 5, activeStudents: 23),
        readOnly: PlanReadOnlyDTO(classCount: 2)
    )
}

/// Như server: bật thử một lần; `lost` = lệnh đã vào mà mất phản hồi.
@MainActor
final class FakePlanAPI: PlanService {
    var usageValue = freePlan()
    var usageError: APIError?
    var usageGate: AsyncGate?
    var trialErrors: [APIError] = []
    var lost = false
    private(set) var trialKeys: [String] = []
    private(set) var usageCalls = 0
    private(set) var granted = 0
    private var grantedKey: String?
    var beforeTrial: () async -> Void = {}

    func usage() async throws -> PlanUsageDTO {
        usageCalls += 1
        let value = usageValue
        await usageGate?.wait()
        if let usageError { throw usageError }
        return value
    }

    func startTrial(key: String) async throws -> PlanUsageDTO {
        trialKeys.append(key)
        await beforeTrial()
        if !trialErrors.isEmpty { throw trialErrors.removeFirst() }
        if key != grantedKey {
            if usageValue.plan.code == "pro" { throw apiError(409, "CONFLICT_STALE") }
            if !usageValue.plan.trialAvailable { throw apiError(422, "TRIAL_ALREADY_USED") }
            grantedKey = key
            granted += 1
            usageValue = trialPlan()
        }
        if lost {
            lost = false
            throw APIError(kind: .timeout)
        }
        return usageValue
    }
}

/// Cùng ca kiểm thử với `PlanRulesTest` bên Android.
struct PlanRulesTests {
    @Test func everyStatusFollowsServerAndEndsAtInTenantZone() {
        let free = planView(freePlan(classes: 2, students: 14))
        #expect(free.kind == .free)
        #expect(free.canTry)
        #expect(!planView(freePlan(trial: false)).canTry)
        let trial = planView(trialPlan(9))
        #expect(trial.kind == .trial)
        #expect(trial.endsAt.map { formatTime($0, vn) } == "14:15")
        #expect(trial.endsAt.map { planDay($0, vn) } == "05/01/2027")
        #expect(planView(trialPlan()).endsAt.map { formatTime($0, TimeZone(identifier: "America/New_York")!) } == "02:15")
        #expect(planView(PlanUsageDTO(plan: PlanDTO(code: "pro", status: "active"))).kind == .pro)
        let expired = planView(expiredPlan())
        #expect(expired.kind == .expired)
        #expect(expired.readOnlyClasses == 2)
    }

    @Test func soonCountsFromServerDaysAndExpiredIsNotSoon() {
        #expect(!planView(trialPlan(8)).soon)
        #expect(planView(trialPlan(7)).soon)
        #expect(planView(trialPlan(0)).soon)
        #expect(!planView(expiredPlan()).soon)
    }

    @Test func oddOrMissingFieldsDoNotCrash() throws {
        #expect(planView(PlanUsageDTO(plan: PlanDTO(code: "pro", status: "paused", currentPeriodEnd: "hôm nào đó"))).kind == .pro)
        #expect(planView(PlanUsageDTO(plan: PlanDTO(code: "pro", status: "paused", currentPeriodEnd: "hôm nào đó"))).endsAt == nil)
        #expect(planView(PlanUsageDTO(plan: PlanDTO(code: "vip", status: "???"))).kind == .free)
        #expect(try JSONDecoder().decode(PlanUsageDTO.self, from: Data(#"{"plan":{}}"#.utf8)) == PlanUsageDTO(plan: PlanDTO()))
    }
}

/// Cùng ca kiểm thử với `PlanClientTest` bên Android.
@MainActor
final class PlanClientTests {
    private func client(_ api: FakePlanAPI, onPro: @escaping () -> Void = {}) -> PlanClient {
        PlanClient(api: api, onPro: onPro, sleep: { _ in })
    }

    @Test func startTrialSucceedsAndCallsOnPro() async {
        let api = FakePlanAPI()
        var pro = 0
        let client = client(api) { pro += 1 }
        #expect(await client.startTrial() == .active(trialPlan()))
        #expect(pro == 1)
    }

    @Test func lostResponseRetriesWithSameKeyAndGrantsOnce() async {
        let api = FakePlanAPI()
        api.lost = true
        let client = client(api)
        #expect(await client.startTrial() == .failed(.unsure))
        #expect(client.unsure)
        #expect(await client.startTrial() == .active(trialPlan()))
        #expect(Set(api.trialKeys).count == 1)
        #expect(api.granted == 1)
        #expect(!client.unsure)
    }

    @Test func unsentIsOfflineButPartialIsUnsure() async {
        let api = FakePlanAPI()
        api.trialErrors.append(neverSent)
        let client = client(api)
        #expect(await client.startTrial() == .failed(.offline))
        #expect(!client.unsure)
        api.trialErrors.append(lostReply)
        api.trialErrors.append(neverSent)
        #expect(await client.startTrial() == .failed(.unsure))
    }

    @Test func inProgressRetriesUpToThreeTimes() async {
        let api = FakePlanAPI()
        for _ in 0..<4 { api.trialErrors.append(apiError(409, "IDEMPOTENCY_IN_PROGRESS")) }
        var waited = 0
        let client = client(api)
        #expect(await client.startTrial { waited += 1 } == .failed(.unsure))
        #expect(api.trialKeys.count == 4)
        #expect(Set(api.trialKeys).count == 1)
        #expect(waited == 3)
        api.trialErrors.append(apiError(409, "IDEMPOTENCY_IN_PROGRESS"))
        #expect(await client.startTrial() == .active(trialPlan()))
    }

    @Test func inProgressThenOfflineIsUnsureAndKeepsKey() async {
        let api = FakePlanAPI()
        api.trialErrors.append(apiError(409, "IDEMPOTENCY_IN_PROGRESS"))
        api.trialErrors.append(neverSent)
        let client = client(api)
        #expect(await client.startTrial() == .failed(.unsure))
        #expect(client.unsure)
        #expect(await client.startTrial() == .active(trialPlan()))
        #expect(Set(api.trialKeys).count == 1)
        #expect(api.granted == 1)
    }

    @Test func otherMachineTrialReloadsPackage() async {
        let api = FakePlanAPI()
        api.usageValue = trialPlan()
        var pro = 0
        let client = client(api) { pro += 1 }
        #expect(await client.startTrial() == .active(trialPlan()))
        #expect(pro == 1)
        api.usageValue = freePlan()
        api.trialErrors.append(apiError(409, "CONFLICT_STALE"))
        #expect(await client.startTrial() == .stale(freePlan()))
        api.trialErrors.append(apiError(409, "CONFLICT_STALE"))
        api.usageError = APIError(kind: .offline)
        #expect(await client.startTrial() == .stale(nil))
        #expect(pro == 1)
    }

    @Test func alreadyUsedRateLimitedAndForbidden() async {
        let api = FakePlanAPI()
        api.usageValue = freePlan(trial: false)
        let client = client(api)
        #expect(await client.startTrial() == .used(freePlan(trial: false)))
        api.trialErrors.append(apiError(429, "RATE_LIMITED"))
        #expect(await client.startTrial() == .failed(.rateLimited))
        api.trialErrors.append(apiError(403, "FORBIDDEN"))
        #expect(await client.startTrial() == .failed(.failed))
        #expect(!client.unsure)
    }
}

/// Cùng ca kiểm thử với `PlanViewModelTest` bên Android.
@MainActor
final class PlanModelTests {
    private func model(_ api: FakePlanAPI) -> PlanModel {
        PlanModel(client: PlanClient(api: api, sleep: { _ in }), timeZone: vn)
    }

    @Test func loadDropsOldNumbersOnErrorAndCanRetry() async {
        let api = FakePlanAPI()
        let model = model(api)
        await model.refresh()
        #expect(model.plan?.kind == .free)
        api.usageError = APIError(kind: .offline)
        await model.refresh()
        #expect(model.plan == nil)
        #expect(model.error == .offline)
        api.usageError = apiError(500, "INTERNAL")
        await model.refresh()
        #expect(model.error == .other)
        api.usageError = nil
        await model.refresh()
        #expect(model.error == nil)
        #expect(model.plan?.classes == 3)
    }

    @Test func doubleTapStartTrialRunsOnceAndShowsServerDays() async {
        let api = FakePlanAPI()
        let model = model(api)
        await model.refresh()
        let gate = AsyncGate()
        api.beforeTrial = { await gate.wait() }
        let first = Task { await model.startTrial() }
        while !model.starting { await Task.yield() }
        await model.startTrial()
        await gate.open()
        await first.value
        #expect(api.trialKeys.count == 1)
        #expect(model.plan?.kind == .trial)
        #expect(model.started == 14)
        model.startedShown()
        #expect(model.started == nil)
    }

    @Test func lostTrialKeepsKeyAndRetriesOnce() async {
        let api = FakePlanAPI()
        let model = model(api)
        await model.refresh()
        api.lost = true
        await model.startTrial()
        #expect(model.problem == .unsure)
        #expect(!model.starting)
        await model.startTrial()
        #expect(model.problem == nil)
        #expect(api.granted == 1)
        #expect(Set(api.trialKeys).count == 1)
    }

    @Test func otherMachineUsedAndStaleReloadFails() async {
        let api = FakePlanAPI()
        let m = model(api)
        await m.refresh()
        api.usageValue = trialPlan(13)
        await m.startTrial()
        #expect(m.plan?.kind == .trial)

        api.usageValue = freePlan()
        let used = model(api)
        await used.refresh()
        api.usageValue = freePlan(trial: false)
        await used.startTrial()
        #expect(used.plan?.canTry == false)
        #expect(used.problem == nil)

        api.usageValue = freePlan()
        let stale = model(api)
        await stale.refresh()
        api.trialErrors.append(apiError(409, "CONFLICT_STALE"))
        api.usageError = APIError(kind: .offline)
        await stale.startTrial()
        #expect(stale.error == .offline)
    }

    /// Bật thử lúc bản tải trước chưa về, server báo gói đã đổi: vẫn tải lại được, không kẹt ở khung chờ.
    @Test func staleTrialDuringSlowLoadStillReloads() async {
        let api = FakePlanAPI()
        let model = model(api)
        await model.refresh()
        let gate = AsyncGate()
        api.usageGate = gate
        let slow = Task { await model.refresh() }
        while api.usageCalls < 2 { await Task.yield() }
        api.usageGate = nil
        api.trialErrors.append(apiError(409, "CONFLICT_STALE"))
        api.usageError = APIError(kind: .offline)
        await model.startTrial()
        #expect(model.error == .offline)
        #expect(!model.refreshing)
        await gate.open()
        await slow.value
    }

    @Test func refreshDuringTrialIsSkippedThenLoadsTrial() async {
        let api = FakePlanAPI()
        let gate = AsyncGate()
        api.beforeTrial = { await gate.wait() }
        let model = model(api)
        await model.refresh()
        let calls = api.usageCalls
        let trial = Task { await model.startTrial() }
        while !model.starting { await Task.yield() }
        await model.refresh()
        #expect(api.usageCalls == calls)
        await gate.open()
        await trial.value
        #expect(model.plan?.kind == .trial)
        await model.refresh()
        #expect(api.usageCalls == calls + 1)
    }

    @Test func lateLoadDoesNotOverwriteNewerChoice() async {
        let api = FakePlanAPI()
        let model = model(api)
        await model.refresh()
        let gate = AsyncGate()
        api.usageGate = gate
        let slow = Task { await model.refresh() }
        while api.usageCalls < 2 { await Task.yield() }
        await model.startTrial()
        #expect(model.plan?.kind == .trial)
        await gate.open()
        await slow.value
        #expect(model.plan?.kind == .trial)
    }
}
