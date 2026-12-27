import Foundation
import Testing
@testable import DayHoc

private let start = parseIsoDate("2026-12-01")!
private func day(_ offset: Int) -> Date { Calendar(identifier: .gregorian).date(byAdding: .day, value: offset, to: start)! }

private func valid() -> ClassFields {
    var f = ClassFields()
    f.name = "Toán 9A"
    f.subject = "Toán"
    f.grade = 9
    f.location = "12 Trần Phú"
    f.startDate = start
    f.rows = [ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 90)]
    return f
}

private func with(_ f: ClassFields = valid(), _ change: (inout ClassFields) -> Void) -> ClassFields {
    var f = f
    change(&f)
    return f
}

// Cùng ca với ClassFormRulesTest bên Android.
struct ClassFormRulesTests {
    @Test func errorsFollowScreenOrder() {
        #expect(formErrors(ClassFields()) == [.name, .subject, .grade, .startDate])
        #expect(formErrors(valid()).isEmpty)
        #expect(formErrors(with { $0.online = true; $0.location = "" }).isEmpty)
        // Lớp tại chỗ không bắt buộc địa điểm (quyết định PO).
        #expect(formErrors(with { $0.location = " " }).isEmpty)
        #expect(formErrors(with { $0.endDate = day(-1) }) == [.endDate])
        #expect(formErrors(with { $0.capacity = "0" }) == [.capacity])
        #expect(formErrors(with { $0.rows = [ScheduleRow(id: 0, weekday: nil)] }) == [.rows])
        #expect(formErrors(with { $0.rows = [] }).isEmpty)
        #expect(formErrors(with { $0.feeType = FeeTypes.monthly; $0.amount = "0" }) == [.amount])
        // Để trống số tiền = chưa có học phí, kể cả Trọn khóa.
        #expect(formErrors(with { $0.feeType = FeeTypes.course; $0.amount = "" }).isEmpty)
        #expect(formErrors(with { $0.feeType = FeeTypes.course; $0.amount = "3000000" }) == [.courseNeedsSchedule])
    }

    @Test func editScreenBlocksSaveOnlyOnItsOwnErrors() {
        let bad = with(ClassFields()) {
            $0.rows = [ScheduleRow(id: 0, weekday: nil)]
            $0.feeType = FeeTypes.monthly
            $0.amount = "0"
        }
        #expect(formErrors(bad, section: .info) == [.name, .subject, .grade, .startDate])
        #expect(formErrors(bad, section: .schedule) == [.rows])
        #expect(formErrors(bad, section: .fee) == [.amount])
        #expect(formErrors(bad, section: nil) == formErrors(bad))
        // Trọn khóa thiếu ngày kết thúc thuộc khối Học phí (server cũng kiểm khi sửa ngày ở J02).
        #expect(formErrors(with { $0.feeType = FeeTypes.course; $0.amount = "3000000" }, section: .fee) == [.courseNeedsSchedule])
    }

    @Test func createDropsEmptyFieldsEditSendsOnlyChangesAndNullWhenCleared() {
        let body = createBody(id: "id1", with { $0.name = " Toán 9A " })
        #expect(body["name"] == .string("Toán 9A"))
        #expect(body["mode"] == .string("offline"))
        #expect(body["capacity"] == nil)
        #expect(body["endDate"] == nil)
        #expect(createBody(id: "id1", with { $0.location = " " })["location"] == nil)

        let old = with { $0.capacity = "20" }
        #expect(infoPatch(old: old, new: old) == nil)
        let patch = infoPatch(old: old, new: with(old) { $0.capacity = ""; $0.online = true })
        #expect(patch?.keys == ["capacity", "mode"])
        #expect(patch?["capacity"] == .null)
        #expect(infoPatch(old: old, new: with(old) { $0.location = "" })?["location"] == .null)
    }

    @Test func feeSentOnlyWhenChangedRulesFollowTypeClearSendsNull() {
        let base = valid()
        #expect(feePatch(old: base, new: with(base) { $0.chargeExcused = false }) == nil) // chưa nhập số tiền: chưa có học phí, công tắc không tính
        #expect(feePatch(old: base, new: with(base) { $0.feeType = FeeTypes.monthly }) == nil)
        let per = feePatch(old: base, new: with(base) { $0.feeType = FeeTypes.perSession; $0.amount = "200000"; $0.chargeExcused = false })
        #expect(per?["feeAmount"] == .int(200_000))
        guard case .object(let rules)? = per?["feeRules"] else {
            Issue.record("thiếu feeRules")
            return
        }
        #expect(Set(rules.keys) == ["chargeExcused", "chargeUnexcused"])
        let withFee = with(base) { $0.feeType = FeeTypes.monthly; $0.amount = "800000" }
        #expect(feePatch(old: withFee, new: with(withFee) { $0.chargeExcused = false }) == nil)
        guard case .object(let monthly)? = feePatch(old: base, new: withFee)?["feeRules"] else {
            Issue.record("thiếu feeRules")
            return
        }
        #expect(Set(monthly.keys) == ["deductCancelled"])
        let clear = feePatch(old: withFee, new: with(withFee) { $0.amount = "" })
        #expect(clear?["feeType"] == .null)
        #expect(clear?["feeAmount"] == .null)
    }

