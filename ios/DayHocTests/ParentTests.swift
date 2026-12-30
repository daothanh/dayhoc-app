import Foundation
import os
import Testing
@testable import DayHoc

/// ParentDataSource giả: trả lời theo hàm gán, ghi lại lời gọi và khóa idempotency.
final class FakeParentSource: ParentDataSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _calls: [String] = []
    private var _keys: [String] = []
    var status: @Sendable () throws -> ConsentStatusDTO = { ConsentStatusDTO(currentTermsVersion: "2026-12-01") }
    var accept: @Sendable () throws -> Void = {}
    var students: @Sendable () throws -> [FamilyStudentDTO] = { [] }
    /// Gán thì `students()` chờ hàm này xong (giả lập tải danh sách con đang chạy).
    var studentsGate: (@Sendable () async -> Void)?
    /// Thay cả `students` lẫn `studentsGate` khi gán: từng lần gọi treo hoặc lỗi khác nhau.
    var loadStudents: (@Sendable () async throws -> [FamilyStudentDTO])?
    var grades: @Sendable (String) async throws -> FamilyGradesDTO = { _ in FamilyGradesDTO(classes: []) }
    var attendance: @Sendable (String) throws -> FamilyWeekDTO = { familyWeek($0) }
    /// (studentId, week) → tuần, thay `attendance` khi gán.
    var attendanceWeek: (@Sendable (String, String?) throws -> FamilyWeekDTO)?
    var absenceList: @Sendable (String) throws -> [AbsenceDTO] = { _ in [] }
    var report: @Sendable (AbsenceBody) throws -> AbsenceDTO = { absenceDTO($0.sessionId, reason: $0.reason) }
    var cancel: @Sendable (String) throws -> Void = { _ in }
    var preview: @Sendable (String) async throws -> InvitePreviewDTO = { _ in
        InvitePreviewDTO(teacherName: "Cô Minh Hạnh", studentGivenName: "Nam", expiresAt: "2026-12-30T10:30:00Z")
    }
    /// Cả mã ngắn lẫn token của link.
    var redeem: @Sendable (InviteInput) throws -> InviteAcceptedDTO = { _ in
        InviteAcceptedDTO(membershipId: "m1", studentId: "new", studentName: "Nguyễn Minh")
    }
    private var _inviteKeys: [String] = []
    var inviteKeys: [String] { lock.withLock { _inviteKeys } }
    /// Gán thì `absences()` chờ hàm này xong (giả lập mạng chậm).
    var absenceGate: (@Sendable (String) async -> Void)?
    private var _absenceCalls: [String] = []
    private var _reportKeys: [String] = []
    private var _bodies: [AbsenceBody] = []
    /// Lời gọi báo vắng (`absences:`, `report`, `cancel:`), tách khỏi `calls` để test tab Con cũ không phụ thuộc.
    var absenceCalls: [String] { lock.withLock { _absenceCalls } }
    var reportKeys: [String] { lock.withLock { _reportKeys } }
    var bodies: [AbsenceBody] { lock.withLock { _bodies } }

    var calls: [String] { lock.withLock { _calls } }
    var keys: [String] { lock.withLock { _keys } }
    private func log(_ s: String) { lock.withLock { _calls.append(s) } }

    func consentStatus() async throws -> ConsentStatusDTO { log("status"); return try status() }
    func acceptConsent(termsVersion: String, key: String) async throws {
        log("accept")
        lock.withLock { _keys.append(key) }
        try accept()
    }
    func students() async throws -> [FamilyStudentDTO] {
        log("students")
        if let loadStudents { return try await loadStudents() }
        if let studentsGate { await studentsGate() }
        return try students()
    }
    func attendance(studentId: String, week: String?) async throws -> FamilyWeekDTO {
        log(week.map { "attendance:\(studentId):\($0)" } ?? "attendance:\(studentId)")
        if let attendanceWeek { return try attendanceWeek(studentId, week) }
        return try attendance(studentId)
    }
    func grades(studentId: String) async throws -> FamilyGradesDTO { try await grades(studentId) }
    func absences(studentId: String) async throws -> [AbsenceDTO] {
        lock.withLock { _absenceCalls.append("absences:\(studentId)") }
        if let absenceGate { await absenceGate(studentId) }
        return try absenceList(studentId)
    }
    func reportAbsence(_ body: AbsenceBody, key: String) async throws -> AbsenceDTO {
        lock.withLock { _absenceCalls.append("report"); _reportKeys.append(key); _bodies.append(body) }
        return try report(body)
    }
    func cancelAbsence(id: String) async throws {
        lock.withLock { _absenceCalls.append("cancel:\(id)") }
        try cancel(id)
    }
    func redeemCode(_ code: String, key: String) async throws -> InviteAcceptedDTO {
        log("redeem:\(code)")
        lock.withLock { _inviteKeys.append(key) }
        return try redeem(.code(code))
    }
    func previewInvite(token: String) async throws -> InvitePreviewDTO {
        log("preview:\(token)")
        return try await preview(token)
    }
    func acceptInvite(token: String, key: String) async throws -> InviteAcceptedDTO {
        log("acceptInvite:\(token)")
        lock.withLock { _inviteKeys.append(key) }
        return try redeem(.token(token))
    }
    /// (studentId, cursor) → trang hóa đơn.
    var invoicePage: @Sendable (String?, String?) throws -> FamilyInvoiceListDTO = { _, _ in FamilyInvoiceListDTO(items: [], nextCursor: nil) }
    var invoiceFor: @Sendable (String) throws -> FamilyInvoiceDTO = { invoiceDetail($0) }
    func invoices(studentId: String?, cursor: String?) async throws -> FamilyInvoiceListDTO {
        log("invoices:\(studentId ?? "nil"):\(cursor ?? "nil")")
        return try invoicePage(studentId, cursor)
    }
    func invoice(id: String) async throws -> FamilyInvoiceDTO {
        log("invoice:\(id)")
        return try invoiceFor(id)
    }
    var claim: @Sendable (PaymentClaimBody) throws -> PaymentClaimDTO = {
        PaymentClaimDTO(id: "pc1", invoiceId: "i1", status: "pending", amount: $0.amount ?? 0)
    }
    private var _claimKeys: [String] = []
    private var _claimBodies: [PaymentClaimBody] = []
    var claimKeys: [String] { lock.withLock { _claimKeys } }
    var claimBodies: [PaymentClaimBody] { lock.withLock { _claimBodies } }
    func paymentClaim(invoiceId: String, _ body: PaymentClaimBody, key: String) async throws -> PaymentClaimDTO {
        log("claim:\(invoiceId)")
        lock.withLock { _claimKeys.append(key); _claimBodies.append(body) }
        return try claim(body)
    }
}

func absenceDTO(_ sessionId: String, id: String? = nil, reason: String = "sick", startsAt: String = "2026-12-18T11:00:00Z") -> AbsenceDTO {
    AbsenceDTO(id: id ?? "ab-\(sessionId)", sessionId: sessionId, studentId: "a", classId: "k1", className: "Toán 9A",
               sessionStartsAt: startsAt, reason: reason, note: nil, reportedAt: "2026-12-16T01:02:00Z")
}

