import Foundation
import os
import Testing
@testable import DayHoc

private let now = try! Date("2026-12-16T12:00:00Z", strategy: .iso8601) // T4 16/12 19:00 giờ VN

private func planned(_ day: Int, hour: Int = 18) -> FamilySessionDTO { familySession(day, status: "planned", hour: hour) }

private func nextWeek(_ s: [FamilySessionDTO]) -> FamilyWeekDTO {
    FamilyWeekDTO(studentId: "a", weekStart: "2026-12-21", weekEnd: "2026-12-27", summary: FamilySummaryDTO(), sessions: s)
}

/// Luật P04, cùng ca với `AbsenceRulesTest` bên Android.
struct AbsenceRulesTests {
    @Test func bookableOnlyPlannedNotStartedNotReported() {
        #expect(bookable(planned(17), now: now, reported: []))
        #expect(!bookable(planned(16), now: now, reported: [])) // 18:00 < 19:00: đã bắt đầu
        #expect(!bookable(familySession(17, status: "cancelled"), now: now, reported: []))
        #expect(!bookable(familySession(17, status: "taught"), now: now, reported: []))
        #expect(!bookable(planned(17), now: now, reported: ["s1718"]))
    }

    @Test func mergesTwoWeeksDedupesSortsAndMarksReported() {
        let options = absenceOptions(
            [familyWeek("a", [planned(18), planned(17), familySession(15, attendance: "present")]), nextWeek([planned(18), planned(21, hour: 6)])],
            reported: ["s1718"], now: now
        )
        #expect(options.map(\.sessionId) == ["s1718", "s1818", "s216"])
        #expect(options.map(\.reported) == [true, false, false])
        // 06:00 T2 21/12 VN = 23:00Z CN 20/12.
        #expect(formatOption(options[2], timeZone: vnZone) == "T2 21/12 · 06:00–07:30 · Toán 9A")
    }

    @Test func nextBookablePrefersPreselectedSkipsReportedCrossesWeek() {
        let options = absenceOptions([familyWeek("a", [planned(17)]), nextWeek([planned(22)])], reported: ["s1718"], now: now)
        #expect(nextBookable(options)?.sessionId == "s2218")
        #expect(nextBookable(options, preferred: "s1718")?.sessionId == "s2218")
        #expect(nextBookable(options.filter(\.reported)) == nil)
    }

    @Test func canSubmitNeedsSessionReasonNoteForOtherMax300() throws {
        let o = try #require(absenceOptions([familyWeek("a", [planned(17)])], reported: [], now: now).first)
        #expect(!canSubmit(nil, reason: .sick, note: ""))
        #expect(!canSubmit(o, reason: nil, note: ""))
        #expect(canSubmit(o, reason: .sick, note: ""))
        #expect(!canSubmit(o, reason: .other, note: "  "))
        #expect(canSubmit(o, reason: .other, note: "Đi khám răng"))
        #expect(canSubmit(o, reason: .family, note: String(repeating: "a", count: absenceNoteMax)))
        #expect(!canSubmit(o, reason: .family, note: String(repeating: "a", count: absenceNoteMax + 1)))
        var reported = o
        reported.reported = true
        #expect(!canSubmit(reported, reason: .sick, note: ""))
    }

    @Test func errorCodesMap() {
        #expect(AbsenceError(APIError(kind: .http, status: 409, code: "ABSENCE_SESSION_STARTED")) == .started)
        #expect(AbsenceError(APIError(kind: .http, status: 409, code: "SESSION_CANCELLED")) == .cancelled)
        #expect(AbsenceError(APIError(kind: .http, status: 404, code: "NOT_FOUND")) == .notFound)
        #expect(AbsenceError(APIError(kind: .http, status: 429, code: "RATE_LIMITED")) == .rateLimited)
        #expect(AbsenceError(APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")) == .invalid)
        #expect(AbsenceError(APIError(kind: .offline)) == .network)
        #expect(AbsenceError(APIError(kind: .timeout)) == .network)
        #expect(AbsenceError(APIError(kind: .http, status: 500, code: "INTERNAL")) == .generic)
        #expect(AbsenceError.notFound.needsRefresh)
        #expect(!AbsenceError.rateLimited.needsRefresh)
    }

    @Test func isoDateAcceptsFractionalSecondsAndOffsets() {
        #expect(isoDate("2026-12-15T11:00:00.000Z") == isoDate("2026-12-15T18:00:00+07:00"))
        #expect(isoDate("x") == nil)
        #expect(AbsenceModel.plusWeek("2026-12-28") == "2027-01-04")
    }
}

/// ConnectivityMonitor giả, đổi được trạng thái.
final class FakeOnline: ConnectivityMonitor, @unchecked Sendable {
    private let state: OSAllocatedUnfairLock<Bool>
    private let (stream, continuation) = AsyncStream.makeStream(of: Bool.self)
    init(_ online: Bool = true) { state = .init(initialState: online) }
    var isOnline: Bool { state.withLock { $0 } }
    func updates() -> AsyncStream<Bool> { stream }
    func set(_ on: Bool) {
        state.withLock { $0 = on }
        continuation.yield(on)
    }
}

