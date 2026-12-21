import Foundation
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

private func at(_ iso: String) -> Date { ISO8601DateFormatter().date(from: iso)! }

private func session(_ id: String, _ name: String, _ start: String, _ end: String, status: String = "planned", pending: Bool = false) -> TodaySession {
    TodaySession(id: id, className: name, start: at(start), end: at(end), kind: .upcoming,
                 enrolled: nil, location: nil, attended: nil, total: nil, status: status, pending: pending)
}

/// Cùng ca kiểm thử với `ScheduleRulesTest` bên Android.
struct ScheduleRulesTests {
    @Test func weekStartsMondayAndLabels() {
        #expect(dayString(weekStart(at("2026-11-11T05:00:00Z"), vn), vn) == "2026-11-09")
        #expect(dayString(weekStart(at("2026-11-15T05:00:00Z"), vn), vn) == "2026-11-09")
        #expect(weekLabel(weekStart(at("2026-11-11T05:00:00Z"), vn), vn) == "09/11 – 15/11/2026")
        #expect(weekLabel(weekStart(at("2026-12-30T05:00:00Z"), vn), vn) == "28/12 – 03/01/2027")
        #expect(weekDays(weekStart(at("2026-11-11T05:00:00Z"), vn), vn).map { weekdayShort($0, vn) } == ["T2", "T3", "T4", "T5", "T6", "T7", "CN"])
    }

    @Test func conflictsIgnoreCancelledAndNameEarlierSession() {
        let a = session("a", "Toán 9A", "2026-11-11T10:30:00Z", "2026-11-11T12:00:00Z")
        let b = session("b", "Lý 8", "2026-11-11T11:30:00Z", "2026-11-11T13:00:00Z")
        let c = session("c", "Hóa", "2026-11-11T13:00:00Z", "2026-11-11T14:00:00Z")
        let x = session("x", "Sử", "2026-11-11T11:00:00Z", "2026-11-11T12:00:00Z", status: "cancelled")
        #expect(conflicts([c, x, b, a]) == ["b": "Toán 9A"])
    }

    @Test func dotsPerDayMaxThreeNotCountingCancelled() {
        let day = (1...4).map { session("s\($0)", "L\($0)", "2026-11-11T0\($0):00:00Z", "2026-11-11T0\($0):30:00Z") }
            + [session("x", "X", "2026-11-12T01:00:00Z", "2026-11-12T02:00:00Z", status: "cancelled")]
        #expect(dotsByDay(day, vn) == ["2026-11-11": 3])
    }

    @Test func startsAtHasSecondsOffsetAndPastIsRejected() {
        let d = at("2026-12-18T05:00:00Z")
        #expect(startsAtIso(d, minutes: 18 * 60, vn) == "2026-12-18T18:00:00+07:00")
        let now = at("2026-12-18T10:00:00Z") // 17:00 VN
        #expect(!isFuture(d, minutes: 16 * 60 + 59, vn, now: now))
        #expect(isFuture(d, minutes: 18 * 60, vn, now: now))
    }

    @Test func actionsFollowSessionStatus() {
        let base = session("a", "A", "2026-11-11T10:30:00Z", "2026-11-11T12:00:00Z")
        #expect(changeActions(base) == ChangeActions(reschedule: true, makeup: false, cancel: true))
        var taught = base
        taught.status = "taught"
        #expect(changeActions(taught) == ChangeActions(reschedule: false, makeup: false, cancel: false))
        var pending = base
        pending.pending = true
        #expect(changeActions(pending) == ChangeActions(reschedule: false, makeup: false, cancel: false))
        var cancelled = base
        cancelled.status = "cancelled"
        #expect(changeActions(cancelled) == ChangeActions(reschedule: false, makeup: true, cancel: false))
    }
}

private final class FakeScheduleSource: ScheduleDataSource, @unchecked Sendable {
    var sessionsError: APIError?
    var classesError: APIError?
    var rescheduleError: APIError?
    private(set) var calls: [(String, String)] = []
    private(set) var keys: [String] = []
    private(set) var ops: [String] = []

