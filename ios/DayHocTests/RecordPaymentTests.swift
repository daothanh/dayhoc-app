import Foundation
import os
import Testing
@testable import DayHoc

private let day = "2026-12-07"
private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
private let inProgress = serverRefused("IDEMPOTENCY_IN_PROGRESS")

private func with<T>(_ v: T, _ change: (inout T) -> Void) -> T {
    var v = v
    change(&v)
    return v
}

/// T11a và dấu "chưa rõ kết quả": luật. Cùng ca với `RecordPaymentRulesTest` bên Android.
struct RecordPaymentRulesTests {
    private let inv = debtInvoice("i1", remaining: 1_200_000, total: 1_200_000)
    private var alone: StudentDebtDTO { makeDebt(net: 1_200_000, invoices: [inv]) }

    private func part(_ typed: String, _ i: DebtInvoiceDTO? = nil) -> RecordForm { RecordForm(invoice: i ?? inv, paidOn: day, full: false, typed: typed) }

    @Test func onlyIssuedInvoicesWithDebtCanBeRecorded() {
        for s in ["issued", "partially_paid"] { #expect(canRecord(debtInvoice("i", s))) }
        for s in ["pending_confirmation", "paid", "void", "draft", "lạ"] { #expect(!canRecord(debtInvoice("i", s))) }
        #expect(!canRecord(debtInvoice("i", remaining: 0)))
    }

    @Test func noteUnderTheAmount() {
        let full = RecordForm(invoice: inv, paidOn: day)
        #expect(amountNote(full, alone) == .full)
        #expect(full.amount == 1_200_000)
        #expect(amountNote(part(""), alone) == nil)
        #expect(amountNote(with(part("")) { $0.missing = true }, alone) == .required)
        #expect(amountNote(part("500000"), alone) == .short(missing: 700_000))
        #expect(amountNote(part("1200000"), alone) == .exact)
        #expect(amountNote(part("1500000"), alone) == .over(excess: 300_000))
        #expect(amountNote(part("100000000001"), alone) == .tooLarge)
        #expect(amountNote(part("100000000000"), alone) == .over(excess: paymentAmountMax - 1_200_000))
        #expect(amountNote(with(part("500000")) { $0.rejected = [.amount] }, alone) == .invalid)
    }

    @Test func overpayingIsBlockedWhenCarriedOrOtherInvoiceIsOpen() {
        let other = with(alone) { $0.invoiceOutstandingAmount = 1_200_001 } // hóa đơn kia ngoài 24 hóa đơn trả về
        #expect(amountNote(part("1200001"), other) == .otherOpen)
        #expect(amountNote(part("1200000"), other) == .exact)
        #expect(amountNote(part("1200001", with(inv) { $0.carriedAmount = 1 }), other) == .carriedMax(1_200_000))
        for note in [AmountNote.otherOpen, .carriedMax(1), .tooLarge, .required, .invalid] { #expect(note.blocks) }
        for note in [AmountNote.over(excess: 1), .short(missing: 1), .full, .exact] { #expect(!note.blocks) }
    }

    @Test func atMostOneBannerAndChangedDebtMergesWithExcess() {
        #expect(recordBanner(part("500000"), alone) == nil)
        #expect(recordBanner(part("1500000"), alone) == .over(excess: 300_000))
        let less = debtInvoice("i1", remaining: 700_000, total: 1_200_000)
        let now = makeDebt(net: 700_000, invoices: [less])
        #expect(recordBanner(rebase(part("500000"), less), now) == .changed(from: 1_200_000, to: 700_000, excess: nil))
        #expect(recordBanner(rebase(part("1000000"), less), now) == .changed(from: 1_200_000, to: 700_000, excess: 300_000))
        #expect(rebase(RecordForm(invoice: inv, paidOn: day), less).amount == 700_000)
        #expect(rebase(part("1000000"), less).typed == "1000000")
        // Tải lại do bị từ chối mà số không đổi: vẫn nói là chưa ghi.
        #expect(recordBanner(rebase(with(part("5")) { $0.reload = .loading }, inv), alone) == .changed(from: nil, to: 1_200_000, excess: nil))
        #expect(recordBanner(with(part("5")) { $0.reload = .failed }, alone) == .reloadFailed)
        #expect(recordBanner(rebase(part("5"), inv), alone) == nil)
    }

    @Test func firstPayDayFollowsTenantTimeZone() {
        #expect(firstPayDay(with(inv) { $0.issuedAt = "2026-11-30T18:00:00Z" }, vn) == "2026-12-01")
        #expect(firstPayDay(inv, vn) == nil)
        #expect(firstPayDay(with(inv) { $0.issuedAt = "hỏng" }, vn) == nil)
    }

    @Test func bodyCarriesVisibleDebtAndDropsBlankNote() throws {
        let json = try encodeBody(recordRequest(with(part("500000")) { $0.note = "  " }))
        let object = try #require(try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: AnyHashable])
        #expect(object == ["amount": 500_000, "method": "bank_transfer", "paidOn": "2026-12-07", "expectedRemainingAmount": 1_200_000])
        #expect(noteTooLong(String(repeating: "a", count: 301)))
        #expect(!noteTooLong(" " + String(repeating: "a", count: 300) + " "))
    }

    @Test func only4xxWithACodeIsAFinalAnswer() {
        let noCode = [403, 409].map { APIError(status: $0, body: Data("<html>".utf8), retryAfterHeader: nil) }
        let unknown = [
            APIError(kind: .offline), APIError(kind: .timeout), APIError(kind: .invalidResponse), serverRefused("INTERNAL", 500), serverRefused("", 403),
            APIError(status: 302, body: Data(), retryAfterHeader: nil), inProgress,
        ]
        for e in unknown + noCode { #expect(recordRejection(e) == nil, "\(e)") }
        #expect(recordRejection(serverRefused("CONFLICT_STALE", details: #"{"reason":"remaining_changed"}"#)) == .stale)
        #expect(recordRejection(serverRefused("CONFLICT_STALE")) == .stale)
        #expect(recordRejection(serverRefused("CONFLICT_STALE", details: #"{"reason":"claim_pending"}"#)) == .blocked(.claimPending))
        for (status, why) in [("paid", RecordBlock.paid), ("void", .void), ("partially_paid", .carried), ("issued", .carried), ("lạ", nil)] as [(String, RecordBlock?)] {
            #expect(recordRejection(serverRefused("INVOICE_NOT_PAYABLE", details: #"{"status":"\#(status)"}"#)) == .blocked(why))
        }
        #expect(recordRejection(serverRefused("NOT_FOUND", 404)) == .gone)
        #expect(recordRejection(serverRefused("VALIDATION_FAILED", 422, errors: #"{"paidOn":["sai"],"la":["sai"]}"#)) == .fields([.paidOn]))
        #expect(recordRejection(serverRefused("VALIDATION_FAILED", 422, errors: #"{"expectedRemainingAmount":["sai"]}"#)) == .failed(.generic))
        #expect(recordRejection(serverRefused("RATE_LIMITED", 429)) == .failed(.rateLimited))
        #expect(recordRejection(serverRefused("IDEMPOTENCY_KEY_REUSED", 422)) == .failed(.generic))
    }

    @Test func refusedResendHasItsOwnReason() {
        let body = recordRequest(part("500000"))
        #expect(resendProblem(APIError(kind: .offline), body) == nil)
        #expect(resendProblem(inProgress, body) == .inProgress)
        #expect(resendProblem(serverRefused("RATE_LIMITED", 429), body) == .rateLimited)
        #expect(resendProblem(serverRefused("CONFLICT_STALE", details: #"{"reason":"remaining_changed","remainingAmount":3000000000}"#), body)
            == .remainingChanged(from: 1_200_000, to: 3_000_000_000))
        #expect(resendProblem(serverRefused("CONFLICT_STALE"), body) == .remainingChanged(from: 1_200_000, to: nil))
        #expect(resendProblem(serverRefused("INVOICE_NOT_PAYABLE", details: #"{"status":"void"}"#), body) == .blocked(.void))
        #expect(resendProblem(serverRefused("NOT_FOUND", 404), body) == .gone)
        #expect(resendProblem(serverRefused("IDEMPOTENCY_KEY_REUSED", 422), body) == .other)
        #expect(!ResendProblem.inProgress.refused && !ResendProblem.rateLimited.refused)
        #expect(ResendProblem.other.refused)
    }

    @Test func fortySevenHoursFromFirstSendAndClockMovedBack() {
        #expect(canResend(createdAt: 1_000, now: 1_000))
        #expect(canResend(createdAt: 0, now: resendWindowMs - 1))
        #expect(!canResend(createdAt: 0, now: resendWindowMs))
        #expect(!canResend(createdAt: 1_000, now: 999))
    }

    @Test func oldServerInvoiceDecodesWithoutNewFields() throws {
        let json = #"{"id":"i","periodMonth":"2026-11-01","status":"issued","totalAmount":1,"paidAmount":0,"remainingAmount":1,"dueDate":"2026-12-05"}"#
        let i = try JSONDecoder().decode(DebtInvoiceDTO.self, from: Data(json.utf8))
        #expect(i.carriedAmount == 0 && i.issuedAt == nil)
    }
}

/// Cùng ca với `RecordPaymentViewModelTest` bên Android.
@MainActor
final class RecordPaymentModelTests {
    private let api = FakeReceivables()
    private let store = MemoryAttempts()
    private var now = parseInstant("2026-12-07T10:00:00+07:00")!
    private var owner: OutboxOwner? = testOwner

    init() { api.debt = makeDebt(net: 1_200_000, invoices: [debtInvoice("i1", remaining: 1_200_000, total: 1_200_000)]) }

    /// Gọi lần nữa = mở lại app: model mới, CSDL và server cũ.
    private func loaded() async -> StudentDebtModel {
        let m = debtModel(api, store, now: { self.now }, owner: { self.owner })
        await m.refresh()
        return m
    }

    private func open(_ m: StudentDebtModel, _ id: String = "i1") throws { m.askRecord(try #require(m.debt?.invoices.first { $0.id == id })) }

    private func part(_ m: StudentDebtModel, _ amount: String, _ id: String = "i1") throws {
        try open(m, id)
        m.setFull(false)
        m.setAmount(amount)
    }

    private var recorded: [Int] { api.debt.payments.map(\.amount) }
    private var keys: Set<String> { Set(api.recordCalls.map(\.key)) }

    /// Gửi 500.000 đ rồi mất phản hồi, server đã ghi hay chưa.
    private func lost(saved: Bool) async throws -> StudentDebtModel {
        let m = await loaded()
        if saved { api.loseReply = true } else { api.writeErrors.append(APIError(kind: .timeout)) }
        try part(m, "500000")
        await m.submitRecord()
        #expect(store.rows.count == 1)
        return m
    }

    @Test func fullAmountClosesSheetReportsReloadsAndLeavesNoMark() async throws {
        let m = await loaded()
        try open(m)
        #expect(m.record?.paidOn == day)
        await m.submitRecord()
        #expect(m.record == nil)
        #expect(m.notice == .paymentRecorded(1_200_000))
        #expect(m.debt?.invoices.first?.status == "paid")
        #expect(m.debt?.outstandingAmount == 0)
        #expect(store.rows.isEmpty && m.attempts.isEmpty)
    }

    @Test func partInCashWithNote() async throws {
        let m = await loaded()
        try part(m, "0500.000")
        m.setMethod(.cash)
        m.setNote(" Mẹ trả ")
        await m.submitRecord()
        let body = try JSONDecoder().decode(RecordPaymentRequest.self, from: Data(#require(api.recordCalls.first).body.utf8))
        #expect(body == RecordPaymentRequest(amount: 500_000, method: "cash", paidOn: day, note: "Mẹ trả", expectedRemainingAmount: 1_200_000))
        #expect(m.debt?.invoices.first?.remainingAmount == 700_000)
    }

    @Test func emptyAmountOrLongNoteIsNotSent() async throws {
        let m = await loaded()
        try part(m, "0")
        await m.submitRecord()
        #expect(m.record?.missing == true)
        m.setAmount("5")
        #expect(m.record?.missing == false)
        m.setNote(String(repeating: "a", count: 301))
        await m.submitRecord()
        #expect(api.recordCalls.isEmpty && store.rows.isEmpty)
    }

    @Test func dayOutsideRangeIsNotTaken() async throws {
        api.debt = makeDebt(invoices: [debtInvoice("i1", issuedAt: "2026-12-01T09:00:00+07:00")])
        let m = await loaded()
        try open(m)
        for d in ["2026-12-08", "2026-11-30"] {
            m.setPaidOn(d)
            #expect(m.record?.paidOn == day)
        }
        m.setPaidOn("2026-12-01")
        #expect(m.record?.paidOn == "2026-12-01")
    }

    @Test func blockedOverpaymentIsNotSent() async throws {
        api.debt.invoiceOutstandingAmount = 1_500_000
        let m = await loaded()
        try part(m, "1300000")
        await m.submitRecord()
        #expect(api.recordCalls.isEmpty)
        #expect(m.record != nil)
    }

    @Test func doubleTapSendsOnceAndSheetIsLockedWhileSending() async throws {
        let m = await loaded()
        try part(m, "500000")
        let gate = FeesGate()
        api.writeGate = gate
        let first = Task { await m.submitRecord() }
        await gate.reached()
        await m.submitRecord()
        m.setAmount("9")
        await m.dismissRecord()
        #expect(m.record?.typed == "500000")
        gate.release()
        await first.value
        #expect(api.recordCalls.count == 1)
        #expect(recorded == [500_000])
    }

    @Test func markIsOnDeviceBeforeSendingUnderTheRightOwner() async throws {
        let m = await loaded()
        let gate = FeesGate()
        api.writeGate = gate
        try part(m, "500000")
        let send = Task { await m.submitRecord() }
        await gate.reached()
        #expect(store.rows.map(\.owner) == [testOwner])
        #expect(store.rows.first?.mark.idempotencyKey == api.recordCalls.first?.key)
        #expect(store.rows.first?.mark.bodyJson == api.recordCalls.first?.body)
        #expect(m.record?.sending == true)
        gate.release()
        await send.value
    }

    @Test func withoutSavedMarkOrOwnerNothingIsSent() async throws {
        let m = await loaded()
        store.addError = true
        try part(m, "500000")
        await m.submitRecord()
        #expect(m.record?.error == .notSaved)
        #expect(m.record?.typed == "500000")
        store.addError = false
        owner = nil
        await m.submitRecord()
        #expect(m.record?.error == .notSaved)
        #expect(api.recordCalls.isEmpty)
    }

    @Test func unreadableMarksBlockRecordingAndRemindingUntilRetry() async throws {
        store.readError = true
        let m = await loaded()
        #expect(m.attemptsUnread)
        #expect(m.debt != nil)
        try open(m)
        m.askRemind(try #require(m.debt?.invoices.first))
        #expect(m.record == nil && m.reminding == nil)
        store.readError = false
        await m.refresh()
        #expect(!m.attemptsUnread)
        try open(m)
        #expect(m.record != nil)
    }

    /// AC31.
    @Test func lostReplyResentFromSheetLeavesOnePayment() async throws {
        let m = try await lost(saved: true)
        #expect(m.record?.sending == false)
        #expect(m.attemptFor("i1") != nil)
        await m.submitRecord()
        #expect(api.recordCalls.count == 1)
        async let a: Void = m.resend("i1")
        async let b: Void = m.resend("i1")
        _ = await (a, b)
        #expect(api.recordCalls.count == 2)
        #expect(keys.count == 1)
        #expect(api.recordCalls[0].body == api.recordCalls[1].body)
        #expect(recorded == [500_000])
        #expect(m.record == nil)
        #expect(m.notice == .paymentRecorded(500_000))
        #expect(store.rows.isEmpty && m.attempts.isEmpty)
    }

    /// AC31: tiến trình chết giữa lúc gửi (lần gửi đầu không bao giờ trả lời), server vẫn ghi.
    @Test func killedWhileSendingThenReopenedRefusesNewPaymentAndResendsOldKey() async throws {
        let first = await loaded()
        let gate = FeesGate()
        api.writeGate = gate
        try part(first, "500000")
        let dead = Task { await first.submitRecord() }
        await gate.reached()
        api.writeGate = nil
        try api.land(0)

        let m = await loaded()
        try open(m)
        #expect(m.record == nil)
        m.askRemind(try #require(m.debt?.invoices.first))
        #expect(m.reminding == nil)
        #expect(m.attemptFor("i1")?.resendable == true)
        #expect(m.attemptFor("i1")?.body.amount == 500_000)
        #expect(m.canReconcile)
        await m.resend("i1")
        #expect(keys.count == 1)
        #expect(api.recordCalls[0].body == api.recordCalls[1].body)
        #expect(recorded == [500_000])
        #expect(store.rows.isEmpty)
        gate.release()
        await dead.value
    }

    /// AC32.
    @Test func serverNeverRecordedThenResendAfterReopenGivesExactlyOne() async throws {
        _ = try await lost(saved: false)
        let m = await loaded()
        await m.resend("i1")
        #expect(recorded == [500_000])
        #expect(keys.count == 1)
        #expect(m.notice == .paymentRecorded(500_000))
        #expect(store.rows.isEmpty)
    }

    /// AC32.
    @Test func discardAfterReconcilingAllowsNewEntryWithNewKey() async throws {
        _ = try await lost(saved: false)
        let m = await loaded()
        m.askDiscard("i1")
        #expect(m.discarding != nil && store.rows.count == 1)
        m.dismissDiscard()
        await m.confirmDiscard()
        #expect(store.rows.count == 1)
        m.askDiscard("i1")
        await m.confirmDiscard()
        #expect(m.notice == .attemptDiscarded(500_000))
        #expect(store.rows.isEmpty)
        #expect(api.recordCalls.count == 1)
        try part(m, "500000")
        await m.submitRecord()
        #expect(keys.count == 2)
        #expect(recorded == [500_000])
    }

    @Test func seenOnlyRemovesTheMark() async throws {
        _ = try await lost(saved: true)
        let m = await loaded()
        await m.markSeen("i1")
        #expect(m.notice == .attemptSeen(500_000))
        #expect(store.rows.isEmpty && m.attempts.isEmpty)
        #expect(api.recordCalls.count == 1)
    }

    @Test func reconcileNeedsFreshPayments() async throws {
        let m = try await lost(saved: false)
        #expect(!m.canReconcile)
        api.fail = APIError(kind: .offline)
        await m.dismissRecord()
        #expect(!m.loading && !m.canReconcile)
        await m.markSeen("i1")
        m.askDiscard("i1")
        #expect(m.discarding == nil)
        #expect(store.rows.count == 1)
        api.fail = nil
        await m.refresh()
        #expect(m.canReconcile)
    }

    @Test func loadStartedBeforeLosingTheReplyCannotBeUsedToReconcile() async throws {
        let m = await loaded()
        let slow = FeesGate()
        api.gate = slow
        try part(m, "500000")
        let old = Task { await m.refresh() }
        await slow.reached()
        api.gate = nil
        api.loseReply = true
        await m.submitRecord()
        slow.release()
        await old.value
        #expect(!m.canReconcile && !m.loading)
    }

    @Test func failedRemovalKeepsMarkAndSaysSo() async throws {
        _ = try await lost(saved: true)
        let m = await loaded()
        store.removeError = true
        await m.markSeen("i1")
        #expect(m.notice == .storeFailed)
        #expect(m.attemptFor("i1") != nil)
    }

    /// AC33.
    @Test func after47HoursNothingIsSentButReconcilingWorks() async throws {
        let m = try await lost(saved: false)
        now += 47 * 3600
        // Màn mở từ trước nên còn hiện nút: bấm mới biết đã quá giờ.
        #expect(m.attemptFor("i1")?.resendable == true)
        await m.resend("i1")
        #expect(api.recordCalls.count == 1)
        #expect(m.attemptFor("i1")?.resendable == false)
        #expect(m.resending == nil)
        await m.dismissRecord()
        m.askDiscard("i1")
        await m.confirmDiscard()
        try open(m)
        #expect(m.record != nil)
    }

    /// AC34.
    @Test func refusedResendKeepsMarkClosesSheetAndExplains() async throws {
        let m = try await lost(saved: false)
        api.pay("i1", "may-khac", 500_000)
        await m.resend("i1")
        #expect(m.record == nil)
        #expect(m.attemptFor("i1")?.problem == .remainingChanged(from: 1_200_000, to: 700_000))
        #expect(store.rows.count == 1)
        #expect(m.canReconcile)
        try open(m)
        #expect(m.record == nil)
        // Mở lại màn thì quên lý do.
        let again = await loaded()
        #expect(again.attemptFor("i1") != nil)
        #expect(again.attemptFor("i1")?.problem == nil)
    }

    @Test func resendStaysOnSheetFor429InProgressAndOffline() async throws {
        let m = try await lost(saved: false)
        for (e, problem) in [(serverRefused("RATE_LIMITED", 429), ResendProblem.rateLimited), (inProgress, .inProgress), (APIError(kind: .offline), nil)] as [(APIError, ResendProblem?)] {
            api.writeErrors.append(e)
            await m.resend("i1")
            #expect(m.record != nil)
            #expect(m.attemptFor("i1") != nil)
            #expect(m.attemptFor("i1")?.problem == problem)
        }
        #expect(keys.count == 1)
        await m.dismissRecord()
        api.writeErrors.append(APIError(kind: .offline))
        await m.resend("i1")
        #expect(m.notice == .resendOffline)
    }

    @Test func resendRevealsRecordedThenVoided() async throws {
        let m = try await lost(saved: true)
        api.debt.payments = api.debt.payments.map { with($0) { $0.voidedAt = "2026-12-07T09:05:00+07:00" } }
        await m.resend("i1")
        #expect(m.notice == .recordedThenVoided)
        #expect(store.rows.isEmpty)
    }

    @Test func resendSucceedsButReloadFailsStillReportsRecorded() async throws {
        let m = try await lost(saved: true)
        api.fail = APIError(kind: .offline)
        await m.resend("i1")
        #expect(m.notice == .paymentRecorded(500_000))
        #expect(m.refreshError)
    }

    @Test(arguments: [false, true])
    func resendNoticeTakesPriorityWhenDunningFinishesOnTheSameReload(reloadFails: Bool) async throws {
        let m = try await lost(saved: true)
        let gate = FeesGate()
        api.gate = gate
        let change = Task { await m.setDunning(false) }
        await gate.reached()
        api.gate = nil
        if reloadFails { api.fail = APIError(kind: .offline) }
        await m.resend("i1")
        gate.release()
        await change.value

        #expect(m.notice == .paymentRecorded(500_000))
        #expect(m.dunning == DunningSwitch())
        #expect(m.debt?.dunningEnabled == false)
    }

    /// AC12.
    @Test func changedDebtIsNotRecordedAndNewNumberIsShownFirst() async throws {
        let m = await loaded()
        try open(m)
        api.pay("i1", "may-khac", 500_000)
        await m.submitRecord()
        let form = try #require(m.record)
        #expect(form.amount == 700_000)
        #expect(recordBanner(form, try #require(m.debt)) == .changed(from: 1_200_000, to: 700_000, excess: nil))
        #expect(store.rows.isEmpty)
        await m.submitRecord()
        #expect(recorded == [700_000, 500_000])
        #expect(keys.count == 2)
    }

    @Test func changedDebtButReloadFailedTurnsButtonIntoReload() async throws {
        let m = await loaded()
        try part(m, "300000")
        api.pay("i1", "may-khac", 500_000)
        api.fail = APIError(kind: .offline)
        await m.submitRecord()
        #expect(m.record?.reload == .failed)
        #expect(!m.refreshError)
        api.fail = nil
        await m.submitRecord()
        #expect(api.recordCalls.count == 1)
        #expect(m.record?.typed == "300000")
        #expect(m.record?.invoice.remainingAmount == 700_000)
    }

    @Test func changedDebtAlreadyPaidClosesAndExplains() async throws {
        let m = await loaded()
        try open(m)
        api.pay("i1", "may-khac", 1_200_000)
        await m.submitRecord()
        #expect(m.record == nil)
        #expect(m.notice == .notRecorded(.paid))
    }

    @Test func refreshWithPendingClaimKeepsDraftAndBlocksSubmitUntilResolved() async throws {
        let m = await loaded()
        try part(m, "300000")
        m.setNote("Thu một phần")
        let invoice = try #require(m.record?.invoice)
        api.debt.invoices = [debtInvoice("i1", "pending_confirmation", remaining: 1_200_000, total: 1_200_000)]
        await m.refresh()

        #expect(m.record?.claimPending == true)
        #expect(m.record?.typed == "300000")
        #expect(m.record?.note == "Thu một phần")
        #expect(m.hasUnsavedRecord)
        await m.submitRecord()
        #expect(api.recordCalls.isEmpty)
        #expect(store.rows.isEmpty)

        api.debt.invoices = [invoice]
        await m.refresh()
        #expect(m.record?.claimPending == false)
        await m.submitRecord()
        #expect(m.notice == .paymentRecorded(300_000))
        #expect(recorded == [300_000])
    }

    @Test func discardPromptDependsOnEditsComparedToTheOpenedForm() async throws {
        let m = await loaded()
        try open(m)
        #expect(!m.hasUnsavedRecord)

        m.setFull(false)
        #expect(m.hasUnsavedRecord)
        m.setAmount("300000")
        m.setFull(true)
        #expect(!m.hasUnsavedRecord)
        m.setMethod(.cash)
        #expect(m.hasUnsavedRecord)
        m.setMethod(.transfer)
        m.setPaidOn("2026-12-06")
        #expect(m.hasUnsavedRecord)
        m.setPaidOn(day)
        m.setNote("Thu một phần")
        #expect(m.hasUnsavedRecord)
        m.setNote("")
        #expect(!m.hasUnsavedRecord)

        api.pay("i1", "may-khac", 300_000)
        await m.refresh()
        #expect(m.record?.amount == 900_000)
        #expect(!m.hasUnsavedRecord)
    }

    @Test func firstSendRefusedRemovesMarkAndPointsToTheRightPlace() async throws {
        let m = await loaded()
        for (e, notice) in [
            (serverRefused("CONFLICT_STALE", details: #"{"reason":"claim_pending"}"#), DebtNotice.notRecorded(.claimPending)),
            (serverRefused("INVOICE_NOT_PAYABLE", details: #"{"status":"void"}"#), .notRecorded(.void)),
            (serverRefused("NOT_FOUND", 404), .invoiceGone),
        ] {
            api.writeErrors.append(e)
            try open(m)
            await m.submitRecord()
            #expect(m.record == nil)
            #expect(m.notice == notice)
            #expect(store.rows.isEmpty)
        }
        try open(m)
        api.writeErrors = [serverRefused("RATE_LIMITED", 429), serverRefused("VALIDATION_FAILED", 422, errors: #"{"paidOn":["sai"]}"#), serverRefused("FORBIDDEN", 403)]
        await m.submitRecord()
        #expect(m.record?.error == .rateLimited)
        await m.submitRecord()
        #expect(m.record?.rejected == [.paidOn])
        await m.submitRecord() // ô sai chưa sửa: không gửi
        #expect(api.recordCalls.count == 5)
        m.setPaidOn("2026-12-06")
        await m.submitRecord()
        #expect(m.record?.error == .generic)
        #expect(store.rows.isEmpty)
        #expect(keys.count == 6)
    }

    /// AC34.
    @Test func otherAccountOrTenantDoesNotSeeOrSendTheMark() async throws {
        let old = try await lost(saved: false)
        owner = OutboxOwner(userId: "u2", tenantId: "t1")
        await old.resend("i1")
        #expect(api.recordCalls.count == 1)
        #expect(old.attempts.isEmpty)
        #expect(await loaded().attempts.isEmpty)
        owner = OutboxOwner(userId: "u1", tenantId: "t2")
        #expect(await loaded().attempts.isEmpty)
        owner = testOwner
        #expect(await loaded().attemptFor("i1") != nil)
    }

    @Test func pastedAmountIsReadAndTooLongIsOverMax() async throws {
        let m = await loaded()
        try part(m, "500.000,00")
        #expect(m.record?.amount == 500_000)
        for tooMuch in ["1000000000000", String(repeating: "9", count: 30)] {
            m.setAmount(tooMuch)
            #expect(amountNote(try #require(m.record), try #require(m.debt)) == .tooLarge)
        }
        await m.submitRecord()
        #expect(api.recordCalls.isEmpty && store.rows.isEmpty)
    }

    @Test func recordedButMarkNotRemovedStillReportsAndNeverChargesTwice() async throws {
        let m = await loaded()
        store.removeError = true
        try part(m, "500000")
        await m.submitRecord()
        #expect(m.record == nil)
        #expect(m.notice == .paymentRecorded(500_000))
        #expect(m.attemptFor("i1") != nil)
        try open(m)
        #expect(m.record == nil)
        store.removeError = false
        await m.resend("i1")
        #expect(keys.count == 1)
        #expect(recorded == [500_000])
        #expect(store.rows.isEmpty && m.attempts.isEmpty)
    }

    @Test func twoInvoicesWithMarksAreHandledSeparately() async throws {
        api.debt = makeDebt(net: 1_700_000, invoices: [debtInvoice("i1", remaining: 1_200_000, total: 1_200_000), debtInvoice("i2", remaining: 500_000)])
        let m = await loaded()
        for (id, amount) in [("i1", "300000"), ("i2", "200000")] {
            api.writeErrors.append(APIError(kind: .timeout))
            try part(m, amount, id)
            await m.submitRecord()
            await m.dismissRecord()
        }
        #expect(m.attempts.map(\.mark.invoiceId) == ["i1", "i2"])
        await m.resend("i2")
        #expect(api.recordCalls[1] == api.recordCalls[2])
        #expect(recorded == [200_000])
        #expect(m.attempts.map(\.mark.invoiceId) == ["i1"])
        m.askDiscard("i1")
        await m.confirmDiscard()
        #expect(store.rows.isEmpty)
        #expect(api.recordCalls.count == 3)
    }

    @Test func secondScreenOnSameInvoiceDoesNotSendAndSeesFirstMark() async throws {
        let a = await loaded(), b = await loaded()
        try part(a, "500000")
        try part(b, "400000")
        let gate = FeesGate()
        api.writeGate = gate
        let first = Task { await a.submitRecord() }
        await gate.reached()
        await b.submitRecord()
        #expect(api.recordCalls.count == 1)
        #expect(b.record?.error == .notSaved)
        #expect(b.attemptFor("i1")?.body.amount == 500_000)
        gate.release()
        await first.value
        #expect(recorded == [500_000])
        #expect(store.rows.isEmpty)
    }

    @Test func closingBeforeSendingLeavesNothingAndDoesNotReload() async throws {
        let m = await loaded()
        try part(m, "500000")
        await m.dismissRecord()
        #expect(api.debtCalls.count == 1)
        try open(m)
        #expect(m.record?.typed == "" && m.record?.sending == false)
    }

    /// Riêng iOS: ô vừa nhận focus, SwiftUI ghi lại chuỗi cũ; chưa sửa gì thì giữ câu lỗi.
    @Test func unchangedEditKeepsServerFieldError() async throws {
        let m = await loaded()
        api.writeErrors = [serverRefused("VALIDATION_FAILED", 422, errors: #"{"amount":["sai"]}"#)]
        try part(m, "500000")
        await m.submitRecord()
        m.setAmount("500000")
        #expect(m.record?.rejected == [.amount])
        m.setAmount("400000")
        #expect(m.record?.rejected == [])
    }
}

/// Ghi thu qua HTTP thật: mỗi lần bấm là đúng một lần gửi. Cùng ca với `RecordPaymentNetworkTest`, thêm chuyển hướng, 2xx lạ và hủy.
@MainActor
struct RecordPaymentNetworkTests {
    private let store = MemoryAttempts()

    /// Mở màn, bấm ghi thu, chờ có kết quả. `reply` trả lời lần POST thứ n (từ 0).
    private func record(refresh: Stub = Stub(status: 200, json: #"{"access_token":"moi","refresh_token":"rt2","expires_in":900}"#),
                        _ reply: @escaping @Sendable (Int) -> Stub) async throws -> (StudentDebtModel, [URLRequest]) {
        let count = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            let path = request.url?.path ?? ""
            if path.hasSuffix("/payments") {
                return reply(count.withLock { n in defer { n += 1 }; return n })
            }
            if path.hasSuffix("/auth/refresh") { return refresh }
            return Stub(status: 200, json: """
                {"studentId":"s1","studentName":"Học viên 1","outstandingAmount":1000000,"invoiceOutstandingAmount":1000000,"ledgerBalanceAmount":0,
                 "invoices":[{"id":"i1","code":"TH-1","periodMonth":"2026-11-01","status":"issued","totalAmount":1000000,"paidAmount":0,
                              "remainingAmount":1000000,"dueDate":"2026-12-05"}]}
                """)
        }
        let client = server.makeClient(tokenStore: InMemoryTokenStore(Tokens(accessToken: "cu", refreshToken: "rt")))
        let m = debtModel(ReceivablesAPI(api: client), store)
        await m.refresh()
        m.askRecord(try #require(m.debt?.invoices.first))
        await m.submitRecord()
        return (m, server.requests(to: "invoices/i1/payments"))
    }

    private nonisolated static let created = Stub(status: 201, json: #"{"payment":{"id":"p1"}}"#)

    @Test func droppedAfterServerReceivedIsOneRequestAndMarkStays() async throws {
        let (m, posts) = try await record { $0 == 0 ? Stub(failure: URLError(.networkConnectionLost)) : Self.created }
        #expect(posts.count == 1)
        #expect(m.attemptFor("i1") != nil)
        #expect(m.notice == nil)
        #expect(posts.first?.value(forHTTPHeaderField: "Idempotency-Key") == store.rows.first?.mark.idempotencyKey)
    }

    @Test func expiredTokenIsRefreshedThenSameKeyAndBodyIsSent() async throws {
        let (m, posts) = try await record { $0 == 0 ? .error(401, "TOKEN_EXPIRED") : Self.created }
        #expect(posts.map { $0.value(forHTTPHeaderField: "Authorization") } == ["Bearer cu", "Bearer moi"])
        #expect(Set(posts.map { $0.value(forHTTPHeaderField: "Idempotency-Key") }).count == 1)
        let bodies = posts.map(\.bodyData)
        #expect(bodies.count == 2 && bodies[0] == bodies[1] && !bodies[0].isEmpty)
        #expect(m.notice == .paymentRecorded(1_000_000))
        #expect(store.rows.isEmpty)
    }

    /// 401 chặn trước khi tới lệnh: không làm mới được phiên thì biết chắc chưa ghi.
    @Test func expiredTokenThatCannotBeRefreshedIsAFinalNo() async throws {
        let (m, posts) = try await record(refresh: .error(500, "INTERNAL")) { _ in .error(401, "TOKEN_EXPIRED") }
        #expect(posts.count == 1)
        #expect(m.record?.error == .generic)
        #expect(store.rows.isEmpty)
    }

    @Test(arguments: [(200, "<html>đăng nhập wifi</html>"), (201, "{}"), (302, ""), (403, "<html>"), (500, "")])
    func answersThatAreNotFromTheServerKeepTheMark(status: Int, body: String) async throws {
        let (m, posts) = try await record { _ in Stub(status: status, json: body) }
        #expect(posts.count == 1)
        #expect(m.attemptFor("i1") != nil)
        #expect(m.notice == nil)
        #expect(store.rows.count == 1)
    }

    @Test func cancelledRequestIsUnsureNotFailed() async throws {
        let (m, posts) = try await record { _ in Stub(failure: URLError(.cancelled)) }
        #expect(posts.count == 1)
        #expect(m.attemptFor("i1") != nil)
    }
}