    @Test func countsSessionsFromStartThroughEnd() throws {
        let rules = [RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90), RuleDTO(weekday: 3, startTime: "18:00", durationMin: 90)]
        // 30/11/2026 là thứ Hai; tới hết 24/01/2027 có 8 tuần trọn: 16 buổi (như Figma I06).
        let from = try #require(parseIsoDate("2026-11-30"))
        let to = try #require(parseIsoDate("2027-01-24"))
        #expect(sessionCount(rules, start: from, end: to) == 16)
        #expect(sessionCount(rules, start: start, end: day(-1)) == 0)
    }

    @Test func clashWithOtherClassIgnoresSelf() {
        let other = ClassListItemDTO(
            id: "o1", name: "Lý 8", subject: "Lý", grade: 8, mode: "offline",
            scheduleRules: [ClassRuleDTO(weekday: 1, startTime: "18:30", durationMin: 60)]
        )
        let rows = [ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 90)]
        let c = clashWith(rows, others: [other], selfId: nil)
        #expect(c?.name == "Lý 8")
        #expect(c?.mine == RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90))
        #expect(c?.theirs.startTime == "18:30")
        #expect(clashWith(rows, others: [other], selfId: "o1") == nil)
        // 18:30 chạm mép, không chồng.
        #expect(clashWith([ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 60)], others: [other], selfId: nil) == nil)
        #expect(clashWith([ScheduleRow(id: 0, weekday: 2, start: "18:30", duration: 60)], others: [other], selfId: nil) == nil)
    }
}

private let offline = APIError(kind: .offline)

// Cùng ca với ClassFormViewModelTest bên Android.
@MainActor
struct ClassFormModelTests {
    /// Điền form hợp lệ lên hàng lịch có sẵn của form tạo (thứ Hai).
    private func fill(_ m: ClassFormModel, _ change: (inout ClassFields) -> Void = { _ in }) {
        var f = valid()
        f.rows = m.fields.rows.map { var r = $0; r.weekday = 1; return r }
        change(&f)
        m.fields = f
    }

