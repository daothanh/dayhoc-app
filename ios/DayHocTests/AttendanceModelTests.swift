import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `AttendanceViewModelTest` bên Android, theo thiết kế outbox đã sửa
/// (ghi outbox trước rồi SyncEngine gửi; lô lưu nguyên body; lô lỗi giữ lại).
@MainActor
struct AttendanceModelTests {
    private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
    private let service = FakeService()
    private let outbox = InMemoryOutbox()
    private let roster = InMemoryRoster()
    private let net = FakeConnectivity()
    private let students = [item("s1", "Nguyễn An"), item("s2", "Lê Chi"), item("s3", "Phạm Dũng")]
    private let box = Box()

    @MainActor final class Box {
        var notices: [AttendanceNotice] = []
        var enqueued = 0
        var seq = 0
        var clock = Date(timeIntervalSince1970: 1_794_221_100.123) // 2026-11-09T10:45:00.123Z
        var wake: [CheckedContinuation<Void, Never>] = []
    }

    /// Khóa lô của các thông báo "lưu trên máy" (có "Hoàn tác").
    private var savedLocalKeys: [String] {
        box.notices.compactMap { if case .savedLocal("sess-1", let key?) = $0 { key } else { nil } }
    }

    private func model(_ dto: SessionAttendanceDTO? = nil, load: Bool = true, manualCollapse: Bool = false, owner: OutboxOwner? = testOwner, undoKey: String? = nil,
                       store: FollowUpStore? = nil, engine: AttendanceSyncEngine? = nil) async -> AttendanceModel {
        let dto = dto ?? attendanceDto(students)
        service.setGet { dto }
        let box = box
        let sleeper: @Sendable (Duration) async throws -> Void
        if manualCollapse {
            sleeper = { _ in await withCheckedContinuation { c in Task { @MainActor in box.wake.append(c) } } }
        } else {
            sleeper = { _ in }
        }
        let m = AttendanceModel(
            sessionId: "sess-1", service: service, outbox: outbox, roster: roster, device: FixedDevice(),
            engine: engine ?? makeEngine(service, outbox, roster, owner: owner, store: store), connectivity: net, ownerProvider: { owner },
            notify: { box.notices.append($0) }, onEnqueued: { box.enqueued += 1 },
            now: { box.clock }, timeZone: vn, newId: { box.seq += 1; return "id-\(box.seq)" }, sleeper: sleeper, undoKey: undoKey,
            onFollowUpRead: { try? await store?.done($0) }
        )
        if load { await m.load() }
        return m
    }

    @Test func loadedDefaultsEveryoneToPresent() async {
        let m = await model()
        #expect(!m.loading)
        #expect(m.rows.map(\.status) == [.present, .present, .present])
        #expect(m.label == .save)
        #expect(!m.dirty)
        #expect(m.canSave)
        #expect(m.counts == Counts(present: 3, absent: 0, late: 0))
    }

    @Test func rowsWithServerStatusAreEditModeAndNotDirty() async {
        let m = await model(attendanceDto([item("s1", "An", "late"), item("s2", "Chi", "unexcused")], status: "taught"))
        #expect(m.rows.map(\.status) == [.late, .unexcused])
        #expect(m.editMode)
        #expect(!m.dirty)
        #expect(!m.canSave)
    }

    @Test func zeroStudentsCannotSave() async {
        let m = await model(attendanceDto([]))
        #expect(!m.canSave)
    }

    @Test func selectUpdatesChipCountersLabelAndCollapsesAfterDelay() async {
        let m = await model(manualCollapse: true)
        m.toggle("s2")
        #expect(m.expandedId == "s2")
        m.select("s2", .unexcused)
        #expect(m.counts == Counts(present: 2, absent: 1, late: 0))
        #expect(m.label == .notify(1))
        #expect(m.expandedId == "s2") // chưa tới 300ms
        while box.wake.isEmpty { await Task.yield() }
        box.wake.removeFirst().resume()
        while m.expandedId != nil { await Task.yield() }
    }

    @Test func onlyOneRowOpenAtATime() async {
        let m = await model()
        m.toggle("s1")
        m.toggle("s2")
        #expect(m.expandedId == "s2")
    }

    @Test func onlineSaveWritesOutboxFirstThenSendsFullBodyAndClosesWithNotice() async {
        let m = await model()
        m.select("s2", .excused)
        service.setSync { _, req in FakeService.ok(req, parents: 1) }
        await m.save()

        let call = service.syncCalls.single
        #expect(call?.body.deviceId == "device-1")
        #expect(call?.body.sessionId == "sess-1")
        #expect(call?.body.markSessionTaught == true)
        #expect(call?.body.deviceTime == "2026-11-09T17:45:00.123+07:00")
        #expect(call?.body.mutations.map(\.studentId) == ["s1", "s2", "s3"])
        #expect(call?.body.mutations.map(\.status) == ["present", "excused", "present"])
        #expect(call?.body.mutations.map(\.clientUpdatedAt).allSatisfy { $0 == "2026-11-09T17:45:00.123+07:00" } == true)
        #expect(call?.key == "id-1")
        #expect(box.notices == [.saved(parentsToNotify: 1)])
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
        #expect(await roster.map["sess-1"] == nil) // cache buổi bị bỏ sau khi đồng bộ
    }

