import Foundation
import Testing
@testable import DayHoc

private let start = parseIsoDate("2026-12-01")!
private let writes: Set<String> = ["info", "rules", "rules:dry", "fee", "fee:dry"]

private func detail(firstAttendedOn: String? = nil) -> ClassEditDTO {
    ClassEditDTO(
        id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", location: "12 Trần Phú", startDate: "2026-12-01",
        feeType: FeeTypes.perSession, feeAmount: 200_000,
        scheduleRules: [ClassRuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)],
        firstAttendedOn: firstAttendedOn
    )
}

private let feeChange = FeeChangeDTO(
    before: FeeSnapshotDTO(feeType: FeeTypes.perSession, feeAmount: 200_000, feeRules: FeeRulesDTO()),
    after: FeeSnapshotDTO(feeType: FeeTypes.monthly, feeAmount: 800_000, feeRules: FeeRulesDTO()),
    appliesFromPeriod: "2027-01",
    overrideCount: 3
)

private extension FakeClassesAPI {
    var writeCalls: [String] { calls.filter(writes.contains) }
}

// Xem trước tác động khi sửa lịch (J03→J04), học phí (J05→J06), khóa ngày bắt đầu (J02).
// Cùng ca với ClassImpactViewModelTest bên Android.
@MainActor
struct ClassImpactModelTests {
    private func open(_ api: FakeClassesAPI, _ section: ClassSection?) async -> ClassFormModel {
        let m = ClassFormModel(source: api, plan: testPlanClient(), classId: section == nil ? nil : "c1", section: section) { start }
        await m.start()
        return m
    }

    @Test func scheduleDryRunOpensSheetConfirmSendsSameRules() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.impact = ScheduleImpactDTO(sessionsChanged: 6, sessionsKept: 2, firstAffectedOn: "2026-12-16", parentsToNotify: 18)
        let m = await open(api, .schedule)
        var row = m.fields.rows[0]
        row.start = "18:00"
        m.updateRow(0, row)
        await m.save()
        #expect(api.writeCalls == ["rules:dry"])
        let rules = [RuleDTO(weekday: 1, startTime: "18:00", durationMin: 90)]
        #expect(api.rulesRequests.last == RulesRequest(rules: rules, dryRun: true))
        #expect(api.writeKeys.last == .some(nil)) // chạy thử không gửi Idempotency-Key
        #expect(m.schedulePreview?.sessionsChanged == 6)
        #expect(m.done == nil)

