import Foundation
import Testing
import os
@testable import DayHoc

/// Cùng ca kiểm thử với `AttendanceSyncEngineTest` bên Android, theo thiết kế outbox đã sửa
/// (lô lỗi vĩnh viễn giữ lại với trạng thái `failed`, chỉ chặn buổi của nó).
struct AttendanceSyncEngineTests {
    private let service = FakeService()

    private func next(_ events: AsyncStream<SyncEvent>) async -> SyncEvent? {
        var it = events.makeAsyncIterator()
        return await it.next()
    }

    @Test func successRemovesBatchSendsStoredBodyAndDropsRosterCache() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        let roster = InMemoryRoster()
        await roster.put(sessionId: "sess-1", owner: testOwner, json: "{}")
        let engine = makeEngine(service, outbox, roster)
        service.setSync { _, req in FakeService.ok(req) }
        let events = engine.events()

        let report = try await engine.flush()

        #expect(report.result == .done)
        let call = service.syncCalls.single
        #expect(call?.key == "k1")
        #expect(call?.body.deviceId == "device-1")
        #expect(call?.body.deviceTime == "2026-11-09T17:45:00.000+07:00") // body đã lưu, không dựng lại
        #expect(call?.body.mutations.first?.clientMutationId == "m-k1")
        #expect(await outbox.snapshot().isEmpty)
        #expect(await roster.get(sessionId: "sess-1", owner: testOwner) == nil)
        #expect(await next(events) == .synced(sessionId: "sess-1"))
    }

    private func readOnlyEngine(_ outbox: InMemoryOutbox) -> AttendanceSyncEngine {
        let seq = OSAllocatedUnfairLock(initialState: 0)
        return AttendanceSyncEngine(
            api: service, outbox: outbox, roster: InMemoryRoster(),
            now: { Date(timeIntervalSince1970: 1_794_279_600) }, // 2026-11-10T03:00:00Z
            newId: { "new-\(seq.withLock { $0 += 1; return $0 })" }
        ) { testOwner }
    }

    @Test func readOnlyKeepsBatchFailedWithCodeNoAutoRetryOtherSessionsSent() async throws {
        let ro = readOnlyUntilUpgrade { false }
        service.setSync { key, req in req.sessionId == "sess-2" ? FakeService.ok(req) : try await ro(key, req) }
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2", session: "sess-2")])
        let engine = readOnlyEngine(outbox)
        let report = try await engine.flush()
        #expect(report.result == .done)
        #expect(report.outcomes["k1"] == .failed(readOnlyPlanLimit))
        let left = await outbox.snapshot()
        #expect(left.map(\.idempotencyKey) == ["k1"])
        #expect(left.first?.errorCode == readOnlyPlanLimit)
        _ = try await engine.flush() // lần flush sau không gửi lại lô failed
        #expect(service.syncCalls.map(\.key) == ["k1", "k2"])
    }

    @Test func upgradeThenResumeResendsWithNewKeySameMutations() async throws {
        let upgraded = Flag()
        service.setSync(readOnlyUntilUpgrade { upgraded.on })
        let outbox = InMemoryOutbox([makeBatch("k1")])
        let engine = readOnlyEngine(outbox)
        _ = try await engine.flush()
        _ = try await engine.resumeReadOnly() // vẫn chỉ đọc: lại failed, không lặp
        #expect(await outbox.snapshot().single?.errorCode == readOnlyPlanLimit)
        upgraded.on = true
        #expect(try await engine.resumeReadOnly().result == .done)
        #expect(await outbox.snapshot().isEmpty)
        #expect(service.syncCalls.map(\.key) == ["k1", "new-1", "new-2"])
        let last = service.syncCalls.last?.body
        #expect(last?.mutations.first?.clientMutationId == "m-k1")
        #expect(last?.mutations.first?.clientUpdatedAt == "2026-11-09T17:40:00.000+07:00")
        #expect(last?.deviceTime != "2026-11-09T17:45:00.000+07:00")
    }

    @Test func resumeWithoutReadOnlyBatchesSendsNothing() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1", state: .failed, errorCode: "FORBIDDEN")])
        _ = try await readOnlyEngine(outbox).resumeReadOnly()
        #expect(service.syncCalls.isEmpty)
        #expect(await outbox.snapshot().single?.state == .failed)
    }

    @Test func engineRetryRekeysOnlyReadOnlyBatches() async throws {
        let outbox = InMemoryOutbox([
            makeBatch("k1", state: .failed, errorCode: readOnlyPlanLimit),
            makeBatch("k2", session: "sess-2", state: .failed, errorCode: "FORBIDDEN"),
        ])
        let engine = readOnlyEngine(outbox)
        #expect(try await engine.retryFailed(sessionId: "sess-1").map(\.idempotencyKey) == ["new-1"])
        #expect(try await engine.retryFailed(sessionId: "sess-2").map(\.idempotencyKey) == ["k2"])
    }

    @Test func duplicateCountsAsSuccess() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, req in FakeService.ok(req, results: FakeService.each(req, "duplicate")) }
        #expect(try await makeEngine(service, outbox).flush().result == .done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func networkErrorKeepsBatchStopsAndKeepsOrder() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2", session: "sess-2")])
        service.setSync { _, _ in throw APIError(kind: .offline) }
        let report = try await makeEngine(service, outbox).flush()
        #expect(report.result == .retry)
        #expect(report.outcomes["k1"] == .kept(network: true))
        #expect(service.syncCalls.count == 1)
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k1", "k2"])
        #expect(await outbox.snapshot().first?.attempts == 0)
    }

    @Test func serverErrorCountsAttemptRetriesSameKeyAndDoesNotBlockOtherSessions() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2", session: "sess-2")])
        service.setSync { key, req in
            if key == "k1" { throw httpError(500, "INTERNAL_ERROR") }
            return FakeService.ok(req)
        }
        let engine = makeEngine(service, outbox)
        let first = try await engine.flush()
        #expect(first.result == .retry)
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k1"])
        #expect(await outbox.snapshot().first?.attempts == 1)

        service.setSync { _, req in FakeService.ok(req) }
        #expect(try await engine.flush().result == .done)
        #expect(service.syncCalls.map { $0.key } == ["k1", "k2", "k1"])
    }

    @Test func cancelledSessionDeletesBatchAndReportsButLaterBatchesStillSend() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2", session: "sess-2")])
        service.setSync { key, req in
            if key == "k1" { throw httpError(409, "SESSION_CANCELLED") }
            return FakeService.ok(req)
        }
        let engine = makeEngine(service, outbox)
        var it = engine.events().makeAsyncIterator()
        let report = try await engine.flush()
        #expect(report.result == .done)
        #expect(await outbox.snapshot().isEmpty)
        #expect(report.outcomes["k1"] == .deleted("SESSION_CANCELLED", result: nil))
        #expect(await it.next() == .dropped(sessionId: "sess-1", code: "SESSION_CANCELLED"))
        #expect(await it.next() == .synced(sessionId: "sess-2"))
    }

    @Test func rejectedEditWindowClosedDeletesBatch() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, req in FakeService.ok(req, results: FakeService.each(req, "rejected", code: "ATTENDANCE_EDIT_WINDOW_CLOSED")) }
        let report = try await makeEngine(service, outbox).flush()
        #expect(await outbox.snapshot().isEmpty)
        if case .deleted(let code, let result)? = report.outcomes["k1"] {
            #expect(code == "ATTENDANCE_EDIT_WINDOW_CLOSED")
            #expect(result != nil) // T04 áp phần server đã nhận trước khi từ chối
        } else {
            Issue.record("lô phải bị xóa")
        }
    }

    @Test func otherPermanentErrorMarksFailedAndBlocksOnlyThatSession() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k1b"), makeBatch("k2", session: "sess-2")])
        service.setSync { key, req in
            if key == "k1" { throw httpError(422, "IDEMPOTENCY_KEY_REUSED") }
            return FakeService.ok(req)
        }
        let engine = makeEngine(service, outbox)
        let report = try await engine.flush()
        #expect(report.outcomes["k1"] == .failed("IDEMPOTENCY_KEY_REUSED"))
        let left = await outbox.snapshot()
        #expect(left.map(\.idempotencyKey) == ["k1", "k1b"]) // lô lỗi giữ lại, lô sau cùng buổi chờ, buổi khác đã gửi
        #expect(left.first?.state == .failed)
        #expect(left.first?.errorCode == "IDEMPOTENCY_KEY_REUSED")
        #expect(service.syncCalls.map { $0.key } == ["k1", "k2"])

        // Lô lỗi không bị gửi lại cho tới khi giáo viên bấm "Gửi lại".
        _ = try await engine.flush()
        #expect(service.syncCalls.count == 2)
        await outbox.retryFailed(sessionId: "sess-1")
        service.setSync { _, req in FakeService.ok(req) }
        #expect(try await engine.flush().result == .done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func tenthServerFailureMarksFailedWithMaxAttempts() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1", attempts: 9)])
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        let report = try await makeEngine(service, outbox).flush()
        #expect(report.outcomes["k1"] == .failed("MAX_ATTEMPTS"))
        #expect(await outbox.snapshot().first?.state == .failed)
    }

    @Test func onlyCurrentOwnersBatchesAreSent() async throws {
        let other = OutboxOwner(userId: "u2", tenantId: "t1")
        let outbox = InMemoryOutbox([makeBatch("mine"), makeBatch("theirs", session: "sess-2", owner: other)])
        service.setSync { _, req in FakeService.ok(req) }
        _ = try await makeEngine(service, outbox).flush()
        #expect(service.syncCalls.map { $0.key } == ["mine"])
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["theirs"])
    }

    @Test func callMadeWhileBusyWaitsThenRunsAgainSoNewBatchIsNotLost() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        let gate = AsyncGate()
        service.setSync { key, req in
            if key == "k1" { await gate.wait() }
            return FakeService.ok(req)
        }
        let engine = makeEngine(service, outbox)
        async let first = engine.flush()
        while service.syncCalls.isEmpty { await Task.yield() }
        await outbox.enqueue(makeBatch("k2", session: "sess-2")) // vào outbox lúc flush đầu đang bận
        async let second = engine.flush()
        try? await Task.sleep(for: .milliseconds(50))
        await gate.open()
        let (a, b) = try await (first, second)
        #expect(a.result == .done)
        #expect(b.outcomes["k2"] != nil)
        #expect(service.syncCalls.map { $0.key } == ["k1", "k2"])
        #expect(await outbox.snapshot().isEmpty)
    }
}

