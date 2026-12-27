import Foundation
import os
import Testing
@testable import DayHoc

/// Một liên hệ giả cho `addDrafts`.
func contact(_ name: String, _ phones: String...) -> PickedContact { PickedContact(name: name, phones: phones) }

private let classLimit = PlanLimit(kind: .class, limit: 3, current: 3, over: 1)

/// Cùng ca kiểm thử với `PlanGateTest` bên Android.
@MainActor
struct PlanGateTests {
    private func gate(_ api: FakePlanAPI) -> PlanGate {
        PlanGate(client: PlanClient(api: api, sleep: { _ in }))
    }

    @Test func trialThenAutoSavesOnce() async {
        let api = FakePlanAPI()
        let gate = gate(api)
        var saves = 0
        #expect(await gate.open(classLimit) { saves += 1 } == false)
        #expect(gate.dialog?.canTry == true)
        await gate.primary()
        await gate.primary()
        #expect(saves == 1)
        #expect(api.trialKeys.count == 1)
        #expect(gate.dialog == nil)
        #expect(gate.note == .saving)
        #expect(await gate.saved())
        #expect(gate.note == nil)
        #expect(await gate.saved() == false)
    }

    @Test func dismissKeepsNoteAndEditClearsIt() async {
        let api = FakePlanAPI()
        let gate = gate(api)
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        gate.dismiss()
        #expect(gate.note == .later)
        gate.edited()
        #expect(gate.note == nil)
        #expect(saves == 0)
    }

    @Test func busyBlocksDismissAndInProgressThenSaves() async {
        let api = FakePlanAPI()
        for _ in 0..<3 { api.trialErrors.append(apiError(409, "IDEMPOTENCY_IN_PROGRESS")) }
        let sleepGate = AsyncGate()
        let gate = PlanGate(client: PlanClient(api: api, sleep: { _ in await sleepGate.wait() }))
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        let trial = Task { await gate.primary() }
        while gate.dialog?.problem != .inProgress { await Task.yield() }
        gate.dismiss()
        #expect(gate.dialog?.busy == true)
        await sleepGate.open()
        await trial.value
        #expect(saves == 1)
    }

    @Test func lostThenDismissAndSavedRechecksPro() async {
        let api = FakePlanAPI()
        api.lost = true
        let gate = gate(api)
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        await gate.primary()
        #expect(gate.dialog?.problem == .unsure)
        gate.dismiss()
        #expect(gate.note == .laterUnsure)
        // Bấm lưu lại và lưu được: tải lại gói mới biết đã bật.
        #expect(await gate.saved())
    }

    @Test func alreadyProSavesImmediatelyWithoutLoop() async {
        let api = FakePlanAPI()
        api.usageValue = trialPlan()
        let gate = gate(api)
        var saves = 0
        #expect(await gate.open(classLimit) { saves += 1 })
        #expect(gate.dialog == nil)
        #expect(await gate.open(classLimit) { saves += 1 } == false)
        #expect(gate.dialog?.limit == classLimit)
    }

    @Test func uncheckedUsageRetriesThenShowsDialog() async {
        let api = FakePlanAPI()
        api.usageError = APIError(kind: .offline)
        let gate = gate(api)
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        #expect(gate.dialog?.usage == nil)
        await gate.primary()
        #expect(gate.dialog?.usage == nil)
        #expect(gate.dialog?.busy == false)
        api.usageError = nil
        await gate.primary()
        #expect(gate.dialog?.canTry == true)
        #expect(api.trialKeys.isEmpty)
    }

    @Test func alreadyUsedSwitchesToUsedEvenWhenReloadFails() async {
        let api = FakePlanAPI()
        let gate = gate(api)
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        api.trialErrors.append(apiError(422, "TRIAL_ALREADY_USED"))
        api.usageError = APIError(kind: .offline)
        await gate.primary()
        let d = gate.dialog
        #expect(d?.canTry == false)
        #expect(d?.problem == nil)
        #expect(d?.usage?.limits.maxActiveStudents == 20)
        await gate.primary()
        #expect(gate.note == .later)
        #expect(saves == 0)
    }

    @Test func staleNotProDoesNotAutoSave() async {
        let api = FakePlanAPI()
        let gate = gate(api)
        var saves = 0
        await gate.open(classLimit) { saves += 1 }
        api.trialErrors.append(apiError(409, "CONFLICT_STALE"))
        await gate.primary()
        #expect(gate.dialog?.problem == .changed)
        #expect(saves == 0)
    }

