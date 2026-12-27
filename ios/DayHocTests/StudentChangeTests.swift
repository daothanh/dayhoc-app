import Foundation
import Testing
@testable import DayHoc

private func enrolled(_ id: String, _ name: String, leftOn: String? = nil, feeType: String = "per_session") -> StudentProfileEnrollmentDTO {
    StudentProfileEnrollmentDTO(enrollmentId: "e\(id)", className: name, subject: "Toán", classStatus: "active", leftOn: leftOn, feeType: feeType,
                                classFeeAmount: 200_000, classId: "c\(id)", joinedOn: "2026-09-07")
}

private func student(
    _ status: String = "active", _ classes: [StudentProfileEnrollmentDTO] = [enrolled("1", "Toán 9A"), enrolled("2", "Lý 9")],
    pending: StudentChangeDTO? = nil, changes: [StudentChangeDTO]? = [], past: [PastEnrollmentDTO] = []
) -> StudentProfileDTO {
    var p = StudentProfileDTO(id: "s1", fullName: "Trần Bình", status: status, enrollments: classes, receivables: makeDebt(invoices: [], classes: []))
    p.statusEffectiveOn = "2026-12-27"
    p.leftReason = status == "left" ? "Bận lịch" : nil
    p.pendingChange = pending
    p.changes = changes
    p.pastEnrollments = past
    return p
}

private func change(_ kind: ChangeKind, on: String = "2026-12-28", reason: String? = nil, from: String? = nil, to: String? = nil) -> StudentChangeDTO {
    change(kind.rawValue, on: on, reason: reason, from: from, to: to)
}

private func change(_ kind: String, on: String = "2026-12-28", reason: String? = nil, from: String? = nil, to: String? = nil) -> StudentChangeDTO {
    StudentChangeDTO(id: "ch1", kind: kind, effectiveOn: on, reason: reason, changedByName: "Cô Thu Mẫu", createdAt: "2026-12-27T03:00:00Z",
                     fromClassName: from, toClassName: to)
}

private func impact(_ on: String = "2026-12-27", debt: Int = 1_200_000, credit: Int = 0,
                    months: [ImpactMonthDTO] = [ImpactMonthDTO(month: "2026-12", amount: 2_120_000)]) -> StudentChangeImpactDTO {
    StudentChangeImpactDTO(effectiveOn: on, earliestOn: "2026-12-26", latestOn: "2026-12-28", outstandingAmount: debt, creditAmount: credit, months: months,
                           leavingClasses: [LeavingClassDTO(classId: "c1", className: "Toán 9A"), LeavingClassDTO(classId: "c2", className: "Lý 9")])
}