extension AttendanceSyncEngineTests {
    @Test func eventsAreBroadcastToEverySubscriberAndSurviveASubscriberStopping() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, req in FakeService.ok(req) }
        let engine = makeEngine(service, outbox)
        let first = engine.events()
        let second = engine.events()
        _ = try await engine.flush()
        #expect(await next(first) == .synced(sessionId: "sess-1"))
        #expect(await next(second) == .synced(sessionId: "sess-1"))

        // Người nghe dừng (task bị hủy) không làm luồng của người nghe sau chết: lần gọi mới là luồng mới.
        await outbox.enqueue(makeBatch("k2", session: "sess-2"))
        let third = engine.events()
        _ = try await engine.flush()
        #expect(await next(third) == .synced(sessionId: "sess-2"))
    }

    @Test func enqueueAndFlushWritesAndSendsUnderOneLockAndRefusesWithoutOwner() async throws {
        let outbox = InMemoryOutbox()
        service.setSync { _, req in FakeService.ok(req) }
        let report = try await makeEngine(service, outbox).enqueueAndFlush(makeBatch("k1"))
        #expect(report.outcomes["k1"] != nil)
        #expect(await outbox.snapshot().isEmpty)

        // Chưa có chủ (đăng xuất/hết phiên): không ghi gì vào outbox.
        let blocked = makeEngine(service, outbox, owner: nil)
        await #expect(throws: EngineError.ownerMismatch) { try await blocked.enqueueAndFlush(makeBatch("k2")) }
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func databaseErrorAfter200DoesNotCountAttemptAndKeepsBatchPending() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        await outbox.setFailRemove(true)
        service.setSync { _, req in FakeService.ok(req) }
        let report = try await makeEngine(service, outbox).flush()
        #expect(report.result == .retry)
        let left = await outbox.snapshot()
        #expect(left.single?.state == .pending)
        #expect(left.single?.attempts == 0)
    }

    @Test func unreadableOutboxIsAbsorbedAndRetried() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        await outbox.setFailAll(true)
        #expect(try await makeEngine(service, outbox).flush().result == .retry)
        #expect(service.syncCalls.isEmpty)
    }

    @Test func cancellationIsRethrownAndLeavesBatchPendingUncounted() async {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, _ in throw CancellationError() }
        await #expect(throws: CancellationError.self) { try await makeEngine(service, outbox).flush() }
        let left = await outbox.snapshot()
        #expect(left.single?.state == .pending)
        #expect(left.single?.attempts == 0)
    }

    @Test func cancelledFlushDoesNotSendAfterWaitingForEngineLock() async {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        let gate = Gate()
        service.setSync { _, req in FakeService.ok(req) }
        let engine = makeEngine(service, outbox)
        async let hold: Void = engine.exclusive { await gate.wait() }
        await gate.arrived(1)
        let flush = Task { try await engine.flush() }
        flush.cancel()
        await gate.open()
        await hold
        await #expect(throws: CancellationError.self) { try await flush.value }
        #expect(service.syncCalls.isEmpty)
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k1"])
    }

    @Test func cancellationAfter200DatabaseStepIsRethrownToo() async {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, req in FakeService.ok(req) }
        await outbox.setCancelOnRemove(true)
        let engine = makeEngine(service, outbox)
        await #expect(throws: CancellationError.self) { try await engine.flush() }
        #expect(await outbox.snapshot().count == 1)
    }

    @Test func batchRemovedByT04BeforeItsTurnIsNotSent() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2", session: "sess-2")])
        let engine = makeEngine(service, outbox)
        service.setSync { _, req in FakeService.ok(req) }
        try await engine.remove(keys: ["k1"])
        _ = try await engine.flush()
        #expect(service.syncCalls.map { $0.key } == ["k2"])
    }
}

