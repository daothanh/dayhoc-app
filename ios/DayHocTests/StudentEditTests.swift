import Foundation
import Testing
@testable import DayHoc

private let mom = GuardianDTO(id: "g1", fullName: "Trần Thị Mẫu", relation: "mother", phone: "0900000003", email: "me@example.com", inviteStatus: "activated")
private let dad = GuardianDTO(id: "g2", fullName: "Trần Văn Mẫu", relation: "father", phone: "0900000004", inviteStatus: "invited",
                              latestInvite: LatestInviteDTO(id: "i2", expiresAt: "2026-12-15T09:00:00+07:00"))

private func student(_ guardians: [GuardianDTO] = [mom, dad], classes: [(String, Bool)] = [], statuses: [String] = []) -> StudentProfileDTO {
    var debt = makeDebt(net: 0, invoices: [], oldest: nil, days: 0, classes: [])
    debt.enrollments = classes.enumerated().map { DebtEnrollmentDTO(enrollmentId: "e\($0 + 1)", className: $1.0, dunningEnabled: $1.1) }
    debt.dunningEnabled = classes.contains { $0.1 }
    return StudentProfileDTO(
        id: "s1", fullName: "Trần Bình", dob: "2012-05-12", school: "THCS Mẫu", schoolClass: "9A", status: "active", guardians: guardians,
        enrollments: statuses.enumerated().map { StudentProfileEnrollmentDTO(enrollmentId: "e\($0)", className: "Lớp \($0)", subject: "Toán", classStatus: $1) },
        receivables: debt
    )
}

private func with<T>(_ value: T, _ change: (inout T) -> Void) -> T {
    var copy = value
    change(&copy)
    return copy
}

private func errors(_ paths: String...) -> [String: [String]] { Dictionary(uniqueKeysWithValues: paths.map { ($0, ["Sai \($0)"]) }) }

private func http(_ status: Int, _ code: String = "X", errors: [String: [String]] = [:]) -> APIError {
    var e = APIError(kind: .http, status: status, code: code)
    e.fieldErrors = errors
    return e
}

private func sentGuardians(_ body: JSONBody) -> [[String: JSONValue]]? {
    guard case .array(let list)? = body["guardians"] else { return nil }
    return list.map { if case .object(let o) = $0 { o } else { [:] } }
}

/// Cùng ca với `StudentEditRulesTest` bên Android.
struct StudentEditRulesTests {
    private let base = student()
    private let edit = studentEditOf(student())

    @Test func editingOneGuardianStillSendsTheOtherAndBlankIsNull() throws {
        let e = with(edit) {
            $0.school = "  "
            $0.fullName = " Trần Bình "
            $0.guardians[0].fullName = "Trần Thị A"
        }
        let body = try JSONEncoder().encode(studentPatch(base, e, withGuardians: false))
        let expected = """
        {"fullName":"Trần Bình","dob":"2012-05-12","school":null,"schoolClass":"9A","note":null,"guardians":[
        {"id":"g1","fullName":"Trần Thị A","relation":"mother","phone":"0900000003","email":"me@example.com"},
        {"id":"g2","fullName":"Trần Văn Mẫu","relation":"father","phone":"0900000004","email":null}]}
        """
        #expect(try JSONSerialization.jsonObject(with: body) as? NSDictionary == JSONSerialization.jsonObject(with: Data(expected.utf8)) as? NSDictionary)
    }

    @Test func unchangedGuardiansAreOmittedUnlessSentBefore() {
        let e = with(edit) { $0.note = "Kèm hình" }
        #expect(studentPatch(base, e, withGuardians: false)["guardians"] == nil)
        #expect(sentGuardians(studentPatch(base, e, withGuardians: true))?.count == 2)
    }

