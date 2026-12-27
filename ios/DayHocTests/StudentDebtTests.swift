import Foundation
import Testing
@testable import DayHoc

private let today = "2026-12-07"

func debtInvoice(_ id: String, _ status: String = "issued", remaining: Int = 1_000_000, total: Int = 1_000_000, due: String = "2026-12-05",
                 carried: Int = 0, issuedAt: String? = nil) -> DebtInvoiceDTO {
    DebtInvoiceDTO(id: id, code: "TH-\(id)", periodMonth: "2026-11-01", status: status, totalAmount: total, paidAmount: total - remaining,
                   remainingAmount: remaining, dueDate: due, carriedAmount: carried, issuedAt: issuedAt)
}

func makeDebt(net: Int = 1_000_000, ledger: Int = 0, invoices: [DebtInvoiceDTO]? = nil, oldest: String? = "2026-12-05", days: Int = 2,
              classes: [String] = ["Toán 9A"]) -> StudentDebtDTO {
    let invoices = invoices ?? [debtInvoice("i1")]
    return StudentDebtDTO(
        studentId: "s1", studentName: "Học viên 1", outstandingAmount: net, invoiceOutstandingAmount: invoices.map(\.remainingAmount).reduce(0, +),
        ledgerBalanceAmount: ledger, oldestDueDate: oldest, overdueDays: days, tenantDunningEnabled: true, dunningEnabled: true,
        enrollments: classes.map { DebtEnrollmentDTO(enrollmentId: "e-\($0)", className: $0, dunningEnabled: true) }, invoices: invoices
    )
}

private func with(_ d: StudentDebtDTO, _ change: (inout StudentDebtDTO) -> Void) -> StudentDebtDTO {
    var copy = d
    change(&copy)
    return copy
}

/// T11d: cùng ca kiểm thử với `StudentDebtRulesTest` bên Android.
struct StudentDebtRulesTests {
    private let paid = debtInvoice("i0", "paid", remaining: 0)

    @Test func openInvoiceIncludesPendingAndUnknownStatus() {
        #expect(["issued", "partially_paid", "pending_confirmation", "something_new"].allSatisfy { isOpenInvoice(debtInvoice("i", $0)) })
        #expect(!["paid", "void", "draft"].contains { isOpenInvoice(debtInvoice("i", $0)) })
        // Đã chuyển hết nợ sang kỳ sau.
        #expect(!isOpenInvoice(debtInvoice("i", "issued", remaining: 0)))
    }

    @Test func netCardChip() {
        #expect(netChip(makeDebt(), today: today) == .byDue(.overdue(2)))
        #expect(netChip(makeDebt(oldest: "2026-12-07", days: 0), today: today) == .byDue(.today))
        #expect(netChip(makeDebt(net: 0, ledger: -1_000_000, oldest: nil, days: 0), today: today) == .stillOpen)
        #expect(netChip(makeDebt(net: 0, invoices: [paid], oldest: nil, days: 0), today: today) == .settled)
        #expect(netChip(makeDebt(net: 0, invoices: [], oldest: nil, days: 0), today: today) == nil)
    }

    /// Hóa đơn mở nằm ngoài 24 hóa đơn trả về thì không báo đã hết nợ.
    @Test func openInvoiceBeyondCapIsNotSettled() {
        let d = with(makeDebt(net: 0, ledger: -500_000, invoices: [paid], oldest: nil, days: 0)) { $0.invoiceOutstandingAmount = 500_000 }
        #expect(netChip(d, today: today) == .stillOpen)
    }

    @Test func owingWithoutDueDateHasNoChipNorDueLine() {
        let d = makeDebt(oldest: nil, days: 0)
        #expect(netChip(d, today: today) == nil)
        #expect(dueNote(d) == nil)
    }

    @Test func neverInvoicedOnlyWhenNothingAtAll() {
        #expect(neverInvoiced(makeDebt(net: 0, invoices: [], oldest: nil, days: 0)))
        #expect(!neverInvoiced(makeDebt(net: 0, invoices: [paid], oldest: nil, days: 0)))
        #expect(!neverInvoiced(makeDebt(net: 50_000, ledger: 50_000, invoices: [])))
        #expect(!neverInvoiced(makeDebt(net: 0, ledger: -50_000, invoices: [], oldest: nil, days: 0)))
    }

    @Test func originalDueDateAndExplanation() {
        #expect(dueNote(makeDebt()) == DueNote(kind: .plain, date: "2026-12-05"))
        #expect(dueNote(makeDebt(oldest: "2026-10-05", days: 63)) == DueNote(kind: .carried, date: "2026-10-05"))
        #expect(dueNote(makeDebt(net: 50_000, ledger: 50_000, invoices: [paid], oldest: "2026-10-05")) == DueNote(kind: .original, date: "2026-10-05"))
        // Còn nợ ở sổ thì hạn gốc có thể là của khoản đó: không nói "đã chuyển vào hóa đơn sau".
        #expect(dueNote(makeDebt(ledger: 50_000, oldest: "2026-10-05", days: 63))?.kind == .original)
        // Một trong hai hóa đơn trùng hạn gốc.
        #expect(dueNote(makeDebt(invoices: [debtInvoice("i2", due: "2027-01-05"), debtInvoice("i1")]))?.kind == .plain)
        #expect(dueNote(makeDebt(net: 0, oldest: "2026-12-05")) == nil)
    }