    @Test func invalidFormDoesNotCallAPI() async {
        let api = FakeClassesAPI()
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: nil) { start }
        await m.start()
        #expect(await m.save() == false)
        #expect(api.calls == ["list:active"])
        #expect(m.errors.contains(.name))
    }

    @Test func createCallsCreateRulesFeeInOrder() async {
        let api = FakeClassesAPI()
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: nil) { start }
        await m.start()
        fill(m) { $0.feeType = FeeTypes.perSession; $0.amount = "150000" }
        #expect(await m.save())
        #expect(api.calls == ["list:active", "create", "rules", "fee"])
        #expect(api.rulesBodies == [[RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)]])
        #expect(m.done == .created)
    }

    @Test func midwayFailureRetriesFromFailedStepWithoutSecondCreate() async {
        let api = FakeClassesAPI()
        var rulesFail = true
        api.fail = { $0 == "rules" && rulesFail ? offline : nil }
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: nil) { start }
        await m.start()
        fill(m)
        await m.save()
        #expect(m.done == nil)
        #expect(m.message != nil)

        rulesFail = false
        await m.save()
        #expect(api.calls == ["list:active", "create", "rules", "rules"])
        #expect(m.done == .created)
    }

    @Test func editSendsOnlyChanges() async {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(
            id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", location: "12 Trần Phú", startDate: "2026-12-01",
            feeType: FeeTypes.perSession, feeAmount: 150_000,
            scheduleRules: [ClassRuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)]
        )
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1") { start }
        await m.start()
        #expect(m.fields.name == "Toán 9A")

        await m.save()
        #expect(Set(api.calls) == ["get", "list:active"]) // không đổi gì: không gửi lệnh ghi
        #expect(m.done == .saved)
    }

    @Test func editFeeOnlyCallsFeePatch() async {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(
            id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "online", startDate: "2026-12-01",
            scheduleRules: [ClassRuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)]
        )
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1") { start }
        await m.start()
        m.fields.feeType = FeeTypes.monthly
        m.fields.amount = "800000"
        await m.save()
        #expect(api.calls.filter { ["info", "rules", "fee"].contains($0) } == ["fee"])
        #expect(api.jsonBodies.last?["feeType"] == .string("monthly"))
    }

    /// Đồng hồ máy chậm hơn ngày phát hành hóa đơn: ngày thu sớm nhất nằm sau "hôm nay" của máy, mở lịch không được làm app dừng.
    @Test func dateRangeSurvivesMinAfterMax() {
        let early = Date(timeIntervalSince1970: 0), late = Date(timeIntervalSince1970: 86_400)
        #expect(selectableDates(from: late, to: early) == late...late)
        #expect(selectableDates(from: early, to: late) == early...late)
        #expect(selectableDates(from: nil, to: nil) == .distantPast ... .distantFuture)
    }

    @Test func feeFieldTakesPastedAmountRefusesOverMaxAndZeroIsStillAnError() async {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "online", startDate: "2026-12-01")
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .fee) { start }
        await m.start()
        m.fields.feeType = FeeTypes.perSession
        m.setAmount("500.000,00")
        #expect(m.fields.amount == "500000")
        for tooMuch in ["1000000001", "10000000000", String(repeating: "9", count: 30)] {
            m.setAmount(tooMuch)
            #expect(m.fields.amount == "500000")
        }
        m.setAmount("1.000.000.000")
        #expect(m.fields.amount == "1000000000")
        // Không được hiểu thành ô trống, vì trống = bỏ học phí.
        m.setAmount("0")
        await m.save()
        #expect(m.errors == [.amount])
        #expect(!api.calls.contains("fee"))
    }

    @Test func dirtyOnlyWhenFormDiffersFromOpened() async {
        let api = FakeClassesAPI()
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: nil) { start }
        await m.start()
        #expect(!m.dirty)
        m.fields.name = "Toán"
        #expect(m.dirty)
        m.fields.name = ""
        #expect(!m.dirty)

        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "online", startDate: "2026-12-01")
        let e = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1") { start }
        await e.start()
        #expect(!e.dirty)
        e.fields.capacity = "20"
        #expect(e.dirty)
    }

    @Test func staleCreateRetryDiffsAgainstServerCopy() async {
        let api = FakeClassesAPI()
        var creates = 0
        api.fail = { name in
            guard name == "create" else { return nil }
            creates += 1
            return creates == 1 ? offline : APIError(kind: .http, status: 409, code: "CONFLICT_STALE")
        }
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: nil) { start }
        await m.start()
        fill(m)
        await m.save()
        #expect(m.done == nil)

        // Lần đầu server đã tạo lớp với body cũ; giáo viên sửa tên rồi lưu lại.
        api.detail = ClassEditDTO(
            id: "x", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", location: "12 Trần Phú", startDate: "2026-12-01"
        )
        m.fields.name = "Toán 9B"
        await m.save()
        #expect(api.calls == ["list:active", "create", "create", "get", "info", "rules"])
        #expect(api.jsonBodies.last == JSONBody(["name": .string("Toán 9B")]))
        #expect(m.done == .created)
    }

    private func perSessionClass(_ api: FakeClassesAPI) {
        api.detail = ClassEditDTO(
            id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", location: "12 Trần Phú", startDate: "2026-12-01",
            feeType: FeeTypes.perSession, feeAmount: 200_000,
            scheduleRules: [ClassRuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)]
        )
    }

    private let writes: Set<String> = ["info", "rules", "fee"]

    @Test func infoScreenSendsOnlyInfoPatch() async {
        let api = FakeClassesAPI()
        perSessionClass(api)
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .info) { start }
        await m.start()
        m.fields.name = "Toán 9B"
        m.fields.capacity = "20"
        #expect(await m.save())
        #expect(api.calls.filter(writes.contains) == ["info"])
        #expect(api.jsonBodies.last == JSONBody(["name": .string("Toán 9B"), "capacity": .int(20)]))
        #expect(m.done == .saved)
    }

    @Test func scheduleScreenSendsOnlyRulesPut() async {
        let api = FakeClassesAPI()
        perSessionClass(api)
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .schedule) { start }
        await m.start()
        m.addRow()
        var row = m.fields.rows[1]
        row.weekday = 3
        row.start = "18:00"
        m.updateRow(1, row)
        await m.save()
        #expect(api.calls.filter(writes.contains) == ["rules"])
        #expect(api.rulesBodies.last == [RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90), RuleDTO(weekday: 3, startTime: "18:00", durationMin: 90)])
    }

    @Test func feeScreenSendsAbsenceRulesThroughFeePatch() async {
        let api = FakeClassesAPI()
        perSessionClass(api)
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .fee) { start }
        await m.start()
        m.fields.chargeExcused = false
        await m.save()
        #expect(api.calls.filter(writes.contains) == ["fee"])
        #expect(api.jsonBodies.last == JSONBody([
            "feeType": .string("per_session"), "feeAmount": .int(200_000),
            "feeRules": .object(["chargeExcused": .bool(false), "chargeUnexcused": .bool(true)]),
        ]))
    }

    @Test func errorInOtherBlockDoesNotBlockThisScreen() async {
        let api = FakeClassesAPI()
        // Dữ liệu cũ có sức chứa sai: màn Học phí vẫn lưu được.
        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", capacity: 0, startDate: "2026-12-01")
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .fee) { start }
        await m.start()
        m.fields.feeType = FeeTypes.monthly
        m.fields.amount = "800000"
        #expect(await m.save())
        #expect(api.calls.filter(writes.contains) == ["fee"])
        #expect(m.errors.isEmpty)

        let info = ClassFormModel(source: api, plan: testPlanClient(), classId: "c1", section: .info) { start }
        await info.start()
        #expect(await !info.save())
        #expect(info.errors == [.capacity])
    }
}