private func http(_ status: Int, _ code: String, _ rest: String = "") -> APIError {
    APIError(status: status, body: Data(#"{"code":"\#(code)","message":"","requestId":"t"\#(rest)}"#.utf8), retryAfterHeader: nil)
}

private func dateError(_ details: String) -> APIError {
    http(422, "VALIDATION_FAILED", #","errors":{"effectiveOn":["Ngày này chưa chọn được"]},"details":\#(details)"#)
}

private func conflict(_ reason: String = "invalid_state") -> APIError { http(409, "CONFLICT_STALE", #","details":{"reason":"\#(reason)"}"#) }

private func with<T>(_ value: T, _ change: (inout T) -> Void) -> T {
    var copy = value
    change(&copy)
    return copy
}

/// Cùng ca kiểm thử với `StudentChangeRulesTest` bên Android.
struct StudentChangeRulesTests {
    @Test func leaveTomorrowStillStudiesToday() {
        let p = student(classes(), pending: change(.leave))
        #expect(currentEnrollments(p).map(\.className) == ["Toán 9A"])
        #expect(currentEnrollments(p).first.flatMap { classRowNote(p, $0) } == "Học tới hết 27/12")
        #expect(currentEnrollments(student(classes())).isEmpty)
        func classes() -> [StudentProfileEnrollmentDTO] { [enrolled("1", "Toán 9A", leftOn: "2026-12-28"), enrolled("3", "Hóa 9", leftOn: "2026-11-01")] }
        func student(_ c: [StudentProfileEnrollmentDTO], pending: StudentChangeDTO? = nil) -> StudentProfileDTO { DayHocTests.student("active", c, pending: pending) }
    }

    @Test func whichCommandFitsWhichStatus() {
        let active = student()
        #expect(changeAllowed(active, .pause, nil))
        #expect(changeAllowed(active, .leave, nil))
        #expect(!changeAllowed(active, .return, nil))
        #expect(changeAllowed(active, .leaveClass, "e1"))
        #expect(!changeAllowed(active, .leaveClass, "e9"))
        // Chỉ một lớp: rời lớp là nghỉ hẳn.
        #expect(!changeAllowed(student("active", [enrolled("1", "Toán 9A")]), .leaveClass, "e1"))
        let paused = student("paused")
        #expect(!changeAllowed(paused, .pause, nil))
        #expect(changeAllowed(paused, .return, nil))
        #expect(changeAllowed(paused, .leave, nil))
        #expect(changeAllowed(student("left"), .return, nil))
        #expect(!changeAllowed(student("left"), .leave, nil))
        // Có lịch chờ, hoặc server cũ.
        #expect(!changeAllowed(student(pending: change(.leave)), .pause, nil))
        #expect(!changeAllowed(student(changes: nil), .pause, nil))
    }

    @Test func bannerByPendingChangeAndStatus() {
        let pending = statusBanner(student(pending: change(.leave, reason: "Bận lịch")))
        #expect(pending?.title == "Nghỉ hẳn từ 28/12")
        #expect(pending?.body == "Lý do: Bận lịch. Tới hết 27/12 Trần Bình vẫn học bình thường.")
        #expect(pending?.action == .cancel)
        let paused = statusBanner(student("paused"))
        #expect(paused?.title == "Tạm nghỉ từ 27/12")
        #expect(paused?.body == "Giữ chỗ ở Toán 9A và Lý 9. Chưa điểm danh, chưa thu theo buổi.")
        #expect(paused?.action == .return)
        let left = statusBanner(student("left", []))
        #expect(left?.title == "Đã nghỉ từ 27/12/2026")
        #expect(left?.body == "Lý do: Bận lịch. Hóa đơn còn nợ vẫn thu và nhắc như trước.")
        #expect(statusBanner(student("paused", pending: change(.return)))?.body == "Tới hết 27/12 vẫn tạm nghỉ.")
        #expect(statusBanner(student("left", pending: change(.return)))?.body == "Tới hết 27/12 em vẫn nghỉ.")
        #expect(statusBanner(student(pending: change(.leaveClass, from: "Toán 9A")))?.title == "Rời Toán 9A từ 28/12")
        #expect(statusBanner(student(pending: change(.transfer, from: "Toán 9A", to: "Toán 9B")))?.title == "Chuyển sang Toán 9B từ 28/12")
        #expect(statusBanner(student()) == nil)
        // Server cũ, và loại lệnh app chưa biết.
        #expect(statusBanner(student("paused", changes: nil)) == nil)
        // Nghỉ từ trước khi server ghi ngày: vẫn cho học lại được.
        let old = statusBanner(with(student("left", [])) { $0.statusEffectiveOn = nil })
        #expect(old?.title == "Đã nghỉ")
        #expect(old?.action == .return)
        #expect(statusBanner(student(pending: change("moi_la")))?.title == "Đổi trạng thái từ 28/12")
    }

    @Test func history() {
        let c = change(.leave, reason: "Bận lịch")
        #expect(historyLine(c, pendingId: nil, zone: vnZone) == ("Nghỉ hẳn từ 28/12", "Cô Thu Mẫu · 27/12/2026 · Bận lịch"))
        #expect(historyLine(c, pendingId: "ch1", zone: vnZone).title == "Đặt lịch nghỉ hẳn từ 28/12")
        let cancelled = with(c) {
            $0.cancelledAt = "2026-12-27T18:00:00Z"
            $0.cancelledByName = "Thầy Mẫu"
        }
        #expect(historyLine(cancelled, pendingId: nil, zone: vnZone) == ("Đã hủy: nghỉ hẳn từ 28/12", "Thầy Mẫu · 28/12/2026"))
        #expect(historyLine(change(.transfer, from: "Toán 9A", to: "Toán 9B"), pendingId: nil, zone: vnZone).title == "Chuyển từ Toán 9A sang Toán 9B từ 28/12")
    }

    @Test func cancelDialog() {
        let leaving = student("active", [enrolled("1", "Toán 9A", leftOn: "2026-12-28"), enrolled("2", "Lý 9", leftOn: "2026-12-28")])
        func text(_ p: StudentProfileDTO, _ c: StudentChangeDTO) -> (title: String, body: String) { cancelText(with(p) { $0.pendingChange = c }, c) }
        #expect(text(leaving, change(.leave)) == ("Hủy lịch nghỉ của Trần Bình?", "Trần Bình vẫn học Toán 9A, Lý 9 như cũ."))
        #expect(text(student(), change(.leaveClass, from: "Toán 9A")).title == "Hủy lịch rời Toán 9A?")
        #expect(text(student("paused"), change(.return)) == ("Hủy lịch học lại của Trần Bình?", "Trần Bình vẫn tạm nghỉ như hiện tại."))
        #expect(text(student("left"), change(.return)).body == "Trần Bình vẫn đã nghỉ như hiện tại.")
        #expect(text(student(), change(.transfer, from: "Toán 9A", to: "Toán 9B"))
            == ("Hủy chuyển sang Toán 9B?", "Trần Bình vẫn học Toán 9A như cũ. Phụ huynh nhận tin báo hủy."))
    }

    @Test func blockedDateTexts() {
        func text(_ kind: String, _ on: String, _ from: String, _ className: String? = nil) -> String {
            blockText(DateBlock(earliestOn: from, latestOn: "2026-12-28", kind: kind, on: on), date: "2026-12-25", className: className)
        }
        #expect(text("attendance", "2026-12-25", "2026-12-26") == "Đã điểm danh ngày 25/12. Chọn từ 26/12.")
        #expect(text("issued_invoice", "2026-11-01", "2026-12-01") == "Tháng 11 đã gửi hóa đơn. Chọn từ 01/12.")
        #expect(text("status_change", "2026-12-20", "2026-12-21") == "Đã đổi trạng thái ngày 20/12. Chọn từ 21/12.")
        #expect(text("class_attendance", "2026-12-26", "2026-12-27", "Toán 9A") == "Toán 9A đã điểm danh ngày 26/12. Chọn từ 27/12.")
        #expect(blockText(DateBlock(latestOn: "2026-12-28"), date: "2026-12-30", className: nil) == "Chọn muộn nhất 28/12.")
        // Loại chặn app chưa biết: dùng câu của server.
        #expect(blockText(DateBlock(kind: "la", on: "2026-12-20", message: "Câu của server"), date: "2026-12-25", className: nil) == "Câu của server")
    }

    @Test func readsServerDateError() {
        let b = dateBlockOf(dateError(#"{"earliestOn":"2026-12-26","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-25"}}"#))
        #expect(b == DateBlock(earliestOn: "2026-12-26", latestOn: "2026-12-28", kind: "attendance", on: "2026-12-25", message: "Ngày này chưa chọn được"))
        #expect(dateBlockOf(http(422, "VALIDATION_FAILED", #","errors":{"reason":["Thiếu lý do"]}"#)) == nil)
        #expect(dateBlockOf(APIError(kind: .offline)) == nil)
    }

    @Test func dateRangeHint() {
        #expect(dateHelper(.leave, earliestOn: "2026-12-26", latestOn: "2026-12-28") == "Ngày đầu tiên không học. Chọn từ 26/12 đến 28/12.")
        #expect(dateHelper(.return, earliestOn: "2027-01-09", latestOn: "2027-01-11") == "Chọn từ 09/01 đến 11/01.")
        #expect(dateHelper(.pause, earliestOn: "2026-12-28", latestOn: "2026-12-28") == "Ngày đầu tiên không học. Chỉ chọn được ngày 28/12.")
        #expect(dateHelper(.pause, earliestOn: nil, latestOn: "2026-12-28") == "Ngày đầu tiên không học. Chọn tới hết 28/12.")
        #expect(dateHelper(.return, earliestOn: nil, latestOn: nil) == nil)
    }

    @Test func whenBlockRows() {
        let p = student()
        #expect(impactRows(.leave, p, enrollmentId: nil, className: nil, impact()) == [
            ImpactRow(title: "Rời 2 lớp", subtitle: "Toán 9A, Lý 9"),
            ImpactRow(title: "Còn nợ", subtitle: "Vẫn thu và nhắc ở Công nợ", amount: 1_200_000),
            ImpactRow(title: "Tháng 12, dự kiến", subtitle: "Chưa chốt, gồm mọi lớp", amount: 2_120_000),
        ])
        let draft = impact(debt: 0, credit: 50_000, months: [ImpactMonthDTO(month: "2026-12", amount: 800_000, state: "draft")])
        let pause = impactRows(.pause, p, enrollmentId: nil, className: nil, draft)
        #expect(pause.map(\.title) == ["Giữ chỗ ở 2 lớp", "Đang dư", "Tháng 12, dự kiến"])
        #expect(pause.last?.subtitle == "Hóa đơn nháp")
        #expect(impactRows(.leaveClass, p, enrollmentId: "e1", className: "Toán 9A", impact()).first?.title == "Vẫn học Lý 9")
        let back = impact("2027-01-10", debt: 0, months: [ImpactMonthDTO(month: "2027-01", amount: 1_080_000)])
        #expect(impactRows(.return, student("left", []), enrollmentId: nil, className: "Toán 9A", back)
            == [ImpactRow(title: "Tháng 01, dự kiến", subtitle: "Chưa chốt, Toán 9A từ 10/01", amount: 1_080_000)])
        #expect(impactRows(.return, student("paused"), enrollmentId: nil, className: nil, impact()).first?.title == "Về lại Toán 9A, Lý 9")
    }

    @Test func whenBlockNotes() {
        let course = student("active", [enrolled("1", "Toán 9A", feeType: "course"), enrolled("2", "Lý 9")])
        func notes(_ kind: ChangeKind, _ p: StudentProfileDTO, _ id: String? = nil, missing: [String] = []) -> [String] {
            impactNotes(kind, p, enrollmentId: id, effectiveOn: "2026-12-27", returning: nil, missing: missing)
        }
        #expect(notes(.pause, course) == ["Học lại sớm nhất từ 28/12.", "Toán 9A thu trọn khóa nên các đợt vẫn thu theo lịch."])
        #expect(notes(.leave, course).last == "Các đợt sau của Toán 9A sẽ dừng. Tiền đã thu không tự hoàn.")
        #expect(notes(.leaveClass, course, "e2").isEmpty)
        #expect(notes(.leave, student(), missing: ["2026-12-25"]).first == "Số dự kiến chưa gồm buổi 25/12.")
    }

    @Test func confirmationDropsMissingParts() {
        let p = student()
        #expect(confirmBody(.leave, p, enrollmentId: nil, impact())
            == "Từ 27/12, Trần Bình rời Toán 9A và Lý 9. Còn phải thu 1.200.000 đ nợ và khoảng 2.120.000 đ của tháng 12.")
        #expect(confirmBody(.leave, p, enrollmentId: nil, impact(debt: 0, months: [])) == "Từ 27/12, Trần Bình rời Toán 9A và Lý 9.")
        #expect(confirmBody(.leaveClass, p, enrollmentId: "e1", impact(debt: 0, credit: 50_000, months: []))
            == "Từ 27/12, Trần Bình chỉ còn học Lý 9. Bạn tự hoàn 50.000 đ ngoài app.")
    }

    @Test func doneTextTellsNowFromPlanned() {
        #expect(doneText(.leave, "Trần Bình", className: nil, impact()) == "Đã cho Trần Bình nghỉ hẳn từ 27/12")
        #expect(doneText(.leaveClass, "Trần Bình", className: "Toán 9A", impact("2026-12-28")) == "Đã đặt lịch cho Trần Bình rời Toán 9A từ 28/12")
    }

    @Test func classesToReturnTo() {
        func cls(_ id: String, _ name: String, readOnly: Bool = false) -> ClassListItemDTO {
            ClassListItemDTO(id: id, name: name, subject: "Toán", grade: 9, mode: "offline", readOnly: readOnly)
        }
        func detail(_ id: String) -> ClassEditDTO {
            ClassEditDTO(id: id, name: "", subject: "", grade: 9, mode: "offline", startDate: "2026-09-01", feeType: "per_session", feeAmount: 200_000)
        }
        let own = FeeOverrideDTO(feeAmount: 150_000, discounts: [FeeDiscountDTO(percent: 20)])
        let list = returnClasses([cls("c3", "Hóa 9"), cls("c1", "Toán 9A"), cls("c4", "Văn 9", readOnly: true)],
                                 past: [PastEnrollmentDTO(enrollmentId: "e1", classId: "c1", className: "Toán 9A", feeOverride: own)])
        #expect(list.map(\.name) == ["Toán 9A", "Hóa 9", "Văn 9"])
        #expect(returnClassText(with(list[0]) { $0.detail = detail("c1") }) == "Đã từng học. Dùng lại giá riêng 150.000 đ/buổi, giảm 20%")
        #expect(returnClassText(list[0]) == "Đã từng học. Dùng lại học phí riêng cũ")
        #expect(returnClassText(with(list[1]) { $0.detail = detail("c3") }) == "200.000 đ/buổi")
        #expect(returnClassText(list[1]) == nil)
        #expect(returnClassText(list[2]) == "Chỉ xem vì vượt gói, chưa nhận thêm em")
    }

    @Test func olderAttendanceDoesNotBlockUnknownDateDoes() {
        #expect(!WaitingSession(sessionId: "s", className: "Toán 9A", date: "2026-12-25").blocks("2026-12-26"))
        #expect(WaitingSession(sessionId: "s", className: "Toán 9A", date: "2026-12-26").blocks("2026-12-26"))
        #expect(WaitingSession(sessionId: "s").blocks("2026-12-26"))
        #expect(waitingText(.leave, [WaitingSession(sessionId: "s", className: "Toán 9A", date: "2026-12-26")])
            == "Toán 9A ngày 26/12 còn lưu trên máy này. Gửi xong mới cho nghỉ được.")
        #expect(waitingText(.leaveClass, [WaitingSession(sessionId: "a"), WaitingSession(sessionId: "b")]) == "2 buổi còn lưu trên máy này. Gửi xong mới cho rời lớp được.")
    }

    @Test func olderServerAndUnknownKindStillReadable() throws {
        let old = #"{"id":"s1","fullName":"Trần Bình","status":"left","guardians":[],"enrollments":[],"statusHistory":[],"receivables":{"studentId":"s1","studentName":"Trần Bình","outstandingAmount":0,"invoiceOutstandingAmount":0,"ledgerBalanceAmount":0}"#
        let p = try JSONDecoder().decode(StudentProfileDTO.self, from: Data((old + "}").utf8))
        #expect(p.changes == nil)
        #expect(!canChangeStatus(p))
        let fresh = old + #","changes":[{"id":"x","kind":"loai_moi","effectiveOn":"2026-12-28","createdAt":"2026-12-27T03:00:00Z"}],"pendingChange":null,"pastEnrollments":[{"enrollmentId":"e1","classId":"c1","className":"Toán 9A"}]}"#
        let c = try #require(try JSONDecoder().decode(StudentProfileDTO.self, from: Data(fresh.utf8)).changes?.single)
        #expect(historyLine(c, pendingId: nil, zone: vnZone).title == "Đổi trạng thái từ 28/12")
    }
}