    @Test func ledgerNoteBySignClassAndOpenInvoice() {
        #expect(ledgerNote(makeDebt()) == nil)
        #expect(ledgerNote(makeDebt(ledger: 50_000)) == .debtNextInvoice)
        #expect(ledgerNote(makeDebt(ledger: 50_000, classes: [])) == .debtNoClass)
        // AC-30: nợ ròng 700.000 đ, hóa đơn vẫn 1.000.000 đ.
        #expect(ledgerNote(makeDebt(net: 700_000, ledger: -300_000)) == .creditNextInvoice)
        #expect(ledgerNote(makeDebt(net: 0, ledger: -300_000, invoices: [paid], classes: [])) == .creditNoClass)
        #expect(ledgerNote(makeDebt(net: 0, ledger: -1_000_000)) == .creditNextInvoiceOpen)
        #expect(ledgerNote(makeDebt(net: 0, ledger: -1_000_000, classes: [])) == .creditNoClassOpen)
    }

    @Test func autoDunningNeedsBothSwitches() {
        #expect(autoDunning(makeDebt()) == true)
        #expect(autoDunning(with(makeDebt()) { $0.tenantDunningEnabled = false }) == false)
        #expect(autoDunning(with(makeDebt()) { $0.dunningEnabled = false }) == false)
        #expect(autoDunning(with(makeDebt()) { $0.tenantDunningEnabled = nil }) == nil)
    }

    @Test func onlySentReminders() {
        let all = ["sent", "pending", "cancelled", "la"].map {
            DebtReminderDTO(invoiceId: "i1", invoiceCode: "TH-i1", offsetDays: 3, scheduledFor: "2026-12-08T09:00:00+07:00", status: $0)
        }
        #expect(sentReminders(with(makeDebt()) { $0.reminders = all }) == [all[0]])
    }

    @Test func oldServerAndUnknownEnumStillDecode() throws {
        let json = """
        {"studentId":"s","studentName":"Học viên","outstandingAmount":5,"invoiceOutstandingAmount":5,"ledgerBalanceAmount":0,"dunningEnabled":true,
        "invoices":[{"id":"i","code":null,"periodMonth":"2026-11-01","status":"la","totalAmount":5,"paidAmount":0,"remainingAmount":5,"dueDate":"2026-12-05"}],
        "reminders":[{"invoiceId":"i","invoiceCode":null,"offsetDays":0,"scheduledFor":"2026-12-05T09:00:00+07:00","status":"sent","sentAt":null}]}
        """
        let d = try JSONDecoder().decode(StudentDebtDTO.self, from: Data(json.utf8))
        #expect(d.oldestDueDate == nil)
        #expect(d.tenantDunningEnabled == nil)
        #expect(d.reminders.count == 1 && d.reminders[0].kind == nil)
        #expect(d.invoices.first.map(isOpenInvoice) == true)
    }
}

/// Cùng ca kiểm thử với `StudentDebtViewModelTest` bên Android.
@MainActor
struct StudentDebtModelTests {
    private let api = FakeReceivables()

    private func loaded() async -> StudentDebtModel {
        let m = debtModel(api)
        await m.refresh()
        return m
    }

    @Test func loadsAndReloadsOnReappear() async {
        let m = await loaded()
        #expect(m.debt?.outstandingAmount == 1_000_000)
        api.debt = makeDebt(net: 0, invoices: [])
        let gate = FeesGate()
        api.gate = gate
        let again = Task { await m.refresh() }
        await gate.reached()
        #expect(m.debt?.outstandingAmount == 1_000_000)
        gate.release()
        await again.value
        #expect(m.debt?.outstandingAmount == 0)
        #expect(api.debtCalls == ["s1", "s1"])
    }

    @Test func firstLoadFailureThenRetry() async {
        api.fail = APIError(kind: .offline)
        let m = await loaded()
        #expect(m.failed)
        api.fail = nil
        await m.refresh()
        #expect(!m.failed)
        #expect(m.debt?.studentName == "Học viên 1")
    }

    @Test func notFoundEvenWithOldNumbers() async {
        let m = await loaded()
        api.fail = APIError(kind: .http, status: 404, code: "NOT_FOUND")
        await m.refresh()
        #expect(m.notFound)
        #expect(m.debt == nil)
        #expect(!m.refreshError)
    }

    @Test func reloadFailureKeepsNumbersAndNextReloadClearsFlag() async {
        let m = await loaded()
        api.fail = APIError(kind: .http, status: 503)
        await m.refresh()
        #expect(m.refreshError)
        #expect(!m.failed)
        #expect(m.debt?.outstandingAmount == 1_000_000)
        api.fail = nil
        await m.refresh()
        #expect(!m.refreshError)
    }

    @Test func lateResponseDoesNotOverwriteAndDoubleRetryIsSafe() async {
        let m = debtModel(api)
        let slow = FeesGate()
        api.gate = slow
        let old = Task { await m.refresh() }
        await slow.reached()
        api.gate = nil
        api.debt = makeDebt(net: 300_000)
        async let a: Void = m.refresh()
        async let b: Void = m.refresh()
        _ = await (a, b)
        slow.release()
        await old.value
        #expect(m.debt?.outstandingAmount == 300_000)
        #expect(!m.failed)
    }
}