    @Test func removeAndAddNewGuardianHasNoId() throws {
        let e = with(edit) {
            $0.guardians[0].removed = true
            $0.guardians.append(GuardianEdit(key: 5, fullName: "Cô Ba", phone: "+84 912.345-678"))
        }
        let sent = try #require(sentGuardians(studentPatch(base, e, withGuardians: false)))
        #expect(sent.count == 2)
        #expect(sent[0]["id"] == .string("g2"))
        #expect(sent[1]["id"] == nil)
        #expect(sent[1]["phone"] == .string("0912345678"))
        #expect(sent[1]["relation"] == .string("guardian"))
        #expect(sent[1]["email"] == .null)
    }

    @Test func onlyReformattedPhoneKeepsOldValueAndInvite() {
        let g = studentEditOf(student([with(dad) { $0.phone = "+84900000004" }])).guardians[0]
        #expect(!losesInvite(g))
        #expect(!losesInvite(with(g) { $0.phone = "0900 000 004" }))
        #expect(phoneOf(with(g) { $0.phone = "(0900) 000-004" }) == "+84900000004")
        #expect(losesInvite(with(g) { $0.phone = "0900000014" }))
        #expect(losesInvite(with(g) { $0.phone = "" }))
        #expect(losesInvite(with(g) { $0.email = "a@b.vn" }))
        #expect(!losesInvite(with(g) {
            $0.phone = "1"
            $0.removed = true
        }))
        // Người đã kích hoạt: không có link nào để mất.
        #expect(!losesInvite(with(edit.guardians[0]) { $0.phone = "0911111111" }))
    }

    @Test func fieldErrorsFollowScreenOrderAndSkipRemoved() {
        #expect(editErrors(edit).isEmpty)
        let e = with(edit) {
            $0.fullName = " "
            $0.guardians = [with($0.guardians[0]) {
                $0.removed = true
                $0.fullName = ""
            }, GuardianEdit(key: 7, phone: "0900 00", email: "sai")]
        }
        #expect(editErrors(e) == [EditField("fullName"), EditField("fullName", 7), EditField("phone", 7), EditField("email", 7)])
        // Chữ không có số nào: báo lỗi, không âm thầm xóa số.
        #expect(editErrors(with(edit) { $0.guardians = [GuardianEdit(key: 7, fullName: "A", phone: "chưa có")] }) == [EditField("phone", 7)])
        #expect(editErrors(with(edit) { $0.guardians[0].phone = "abc" }) == [EditField("phone", 0)])
    }

    @Test func serverErrorsMapToSentGuardians() {
        let e = with(edit) { $0.guardians[0].removed = true }
        let fields = serverFieldErrors(errors("guardians.0.email", "school", "guardians.9.phone", "khac"), sent: e.kept)
        #expect(fields == [EditField("email", 1): "Sai guardians.0.email", EditField("school"): "Sai school"])
        // Từ điển không có thứ tự: con trỏ về ô đứng trước trên màn.
        #expect(firstField(Set(fields.keys), e) == EditField("school"))
        #expect(guardiansStale(errors("guardians.1.id")))
        #expect(!guardiansStale(errors("guardians.1.phone")))
    }

    @Test func editIsHiddenWhenOnlyArchivedClassesRemain() {
        #expect(canEditProfile(student()))
        #expect(canEditProfile(student(statuses: ["archived", "active"])))
        #expect(!canEditProfile(student(statuses: ["archived", "archived"])))
    }

    /// Chỉ có ở iOS: chữ ký của `IdempotencyKeys` phải như nhau dù từ điển bên trong duyệt khác thứ tự.
    @Test func bodySignatureIsStable() {
        let one = (0..<20).map { _ in studentPatch(student(), with(studentEditOf(student())) { $0.note = "a" }, withGuardians: true).description }
        #expect(Set(one).count == 1)
    }
}

/// Cùng ca với `StudentEditViewModelTest` bên Android.
@MainActor
struct StudentEditModelTests {
    private let api = FakeClassesAPI()
    private let m: StudentEditModel

    init() {
        api.profile = student()
        m = StudentEditModel(source: api, profile: student())
    }