func child(_ id: String) -> FamilyStudentDTO {
    FamilyStudentDTO(id: id, fullName: "Con \(id)", classes: [FamilyClassDTO(id: "k\(id)", name: "Toán 9A", teacherName: "Cô Lan")])
}

func familyWeek(_ id: String, _ sessions: [FamilySessionDTO] = [], _ summary: FamilySummaryDTO = FamilySummaryDTO()) -> FamilyWeekDTO {
    FamilyWeekDTO(studentId: id, weekStart: "2026-12-14", weekEnd: "2026-12-20", summary: summary, sessions: sessions)
}

let vnZone = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
private let vn = vnZone

/// Chuỗi UTC `…Z` (như backend thật, `toISOString()`) của `day`/12 `hour`:`minute` giờ VN.
private func utc(_ day: Int, _ hour: Int, _ minute: Int) -> String {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = vn
    let date = cal.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute))!
    return date.formatted(.iso8601)
}

/// Buổi `hour`:00–`hour+1`:30 ngày `day`/12 giờ VN, gửi dạng UTC.
func familySession(_ day: Int, status: String = "taught", attendance: String? = nil, hour: Int = 18) -> FamilySessionDTO {
    FamilySessionDTO(
        sessionId: "s\(day)\(hour)", classId: "k1", className: "Toán 9A",
        startsAt: utc(day, hour, 0), endsAt: utc(day, hour + 1, 30),
        sessionStatus: status, attendanceStatus: attendance
    )
}

