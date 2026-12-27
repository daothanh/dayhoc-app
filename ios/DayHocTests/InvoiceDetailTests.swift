import Foundation
import Testing
@testable import DayHoc

func line(_ id: String, _ kind: String, _ amount: Int, charged: Bool = true, notCharged: String? = nil, date: String? = nil,
          cls: String? = nil, reason: String? = nil) -> InvoiceLineDTO {
    InvoiceLineDTO(id: id, kind: kind, description: "Dòng \(id)", amount: amount, charged: charged, notChargedReason: notCharged,
                   sessionDate: date, className: cls, adjustmentReason: reason)
}

/// Bản nháp 11/2026: 7 buổi Toán 9A (1 buổi vắng có phép không tính).
func detailInvoice(status: String = "draft", paid: Int = 0, lines: [InvoiceLineDTO]? = nil) -> TeacherInvoiceDTO {
    TeacherInvoiceDTO(
        id: "i0", periodMonth: "2026-11-01", code: status == "draft" ? nil : "TH-25K7Q9", status: status, studentName: "Học viên Một",
        totalAmount: 1_200_000, paidAmount: paid, remainingAmount: status == "draft" || status == "void" ? 0 : 1_200_000 - paid, dueDate: "2026-12-05",
        lines: lines ?? (1...7).map { i in
            i == 2 ? line("s\(i)", "session", 0, charged: false, notCharged: "excused_not_charged", date: "2026-11-0\(i)", cls: "Toán 9A")
                : line("s\(i)", "session", 200_000, date: "2026-11-0\(i)", cls: "Toán 9A")
        }
    )
}

func with(_ inv: TeacherInvoiceDTO, _ change: (inout TeacherInvoiceDTO) -> Void) -> TeacherInvoiceDTO {
    var copy = inv
    change(&copy)
    return copy
}

/// T10a: cùng ca kiểm thử với `InvoiceDetailRulesTest` bên Android.
struct InvoiceDetailRulesTests {
    private let inv = detailInvoice()

    @Test func groupsLinesKeepingOrderUnknownGoesToOther() {
        let lines = [
            line("m", "monthly", 1_000_000), line("s1", "session", 200_000), line("d", "discount", -50_000), line("c", "carry_over", 300_000),
            line("x", "something_new", 10_000), line("s2", "session", 200_000), line("a", "manual_adjustment", -100_000),
            line("p", "prev_adjustment", 20_000), line("u", "surcharge", 40_000), line("k", "course_installment", 500_000),
        ]
        let g = groupLines(lines)
        #expect(g.sessions.map(\.id) == ["s1", "s2"])
        #expect(g.other.map(\.id) == ["m", "c", "x", "k"])
        #expect(g.adjustments.map(\.id) == ["d", "a", "p", "u"])
    }

    @Test func showMoreSessions() {
        let sessions = groupLines(inv.lines).sessions
        #expect(visibleSessions(sessions, expanded: false).count == 5)
        #expect(hiddenSessions(sessions, expanded: false) == 2)
        #expect(visibleSessions(sessions, expanded: true).count == 7)
        #expect(hiddenSessions(sessions, expanded: true) == 0)
        #expect(hiddenSessions(Array(sessions.prefix(3)), expanded: false) == 0)
    }

    @Test func notChargedReasons() {
        func nc(_ reason: String?, charged: Bool = false, kind: String = "session") -> NotCharged? {
            notCharged(line("x", kind, 0, charged: charged, notCharged: reason))
        }
        #expect(nc("excused_not_charged") == .excused)
        #expect(nc("unexcused_not_charged") == .unexcused)
        #expect(nc("cancelled") == .cancelled)
        #expect(nc("makeup") == .makeup)
        #expect(nc("not_marked") == .notMarked)
        #expect(nc(nil, charged: true) == nil)
        #expect(nc("excused_not_charged", charged: true) == nil)
        #expect(nc("excused_not_charged", kind: "monthly") == nil)
        #expect(nc("unknown_reason") == nil)
    }