    @Test func editModeSendsOnlyChangedStudents() async {
        let m = await model(attendanceDto([item("s1", "An", "present"), item("s2", "Chi", "present"), item("s3", "Dũng", "late")], status: "taught"))
        m.select("s2", .unexcused)
        #expect(m.canSave)
        #expect(m.label == .saveChanges)
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        #expect(service.syncCalls.single?.body.mutations.map(\.studentId) == ["s2"])
    }

    @Test func serverErrorKeepsBatchAndRetryReplaysSameKeyAndBodyEvenIfClockMoved() async {
        let m = await model()
        m.select("s1", .late)
        let fail = FailSwitch()
        service.setSync { _, req in
            if fail.on { throw httpError(500, "INTERNAL_ERROR") }
            return FakeService.ok(req)
        }
        await m.save()
        #expect(m.error == SaveError(code: nil, retry: true))
        #expect(!m.saving)
        #expect(!m.done)
        #expect(await outbox.snapshot().count == 1)

        fail.on = false
        box.clock = box.clock.addingTimeInterval(60)
        await m.save()
        let calls = service.syncCalls
        #expect(calls.count == 2)
        #expect(calls[0].key == calls[1].key)
        #expect(calls[0].body == calls[1].body) // gồm cả deviceTime: backend băm cả body
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func changingStatusAfterErrorBuildsNewBatchAndDropsOld() async {
        let m = await model()
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        await m.save()
        m.select("s1", .late)
        await m.save()
        let keys = service.syncCalls.map { $0.key }
        #expect(keys.count == 2 && keys[0] != keys[1])
        let left = await outbox.snapshot()
        #expect(left.map(\.idempotencyKey) == [keys[1]])
    }

    @Test func editWindowClosedAndCancelledShowOwnErrorAndBecomeReadOnly() async {
        let m = await model()
        service.setSync { _, req in FakeService.ok(req, results: FakeService.each(req, "rejected", code: "ATTENDANCE_EDIT_WINDOW_CLOSED")) }
        await m.save()
        #expect(m.error == SaveError(code: "ATTENDANCE_EDIT_WINDOW_CLOSED", retry: false))
        #expect(m.readOnly == .expired)
        #expect(!m.canSave)
        #expect(await outbox.snapshot().isEmpty)

        let m2 = await model()
        service.setSync { _, _ in throw httpError(409, "SESSION_CANCELLED") }
        await m2.save()
        #expect(m2.error == SaveError(code: "SESSION_CANCELLED", retry: false))
        #expect(m2.readOnly == .cancelled)
    }

    @Test func otherPermanentErrorKeepsFailedBatchAndOffersResend() async {
        let m = await model()
        m.select("s1", .late)
        service.setSync { _, _ in throw httpError(422, "VALIDATION_ERROR") }
        await m.save()
        #expect(m.failedCode == "VALIDATION_ERROR")
        let left = await outbox.snapshot()
        #expect(left.single?.state == .failed)
        #expect(m.readOnly == nil)

        service.setSync { _, req in FakeService.ok(req) }
        await m.resend()
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func readOnlyKeepsFailedBatchLocksEditingStaysAndResendsAfterUpgrade() async {
        let upgraded = Flag()
        service.setSync(readOnlyUntilUpgrade { upgraded.on })
        let m = await model()
        m.select("s1", .unexcused)
        await m.save()
        #expect(m.failedCode == readOnlyPlanLimit)
        #expect(m.readOnly == .planLimit)
        #expect(m.error == SaveError(code: readOnlyPlanLimit, retry: false))
        #expect(!m.done)
        #expect(box.notices.isEmpty)
        #expect(await outbox.snapshot().single?.errorCode == readOnlyPlanLimit)

        upgraded.on = true
        await m.resend()
        #expect(service.syncCalls.count == 2)
        #expect(service.syncCalls[0].key != service.syncCalls[1].key)
        #expect(service.syncCalls[0].body.mutations == service.syncCalls[1].body.mutations)
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func canEditFalseWithinWindowIsPlanLimitOtherwiseExpired() async {
        let plan = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00"))
        #expect(plan.readOnly == .planLimit)
        #expect(!plan.canSave)
        let expired = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-08T23:59:59+07:00"))
        #expect(expired.readOnly == .expired)
        let unknown = await model(attendanceDto(students, canEdit: false))
        #expect(unknown.readOnly == .expired)
    }

    @Test func reopenWithReadOnlyBatchAutoResendsWhenServerAllowsEdit() async {
        await outbox.enqueue(makeBatch("kr", state: .failed, errorCode: readOnlyPlanLimit))
        service.setSync { _, req in FakeService.ok(req) }
        let m = await model()
        #expect(service.syncCalls.count == 1)
        #expect(service.syncCalls.first?.key != "kr")
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func reopenWithReadOnlyBatchWhileStillReadOnlyDoesNotSendAndUpgradeSaysComingSoon() async {
        await outbox.enqueue(makeBatch("kr", state: .failed, errorCode: readOnlyPlanLimit))
        let m = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00"))
        #expect(service.syncCalls.isEmpty)
        #expect(m.readOnly == .planLimit)
        #expect(m.failedCode == readOnlyPlanLimit)
        m.upgrade()
        #expect(m.error == SaveError(code: AttendanceLocalError.comingSoon, retry: false))
    }

    @Test func discardKeptRemovesOnlyThisSessionsFailedBatchesOfOwnerAndReloads() async {
        await outbox.enqueue(makeBatch("kr", state: .failed, errorCode: readOnlyPlanLimit))
        await outbox.enqueue(makeBatch("kr2", state: .failed, errorCode: readOnlyPlanLimit))
        await outbox.enqueue(makeBatch("other", session: "sess-2", state: .failed, errorCode: readOnlyPlanLimit))
        await outbox.enqueue(makeBatch("foreign", owner: OutboxOwner(userId: "u2", tenantId: "t1"), state: .failed, errorCode: readOnlyPlanLimit))
        let m = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00"))
        #expect(m.failedCode == readOnlyPlanLimit)
        await m.discardFailed()
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["other", "foreign"])
        #expect(m.failedCode == nil)
        #expect(m.error == nil)
        #expect(m.readOnly == .planLimit)
        #expect(!m.saving)
        #expect(service.syncCalls.isEmpty)
        #expect(!m.done)
    }

    @Test func discardKeptFailureKeepsBatchAndReports() async {
        await outbox.enqueue(makeBatch("kr", state: .failed, errorCode: readOnlyPlanLimit))
        let m = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00"))
        await outbox.setFailRemove(true)
        await m.discardFailed()
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["kr"])
        #expect(m.error == SaveError(code: AttendanceLocalError.discardFailed, retry: false))
        #expect(m.failedCode == readOnlyPlanLimit)
        #expect(!m.saving)
    }

    @Test func discardFailedFromAttendanceWaitsForReadOnlyRetryToSettle() async throws {
        await outbox.enqueue(makeBatch("old", state: .failed, errorCode: readOnlyPlanLimit))
        let engine = makeEngine(service, outbox, roster)
        let m = await model(attendanceDto(students, canEdit: false), engine: engine)
        let gate = Gate()
        service.setSync { _, req in
            await gate.wait()
            return FakeService.ok(req, results: FakeService.each(req, "rejected", code: readOnlyPlanLimit))
        }
        async let retry = engine.resumeReadOnly()
        await gate.arrived(1)
        let discard = Task { await m.discardFailed() }
        try await Task.sleep(for: .milliseconds(50))
        await gate.open()
        _ = try await retry
        await discard.value
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func staleResultAppliesServerValueStaysAndNotifies() async {
        let m = await model()
        m.select("s2", .unexcused)
        service.setSync { _, req in
            FakeService.ok(req, results: req.mutations.map {
                $0.studentId == "s2"
                    ? MutationResultDTO(clientMutationId: $0.clientMutationId, studentId: $0.studentId, result: "stale", current: CurrentDTO(status: "late", note: "Đến muộn"))
                    : MutationResultDTO(clientMutationId: $0.clientMutationId, studentId: $0.studentId, result: "applied")
            })
        }
        await m.save()
        #expect(m.rows.first { $0.studentId == "s2" }?.status == .late)
        #expect(box.notices == [.stale])
        #expect(!m.done)
        #expect(m.editMode)
        #expect(!m.dirty)
    }

    @Test func networkLossWhileSavingStaysInOutboxAndClosesWithLocalNotice() async {
        let m = await model()
        m.select("s2", .unexcused)
        service.setSync { _, _ in throw APIError(URLError(.notConnectedToInternet)) }
        await m.save()
        let batch = await outbox.snapshot().single
        #expect(batch?.sessionId == "sess-1")
        #expect(batch?.markSessionTaught == true)
        #expect(batch?.mutations.map(\.status) == ["present", "unexcused", "present"])
        #expect(batch?.state == .pending)
        #expect(box.notices.count == 1 && savedLocalKeys == [batch?.idempotencyKey])
        #expect(box.enqueued == 1)
        #expect(m.done)
    }

    @Test func whileOfflineSavesLocallyWithoutCallingApi() async {
        net.set(false)
        let m = await model()
        #expect(m.offline)
        #expect(m.label == .saveLocal)
        await m.save()
        #expect(service.syncCalls.isEmpty)
        let stored = await outbox.snapshot().single
        #expect(stored?.idempotencyKey == "id-1")
        #expect(Set(stored?.mutations.map(\.clientMutationId) ?? []) == ["id-2", "id-3", "id-4"])
        #expect(box.notices.count == 1 && savedLocalKeys == ["id-1"])
    }

    @Test func backWithChangesAsksThenStayOrDiscard() async {
        let m = await model()
        #expect(m.canLeaveFreely)
        m.select("s1", .late)
        #expect(!m.canLeaveFreely)
        m.askDiscard()
        #expect(m.confirmDiscard)
        m.stay()
        #expect(!m.confirmDiscard && !m.done)
        m.askDiscard()
        await m.discard()
        #expect(m.done)
        #expect(service.syncCalls.isEmpty)
    }

    @Test func expiredOrCancelledSessionIsReadOnly() async {
        let expired = await model(attendanceDto(students, status: "taught", canEdit: false))
        #expect(expired.readOnly == .expired)
        expired.toggle("s1")
        #expect(expired.expandedId == nil)
        #expect(!expired.canSave)
        let cancelled = await model(attendanceDto(students, status: "cancelled", canEdit: false))
        #expect(cancelled.readOnly == .cancelled)
    }

    /// App không tự tính 7 ngày: so thời điểm với `editableUntil` của server (giờ tenant, +07:00 = 16:59:59Z).
    /// Máy ở UTC lúc 17:30Z vẫn thấy là ngày 9 nhưng đã quá hạn.
    @Test func editWindowComparesServerEditableUntilInstantNotDeviceDay() async throws {
        _ = await model(attendanceDto(students, editableUntil: "2026-11-09T23:59:59+07:00")) // lưu bản chụp
        func open(at iso: String) async throws -> AttendanceModel {
            box.clock = try #require(ISO8601DateFormatter().date(from: iso))
            let m = await model(load: false)
            service.setGet { throw APIError(kind: .offline) }
            await m.load()
            return m
        }
        #expect(try await open(at: "2026-11-09T16:59:59Z").readOnly == nil)
        #expect(try await open(at: "2026-11-09T17:30:00Z").readOnly == .expired)
    }

    @Test func offlineLoadUsesSnapshotOrFails() async {
        _ = await model() // lần mở có mạng lưu bản chụp
        #expect(await roster.map["sess-1"] != nil)
        service.setGet { throw APIError(kind: .offline) }
        let m = await model(load: false)
        service.setGet { throw APIError(kind: .offline) }
        await m.load()
        #expect(m.rows.count == 3)
        #expect(!m.loadFailed)

        await roster.clear()
        let none = await model(load: false)
        service.setGet { throw APIError(kind: .offline) }
        await none.load()
        #expect(none.loadFailed)
    }

    @Test func snapshotWithRecordedStatusesOpensInEditMode() async {
        _ = await model(attendanceDto([item("s1", "An", "late")], status: "planned"))
        service.setGet { throw APIError(kind: .offline) }
        let m = await model(load: false)
        service.setGet { throw APIError(kind: .offline) }
        await m.load()
        #expect(m.editMode)
    }

    @Test func pendingBatchIsOverlaidAsAlreadySavedSoOnlyNewChangesAreSent() async {
        await outbox.enqueue(makeBatch("k"))
        let m = await model()
        let s1 = m.rows.first { $0.studentId == "s1" }
        #expect(s1?.status == .unexcused)
        #expect(s1?.original == .unexcused)
        #expect(m.editMode)
        #expect(!m.dirty) // không hiện hộp thoại bỏ thay đổi

        m.select("s2", .late)
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        #expect(service.syncCalls.last?.body.mutations.map(\.studentId) == ["s2"])
    }

    @Test func failedBatchShowsBannerCodeAndKeepsServerValueAsOriginal() async {
        var failed = makeBatch("k")
        failed.state = .failed
        failed.errorCode = "VALIDATION_ERROR"
        await outbox.enqueue(failed)
        let m = await model()
        #expect(m.failedCode == "VALIDATION_ERROR")
        let s1 = m.rows.first { $0.studentId == "s1" }
        #expect(s1?.status == .unexcused)
        #expect(s1?.original == nil)
    }

    // MARK: Vòng sửa review

    @Test func unknownOwnerFailsClosedAndNeverTouchesOutboxOrApi() async {
        let m = await model(owner: nil)
        #expect(m.rows.count == 3) // vẫn xem được danh sách
        await m.save()
        #expect(m.error == SaveError(code: AttendanceLocalError.ownerMissing, retry: true))
        #expect(!m.done)
        #expect(service.syncCalls.isEmpty)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func engineWithoutOwnerRefusesToWriteEvenIfModelHasOne() async {
        let engineOwner: OutboxOwner? = nil
        let m = AttendanceModel(
            sessionId: "sess-1", service: service, outbox: outbox, roster: roster, device: FixedDevice(),
            engine: makeEngine(service, outbox, roster, owner: engineOwner), connectivity: net, ownerProvider: { testOwner },
            notify: { _ in }, onEnqueued: {}, now: { Date(timeIntervalSince1970: 1_794_221_100) }, timeZone: vn,
            newId: { UUID().uuidString }
        )
        service.setGet { attendanceDto(students) }
        await m.load()
        await m.save()
        #expect(m.error?.code == AttendanceLocalError.ownerMissing)
        #expect(!m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func noResultForOwnBatchFallsBackToReadingOutboxAndStaysLocal() async {
        // Lô chờ cũ của buổi lỗi 5xx chặn buổi này: lô mới không được gửi, nhưng đang nằm trong outbox → lưu trên máy.
        await outbox.enqueue(makeBatch("old"))
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        let m = await model()
        m.select("s2", .late)
        await m.save()
        #expect(box.notices.count == 1 && savedLocalKeys.count == 1)
        #expect(m.done)
        #expect(await outbox.snapshot().count == 2)
    }

    @Test func unreadableOutboxAfterNoResultIsAnErrorNotLocalSave() async {
        let m = await model()
        m.select("s2", .late)
        await outbox.setFailAll(true)
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        await m.save()
        #expect(!m.done)
        #expect(m.error != nil)
        #expect(box.notices.isEmpty)
    }

    @Test func discardRemovesEnqueuedAndSupersededBatchesInsideEngineLock() async {
        let m = await model()
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        await m.save() // lô 1 nằm lại outbox
        m.select("s1", .late) // lô 1 bị thay
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        await m.save() // lô 2
        #expect(await outbox.snapshot().count == 1)
        await m.discard()
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func discardFailureStaysAndReportsInsteadOfClosing() async {
        let m = await model()
        service.setSync { _, _ in throw httpError(500, "INTERNAL_ERROR") }
        await m.save()
        await outbox.setFailRemove(true)
        await m.discard()
        #expect(!m.done)
        #expect(m.error == SaveError(code: AttendanceLocalError.discardFailed, retry: false))
        #expect(!m.saving)
        #expect(await outbox.snapshot().count == 1)

        await outbox.setFailRemove(false)
        await m.discard()
        #expect(m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func cannotLeaveOrDiscardWhileSaving() async {
        let m = await model()
        let gate = AsyncGate()
        service.setSync { _, req in
            await gate.wait()
            return FakeService.ok(req)
        }
        let task = Task { await m.save() }
        while !m.saving { await Task.yield() }
        #expect(!m.canLeaveFreely)
        m.askDiscard()
        #expect(!m.confirmDiscard)
        await m.discard()
        #expect(!m.done)
        await gate.open()
        await task.value
        #expect(m.done)
    }

    @Test func elementRejectedWithOtherCodeFinishesBatchAndNamesTheStudent() async {
        let m = await model()
        service.setSync { _, req in
            FakeService.ok(req, results: req.mutations.map {
                MutationResultDTO(clientMutationId: $0.clientMutationId, studentId: $0.studentId,
                                  result: $0.studentId == "s2" ? "rejected" : "applied", errorCode: $0.studentId == "s2" ? "NOT_FOUND" : nil)
            })
        }
        await m.save()
        // Phải đọc tên em không ghi được rồi mới rời màn.
        #expect(m.followUp == AttendanceFollowUp(sessionId: "sess-1", sessionDate: "2026-11-09", notSaved: ["Lê Chi"]))
        #expect(!m.done)
        #expect(box.notices.isEmpty)
        await m.followUpRead()
        await m.followUpRead()
        #expect(m.done)
        #expect(box.notices == [.saved(parentsToNotify: 0)])
        #expect(await outbox.snapshot().isEmpty)
    }

    private func shifted(_ month: String?) {
        service.setSync { _, req in
            var r = FakeService.ok(req)
            r.adjustments = [AttendanceAdjustmentDTO(studentId: "s3", amount: -200_000, appliesToMonth: month)]
            return r
        }
    }

    @Test func leftStudentWithNextPeriodOnlyNotifies() async {
        let m = await model()
        shifted("2026-12")
        await m.save()
        #expect(m.done)
        guard case .saved(_, let followUp?) = box.notices.single else { Issue.record("thiếu việc cần báo"); return }
        #expect(followUp.shifts.map(\.month) == ["2026-12"])
    }

    @Test func leftStudentWithoutNextPeriodShowsDialogBeforeClosing() async {
        let m = await model()
        shifted(nil)
        await m.save()
        #expect(!m.done)
        #expect(!m.canSave)
        #expect(m.followUp?.byHand == [FeeShift(studentId: "s3", name: "Phạm Dũng", amount: -200_000)])
        await m.followUpRead()
        #expect(m.done)
    }

    private func newStore() -> FollowUpStore { FollowUpStore(MemoryFollowUps()) { testOwner } }

    /// Hộp T04 và thẻ Hôm nay dùng chung một việc đã lưu.
    @Test func unreadDialogKeepsCardAndReadingItRemovesCard() async {
        let store = newStore()
        let m = await model(store: store)
        shifted(nil)
        await m.save()
        #expect(await store.items() == [m.followUp].compactMap { $0 })
        #expect(m.followUp != nil)
        await m.followUpRead()
        #expect(await store.items().isEmpty)
        #expect(m.done)
    }

    @Test func editThatCancelsUnreadCardShowsNoDialogAndBriefNoticeLeavesNoCard() async throws {
        let store = newStore()
        _ = try await store.add(testOwner, key: "k0", AttendanceFollowUp(
            sessionId: "sess-1", sessionDate: "2026-11-09", shifts: [FeeShift(studentId: "s3", name: "Phạm Dũng", amount: 200_000)]
        ))
        let m = await model(store: store)
        shifted(nil)
        await m.save()
        #expect(m.followUp == nil)
        #expect(m.done)
        #expect(await store.items().isEmpty)
        let again = await model(store: store)
        shifted("2026-12")
        await again.save()
        #expect(again.done)
        #expect(await store.items().isEmpty)
    }

    @Test func snapshotDroppedWhileOpenIsRestoredOnOfflineSave() async throws {
        let m = await model()
        await roster.clear()
        net.set(false)
        await m.save()
        let pending = OutboxPendingAttendance(outbox: outbox, roster: roster, engine: makeEngine(service, outbox, roster)) { testOwner }
        #expect(try await pending.of("s1").map(\.className) == ["Toán 9A"])
    }

    @Test func offlineBatchStillProducesNamedWarningsAfterRosterIsPurged() async throws {
        let store = newStore()
        let m = await model(store: store)
        net.set(false)
        await m.save()
        let batch = try #require(await outbox.snapshot().single)
        #expect(batch.context?.names == ["s1": "Nguyễn An", "s2": "Lê Chi", "s3": "Phạm Dũng"])
        await roster.clear()
        let engine = makeEngine(service, outbox, roster, store: store)
        let pending = OutboxPendingAttendance(outbox: outbox, roster: roster, engine: engine) { testOwner }
        #expect(try await pending.of("s1") == [WaitingSession(sessionId: "sess-1", className: "Toán 9A", date: "2026-11-09")])
        service.setSync { _, req in
            var response = FakeService.ok(req, results: req.mutations.map {
                MutationResultDTO(clientMutationId: $0.clientMutationId, studentId: $0.studentId,
                                  result: $0.studentId == "s2" ? "rejected" : "applied", errorCode: $0.studentId == "s2" ? "NOT_FOUND" : nil)
            })
            response.adjustments = [AttendanceAdjustmentDTO(studentId: "s1", amount: -200_000)]
            return response
        }
        let report = try await engine.flush()
        #expect(report.result == .done)
        #expect(await outbox.snapshot().isEmpty)
        let card = try #require(await store.items().single)
        #expect(card.sessionDate == "2026-11-09" && card.notSaved == ["Lê Chi"])
        #expect(card.byHand == [FeeShift(studentId: "s1", name: "Nguyễn An", amount: -200_000)])
    }

    @Test func offlineEnqueueWithoutOwnerReportsOwnerMissingNotGenericError() async {
        net.set(false)
        let m = AttendanceModel(
            sessionId: "sess-1", service: service, outbox: outbox, roster: roster, device: FixedDevice(),
            engine: makeEngine(service, outbox, roster, owner: nil), connectivity: net, ownerProvider: { testOwner },
            notify: { _ in }, onEnqueued: {}, now: { Date(timeIntervalSince1970: 1_794_221_100) }, timeZone: vn, newId: { UUID().uuidString }
        )
        service.setGet { attendanceDto(students) }
        await m.load()
        await m.save()
        #expect(m.error == SaveError(code: AttendanceLocalError.ownerMissing, retry: true))
        #expect(!m.done)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func cancelledSaveIsNotReportedAsSavedLocally() async {
        let m = await model()
        service.setSync { _, _ in throw CancellationError() }
        await m.save()
        #expect(box.notices.isEmpty)
        #expect(!m.done)
        #expect(!m.saving)
    }

    @Test func unreadableOutboxOnLoadBlocksSaving() async {
        await outbox.setFailAll(true)
        let m = await model()
        #expect(m.loadFailed)
        #expect(!m.canSave)
    }

    @Test func snapshotPastEditableUntilOpensReadOnly() async {
        var dto = attendanceDto(students, status: "taught")
        dto = SessionAttendanceDTO(sessionId: dto.sessionId, classId: dto.classId, className: dto.className, sessionDate: dto.sessionDate,
                                   startsAt: dto.startsAt, sessionStatus: dto.sessionStatus, canEdit: true,
                                   editableUntil: "2026-11-09T00:00:00Z", items: dto.items) // đã qua so với giờ giả 10:45Z
        _ = await model(dto)
        service.setGet { throw APIError(kind: .offline) }
        let m = await model(load: false)
        service.setGet { throw APIError(kind: .offline) }
        await m.load()
        #expect(m.readOnly == .expired)
        #expect(!m.canSave)
    }

    /// Buổi ngày 09/11 đã tải lúc `savedAt`, server trả `canEdit = false`; mở khi mất mạng lúc `at`.
    private func openSaved(_ savedAt: String?, at: String, status: String = "planned") async throws -> AttendanceModel {
        var dto = attendanceDto(students, status: status, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00")
        dto.serverTime = savedAt
        await roster.put(dto, owner: testOwner)
        box.clock = try #require(ISO8601DateFormatter().date(from: at))
        let m = await model(load: false)
        service.setGet { throw APIError(kind: .offline) }
        await m.load()
        return m
    }

    @Test func d1_28DanhSachTaiTruocNgayHocThiDenNgaySuaDuocTinhTheoNgayTenant() async throws {
        let before = "2026-11-08T20:00:00+07:00"
        let open = try await openSaved(before, at: "2026-11-08T17:00:00Z") // 00:00 ngày 09 giờ tenant
        #expect(open.readOnly == nil && open.canSave)
        #expect(try await openSaved(before, at: "2026-11-16T16:59:59Z").readOnly == nil)
        #expect(try await openSaved(before, at: "2026-11-08T16:59:59Z").readOnly == .notYet)
        #expect(try await openSaved(before, at: "2026-11-16T17:00:00Z").readOnly == .expired)
        #expect(try await openSaved(before, at: "2026-11-09T10:00:00Z", status: "cancelled").readOnly == .cancelled)
        // Bản chụp của bản app cũ chưa có giờ server.
        #expect(try await openSaved(nil, at: "2026-11-09T10:00:00Z").readOnly == nil)
    }

    @Test func matMangMoBuoiConLoChoNangCapThiVanChiXem() async throws {
        await outbox.enqueue(makeBatch("kr", state: .failed, errorCode: readOnlyPlanLimit))
        let m = try await openSaved("2026-11-08T20:00:00+07:00", at: "2026-11-09T10:00:00Z")
        #expect(m.readOnly == .planLimit)
        #expect(m.failedCode == readOnlyPlanLimit)
        #expect(!m.canSave)
        #expect(await outbox.snapshot().map(\.idempotencyKey) == ["kr"])
    }

    @Test func lucLuuDaTrongHanMaServerKhongChoSuaThiVanKhoaViGoi() async throws {
        #expect(try await openSaved("2026-11-09T00:00:00+07:00", at: "2026-11-10T10:00:00Z").readOnly == .planLimit)
    }

    @Test func coMangMoBuoiChuaToiNgayThiKhongMoiNangCap() async throws {
        box.clock = try #require(ISO8601DateFormatter().date(from: "2026-11-08T10:00:00Z"))
        let m = await model(attendanceDto(students, canEdit: false, editableUntil: "2026-11-16T23:59:59+07:00"))
        #expect(m.readOnly == .notYet)
    }

    /// Server im lặng: `OfflineServer` treo ở cổng, chỉ chờ `cacheWait`.
    @Test func serverLoiHoacImLangThiMoBangBanChupBiTuChoiThiKhong() async {
        _ = await model()
        func open(_ service: any AttendanceService) async -> AttendanceModel {
            let clock = box.clock
            let m = AttendanceModel(
                sessionId: "sess-1", service: service, outbox: outbox, roster: roster, device: FixedDevice(),
                engine: makeEngine(self.service, outbox, roster), connectivity: net, ownerProvider: { testOwner },
                notify: { _ in }, onEnqueued: {}, now: { clock }, timeZone: vn, cacheWait: .milliseconds(100)
            )
            await m.load()
            return m
        }
        for error in [httpError(500, "INTERNAL_ERROR"), APIError(kind: .timeout)] {
            service.setGet { throw error }
            let m = await open(service)
            #expect(m.rows.count == 3 && !m.loadFailed)
        }
        let (silent, gate) = (OfflineServer(), AsyncGate())
        await silent.setGate(gate)
        #expect(await open(silent).rows.count == 3)
        await gate.open()
        for error in [httpError(404, "NOT_FOUND"), httpError(401, "UNAUTHENTICATED"), httpError(403, "FORBIDDEN")] {
            service.setGet { throw error }
            #expect(await open(service).loadFailed)
        }
    }

    // MARK: Ghi chú từng học sinh (#18, Figma A28)

    private func noteBatch(_ key: String, _ note: String?, state: OutboxState) -> OutboxBatch {
        let b = makeBatch(key, state: state, errorCode: state == .failed ? "FORBIDDEN" : nil)
        return OutboxBatch(
            idempotencyKey: b.idempotencyKey, sessionId: b.sessionId, owner: b.owner, deviceId: b.deviceId, deviceTime: b.deviceTime,
            mutations: b.mutations.map { OutboxMutation(clientMutationId: $0.clientMutationId, studentId: $0.studentId, status: $0.status, note: note, clientUpdatedAt: $0.clientUpdatedAt) },
            markSessionTaught: b.markSessionTaught, createdAt: b.createdAt, attempts: b.attempts, state: b.state, errorCode: b.errorCode
        )
    }

    @Test func noteOnlyChangeInEditModeIsDirtyAndSendsOneTrimmedMutation() async {
        let m = await model(attendanceDto([item("s1", "An", "present"), item("s2", "Chi", "late", note: "Muộn 5 phút")], status: "taught"))
        #expect(!m.dirty)
        m.editNote("s2", "  Muộn 15 phút  ")
        #expect(m.dirty)
        #expect(m.canSave)
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        let muts = service.syncCalls.single?.body.mutations ?? []
        #expect(muts.count == 1)
        #expect(muts.first?.studentId == "s2")
        #expect(muts.first?.status == "late")
        #expect(muts.first?.note == "Muộn 15 phút")
    }

    @Test func whitespaceOnlyChangeIsNotDirtyAndBlankNoteSendsNil() async {
        let m = await model(attendanceDto([item("s1", "An", "present", note: "Ốm")], status: "taught"))
        m.editNote("s1", " Ốm ")
        #expect(!m.dirty)
        m.editNote("s1", "   ")
        #expect(m.dirty)
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        let muts = service.syncCalls.single?.body.mutations ?? []
        #expect(muts.count == 1)
        #expect(muts.first?.note == nil)
    }

    @Test func noteIsCappedAt500() async {
        let m = await model()
        m.editNote("s1", String(repeating: "a", count: noteMax + 20))
        #expect(m.rows.first?.note?.count == noteMax)
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        #expect(service.syncCalls.single?.body.mutations.first { $0.studentId == "s1" }?.note?.count == noteMax)
    }

    @Test func typingNoteAfterSelectDoesNotCollapseRow() async {
        let m = await model(manualCollapse: true)
        m.toggle("s1")
        m.select("s1", .late)
        while box.wake.isEmpty { await Task.yield() }
        m.editNote("s1", "Đến muộn")
        box.wake.removeFirst().resume()
        for _ in 0..<20 { await Task.yield() }
        #expect(m.expandedId == "s1")
    }

    @Test func readOnlySessionIgnoresNoteEdits() async {
        let m = await model(attendanceDto(students, status: "cancelled"))
        m.editNote("s1", "x")
        #expect(m.rows.first?.note == nil)
        #expect(!m.dirty)
    }

    @Test func changingNoteAfterErrorBuildsNewBatchWithNote() async {
        let m = await model()
        let fail = FailSwitch()
        service.setSync { _, req in
            if fail.on { throw httpError(500, "INTERNAL_ERROR") }
            return FakeService.ok(req)
        }
        await m.save()
        m.editNote("s1", "Ốm")
        fail.on = false
        await m.save()
        let calls = service.syncCalls
        #expect(calls.count == 2 && calls[0].key != calls[1].key)
        #expect(calls.last?.body.mutations.first { $0.studentId == "s1" }?.note == "Ốm")
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func offlineSaveKeepsNoteInOutbox() async {
        net.set(false)
        let m = await model()
        m.editNote("s2", "Quên vở")
        await m.save()
        #expect(await outbox.snapshot().single?.mutations.first { $0.studentId == "s2" }?.note == "Quên vở")
    }

    @Test func pendingBatchWithNoteIsShownAsSavedAndNotDirty() async {
        await outbox.enqueue(noteBatch("k", "Đến muộn", state: .pending))
        let m = await model()
        let row = m.rows.first { $0.studentId == "s1" }
        #expect(row?.note == "Đến muộn")
        #expect(row?.originalNote == "Đến muộn")
        #expect(!m.dirty)
    }

    @Test func failedBatchWithNoteKeepsServerOriginalAndResendSendsNote() async {
        await outbox.enqueue(noteBatch("kf", "Đến muộn", state: .failed))
        let m = await model(attendanceDto([item("s1", "An", note: "cũ"), item("s2", "Chi")]))
        let row = m.rows.first { $0.studentId == "s1" }
        #expect(row?.note == "Đến muộn")
        #expect(row?.originalNote == "cũ")
        #expect(row?.changed == true)
        service.setSync { _, req in FakeService.ok(req) }
        await m.resend()
        #expect(service.syncCalls.single?.body.mutations.single?.note == "Đến muộn")
    }
}

final class FailSwitch: @unchecked Sendable {
    private let lock = NSLock()
    private var value = true
    var on: Bool {
        get { lock.withLock { value } }
        set { lock.withLock { value = newValue } }
    }
}

extension AttendanceModelTests {
    @Test func onlineConfirmedSaveHasNoUndo() async {
        let m = await model()
        service.setSync { _, req in FakeService.ok(req) }
        await m.save()
        #expect(savedLocalKeys.isEmpty)
        #expect(await outbox.snapshot().isEmpty)
    }

    @Test func timeoutStaysLocalWithoutUndo() async {
        let m = await model()
        service.setSync { _, _ in throw APIError(kind: .timeout) }
        await m.save()
        #expect(box.notices == [.savedLocal(sessionId: "sess-1", undoKey: nil)])
        #expect(await outbox.snapshot().count == 1)
    }

    /// Lưu ngoại tuyến: Chi "Vắng KP", ghi chú cho Dũng; trả khóa "Hoàn tác" của toast.
    private func saveOfflineForUndo() async throws -> String {
        net.set(false)
        let first = await model()
        first.select("s2", .unexcused)
        first.toggle("s3")
        first.editNote("s3", "Đi muộn 10 phút")
        await first.save()
        return try #require(savedLocalKeys.single)
    }

    @Test func undoReopensThenRemovesBatchAfterLoadAndRestoresDirtyValues() async throws {
        let key = try await saveOfflineForUndo()
        #expect(await outbox.snapshot().count == 1)

        let m = await model(undoKey: key)
        #expect(await outbox.snapshot().isEmpty)
        #expect(m.rows.map(\.status) == [.present, .unexcused, .present])
        #expect(m.rows.first { $0.studentId == "s3" }?.note == "Đi muộn 10 phút")
        #expect(m.dirty)
        #expect(!m.editMode)
        #expect(m.canSave)
        #expect(m.error == nil)

        await m.save()
        let again = try #require(await outbox.snapshot().single)
        #expect(again.idempotencyKey != key)
        // Lần đầu (buổi chưa dạy): lại gửi mọi học sinh.
        #expect(again.mutations.map(\.status) == ["present", "unexcused", "present"])
        #expect(again.mutations.first { $0.studentId == "s3" }?.note == "Đi muộn 10 phút")
    }

    @Test func undoWithFailedLoadKeepsBatchQueued() async throws {
        let key = try await saveOfflineForUndo()
        service.setGet { throw httpError(403, "FORBIDDEN") }
        let m = AttendanceModel(
            sessionId: "sess-1", service: service, outbox: outbox, roster: roster, device: FixedDevice(),
            engine: makeEngine(service, outbox, roster), connectivity: net, ownerProvider: { testOwner },
            notify: { _ in }, onEnqueued: {}, timeZone: vn, undoKey: key
        )
        await m.load()
        #expect(m.loadFailed)
        #expect(await outbox.snapshot().single?.idempotencyKey == key)
    }

    @Test func undoAfterBatchWasSentShowsServerStateAndMessage() async throws {
        let key = try await saveOfflineForUndo()
        service.setSync { _, req in FakeService.ok(req) }
        _ = try await makeEngine(service, outbox, roster).flush()
        let m = await model(undoKey: key)
        #expect(m.error?.code == AttendanceLocalError.undoSent)
        #expect(!m.dirty)
    }

    @Test func undoEditOfTaughtSessionResavesOnlyChangedStudents() async throws {
        let dto = attendanceDto([item("s1", "An", "present"), item("s2", "Chi", "present")], status: "taught")
        await outbox.enqueue(OutboxBatch(
            idempotencyKey: "k-edit", sessionId: "sess-1", owner: testOwner, deviceId: "device-1", deviceTime: "2026-11-09T17:40:00.000+07:00",
            mutations: [OutboxMutation(clientMutationId: "m1", studentId: "s2", status: "late", note: "Kẹt xe", clientUpdatedAt: "2026-11-09T17:40:00.000+07:00")],
            markSessionTaught: true, createdAt: 1
        ))
        net.set(false)
        let m = await model(dto, undoKey: "k-edit")
        #expect(m.editMode)
        #expect(m.dirty)
        await m.save()
        let mutation = try #require(await outbox.snapshot().single?.mutations.single)
        #expect(mutation.studentId == "s2" && mutation.status == "late" && mutation.note == "Kẹt xe")
        #expect(mutation.clientMutationId != "m1")
    }
}
