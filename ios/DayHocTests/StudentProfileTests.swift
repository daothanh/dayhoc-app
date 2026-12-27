import Foundation
import Testing
@testable import DayHoc

private let now = ISO8601DateFormatter().date(from: "2026-12-10T02:00:00Z")!

private func guardian(_ id: String, _ status: String, invite: String? = nil, expires: String = "2026-12-15T09:00:00+07:00") -> GuardianDTO {
    GuardianDTO(id: id, fullName: "PH \(id)", relation: "mother", phone: "0900000000", inviteStatus: status,
                latestInvite: invite.map { LatestInviteDTO(id: $0, expiresAt: expires) })
}

private func enrollment(_ id: String, _ className: String, leftOn: String? = nil, override: Int? = nil, classFee: Int? = nil, feeType: String? = nil) -> StudentProfileEnrollmentDTO {
    StudentProfileEnrollmentDTO(enrollmentId: id, className: className, subject: "Toán", leftOn: leftOn, feeType: feeType,
                                classFeeAmount: classFee, feeOverrideAmount: override)
}

private func profile(guardians: [GuardianDTO] = [], enrollments: [StudentProfileEnrollmentDTO] = []) -> StudentProfileDTO {
    StudentProfileDTO(id: "s1", fullName: "Lê Chi", status: "active", guardians: guardians, enrollments: enrollments,
                      receivables: makeDebt(net: 0, invoices: [], oldest: nil, days: 0, classes: []))
}

// Cùng ca với StudentProfileRulesTest bên Android.
struct StudentProfileRulesTests {
    @Test func statusAndRelationLabels() {
        #expect(studentStatusText("active") == String(localized: "studentProfile.statusActive"))
        #expect(studentStatusText("paused") == String(localized: "studentProfile.statusPaused"))
        #expect(studentStatusText("left") == String(localized: "studentProfile.statusLeft"))
        #expect(studentStatusText("lạ") == String(localized: "studentProfile.statusActive"))

        #expect(guardianRelationText("father") == String(localized: "studentProfile.relationFather"))
        #expect(guardianRelationText("mother") == String(localized: "studentProfile.relationMother"))
        #expect(guardianRelationText("guardian") == String(localized: "studentProfile.relationGuardian"))
        #expect(guardianRelationText("other") == String(localized: "studentProfile.relationGuardian"))
    }

    @Test func daysSinceInviteCountFromSevenDayExpiry() {
        // Hạn 15/12 09:00 (+07) → tạo 08/12 09:00; tới 10/12 09:00 (+07) là 2 ngày.
        #expect(invitedDaysAgo(guardian("g", "invited", invite: "i"), now: now) == 2)
        #expect(invitedDaysAgo(guardian("g", "invited", invite: "i", expires: "2026-12-17T08:00:00+07:00"), now: now) == 0)
        #expect(invitedDaysAgo(guardian("g", "activated"), now: now) == nil)
        // Hạn đã qua lâu: kẹp về trần 7 ngày; hạn còn xa (lời mời tương lai): kẹp về 0.
        #expect(invitedDaysAgo(guardian("g", "invited", invite: "i", expires: "2026-12-05T09:00:00+07:00"), now: now) == 7)
        #expect(invitedDaysAgo(guardian("g", "invited", invite: "i", expires: "2027-01-01T09:00:00+07:00"), now: now) == 0)
    }

    @Test func inviteButtonFollowsGuardianState() {
        #expect(inviteActionFor(guardian("g1", "not_invited")) == .create(guardianId: "g1"))
        #expect(inviteActionFor(guardian("g2", "invited", invite: "inv9")) == .resend(inviteId: "inv9"))
        #expect(inviteActionFor(guardian("g3", "expired", invite: "inv9")) == .resend(inviteId: "inv9"))
        #expect(inviteActionFor(guardian("g4", "activated")) == nil)
        #expect(inviteActionFor(guardian("g5", "invited")) == nil)
    }