func consentRequired(_ version: String? = "2026-12-01") -> APIError {
    let details = version.map { #","details":{"termsVersion":"\#($0)"}"# } ?? ""
    return APIError(status: 403, body: Data(#"{"code":"CONSENT_REQUIRED","message":"","requestId":"t"\#(details)}"#.utf8), retryAfterHeader: nil)
}

/// Cùng ca với `ParentViewModelTest` bên Android: P01a, 0/1/≥2 con, đổi con, lỗi và Thử lại, 403 CONSENT_REQUIRED.
@MainActor
struct ParentModelTests {
    private let now = try! Date("2026-12-16T12:00:00Z", strategy: .iso8601)

    private func model(_ source: FakeParentSource, remembered: OSAllocatedUnfairLock<String?> = .init(initialState: nil)) -> ParentModel {
        ParentModel(source: source, remembered: { remembered.withLock { $0 } }, remember: { v in remembered.withLock { $0 = v } }, now: { now }, timeZone: vn)
    }

    @Test func noChildrenIsReadyEmptyWithoutAttendance() async {
        let source = FakeParentSource()
        let m = model(source)
        #expect(m.phase == .loading)
        await m.load()
        #expect(m.phase == .ready)
        #expect(m.children.isEmpty)
        #expect(m.selected == nil)
        #expect(source.calls == ["students"])
    }

    @Test func awayChildAsksNoWeekAndSwitchingToActiveChildDoes() async {
        let source = FakeParentSource()
        source.students = {
            var paused = child("a"), left = child("c")
            paused.status = "paused"
            paused.statusEffectiveOn = "2026-12-27"
            left.classes = []
            left.status = "left"
            left.teacherName = "Cô Lan"
            return [paused, child("b"), left]
        }
        let m = model(source, remembered: .init(initialState: "a"))
        await m.load()
        #expect(m.selectedId == "a")
        #expect(!m.weekLoading && !m.weekFailed && m.week == nil)
        #expect(source.calls == ["students"])
        #expect(source.absenceCalls.isEmpty)
        #expect(awayDay(m.children[0]) == "27/12")
        #expect(awayDay(m.children[1]) == nil)
        #expect(classLine(m.children[2]) == "Cô Lan")
        await m.select("b")
        #expect(source.calls == ["students", "attendance:b"])
        // Đổi lại em đang nghỉ: không hiện nhầm tuần của em kia.
        await m.select("c")
        #expect(m.week == nil)
    }

    @Test func oneChildIsSelectedAndWeekLoads() async throws {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        source.attendance = { familyWeek($0, [familySession(15, attendance: "present")], FamilySummaryDTO(present: 1)) }
        let remembered = OSAllocatedUnfairLock<String?>(initialState: nil)
        let m = model(source, remembered: remembered)
        await m.load()
        #expect(m.selectedId == "a")
        #expect(remembered.withLock { $0 } == "a")
        let week = try #require(m.week)
        #expect(week.days[1].mark == .present)
        #expect(week.attended == 1 && week.recorded == 1)
        #expect(!m.weekLoading)
    }

    @Test func twoChildrenRememberSelectionAndSwitchReloadsWeek() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let remembered = OSAllocatedUnfairLock<String?>(initialState: "b")
        let m = model(source, remembered: remembered)
        await m.load()
        #expect(m.selectedId == "b")

        await m.select("a")
        #expect(m.selectedId == "a")
        #expect(remembered.withLock { $0 } == "a")
        #expect(source.calls == ["students", "attendance:b", "attendance:a"])

        await m.select("khong-co")
        #expect(m.selectedId == "a")
    }

    @Test func rememberedChildGoneFallsBackToFirst() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let m = model(source, remembered: .init(initialState: "x"))
        await m.load()
        #expect(m.selectedId == "a")
    }

    @Test func foregroundRefreshDropsExpiredChildAndSelectsTheRemainingChild() async {
        let source = FakeParentSource()
        var left = child("a"), paused = child("b")
        left.status = "left"
        paused.status = "paused"
        let expired = left, remaining = paused
        source.students = { [expired, remaining] }
        let remembered = OSAllocatedUnfairLock<String?>(initialState: "a")
        let m = model(source, remembered: remembered)
        await m.load()
        #expect(m.selectedId == "a" && m.selected?.away == true)
        source.students = { [remaining] }
        await m.refreshChildren()
        #expect(m.children.map(\.id) == ["b"] && m.selectedId == "b")
        #expect(remembered.withLock { $0 } == "b")
        #expect(m.week == nil && source.calls == ["students", "students"])
    }

    @Test func childReturningWhileAppIsInBackgroundKeepsSelectionAndLoadsWeek() async {
        let source = FakeParentSource()
        var left = child("a"), paused = child("b")
        left.status = "left"
        paused.status = "paused"
        paused.statusEffectiveOn = "2026-12-15"
        let first = left, returning = paused
        source.students = { [first, returning] }
        source.attendance = { familyWeek($0, [familySession(15, attendance: "present")]) }
        let m = model(source, remembered: .init(initialState: "b"))
        await m.load()
        #expect(m.selected?.away == true && m.week == nil)
        source.students = { [first, child("b")] }
        await m.refreshChildren()
        #expect(m.selectedId == "b" && m.selected?.away == false)
        #expect(m.week != nil && source.calls == ["students", "students", "attendance:b"])
    }

    @Test func foregroundRefreshOfflineKeepsLastChildSelection() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let m = model(source, remembered: .init(initialState: "b"))
        await m.load()
        source.students = { throw APIError(kind: .offline) }
        await m.refreshChildren()
        #expect(m.phase == .ready && m.offline)
        #expect(m.children.map(\.id) == ["a", "b"] && m.selectedId == "b")
    }

    @Test func otherDeviceUnlinksChildRefreshesSilentlyWithoutJumping() async {
        let source = FakeParentSource()
        let remembered = OSAllocatedUnfairLock<String?>(initialState: nil)
        source.students = { [child("a"), child("b")] }
        let m = model(source, remembered: remembered)
        await m.load()
        // Em đang xem còn đó: giữ tuần, không tải lại tuần, không về skeleton.
        source.students = { [child("a")] }
        await m.refreshChildren()
        #expect(m.phase == .ready)
        #expect(m.children.map(\.id) == ["a"])
        #expect(source.calls == ["students", "attendance:a", "students"])
        // Mất mạng, server lỗi: giữ danh sách cũ.
        for e in [APIError(kind: .offline), APIError(kind: .http, status: 500, code: "X")] {
            source.students = { throw e }
            await m.refreshChildren()
            #expect(m.phase == .ready)
            #expect(m.children.map(\.id) == ["a"])
            #expect(m.week != nil)
        }
        // Em đang xem bị gỡ: sang em còn lại và tải tuần của em đó.
        source.students = { [child("b")] }
        await m.refreshChildren()
        #expect(m.selectedId == "b")
        #expect(remembered.withLock { $0 } == "b")
        #expect(source.calls.last == "attendance:b")
        #expect(m.goneChild == GoneChild(name: "Con a"), "báo em vừa bị gỡ")
        m.goneShown()
        // Em đang xem chuyển sang nghỉ rồi học lại: thẻ tuần theo kịp.
        var paused = child("b")
        paused.status = "paused"
        let pausedB = paused
        source.students = { [pausedB] }
        await m.refreshChildren()
        #expect(m.week == nil)
        source.students = { [child("b")] }
        await m.refreshChildren()
        #expect(m.week != nil)
        #expect(m.goneChild == nil)
        // Gỡ hết: P05.
        source.students = { [] }
        await m.refreshChildren()
        #expect(m.selected == nil)
        #expect(m.week == nil)
        #expect(m.goneChild == GoneChild(name: "Con b"))
        // Điều khoản đổi bản: P01a như mọi lời gọi gia đình.
        source.students = { throw consentRequired() }
        await m.refreshChildren()
        #expect(m.phase == .consent)
    }

    @Test func tappingNotificationDuringChildrenRefreshStillOpensTargetChild() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let m = model(source)
        await m.load()
        let gate = Gate()
        source.studentsGate = { await gate.wait() }
        let refresh = Task { await m.refreshChildren() }
        await gate.arrived(1)
        source.studentsGate = nil
        await m.openChild(ChildTarget(studentIds: ["b"], name: "Con b"))
        await gate.open()
        await refresh.value
        #expect(m.selectedId == "b")
    }

    @Test func tappingNotificationWhileFirstWeekLoadsStillOpensTargetChild() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let gate = Gate()
        source.absenceGate = { id in if id == "a" { await gate.wait() } }
        let m = model(source)
        let first = Task { await m.load() }
        await gate.arrived(1)
        #expect(m.selectedId == "a")
        await m.openChild(ChildTarget(studentIds: ["b"], name: "Con b"))
        await gate.open()
        await first.value
        #expect(m.selectedId == "b" && m.phase == .ready && m.week != nil)
    }

    /// `now` = thứ Tư 16/12/2026.
    @Test func scheduleChangedOpensTargetWeekAndReturnsToThisWeek() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        let m = model(source)
        await m.load()
        let day = "2026-12-28"
        await m.openChild(ChildTarget(studentIds: ["b"], name: nil, day: day))
        #expect(m.weekDay == day)
        #expect(source.calls.last == "attendance:b:2026-12-28")
        await m.retryWeek()
        #expect(source.calls.last == "attendance:b:2026-12-28", "Thử lại đúng tuần đó")
        await m.showThisWeek()
        #expect(m.weekDay == nil)
        #expect(source.calls.last == "attendance:b")
        // Đổi con, hoặc tin khác không có ngày: về tuần này.
        await m.openChild(ChildTarget(studentIds: ["b"], name: nil, day: day))
        await m.select("a")
        #expect(m.weekDay == nil)
        #expect(source.calls.last == "attendance:a")
        await m.openChild(ChildTarget(studentIds: [], name: nil, day: day))
        #expect(m.weekDay == day)
        await m.openChild(ChildTarget(studentIds: [], name: nil))
        #expect(m.weekDay == nil)
        // Buổi trong tuần này (Chủ nhật 20/12): như cũ.
        await m.openChild(ChildTarget(studentIds: [], name: nil, day: "2026-12-20"))
        #expect(m.weekDay == nil)
        #expect(source.calls.last == "attendance:a")
        // Em không còn xem được: em khác hiện tuần này.
        await m.openChild(ChildTarget(studentIds: ["x"], name: nil, day: day))
        #expect(m.weekDay == nil)
    }

    @Test func invoiceFilterOnlyKeepsExistingChildWhenChipsExist() {
        let two = [child("a"), child("b")]
        #expect(invoiceFilter("b", two) == "b")
        #expect(invoiceFilter("x", two) == nil)
        #expect(invoiceFilter("a", [child("a")]) == nil)
        #expect(invoiceFilter(nil, two) == nil)
    }

    @Test func weekRangeCrossesYearBoundary() {
        #expect(weekRange("2027-01-03") == "28/12 – 03/01")
    }

    @Test func consentRequiredThenAcceptReloads() async {
        let source = FakeParentSource()
        let consented = OSAllocatedUnfairLock(initialState: false)
        source.students = { if consented.withLock({ $0 }) { [child("a")] } else { throw consentRequired() } }
        source.accept = { consented.withLock { $0 = true } }
        let m = model(source)
        await m.load()
        #expect(m.phase == .consent)
        #expect(m.termsVersion == "2026-12-01")

        await m.accept()
        #expect(m.phase == .ready)
        #expect(m.selectedId == "a")
        #expect(!m.accepting)
        #expect(source.calls == ["students", "accept", "students", "attendance:a"])
    }

    @Test func consentRequiredWithoutVersionAsksStatus() async {
        let source = FakeParentSource()
        source.students = { throw consentRequired(nil) }
        source.status = { ConsentStatusDTO(currentTermsVersion: "2027-01-01") }
        let m = model(source)
        await m.load()
        #expect(m.phase == .consent)
        #expect(m.termsVersion == "2027-01-01")
    }

    @Test func acceptNetworkErrorKeepsKeyOtherErrorRenews() async {
        let source = FakeParentSource()
        source.students = { throw consentRequired() }
        source.accept = { throw APIError(kind: .offline) }
        let m = model(source)
        await m.load()
        await m.accept()
        #expect(m.consentError == .network)
        #expect(m.phase == .consent)
        await m.accept()
        #expect(Set(source.keys).count == 1)

        source.accept = { throw APIError(kind: .http, status: 429, code: "RATE_LIMITED") }
        await m.accept()
        #expect(m.consentError == .generic)
        // 429 không cho biết lần trước đã ghi chưa: vẫn khóa cũ. 422 là từ chối hẳn: lần sau khóa mới.
        source.accept = { throw APIError(kind: .http, status: 422, code: "VALIDATION_FAILED") }
        await m.accept()
        #expect(Set(source.keys).count == 1)
        await m.accept()
        #expect(Set(source.keys).count == 2)
    }

    @Test func staleTermsFetchesNewVersion() async {
        let source = FakeParentSource()
        source.students = { throw consentRequired("v1") }
        source.accept = { throw APIError(kind: .http, status: 409, code: "CONFLICT_STALE") }
        source.status = { ConsentStatusDTO(currentTermsVersion: "v2") }
        let m = model(source)
        await m.load()
        await m.accept()
        #expect(m.consentError == .stale)
        #expect(m.termsVersion == "v2")
    }

    @Test func childrenNetworkErrorFailsOfflineThenRetry() async {
        let source = FakeParentSource()
        let fail = OSAllocatedUnfairLock(initialState: true)
        source.students = { if fail.withLock({ $0 }) { throw APIError(kind: .offline) } else { [child("a")] } }
        let m = model(source)
        await m.load()
        #expect(m.phase == .failed)
        #expect(m.offline)

        // "Thử lại" giữ màn, nút quay (Figma M23).
        let gate = AsyncGate()
        source.studentsGate = { await gate.wait() }
        async let again: Void = m.load()
        await eventually { m.retrying }
        #expect(m.retrying && m.phase == .failed)
        await gate.open()
        await again
        #expect(!m.retrying && m.phase == .failed)
        source.studentsGate = nil

        fail.withLock { $0 = false }
        await m.load()
        #expect(m.phase == .ready)
        #expect(!m.offline && !m.retrying)
    }

    @Test func childrenServerErrorFailsNotOffline() async {
        let source = FakeParentSource()
        source.students = { throw APIError(kind: .http, status: 500, code: "INTERNAL") }
        let m = model(source)
        await m.load()
        #expect(m.phase == .failed)
        #expect(!m.offline)
    }

    @Test func weekErrorThenRetry() async {
        let source = FakeParentSource()
        let fail = OSAllocatedUnfairLock(initialState: true)
        source.students = { [child("a")] }
        source.attendance = { id in if fail.withLock({ $0 }) { throw APIError(kind: .timeout) } else { familyWeek(id) } }
        let m = model(source)
        await m.load()
        #expect(m.weekFailed)
        #expect(m.offline)
        #expect(m.phase == .ready)

        fail.withLock { $0 = false }
        await m.retryWeek()
        #expect(!m.weekFailed)
        #expect(m.week?.days.count == 7)
    }

    @Test func consentRequiredOnWeekGoesToConsent() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        source.attendance = { _ in throw consentRequired("v3") }
        let m = model(source)
        await m.load()
        #expect(m.phase == .consent)
        #expect(m.termsVersion == "v3")
    }
}