    func sessions(from: String, to: String) async throws -> [SessionDTO] {
        if let sessionsError { throw sessionsError }
        calls.append((from, to))
        return [
            SessionDTO(id: "s2", classId: "c2", className: "Lý 8", startsAt: "2026-11-11T18:30:00+07:00", endsAt: "2026-11-11T20:00:00+07:00", status: "planned", isMakeup: true),
            SessionDTO(id: "s1", classId: "c1", className: "Toán 9A", startsAt: "2026-11-11T17:30:00+07:00", endsAt: "2026-11-11T19:00:00+07:00", status: "planned"),
        ]
    }

    func classes() async throws -> [ClassInfoDTO] {
        if let classesError { throw classesError }
        return [ClassInfoDTO(id: "c1", name: "Toán 9A", enrolledCount: 18)]
    }

    func reschedule(_ id: String, startsAt: String, key: String) async throws {
        keys.append(key)
        if let rescheduleError { throw rescheduleError }
        ops.append("reschedule:\(id)")
    }

    func cancel(_ id: String, key: String) async throws { ops.append("cancel:\(id)") }
    func makeup(_ id: String, startsAt: String, key: String) async throws { ops.append("makeup:\(id)") }
}

/// Cùng ca kiểm thử với `ScheduleViewModelTest` bên Android (Thứ Tư 11/11/2026 09:00 giờ VN).
@MainActor
struct ScheduleModelTests {
    private let source = FakeScheduleSource()
    private func model() -> ScheduleModel {
        ScheduleModel(source: source, now: { at("2026-11-11T02:00:00Z") }, timeZone: vn)
    }

    @Test func loadsCurrentWeekAndReloadsOnlyWhenWeekChanges() async {
        let m = model()
        await m.refresh()
        #expect(source.calls.map { "\($0.0)|\($0.1)" } == ["2026-11-09|2026-11-15"])
        #expect(m.sessions?.map(\.id) == ["s1", "s2"])
        #expect(m.sessions?.first?.enrolled == 18)
        #expect(m.sessions?.map(\.isMakeup) == [false, true])
        m.shiftWeek(1)
        #expect(m.sessions == nil)
        await m.idle()
        #expect("\(source.calls.last!.0)|\(source.calls.last!.1)" == "2026-11-16|2026-11-22")
        #expect(dayString(m.selected, vn) == "2026-11-18")
        // Chọn ngày cùng tuần: không tải lại.
        m.select(at("2026-11-20T05:00:00Z"))
        await m.idle()
        #expect(source.calls.count == 2)
    }

    @Test func firstLoadFailureShowsFailedAndClassesFailureKeepsSessions() async {
        source.classesError = APIError(kind: .offline)
        let m = model()
        await m.refresh()
        #expect(m.sessions?.first?.enrolled == nil)
        source.sessionsError = APIError(kind: .offline)
        m.shiftWeek(-1)
        await m.idle()
        #expect(m.failed)
    }

    @Test func rescheduleKeepsKeyOnRetryThenNoticesAndReloads() async {
        let m = model()
        await m.refresh()
        let s = m.sessions!.first!
        source.rescheduleError = APIError(kind: .offline)
        var done = 0
        await m.reschedule(s, startsAt: "2026-11-12T17:30:00+07:00", makeup: false) { done += 1 }
        #expect(m.notice == .failed(APIError(kind: .offline)))
        m.noticeShown()
        source.rescheduleError = nil
        await m.reschedule(s, startsAt: "2026-11-12T17:30:00+07:00", makeup: false) { done += 1 }
        #expect(done == 1)
        #expect(m.notice == .rescheduled)
        #expect(Set(source.keys).count == 1)
        #expect(source.calls.count == 2)
    }

    @Test func cancelAndMakeupHitTheRightEndpoints() async {
        let m = model()
        await m.refresh()
        let s = m.sessions!.first!
        await m.cancel(s) {}
        #expect(m.notice == .cancelled)
        await m.reschedule(s, startsAt: "2026-11-13T17:30:00+07:00", makeup: true) {}
        #expect(m.notice == .madeUp)
        #expect(source.ops == ["cancel:s1", "makeup:s1"])
    }
}
