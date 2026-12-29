import Foundation
import Testing
@testable import DayHoc

private let now = ISO8601DateFormatter().date(from: "2026-12-10T02:00:00Z")!

private func guardian(_ id: String, _ status: String, invite: String? = nil, expires: String = "2026-12-15T09:00:00+07:00") -> RosterGuardianDTO {
    RosterGuardianDTO(id: id, fullName: "PH \(id)", inviteStatus: status, latestInvite: invite.map { LatestInviteDTO(id: $0, expiresAt: expires) })
}

private func item(_ id: String, _ name: String, _ status: String, _ guardians: [RosterGuardianDTO], paused: Bool = false, fee: Bool = false) -> RosterItemDTO {
    RosterItemDTO(studentId: id, fullName: name, studentStatus: paused ? "paused" : "active", inviteStatus: status, guardians: guardians, customFee: fee)
}

// Cùng ca với ClassDetailRulesTest bên Android.
struct ClassDetailRulesTests {
    @Test func inviteButtonFollowsGuardianState() {
        #expect(toStudentRow(item("s1", "Lê Chi", "not_invited", [guardian("g1", "not_invited")]), now: now).action == .create(guardianId: "g1"))
        #expect(toStudentRow(item("s2", "An", "not_invited", []), now: now).action == .noGuardian)
        // Hết hạn: gửi lại bằng lời mời cũ, ưu tiên hơn phụ huynh chưa mời.
        let expired = item("s3", "Nam", "expired", [guardian("g2", "not_invited"), guardian("g3", "expired", invite: "inv3")])
        #expect(toStudentRow(expired, now: now).action == .resend(inviteId: "inv3"))
        #expect(toStudentRow(item("s4", "Bình", "invited", [guardian("g4", "invited", invite: "inv4")]), now: now).action == nil)
        #expect(toStudentRow(item("s5", "Dũng", "activated", [guardian("g5", "activated")]), now: now).action == nil)
    }

    @Test func daysSinceInviteCountFromSevenDayExpiry() {
        // Hạn 15/12 09:00 (+07) → tạo 08/12 09:00; tới 10/12 09:00 (+07) là 2 ngày.
        #expect(toStudentRow(item("s", "B", "invited", [guardian("g", "invited", invite: "i")]), now: now).invitedDaysAgo == 2)
        let fresh = guardian("g", "invited", invite: "i", expires: "2026-12-17T08:00:00+07:00")
        #expect(toStudentRow(item("s", "B", "invited", [fresh]), now: now).invitedDaysAgo == 0)
        #expect(toStudentRow(item("s", "B", "activated", [guardian("g", "activated")]), now: now).invitedDaysAgo == nil)
    }

    @Test func searchFoldsDiacriticsAndFiltersNotActivated() {
        let rows = [
            toStudentRow(item("1", "Nguyễn An", "activated", []), now: now),
            toStudentRow(item("2", "Trần Bình", "invited", []), now: now),
            toStudentRow(item("3", "Đỗ Hà", "not_invited", []), now: now),
        ]
        #expect(filterRows(rows, query: "nguyen", notActivatedOnly: false).map(\.id) == ["1"])
        #expect(filterRows(rows, query: " do ha ", notActivatedOnly: false).map(\.id) == ["3"])
        #expect(filterRows(rows, query: "", notActivatedOnly: true).map(\.id) == ["2", "3"])
        #expect(filterRows(rows, query: "xyz", notActivatedOnly: false).isEmpty)
        let paused = toStudentRow(item("4", "X", "activated", [], paused: true, fee: true), now: now)
        #expect(paused.paused && paused.customFee)
    }

