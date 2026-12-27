import Foundation
import os
import Testing
@testable import DayHoc

/// Học phí lệch, em không ghi được, và điểm danh còn trên máy. Cùng ca kiểm thử với `AttendanceFollowUpTest` bên Android.
struct AttendanceFollowUpTests {
    private func texts(_ s: FeeShift..., notSaved: [String] = []) -> [FollowUpText] {
        followUpTexts(AttendanceFollowUp(sessionId: "b1", sessionDate: "2026-11-30", shifts: s, notSaved: notSaved))
    }

    private func shift(_ amount: Int, _ month: String? = nil, id: String = "s1", name: String = "Lê Chi") -> FeeShift {
        FeeShift(studentId: id, name: name, amount: amount, month: month)
    }

    @Test func feeShiftTexts() throws {
        #expect(texts(shift(-200_000, "2026-12")).map(\.title) == ["Đã lưu. Lê Chi: sẽ trừ vào hóa đơn tháng 12."])
        #expect(texts(shift(200_000, "2026-12")).map(\.title) == ["Đã lưu. Lê Chi: sẽ cộng vào hóa đơn tháng 12."])
        let minus = try #require(texts(shift(-200_000)).single)
        #expect(minus.title == "Đã lưu. Học phí Lê Chi lệch 200.000 đ")
        #expect(minus.body == "Buổi 30/11 đã nằm trong hóa đơn đã gửi, nay ít hơn 200.000 đ. Em không còn kỳ sau để trừ. Hãy tự xử lý với phụ huynh.")
        #expect(texts(shift(200_000)).single?.body.contains("nay nhiều hơn 200.000 đ. Em không còn kỳ sau để cộng.") == true)
        let many = try #require(texts(shift(-200_000), shift(100_000, "2026-12", id: "s2", name: "Trần Bình")).single)
        #expect(many.title == "Đã lưu. Học phí 2 em bị lệch")
        #expect(many.body == "Lê Chi: nay ít hơn 200.000 đ, không còn kỳ sau để trừ.\nTrần Bình: sẽ cộng 100.000 đ vào hóa đơn tháng 12.\nHãy tự xử lý với phụ huynh.")
    }

    @Test func notSavedStudentsComeBeforeMoney() {
        let list = texts(shift(-200_000), notSaved: ["Trần Bình"])
        #expect(list.first?.title == "Chưa lưu điểm danh của Trần Bình buổi 30/11")
        #expect(list.count == 2)
        #expect(!AttendanceFollowUp(sessionId: "b1", sessionDate: "2026-11-30", shifts: [shift(-1, "2026-12")], notSaved: ["Trần Bình"]).brief)
    }

    @Test func titleCountsStudentsNotLines() {
        let list = texts(shift(-200_000), shift(200_000, "2026-12"), shift(100_000, id: "s2", name: "Trần Bình"))
        #expect(list.map(\.title) == ["Đã lưu. Học phí 2 em bị lệch"])
    }

