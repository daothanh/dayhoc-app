import Foundation
import Testing
@testable import DayHoc

private func rejected(_ code: String, _ details: [String: String] = [:]) -> APIError {
    var e = APIError(kind: .http, status: 409, code: code)
    e.body = try? JSONEncoder().encode(["details": details])
    return e
}

private func http(_ status: Int, _ code: String = "") -> APIError { APIError(kind: .http, status: status, code: code) }

/// T11e Hủy khoản thu, T11f Gửi lời nhắc: cùng ca kiểm thử với `StudentDebtActionRulesTest` bên Android.
struct StudentDebtActionRulesTests {
    /// L20.
    @Test func remindOnlyIssuedInvoicesStillOwed() {
        #expect(["issued", "partially_paid"].allSatisfy { canRemind(debtInvoice("i", $0)) })
        #expect(!["pending_confirmation", "paid", "void", "draft", "something_new"].contains { canRemind(debtInvoice("i", $0)) })
        #expect(!canRemind(debtInvoice("i", remaining: 0)))
    }

    /// L18: phần thừa bị rút là phần giảm đi, không phải toàn bộ.
    @Test func overpaidRemovedIsTheDecrease() {
        func inv(_ paid: Int) -> DebtInvoiceDTO {
            var i = debtInvoice("i")
            i.paidAmount = paid
            return i
        }
        #expect(overpaidRemoved(inv(1_000_000), amount: 1_000_000) == 0)
        #expect(overpaidRemoved(inv(1_300_000), amount: 1_300_000) == 300_000)
        #expect(overpaidRemoved(inv(1_300_000), amount: 200_000) == 200_000)
        #expect(overpaidRemoved(inv(500_000), amount: 200_000) == 0)
    }

    /// AC16.
    @Test func everyRejectionHasItsOwnReason() {
        func reason(_ r: String, _ status: String? = nil) -> RemindRejection? {
            var details = ["reason": r]
            details["status"] = status
            return remindRejection(rejected("INVOICE_NOT_REMINDABLE", details))
        }
        let until = "2026-12-08T15:30:00+07:00"
        #expect(remindRejection(rejected("REMINDER_TOO_SOON", ["retryAfter": until])) == .tooSoon(until: until))
        #expect(remindRejection(rejected("REMINDER_TOO_SOON")) == .tooSoon(until: nil))
        #expect(remindRejection(http(409, "REMINDER_TOO_SOON")) == .tooSoon(until: nil))
        #expect(reason("no_parent_account") == .noParentAccount)
        #expect(reason("student_left") == .studentLeft)
        #expect(reason("class_dunning_disabled") == .classDunningDisabled)
        #expect(reason("settled") == .settled)
        #expect(reason("ly_do_moi") == .other)
        #expect(reason("status", "paid") == .changed(.paid))
        #expect(reason("status", "void") == .changed(.void))
        #expect(reason("status", "pending_confirmation") == .changed(.pendingConfirmation))
        #expect(reason("status", "la") == .other)
    }

    @Test func otherErrorsAreNotRejections() {
        for e in [APIError(kind: .offline), http(404, "NOT_FOUND"), http(409, "IDEMPOTENCY_IN_PROGRESS")] { #expect(remindRejection(e) == nil) }
    }

    @Test func invoiceDueFromDueDate() {
        #expect(invoiceDue("2026-10-31", today: "2026-12-07") == .overdue(37))
        #expect(invoiceDue("2026-12-07", today: "2026-12-07") == .today)
        #expect(invoiceDue("2026-12-12", today: "2026-12-07") == .due("2026-12-12"))
        #expect(invoiceDue("la", today: "2026-12-07") == nil)
    }
}

/// Cùng ca kiểm thử với `StudentDebtActionsViewModelTest` bên Android.
@MainActor
struct StudentDebtActionsTests {
    private let api = FakeReceivables()

    init() {
        api.debt = makeDebt(invoices: [debtInvoice("i1", "partially_paid", remaining: 800_000)])
        api.debt.payments = [debtPayment("p1")]
    }

    private func loaded() async -> StudentDebtModel {
        let m = StudentDebtModel(source: api, studentId: "s1")
        await m.refresh()
        return m
    }

    private func payment(_ m: StudentDebtModel, _ id: String = "p1") throws -> DebtPaymentDTO {
        try #require(m.debt?.payments.first { $0.id == id })
    }

    private func askVoid(_ m: StudentDebtModel, _ reason: String = "Ghi nhầm") async throws {
        await m.askVoid(try payment(m))
        m.setVoidReason(reason)
    }

