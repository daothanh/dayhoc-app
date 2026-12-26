import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `TodayPendingTest` bên Android, thêm buổi có lô lỗi.
struct TodayPendingTests {
    private let now = Date(timeIntervalSince1970: 1_794_221_100)

    private func s(_ id: String, _ status: String, _ startHours: Double) -> TodaySession {
        let start = now.addingTimeInterval(startHours * 3600)
        return TodaySession(id: id, className: "Lớp \(id)", start: start, end: start.addingTimeInterval(5400), kind: .upcoming,
                            enrolled: nil, location: nil, attended: nil, total: nil, status: status)
    }

    @Test func pendingSessionMovesToTaughtGroupAndIsMarked() {
        let out = arrange([s("a", "planned", -3), s("b", "planned", 2), s("c", "taught", -5)], now: now, pendingIds: ["a"])
        #expect(out.map(\.id) == ["b", "c", "a"])
        #expect(out.map(\.kind) == [.upcoming, .taught, .taught])
        #expect(out.map(\.pending) == [false, false, true])
    }

    @Test func noPendingLeavesArrangeUnchanged() {
        let out = arrange([s("a", "planned", -3)], now: now)
        #expect(out.first?.kind == .missed)
        #expect(out.first?.pending == false)
    }

    @Test func failedSessionIsFlagged() {
        let out = arrange([s("a", "planned", -3)], now: now, pendingIds: ["a"], failedIds: ["a"])
        #expect(out.first?.syncFailed == true)
        #expect(out.first?.pending == true)
    }

    @Test func cancelledSessionIsNotTurnedIntoTaught() {
        let out = arrange([s("a", "cancelled", -3)], now: now, pendingIds: ["a"])
        #expect(out.first?.kind == .cancelled)
        #expect(out.first?.pending == false)
    }

    /// Lô hết lượt thử vẫn là chưa gửi, chỉ từ chối thật mới là không nhận; chip "Đồng bộ lỗi" giữ nguyên.
    @Test func outOfAttemptsIsWaitingOnlyRealRejectionIsRefused() {
        func f(_ key: String, _ session: String, _ code: String?) -> OutboxBatch { makeBatch(key, session: session, state: .failed, errorCode: code) }
        let o = OutboxSessions([
            f("k1", "5xx", "MAX_ATTEMPTS"), f("k2", "proxy", "HTTP_403"), f("k3", "no", "FORBIDDEN"), f("k4", "corrupt", "CORRUPT"),
            f("k5", "mix", "MAX_ATTEMPTS"), f("k6", "mix", "FORBIDDEN"), f("k7", "old", nil), f("k8", "ro", readOnlyPlanLimit),
        ])
        #expect(o.waiting == ["5xx", "proxy"])
        #expect(o.refused == ["no", "corrupt", "mix", "old", "ro"])
        #expect(o.failed == ["5xx", "proxy", "no", "corrupt", "mix", "old"])
    }

    @Test func readOnlyOnlyFailuresAwaitUpgradeMixedOrOtherAreSyncFailed() {
        let c = classifyFailed([
            makeBatch("k1", session: "ro", state: .failed, errorCode: readOnlyPlanLimit),
            makeBatch("k2", session: "ro"),
            makeBatch("k3", session: "mix", state: .failed, errorCode: readOnlyPlanLimit),
            makeBatch("k4", session: "mix", state: .failed, errorCode: "FORBIDDEN"),
            makeBatch("k5", session: "other", state: .failed, errorCode: "FORBIDDEN"),
            makeBatch("k6", session: "wait"),
        ])
        #expect(c.failed == ["mix", "other"])
        #expect(c.awaitingUpgrade == ["ro"])
        let out = mergePending([s("ro", "planned", -3), s("mix", "planned", -2)], pendingIds: ["ro", "mix"],
                               failedIds: c.failed, upgradeIds: c.awaitingUpgrade)
        #expect(out.map(\.awaitingUpgrade) == [true, false])
        #expect(out.map(\.syncFailed) == [false, true])
    }
}