    @Test func lineLabelsAndSubtitles() {
        // Nợ (dương) hay trả thừa (âm) kỳ trước: tiêu đề là mô tả của server, không gắn nhãn.
        for (text, amount) in [("Nợ kỳ trước", 300_000), ("Trả thừa kỳ trước", -100_000)] {
            let carry = InvoiceLineDTO(id: "c", kind: "carry_over", description: text, amount: amount, charged: true, notChargedReason: nil,
                                       sessionDate: nil, className: nil, adjustmentReason: nil)
            #expect(lineLabel(carry, inv) == nil)
            #expect(lineSubtitleParts(carry, inv).isEmpty)
        }
        #expect(lineLabel(line("p", "prev_adjustment", 1), inv) == .prevAdjustment)
        let installment = line("k", "course_installment", 500_000, cls: "Toán 9A")
        #expect(lineLabel(installment, inv) == nil)
        #expect(lineSubtitleParts(installment, inv) == ["Toán 9A"])
        let course = with(inv) { $0.installmentNo = 2; $0.installmentCount = 6 }
        #expect(lineLabel(installment, course) == .installment)
        #expect(lineSubtitleParts(installment, course) == ["Dòng k", "Toán 9A"])
        let adj = line("a", "manual_adjustment", -100_000, reason: "Học bổng")
        #expect(lineLabel(adj, inv) == nil)
        #expect(lineSubtitleParts(adj, inv) == ["Học bổng"])
        #expect(lineSubtitleParts(line("u", "surcharge", 40_000, reason: " "), inv).isEmpty)
    }