private final class FakePending: PendingAttendance, @unchecked Sendable {
    var sessions: [WaitingSession] = []
    var sent = 0
    var discarded: [Set<String>] = []
    var clearsOnSend = true
    var hold: @Sendable () async throws -> Void = {}
    func of(_ studentId: String) async throws -> [WaitingSession] {
        try await hold()
        return sessions
    }
    func send() async throws {
        sent += 1
        if clearsOnSend { sessions = [] }
    }
    func discard(_ sessionIds: Set<String>) async throws {
        discarded.append(sessionIds)
        sessions.removeAll { sessionIds.contains($0.sessionId) }
    }
}

/// Cùng ca kiểm thử với `StudentChangeViewModelTest` bên Android.
@MainActor
struct StudentChangeModelTests {
    private let api = FakeClassesAPI()
    private let pending = FakePending()

    init() {
        api.profile = student()
        api.changeResult = { impact($0.effectiveOn ?? "2026-12-27") }
    }

    private func model(_ kind: ChangeKind = .leave, _ enrollmentId: String? = nil) async -> StudentChangeModel {
        let m = StudentChangeModel(source: api, attendance: pending, studentId: "s1", kind: kind, enrollmentId: enrollmentId)
        await m.load()
        return m
    }

    private var sent: [StudentChangeRequest] { api.changeBodies.filter { !$0.dryRun } }
    private var sentKeys: [String?] { zip(api.changeBodies, api.changeKeys).filter { !$0.0.dryRun }.map(\.1) }
    private var previews: Int { api.changeBodies.filter(\.dryRun).count }