    @Test func olderServerHasNoAdjustments() throws {
        let r = try JSONDecoder().decode(SyncResultDTO.self, from: Data(#"{"sessionId":"b1","sessionStatus":"taught","results":[]}"#.utf8))
        #expect(followUpOf(sessionDate: "2026-11-30", r) { _ in "x" } == nil)
    }

    private let service = FakeService()
    private let outbox = InMemoryOutbox()
    private let roster = InMemoryRoster()
    private let store = FollowUpStore(MemoryFollowUps()) { testOwner }
    private var engine: AttendanceSyncEngine { makeEngine(service, outbox, roster, store: store) }
    private func pending(_ engine: AttendanceSyncEngine) -> OutboxPendingAttendance {
        OutboxPendingAttendance(outbox: outbox, roster: roster, engine: engine) { testOwner }
    }

    private func saveRoster(_ status: String? = "present") async { await roster.put(attendanceDto([item("s1", "Lê Chi", status)]), owner: testOwner) }

    /// Buổi có hai lô chờ của em s1: sửa thành vắng rồi sửa lại có mặt khi mất mạng.
    private func twoBatches() async {
        await saveRoster()
        for (key, status) in [("k1", "unexcused"), ("k2", "present")] {
            await outbox.enqueue(OutboxBatch(
                idempotencyKey: key, sessionId: "sess-1", owner: testOwner, deviceId: "device-1", deviceTime: "2026-11-09T17:45:00.000+07:00",
                mutations: [OutboxMutation(clientMutationId: "m-\(key)", studentId: "s1", status: status, note: nil, clientUpdatedAt: "2026-11-09T17:40:00.000+07:00")],
                markSessionTaught: true, createdAt: 1, attempts: 0, state: .pending, errorCode: nil
            ))
        }
    }

    private static func answer(_ key: String, _ req: SyncRequestDTO, second: Int = 200_000) -> SyncResultDTO {
        var r = FakeService.ok(req)
        r.adjustments = [AttendanceAdjustmentDTO(studentId: "s1", amount: key == "k1" ? -200_000 : second)]
        return r
    }

    private func amounts() async -> [Int] { await store.items().flatMap(\.shifts).map(\.amount) }

    @Test func backgroundSyncStoresCardWithName() async throws {
        await twoBatches()
        try await outbox.remove("k2")
        service.setSync { Self.answer($0, $1) }
        _ = try await engine.flush()
        #expect(await store.items() == [AttendanceFollowUp(sessionId: "sess-1", sessionDate: "2026-11-09", shifts: [shift(-200_000)])])
        #expect(await roster.map.isEmpty)
    }

    @Test func twoBatchesCancellingOutLeaveNoCardAndDropSnapshotAtTheEnd() async throws {
        await twoBatches()
        service.setSync { Self.answer($0, $1) }
        _ = try await engine.flush()
        #expect(service.syncCalls.count == 2)
        #expect(await store.items().isEmpty)
        #expect(await roster.map.isEmpty)
    }

    @Test func twoBatchesPartlyCancellingKeepTheSum() async throws {
        await twoBatches()
        service.setSync { Self.answer($0, $1, second: 50_000) }
        _ = try await engine.flush()
        #expect(await amounts() == [-150_000])
    }

    @Test func readCardThenLaterBatchReportsOnlyTheNewPartAndMonthsDoNotMix() async throws {
        let first = AttendanceFollowUp(sessionId: "sess-1", sessionDate: "2026-11-09", shifts: [shift(-200_000)])
        _ = try await store.add(testOwner, key: "k1", first)
        try await store.done(first)
        var back = first
        back.shifts = [shift(200_000)]
        #expect(try await store.add(testOwner, key: "k2", back) == back)
        var later = first
        later.shifts = [shift(-200_000, "2026-12")]
        #expect(try await store.add(testOwner, key: "k3", later)?.shifts.count == 2)
    }

    @Test func laterBatchStuckKeepsDateClassAndSnapshotOfSentBatch() async throws {
        await twoBatches()
        service.setSync { key, req in
            if key == "k2" { throw APIError(kind: .offline) }
            return Self.answer(key, req)
        }
        let engine = engine
        _ = try await engine.flush()
        #expect(await amounts() == [-200_000])
        #expect(try await pending(engine).of("s1") == [WaitingSession(sessionId: "sess-1", className: "Toán 9A", date: "2026-11-09")])
        #expect(await roster.snapshot(sessionId: "sess-1", owner: testOwner)?.items.map(\.status) == ["unexcused"])
        service.setSync { _, req in FakeService.ok(req, results: FakeService.each(req, "rejected", code: readOnlyPlanLimit)) }
        _ = try await engine.flush()
        #expect(try await pending(engine).of("s1").map(\.date) == ["2026-11-09"])
        #expect(await amounts() == [-200_000])
    }

    /// Thẻ đã ghi mà xóa lô lỗi: gửi lại cùng khóa, server trả y như cũ.
    @Test func failedRemovalThenResendNeitherLosesNorDoublesTheCard() async throws {
        await twoBatches()
        try await outbox.remove("k2")
        service.setSync { Self.answer($0, $1) }
        await outbox.setFailRemove(true)
        let engine = engine
        _ = try? await engine.flush()
        #expect(await amounts() == [-200_000])
        await saveRoster(nil)
        _ = try? await engine.flush()
        #expect(await amounts() == [-200_000])
        // Đã đọc thẻ rồi mới gửi lại được: không hiện lại.
        let card = try #require(await store.items().single)
        try await store.done(card)
        await saveRoster(nil)
        await outbox.setFailRemove(false)
        _ = try await engine.flush()
        #expect(await store.items().isEmpty)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func countedBatchSurvivesMoreThanFiftyOtherSuccessfulRemovals() async throws {
        let saved = attendanceDto([item("s1", "Lê Chi")])
        for i in 0...51 {
            let key = i == 0 ? "k1" : "later-\(i)"
            var batch = makeBatch(key, session: "sess-\(i + 1)")
            batch.context = AttendanceBatchContext(saved, mutations: batch.mutations)
            await outbox.enqueue(batch)
        }
        await outbox.setFailedRemovalKeys(["k1"])
        service.setSync { Self.answer($0, $1) }
        let engine = engine
        #expect(try await engine.flush().result == .retry)
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k1"])
        #expect(await store.items().count == 52)
        await outbox.setFailedRemovalKeys([])
        #expect(try await engine.flush().result == .done)
        let first = await store.items().first { $0.sessionId == "sess-1" }
        #expect(first?.shifts.map(\.amount) == [-200_000])
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func cardAtZeroDoesNotComeBackWhenOldBatchIsResent() async throws {
        let a = AttendanceFollowUp(sessionId: "sess-1", sessionDate: "2026-11-09", shifts: [shift(-200_000)])
        var b = a
        b.shifts = [shift(200_000)]
        _ = try await store.add(testOwner, key: "k1", a)
        #expect(try await store.add(testOwner, key: "k2", b) == nil)
        #expect(try await store.add(testOwner, key: "k2", b) == nil)
        #expect(try await store.add(testOwner, key: "k1", a) == nil)
        #expect(await store.items().isEmpty)
    }

    @Test func unreadableOldDataIsIgnoredAndStillWritable() async throws {
        let cache = MemoryFollowUps()
        cache.set(testOwner, #"[{"sessionId":"b0","sessionDate":"2026-11-01"}]"#)
        let store = FollowUpStore(cache) { testOwner }
        #expect(await store.items().isEmpty)
        let item = AttendanceFollowUp(sessionId: "b1", sessionDate: "2026-11-30", shifts: [shift(-200_000)])
        _ = try await store.add(testOwner, key: "k1", item)
        #expect(await store.items() == [item])
    }

    @Test func droppedLaterBatchKeepsTheFirstAmount() async throws {
        await twoBatches()
        service.setSync { key, req in
            if key == "k2" { throw httpError(409, "SESSION_CANCELLED") }
            return Self.answer(key, req)
        }
        _ = try await engine.flush()
        #expect(await amounts() == [-200_000])
        #expect(await roster.map.isEmpty)
    }

    /// Ghi thật xuống SQLite: mở lại app vẫn còn, đúng chủ, bấm "Đã hiểu" thì hết.
    @Test func keptUntilReadAndPerOwner() async throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
        defer {
            key.delete()
            try? FileManager.default.removeItem(at: dir)
        }
        let open = { LocalStore(directory: dir, key: key, defaults: UserDefaults(suiteName: UUID().uuidString)!) }
        let owner = OSAllocatedUnfairLock(initialState: testOwner)
        let item = AttendanceFollowUp(sessionId: "b1", sessionDate: "2026-11-30", shifts: [shift(-200_000)])
        _ = try await FollowUpStore(open()) { testOwner }.add(testOwner, key: "k1", item)
        let store = FollowUpStore(open()) { owner.withLock { $0 } }
        #expect(await store.items() == [item])
        owner.withLock { $0 = OutboxOwner(userId: testOwner.userId, tenantId: "t2") }
        #expect(await store.items().isEmpty)
        owner.withLock { $0 = testOwner }
        try await store.done(item)
        #expect(await store.items().isEmpty)
    }

    @Test func pendingAttendanceOfOneStudent() async throws {
        let outbox = InMemoryOutbox([
            makeBatch("k1"), makeBatch("k2", session: "sess-2", state: .failed, errorCode: readOnlyPlanLimit),
            makeBatch("k3", session: "sess-3", owner: OutboxOwner(userId: "u9", tenantId: "t1")),
        ])
        await saveRoster(nil)
        service.setSync { _, req in FakeService.ok(req) }
        let pending = OutboxPendingAttendance(outbox: outbox, roster: roster, engine: makeEngine(service, outbox, roster)) { testOwner }
        #expect(try await pending.of("s1") == [
            WaitingSession(sessionId: "sess-2", planLimited: true), WaitingSession(sessionId: "sess-1", className: "Toán 9A", date: "2026-11-09"),
        ])
        #expect(try await pending.of("s2").isEmpty)
        try await pending.send()
        #expect(service.syncCalls.map(\.key) == ["k1"])
        #expect(try await pending.of("s1").map(\.sessionId) == ["sess-2"])
        // Chỉ bỏ lô vượt gói của chính mình.
        try await pending.discard(["sess-2", "sess-3"])
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k3"])
    }

    @Test func discardChecksReplacementKeyAfterConcurrentRetry() async throws {
        var batch = makeBatch("k1", state: .failed, errorCode: readOnlyPlanLimit)
        batch.context = AttendanceBatchContext(attendanceDto([item("s1", "Lê Chi")]), mutations: batch.mutations)
        await outbox.enqueue(batch)
        let gate = Gate()
        service.setSync { _, req in
            await gate.wait()
            return FakeService.ok(req, results: FakeService.each(req, "rejected", code: readOnlyPlanLimit))
        }
        let engine = engine
        async let retry = engine.resumeReadOnly()
        await gate.arrived(1)
        let replacement = try #require(await outbox.snapshot().single)
        #expect(replacement.idempotencyKey != "k1" && replacement.context == batch.context)
        async let discard: Void = pending(engine).discard(["sess-1"])
        try await Task.sleep(for: .milliseconds(50))
        await gate.open()
        _ = try await (retry, discard)
        #expect(await outbox.snapshot().isEmpty)
    }
}