    @Test func moneyRowsByStatus() {
        #expect(moneyRows(inv) == [MoneyLine(row: .total, amount: 1_200_000)])
        #expect(moneyRows(detailInvoice(status: "void")) == [MoneyLine(row: .total, amount: 1_200_000)])
        #expect(moneyRows(detailInvoice(status: "partially_paid", paid: 500_000)) == [
            MoneyLine(row: .total, amount: 1_200_000), MoneyLine(row: .paid, amount: 500_000), MoneyLine(row: .remaining, amount: 700_000),
        ])
        let carried = with(detailInvoice(status: "issued")) { $0.carriedAmount = 1_200_000; $0.remainingAmount = 0 }
        #expect(moneyRows(carried) == [
            MoneyLine(row: .total, amount: 1_200_000), MoneyLine(row: .paid, amount: 0), MoneyLine(row: .remaining, amount: 0),
            MoneyLine(row: .carried, amount: 1_200_000),
        ])
    }

    @Test func adjustOnlyOnDraftMax20() {
        #expect(showAdjust(inv))
        #expect(canAdjust(inv))
        #expect(!adjustLimitReached(inv))
        let adjustments = (1...19).map { line("a\($0)", "manual_adjustment", -1_000) } + [line("u", "surcharge", 1_000), line("d", "discount", -1_000)]
        let full = with(inv) { $0.lines += adjustments }
        #expect(adjustmentCount(full) == 20)
        #expect(showAdjust(full))
        #expect(adjustLimitReached(full))
        #expect(!canAdjust(full))
        #expect(adjustmentCount(with(inv) { $0.lines += adjustments.dropFirst() }) == 19)
        #expect(!showAdjust(detailInvoice(status: "issued")))
        #expect(!canAdjust(detailInvoice(status: "issued")))
        #expect(!adjustLimitReached(detailInvoice(status: "issued", lines: full.lines)))
    }

    @Test func voidActionByStatus() {
        #expect(voidAction(inv) == .hidden)
        #expect(voidAction(detailInvoice(status: "issued")) == .enabled)
        #expect(voidAction(detailInvoice(status: "partially_paid", paid: 500_000)) == .paymentsFirst)
        #expect(voidAction(detailInvoice(status: "pending_confirmation", paid: 500_000)) == .paymentsFirst)
        #expect(voidAction(detailInvoice(status: "pending_confirmation")) == .hidden)
        #expect(voidAction(detailInvoice(status: "paid", paid: 1_200_000)) == .hidden)
        #expect(voidAction(detailInvoice(status: "void")) == .hidden)
        #expect(voidAction(with(detailInvoice(status: "issued")) { $0.carriedAmount = 100_000 }) == .hidden)
        #expect(voidAction(detailInvoice(status: "issued", lines: [line("c", "carry_over", 100_000)])) == .hidden)
    }

    @Test func adjustInputValidation() {
        #expect(adjustProblems(amount: "", description: " ", reason: "") == [.amount: .required, .description: .required, .reason: .required])
        #expect(adjustProblems(amount: "0", description: "Mô tả", reason: "Lý do") == [.amount: .required])
        #expect(adjustProblems(amount: "1000000001", description: "Mô tả", reason: "Lý do") == [.amount: .tooLong])
        #expect(adjustProblems(amount: "1000000000", description: "Mô tả", reason: "Lý do").isEmpty)
        #expect(adjustProblems(amount: "100000", description: String(repeating: "a", count: 201), reason: "Lý do") == [.description: .tooLong])
        #expect(adjustProblems(amount: "100000", description: "Mô tả", reason: String(repeating: "a", count: 301)) == [.reason: .tooLong])
        // Đếm UTF-16 như server: emoji = 2 đơn vị.
        #expect(adjustProblems(amount: "100000", description: String(repeating: "😀", count: 100), reason: "Lý do").isEmpty)
        #expect(adjustProblems(amount: "100000", description: String(repeating: "😀", count: 101), reason: "Lý do") == [.description: .tooLong])
        // Khoảng trắng hai đầu không tính.
        #expect(adjustProblems(amount: "100000", description: "  " + String(repeating: "a", count: 200) + "  ", reason: "Lý do").isEmpty)
        #expect(parseAmount("100.000") == 100_000)
        #expect(parseAmount("") == nil)
    }

    @Test func adjustAndVoidBodies() throws {
        #expect(adjustmentRequest(.discount, amount: 100_000, description: " Giảm học phí ", reason: " Giảm trừ anh chị em ")
            == AdjustmentRequest(amount: -100_000, description: "Giảm học phí", adjustmentReason: "Giảm trừ anh chị em", kind: "manual_adjustment"))
        #expect(adjustmentRequest(.surcharge, amount: 50_000, description: "Tài liệu", reason: "Phụ thu tài liệu")
            == AdjustmentRequest(amount: 50_000, description: "Tài liệu", adjustmentReason: "Phụ thu tài liệu", kind: "surcharge"))
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let adjust = String(data: try encoder.encode(adjustmentRequest(.discount, amount: 100_000, description: "Giảm", reason: "Học bổng")), encoding: .utf8)
        #expect(adjust == #"{"adjustmentReason":"Học bổng","amount":-100000,"description":"Giảm","kind":"manual_adjustment"}"#)
        let void = String(data: try encoder.encode(VoidInvoiceRequest(reason: "Sai số buổi")), encoding: .utf8)
        #expect(void == #"{"reason":"Sai số buổi"}"#)
    }

    @Test func writeErrors() {
        #expect(invoiceWriteError(APIError(kind: .offline)) == .network)
        #expect(invoiceWriteError(APIError(kind: .timeout)) == .network)
        #expect(invoiceWriteError(APIError(kind: .http, status: 502)) == .network)
        #expect(invoiceWriteError(APIError(kind: .http, status: 409, code: "INVOICE_IMMUTABLE")) == .immutable)
        #expect(invoiceWriteError(APIError(kind: .http, status: 409, code: "CONFLICT_STALE")) == .stale)
        #expect(invoiceWriteError(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")) == .inProgress)
        #expect(invoiceWriteError(APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")) == .validation)
        #expect(invoiceWriteError(APIError(kind: .http, status: 429, code: "RATE_LIMITED")) == .rateLimited)
        #expect(invoiceWriteError(APIError(kind: .http, status: 404, code: "NOT_FOUND")) == .notFound)
        #expect(invoiceWriteError(APIError(kind: .http, status: 422, code: "IDEMPOTENCY_KEY_REUSED")) == .generic)
        #expect(invoiceWriteError(APIError(kind: .invalidResponse)) == .network)
    }

    @Test func fieldErrorsOf422() {
        var e = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        e.fieldErrors = ["amount": ["x"], "adjustmentReason": ["x"], "other": ["x"]]
        #expect(adjustFieldErrors(e) == [.amount: .invalid, .reason: .invalid])
        #expect(adjustFieldErrors(APIError(kind: .offline)).isEmpty)
    }
}

/// Cùng ca kiểm thử với `InvoiceDetailViewModelTest` bên Android.
@MainActor
struct TeacherInvoiceModelTests {
    private final class Changed { var ids: [String] = [] }

    private func loaded(_ source: FakeFeesSource, _ changed: Changed = Changed()) async -> TeacherInvoiceModel {
        let model = TeacherInvoiceModel(source: source, invoiceId: "i0", connectivity: FakeOnline()) { changed.ids.append($0.id) }
        await model.load()
        return model
    }