    @Test func feeUnitByType() {
        #expect(feeUnitText(FeeTypes.monthly) == String(localized: "studentProfile.feeUnitMonthly"))
        #expect(feeUnitText(FeeTypes.course) == String(localized: "studentProfile.feeUnitCourse"))
        #expect(feeUnitText(FeeTypes.perSession) == String(localized: "studentProfile.feeUnitPerSession"))
        #expect(feeUnitText("lạ") == String(localized: "studentProfile.feeUnitPerSession"))
    }

    @Test func formatDayAcceptsDateAndInstant() {
        let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
        #expect(formatDay("2026-12-01", zone: vn) == "01/12/2026")
        #expect(formatDay("2026-12-01T09:00:00+07:00", zone: vn) == "01/12/2026")
        #expect(formatDay("không phải ngày") == "không phải ngày")
    }

    @Test func utcInstantConvertsToVietnamDay() {
        let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
        #expect(formatDay("2026-12-19T18:30:00.000Z", zone: vn) == "20/12/2026")
        #expect(formatDay("2026-12-19", zone: vn) == "19/12/2026")
    }

    @Test func chiKhoaMoiKhiMoiLopDangHocCuaEmDeuChiXem() {
        func enr(_ id: String, _ name: String, classId: String, leftOn: String? = nil) -> StudentProfileEnrollmentDTO {
            StudentProfileEnrollmentDTO(enrollmentId: id, className: name, subject: "Toán", classStatus: "active", leftOn: leftOn, classId: classId)
        }
        let one = profile(enrollments: [enr("e1", "Toán 9A", classId: "c-e1")])
        let two = profile(enrollments: [enr("e1", "Toán 9A", classId: "c-e1"), enr("e2", "Lý 9", classId: "c-e2")])
        let withPast = profile(enrollments: [enr("e1", "Toán 9A", classId: "c-e1"), enr("e0", "Cũ", classId: "c-e0", leftOn: "2026-11-01")])
        #expect(allClassesReadOnly(one, ["c-e1"]))
        #expect(allClassesReadOnly(two, ["c-e1", "c-e2"]))
        #expect(!allClassesReadOnly(two, ["c-e1"]))
        #expect(allClassesReadOnly(withPast, ["c-e1"]))
        #expect(!allClassesReadOnly(profile(), ["c-e1"]))
    }
}

// Cùng ca với StudentProfileViewModelTest bên Android.
@MainActor
struct StudentProfileModelTests {
    private func api() -> FakeClassesAPI {
        let api = FakeClassesAPI()
        api.profile = profile(
            guardians: [guardian("g1", "not_invited"), guardian("g2", "expired", invite: "inv2")],
            enrollments: [enrollment("e1", "Toán 9A", classFee: 200_000, feeType: FeeTypes.perSession)]
        )
        return api
    }

    @Test func loadsProfileOnOpen() async {
        let api = api()
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        #expect(m.profile?.fullName == "Lê Chi")
        // Khóa mời chạy riêng: chờ xong lệnh kiểm tra lớp chỉ đọc.
        for _ in 0..<100 where !api.calls.contains("list:active") { await Task.yield() }
        #expect(api.calls == ["profile:s1", "list:active"])
        #expect(!m.loading)
        #expect(!m.failed)
    }