        // Lần thật mất mạng: bấm lại dùng lại khóa, không chạy thử lại.
        var fail = true
        api.fail = { $0 == "rules" && fail ? APIError(kind: .offline) : nil }
        await m.confirmSchedule()
        #expect(m.schedulePreview == nil)
        #expect(m.done == nil)
        fail = false
        await m.save()
        #expect(api.writeCalls == ["rules:dry", "rules", "rules"])
        #expect(api.rulesRequests.last == RulesRequest(rules: rules))
        let keys = api.writeKeys.suffix(2)
        #expect(keys.first! != nil)
        #expect(keys.first == keys.last)
        #expect(m.done == .saved)
    }

    @Test func scheduleWithoutChangedSessionsSavesDirectly() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.impact = ScheduleImpactDTO(sessionsKept: 3)
        let m = await open(api, .schedule)
        var row = m.fields.rows[0]
        row.duration = 120
        m.updateRow(0, row)
        await m.save()
        #expect(api.writeCalls == ["rules:dry", "rules"])
        #expect(m.schedulePreview == nil)
        #expect(m.done == .saved)
    }

    @Test func closingScheduleSheetWritesNothing() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.impact = ScheduleImpactDTO(sessionsRemoved: 2, firstAffectedOn: "2026-12-16")
        let m = await open(api, .schedule)
        m.removeRow(m.fields.rows[0].id)
        await m.save()
        m.dismissPreview()
        #expect(api.writeCalls == ["rules:dry"])
        #expect(m.schedulePreview == nil)
        #expect(!m.saving)
    }

    @Test func feeDryRunOpensSheetKeepsOverridesByDefault() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.feeChange = feeChange
        let m = await open(api, .fee)
        m.fields.feeType = FeeTypes.monthly
        m.fields.amount = "800000"
        await m.save()
        #expect(api.writeCalls == ["fee:dry"])
        let body = JSONBody([
            "feeType": .string("monthly"), "feeAmount": .int(800_000), "feeRules": .object(["deductCancelled": .bool(false)]),
        ])
        var dry = body
        dry.fields["dryRun"] = .bool(true)
        #expect(api.jsonBodies.last == dry)
        #expect(api.writeKeys.last == .some(nil))
        #expect(m.feePreview == feeChange)
        #expect(!m.clearOverrides)

        await m.confirmFee()
        #expect(api.writeCalls == ["fee:dry", "fee"])
        #expect(api.jsonBodies.last == body)
        #expect(api.writeKeys.last! != nil)
        #expect(m.done == .saved)
    }

    @Test func choosingClearSendsFeeOverridesClear() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.feeChange = feeChange
        let m = await open(api, .fee)
        m.fields.amount = "250000"
        await m.save()
        m.clearOverrides = true
        await m.confirmFee()
        #expect(api.writeCalls == ["fee:dry", "fee"])
        #expect(api.jsonBodies.last == JSONBody([
            "feeType": .string("per_session"), "feeAmount": .int(250_000),
            "feeRules": .object(["chargeExcused": .bool(true), "chargeUnexcused": .bool(true)]),
            "feeOverrides": .string("clear"),
        ]))
    }

    @Test func noFeeChangeFromServerSavesDirectly() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        let m = await open(api, .fee)
        m.fields.amount = "250000"
        await m.save()
        #expect(api.writeCalls == ["fee:dry", "fee"])
        #expect(m.feePreview == nil)
        #expect(m.done == .saved)
    }

    @Test func createClassNeverDryRuns() async {
        let api = FakeClassesAPI()
        api.impact = ScheduleImpactDTO(sessionsAdded: 8, firstAffectedOn: "2026-12-01")
        api.feeChange = feeChange
        let m = await open(api, nil)
        m.fields.name = "Toán 9A"
        m.fields.subject = "Toán"
        m.fields.grade = 9
        m.fields.location = "12 Trần Phú"
        m.fields.amount = "150000"
        var row = m.fields.rows[0]
        row.weekday = 1
        m.updateRow(0, row)
        await m.save()
        #expect(api.writeCalls == ["rules", "fee"])
        #expect(m.done == .created)
    }

    @Test func attendedClassLocksStartDate() async {
        let api = FakeClassesAPI()
        api.detail = detail(firstAttendedOn: "2026-12-03")
        #expect(await open(api, .info).startLocked)

        api.detail = detail()
        #expect(await !open(api, .info).startLocked)
    }

    @Test func classHasAttendance409LocksFieldAndRestoresDate() async {
        let api = FakeClassesAPI()
        api.detail = detail()
        api.fail = { $0 == "info" ? APIError(kind: .http, status: 409, code: "CLASS_HAS_ATTENDANCE") : nil }
        let m = await open(api, .info)
        m.fields.startDate = Calendar(identifier: .gregorian).date(byAdding: .day, value: 7, to: start)
        await m.save()
        #expect(m.startLocked)
        #expect(m.fields.startDate == start)
        #expect(m.message == String(localized: "classForm.startLocked"))
        #expect(m.done == nil)
    }
}

// Cùng ca với ClassReadOnlyViewModelTest bên Android.
@MainActor
struct ClassReadOnlyModelTests {
    @Test func readOnlyClassSkipsWritesWarnsArchiveStillWorks() async {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(
            id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01",
            readOnly: true, readOnlyReason: "plan_limit"
        )
        api.rosterResult = RosterDTO(items: [
            RosterItemDTO(
                studentId: "s1", fullName: "Lê Chi", studentStatus: "active", inviteStatus: "not_invited",
                guardians: [RosterGuardianDTO(id: "g1", fullName: "PH", inviteStatus: "not_invited")]
            ),
        ])
        let m = ClassDetailModel(source: api, classId: "c1")
        await m.refresh()
        await m.invite(m.rows[0])
        await m.setWeeklyDigest(false)
        await m.setReminder(30)
        await m.setNotice(.invoice, false)
        #expect(!api.calls.contains { $0.hasPrefix("invite") || ["digest", "reminder", "notify"].contains($0) })
        #expect(m.message == String(localized: "classSettings.readOnly"))
        #expect(m.detail?.weeklyDigest == true)

        m.upgrade()
        #expect(m.message == String(localized: "coming.soon"))

        await m.archive()
        #expect(api.calls.contains("archive"))
    }
}