    private func note(_ v: String) { m.update(EditField("note")) { $0.note = v } }

    @Test func nothingChangedCannotSave() async {
        #expect(!m.canSave)
        await m.save()
        #expect(api.calls.isEmpty)
        note("a")
        #expect(m.canSave)
        note("")
        #expect(!m.canSave)
    }

    @Test func doubleSaveSendsOnceAndNamesWhoNeedsReinvite() async {
        m.updateGuardian(1, "phone") { $0.phone = "0900000014" }
        let first = Task { await m.save() }
        let second = Task {
            await m.save()
            #expect(m.saving)
            note("đang gửi thì khóa")
        }
        await second.value
        await first.value
        #expect(api.calls == ["student"])
        #expect(m.edit.note == "")
        #expect(m.result == .saved(reinvite: ["Trần Văn Mẫu"]))
        #expect(api.profile?.guardians.map(\.id) == ["g1", "g2"])
        #expect(api.profile?.guardians[0].inviteStatus == "activated")
    }

    @Test func invalidFieldFocusesFirstAndSo422() async {
        m.updateGuardian(1, "email") { $0.email = "sai" }
        #expect(m.errors.isEmpty)
        await m.save()
        #expect(api.calls.isEmpty)
        #expect(m.focus == EditField("email", 1))
        #expect(m.errors == [EditField("email", 1)])

        m.focus = nil
        m.updateGuardian(1, "email") { $0.email = "bố@example.com" }
        api.fail = { _ in http(422, "VALIDATION_FAILED", errors: errors("guardians.1.email")) }
        await m.save()
        #expect(m.focus == EditField("email", 1))
        #expect(m.problem == nil)
        #expect(!m.unsure)
        // SwiftUI ghi lại đúng chuỗi cũ khi ô nhận focus: chưa sửa thì giữ lỗi.
        m.updateGuardian(1, "email") { $0.email = "bố@example.com" }
        #expect(!m.serverErrors.isEmpty)
        m.updateGuardian(1, "email") { $0.email = "bo@example.com" }
        #expect(m.serverErrors.isEmpty)
    }

    @Test func removingActivatedAsksFirst() async {
        m.removeGuardian(0)
        #expect(api.calls.isEmpty)
        await m.save()
        #expect(m.confirming)
        #expect(api.calls.isEmpty)
        m.dismissConfirm()
        await m.save()
        #expect(m.confirming)
        await m.confirmRemove()
        #expect(api.profile?.guardians.map(\.id) == ["g2"])
        #expect(m.result == .saved(reinvite: []))
    }

    @Test func undoRestoresTypedContentUnlessFull() throws {
        m.addGuardian()
        #expect(m.edit.guardians.count == 2)
        m.updateGuardian(1, "fullName") { $0.fullName = "Bố Bình" }
        m.removeGuardian(1)
        m.addGuardian()
        let added = try #require(m.edit.guardians.last?.key)
        m.undoRemove(1)
        #expect(m.edit.guardians[1].removed)
        m.removeGuardian(added)
        m.undoRemove(1)
        #expect(m.edit.guardians[1].fullName == "Bố Bình")
        #expect(m.edit.kept.count == 2)
    }

    @Test func lostReplyKeepsKeyThenNewContentNewKeyWithGuardians() async {
        api.failAfter = { _ in APIError(kind: .timeout) }
        m.updateGuardian(1, "phone") { $0.phone = "0900000014" }
        await m.save()
        #expect(m.problem == .unsure)
        #expect(m.unsure)
        await m.save()
        #expect(api.studentKeys[0] == api.studentKeys[1])

        // Trả số về như cũ: server có thể đang giữ số mới nên vẫn lưu được và vẫn gửi cả danh sách.
        api.failAfter = { _ in nil }
        m.updateGuardian(1, "phone") { $0.phone = "0900000004" }
        #expect(!m.dirty)
        #expect(m.canSave)
        await m.save()
        #expect(api.studentKeys[1] != api.studentKeys[2])
        #expect(api.studentBodies[2]["guardians"] != nil)
        #expect(api.profile?.guardians[1].phone == "0900000004")
        // Lần chưa rõ có thể đã làm hết hiệu lực link cũ: vẫn nhắc mời lại.
        #expect(m.result == .saved(reinvite: ["Trần Văn Mẫu"]))
    }