    private func fail(_ name: String, _ e: APIError) { api.fail = { $0 == name ? e : nil } }

    private func leave(_ m: StudentChangeModel) async {
        m.setReason(.busy)
        await m.submit()
        await m.confirm()
    }

    @Test func leavePreviewsAsksThenSends() async {
        let m = await model()
        #expect(api.changeBodies == [StudentChangeRequest(kind: .leave, dryRun: true)])
        #expect(api.changeKeys == [nil])
        #expect(m.date == "2026-12-27")
        #expect(!m.unsaved)
        // Thiếu lý do: không hỏi server, không mở hộp.
        await m.submit()
        #expect(m.showErrors)
        #expect(api.changeBodies.count == 1)

        m.setReason(.busy)
        api.changeResult = { impact($0.effectiveOn!, debt: 900_000) }
        await m.submit()
        // Hộp mở với số vừa tính lại, chưa gửi thật.
        #expect(m.confirming)
        #expect(m.impact?.outstandingAmount == 900_000)
        #expect(sent.isEmpty)

        async let first: Void = m.confirm()
        async let second: Void = m.confirm()
        _ = await (first, second)
        #expect(sent == [StudentChangeRequest(kind: .leave, effectiveOn: "2026-12-27", reason: "Bận lịch")])
        #expect(m.result == .done("Đã cho Trần Bình nghỉ hẳn từ 27/12"))
    }