@MainActor
struct ParentAbsenceListTests {
    private func model(_ source: FakeParentSource) -> ParentModel {
        ParentModel(source: source, now: { try! Date("2026-12-16T12:00:00Z", strategy: .iso8601) }, timeZone: vnZone)
    }

    @Test func loadsAbsencesAndCancel204RemovesIt() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        let list = OSAllocatedUnfairLock(initialState: [absenceDTO("s1"), absenceDTO("s2")])
        source.absenceList = { _ in list.withLock { $0 } }
        source.cancel = { id in list.withLock { $0.removeAll { $0.id == id } } }
        let m = model(source)
        await m.load()
        #expect(m.absences.map(\.id) == ["ab-s1", "ab-s2"])
        await m.cancelAbsence("ab-s1")
        #expect(m.absences.map(\.id) == ["ab-s2"])
        #expect(m.cancelling == nil)
        #expect(m.notice == nil)
    }

    @Test func cancel409StartedNotifiesAndRefreshes() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        source.absenceList = { _ in [absenceDTO("s1")] }
        source.cancel = { _ in throw APIError(kind: .http, status: 409, code: "ABSENCE_SESSION_STARTED") }
        let m = model(source)
        await m.load()
        await m.cancelAbsence("ab-s1")
        #expect(m.notice == .started)
        #expect(source.absenceCalls == ["absences:a", "cancel:ab-s1", "absences:a"])
        m.noticeShown()
        #expect(m.notice == nil)
    }

    @Test func refreshAbsencesAndConsentRequired() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        let list = OSAllocatedUnfairLock(initialState: [AbsenceDTO]())
        source.absenceList = { _ in list.withLock { $0 } }
        let m = model(source)
        await m.load()
        list.withLock { $0 = [absenceDTO("s9")] }
        await m.refreshAbsences()
        #expect(m.absences.map(\.id) == ["ab-s9"])

        source.absenceList = { _ in throw consentRequired("v9") }
        await m.refreshAbsences()
        #expect(m.phase == .consent)
    }
}

/// Cổng mở bằng tay cho test: `wait()` treo tới khi `open()`.
final class TestGate: @unchecked Sendable {
    private let state = OSAllocatedUnfairLock<(open: Bool, waiters: [CheckedContinuation<Void, Never>])>(initialState: (false, []))
    func wait() async {
        await withCheckedContinuation { c in
            let resume = state.withLock { s -> Bool in
                if s.open { return true }
                s.waiters.append(c)
                return false
            }
            if resume { c.resume() }
        }
    }
    func open() {
        let waiters = state.withLock { s -> [CheckedContinuation<Void, Never>] in
            s.open = true
            defer { s.waiters = [] }
            return s.waiters
        }
        waiters.forEach { $0.resume() }
    }
}

@MainActor
struct ParentAbsenceRaceTests {
    private func model(_ source: FakeParentSource) -> ParentModel {
        ParentModel(source: source, now: { try! Date("2026-12-16T12:00:00Z", strategy: .iso8601) }, timeZone: vnZone)
    }

    private func waitUntil(_ cond: @escaping () -> Bool) async {
        for _ in 0..<500 where !cond() { try? await Task.sleep(for: .milliseconds(2)) }
    }

    /// Đổi con A → B trong lúc báo vắng của A còn chậm: tuần của B vẫn tải xong (không kẹt skeleton).
    @Test func fastSwitchWithSlowAbsencesStillLoadsNewWeek() async {
        let source = FakeParentSource()
        source.students = { [child("a"), child("b")] }
        source.absenceList = { id in [absenceDTO("s-\(id)")] }
        let gate = TestGate()
        source.absenceGate = { id in if id == "a" { await gate.wait() } }
        let m = model(source)
        let loading = Task { await m.load() }
        await waitUntil { source.absenceCalls.contains("absences:a") }
        await m.select("b")
        gate.open()
        await loading.value
        #expect(m.selectedId == "b")
        #expect(!m.weekLoading)
        #expect(m.week != nil)
        #expect(m.absences.map(\.id) == ["ab-s-b"])
    }

    /// Danh sách cũ đang tải không làm hiện lại báo vắng vừa hủy.
    @Test func staleRefreshDoesNotResurrectCancelledAbsence() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        source.absenceList = { _ in [absenceDTO("s1"), absenceDTO("s2")] }
        let m = model(source)
        await m.load()
        let gate = TestGate()
        source.absenceGate = { _ in await gate.wait() }
        let refresh = Task { await m.refreshAbsences() }
        await waitUntil { source.absenceCalls.filter { $0 == "absences:a" }.count == 2 }
        await m.cancelAbsence("ab-s1")
        gate.open()
        await refresh.value
        #expect(m.absences.map(\.id) == ["ab-s2"])
    }
}

