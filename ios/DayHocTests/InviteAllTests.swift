import Foundation
import Testing
@testable import DayHoc

private let now = ISO8601DateFormatter().date(from: "2026-12-10T02:00:00Z")!

private func guardian(_ id: String, _ status: String, _ invite: String? = nil) -> RosterGuardianDTO {
    RosterGuardianDTO(id: id, fullName: "PH \(id)", inviteStatus: status, latestInvite: invite.map { LatestInviteDTO(id: $0, expiresAt: "2026-12-15T09:00:00+07:00") },
                      relation: "mother")
}

private func item(_ id: String, _ guardians: RosterGuardianDTO...) -> RosterItemDTO {
    RosterItemDTO(studentId: id, fullName: "Em \(id)", studentStatus: "active", inviteStatus: "not_invited", guardians: guardians)
}

private func row(_ student: String, _ state: LinkState, guardian: String? = nil) -> LinkRow {
    let id = guardian ?? "g\(student)"
    return LinkRow(who: Invitee(studentId: student, studentName: "Em \(student)", guardianId: id, guardianName: "PH", relation: "mother", state: .notInvited,
                                invitedDaysAgo: nil, action: .create(guardianId: id)), state: state)
}

private func http(_ status: Int, _ code: String = "X") -> APIError { APIError(kind: .http, status: status, code: code) }

/// Cùng ca với `InviteAllRulesTest` bên Android.
struct InviteAllRulesTests {
    @Test func groupsAndTwoGuardiansAreTwoRows() {
        let p = invitePlan(RosterDTO(items: [
            item("1", guardian("a", "not_invited"), guardian("b", "expired", "ib")), item("2", guardian("c", "invited", "ic")),
            item("3", guardian("d", "activated")), item("4"),
        ]), now: now)
        #expect(p.toCreate.map(\.guardianId) == ["a", "b"])
        #expect(p.toCreate.map(\.action) == [.create(guardianId: "a"), .resend(inviteId: "ib")])
        #expect(p.invited.map(\.guardianId) == ["c"])
        #expect(p.invited[0].invitedDaysAgo == 2)
        #expect(p.invited[0].action == .resend(inviteId: "ic"))
        #expect(p.activatedIds.count == 1)
        #expect(p.noGuardian == [Orphan(id: "4", name: "Em 4")])
    }

    @Test func unsharedCountsUnsureAndNamesEachStudentOnce() {
        let invite = ShareInvite(studentName: "x", url: "u", shortCode: "c")
        let rows = [
            row("1", .ready(invite, shared: nil)), row("1", .ready(invite, shared: nil), guardian: "g1b"), row("2", .ready(invite, shared: .copied)),
            row("3", .unsure), row("4", .failed), row("5", .notCreated),
        ]
        #expect(unshared(rows).count == 3)
        #expect(studentNames(unshared(rows)) == ["Em 1", "Em 3"])
        #expect(rows.filter { canRetry($0.state) }.map(\.who.studentId) == ["3", "4", "5"])
    }