    private func askRemind(_ m: StudentDebtModel) throws { m.askRemind(try #require(m.debt?.invoices.first)) }

    // MARK: Hủy khoản thu

    /// AC14.
    @Test func missingOrTooLongReasonDoesNotSend() async throws {
        let m = await loaded()
        try await askVoid(m, "  ")
        await m.confirmVoid()
        #expect(m.voidProblem == .required)
        // Ô nhận focus ghi lại chuỗi cũ: câu lỗi vẫn phải hiện.
        m.setVoidReason("  ")
        #expect(m.voidProblem == .required)
        m.setVoidReason(String(repeating: "a", count: 301))
        #expect(m.voidProblem == nil)
        await m.confirmVoid()
        #expect(m.voidProblem == .tooLong)
        #expect(api.voidCalls.isEmpty)
    }

    /// AC14, AC11: đóng hộp, báo số tiền, tải lại; bấm hai lần chỉ gửi một; đang gửi thì không đóng được.
    @Test(.timeLimit(.minutes(1))) func voidSuccessSendsOnceAndReloads() async throws {
        let m = await loaded()
        try await askVoid(m, " Ghi nhầm ")
        let gate = FeesGate()
        api.writeGate = gate
        let send = Task { await m.confirmVoid() }
        await gate.reached()
        #expect(m.sending)
        await m.confirmVoid()
        await m.dismissVoid()
        #expect(m.voiding != nil)
        gate.release()
        await send.value
        #expect(api.voidCalls.map(\.id) == ["p1"])
        #expect(api.voidCalls.map(\.reason) == ["Ghi nhầm"])
        #expect(m.voiding == nil)
        #expect(!m.sending)
        #expect(m.notice == .paymentVoided(200_000))
        #expect(try payment(m).voidReason == "Ghi nhầm")
        #expect(api.debtCalls.count == 2)
        m.noticeShown()
        #expect(m.notice == nil)
    }

    /// Máy khác đã hủy trước: server trả 200, màn hiện lý do ban đầu.
    @Test func alreadyVoidedElsewhereShowsOriginalReason() async throws {
        let m = await loaded()
        try await askVoid(m, "Lý do của tôi")
        api.debt.payments = [debtPayment("p1", voidedAt: "2026-12-06T09:00:00+07:00", voidReason: "Lý do máy kia")]
        await m.confirmVoid()
        #expect(m.notice == .paymentVoided(200_000))
        #expect(try payment(m).voidReason == "Lý do máy kia")
    }

    @Test func voidLostReplyThenReloadShowsVoided() async throws {
        let m = await loaded()
        api.loseReply = true
        try await askVoid(m)
        await m.confirmVoid()
        #expect(m.voiding == nil)
        #expect(m.writeError == nil)
        #expect(m.notice == .paymentVoided(200_000))
    }

    /// Mạng, 429, 5xx, đang xử lý: giữ hộp, lý do và khóa, kể cả đóng rồi mở lại.
    @Test func unsureVoidKeepsDialogReasonAndKey() async throws {
        let m = await loaded()
        api.writeErrors = [APIError(kind: .offline), http(409, "IDEMPOTENCY_IN_PROGRESS"), http(429, "RATE_LIMITED"), http(502)]
        try await askVoid(m)
        for expected in [InvoiceWriteError.network, .inProgress, .rateLimited, .network] {
            await m.confirmVoid()
            #expect(m.writeError == expected)
            #expect(m.voidReason == "Ghi nhầm")
            #expect(m.voiding != nil)
            #expect(m.notice == nil)
        }
        #expect(api.debtCalls.count == 3)
        await m.dismissVoid()
        try await askVoid(m)
        #expect(m.writeError == nil)
        await m.confirmVoid()
        #expect(api.voidCalls.count == 5)
        #expect(Set(api.voidCalls.map(\.key)).count == 1)
        #expect(m.voiding == nil)
    }

    /// Tải lại xong giữa lúc đang gửi lại: kết quả của lần gửi quyết định, không đóng hộp sớm rồi báo hai lần.
    @Test(.timeLimit(.minutes(1))) func reloadSeesVoidWhileResendingWaitsForTheReply() async throws {
        let m = await loaded()
        api.loseReply = true
        api.fail = APIError(kind: .offline)
        try await askVoid(m)
        await m.confirmVoid()
        #expect(m.writeError == .network)
        api.fail = nil
        let gate = FeesGate()
        api.writeGate = gate
        let send = Task { await m.confirmVoid() }
        await gate.reached()
        await m.refresh()
        #expect(try payment(m).voidedAt != nil)
        #expect(m.voiding?.id == "p1")
        #expect(m.notice == nil)
        gate.release()
        await send.value
        #expect(m.voiding == nil)
        #expect(m.notice == .paymentVoided(200_000))
        #expect(Set(api.voidCalls.map(\.key)).count == 1)
    }

    @Test func changedReasonAfterNetworkErrorUsesNewKey() async throws {
        let m = await loaded()
        api.writeErrors = [APIError(kind: .offline)]
        try await askVoid(m)
        await m.confirmVoid()
        m.setVoidReason("Ghi sai số tiền")
        await m.confirmVoid()
        #expect(api.voidCalls.map(\.reason) == ["Ghi nhầm", "Ghi sai số tiền"])
        #expect(Set(api.voidCalls.map(\.key)).count == 2)
    }

    @Test func voidRejectedErrors() async throws {
        let m = await loaded()
        api.writeErrors = [http(422, "VALIDATION_FAILED"), http(403, "FORBIDDEN"), http(404, "NOT_FOUND")]
        try await askVoid(m)
        await m.confirmVoid()
        #expect(m.voidProblem == .invalid)
        #expect(m.voiding != nil)
        await m.confirmVoid()
        #expect(m.writeError == .generic)
        await m.confirmVoid()
        #expect(m.voiding == nil)
        #expect(m.notice == .paymentGone)
        #expect(api.debtCalls.count == 2)
    }

    @Test func voidedButReloadFailsReportsBoth() async throws {
        let m = await loaded()
        try await askVoid(m)
        api.fail = APIError(kind: .offline)
        await m.confirmVoid()
        #expect(m.notice == .paymentVoided(200_000))
        #expect(m.refreshError)
    }

    /// Hóa đơn ngoài 24 hóa đơn trả về: tải riêng; kết quả muộn không đè hộp khác.
    @Test(.timeLimit(.minutes(1))) func oldInvoiceIsFetchedAndLateResultIgnored() async throws {
        api.debt.payments = [debtPayment("p1", 1_300_000, invoice: "old"), debtPayment("p2")]
        var old = detailInvoice()
        old.totalAmount = 1_000_000
        old.paidAmount = 1_300_000
        api.invoices["old"] = old
        let m = await loaded()
        let p1 = try payment(m, "p1"), p2 = try payment(m, "p2")
        await m.askVoid(p1)
        #expect(overpaidRemoved(try #require(m.voidInvoice), amount: 1_300_000) == 300_000)
        await m.dismissVoid()
        let gate = FeesGate()
        api.invoiceGate = gate
        let late = Task { await m.askVoid(p1) }
        await gate.reached()
        #expect(m.voiding?.id == "p1")
        #expect(m.voidInvoice == nil)
        await m.dismissVoid()
        await m.askVoid(p2)
        gate.release()
        await late.value
        #expect(m.voiding?.id == "p2")
        #expect(m.voidInvoice?.id == "i1")
    }

    @Test func oldInvoiceFailsStillVoidable() async throws {
        api.debt.payments = [debtPayment("p1", invoice: "old")]
        let m = await loaded()
        try await askVoid(m)
        #expect(m.voidInvoice == nil)
        await m.confirmVoid()
        #expect(m.notice == .paymentVoided(200_000))
    }

    @Test func voidedPaymentAndPendingInvoiceOpenNothing() async throws {
        api.debt.payments = [debtPayment("p1", voidedAt: "2026-12-06T09:00:00+07:00")]
        api.debt.invoices = [debtInvoice("i1", "pending_confirmation")]
        let m = await loaded()
        await m.askVoid(try payment(m))
        #expect(m.voiding == nil)
        try askRemind(m)
        #expect(m.reminding == nil)
    }

    // MARK: Gửi lời nhắc

    /// AC15, AC26: nhắc tự động tắt vẫn nhắc tay được; bấm hai lần chỉ gửi một.
    @Test(.timeLimit(.minutes(1))) func remindSuccessWithAutoOffSendsOnce() async throws {
        api.debt.tenantDunningEnabled = false
        let m = await loaded()
        try askRemind(m)
        let gate = FeesGate()
        api.writeGate = gate
        let send = Task { await m.confirmRemind() }
        await gate.reached()
        await m.confirmRemind()
        await m.dismissRemind()
        #expect(m.reminding != nil)
        gate.release()
        await send.value
        #expect(api.remindCalls.count == 1)
        #expect(m.reminding == nil)
        #expect(m.notice == .reminderSent)
        #expect(m.debt.map(sentReminders)?.first?.kind == "manual")
    }

    @Test func remindLostReplyAndReloadFailsRetriesSameKey() async throws {
        let m = await loaded()
        api.loseReply = true
        api.fail = APIError(kind: .offline)
        try askRemind(m)
        await m.confirmRemind()
        #expect(m.writeError == .network)
        #expect(m.reminding != nil)
        api.fail = nil
        await m.confirmRemind()
        #expect(api.remindCalls.count == 2)
        #expect(Set(api.remindCalls.map(\.key)).count == 1)
        #expect(m.debt?.reminders.count == 1)
        #expect(m.notice == .reminderSent)
    }

    /// Mất phản hồi mà tải lại thấy lời nhắc tay mới: đóng hộp, báo đã ghi nhận, lần nhắc sau là khóa mới.
    @Test func remindLostReplyThenNewReminderSeenDropsKey() async throws {
        // Lời nhắc tay từ hôm trước không được nhầm là lần vừa gửi.
        api.debt.reminders = [manualReminder("i1", at: "2026-12-05T09:00:00+07:00")]
        let m = await loaded()
        api.writeErrors = [APIError(kind: .offline)]
        try askRemind(m)
        await m.confirmRemind()
        #expect(m.reminding != nil)
        api.loseReply = true
        await m.confirmRemind()
        #expect(m.reminding == nil)
        #expect(m.writeError == nil)
        #expect(m.notice == .reminderSent)
        // Hôm sau nhắc tiếp mà màn vẫn mở.
        try askRemind(m)
        await m.confirmRemind()
        let keys = api.remindCalls.map(\.key)
        #expect(keys.count == 3)
        #expect(keys[0] == keys[1])
        #expect(keys[2] != keys[0])
    }

    // MARK: Đóng hộp sau lỗi chưa rõ

    @Test func voidLostReplyAndGetFailsThenDismissReloads() async throws {
        let m = await loaded()
        api.loseReply = true
        api.fail = APIError(kind: .offline)
        try await askVoid(m)
        await m.confirmVoid()
        #expect(m.writeError == .network)
        #expect(try payment(m).voidedAt == nil)
        api.fail = nil
        await m.dismissVoid()
        #expect(m.voiding == nil)
        #expect(m.writeError == nil)
        #expect(try payment(m).voidReason == "Ghi nhầm")
    }

    @Test func dismissReloadsAfterInProgressButNotWhenNothingSent() async throws {
        let m = await loaded()
        api.writeErrors = [http(409, "IDEMPOTENCY_IN_PROGRESS"), http(409, "IDEMPOTENCY_IN_PROGRESS")]
        try await askVoid(m)
        await m.confirmVoid()
        #expect(api.debtCalls.count == 1)
        await m.dismissVoid()
        #expect(api.debtCalls.count == 2)
        try askRemind(m)
        await m.confirmRemind()
        await m.dismissRemind()
        #expect(api.debtCalls.count == 3)
        try await askVoid(m)
        await m.dismissVoid()
        try askRemind(m)
        await m.dismissRemind()
        #expect(api.debtCalls.count == 3)
    }

    // MARK: Nhắc bị từ chối

    /// AC16.
    @Test func rejectionSwitchesDialogReloadsAndUsesNewKey() async throws {
        let m = await loaded()
        api.writeErrors = [rejected("INVOICE_NOT_REMINDABLE", ["reason": "no_parent_account"])]
        try askRemind(m)
        await m.confirmRemind()
        #expect(m.reminding == nil)
        #expect(m.rejection == .noParentAccount)
        #expect(api.debtCalls.count == 2)
        m.dismissRejection()
        #expect(m.rejection == nil)
        try askRemind(m)
        await m.confirmRemind()
        #expect(Set(api.remindCalls.map(\.key)).count == 2)
    }

    @Test func remindForbiddenKeepsDialogNotFoundCloses() async throws {
        let m = await loaded()
        api.writeErrors = [http(403, "FORBIDDEN"), http(404, "NOT_FOUND")]
        try askRemind(m)
        await m.confirmRemind()
        #expect(m.writeError == .generic)
        #expect(m.reminding != nil)
        await m.confirmRemind()
        #expect(m.reminding == nil)
        #expect(m.notice == .invoiceGone)
        #expect(api.debtCalls.count == 2)
    }

    /// GET bay từ trước lần hủy về muộn không đè số mới.
    @Test(.timeLimit(.minutes(1))) func staleGetDoesNotOverwriteVoid() async throws {
        let m = await loaded()
        let gate = FeesGate()
        api.gate = gate
        let slow = Task { await m.refresh() }
        await gate.reached()
        api.gate = nil
        try await askVoid(m)
        await m.confirmVoid()
        gate.release()
        await slow.value
        #expect(try payment(m).voidReason == "Ghi nhầm")
    }
}