    @Test func saveAfterProRejectedOrLost() async {
        let api = FakePlanAPI()
        let gate = gate(api)
        var saves = 0
        let reason = "Ngày kết thúc không được trước ngày bắt đầu."
        #expect(gate.failed(APIError(kind: .timeout), reason: reason) == false)
        await gate.open(classLimit) { saves += 1 }
        await gate.primary()
        #expect(gate.failed(APIError(kind: .timeout), reason: reason))
        #expect(gate.note == .unsure)
        #expect(gate.lost)
        gate.edited()
        #expect(gate.lost)
        gate.failed(apiError(422, "VALIDATION_FAILED"), reason: reason)
        #expect(gate.note == .rejected(reason))
        #expect(!gate.lost)
        gate.failed(apiError(422, "VALIDATION_FAILED"), reason: reason, partly: true)
        #expect(gate.note == .classPartly(reason))
        gate.failed(apiError(429, "RATE_LIMITED"), reason: reason)
        #expect(gate.note == .rejected(String(localized: "invite.rateLimited")))
        #expect(await gate.saved())
    }
}

// MARK: - Tạo lớp (ClassFormModel)

/// Cùng ca kiểm thử với các ca "Tạo lớp" của `PlanFormsTest` bên Android.
@MainActor
struct ClassFormPlanTests {
    private func fill(_ m: ClassFormModel) {
        m.fields.name = "Toán 9"
        m.fields.subject = "Toán"
        m.fields.grade = 9
        m.fields.online = true
        m.fields.rows = [ScheduleRow(id: 0, weekday: 1)]
        m.fields.feeType = FeeTypes.monthly
        m.fields.amount = "500000"
    }

    private func newClass(
        _ api: FakeClassesAPI, _ planApi: FakePlanAPI, then: @escaping (String) -> (any Error)? = { _ in nil }
    ) async -> ClassFormModel {
        api.fail = { name in
            if name == "create", planApi.usageValue.plan.code != "pro" { return limit402(3, 3) }
            return then(name)
        }
        let m = ClassFormModel(source: api, plan: PlanClient(api: planApi, sleep: { _ in }), classId: nil) { parseIsoDate("2026-12-27")! }
        await m.start()
        fill(m)
        #expect(await m.save())
        return m
    }

    @Test func classOverLimitTrialThenSavesThreeCommands() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        let m = await newClass(api, planApi)
        #expect(m.gate.dialog?.limit == classLimit)
        #expect(!m.saving)
        #expect(m.message == nil)
        await m.gate.primary()
        #expect(api.calls.filter { $0 != "list:active" } == ["create", "create", "rules", "fee"])
        #expect(m.done == .createdWithPro)
    }

    @Test func laterKeepsFormAndReopensDialogOnSave() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        let m = await newClass(api, planApi)
        m.gate.dismiss()
        #expect(m.gate.note == .later)
        #expect(m.fields.name == "Toán 9")
        #expect(m.dirty)
        await m.save()
        #expect(m.gate.dialog != nil)
        #expect(planApi.trialKeys.isEmpty)
    }

    @Test func lostSaveRetriesSameKeyNoSecondClass() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        var lost = true
        let m = await newClass(api, planApi) { name in
            if name == "create", lost { return APIError(kind: .timeout) }
            return nil
        }
        await m.gate.primary()
        #expect(m.gate.note == .unsure)
        lost = false
        await m.save()
        #expect(m.done == .createdWithPro)
        #expect(api.calls.filter { $0 == "create" }.count == 3)
        // Hai lần gửi sau khi có Pro cùng id.
        let ids = api.jsonBodies.compactMap { $0["id"] }.suffix(2)
        #expect(ids.count == 2 && ids.first == ids.last)
    }

    @Test func classCreatedButScheduleRejectedSaysSoAndSendsOnlyRest() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        var reject = true
        let m = await newClass(api, planApi) { name in
            if name == "rules", reject {
                return APIError(status: 422, body: Data(#"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"rules":["Trùng giờ."]}}"#.utf8), retryAfterHeader: nil)
            }
            return nil
        }
        await m.gate.primary()
        #expect(m.gate.note == .classPartly("Trùng giờ."))
        reject = false
        await m.save()
        #expect(api.calls.filter { $0 == "create" }.count == 2)
        #expect(m.done == .createdWithPro)
    }

    @Test func rejectedContentKeepsFormAndEditClearsNote() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        let m = await newClass(api, planApi) { name in
            if name == "create" { return apiError(422, "VALIDATION_FAILED") }
            return nil
        }
        await m.gate.primary()
        #expect(m.gate.note == .rejected(String(localized: "onboarding.errorValidation")))
        #expect(m.message == nil)
        m.fields.name = "Toán 9B"
        #expect(m.gate.note == nil)
    }

    @Test func serverStillHandlingLastSendRetriesSameKey() async {
        let api = FakeClassesAPI()
        let planApi = FakePlanAPI()
        var busy = 2
        let m = await newClass(api, planApi) { name in
            guard name == "create", busy > 0 else { return nil }
            busy -= 1
            return apiError(409, "IDEMPOTENCY_IN_PROGRESS")
        }
        await m.gate.primary()
        #expect(m.done == .createdWithPro)
        #expect(api.calls.filter { $0 == "create" }.count == 4)
    }
}