    private func fill(_ m: TeacherInvoiceModel, amount: String = "100000", description: String = "Giảm học phí", reason: String = "Học bổng") {
        m.setAmount(amount)
        m.setDescription(description)
        m.setReason(reason)
    }

    @Test func loadNotFoundAndFailure() async {
        let source = FakeFeesSource()
        let ok = await loaded(source)
        #expect(ok.invoice?.id == "i0")
        #expect(!ok.loading)
        source.failInvoice = APIError(kind: .http, status: 404, code: "NOT_FOUND")
        #expect(await loaded(source).notFound)
        source.failInvoice = APIError(kind: .offline)
        #expect(await loaded(source).failed)
    }

    @Test func discountSuccessUpdatesNotifiesAndTellsT10() async {
        let source = FakeFeesSource()
        let changed = Changed()
        let m = await loaded(source, changed)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        #expect(source.adjustBodies == [AdjustmentRequest(amount: -100_000, description: "Giảm học phí", adjustmentReason: "Học bổng", kind: "manual_adjustment")])
        #expect(m.invoice?.totalAmount == 1_100_000)
        #expect(m.adjusting == nil)
        #expect(m.notice == .adjusted)
        #expect(changed.ids == ["i0"])
    }

    @Test func surchargeSendsPositiveAndSuggestionFillsText() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        m.openAdjust(.surcharge)
        m.setAmount("50.000")
        m.pickSuggestion("Phụ thu tài liệu")
        #expect(m.description == "Phụ thu tài liệu")
        await m.saveAdjust()
        #expect(source.adjustBodies == [AdjustmentRequest(amount: 50_000, description: "Phụ thu tài liệu", adjustmentReason: "Phụ thu tài liệu", kind: "surcharge")])
    }

    @Test func pastedAmountWithDecimalsOrTooLong() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        m.openAdjust(.discount)
        m.pickSuggestion("Giảm học phí")
        m.setAmount("10000000000")
        await m.saveAdjust()
        #expect(m.problems == [.amount: .tooLong])
        #expect(source.adjustBodies.isEmpty)
        m.setAmount("500.000,00")
        await m.saveAdjust()
        #expect(source.adjustBodies.map(\.amount) == [-500_000])
    }

    @Test func invalidInputDoesNotCallApi() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        m.openAdjust(.discount)
        await m.saveAdjust()
        #expect(source.adjustBodies.isEmpty)
        #expect(Set(m.problems.keys) == [.amount, .description, .reason])
        m.setAmount("5")
        #expect(m.problems[.amount] == nil)
    }

    @Test func immutableClosesSheetNotifiesAndReloads() async {
        let source = FakeFeesSource()
        source.adjustQueue = [APIError(kind: .http, status: 409, code: "INVOICE_IMMUTABLE")]
        let changed = Changed()
        let m = await loaded(source, changed)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        #expect(m.adjusting == nil)
        #expect(m.notice == .failed(.immutable))
        #expect(source.invoiceCalls == 2)
        #expect(changed.ids.isEmpty)
    }

    @Test func fieldErrorsShowUnderFieldsKeepSheet() async {
        let source = FakeFeesSource()
        var e = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        e.fieldErrors = ["description": ["x"]]
        source.adjustQueue = [e]
        let m = await loaded(source)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        #expect(m.adjusting == .discount)
        #expect(m.problems == [.description: .invalid])
        #expect(m.notice == nil)
        #expect(source.invoiceCalls == 2)
    }

    @Test func networkKeepsKeyAndSheetReloadsDefiniteAnswerNewKey() async {
        let source = FakeFeesSource()
        source.adjustQueue = [
            APIError(kind: .offline),
            APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS"),
            APIError(kind: .http, status: 429, code: "RATE_LIMITED"),
            APIError(kind: .http, status: 401, code: "UNAUTHENTICATED"),
            APIError(kind: .invalidResponse),
        ]
        let changed = Changed()
        let m = await loaded(source, changed)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        // Báo trong sheet, không qua toast (bị sheet che).
        #expect(m.writeError == .network)
        #expect(m.notice == nil)
        #expect(m.adjusting == .discount)
        #expect(source.invoiceCalls == 2)
        await m.saveAdjust()
        #expect(m.writeError == .inProgress)
        await m.saveAdjust()
        #expect(m.writeError == .rateLimited)
        for _ in 0..<3 { await m.saveAdjust() }
        #expect(m.writeError == nil)
        #expect(m.notice == .adjusted)
        // Lần đầu có thể đã ghi: khóa mới ở bất kỳ lần nào sau đó là giảm trừ hai lần.
        #expect(source.adjustKeys.count == 6)
        #expect(Set(source.adjustKeys).count == 1)
        #expect(changed.ids == ["i0"])
    }

    /// Lưu, hủy nhận 2xx không giải mã được: có thể đã ghi, nên giữ khóa và sheet, tải lại, lưu lại không sinh điều chỉnh thứ hai.
    @Test func undecodableSuccessKeepsKeyAndReloads() async {
        let source = FakeFeesSource()
        source.adjustQueue = [APIError(kind: .invalidResponse)]
        let m = await loaded(source)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        #expect(m.writeError == .network)
        #expect(m.adjusting == .discount)
        #expect(source.invoiceCalls == 2)
        await m.saveAdjust()
        #expect(source.adjustKeys.count == 2)
        #expect(Set(source.adjustKeys).count == 1)

        source.detail = detailInvoice(status: "issued")
        source.voidQueue = [.failure(APIError(kind: .invalidResponse))]
        await m.load()
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        await m.confirmVoid()
        #expect(m.confirmingVoid)
        #expect(m.writeError == .network)
        #expect(source.invoiceCalls == 4)
        await m.confirmVoid()
        #expect(Set(source.voidKeys).count == 1)
        #expect(m.notice == .voided)
    }

    @Test func reappearReloadsButNotWhileWriting() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        await m.reload()
        #expect(source.invoiceCalls == 2)
        m.openAdjust(.discount)
        fill(m)
        let gate = FeesGate()
        source.writeGate = gate
        let saving = Task { await m.saveAdjust() }
        await gate.reached()
        await m.reload()
        #expect(source.invoiceCalls == 2)
        gate.release()
        await saving.value
        #expect(m.invoice?.totalAmount == 1_100_000)
    }

    @Test(.timeLimit(.minutes(1))) func reappearDoesNotReloadWhileVoiding() async {
        let source = FakeFeesSource()
        source.detail = detailInvoice(status: "issued")
        let m = await loaded(source)
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        let gate = FeesGate()
        source.writeGate = gate
        let void = Task { await m.confirmVoid() }
        await gate.reached()
        #expect(m.voiding)
        let calls = source.invoiceCalls
        await m.reload()
        #expect(source.invoiceCalls == calls)
        gate.release()
        await void.value
        #expect(m.notice == .voided)
    }

    /// Quay lại chi tiết hóa đơn mà tải lại lỗi: giữ hóa đơn cũ và báo.
    @Test func reappearReloadFailureKeepsInvoiceAndNotifies() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        source.failInvoice = APIError(kind: .offline)
        await m.reload()
        #expect(m.invoice?.id == "i0")
        #expect(!m.failed)
        #expect(m.notice == .refreshFailed)
        m.noticeShown()
        source.failInvoice = nil
        await m.reload()
        #expect(m.notice == nil)
    }

    @Test func debtRowHiddenForDraftOrMissingStudentId() {
        let inv = with(detailInvoice()) { $0.studentId = "s1" }
        #expect(debtStudentId(inv) == nil)
        #expect(["issued", "void"].map { st in debtStudentId(with(inv) { $0.status = st }) } == ["s1", "s1"])
        #expect(debtStudentId(with(inv) { $0.status = "issued"; $0.studentId = nil }) == nil)
    }

    @Test func networkThenReloadFailsKeepsInvoiceErrorInSheetReopenClears() async {
        let source = FakeFeesSource()
        source.adjustQueue = [APIError(kind: .offline)]
        let m = await loaded(source)
        source.failInvoice = APIError(kind: .offline)
        m.openAdjust(.discount)
        fill(m)
        await m.saveAdjust()
        #expect(source.invoiceCalls == 2)
        #expect(m.invoice?.id == "i0")
        #expect(!m.failed)
        #expect(m.writeError == .network)
        m.dismissAdjust()
        m.openAdjust(.discount)
        #expect(m.writeError == nil)
    }

    @Test(.timeLimit(.minutes(1))) func doubleTapSaveAndVoidSendOnce() async {
        let source = FakeFeesSource()
        let m = await loaded(source)
        m.openAdjust(.discount)
        fill(m)
        var gate = FeesGate()
        source.writeGate = gate
        let save = Task { await m.saveAdjust() }
        while gate.waiting == 0 { await Task.yield() }
        await m.saveAdjust()
        gate.release()
        await save.value
        #expect(source.adjustBodies.count == 1)

        source.detail = detailInvoice(status: "issued")
        await m.load()
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        gate = FeesGate()
        source.writeGate = gate
        let void = Task { await m.confirmVoid() }
        while gate.waiting == 0 { await Task.yield() }
        await m.confirmVoid()
        gate.release()
        await void.value
        #expect(source.voidBodies.count == 1)
    }

    @Test(.timeLimit(.minutes(1))) func lateOldGetDoesNotOverwriteNewWrite() async {
        let source = FakeFeesSource()
        source.adjustQueue = [APIError(kind: .offline)]
        let m = await loaded(source)
        let gate = FeesGate()
        source.invoiceGate = gate
        m.openAdjust(.discount)
        fill(m)
        let first = Task { await m.saveAdjust() }
        while gate.waiting == 0 { await Task.yield() }
        await m.saveAdjust()
        #expect(m.invoice?.totalAmount == 1_100_000)
        gate.release()
        await first.value
        #expect(m.invoice?.totalAmount == 1_100_000)
    }

    @Test func voidNetworkKeepsDialogErrorInsideRetrySameKey() async {
        let source = FakeFeesSource()
        source.detail = detailInvoice(status: "issued")
        source.voidQueue = [.failure(APIError(kind: .offline))]
        let m = await loaded(source)
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        await m.confirmVoid()
        #expect(m.confirmingVoid)
        #expect(m.writeError == .network)
        #expect(m.notice == nil)
        #expect(source.invoiceCalls == 2)
        await m.confirmVoid()
        #expect(source.voidKeys[0] == source.voidKeys[1])
        #expect(m.writeError == nil)
        #expect(m.notice == .voided)
    }

    @Test func voidSuccess() async {
        let source = FakeFeesSource()
        source.detail = detailInvoice(status: "issued")
        let changed = Changed()
        let m = await loaded(source, changed)
        m.askVoid()
        #expect(m.confirmingVoid)
        await m.confirmVoid()
        #expect(m.voidProblem == .required)
        #expect(source.voidBodies.isEmpty)
        m.chooseVoid(.voidOnly)
        m.setVoidReason(" Sai số buổi ")
        await m.confirmVoid()
        #expect(source.voidBodies == [VoidInvoiceRequest(reason: "Sai số buổi")])
        #expect(m.invoice?.status == "void")
        #expect(!m.confirmingVoid)
        #expect(m.notice == .voided)
        #expect(changed.ids == ["i0"])
    }

    @Test func voidConflictStaleClosesReloadsNewKey() async {
        let source = FakeFeesSource()
        source.detail = detailInvoice(status: "issued")
        source.voidQueue = [.failure(APIError(kind: .http, status: 409, code: "CONFLICT_STALE"))]
        let m = await loaded(source)
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        await m.confirmVoid()
        #expect(!m.confirmingVoid)
        #expect(m.notice == .failed(.stale))
        #expect(source.invoiceCalls == 2)
        m.askVoid()
        m.chooseVoid(.voidOnly)
        m.setVoidReason("Sai số buổi")
        await m.confirmVoid()
        #expect(source.voidKeys[0] != source.voidKeys[1])
        #expect(m.notice == .voided)
    }

    @Test func draftCannotVoidIssuedCannotAdjust() async {
        let source = FakeFeesSource()
        let draft = await loaded(source)
        draft.askVoid()
        #expect(!draft.confirmingVoid)
        source.detail = detailInvoice(status: "issued")
        let issued = await loaded(source)
        issued.openAdjust(.discount)
        #expect(issued.adjusting == nil)
    }

    @Test func t10HighlightsChangedRowAndReloadsChipClears() async {
        let source = FakeFeesSource()
        let fees = FeesModel(source: source)
        await fees.refresh()
        let before = source.periodsCalls
        await fees.markChanged(TeacherInvoiceDTO(id: "i1", periodMonth: "2026-11-01", status: "draft", studentName: "Học viên Hai", totalAmount: 600_000, dueDate: "2026-12-05"))
        #expect(fees.highlightId == "i1")
        #expect(source.periodsCalls == before + 1)
        await fees.select(.draft)
        #expect(fees.highlightId == nil)
    }
}