    @Test func infoAndFeeSubtitlesOnSettingsTab() {
        var base = ClassEditDTO(id: "c", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01")
        base.capacity = 20
        #expect(infoLine(base, withCapacity: true) == "Toán · Khối 9 · Tại chỗ · tối đa 20 HS")
        #expect(infoLine(base, withCapacity: false) == "Toán · Khối 9 · Tại chỗ")
        let online = ClassEditDTO(id: "c", name: "Toán 9A", subject: "Toán", grade: 9, mode: "online", startDate: "2026-12-01")
        #expect(infoLine(online, withCapacity: true) == "Toán · Khối 9 · Online")

        #expect(feeLine(base, withType: true) == "Chưa đặt học phí")
        var per = base
        per.feeType = FeeTypes.perSession
        per.feeAmount = 200_000
        per.feeRules = FeeRulesDTO(chargeUnexcused: false)
        #expect(feeLine(per, withType: true) == "Theo buổi · 200.000 đ/buổi · tính tiền cả buổi vắng có phép")
        #expect(feeLine(per, withType: false) == "200.000 đ/buổi · tính tiền cả buổi vắng có phép")
        var monthly = base
        monthly.feeType = FeeTypes.monthly
        monthly.feeAmount = 1_500_000
        #expect(feeLine(monthly, withType: true) == "Theo tháng · 1.500.000 đ/tháng")
        var course = base
        course.feeType = FeeTypes.course
        course.feeAmount = 4_800_000
        course.feeRules = FeeRulesDTO(installments: 3)
        #expect(feeLine(course, withType: true) == "Trọn khóa · 4.800.000 đ/khóa · 3 đợt")
    }

    @Test func parentNoticeSummaryFollowsFigmaOrder() {
        let all = NotificationSettingsDTO()
        #expect(noticeSummary(all) == "Đang bật cả 5 loại")
        var dunning = all
        dunning.dunning = false
        #expect(noticeSummary(dunning) == "4/5 loại đang bật · đã tắt: Nhắc nợ")
        // Liệt kê theo thứ tự hàng ở I18, không theo thứ tự tắt.
        var two = all
        two.schedule = false
        two.grade = false
        #expect(noticeSummary(two) == "3/5 loại đang bật · đã tắt: Điểm mới, Đổi lịch")
        var none = all
        for n in ParentNotice.allCases { none[n] = false }
        #expect(noticeSummary(none) == "Đã tắt cả 5 loại")
        // Loại "Bài tập" (`homework`) đã tắt trên máy chủ không lọt vào tóm tắt (L18).
        let hidden = try? JSONDecoder().decode(NotificationSettingsDTO.self, from: Data(#"{"homework":false}"#.utf8))
        #expect(hidden.map(noticeSummary) == "Đang bật cả 5 loại")
        #expect(ParentNotice.allCases.map(\.rawValue) == ["absence", "grade", "invoice", "dunning", "schedule"])
    }

    @Test func onlyTurningInvoiceOffNeedsConfirmation() {
        #expect(confirmsNotice(.invoice, false))
        #expect(!confirmsNotice(.invoice, true))
        for n in ParentNotice.allCases where n != .invoice {
            #expect(!confirmsNotice(n, false))
            #expect(!confirmsNotice(n, true))
        }
    }

    @Test func feeOnSummaryCard() {
        let base = ClassEditDTO(id: "c", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01")
        #expect(feeSummary(base) == nil)
        var per = base
        per.feeType = FeeTypes.perSession
        per.feeAmount = 200_000
        per.feeRules = FeeRulesDTO(chargeUnexcused: false)
        let p = feeSummary(per)
        #expect(p?.excused == true && p?.unexcused == false)
        #expect(p?.installments == 1)
        var course = base
        course.feeType = FeeTypes.course
        course.feeAmount = 4_800_000
        course.feeRules = FeeRulesDTO(installments: 3)
        #expect(feeSummary(course)?.installments == 3)
    }

    @Test func feeSheetOldToNewAndPeriod() {
        let change = FeeChangeDTO(
            before: FeeSnapshotDTO(feeType: FeeTypes.perSession, feeAmount: 200_000, feeRules: FeeRulesDTO()),
            after: FeeSnapshotDTO(feeType: FeeTypes.monthly, feeAmount: 800_000, feeRules: FeeRulesDTO()),
            appliesFromPeriod: "2027-01",
            overrideCount: 3
        )
        let lines = feeChangeLines(change)
        #expect(lines.title == "Theo buổi → Theo tháng")
        #expect(lines.detail == "200.000 đ/buổi · tính tiền cả buổi vắng → 800.000 đ/tháng")
        // Cùng kiểu: một tên; lớp chưa có học phí: "Chưa đặt học phí" ở vế cũ.
        let same = FeeChangeDTO(before: FeeSnapshotDTO(feeType: FeeTypes.monthly, feeAmount: 700_000), after: change.after, appliesFromPeriod: "2027-01")
        #expect(feeChangeLines(same).title == "Theo tháng")
        let none = FeeChangeDTO(before: FeeSnapshotDTO(), after: change.after, appliesFromPeriod: "2027-01")
        #expect(feeChangeLines(none).detail == "Chưa đặt học phí → 800.000 đ/tháng")
        // Kỳ dạng YYYY-MM hiện MM/YYYY, kể cả kỳ đã qua; kỳ trước qua năm.
        #expect(periodLabel("2027-01") == "01/2027")
        #expect(periodLabel("2027-01", monthsBack: 1) == "12/2026")
        #expect(periodLabel("2025-03") == "03/2025")
        #expect(periodLabel("abc") == "abc")
    }

    @Test func readOnlyClassLocksEditing() {
        let base = ClassEditDTO(id: "c", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01")
        #expect(editable(base))
        var ro = base
        ro.readOnly = true
        ro.readOnlyReason = "plan_limit"
        #expect(!editable(ro))
    }

    @Test func dtoDecodesOldAndNewServer() throws {
        let base = #""id":"c1","name":"A","subject":"T","grade":9,"mode":"offline","startDate":"2026-12-01""#
        let old = try JSONDecoder().decode(ClassEditDTO.self, from: Data("{\(base)}".utf8))
        #expect(old.firstAttendedOn == nil)
        #expect(!old.readOnly)
        #expect(old.feeChange == nil)
        let json = "{\(base),\"firstAttendedOn\":\"2026-12-03\",\"readOnly\":true,\"readOnlyReason\":\"plan_limit\","
            + #""feeChange":{"before":{"feeType":null,"feeAmount":null,"feeRules":null},"#
            + #""after":{"feeType":"monthly","feeAmount":800000,"feeRules":{"deductCancelled":true}},"#
            + #""appliesFromPeriod":"2027-01","overrideCount":2}}"#
        let new = try JSONDecoder().decode(ClassEditDTO.self, from: Data(json.utf8))
        #expect(new.firstAttendedOn == "2026-12-03")
        #expect(new.readOnly)
        #expect(new.readOnlyReason == "plan_limit")
        #expect(new.feeChange?.after == FeeSnapshotDTO(feeType: "monthly", feeAmount: 800_000, feeRules: FeeRulesDTO(deductCancelled: true)))
        #expect(new.feeChange?.overrideCount == 2)

        let oldRules = try JSONDecoder().decode(ScheduleRulesResultDTO.self, from: Data(#"{"rules":[],"sessionsGenerated":3,"sessionsRemoved":0}"#.utf8))
        #expect(oldRules.impact == nil)
        let impact = try #require(try JSONDecoder().decode(ScheduleRulesResultDTO.self, from: Data((
            #"{"rules":[],"sessionsGenerated":0,"sessionsRemoved":0,"impact":{"sessionsChanged":6,"sessionsRemoved":0,"sessionsAdded":0,"#
                + #""sessionsKept":2,"firstAffectedOn":"2026-12-16","parentsToNotify":18}}"#
        ).utf8)).impact)
        #expect(impact == ScheduleImpactDTO(sessionsChanged: 6, sessionsKept: 2, firstAffectedOn: "2026-12-16", parentsToNotify: 18))
        #expect(impact.changesAnything)
        #expect(!ScheduleImpactDTO(sessionsKept: 4).changesAnything)
    }
}

// Cùng ca với ClassDetailViewModelTest bên Android.
@MainActor
struct ClassDetailModelTests {
    private func api() -> FakeClassesAPI {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01")
        api.rosterResult = RosterDTO(items: [
            item("s1", "Lê Chi", "not_invited", [guardian("g1", "not_invited")]),
            item("s2", "An", "not_invited", []),
            item("s3", "Nam", "expired", [guardian("g3", "expired", invite: "inv3")]),
            item("s4", "Dũng", "activated", [guardian("g4", "activated")]),
        ])
        return api
    }

    @Test func loadsClassAndRosterCountsNotActivated() async {
        let m = ClassDetailModel(source: api(), classId: "c1") { now }
        await m.refresh()
        #expect(m.detail?.name == "Toán 9A")
        #expect(m.rows.count == 4)
        #expect(m.notActivatedCount == 3)
        m.notActivatedOnly = true
        #expect(m.visible.map(\.id) == ["s1", "s2", "s3"])
    }

    @Test func inviteCreatesLinkThenSharesAndReloads() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        await m.invite(m.rows[0])
        #expect(api.invites.last?.guardianId == "g1")
        #expect(m.share == ShareInvite(studentName: "Lê Chi", url: "https://dayhoc.app/i#t=abc", shortCode: "7K3QZ9XM"))
        #expect(m.message == String(localized: "classDetail.inviteCreated"))
        #expect(api.calls.filter { $0 == "roster" }.count == 2)
        #expect(m.inviting.isEmpty)

        await m.invite(m.rows[2])
        #expect(api.calls.contains("resend:inv3"))
    }

    @Test func noGuardianOnlyWarnsAndStaleReloads() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        await m.invite(m.rows[1])
        #expect(m.message == String(localized: "classDetail.noGuardian"))
        #expect(!api.calls.contains { $0.hasPrefix("invite:") })

        api.fail = { $0 == "invite:s1" ? APIError(kind: .http, status: 409, code: "CONFLICT_STALE") : nil }
        await m.invite(m.rows[0])
        #expect(m.message == String(localized: "classDetail.inviteStale"))
        #expect(m.share == nil)
        #expect(api.calls.filter { $0 == "roster" }.count == 2)

        api.fail = { $0 == "invite:s1" ? api.conflict("family_access_ended") : nil }
        await m.invite(m.rows[0])
        #expect(m.message == String(localized: "invite.familyEnded \(m.rows[0].name)"))
    }

    @Test func noticeToggleSendsOnlyChangedKeyAndRevertsOnError() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        await m.setNotice(.dunning, false)
        #expect(m.detail?.notificationSettings.dunning == false)
        #expect(api.jsonBodies.last == noticeBody(.dunning, false))
        #expect(api.jsonBodies.last?["notificationSettings"] == .object(["dunning": .bool(false)]))

        api.fail = { $0 == "notify" ? APIError(kind: .offline) : nil }
        await m.setNotice(.absence, false)
        #expect(m.detail?.notificationSettings.absence == true)
        #expect(m.detail?.notificationSettings.dunning == false)
        #expect(m.message == String(localized: "error.offline"))
    }

