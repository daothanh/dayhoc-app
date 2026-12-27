import Foundation
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

/// PlanClient cho test form (không chạm mạng thật).
@MainActor
func testPlanClient(_ api: FakePlanAPI = FakePlanAPI()) -> PlanClient {
    PlanClient(api: api, sleep: { _ in })
}

/// 402 `PLAN_LIMIT_EXCEEDED` với chi tiết số giới hạn; `attempted` mặc định 1.
func limit402(_ limit: Int, _ current: Int, _ attempted: Int = 1) -> APIError {
    var e = APIError(kind: .http, status: 402, code: "PLAN_LIMIT_EXCEEDED")
    e.body = try! JSONSerialization.data(withJSONObject: ["details": ["limit": limit, "current": current, "attempted": attempted]])
    return e
}

private func freePlan(trial: Bool = true, classes: Int = 3, students: Int = 20) -> PlanUsageDTO {
    PlanUsageDTO(
        plan: PlanDTO(trialAvailable: trial),
        limits: PlanLimitsDTO(maxActiveClasses: 3, maxActiveStudents: 20),
        usage: PlanCountsDTO(activeClasses: classes, activeStudents: students)
    )
}

func trialPlan(_ daysLeft: Int = 14) -> PlanUsageDTO {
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

    @Test func planLimitReads402Details() {
        #expect(planLimit(limit402(3, 3), kind: .class) == PlanLimit(kind: .class, limit: 3, current: 3, over: 1, count: 1))
        // Hết hạn còn 5 lớp: muốn tạo thêm thì lưu trữ 3; sau khi lưu trữ một lớp thì còn 2.
        #expect(planLimit(limit402(3, 5), kind: .class).over == 3)
        #expect(planLimit(limit402(3, 4), kind: .class).over == 2)
        // Còn 3 em chưa lưu, tính cả em đang ở form.
        #expect(planLimit(limit402(20, 20), kind: .student, unsaved: 3) == PlanLimit(kind: .student, limit: 20, current: 20, over: 3, count: 3))
        #expect(planLimit(limit402(20, 19), kind: .student, unsaved: 3).over == 2)
    }

    @Test func limitTextClassDialog() {
        let one = PlanLimit(kind: .class, limit: 3, current: 3, over: 1)
        let t = limitText(one, freePlan())
        #expect(t.title == "Gói Miễn phí mở tối đa 3 lớp")
        #expect(t.body == ["Bạn đang mở 3 lớp, lớp này vượt 1 lớp.", "Dùng thử Pro để mở không giới hạn lớp và học sinh. Lớp bạn vừa nhập sẽ tự lưu."])
        let used = limitText(PlanLimit(kind: .class, limit: 3, current: 5, over: 3), expiredPlan())
        #expect(used.title == "Pro đã hết hạn, chỉ mở được 3 lớp")
        #expect(used.body.first == "Bạn đang có 5 lớp. Muốn tạo lớp mới, cần lưu trữ 3 lớp trước.")
        #expect(used.archive)
        // Chưa kiểm tra được quyền thử: giữ tiêu đề và tình trạng.
        #expect(limitText(one, nil).body == ["Bạn đang mở 3 lớp, lớp này vượt 1 lớp."])
    }

    @Test func limitTextStudentDialogs() {
        #expect(limitText(PlanLimit(kind: .student, limit: 20, current: 20, over: 1), freePlan()).body ==
            ["Bạn đang có 20 em, thêm em này thì vượt 1 em.", "Dùng thử Pro để nhận không giới hạn học sinh. Em này sẽ tự lưu."])
        let many = PlanLimit(kind: .student, limit: 20, current: 20, over: 3, count: 3)
        #expect(limitText(many, freePlan()).body ==
            ["Bạn đang có 20 em, còn 3 em chưa lưu, vượt 3 em.", "Dùng thử Pro để nhận không giới hạn học sinh. 3 em còn lại sẽ tự lưu."])
        #expect(limitText(many, freePlan(trial: false)).body.last ==
            "Muốn thêm, hãy cho ít nhất 3 em tạm nghỉ hoặc nghỉ hẳn trong hồ sơ của em. Em nghỉ hẳn sẽ rời mọi lớp.")
        #expect(limitText(PlanLimit(kind: .returnPreview, limit: 20, current: 20, over: 1), freePlan()).body ==
            ["Bạn đang có 20 em, cho em này học lại thì vượt 1 em.", "Dùng thử Pro để nhận không giới hạn học sinh."])
        #expect(limitText(PlanLimit(kind: .return, limit: 20, current: 20, over: 1), freePlan()).body.last ==
            "Dùng thử Pro để nhận không giới hạn học sinh. Lịch học lại sẽ tự lưu.")
        let file = PlanLimit(kind: .import, limit: 20, current: 14, over: 24, count: 30)
        #expect(limitText(file, freePlan()).body ==
            ["Bạn đang có 14 em, file có 30 em mới, vượt 24 em. Chưa em nào được lưu.", "Dùng thử Pro để nhận không giới hạn học sinh. Danh sách này sẽ tự nhập."])
        #expect(limitText(file, freePlan(trial: false)).body.last ==
            "Bớt ít nhất 24 em trong file rồi nhập lại, hoặc cho em không còn học tạm nghỉ, nghỉ hẳn. Em nghỉ hẳn sẽ rời mọi lớp.")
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
