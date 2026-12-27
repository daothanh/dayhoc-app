import Foundation
import Testing
@testable import DayHoc

/// V23: công tắc nhắc nợ của một em ở T11d. Cùng ca với `StudentDebtDunningTest` bên Android.
@MainActor
struct StudentDebtDunningTests {
    @MainActor final class Net { var online = true }

    private typealias Call = FakeReceivables.DunningCall
    private let api = FakeReceivables()
    private let net = Net()

    init() { api.debt = makeDebt(classes: ["Toán 9A", "Lý 9"]) }

    private func loaded() async -> StudentDebtModel {
        let net = net
        let m = debtModel(api, online: { net.online })
        await m.refresh()
        return m
    }

    @Test func offCallsEachClassOnceDespiteDoubleTap() async {
        let m = await loaded()
        let first = Task { await m.setDunning(false) }
        let second = Task {
            await m.setDunning(false)
            #expect(m.dunning.busy)
        }
        await second.value
        await first.value
        #expect(api.dunningCalls == [Call(id: "e-Toán 9A", on: false), Call(id: "e-Lý 9", on: false)])
        #expect(m.notice == .dunningChanged(false))
        #expect(m.dunning == DunningSwitch())
        #expect(m.debt?.dunningEnabled == false)
    }

    @Test func pendingTransferLocksTheSwitchAndUnknownKeepsTheLock() async {
        final class Answer { var on: () throws -> String? = { "2026-12-28" } }
        let answer = Answer()
        let m = StudentDebtModel(source: api, studentId: "s1", store: MemoryAttempts(), owner: { testOwner }, timeZone: vnZone, transferOn: { try answer.on() })
        await m.refresh()
        #expect(m.transferOn == "2026-12-28")
        await m.setDunning(false)
        #expect(api.dunningCalls.isEmpty)
        answer.on = { throw APIError(kind: .offline) }
        await m.refresh()
        #expect(m.transferOn == "2026-12-28")
        answer.on = { nil }
        await m.refresh()
        #expect(m.transferOn == nil)
    }

    @Test func oneClassFailsNamesItAndRetriesOnlyIt() async {
        let m = await loaded()
        api.dunningErrors["e-Lý 9"] = APIError(kind: .http, status: 500, code: "INTERNAL")
        await m.setDunning(false)
        #expect(m.dunning.unsaved.map(\.className) == ["Lý 9"])
        #expect(m.debt?.dunningEnabled == true, "công tắc theo server")
        #expect(m.notice == nil)
        api.dunningErrors = [:]
        api.dunningCalls = []
        await m.setDunning(m.dunning.on)
        #expect(api.dunningCalls == [Call(id: "e-Lý 9", on: false)])
        #expect(m.notice == .dunningChanged(false))
        #expect(m.dunning.unsaved.isEmpty)
    }

    @Test func offlineStopsAndReloadsBeforeSaying() async {
        let m = await loaded()
        api.dunningErrors["e-Toán 9A"] = APIError(kind: .offline)
        await m.setDunning(false)
        #expect(api.dunningCalls == [Call(id: "e-Toán 9A", on: false)])
        #expect(m.notice == .dunningFailed)
        #expect(!m.dunning.busy)
    }

    @Test func reloadAlsoFailingLocksUntilLoaded() async {
        let m = await loaded()
        api.dunningErrors["e-Lý 9"] = APIError(kind: .timeout)
        api.fail = APIError(kind: .offline)
        await m.setDunning(false)
        #expect(m.dunning.unknown)
        #expect(!m.refreshError, "không báo hai lần")
        await m.setDunning(false)
        #expect(api.dunningCalls.count == 2)
        // Mất phản hồi nhưng server đã lưu: tải lại thấy đủ thì là xong.
        api.debt = api.debt.withDunning(["e-Toán 9A", "e-Lý 9"], false)
        api.fail = nil
        await m.refresh()
        #expect(m.dunning == DunningSwitch())
        #expect(m.notice == .dunningChanged(false))
    }

    @Test func allSavedButReloadFailsIsStillDone() async {
        let m = await loaded()
        api.fail = APIError(kind: .offline)
        await m.setDunning(false)
        #expect(m.notice == .dunningChanged(false))
        #expect(m.debt?.dunningEnabled == false)
        #expect(!m.dunning.busy)
    }

    @Test func classJustLeftIsDroppedFromTheResult() async {
        let m = await loaded()
        api.dunningErrors["e-Lý 9"] = APIError(kind: .http, status: 409, code: "CONFLICT_STALE")
        let gate = FeesGate()
        api.dunningGate = gate
        let t = Task { await m.setDunning(false) }
        while gate.waiting == 0 { await Task.yield() }
        api.debt.enrollments.removeAll { $0.className == "Lý 9" }
        gate.release()
        await t.value
        #expect(m.notice == .dunningChanged(false))
        #expect(m.dunning.unsaved.isEmpty)
    }

    /// Lớp lưu trữ trả 409 mà vẫn còn trong danh sách: không nói là đã tắt khi server vẫn nhắc.
    @Test func conflictButStillOnIsNotDone() async {
        let m = await loaded()
        api.dunningErrors["e-Lý 9"] = APIError(kind: .http, status: 409, code: "CONFLICT_STALE")
        await m.setDunning(false)
        #expect(m.debt?.dunningEnabled == true)
        #expect(m.notice == .dunningFailed)
    }

    @Test func lateOldLoadDoesNotRevertTheSwitch() async {
        let m = await loaded()
        let slow = FeesGate()
        api.gate = slow
        let old = Task { await m.refresh() }
        while slow.waiting == 0 { await Task.yield() }
        api.gate = nil
        await m.setDunning(false)
        slow.release()
        await old.value
        #expect(m.debt?.dunningEnabled == false)
    }

    @Test func alreadyOfflineSendsNothing() async {
        let m = await loaded()
        net.online = false
        await m.setDunning(false)
        #expect(api.dunningCalls.isEmpty)
    }
}