    @Test func certainErrors429And404() async {
        note("a")
        api.fail = { _ in http(429, "RATE_LIMITED") }
        await m.save()
        #expect(m.problem == .rateLimited)
        #expect(!m.unsure)
        api.fail = { _ in http(403, "FORBIDDEN") }
        await m.save()
        #expect(m.problem == .generic)
        #expect(m.edit.note == "a")
        api.fail = { _ in http(404, "NOT_FOUND") }
        await m.save()
        #expect(m.result == .unknown)
    }

    @Test func guardiansChangedElsewhereReloadKeepsStudentInfo() async {
        note("giữ")
        m.updateGuardian(0, "fullName") { $0.fullName = "X" }
        api.fail = { $0 == "student" ? http(422, "VALIDATION_FAILED", errors: errors("guardians.0.id")) : nil }
        await m.save()
        #expect(m.problem == .guardiansStale)
        #expect(!m.canSave)

        api.profile = student([dad])
        api.fail = { _ in APIError(kind: .offline) }
        await m.reloadGuardians()
        #expect(m.problem == .guardiansStale)
        #expect(m.message == String(localized: "today.refreshFailed"))
        api.fail = { _ in nil }
        await m.reloadGuardians()
        #expect(m.problem == nil)
        #expect(m.edit.note == "giữ")
        #expect(m.edit.guardians.map { $0.original?.id } == ["g2"])
        await m.save()
        #expect(api.studentBodies.last?["guardians"] == nil)
    }
}

/// Cùng ca với `StudentProfileActionsTest` bên Android.
@MainActor
struct StudentProfileActionsTests {
    private let api = FakeClassesAPI()
    private let m: StudentProfileModel

    init() {
        api.profile = student(classes: [("Toán 9A", true), ("Lý 9", true)])
        m = StudentProfileModel(source: api, studentId: "s1")
    }

    @Test func editReloadsBeforeOpeningAndStaysOnError() async {
        await m.refresh()
        api.fail = { _ in APIError(kind: .offline) }
        await m.openEdit()
        #expect(!m.opening)
        #expect(!m.editReady)
        #expect(m.message == String(localized: "studentEdit.openFailed"))

        api.fail = { _ in nil }
        api.profile = student([mom])
        await m.openEdit()
        #expect(m.editReady)
        #expect(m.profile?.guardians.count == 1)
    }

    @Test func savedReloadsAndNeverShowsOldProfileOnError() async {
        await m.refresh()
        await m.edited(.saved(reinvite: ["Trần Văn Mẫu"]))
        #expect(m.message == String(localized: "studentEdit.doneReinvite \("Trần Văn Mẫu")"))
        #expect(m.profile?.fullName == "Trần Bình")

        api.fail = { _ in APIError(kind: .offline) }
        await m.edited(.unknown)
        #expect(m.failed)
        #expect(m.profile == nil)
        api.fail = { _ in http(404, "NOT_FOUND") }
        await m.refresh()
        #expect(m.notFound)
    }

    @Test func inviteAfterEditUsesNewKey() async {
        api.profile = student([with(dad) { $0.latestInvite = nil }].map {
            GuardianDTO(id: $0.id, fullName: $0.fullName, relation: $0.relation, phone: $0.phone, inviteStatus: "not_invited")
        })
        await m.refresh()
        api.fail = { $0.hasPrefix("invite") ? APIError(kind: .timeout) : nil }
        await m.invite(m.profile!.guardians[0])
        api.fail = { _ in nil }
        await m.edited(.saved(reinvite: []))
        await m.invite(m.profile!.guardians[0])
        #expect(Set(api.inviteKeys).count == 2)
    }