/// P04, cùng ca với `AbsenceViewModelTest` bên Android.
@MainActor
struct AbsenceModelTests {
    private func source() -> FakeParentSource {
        let s = FakeParentSource()
        s.attendanceWeek = { id, week in
            week == nil ? familyWeek(id, [planned(17), planned(18)]) : nextWeek([planned(22)])
        }
        return s
    }

    private func model(_ s: FakeParentSource, preferred: String? = nil, online: FakeOnline = FakeOnline()) -> AbsenceModel {
        AbsenceModel(source: s, studentId: "a", preferredSessionId: preferred, connectivity: online, now: { now }, timeZone: vnZone)
    }

    @Test func loadsReportedAndTwoWeeksPreselectsNextUnreported() async {
        let s = source()
        s.absenceList = { _ in [absenceDTO("s1718")] }
        let m = model(s)
        #expect(m.phase == .loading)
        await m.load()
        #expect(m.phase == .form)
        #expect(s.calls.filter { $0 != "students" } == ["attendance:a", "attendance:a:2026-12-21"])
        #expect(s.calls.contains("students"))
        #expect(m.options.map(\.sessionId) == ["s1718", "s1818", "s2218"])
        #expect(m.selectedId == "s1818")
        #expect(!m.canSubmit)
        #expect(!m.hasInput)
        m.select("s1718")
        #expect(m.selectedId == "s1818")
    }

    @Test func feeNoticeFollowsSelectedSessionClass() async {
        func inClass(_ s: FamilySessionDTO, _ c: String) -> FamilySessionDTO {
            FamilySessionDTO(sessionId: s.sessionId, classId: c, className: s.className, startsAt: s.startsAt, endsAt: s.endsAt, sessionStatus: s.sessionStatus)
        }
        let thisWeek = [planned(17), inClass(planned(18), "k2"), inClass(planned(19), "k3")]
        let s = FakeParentSource()
        s.attendanceWeek = { id, week in week == nil ? familyWeek(id, thisWeek) : nextWeek([]) }
        s.students = {
            [FamilyStudentDTO(id: "a", fullName: "An", classes: [
                FamilyClassDTO(id: "k1", name: "Toán 9A", teacherName: "Cô Lan", chargeExcused: true),
                FamilyClassDTO(id: "k2", name: "Lý 8", teacherName: "Cô Lan", chargeExcused: false),
                FamilyClassDTO(id: "k3", name: "Văn 7", teacherName: "Cô Lan"), // backend cũ: thiếu trường
            ])]
        }
        let m = model(s)
        await m.load()
        #expect(m.selectedId == "s1718")
        #expect(m.feeNotice.key == "absence.feeNotice.charged")
        m.select("s1818")
        #expect(m.feeNotice.key == "absence.feeNotice.free")
        m.select("s1918")
        #expect(m.feeNotice.key == "absence.feeNotice")
    }

    @Test func feeNoticeGenericWhenStudentsFailOrClassMissing() async {
        let s = source()
        s.students = { throw APIError(kind: .offline) }
        let failed = model(s)
        await failed.load()
        #expect(failed.phase == .form)
        #expect(failed.feeNotice.key == "absence.feeNotice")

        s.students = { [FamilyStudentDTO(id: "a", fullName: "An", classes: [FamilyClassDTO(id: "other", name: "Lý 8", teacherName: "Cô Lan", chargeExcused: true)])] }
        let missing = model(s)
        await missing.load()
        #expect(missing.feeNotice.key == "absence.feeNotice")
    }

    @Test func reloadKeepsFeeNoticeWhenStudentsFail() async {
        let s = source()
        s.students = { [FamilyStudentDTO(id: "a", fullName: "An", classes: [FamilyClassDTO(id: "k1", name: "Toán 9A", teacherName: "Cô Lan", chargeExcused: false)])] }
        let m = model(s)
        await m.load()
        #expect(m.feeNotice.key == "absence.feeNotice.free")
        s.students = { throw APIError(kind: .offline) }
        await m.load(keepSelection: true)
        #expect(m.feeNotice.key == "absence.feeNotice.free")
    }

    @Test func preselectedSessionFromRouteKept() async {
        let m = model(source(), preferred: "s2218")
        await m.load()
        #expect(m.selectedId == "s2218")
    }

    @Test func emptyAndLoadErrorThenRetry() async {
        let s = source()
        s.attendanceWeek = { id, _ in familyWeek(id) }
        let empty = model(s)
        await empty.load()
        #expect(empty.options.isEmpty)

        let fail = OSAllocatedUnfairLock(initialState: true)
        s.absenceList = { _ in if fail.withLock({ $0 }) { throw APIError(kind: .offline) } else { [] } }
        let m = model(s)
        await m.load()
        #expect(m.phase == .failed)
        fail.withLock { $0 = false }
        await m.load()
        #expect(m.phase == .form)
    }