struct ParentRulesTests {
    private let now = try! Date("2026-12-17T12:00:00Z", strategy: .iso8601) // T5 17/12 19:00 giờ VN

    @Test func groupsSessionsIntoSevenDaysByServerOffset() {
        let w = weekView(familyWeek("a", [
            familySession(14, attendance: "present"),
            familySession(15, attendance: "unexcused"),
            familySession(16, attendance: "excused"),
            familySession(17, status: "planned", hour: 20), // 20:00 > 19:00: sắp tới
            familySession(17, status: "planned", hour: 8), // đã qua, chưa điểm danh
            familySession(18, status: "cancelled"),
            familySession(19, attendance: "late"),
        ], FamilySummaryDTO(present: 1, late: 1, excused: 1, unexcused: 1, notRecorded: 1, upcoming: 1)), now: now, timeZone: vn)
        #expect(w.days.map(\.mark) == [.present, .absent, .excused, .notRecorded, .cancelled, .late, .none])
        #expect(w.days.first?.weekday == 1 && w.days.first?.day == 14)
        #expect(w.attended == 2 && w.recorded == 4)
        #expect(w.next == "T5 17/12 · 20:00")
    }

    /// 06:00 T2 14/12 giờ VN = 23:00Z ngày 13/12: phải nằm ở ô Thứ Hai, không rơi khỏi lưới.
    @Test func utcTimesUseZoneAndEarlyMondayStaysOnMonday() {
        let early = familySession(14, attendance: "present", hour: 6)
        #expect(early.startsAt == "2026-12-13T23:00:00Z")
        let w = weekView(familyWeek("a", [early]), now: now, timeZone: vn)
        #expect(w.days[0].mark == .present)
        #expect(w.days.dropFirst().allSatisfy { $0.mark == .none })

        let next = weekView(familyWeek("a", [familySession(18, status: "planned", hour: 6)]), now: now, timeZone: vn).next
        #expect(next == "T6 18/12 · 06:00")
    }

    @Test func absentWinsWhenSeveralSessionsOneDay() {
        let w = weekView(familyWeek("a", [familySession(15, attendance: "present", hour: 8), familySession(15, attendance: "unexcused")]), now: now, timeZone: vn)
        #expect(w.days[1].mark == .absent)
    }

    @Test func emptyWeekAndBadDatesAreSkipped() {
        var bad = familySession(15)
        bad = FamilySessionDTO(sessionId: bad.sessionId, classId: bad.classId, className: bad.className, startsAt: "khong-phai-gio",
                               endsAt: bad.endsAt, sessionStatus: bad.sessionStatus)
        let w = weekView(familyWeek("a", [bad]), now: now, timeZone: vn)
        #expect(w.days.map(\.mark) == Array(repeating: .none, count: 7))
        #expect(w.next == nil)
        #expect(w.recorded == 0)
    }

    @Test func classLineAndWeekday() {
        #expect(classLine(child("a")) == "Toán 9A · Cô Lan")
        #expect(classLine(FamilyStudentDTO(id: "x", fullName: "X")) == "")
        #expect(weekdayShort(7) == "CN")
    }
}