    @Test func otherReasonNeedsText() async {
        let m = await model()
        m.setReason(.other)
        await m.submit()
        #expect(!m.confirming)
        m.setReasonText("  Chuyển nhà ")
        await m.submit()
        await m.confirm()
        #expect(sent.map(\.reason) == ["Chuyển nhà"])
    }

    @Test func pauseNeedsNoReasonAndNoDialog() async {
        let m = await model(.pause)
        async let first: Void = m.submit()
        async let second: Void = m.submit()
        _ = await (first, second)
        #expect(sent == [StudentChangeRequest(kind: .pause, effectiveOn: "2026-12-27")])
    }

    @Test func changingDayInvalidatesPreviewBeforeNextTaskRuns() async {
        let m = await model(.pause)
        let gate = Gate()
        api.changeResult = { body in
            if body.dryRun { await gate.wait() }
            return impact(body.effectiveOn!)
        }
        let next = m.setDate("2026-12-28")
        #expect(m.date == "2026-12-28" && m.impact == nil && !m.canSubmit)
        await m.submit()
        #expect(sent.isEmpty)
        await gate.open()
        await next?.value
        await m.submit()
        #expect(sent.map(\.effectiveOn) == ["2026-12-28"])
    }

    @Test func lateAnswerOfOldDateDoesNotOverwrite() async {
        let m = await model()
        let gate = Gate()
        api.changeResult = { r in
            if r.effectiveOn == "2026-12-26" { await gate.wait() }
            return impact(r.effectiveOn!, debt: r.effectiveOn == "2026-12-26" ? 1 : 2)
        }
        let old = m.setDate("2026-12-26")
        await gate.arrived(1)
        #expect(m.impact == nil)
        #expect(!m.canSubmit)
        await m.setDate("2026-12-28")?.value
        await gate.open()
        await old?.value
        #expect(m.impact?.effectiveOn == "2026-12-28")
        #expect(m.impact?.outstandingAmount == 2)
    }