    @MainActor @Test func entryCountsNotActivatedAndHidesWhenSearchingOrReadOnly() async {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(id: "c", name: "Toán", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-12-01")
        api.rosterResult = RosterDTO(items: [
            item("1", guardian("a", "activated"), guardian("b", "expired", "i")), item("2", guardian("c", "invited", "j")), item("3"),
        ])
        let m = ClassDetailModel(source: api, classId: "c") { now }
        #expect(m.inviteAllCount == 0)
        await m.refresh()
        #expect(m.inviteAllCount == 2)
        m.query = "a"
        #expect(m.inviteAllCount == 0)
        m.query = ""
        api.detail?.readOnly = true
        await m.refresh()
        #expect(m.inviteAllCount == 0)
    }

    @Test func rosterWithoutRelationStillDecodes() throws {
        let g = try JSONDecoder().decode(RosterGuardianDTO.self, from: Data(#"{"id":"g","fullName":"PH","inviteStatus":"not_invited","latestInvite":null}"#.utf8))
        #expect(g.relation == "guardian")
    }
}

/// Cùng ca với `InviteAllViewModelTest` bên Android.
@MainActor
struct InviteAllModelTests {
    @MainActor final class Net { var online = true }

    private let api = FakeClassesAPI()
    private let net = Net()

    init() { api.rosterResult = RosterDTO(items: (1...10).map { item("s\($0)", guardian("g\($0)", "not_invited")) }) }

    private func loaded() async -> InviteAllModel {
        let net = net
        let m = InviteAllModel(source: api, classId: "c1", online: { net.online }, now: { now }, pause: {})
        await m.refresh()
        return m
    }

    private func state(_ m: InviteAllModel, _ student: String) -> LinkState? { m.links.first { $0.who.studentId == student }?.state }
    private var invites: [String] { api.calls.filter { $0.hasPrefix("invite") || $0.hasPrefix("resend") } }
    private func ready(_ m: InviteAllModel) -> Int { m.links.filter { isReady($0.state) }.count }
    private func isReady(_ s: LinkState?) -> Bool { if case .ready? = s { true } else { false } }

    @Test func d203FourthFailsNineLinksThenRetryOnlyFourth() async {
        let m = await loaded()
        api.fail = { $0 == "invite:s4" ? http(403) : nil }
        let first = Task { await m.createAll() }
        let second = Task { await m.createAll() }
        await first.value
        await second.value
        #expect(invites == (1...10).map { "invite:s\($0)" })
        #expect(ready(m) == 9)
        #expect(state(m, "s4") == .failed)
        #expect(m.batchRun)
        #expect(m.progress == nil)

        api.fail = { _ in nil }
        api.clearCalls()
        await m.retryAll()
        #expect(invites == ["invite:s4"])
        #expect(m.links.map(\.who.studentId) == (1...10).map { "s\($0)" })
        #expect(unshared(m.links).count == 10)
    }

    @Test func reloadsRosterBeforeCreating() async {
        let m = await loaded()
        api.rosterResult = RosterDTO(items: [item("s1", guardian("g1", "activated")), item("s2", guardian("g2", "expired", "i2"))])
        await m.createAll()
        #expect(invites == ["resend:i2"])
    }

    @Test func reloadFailingCreatesNothing() async {
        let m = await loaded()
        api.fail = { _ in APIError(kind: .offline) }
        await m.createAll()
        #expect(invites.isEmpty)
        #expect(!m.busy)
        #expect(!m.batchRun)
        #expect(m.toCreate.count == 10)
    }

    @Test func lostReplyResendsOnceWithSameKeyThenUnsure() async {
        api.rosterResult = RosterDTO(items: [item("s1", guardian("g1", "not_invited")), item("s2", guardian("g2", "not_invited"))])
        let m = await loaded()
        api.fail = { $0 == "invite:s1" ? APIError(kind: .timeout) : nil }
        await m.createAll()
        #expect(invites == ["invite:s1", "invite:s1", "invite:s2"])
        #expect(state(m, "s1") == .unsure)
        #expect(isReady(state(m, "s2")))

        // 429 lúc tạo lại không xóa được chỗ chưa rõ.
        api.fail = { $0 == "invite:s1" ? http(429, "RATE_LIMITED") : nil }
        await m.retryAll()
        #expect(state(m, "s1") == .unsure)
        api.fail = { _ in nil }
        await m.create(m.links[0].who)
        #expect(isReady(state(m, "s1")))
        #expect(Set(api.inviteKeys.prefix(2) + api.inviteKeys.suffix(2)).count == 1)
    }

    @Test func rateLimitAndOfflineStopTheRest() async {
        let m = await loaded()
        api.fail = { $0 == "invite:s3" ? http(429, "RATE_LIMITED") : nil }
        await m.createAll()
        #expect(invites.count == 3)
        #expect(m.links.filter { $0.state == .notCreated }.count == 8)
        #expect(m.message == String(localized: "invite.rateLimited"))

        api.clearCalls()
        let net = net
        // `fail` chạy ngoài luồng chính.
        api.fail = {
            if $0 == "invite:s5" { DispatchQueue.main.sync { MainActor.assumeIsolated { net.online = false } } }
            return nil
        }
        await m.retryAll()
        #expect(invites == ["invite:s3", "invite:s4", "invite:s5"])
        #expect(m.links.filter { $0.state == .notCreated }.count == 5)
        #expect(ready(m) == 5)
    }

    @Test func leavingWhileCreatingStopsAfterCurrentLink() async {
        let m = await loaded()
        api.fail = {
            if $0 == "invite:s2" { DispatchQueue.main.sync { MainActor.assumeIsolated { m.stop() } } }
            return nil
        }
        await m.createAll()
        #expect(invites.count == 2)
        #expect(ready(m) == 2)
        #expect(m.links.filter { $0.state == .notCreated }.count == 8)
        #expect(!m.busy)
    }

    @Test func conflictAndPlanLimitSayWhyWithoutButton() async {
        let m = await loaded()
        api.fail = { $0 == "invite:s1" ? http(409, "CONFLICT_STALE") : $0 == "invite:s2" ? http(402, "READONLY_PLAN_LIMIT") : nil }
        await m.createAll()
        #expect(state(m, "s1") == .activated)
        #expect(state(m, "s2") == .readOnly)
        #expect(m.retryable.isEmpty)
    }

    @Test func leftStudentFamilyAccessEndedSkipsAndContinues() async {
        api.rosterResult = RosterDTO(items: [
            item("s1", guardian("g1", "not_invited")),
            item("s2", guardian("g2", "expired", "i2")),
            item("s3", guardian("g3", "not_invited")),
            item("s4", guardian("g4", "not_invited")),
        ])
        let m = await loaded()
        api.fail = { [api] call in
            switch call {
            case "invite:s1", "resend:i2": api.conflict("family_access_ended")
            case "invite:s3": api.conflict("ly_do_la")
            default: nil
            }
        }
        await m.createAll()
        #expect(state(m, "s1") == .familyEnded)
        #expect(state(m, "s2") == .familyEnded)
        #expect(state(m, "s3") == .activated, "lý do lạ như cũ")
        #expect(isReady(state(m, "s4")))
        #expect(m.retryable.isEmpty, "không có nút tạo lại")
        #expect(unshared(m.links).count == 1)
    }

    @Test func closingTheSheetIsNotSharing() async {
        api.rosterResult = RosterDTO(items: [item("s1", guardian("g1", "not_invited"))])
        let m = await loaded()
        await m.createAll()
        m.openShare("g1")
        m.closeShare()
        #expect(unshared(m.links).count == 1)
        m.openShare("g1")
        m.shared("g1", .copied)
        m.closeShare()
        #expect(unshared(m.links).isEmpty)
        if case .ready(_, let way)? = state(m, "s1") { #expect(way == .copied) } else { Issue.record("phải có link") }
    }

    @Test func renewingInvitedOnlyTouchesThatRow() async {
        api.rosterResult = RosterDTO(items: [
            item("s1", guardian("g1", "invited", "i1")), item("s2", guardian("g2", "not_invited")), item("s3", guardian("g3", "invited", "i3")),
        ])
        let m = await loaded()
        await m.create(m.invited[0])
        #expect(invites == ["resend:i1"])
        #expect(m.invited.map(\.guardianId) == ["g3"])
        #expect(m.toCreate.map(\.guardianId) == ["g2"])
        #expect(!m.batchRun)
        // Màn dựng lại từ đầu: không còn link nào, chỉ còn đường tạo mới.
        let again = await loaded()
        #expect(again.links.isEmpty)
        #expect(again.invited.map(\.guardianId) == ["g1", "g3"])
    }

    @Test func firstLoadErrorCanRetry() async {
        api.fail = { _ in APIError(kind: .offline) }
        let m = await loaded()
        #expect(m.failed)
        api.fail = { _ in nil }
        await m.refresh()
        #expect(!m.failed)
        #expect(m.toCreate.count == 10)
    }

    private func unsureS1() async -> InviteAllModel {
        api.rosterResult = RosterDTO(items: [item("s1", guardian("g1", "not_invited"))])
        let m = await loaded()
        api.fail = { $0 == "invite:s1" ? APIError(kind: .timeout) : nil }
        await m.createAll()
        #expect(state(m, "s1") == .unsure)
        api.clearCalls()
        return m
    }

    @Test func unsureThenConflictIsNotActivatedAndRetryMakesNewLink() async {
        let m = await unsureS1()
        // Server đã tạo link ở lần mất phản hồi.
        api.rosterResult = RosterDTO(items: [item("s1", guardian("g1", "invited", "i1"))])
        api.fail = { $0 == "invite:s1" ? http(409, "CONFLICT_STALE") : nil }
        await m.retryAll()
        #expect(state(m, "s1") == .failed)
        await m.retryAll()
        #expect(invites == ["invite:s1", "resend:i1"])
        #expect(isReady(state(m, "s1")))
        #expect(Set(api.inviteKeys).count == 2)
    }

    @Test func unsureStaysUnsureOnCertainErrors() async {
        let m = await unsureS1()
        for e in [http(402, "READONLY_PLAN_LIMIT"), http(403, "FORBIDDEN"), http(404, "NOT_FOUND")] {
            api.fail = { $0 == "invite:s1" ? e : nil }
            await m.retryAll()
            #expect(state(m, "s1") == .unsure)
        }
        #expect(unshared(m.links).count == 1)
        // Gia đình hết quyền xem: link lần trước có tạo ra cũng không dùng được, không còn gì để giữ.
        api.fail = { [api] in $0 == "invite:s1" ? api.conflict("family_access_ended") : nil }
        await m.retryAll()
        #expect(state(m, "s1") == .familyEnded)
        #expect(unshared(m.links).isEmpty)
    }

    @Test func retryReconcilesWithRoster() async {
        api.rosterResult = RosterDTO(items: (1...4).map { item("s\($0)", guardian("g\($0)", "not_invited")) })
        let m = await loaded()
        api.fail = { $0.hasPrefix("invite") ? http(403) : nil }
        await m.createAll()
        api.fail = { _ in nil }
        api.clearCalls()
        api.rosterResult = RosterDTO(items: [
            item("s1", guardian("g1", "invited", "i1")), item("s2"), item("s3", guardian("g3", "activated")), item("s4", guardian("g4", "not_invited")),
        ])
        await m.retryAll()
        #expect(api.calls == ["roster", "invite:s4"])
        #expect(m.links.map(\.who.studentId) == ["s3", "s4"])
        #expect(state(m, "s3") == .activated)
        #expect(m.invitedElsewhere.map(\.guardianId) == ["g1"])
        #expect(m.message == String(localized: "inviteAll.elsewhere"))

        // Bấm "Tạo link mới" sau khi đã thấy: làm theo.
        await m.create(m.invitedElsewhere[0])
        #expect(api.calls.last == "resend:i1")
        #expect(m.invitedElsewhere.isEmpty)
    }

    @Test func retryWithRosterFailingKeepsRow() async {
        let m = await unsureS1()
        api.fail = { _ in APIError(kind: .offline) }
        await m.retryAll()
        #expect(invites.isEmpty)
        #expect(state(m, "s1") == .unsure)
        #expect(!m.busy)
        #expect(m.message == String(localized: "today.refreshFailed"))
    }
}