extension AttendanceSyncEngineTests {
    @Test func cancelPendingRemovesNeverSentBatchOfCurrentOwner() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1"), makeBatch("k2")])
        let engine = makeEngine(service, outbox)
        #expect(await engine.neverAttempted("k2"))
        guard case .cancelled(let b) = try await engine.cancelPending(idempotencyKey: "k2") else { Issue.record("phải bỏ được"); return }
        #expect(b.idempotencyKey == "k2")
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k1"])
    }

    @Test func cancelPendingLeavesFailedMissingOtherOwnersAndNoOwner() async throws {
        let other = OutboxOwner(userId: "u2", tenantId: "t1")
        let outbox = InMemoryOutbox([makeBatch("f", state: .failed, errorCode: "X"), makeBatch("o", owner: other), makeBatch("k1")])
        let engine = makeEngine(service, outbox)
        #expect(try await engine.cancelPending(idempotencyKey: "f") == .alreadySent)
        #expect(try await engine.cancelPending(idempotencyKey: "gone") == .alreadySent)
        #expect(try await engine.cancelPending(idempotencyKey: "o") == .ownerMismatch)
        #expect(try await makeEngine(service, outbox, owner: nil).cancelPending(idempotencyKey: "k1") == .ownerMismatch)
        #expect(await outbox.snapshot().count == 3)
    }

    @Test func cancelPendingWhileSendingWaitsAndCannotUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        let gate = AsyncGate()
        service.setSync { _, req in await gate.wait(); return FakeService.ok(req) }
        let engine = makeEngine(service, outbox)
        async let flush = engine.flush()
        while service.syncCalls.isEmpty { await Task.yield() }
        async let cancel = engine.cancelPending(idempotencyKey: "k1")
        try? await Task.sleep(for: .milliseconds(50))
        await gate.open()
        _ = try await flush
        #expect(try await cancel == .alreadySent)
        #expect(service.syncCalls.count == 1)
    }

    @Test func connectRefusedCountsAsNeverSentAndCanUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, _ in throw APIError(URLError(.cannotConnectToHost)) }
        let engine = makeEngine(service, outbox)
        _ = try await engine.flush()
        #expect(await engine.neverAttempted("k1"))
        #expect(try await engine.cancelPending(idempotencyKey: "k1") != .alreadySent)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func unknownHostCanUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, _ in throw APIError(URLError(.cannotFindHost)) }
        let engine = makeEngine(service, outbox)
        _ = try await engine.flush()
        #expect(try await engine.cancelPending(idempotencyKey: "k1") != .alreadySent)
    }

    @Test func connectionLostMidRequestKeepsBatchButRefusesUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, _ in throw APIError(URLError(.networkConnectionLost)) }
        let engine = makeEngine(service, outbox)
        _ = try await engine.flush()
        #expect(await outbox.snapshot().single?.state == .pending)
        #expect(try await engine.cancelPending(idempotencyKey: "k1") == .alreadySent)
    }

    @Test func onlyNeverSentURLErrorsAreMarked() {
        #expect(APIError(URLError(.notConnectedToInternet)).neverLeftDevice)
        #expect(APIError(URLError(.dnsLookupFailed)).neverLeftDevice)
        #expect(!APIError(URLError(.timedOut)).neverLeftDevice)
        #expect(!APIError(URLError(.networkConnectionLost)).neverLeftDevice)
        #expect(!APIError(kind: .offline).neverLeftDevice)
    }

    @Test func timeoutKeepsBatchPendingButRefusesUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        service.setSync { _, _ in throw APIError(kind: .timeout) }
        let engine = makeEngine(service, outbox)
        _ = try await engine.flush()
        #expect(await outbox.snapshot().single?.state == .pending)
        #expect(!(await engine.neverAttempted("k1")))
        #expect(try await engine.cancelPending(idempotencyKey: "k1") == .alreadySent)
        #expect(await outbox.snapshot().count == 1)
    }

    @Test func databaseErrorAfter200RefusesUndo() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1")])
        await outbox.setFailRemove(true)
        service.setSync { _, req in FakeService.ok(req) }
        let engine = makeEngine(service, outbox)
        _ = try await engine.flush()
        #expect(await outbox.snapshot().count == 1)
        #expect(try await engine.cancelPending(idempotencyKey: "k1") == .alreadySent)
    }

    @Test func offlineEnqueueOnlyCanUndo() async throws {
        let outbox = InMemoryOutbox()
        let engine = makeEngine(service, outbox)
        try await engine.enqueue(makeBatch("k1"))
        #expect(await engine.neverAttempted("k1"))
        #expect(try await engine.cancelPending(idempotencyKey: "k1") != .alreadySent)
    }

    // MARK: flushAllOf (xóa tài khoản)

    @Test func flushAllOfSendsEveryTenantOfOneUserOnly() async throws {
        let outbox = InMemoryOutbox([
            makeBatch("k1", session: "s1"),
            makeBatch("k2", session: "s2", owner: OutboxOwner(userId: "u1", tenantId: "t2")),
            makeBatch("k3", session: "s3", owner: OutboxOwner(userId: "u2", tenantId: "t1")),
        ])
        service.setSync { _, req in FakeService.ok(req) }
        _ = try await makeEngine(service, outbox, owner: nil).flushAllOf(userId: "u1") { "u1" }
        #expect(service.syncCalls.map(\.key) == ["k1", "k2"])
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k3"])
    }

    @Test func flushAllOfReturnsSessionsDroppedAsCancelledOrTooLate() async throws {
        let outbox = InMemoryOutbox([
            makeBatch("k1", session: "s1"), makeBatch("k2", session: "s1"), makeBatch("k3", session: "s2"), makeBatch("k4", session: "s3"),
        ])
        service.setSync { _, req in
            switch req.sessionId {
            case "s1": throw httpError(409, "SESSION_CANCELLED")
            case "s2": throw httpError(422, "VALIDATION_FAILED")
            default: FakeService.ok(req)
            }
        }
        #expect(try await makeEngine(service, outbox).flushAllOf(userId: "u1") { "u1" } == ["s1"])
    }

    @Test func flushAllOfResendsOutOfAttemptsWithSameKeyAndBodyButNotRefused() async throws {
        let outbox = InMemoryOutbox([
            makeBatch("k1", session: "s1", attempts: 9),
            makeBatch("k2", session: "s2", state: .failed, errorCode: "HTTP_403"),
            makeBatch("k3", session: "s3", state: .failed, errorCode: "FORBIDDEN"),
            makeBatch("k4", session: "s4", owner: OutboxOwner(userId: "u2", tenantId: "t1"), state: .failed, errorCode: "MAX_ATTEMPTS"),
        ])
        let engine = makeEngine(service, outbox)
        service.setSync { _, _ in throw httpError(500, "INTERNAL") }
        _ = try await engine.flush()
        #expect(await outbox.snapshot().first?.errorCode == "MAX_ATTEMPTS")

        // Server vẫn lỗi: gửi thật một lần, lô về chờ gửi và đếm lại từ đầu, đúng thứ tự.
        _ = try await engine.flushAllOf(userId: "u1") { "u1" }
        #expect(service.syncCalls.map(\.key) == ["k1", "k1", "k2"])
        let rearmed = await outbox.snapshot()
        #expect(rearmed.map(\.idempotencyKey) == ["k1", "k2", "k3", "k4"])
        for b in rearmed.prefix(2) {
            #expect(b.state == .pending)
            #expect(b.attempts == 1)
        }

        service.setSync { _, req in FakeService.ok(req) }
        _ = try await engine.flushAllOf(userId: "u1") { "u1" }
        let k1 = service.syncCalls.filter { $0.key == "k1" }.map(\.body)
        #expect(k1.count == 3)
        #expect(k1.allSatisfy { $0 == k1[0] })
        let rest = await outbox.snapshot()
        #expect(rest.map(\.idempotencyKey) == ["k3", "k4"])
        #expect(rest.allSatisfy { $0.state == .failed })
    }

    @Test func flushAllOfAfterUserChangedTouchesNothing() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1", state: .failed, errorCode: "MAX_ATTEMPTS")])
        _ = try await makeEngine(service, outbox).flushAllOf(userId: "u1") { "u2" }
        #expect(service.syncCalls.isEmpty)
        #expect(await outbox.snapshot().single?.state == .failed)
    }

    @Test func flushAllOfStopsWhenUserChangesMidway() async throws {
        let outbox = InMemoryOutbox([makeBatch("k1", session: "s1"), makeBatch("k2", session: "s2")])
        let changed = Flag()
        service.setSync { _, req in
            changed.on = true
            return FakeService.ok(req)
        }
        _ = try await makeEngine(service, outbox).flushAllOf(userId: "u1") { changed.on ? "u2" : "u1" }
        #expect(service.syncCalls.map(\.key) == ["k1"])
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["k2"])
    }
}

/// Cổng để giữ một lời gọi giả cho tới khi test mở.
actor AsyncGate {
    private var isOpen = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    func wait() async { if isOpen { return }; await withCheckedContinuation { waiters.append($0) } }
    func open() { isOpen = true; waiters.forEach { $0.resume() }; waiters = [] }
}

extension Array {
    /// Phần tử duy nhất, `nil` nếu không đúng một phần tử.
    var single: Element? { count == 1 ? first : nil }
}