    @Test func readOnlyPlanWarnsAndRevertsSwitch() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        api.fail = { $0 == "notify" ? APIError(kind: .http, status: 402, code: "READONLY_PLAN_LIMIT") : nil }
        await m.setNotice(.grade, false)
        #expect(m.detail?.notificationSettings.grade == true)
        #expect(m.message == String(localized: "classSettings.readOnly"))
    }

    @Test func archiveFromSettingsTab() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        await m.archive()
        #expect(api.calls.contains("archive"))
        #expect(m.archived)
    }

    @Test func notificationSettingsMissingKeysDefaultOn() throws {
        let json = #"{"id":"c1","name":"A","subject":"T","grade":9,"mode":"offline","startDate":"2026-12-01","notificationSettings":{"grade":false}}"#
        let d = try JSONDecoder().decode(ClassEditDTO.self, from: Data(json.utf8))
        #expect(d.notificationSettings.grade == false)
        #expect(d.notificationSettings.absence)
    }

    @Test func reminderSendsMinutesOrNullAndDigestRevertsOnError() async {
        let api = api()
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        #expect(m.detail?.reminderMinutes == 60)
        await m.setReminder(30)
        #expect(api.jsonBodies.last?["reminderMinutes"] == .int(30))
        await m.setReminder(nil)
        #expect(api.jsonBodies.last?["reminderMinutes"] == .null)
        #expect(m.detail?.reminderMinutes == nil)

        api.fail = { $0 == "digest" ? APIError(kind: .offline) : nil }
        await m.setWeeklyDigest(false)
        #expect(m.detail?.weeklyDigest == true)
        #expect(m.message == String(localized: "error.offline"))
    }

    @Test func patchesRunOneAtATimeFailedEarlierDoesNotUndoLaterSuccess() async {
        let api = api()
        let gate = Gate()
        api.hold = { _ in await gate.wait() }
        var notifies = 0
        api.fail = { name in
            guard name == "notify" else { return nil }
            notifies += 1
            return notifies == 1 ? APIError(kind: .offline) : nil
        }
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        let off = Task { await m.setNotice(.dunning, false) }
        await gate.arrived(1)
        let on = Task { await m.setNotice(.dunning, true) }
        while m.detail?.notificationSettings.dunning != true { await Task.yield() }
        #expect(api.jsonBodies.count == 1) // lệnh sau chờ lệnh trước
        await gate.open()
        await off.value
        await on.value
        #expect(api.calls.filter { $0 == "notify" }.count == 2)
        #expect(m.detail?.notificationSettings.dunning == true)
        #expect(m.message == String(localized: "error.offline"))
    }

    @Test func failedPatchDoesNotRevertWhenFieldChangedBackAndForth() async {
        let api = api()
        let gate = Gate()
        api.hold = { _ in await gate.wait() }
        var digests = 0
        api.fail = { name in
            guard name == "digest" else { return nil }
            digests += 1
            return digests == 1 ? APIError(kind: .offline) : nil
        }
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        let a = Task { await m.setWeeklyDigest(false) }
        await gate.arrived(1)
        let b = Task { await m.setWeeklyDigest(true) }
        while m.detail?.weeklyDigest != true { await Task.yield() }
        let c = Task { await m.setWeeklyDigest(false) }
        while m.detail?.weeklyDigest != false { await Task.yield() }
        await gate.open()
        await a.value
        await b.value
        await c.value
        #expect(api.calls.filter { $0 == "digest" }.count == 3)
        #expect(m.detail?.weeklyDigest == false)
    }

    @Test func bothFailRevertsToServerValueAndRefreshKeepsPendingValue() async {
        let api = api()
        let gate = Gate()
        api.hold = { _ in await gate.wait() }
        api.fail = { $0 == "reminder" ? APIError(kind: .offline) : nil }
        let m = ClassDetailModel(source: api, classId: "c1") { now }
        await m.refresh()
        let a = Task { await m.setReminder(30) }
        await gate.arrived(1)
        let b = Task { await m.setReminder(15) }
        while m.detail?.reminderMinutes != 15 { await Task.yield() }
        await m.refresh() // server vẫn 60: không đè giá trị đang gửi
        #expect(m.detail?.reminderMinutes == 15)
        await gate.open()
        await a.value
        await b.value
        #expect(m.detail?.reminderMinutes == 60)
    }

    @Test func reminderMissingKeyDefaults60NullMeansOff() throws {
        let base = #""id":"c1","name":"A","subject":"T","grade":9,"mode":"offline","startDate":"2026-12-01""#
        let missing = try JSONDecoder().decode(ClassEditDTO.self, from: Data("{\(base)}".utf8))
        #expect(missing.reminderMinutes == 60)
        #expect(missing.weeklyDigest)
        let off = try JSONDecoder().decode(ClassEditDTO.self, from: Data("{\(base),\"reminderMinutes\":null,\"weeklyDigest\":false}".utf8))
        #expect(off.reminderMinutes == nil)
        #expect(!off.weeklyDigest)
    }
}