    @Test func turningOffCallsEveryClassOnce() async {
        await m.refresh()
        for _ in 0..<100 where !api.calls.contains("list:active") { await Task.yield() }
        let first = Task { await m.setDunning(false) }
        let second = Task { await m.setDunning(true) }
        await first.value
        await second.value
        #expect(api.calls == ["profile:s1", "list:active", "dunning:e1:false", "dunning:e2:false"])
        #expect(m.profile?.receivables.dunningEnabled == false)
        #expect(m.message == String(localized: "studentDunning.doneOff \("Trần Bình")"))
        #expect(m.dunning == DunningSwitch())
    }

    @Test func oneClassFailsThenRetryOnlyThatClass() async {
        await m.refresh()
        api.fail = { $0.hasPrefix("dunning:e2") ? http(500) : nil }
        await m.setDunning(false)
        #expect(m.dunning.unsaved.map(\.className) == ["Lý 9"])
        #expect(m.profile?.receivables.dunningEnabled == true)
        #expect(m.message == nil)
        api.fail = { _ in nil }
        api.clearCalls()
        await m.setDunning(m.dunning.on)
        #expect(api.calls == ["dunning:e2:false"])
        #expect(m.dunning == DunningSwitch())
        #expect(m.message == String(localized: "studentDunning.doneOff \("Trần Bình")"))
    }

    @Test func lostReplyThatLandedIsDoneAndAllFailedIsNotChanged() async {
        await m.refresh()
        api.failAfter = { $0 == "dunning:e2:false" ? APIError(kind: .timeout) : nil }
        await m.setDunning(false)
        #expect(m.message == String(localized: "studentDunning.doneOff \("Trần Bình")"))
        api.failAfter = { _ in nil }
        api.fail = { $0.hasPrefix("dunning") ? http(500) : nil }
        await m.setDunning(true)
        #expect(m.message == String(localized: "studentDunning.failed"))
        #expect(!m.dunning.busy)
        #expect(m.dunning.unsaved.isEmpty)
        #expect(m.profile?.receivables.dunningEnabled == false)
    }

    @Test func reloadAlsoFailingLocksUntilReloaded() async {
        await m.refresh()
        api.fail = { _ in APIError(kind: .offline) }
        await m.setDunning(false)
        #expect(m.dunning.unknown)
        api.clearCalls()
        await m.setDunning(false)
        #expect(api.calls.isEmpty)
        api.fail = { _ in nil }
        let halfOff = api.profile!.receivables.withDunning(["e1"], false)
        api.profile!.receivables = halfOff
        await m.refresh()
        #expect(m.dunning.unsaved.map(\.className) == ["Lý 9"])
    }

    @Test func classJustLeftIsIgnoredAnd429Stops() async {
        let api = api
        await m.refresh()
        api.fail = {
            guard $0 == "dunning:e1:false" else { return nil }
            var p = student()
            p.receivables.enrollments = [DebtEnrollmentDTO(enrollmentId: "e2", className: "Lý 9", dunningEnabled: true)]
            p.receivables.dunningEnabled = true
            api.profile = p
            return http(409, "CONFLICT_STALE")
        }
        await m.setDunning(false)
        #expect(m.message == String(localized: "studentDunning.doneOff \("Trần Bình")"))

        api.profile = student(classes: [("Toán 9A", true), ("Lý 9", true)])
        await m.refresh()
        api.clearCalls()
        api.fail = { $0.hasPrefix("dunning") ? http(429, "RATE_LIMITED") : nil }
        await m.setDunning(false)
        // Danh sách lớp (khóa Mời) tải nền, có thể về muộn từ lần làm mới trước.
        #expect(api.calls.filter { $0 != "list:active" } == ["dunning:e1:false", "profile:s1"])
    }
}