// MARK: - Thêm học sinh (StudentAdder + AddStudentModel)

private let studentCsv = Data("Họ tên,SĐT phụ huynh\nLê Chi,0912345678\nTrần Bình,\n".utf8)

/// Backend giả HTTP cho `OnboardingAPI` của `StudentAdder`, ghi lại lệnh và trả 402 có chi tiết khi cần.
private final class StudentServer: @unchecked Sendable {
    private let state = OSAllocatedUnfairLock<State>(initialState: State())
    private struct State: @unchecked Sendable {
        var createError: @Sendable ([String: Any]) -> Stub? = { _ in nil }
        var enrollError: Stub?
        var createBodies: [[String: Any]] = []
        var enrolls: [(studentId: String, joinedOn: String?)] = []
    }

    /// Trả 402 cho body của em cần chặn; `nil` thì tạo thành công.
    var createError: @Sendable ([String: Any]) -> Stub? {
        get { state.withLock { $0.createError } }
        set { state.withLock { $0.createError = newValue } }
    }
    var enrollError: Stub? {
        get { state.withLock { $0.enrollError } }
        set { state.withLock { $0.enrollError = newValue } }
    }
    var createdIds: [String] { state.withLock { $0.createBodies.compactMap { $0["id"] as? String } } }
    var enrolls: [(studentId: String, joinedOn: String?)] { state.withLock { $0.enrolls } }