/// Giải mã đúng ví dụ của contract và gửi đúng body, header (cùng ca với `ParentApiTest` bên Android).
struct ParentAPITests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))

    @Test func studentsAndAttendanceDecodeContractExamples() async throws {
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/family/students":
                Stub(status: 200, json: #"{"items":[{"id":"s1","fullName":"Nguyễn Minh Anh","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Lan"}]}]}"#)
            default:
                // Ví dụ contract thiếu `upcoming`: mặc định 0.
                Stub(status: 200, json: #"{"studentId":"s1","weekStart":"2026-12-14","weekEnd":"2026-12-20","summary":{"present":1,"late":0,"excused":0,"unexcused":1,"notRecorded":0},"sessions":[{"sessionId":"x","classId":"c1","className":"Toán 9A","startsAt":"2026-12-15T18:00:00+07:00","endsAt":"2026-12-15T19:30:00+07:00","sessionStatus":"taught","isMakeup":false,"attendanceStatus":"present"},{"sessionId":"y","classId":"c1","className":"Toán 9A","startsAt":"2026-12-17T18:00:00+07:00","endsAt":"2026-12-17T19:30:00+07:00","sessionStatus":"cancelled","isMakeup":true,"attendanceStatus":null}]}"#)
            }
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        let list = try await api.students()
        #expect(list.first?.classes.first?.teacherName == "Cô Lan")
        #expect(list.first?.classes.first?.chargeExcused == nil) // backend cũ chưa trả
        let withField = #"{"items":[{"id":"s1","fullName":"An","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Lan","chargeExcused":true},{"id":"c2","name":"Lý 8","teacherName":"Cô Lan","chargeExcused":false}]}]}"#
        let decoded = try JSONDecoder().decode(FamilyStudentListDTO.self, from: Data(withField.utf8))
        #expect(decoded.items.first?.classes.map(\.chargeExcused) == [true, false])
        let w = try await api.attendance(studentId: "s1", week: nil)
        #expect(w.summary.upcoming == 0)
        #expect(w.sessions[1].attendanceStatus == nil)
        #expect(w.sessions[1].isMakeup)
        let req = try #require(server.requests(to: "family/students/s1/attendance").first)
        #expect(req.url?.query == nil)
    }

    @Test func consentStatusAndAcceptSendsIdempotencyKey() async throws {
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/consents/status":
                Stub(status: 200, json: #"{"role":"parent","currentTermsVersion":"2026-12-01","accepted":false,"acceptedAt":null,"acceptedTermsVersion":null}"#)
            default:
                Stub(status: 201, json: #"{"id":"c1","role":"parent","termsVersion":"2026-12-01","acceptedAt":"2026-12-15T10:30:00+07:00"}"#)
            }
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        let status = try await api.consentStatus()
        #expect(status.currentTermsVersion == "2026-12-01")
        #expect(!status.accepted)
        #expect(server.requests(to: "consents/status").first?.url?.query == "role=parent")

        try await api.acceptConsent(termsVersion: "2026-12-01", key: "k-1")
        let req = try #require(server.requests(to: "consents").first)
        #expect(req.value(forHTTPHeaderField: "Idempotency-Key") == "k-1")
        #expect(req.jsonBody == ["role": "parent", "termsVersion": "2026-12-01"])
    }

    @Test("Điểm của con: thiếu trường mới hay loại lạ vẫn đọc được")
    func familyGrades() async throws {
        let server = MockServer { _ in
            Stub(status: 200, json: """
            {"classes":[{"classId":"c1","className":"Toán 9A","status":"current","average":8.3,"items":[
              {"id":"g1","name":"Bài 1","kind":"quiz_v9","date":"2026-11-05","scale":10,"weight":2,"score":8.25,"comment":null,"moi":1},
              {"id":"g2","name":"Bài 2","kind":"homework","date":"2026-10-26","scale":10,"score":null,"comment":"Thiếu bài 4"}]},
              {"classId":"c2","className":"Lý 9","status":"frozen_v9","average":null,"items":[],"rank":3},
              {"classId":"c3","className":"Hóa 9"}]}
            """)
        }
        let g = try await ParentAPI(api: server.makeClient(tokenStore: store)).grades(studentId: "s1")
        #expect(server.requests(to: "family/students/s1/grades").count == 1)
        #expect(g.classes[0].items[0].score == 8.25)
        #expect(g.classes[0].items[1].score == nil)
        #expect(g.classes[0].items[1].weight == 1)
        #expect(g.classes[0].items[1].comment == "Thiếu bài 4")
        #expect(g.classes[1].average == nil)
        #expect(g.classes[2].status == "current" && g.classes[2].items.isEmpty)
    }

    @Test func consentRequiredErrorExposesTermsVersion() async {
        let server = MockServer { _ in
            Stub(status: 403, json: #"{"code":"CONSENT_REQUIRED","message":"x","details":{"termsVersion":"2026-12-01"},"requestId":"r"}"#)
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        do {
            _ = try await api.students()
            Issue.record("phải ném lỗi")
        } catch let e as APIError {
            #expect(e.consentTermsVersion == .some("2026-12-01"))
        } catch {
            Issue.record("lỗi lạ \(error)")
        }
        #expect(APIError(kind: .offline).consentTermsVersion == nil)
    }

    @Test func absenceEndpointsSendFieldsKeyAndOmitEmptyNote() async throws {
        let created = #"{"id":"r1","sessionId":"s1","studentId":"st1","classId":"c1","className":"Toán 9A","sessionStartsAt":"2026-12-15T18:00:00+07:00","reason":"sick","note":null,"reportedAt":"2026-12-15T08:10:00+07:00"}"#
        let server = MockServer { request in
            switch (request.httpMethod, request.url?.path) {
            case ("DELETE", _): .noContent
            case ("GET", "/v1/family/absence-requests"): Stub(status: 200, json: #"{"items":[\#(created)]}"#)
            case ("GET", _): Stub(status: 200, json: #"{"studentId":"st1","weekStart":"2026-12-21","weekEnd":"2026-12-27","summary":{},"sessions":[]}"#)
            default: Stub(status: 201, json: created)
            }
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        let r = try await api.reportAbsence(AbsenceBody(sessionId: "s1", studentId: "st1", reason: "sick"), key: "k-2")
        #expect(r.id == "r1")
        let post = try #require(server.requests(to: "family/absence-requests").first { $0.httpMethod == "POST" })
        #expect(post.value(forHTTPHeaderField: "Idempotency-Key") == "k-2")
        #expect(post.jsonBody == ["sessionId": "s1", "studentId": "st1", "reason": "sick"])

        _ = try await api.reportAbsence(AbsenceBody(sessionId: "s1", studentId: "st1", reason: "other", note: "Đi khám"), key: "k-3")
        #expect(server.requests(to: "family/absence-requests").filter { $0.httpMethod == "POST" }.last?.jsonBody["note"] == "Đi khám")

        #expect(try await api.absences(studentId: "st1").first?.sessionId == "s1")
        #expect(server.requests(to: "family/absence-requests").first { $0.httpMethod == "GET" }?.url?.query == "studentId=st1")

        try await api.cancelAbsence(id: "r1")
        #expect(server.requests(to: "family/absence-requests/r1").first?.httpMethod == "DELETE")

        _ = try await api.attendance(studentId: "st1", week: "2026-12-21")
        #expect(server.requests(to: "family/students/st1/attendance").first?.url?.query == "week=2026-12-21")
    }
}

struct IsoDateTests {
    /// Backend gửi `toISOString()` (có `.000Z`); bộ đọc ISO mặc định của Swift từ chối phần lẻ giây.
    @Test func readsWithAndWithoutFractionalSeconds() {
        let plain = isoDate("2026-12-13T23:00:00Z")
        #expect(plain != nil)
        #expect(isoDate("2026-12-13T23:00:00.000Z") == plain)
        #expect(isoDate("2026-12-14T06:00:00+07:00") == plain)
        #expect(isoDate("không phải ngày") == nil)
    }
}

/// #45: đọc ô "Dán link hoặc nhập mã mời", cùng ca với `InviteRulesTest` bên Android.
struct InviteRulesTests {
    @Test func appLinkOnlyAcceptsExactSchemeHostAndPath() {
        #expect(parseInviteLink("https://dayhoc.app/i/#t=q3Zp8mT1_x-V0k") == InviteLink(token: "q3Zp8mT1_x-V0k"))
        #expect(parseInviteLink("https://dayhoc.app/i/?utm_source=zalo#x=1&t=abc&y=2") == InviteLink(token: "abc"))
        for other in [
            nil, "", "http://dayhoc.app/i/#t=abc", "dayhoc://dayhoc.app/i/#t=abc", "https://evil.app/i/#t=abc",
            "https://dayhoc.app.evil.com/i/#t=abc", "https://dayhoc.app@evil.com/i/#t=abc", "https://x@dayhoc.app/i/#t=abc",
            "https://dayhoc.app:8443/i/#t=abc", "https://dayhoc.app/i#t=abc", "https://dayhoc.app/i/x#t=abc",
            "https://dayhoc.app/terms#t=abc", "https://evil.app/#https://dayhoc.app/i/#t=abc",
        ] { #expect(parseInviteLink(other) == nil, "\(other ?? "nil")") }
    }

    /// Link của DayHoc nhưng mất hoặc hỏng mã: vẫn nhận để báo không dùng được.
    @Test func ownLinkWithBrokenTokenIsKept() {
        for broken in ["", "#", "#t=", "?t=abc", "#t=a%20b", "#t=" + String(repeating: "a", count: 129)] {
            #expect(parseInviteLink("https://dayhoc.app/i/\(broken)") == InviteLink(token: nil), "\(broken)")
        }
    }

    @Test func linkLongerThan2048IsIgnored() {
        let base = "https://dayhoc.app/i/?x=#t=abc"
        let longest = base.replacingOccurrences(of: "x=", with: "x=" + String(repeating: "a", count: 2048 - base.count))
        #expect(parseInviteLink(longest) == InviteLink(token: "abc"))
        #expect(parseInviteLink(longest.replacingOccurrences(of: "x=", with: "x=a")) == nil)
    }

    @Test func tokenIsNotPrinted() {
        let link = parseInviteLink("https://dayhoc.app/i/#t=bimat")
        #expect(!String(describing: link).contains("bimat") && !String(reflecting: link).contains("bimat"))
    }

    @Test func expiryUsesDeviceZoneAndHidesBadDate() {
        #expect(formatInviteExpiry("2026-11-16T10:30:00.000Z", vnZone) == "17:30, 16/11/2026")
        #expect(formatInviteExpiry("hôm qua", vnZone) == nil)
    }

    @Test func codeNormalizesSpacesDashesCase() {
        #expect(parseInviteInput("7K3QZ9XM") == .code("7K3QZ9XM"))
        #expect(parseInviteInput("  7k3q-z9xm \n") == .code("7K3QZ9XM"))
        #expect(parseInviteInput("7K3Q Z9XM") == .code("7K3QZ9XM"))
        // I, L, O hợp lệ: server tự đổi theo Crockford.
        #expect(parseInviteInput("ilo12345") == .code("ILO12345"))
    }

    @Test func tenCharCodeContinuousOrGrouped() {
        let want = InviteInput.code("7K3QZ9XM4W")
        for raw in ["7K3QZ9XM4W", " 7k3qz-9xm4w\n", "7K3QZ 9XM4W", "7K3 QZ9 XM4W", "Hoặc nhập mã 7k3qz9xm4w trong ứng dụng."] {
            #expect(parseInviteInput(raw) == want, "\(raw)")
        }
        #expect(parseInviteInput("7K3QZ9XM4U") == nil)
        #expect(parseInviteInput("7K3QZ9XM4WA") == nil)
        #expect(parseInviteInput("mã 7K3QZ9XM hoặc 7K3QZ9XM4W") == nil)
        // Chữ không dấu đứng cạnh mã 8 ký tự: gộp lại vừa đủ 10 nhưng không phải mã.
        for raw in ["Ma 7K3QZ9XM", "Ma moi 7K3QZ9XM", "7K3QZ9XM nha", "Ma\u{00a0}7K3QZ9XM"] {
            #expect(parseInviteInput(raw) == .code("7K3QZ9XM"), "\(raw)")
        }
        #expect(parseInviteInput("Ma 7K3Q-Z9XM") == nil)
        #expect(parseInviteInput("Ma 7K3Q Z9XM") == nil)
    }

    @Test func tenCharCodeWithShortTailGroupIsNotTruncatedToEight() {
        let want = InviteInput.code("7K3QZ9XM4W")
        for raw in ["7K3QZ9XM-4W", "7K3QZ9XM 4W", "7K3QZ9XM 4 W", "7K 3Q Z9 XM 4W"] {
            #expect(parseInviteInput(raw) == want, "\(raw)")
        }
        // Gõ dở, hoặc nhóm cuối nằm trong câu: không gửi 8 ký tự đầu.
        for raw in ["7K3QZ9XM 4", "7K3QZ9XM-4", "Ma 7K3QZ9XM 4W", "mã 7K3QZ9XM-4W trong ứng dụng"] {
            #expect(parseInviteInput(raw) == nil, "\(raw)")
        }
        #expect(!canSubmitInvite("7K3QZ9XM 4"))
        #expect(!canSubmitInvite("7K3QZ9XM-4"))
        #expect(canSubmitInvite("7K3QZ9XM-4W"))
    }

    @Test func canSubmitInviteEnablesAtEightOrTenAndForLinksOrMessages() {
        for on in [
            "7K3QZ9XM", "7k3q-z9xm", "7K3QZ9XM4W", "7K3QZ 9XM4W", "Ma moi 7K3QZ9XM",
            // Đủ độ dài mà sai ký tự, link mất mã: vẫn bấm được để đọc lỗi.
            "7K3QZ9XU", "https://dayhoc.app/i/#t=abc", "https://dayhoc.app/i/",
        ] {
            #expect(canSubmitInvite(on), "\(on)")
        }
        for off in ["", "  ", "7K3Q", "7K3QZ9X", "7K3QZ9XM4", "7K3Q-Z9XM-4", "7K3QZ9XM4WA"] {
            #expect(!canSubmitInvite(off), "\(off)")
        }
    }

    @Test func linkTakesTokenFromFragment() {
        #expect(parseInviteInput(" https://dayhoc.app/i#t=q3Zp8mT1xV0k ") == .token("q3Zp8mT1xV0k"))
        #expect(parseInviteInput("https://dayhoc.app/i#x=1&t=abc") == .token("abc"))
        #expect(parseInviteInput("https://dayhoc.app/i") == nil)
        #expect(parseInviteInput("https://dayhoc.app/i?t=abc") == nil)
        #expect(parseInviteInput("https://dayhoc.app/i#t=") == nil)
    }

    @Test func pastedTeacherShareMessage() {
        let share = "Mời anh/chị theo dõi việc học của Nguyễn Minh Anh trên DayHoc: https://dayhoc.app/i#t=q3Zp8mT1_x-V0k\n"
            + "Hoặc nhập mã 7K3QZ9XM trong ứng dụng (mã dùng trong 48 giờ, link hết hạn sau 7 ngày)."
        // Có link thì link thắng, token dừng ở hết ký tự base64url.
        #expect(parseInviteInput(share) == .token("q3Zp8mT1_x-V0k"))
        #expect(parseInviteInput("Hoặc nhập mã 7k3qz9xm trong ứng dụng (mã dùng trong 48 giờ).") == .code("7K3QZ9XM"))
        // Hai mã trong câu: không đoán.
        #expect(parseInviteInput("mã 7K3QZ9XM hoặc AAAABBBB") == nil)
    }

    @Test func garbageIsRejected() {
        for raw in ["", "7K3QZ9X", "7K3QZ9XMA", "7K3QZ9XU", "xin chào cô"] {
            #expect(parseInviteInput(raw) == nil, "\(raw)")
        }
    }

    @Test func countdown() {
        #expect(formatCountdown(845) == "14:05")
        #expect(formatCountdown(-3) == "00:00")
    }
}

/// #45: P05a trên ParentModel, cùng ca với `InviteViewModelTest` bên Android.
@MainActor
struct ParentInviteTests {
    private let start = try! Date("2026-12-16T12:00:00Z", strategy: .iso8601)

    private func model(_ source: FakeParentSource, clock: OSAllocatedUnfairLock<Date>, remembered: OSAllocatedUnfairLock<String?> = .init(initialState: nil)) -> ParentModel {
        ParentModel(source: source, remembered: { remembered.withLock { $0 } }, remember: { v in remembered.withLock { $0 = v } },
                    now: { clock.withLock { $0 } }, timeZone: vnZone)
    }

    @Test func successReloadsSelectsNewChildAndAnnounces() async {
        let source = FakeParentSource()
        let linked = OSAllocatedUnfairLock(initialState: false)
        source.students = { linked.withLock { $0 } ? [child("a"), FamilyStudentDTO(id: "new", fullName: "Nguyễn Minh")] : [child("a")] }
        source.redeem = { _ in
            linked.withLock { $0 = true }
            return InviteAcceptedDTO(membershipId: "m1", studentId: "new", studentName: "Nguyễn Minh")
        }
        let remembered = OSAllocatedUnfairLock<String?>(initialState: nil)
        let m = model(source, clock: .init(initialState: start), remembered: remembered)
        await m.load()
        #expect(m.selectedId == "a")
        await m.redeem(" 7k3q-z9xm ")
        #expect(!m.redeeming)
        #expect(m.selectedId == "new")
        #expect(remembered.withLock { $0 } == "new")
        #expect(m.added == "Nguyễn Minh")
        #expect(source.calls == ["students", "attendance:a", "redeem:7K3QZ9XM", "students", "attendance:new"])
        m.addedShown()
        #expect(m.added == nil)
    }

    /// Link không nhận thẳng ở đây, phải qua thẻ lời mời.
    @Test func linkIsNotAcceptedHere() async {
        let source = FakeParentSource()
        let m = model(source, clock: .init(initialState: start))
        await m.load()
        await m.redeem("https://dayhoc.app/i/#t=tok123")
        #expect(source.inviteKeys.isEmpty)
    }

    @Test func badFormatDoesNotCallServer() async {
        let source = FakeParentSource()
        let m = model(source, clock: .init(initialState: start))
        await m.load()
        await m.redeem("abc")
        #expect(m.inviteError == .format)
        #expect(source.inviteKeys.isEmpty)
        m.clearInviteError()
        #expect(m.inviteError == nil)
    }

    @Test func gone410IsInvalidSameInputKeepsKeyChangedInputNewKey() async {
        let source = FakeParentSource()
        source.redeem = { _ in throw APIError(status: 410, body: Data(#"{"code":"INVITE_INVALID","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) }
        let m = model(source, clock: .init(initialState: start))
        await m.load()
        await m.redeem("7K3QZ9XM")
        #expect(m.inviteError == .invalid)
        #expect(!m.redeeming)
        // Cùng khóa: server phát lại 410 đã lưu, không tính thêm một lần sai.
        await m.redeem("7K3QZ9XM")
        #expect(source.inviteKeys[0] == source.inviteKeys[1])
        await m.redeem("AAAABBBB")
        #expect(source.inviteKeys[0] != source.inviteKeys[2])
    }

    /// Nhận lời mời lúc lần tải đầu còn chờ: lần đó tải lại thêm một lượt, con mới vẫn hiện và được chọn.
    @Test func redeemDuringInitialLoadStillSelectsNewChild() async {
        let source = FakeParentSource()
        let linked = OSAllocatedUnfairLock(initialState: false)
        source.students = { linked.withLock { $0 } ? [child("a"), child("new")] : [child("a")] }
        source.redeem = { _ in
            linked.withLock { $0 = true }
            return InviteAcceptedDTO(membershipId: "m1", studentId: "new", studentName: "Con new")
        }
        let gate = TestGate()
        source.absenceGate = { id in if id == "a" { await gate.wait() } }
        let m = model(source, clock: .init(initialState: start))
        let loading = Task { await m.load() }
        for _ in 0..<500 where !source.absenceCalls.contains("absences:a") { try? await Task.sleep(for: .milliseconds(2)) }
        await m.redeem("7K3QZ9XM")
        gate.open()
        await loading.value
        #expect(m.children.map(\.id) == ["a", "new"])
        #expect(m.selectedId == "new")
    }

    @Test func locked429CountsDownFromRetryAfterAndBlocksUntilExpiry() async {
        let source = FakeParentSource()
        source.redeem = { _ in
            throw APIError(status: 429, body: Data(#"{"code":"INVITE_CODE_LOCKED","message":"","requestId":"t","details":{"retryAfterSec":840}}"#.utf8), retryAfterHeader: "840")
        }
        let clock = OSAllocatedUnfairLock(initialState: start)
        let m = model(source, clock: clock)
        await m.load()
        await m.redeem("7K3QZ9XM")
        #expect(m.lockedUntil == start.addingTimeInterval(840))
        #expect(m.inviteError == nil)
        await m.redeem("7K3QZ9XM")
        #expect(source.inviteKeys.count == 1)
        clock.withLock { $0 = start.addingTimeInterval(841) }
        await m.redeem("7K3QZ9XM")
        #expect(source.inviteKeys.count == 2)
    }

    @Test func consentRequiredGoesToConsent() async {
        let source = FakeParentSource()
        source.redeem = { _ in throw consentRequired("2026-12-20") }
        let m = model(source, clock: .init(initialState: start))
        await m.load()
        await m.redeem("7K3QZ9XM")
        #expect(m.phase == .consent)
        #expect(m.termsVersion == "2026-12-20")
        #expect(!m.redeeming)
    }

    @Test func offlineRetryKeepsKeyChangedCodeNewKey() async {
        let source = FakeParentSource()
        source.redeem = { _ in throw APIError(kind: .offline) }
        let m = model(source, clock: .init(initialState: start))
        await m.load()
        await m.redeem("7K3QZ9XM")
        #expect(m.inviteError == .network)
        await m.redeem("7k3q z9xm")
        #expect(source.inviteKeys[0] == source.inviteKeys[1])

        source.redeem = { _ in throw APIError(status: 503, body: Data(), retryAfterHeader: nil) }
        await m.redeem("7K3QZ9XM")
        #expect(m.inviteError == .generic)
        #expect(source.inviteKeys[0] == source.inviteKeys[2])

        await m.redeem("AAAABBBB")
        #expect(source.inviteKeys[0] != source.inviteKeys[3])
    }
}

/// Body và header của `invites/redeem-code`, `invites/accept` (cùng ca với `ParentApiTest` bên Android).
struct ParentInviteAPITests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))

    @Test func redeemCodeAndAcceptSendBodyAndKey() async throws {
        let server = MockServer { _ in
            Stub(status: 200, json: #"{"membershipId":"019a8f3e-9b21-7f66-9d2e-3c4d5e6f7a81","studentId":"st1","studentName":"Nguyễn Minh Anh"}"#)
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        let r = try await api.redeemCode("7K3QZ9XM", key: "k-4")
        #expect(r.studentName == "Nguyễn Minh Anh")
        let req = try #require(server.requests(to: "invites/redeem-code").first)
        #expect(req.httpMethod == "POST")
        #expect(req.value(forHTTPHeaderField: "Idempotency-Key") == "k-4")
        #expect(req.jsonBody == ["code": "7K3QZ9XM"])

        #expect(try await api.acceptInvite(token: "q3Zp8mT1", key: "k-5").studentId == "st1")
        let accept = try #require(server.requests(to: "invites/accept").first)
        #expect(accept.value(forHTTPHeaderField: "Idempotency-Key") == "k-5")
        #expect(accept.jsonBody == ["token": "q3Zp8mT1"])
    }

    @Test func previewSendsToken() async throws {
        let server = MockServer { _ in
            Stub(status: 200, json: #"{"teacherName":"Cô Lan","studentGivenName":"Anh","expiresAt":"2026-12-21T09:00:00+07:00"}"#)
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        #expect(try await api.previewInvite(token: "q3Zp8mT1").studentGivenName == "Anh")
        #expect(try #require(server.requests(to: "invites/preview").first).jsonBody == ["token": "q3Zp8mT1"])
    }

    @Test func lockedErrorReadsRetryAfter() async {
        let server = MockServer { _ in
            Stub(status: 429, json: #"{"code":"INVITE_CODE_LOCKED","message":"x","details":{"retryAfterSec":840},"requestId":"r"}"#)
        }
        let api = ParentAPI(api: server.makeClient(tokenStore: store))
        do {
            _ = try await api.redeemCode("7K3QZ9XM", key: "k-6")
            Issue.record("phải ném lỗi")
        } catch let e as APIError {
            #expect(e.code == ParentAPI.inviteCodeLocked)
            #expect(e.retryAfterSec == 840)
        } catch {
            Issue.record("lỗi lạ \(error)")
        }
    }
}