    @Test func send201DoneBodyOmitsEmptyNote() async {
        let s = source()
        let m = model(s)
        await m.load()
        m.reason = .sick
        #expect(m.canSubmit)
        #expect(m.hasInput)
        await m.submit()
        #expect(m.phase == .done)
        #expect(s.bodies == [AbsenceBody(sessionId: "s1718", studentId: "a", reason: "sick", note: nil)])
        #expect(!m.hasInput)
    }

    @Test func send200ExistingIsSuccessNoteTrimmed() async {
        let s = source()
        s.report = { absenceDTO($0.sessionId, id: "existing") }
        let m = model(s)
        await m.load()
        m.reason = .other
        m.note = "  Đi khám  "
        await m.submit()
        #expect(m.phase == .done)
        #expect(m.done?.id == "existing")
        #expect(s.bodies.first?.note == "Đi khám")
    }

    @Test func networkErrorKeepsKeyOtherErrorRenews() async {
        let s = source()
        s.report = { _ in throw APIError(kind: .offline) }
        let m = model(s)
        await m.load()
        m.reason = .sick
        await m.submit()
        #expect(m.error == .network)
        #expect(m.phase == .form)
        s.report = { _ in throw APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS") }
        await m.submit()
        s.report = { _ in throw APIError(kind: .http, status: 503, code: "INTERNAL") }
        await m.submit()
        #expect(Set(s.reportKeys).count == 1)

        s.report = { _ in throw APIError(kind: .http, status: 429, code: "RATE_LIMITED") }
        await m.submit()
        #expect(m.error == .rateLimited)
        // 429 không cho biết lần trước đã ghi chưa: vẫn khóa cũ. 422 là từ chối hẳn: lần sau khóa mới.
        s.report = { _ in throw APIError(kind: .http, status: 422, code: "VALIDATION_FAILED") }
        await m.submit()
        #expect(Set(s.reportKeys).count == 1)
        s.report = { absenceDTO($0.sessionId) }
        await m.submit()
        #expect(Set(s.reportKeys).count == 2)
        #expect(m.phase == .done)
    }

    @Test(arguments: [
        ("ABSENCE_SESSION_STARTED", 409, AbsenceError.started),
        ("SESSION_CANCELLED", 409, AbsenceError.cancelled),
        ("NOT_FOUND", 404, AbsenceError.notFound),
    ])
    func staleErrorsNotifyAndReload(code: String, status: Int, expected: AbsenceError) async {
        let s = source()
        s.report = { _ in throw APIError(kind: .http, status: status, code: code) }
        let m = model(s)
        await m.load()
        m.reason = .sick
        await m.submit()
        #expect(m.error == expected)
        #expect(m.phase == .form)
        #expect(s.absenceCalls.filter { $0 == "absences:a" }.count == 2)
        #expect(m.reason == .sick)
    }

    @Test func consentRequiredCloses() async {
        let s = source()
        s.report = { _ in throw consentRequired() }
        let m = model(s)
        await m.load()
        m.reason = .sick
        await m.submit()
        #expect(m.consentRequired)

        s.absenceList = { _ in throw consentRequired() }
        let m2 = model(s)
        await m2.load()
        #expect(m2.consentRequired)
    }

    @Test func offlineDisablesSend() async {
        let s = source()
        let online = FakeOnline(false)
        let m = model(s, online: online)
        await m.load()
        m.reason = .sick
        #expect(m.offline)
        #expect(!m.canSubmit)
        await m.submit()
        #expect(s.bodies.isEmpty)
        let watcher = Task { await m.watchConnectivity() }
        online.set(true)
        for _ in 0..<50 where m.offline { await Task.yield() }
        #expect(m.canSubmit)
        watcher.cancel()
    }

    @Test func noteCutAt300() {
        let m = model(source())
        m.note = String(repeating: "a", count: 400)
        #expect(m.note.count == absenceNoteMax)
    }

    @Test func changedBodyAfterNetworkErrorGetsNewKeySameBodyKeepsKey() async {
        let s = source()
        s.report = { _ in throw APIError(kind: .offline) }
        let m = model(s)
        await m.load()
        m.reason = .sick
        await m.submit()
        await m.submit()
        #expect(Set(s.reportKeys).count == 1)
        m.reason = .family
        await m.submit()
        #expect(Set(s.reportKeys).count == 2)
        m.note = "thêm ghi chú"
        await m.submit()
        #expect(Set(s.reportKeys).count == 3)
    }

    @Test func noteCountsUTF16AndKeepsEmojiWhole() async {
        let m = model(source())
        await m.load()
        m.note = String(repeating: "a", count: 299) + "😀"
        #expect(m.note == String(repeating: "a", count: 299))
        m.note = String(repeating: "a", count: 298) + "😀"
        #expect(m.note.utf16.count == absenceNoteMax)
        m.reason = .sick
        #expect(m.canSubmit)
        #expect(!canSubmit(m.selected, reason: .sick, note: String(repeating: "a", count: 299) + "😀"))
    }
}