    func server() -> MockServer {
        MockServer { [state] request in
            let path = request.url?.path ?? ""
            let method = request.httpMethod ?? "GET"
            if method == "POST", path == "/v1/students" {
                let body = request.jsonObject
                state.withLockUnchecked { $0.createBodies.append(body) }
                let name = body["fullName"] as? String ?? ""
                if let e = state.withLock({ $0.createError })(body) { return e }
                let id = body["id"] as? String ?? "s1"
                return Stub(status: 201, json: #"{"id":"\#(id)","fullName":"\#(name)","guardians":[]}"#)
            }
            if method == "POST", path.hasPrefix("/v1/classes/"), path.hasSuffix("/enrollments") {
                let body = request.jsonObject
                state.withLockUnchecked { $0.enrolls.append((body["studentId"] as? String ?? "", body["joinedOn"] as? String)) }
                if let e = state.withLock({ $0.enrollError }) { return e }
                let joined = (body["joinedOn"] as? String).map { "\"\($0)\"" } ?? "null"
                return Stub(status: 201, json: #"{"joinedOn":\#(joined)}"#)
            }
            return Stub(status: 200, json: "{}")
        }
    }
}

private func limit402Stub(_ limit: Int, _ current: Int, _ attempted: Int = 1) -> Stub {
    Stub(status: 402, json: #"{"code":"PLAN_LIMIT_EXCEEDED","message":"","requestId":"t","details":{"limit":\#(limit),"current":\#(current),"attempted":\#(attempted)}}"#)
}

/// Cùng ca kiểm thử với các ca "Thêm học sinh" và "Nhập danh sách" của `PlanFormsTest` bên Android.
@MainActor
struct StudentPlanTests {
    private func adder(_ server: StudentServer, _ gate: PlanGate) -> StudentAdder {
        let a = StudentAdder(api: OnboardingAPI(api: server.server().makeClient(tokenStore: InMemoryTokenStore())))
        a.classId = { "c1" }
        a.gate = gate
        a.today = { "2026-12-27" }
        return a
    }

    private func plan(_ api: FakePlanAPI) -> PlanGate {
        PlanGate(client: PlanClient(api: api, sleep: { _ in }))
    }

    private func one(_ server: StudentServer, _ gate: PlanGate) async -> StudentAdder {
        let a = adder(server, gate)
        a.name = "Lê Chi"
        a.phone = "0912345678"
        await a.add(guardian: "Phụ huynh của Lê Chi")
        return a
    }

    @Test func oneStudentOverLimitTrialThenSavesThatStudent() async {
        let server = StudentServer()
        server.createError = { _ in limit402Stub(20, 20) }
        let planApi = FakePlanAPI()
        planApi.beforeTrial = { server.createError = { _ in nil } }
        let gate = plan(planApi)
        var message: String?
        let a = await one(server, gate)
        a.onMessage = { message = $0 }
        #expect(gate.dialog?.limit == PlanLimit(kind: .student, limit: 20, current: 20, over: 1, count: 1))
        #expect(a.name == "Lê Chi")
        await gate.primary()
        #expect(a.added.map(\.name) == ["Lê Chi"])
        #expect(message == String(localized: "plan.savedStudent"))
    }

    @Test func overLimitAtEnrollDoesNotCreateSecondStudent() async {
        let server = StudentServer()
        server.enrollError = limit402Stub(20, 20)
        let planApi = FakePlanAPI()
        planApi.beforeTrial = { server.enrollError = nil }
        let gate = plan(planApi)
        let a = await one(server, gate)
        await gate.primary()
        #expect(server.createdIds.count == 1)
        #expect(a.added.map(\.name) == ["Lê Chi"])
    }

    @Test func manyStudentsOverLimitTrialSavesAll() async {
        let server = StudentServer()
        server.createError = { _ in limit402Stub(20, 20) }
        let planApi = FakePlanAPI()
        planApi.beforeTrial = { server.createError = { _ in nil } }
        let gate = plan(planApi)
        let a = adder(server, gate)
        let model = AddStudentModel(adder: a, gate: gate)
        var messages: [String] = []
        a.onMessage = { messages.append($0) }
        model.addDrafts([contact("An"), contact("Bình"), contact("Chi")])
        await model.saveAll { _ in "" }
        #expect(gate.dialog?.limit == PlanLimit(kind: .student, limit: 20, current: 20, over: 3, count: 3))
        await gate.primary()
        #expect(a.added.map(\.name) == ["An", "Bình", "Chi"])
        // Chỉ báo một lần, khi em cuối đã lưu.
        #expect(messages == [String(localized: "plan.savedStudent")])
        #expect(gate.note == nil)
        #expect(!model.savingAll)
    }

    @Test func manyStudentsStopMidwayThenLaterKeepsCounts() async {
        let server = StudentServer()
        server.createError = { ($0["fullName"] as? String) == "Bình" ? limit402Stub(20, 20) : nil }
        let planApi = FakePlanAPI()
        let gate = plan(planApi)
        let a = adder(server, gate)
        let model = AddStudentModel(adder: a, gate: gate)
        model.addDrafts([contact("An"), contact("Bình"), contact("Chi")])
        await model.saveAll { _ in "" }
        #expect(gate.dialog?.limit.over == 2)
        gate.dismiss()
        #expect(model.savedCount == 1)
        #expect(model.pendingCount == 2)
        #expect(gate.note == .later)
        #expect(!model.savingAll)
    }

    @Test func autoSavingDuplicateAsksThenContinues() async {
        let server = StudentServer()
        let planApi = FakePlanAPI()
        // Trước khi có Pro: mọi em gặp 402; sau khi có Pro: em "Bình" trùng tên (trừ lần confirmNew).
        let duplicate = Stub(status: 409, json: #"{"code":"STUDENT_POSSIBLE_DUPLICATE","message":"","requestId":"t","details":{"candidates":[{"id":"s1","fullName":"Bình","dob":null,"school":null}]}}"#)
        server.createError = { _ in limit402Stub(20, 20) }
        planApi.beforeTrial = {
            server.createError = { ($0["fullName"] as? String) == "Bình" && $0["confirmNew"] as? Bool != true ? duplicate : nil }
        }
        let gate = plan(planApi)
        let a = adder(server, gate)
        let model = AddStudentModel(adder: a, gate: gate)
        model.addDrafts([contact("An"), contact("Bình"), contact("Chi")])
        await model.saveAll { _ in "" }
        await gate.primary()
        #expect(a.duplicates != nil)
        #expect(gate.note == .partly)
        #expect(model.savedCount == 1)
        #expect(model.pendingCount == 2)
        await a.confirmNew()
        await model.saveAll { _ in "" }
        #expect(model.savedCount == 3)
        #expect(a.added.map(\.name) == ["An", "Bình", "Chi"])
    }

    @Test func createdProfileThenOverLimitAtEnrollLaterReusesIt() async {
        let server = StudentServer()
        server.enrollError = limit402Stub(20, 20)
        let planApi = FakePlanAPI()
        let gate = plan(planApi)
        let a = await one(server, gate)
        gate.dismiss()
        #expect(a.name == "Lê Chi")
        await a.add(guardian: "Phụ huynh của Lê Chi")
        #expect(gate.dialog != nil)
        gate.dismiss()
        server.enrollError = nil
        await a.add(guardian: "Phụ huynh của Lê Chi")
        let id = server.createdIds.first!
        #expect(server.enrolls.map(\.studentId) == [id, id, id])
        #expect(a.added.map(\.name) == ["Lê Chi"])
    }

    @Test func changingNameOrPhoneAfterLaterIsDifferentStudent() async {
        let server = StudentServer()
        server.enrollError = limit402Stub(20, 20)
        let planApi = FakePlanAPI()
        let gate = plan(planApi)
        let a = await one(server, gate)
        gate.dismiss()
        server.enrollError = nil
        a.phone = "0912345679"
        await a.add(guardian: "Phụ huynh của Lê Chi")
        #expect(server.createdIds.count == 2)
        #expect(Set(server.enrolls.map(\.studentId)).count == 2)
    }

    /// Hồ sơ đã tạo mà vào lớp bị từ chối: bấm lại chỉ ghi danh, không tạo em thứ hai.
    @Test func enrollRejectedThenAddAgainReusesProfile() async {
        let server = StudentServer()
        server.enrollError = Stub(status: 409, json: #"{"code":"CONFLICT_STALE","message":"","requestId":"t"}"#)
        let a = await one(server, plan(FakePlanAPI()))
        server.enrollError = nil
        await a.add(guardian: "")
        #expect(server.createdIds.count == 1)
        #expect(a.added.map(\.name) == ["Lê Chi"])
    }

    /// "Để sau" ở hộp ngày vào lớp: lưu lại đúng em đó thì dùng lại hồ sơ; vượt gói lúc này vẫn giữ ngày đã đồng ý.
    @Test func joinLaterOverLimitKeepsDateAndProfile() async {
        let server = StudentServer()
        server.enrollError = Stub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"joinedOn":["Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."]}}"#)
        let planApi = FakePlanAPI()
        planApi.beforeTrial = { server.enrollError = nil }
        let gate = plan(planApi)
        let a = await one(server, gate)
        let block = a.blocked
        #expect(block?.from == "2027-01-01")
        a.closeBlocked()
        a.dismissBlocked()
        await a.add(guardian: "")
        #expect(server.createdIds.count == 1)
        server.enrollError = limit402Stub(20, 20)
        await a.joinLater(a.blocked)
        #expect(gate.dialog != nil)
        await gate.primary()
        #expect(server.createdIds.count == 1)
        #expect(server.enrolls.last?.joinedOn == "2027-01-01")
        #expect(a.added.map(\.name) == ["Lê Chi"])
    }

    @Test func joinLaterWithNewProSaysBoth() async {
        let server = StudentServer()
        server.enrollError = Stub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"joinedOn":["Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."]}}"#)
        let planApi = FakePlanAPI()
        planApi.beforeTrial = { server.enrollError = nil }
        let gate = plan(planApi)
        let a = await one(server, gate)
        var message: String?
        a.onMessage = { message = $0 }
        server.enrollError = limit402Stub(20, 20)
        await a.joinLater(a.blocked)
        await gate.primary()
        #expect(message == String(localized: "plan.savedStudentFrom \("Lê Chi") \("01/01")"))
    }

    // MARK: Lô từ danh bạ và hộp thoại giới hạn gói

    private func batch(_ server: StudentServer) -> (StudentAdder, PlanGate, AddStudentModel) {
        let gate = plan(FakePlanAPI())
        let a = adder(server, gate)
        return (a, gate, AddStudentModel(adder: a, gate: gate))
    }

    @Test func lastContactOverLimitLaterKeepsSaveButton() async {
        let server = StudentServer()
        server.createError = { ($0["fullName"] as? String) == "Chi" ? limit402Stub(20, 20) : nil }
        let (_, gate, model) = batch(server)
        model.addDrafts([contact("An"), contact("Bình"), contact("Chi")])
        await model.saveAll { _ in "" }
        gate.dismiss()
        #expect(model.drafts.isEmpty)
        #expect(model.fromContacts)
        #expect(model.pendingCount == 1)
        server.createError = { _ in nil }
        await model.saveAll { _ in "" }
        #expect(model.savedCount == 3)
        #expect(!model.fromContacts)
    }

    @Test func typedStudentOverLimitIsNotAContact() async {
        let server = StudentServer()
        server.createError = { _ in limit402Stub(20, 20) }
        let (a, _, model) = batch(server)
        a.name = "Lê Chi"
        await a.add(guardian: "")
        #expect(!model.fromContacts)
    }

    @Test func clearedContactAfterLaterCanBePickedAgain() async {
        let server = StudentServer()
        server.createError = { _ in limit402Stub(20, 20) }
        let (a, gate, model) = batch(server)
        model.addDrafts([contact("Chi")])
        await model.saveAll { _ in "" }
        gate.dismiss()
        a.name = ""
        #expect(!model.fromContacts)
        a.name = "Lê Chi"
        #expect(!model.fromContacts)
        a.name = ""
        model.addDrafts([contact("Chi")])
        #expect(model.fromContacts)
        #expect(model.pendingCount == 1)
    }

    @Test func savingContactsWithoutTypedNameKeepsTypedPhone() async {
        let server = StudentServer()
        let (a, _, model) = batch(server)
        a.phone = "1"
        model.addDrafts([contact("Chi")])
        await model.saveAll { _ in "" }
        #expect(a.phone == "1")
        #expect(a.nameError)
        #expect(model.drafts.map(\.name) == ["Chi"])
        #expect(server.createdIds.isEmpty)
    }

    // MARK: Nhập danh sách

    @Test func importAlreadyProImportsImmediately() async {
        let api = FakeClassesAPI()
        let base = api.importResult
        api.importResult = { req in
            let r = base(req)
            return StudentImportResultDTO(
                committed: r.committed, total: r.total, valid: r.valid, invalid: r.invalid, rows: r.rows,
                plan: ImportPlanDTO(limit: 20, current: 19, adding: 2, exceeds: true), created: r.created, enrolled: r.enrolled
            )
        }
        let planApi = FakePlanAPI()
        planApi.usageValue = trialPlan()
        let m = StudentImportModel(source: api, plan: PlanClient(api: planApi, sleep: { _ in }), classId: "c1")
        await m.load(studentCsv, fileName: "ds.csv")
        await m.commit()
        #expect(m.gate.dialog == nil)
        #expect(m.done != nil)
    }

    @Test func importServerRejectsAfterCheckAsksAndLaterKeepsList() async {
        let api = FakeClassesAPI()
        let base = api.importResult
        api.importResult = { req in
            let r = base(req)
            return StudentImportResultDTO(
                committed: r.committed, total: r.total, valid: r.valid, invalid: r.invalid, rows: r.rows,
                plan: ImportPlanDTO(limit: 20, current: 19, adding: 2, exceeds: false), created: r.created, enrolled: r.enrolled
            )
        }
        let planApi = FakePlanAPI()
        api.fail = { name in
            if name == "import:commit", planApi.usageValue.plan.code != "pro" { return limit402(20, 19, 2) }
            return nil
        }
        let m = StudentImportModel(source: api, plan: PlanClient(api: planApi, sleep: { _ in }), classId: "c1")
        await m.load(studentCsv, fileName: "ds.csv")
        await m.commit()
        #expect(m.gate.dialog?.limit == PlanLimit(kind: .import, limit: 20, current: 19, over: 1, count: 2))
        m.gate.dismiss()
        #expect(m.valid.count == 2)
        #expect(m.gate.note == .later)
        #expect(m.done == nil)
    }
}