    @Test func inviteCreatesLinkThenSharesAndReloads() async {
        let api = api()
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[0])
        #expect(api.invites.last?.studentId == "s1")
        #expect(api.invites.last?.guardianId == "g1")
        #expect(m.share == ShareInvite(studentName: "Lê Chi", url: "https://dayhoc.app/i#t=abc", shortCode: "7K3QZ9XM"))
        #expect(m.message == String(localized: "classDetail.inviteCreated"))
        #expect(m.invitingGuardianId == nil)
        #expect(api.calls.filter { $0 == "profile:s1" }.count == 2)
    }

    @Test func resendExpiredUsesOldInvite() async {
        let api = api()
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[1])
        #expect(api.calls.contains("resend:inv2"))
        #expect(api.invites.isEmpty)
    }

    @Test func activatedGuardianDoesNothing() async {
        let api = api()
        api.profile = profile(guardians: [guardian("g9", "activated")])
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[0])
        #expect(!api.calls.contains { $0.hasPrefix("invite:") || $0.hasPrefix("resend:") })
        #expect(m.share == nil)
    }

    @Test func guardianActivatedElsewhereReloads() async {
        let api = api()
        api.fail = { $0 == "invite:s1" ? APIError(kind: .http, status: 409, code: "CONFLICT_STALE") : nil }
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[0])
        #expect(m.message == String(localized: "classDetail.inviteStale"))
        #expect(m.share == nil)
        #expect(api.calls.filter { $0 == "profile:s1" }.count == 2)

        api.fail = { $0 == "invite:s1" ? api.conflict("family_access_ended") : nil }
        await m.invite(m.profile!.guardians[0])
        #expect(m.message == String(localized: "invite.familyEnded \(m.profile!.fullName)"))
    }

    @Test func networkErrorOnInviteWarnsWithoutSharing() async {
        let api = api()
        api.fail = { $0 == "invite:s1" ? APIError(kind: .offline) : nil }
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[0])
        #expect(m.message == String(localized: "error.offline"))
        #expect(m.share == nil)
        #expect(api.calls.filter { $0 == "profile:s1" }.count == 1)
    }

    @Test func retryAfterNetworkErrorReusesKey() async {
        let api = api()
        api.fail = { $0 == "invite:s1" ? APIError(kind: .offline) : nil }
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        await m.invite(m.profile!.guardians[0])
        api.fail = { _ in nil }
        await m.invite(m.profile!.guardians[0])
        #expect(api.inviteKeys.count == 2)
        #expect(Set(api.inviteKeys).count == 1)
    }

    @Test func firstLoadErrorShowsFailedThenRefreshKeepsData() async {
        let api = FakeClassesAPI()
        api.fail = { $0 == "profile:s1" ? APIError(kind: .offline) : nil }
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        #expect(m.failed)
        #expect(m.profile == nil)

        api.profile = profile()
        api.fail = { _ in nil }
        await m.refresh()
        #expect(!m.failed)
        #expect(m.profile?.fullName == "Lê Chi")

        api.fail = { $0 == "profile:s1" ? APIError(kind: .offline) : nil }
        await m.refresh()
        #expect(m.message == String(localized: "today.refreshFailed"))
        #expect(m.profile?.fullName == "Lê Chi")
    }

    @Test func moiLopDeuChiXemThiKhoaMoiVaKhongGoiApi() async {
        func cls(_ id: String, _ ro: Bool) -> ClassListItemDTO {
            ClassListItemDTO(id: id, name: "Lớp \(id)", subject: "Toán", grade: 9, mode: "offline", readOnly: ro)
        }
        func enr(_ id: String, _ classId: String) -> StudentProfileEnrollmentDTO {
            StudentProfileEnrollmentDTO(enrollmentId: id, className: "Lớp \(id)", subject: "Toán", classStatus: "active", classId: classId)
        }
        func listCount(_ api: FakeClassesAPI) -> Int { api.calls.filter { $0 == "list:active" }.count }

        let api = FakeClassesAPI()
        api.profile = profile(guardians: [guardian("g1", "not_invited")], enrollments: [enr("e1", "c-e1"), enr("e2", "c-e2")])
        api.page = { _ in ClassPageDTO(items: [cls("c-e1", true), cls("c-e2", true)], total: 2) }
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        for _ in 0..<100 where !m.inviteLocked { await Task.yield() }
        #expect(m.inviteLocked)
        await m.invite(m.profile!.guardians[0])
        #expect(!api.calls.contains { $0.hasPrefix("invite:") })

        api.page = { _ in ClassPageDTO(items: [cls("c-e1", true), cls("c-e2", false)], total: 2) }
        let unlockedBefore = listCount(api)
        await m.refresh()
        // Lời gọi được ghi trước khi kết quả tới màn: đợi thêm kết quả.
        await eventually { listCount(api) > unlockedBefore && !m.inviteLocked }
        #expect(!m.inviteLocked)

        api.page = { _ in ClassPageDTO(items: [cls("c-e1", true), cls("c-e2", true)], total: 2) }
        api.fail = { $0 == "list:active" ? APIError(kind: .offline) : nil }
        let failedBefore = listCount(api)
        await m.refresh()
        for _ in 0..<100 where listCount(api) == failedBefore { await Task.yield() }
        #expect(!m.inviteLocked)
    }
}