    @Test func blockedDateExplainsDisablesAndCanBeChanged() async {
        let m = await model()
        fail("change:dry", dateError(#"{"earliestOn":"2026-12-27","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-26"}}"#))
        await m.setDate("2026-12-26")?.value
        #expect(m.dateBlock?.kind == "attendance")
        #expect(m.earliestOn == "2026-12-27")
        #expect(m.impact == nil)
        #expect(!m.canSubmit)
        api.fail = { _ in nil }
        await m.setDate("2026-12-27")?.value
        #expect(m.dateBlock == nil)
        #expect(m.canSubmit)
    }

    @Test func dateRejectedInDialogClosesItAndShowsAtTheField() async {
        let m = await model()
        fail("change", dateError(#"{"earliestOn":"2026-12-28","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-27"}}"#))
        await leave(m)
        #expect(!m.confirming)
        #expect(m.dateBlock?.on == "2026-12-27")
        #expect(m.problem == nil)
    }

    @Test func noDateSelectableYet() async {
        api.changeResult = { _ in with(impact("2026-12-28")) { $0.earliestOn = "2026-12-29" } }
        #expect(await !model().canSubmit)
    }

    @Test func lostReplyResendsSameKeyWithoutPreview() async {
        let m = await model()
        api.failAfter = { $0 == "change" ? APIError(kind: .timeout) : nil }
        await leave(m)
        #expect(m.problem == .unsure)
        #expect(m.unsure)
        let before = previews
        api.failAfter = { _ in nil }
        await m.submit()
        #expect(previews == before)
        #expect(sentKeys.count == 2 && Set(sentKeys).count == 1)
        #expect(m.result == .done("Đã cho Trần Bình nghỉ hẳn từ 27/12"))
    }

    @Test(arguments: [ChangeKind.leave, .leaveClass])
    func cancelledPostCanBeReplayedEvenWhenPreviewWouldReject(_ kind: ChangeKind) async {
        let m = await model(kind, kind == .leaveClass ? "e1" : nil)
        api.failAfter = { $0 == "change" ? CancellationError() : nil }
        await leave(m)
        #expect(m.problem == .unsure && m.unsure && !m.saving && !m.confirming)
        let before = previews
        api.failAfter = { _ in nil }
        fail("change:dry", conflict())
        await m.submit()
        #expect(previews == before)
        #expect(sent.count == 2 && sent.first == sent.last)
        #expect(sentKeys.count == 2 && sentKeys.first == sentKeys.last && sentKeys[0] != nil)
        #expect(m.result != nil)
    }

    @Test func cancellationBeforePostDoesNotMarkResultUnknown() async {
        let m = await model(.pause)
        pending.hold = { throw CancellationError() }
        await m.submit()
        #expect(sent.isEmpty && !m.unsure && !m.saving)
    }

    @Test func certainErrorUsesNewKeyNextTime() async {
        let m = await model()
        fail("change", http(400, "X"))
        await leave(m)
        #expect(m.problem == .saveFailed)
        #expect(!m.unsure)
        api.fail = { _ in nil }
        await m.submit()
        await m.confirm()
        #expect(sentKeys.count == 2 && Set(sentKeys).count == 2)
    }

    @Test func changedElsewhereButStillFitsReloadsAndKeepsInput() async {
        let m = await model()
        fail("change", conflict())
        await leave(m)
        #expect(m.problem == .conflict)
        #expect(m.reason == .busy)
        #expect(!m.saving)
        #expect(m.result == nil)
        #expect(m.canSubmit)
    }

    @Test func saveConflictLocksUntilProfileAndNewPreviewFinish() async {
        let m = await model(.pause)
        let profileGate = Gate()
        let previewGate = Gate()
        api.hold = { if $0 == "profile:s1" { await profileGate.wait() } }
        api.changeResult = { body in
            if body.dryRun {
                await previewGate.wait()
                return impact(body.effectiveOn!, debt: 42)
            }
            throw conflict()
        }
        let attempt = Task { await m.submit() }
        await profileGate.arrived(1)
        #expect(m.locked && !m.canSubmit && m.impact == nil)
        // Nếu nút lọt qua lúc GET còn chờ, POST thứ hai sẽ được ghi trong fake.
        api.fail = { $0 == "change" ? http(400, "TEST_DUPLICATE") : nil }
        await m.submit()
        #expect(sent.count == 1)
        #expect(m.setDate("2026-12-28") == nil)
        await profileGate.open()
        await previewGate.arrived(1)
        #expect(m.locked && !m.canSubmit)
        await m.submit()
        await previewGate.open()
        await attempt.value
        #expect(m.canSubmit && m.problem == .conflict)
        #expect(m.impact?.outstandingAmount == 42)
        #expect(api.calls.filter { $0 == "profile:s1" }.count == 2 && previews == 2)
    }

    @Test func scheduledElsewhereGoesBackWithNotice() async {
        let m = await model()
        fail("change:dry", conflict("pending_change"))
        api.profile = student(pending: change(.pause))
        await m.setDate("2026-12-28")?.value
        #expect(m.result == .done("Hồ sơ của Trần Bình vừa thay đổi ở máy khác"))
    }

    @Test func endlessPreviewConflictStopsAndOffersRetry() async {
        let m = await model()
        let before = api.changeBodies.count
        // Chặn ở 20 lần để ca này không treo khi vòng lặp quay lại.
        let api = api
        api.fail = { $0 == "change:dry" && api.changeBodies.count - before < 20 ? conflict("ly_do_moi") : nil }
        await m.setDate("2026-12-28")?.value
        #expect(api.changeBodies.count - before == 2)
        #expect(m.previewFailed)
        #expect(!m.previewing)
        #expect(!m.canSubmit)
        api.fail = { _ in nil }
        await m.retryPreview()
        #expect(m.canSubmit)
    }

    @Test func loadErrorPreviewErrorAndMissingProfile() async {
        api.fail = { $0.hasPrefix("profile") ? APIError(kind: .offline) : nil }
        let m = await model()
        #expect(m.loadFailed)
        fail("change:dry", http(500, "X"))
        await m.load()
        #expect(m.previewFailed)
        #expect(!m.canSubmit)
        api.fail = { _ in nil }
        await m.retryPreview()
        #expect(m.canSubmit)
        api.fail = { _ in http(404, "NOT_FOUND") }
        await m.setDate("2026-12-28")?.value
        #expect(m.result == .unknown)
    }

    @Test func waitingAttendanceBlocksUntilSent() async {
        pending.sessions = [WaitingSession(sessionId: "b1", className: "Toán 9A", date: "2026-12-27")]
        let m = await model()
        #expect(m.waiting.count == 1)
        #expect(pending.sent == 0)
        #expect(!m.canSubmit)
        pending.clearsOnSend = false
        await m.sendWaiting()
        #expect(m.sendFailed)
        pending.clearsOnSend = true
        await m.sendWaiting()
        #expect(m.canSubmit)
        #expect(api.changeBodies.count == 2)
    }

    @Test func dateAfterWaitingSessionIsNotBlocked() async {
        pending.sessions = [WaitingSession(sessionId: "b1", className: "Toán 9A", date: "2026-12-27")]
        pending.clearsOnSend = false
        let m = await model()
        await m.setDate("2026-12-28")?.value
        #expect(m.waiting.isEmpty)
        #expect(m.missing == ["2026-12-27"])
        #expect(m.canSubmit)
    }

    @Test func olderSessionIsSentThenRecalculated() async {
        pending.sessions = [WaitingSession(sessionId: "b1", className: "Toán 9A", date: "2026-12-20")]
        let m = await model()
        #expect(pending.sent == 1)
        #expect(api.changeBodies.count == 2)
        #expect(m.missing.isEmpty)
    }

    @Test func cancellingScreenLoadCancelsItsPreviewTask() async {
        pending.sessions = [WaitingSession(sessionId: "b1", date: "2026-12-20")]
        let gate = Gate()
        api.changeResult = { _ in
            await gate.wait()
            return impact()
        }
        let m = StudentChangeModel(source: api, attendance: pending, studentId: "s1", kind: .pause)
        let load = Task { await m.load() }
        await gate.arrived(1)
        load.cancel()
        await gate.open()
        await load.value
        #expect(pending.sent == 0 && m.impact == nil)
    }

    @Test func closingFormWhileReadingOutboxPreventsAutomaticSend() async {
        let m = await model(.pause)
        pending.sessions = [WaitingSession(sessionId: "b1", date: "2026-12-20")]
        let gate = Gate()
        pending.hold = { await gate.wait() }
        let next = m.setDate("2026-12-28")
        await gate.arrived(1)
        m.cancelWork()
        await gate.open()
        await next?.value
        #expect(pending.sent == 0 && m.impact == nil)
    }

    @Test func planLimitedBatchCanOnlyBeDiscarded() async {
        pending.sessions = [WaitingSession(sessionId: "b1", className: "Toán 9A", date: "2026-12-27", planLimited: true)]
        let m = await model()
        await m.discardWaiting()
        #expect(pending.discarded == [["b1"]])
        #expect(m.canSubmit)
    }

    @Test func attendanceTakenAfterPreviewStopsTheCommand() async {
        let m = await model(.pause)
        pending.sessions = [WaitingSession(sessionId: "b1", className: "Toán 9A", date: "2026-12-27")]
        await m.submit()
        #expect(sent.isEmpty)
        #expect(m.waiting.count == 1)
    }

    private func left() {
        func cls(_ id: String, _ name: String, readOnly: Bool = false) -> ClassListItemDTO {
            ClassListItemDTO(id: id, name: name, subject: name, grade: 9, mode: "offline", readOnly: readOnly)
        }
        api.profile = student("left", [], past: [PastEnrollmentDTO(enrollmentId: "e1", classId: "c1", className: "Toán 9A")])
        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-09-01")
        api.page = { _ in ClassPageDTO(items: [cls("c1", "Toán 9A"), cls("c2", "Lý 9"), cls("c4", "Văn 9", readOnly: true)], total: 3) }
    }

    @Test func returnAfterLeavingNeedsAClass() async {
        left()
        let m = await model(.return)
        #expect(api.changeBodies.isEmpty)
        #expect(!m.canSubmit)
        await m.pickClass("c4")?.value
        #expect(m.classId == nil)
        await m.pickClass("c1")?.value
        #expect(api.changeBodies == [StudentChangeRequest(kind: .return, classId: "c1", dryRun: true)])
        await m.submit()
        #expect(sent == [StudentChangeRequest(kind: .return, effectiveOn: "2026-12-27", classId: "c1")])
    }

    @Test func changingClassInvalidatesPreviewBeforeNextTaskRuns() async {
        left()
        let m = await model(.return)
        await m.pickClass("c1")?.value
        let gate = Gate()
        api.changeResult = { body in
            if body.dryRun { await gate.wait() }
            return impact(body.effectiveOn!)
        }
        let next = m.pickClass("c2")
        #expect(m.classId == "c2" && m.impact == nil && !m.canSubmit)
        await m.submit()
        #expect(sent.isEmpty)
        await gate.open()
        await next?.value
        await m.submit()
        #expect(sent.map(\.classId) == ["c2"])
    }

    @Test func classSwitchWithInvalidDateFallsBackAndTells() async {
        left()
        let m = await model(.return)
        await m.pickClass("c1")?.value
        api.changeResult = { r in
            if r.effectiveOn == "2026-12-27" {
                throw dateError(#"{"earliestOn":"2026-12-28","latestOn":"2026-12-28","blockedBy":{"kind":"class_attendance","on":"2026-12-27"}}"#)
            }
            return impact("2026-12-28")
        }
        await m.pickClass("c2")?.value
        #expect(m.dateMoved)
        #expect(m.date == "2026-12-28")
        #expect(m.canSubmit)
    }

    @Test func returnFromPauseLockedWhenClassIsReadOnly() async {
        api.profile = student("paused")
        api.page = { _ in ClassPageDTO(items: [ClassListItemDTO(id: "c2", name: "Lý 9", subject: "Lý", grade: 9, mode: "offline", readOnly: true)], total: 1) }
        let m = await model(.return)
        #expect(m.lockedClass == "Lý 9")
        #expect(!m.canSubmit)
    }

    @Test func returnOverPlanLimit() async {
        api.profile = student("paused")
        let m = await model(.return)
        fail("change", http(402, "PLAN_LIMIT_EXCEEDED"))
        await m.submit()
        #expect(m.problem == .planLimit)
        #expect(!m.canSubmit)
    }

    @Test func leaveOneClass() async {
        let m = await model(.leaveClass, "e1")
        await m.submit()
        await m.confirm()
        #expect(sent == [StudentChangeRequest(kind: .leaveClass, effectiveOn: "2026-12-27", enrollmentId: "e1")])
        #expect(m.result == .done("Đã cho Trần Bình rời Toán 9A từ 27/12"))
    }

    private func profileModel() async -> StudentProfileModel {
        let m = StudentProfileModel(source: api, studentId: "s1")
        await m.refresh()
        return m
    }

    @Test func cancelScheduleOnProfile() async {
        api.profile = student(pending: change(.leave))
        let m = await profileModel()
        async let first: Void = m.cancelChange()
        async let second: Void = m.cancelChange()
        _ = await (first, second)
        #expect(api.cancelKeys.count == 1)
        #expect(m.profile?.pendingChange == nil)
        #expect(m.message == "Đã hủy lịch")
    }

    @Test func cancelAlreadyAppliedOrLostReply() async {
        api.profile = student(pending: change(.leave))
        let m = await profileModel()
        fail("cancel:ch1", APIError(kind: .timeout))
        await m.cancelChange()
        #expect(m.message == "Chưa rõ đã hủy chưa do lỗi kết nối. Kiểm tra lại rồi thử tiếp.")
        fail("cancel:ch1", conflict("already_applied"))
        await m.cancelChange()
        // Cùng lịch thì cùng khóa.
        #expect(api.cancelKeys.count == 2 && Set(api.cancelKeys).count == 1)
        #expect(m.message == "Lịch đã có hiệu lực nên không hủy được.")
        #expect(!m.busy)
    }

    @Test func pendingTransferLocksDunning() async {
        api.profile = with(student(pending: change(.transfer, from: "Toán 9A", to: "Toán 9B"))) {
            $0.receivables.enrollments = [DebtEnrollmentDTO(enrollmentId: "e1", className: "Toán 9A", dunningEnabled: false)]
        }
        let m = await profileModel()
        await m.setDunning(true)
        #expect(!api.calls.contains { $0.hasPrefix("dunning") })
    }
}
