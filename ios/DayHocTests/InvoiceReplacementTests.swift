import Foundation
import Testing
@testable import DayHoc

private func refused(_ reason: String?) -> APIError {
    var e = APIError(kind: .http, status: 409, code: "CONFLICT_STALE")
    e.reason = reason
    return e
}

/// Hóa đơn cũ 800.000 đ (8 buổi), đã hủy, thay bằng `i0`.
private func originalInvoice(_ extra: [InvoiceLineDTO] = []) -> TeacherInvoiceDTO {
    TeacherInvoiceDTO(
        id: "a0", periodMonth: "2026-12-01", code: "TH-25K7Q9", status: "void", studentName: "Học viên Một",
        totalAmount: 800_000 + extra.map(\.amount).reduce(0, +), dueDate: "2027-01-10",
        lines: (1...8).map { line("o\($0)", "session", 100_000, date: "2026-12-0\($0)", cls: "Toán 9A") } + extra, replacementInvoiceId: "i0"
    )
}

/// Hóa đơn thay thế `i0` còn nháp; tổng = max(0, Σ dòng) như server.
func replacementInvoice(id: String = "i0", _ lines: InvoiceLineDTO..., status: String = "draft") -> TeacherInvoiceDTO {
    let lines = lines.isEmpty ? [line("s", "session", 700_000)] : lines
    return TeacherInvoiceDTO(
        id: id, periodMonth: "2026-12-01", status: status, studentName: "Học viên Một", totalAmount: max(0, lines.map(\.amount).reduce(0, +)),
        dueDate: "2027-01-10", lines: lines, periodId: "p-old", replacesInvoiceId: "a0"
    )
}

/// Hủy kèm hóa đơn thay thế (backend#239): cùng ca kiểm thử với `InvoiceReplacementRulesTest` bên Android.
struct InvoiceReplacementRulesTests {
    @Test func p1VoidBodyWithAndWithoutFlag() throws {
        func body(_ c: VoidChoice) throws -> NSDictionary {
            try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(voidRequest(c, reason: " Sai số buổi "))) as? NSDictionary)
        }
        #expect(try body(.replace) == ["reason": "Sai số buổi", "createReplacementDraft": true])
        #expect(try body(.voidOnly) == ["reason": "Sai số buổi"])
    }

    /// Mã, chữ và chỗ hiện (giữ hộp thoại hay không) theo từng `details.reason`; gộp hai ca luật và chữ của Android.
    @Test func p1SixReasonsUnknownOrMissingUsesCommonText() {
        let expected: [(String?, InvoiceWriteError, String, Bool)] = [
            ("newer_period", .newerPeriod, "Hóa đơn chưa bị hủy. Đã có kỳ học phí mới hơn nên không tạo được hóa đơn thay thế. Bấm Giữ hóa đơn, hoặc chọn Chỉ hủy nếu không thu kỳ này nữa.", true),
            ("nothing_to_bill", .nothingToBill, "Hóa đơn chưa bị hủy. Học sinh không còn khoản phí nào trong kỳ này. Bấm Giữ hóa đơn, hoặc chọn Chỉ hủy nếu không thu kỳ này nữa.", true),
            ("over_limit", .overLimit, "Hóa đơn chưa bị hủy. Tổng mới vượt giới hạn, kiểm tra học phí của lớp.", true),
            ("not_issued", .notIssued, "Hóa đơn chưa bị hủy vì vừa thay đổi (có khoản thu hoặc đang chờ xác nhận). Kiểm tra rồi thử lại.", false),
            ("carry_over", .carryOver, "Hóa đơn chưa bị hủy vì có nợ chuyển kỳ.", false),
            ("already_void", .alreadyVoid, "Hóa đơn này đã hủy trước đó, không tạo được hóa đơn thay thế.", false),
            ("something_new", .stale, "Hóa đơn đã thay đổi (có khoản thu hoặc đã chuyển kỳ). Kiểm tra rồi thử lại.", false),
            (nil, .stale, "Hóa đơn đã thay đổi (có khoản thu hoặc đã chuyển kỳ). Kiểm tra rồi thử lại.", false),
        ]
        for (reason, error, text, keeps) in expected {
            #expect(voidError(refused(reason)) == error)
            #expect(writeErrorText(error, voiding: true) == text)
            #expect(keepsVoidDialog(error) == keeps)
        }
        #expect(voidError(APIError(kind: .invalidResponse)) == .network)
        #expect(voidError(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")) == .inProgress)
    }

    @Test func reasonIsReadFromErrorBody() {
        let body = Data(#"{"code":"CONFLICT_STALE","message":"","requestId":"t","details":{"reason":"newer_period"}}"#.utf8)
        #expect(voidError(APIError(status: 409, body: body, retryAfterHeader: nil)) == .newerPeriod)
    }

    @Test func oldServerWithoutNewFieldsDefaultsToNil() throws {
        let old = #"{"invoice":{"id":"a","periodMonth":"2026-12-01","status":"void","studentName":"Học viên Một","totalAmount":1,"paidAmount":0,"carriedAmount":0,"remainingAmount":0,"dueDate":"2027-01-10","lines":[]}}"#
        let r = try JSONDecoder().decode(VoidInvoiceResultDTO.self, from: Data(old.utf8))
        #expect(r.replacementInvoiceId == nil)
        #expect(r.invoice.periodId == nil)
        #expect(r.invoice.replacesInvoiceId == nil)
        #expect(r.invoice.replacementInvoiceId == nil)
    }

    @Test func sessionOlderThanSevenDaysIsLocked() {
        let inv = detailInvoice(lines: [line("s", "session", 1, date: "2026-12-10"), line("m", "monthly", 1)])
        #expect(!hasLockedSession(inv, today: "2026-12-17"))
        #expect(hasLockedSession(inv, today: "2026-12-18"))
        // Qua cuối tháng, cuối năm.
        let late = detailInvoice(lines: [line("s", "session", 1, date: "2026-12-28")])
        #expect(!hasLockedSession(late, today: "2027-01-04"))
        #expect(hasLockedSession(late, today: "2027-01-05"))
        #expect(!hasLockedSession(detailInvoice(lines: [line("m", "monthly", 1, date: "2026-01-01")]), today: "2026-12-18"))
    }

    @Test func p3ThreeModesByIncurredAndTotal() {
        #expect(issueMode(replacementInvoice()) == .send)
        let covered = replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -1_000_000))
        #expect(covered.totalAmount == 0)
        #expect(incurred(covered) == 700_000)
        #expect(issueMode(covered) == .settle)
        let negative = replacementInvoice(line("s", "session", 100_000), line("p", "prev_adjustment", -150_000))
        #expect(incurred(negative) == -50_000)
        #expect(issueMode(negative) == .settle)
        #expect(issueMode(replacementInvoice(line("s", "session", 100_000), line("p", "prev_adjustment", -100_000))) == .blocked)
        // Chỉ có nợ kỳ trước: tổng > 0 nhưng server vẫn trả ZERO_AMOUNT.
        #expect(issueMode(replacementInvoice(line("c", "carry_over", 300_000))) == .blocked)
    }

    @Test func p3MissingAdjustmentsMatchLineByKindAndAmount() {
        let a = originalInvoice([line("d", "manual_adjustment", -50_000), line("u", "surcharge", 30_000), line("p", "prev_adjustment", -10_000), line("x", "discount", -5_000)])
        func missing(_ b: TeacherInvoiceDTO) -> [String] { missingAdjustments(original: a, replacement: b).map(\.id) }
        #expect(missing(replacementInvoice()) == ["d", "u"])
        #expect(missing(replacementInvoice(line("1", "manual_adjustment", -100_000))) == ["d", "u"])
        #expect(missing(replacementInvoice(line("1", "manual_adjustment", -50_000))) == ["u"])
        #expect(missing(replacementInvoice(line("1", "manual_adjustment", -50_000), line("2", "surcharge", 30_000))).isEmpty)
        // Hai dòng giống nhau ở hóa đơn cũ cần hai dòng ở hóa đơn thay thế.
        let twice = originalInvoice([line("d1", "manual_adjustment", -50_000), line("d2", "manual_adjustment", -50_000)])
        #expect(missingAdjustments(original: twice, replacement: replacementInvoice(line("1", "manual_adjustment", -50_000))).count == 1)
    }

    @Test func p4IssueButtonOnlyOnDraftReplacement() {
        let b = replacementInvoice()
        #expect(showIssue(b))
        #expect(!showIssue(with(b) { $0.status = "issued" }))
        #expect(!showIssue(with(b) { $0.replacesInvoiceId = nil }))
        #expect(!showIssue(with(b) { $0.periodId = nil }))
    }

    @Test func p6DuePassed() {
        #expect(!duePassed("2027-01-10", today: "2027-01-10"))
        #expect(duePassed("2027-01-10", today: "2027-01-11"))
        #expect(!duePassed("sai", today: "2027-01-11"))
    }

    @Test func p3OutcomeChecksSkippedBeforeSuccess() {
        func result(_ issued: Int, _ total: Int, skipped: String? = nil) -> IssueResultDTO {
            IssueResultDTO(issuedCount: issued, skipped: skipped.map { [IssueSkippedDTO(invoiceId: "i0", studentName: "Học viên Một", reason: $0)] } ?? [], totalAmount: total)
        }
        #expect(issueOutcome(result(1, 700_000)) == .sent)
        #expect(issueOutcome(result(1, 0)) == .settled)
        #expect(issueOutcome(result(0, 0, skipped: "ZERO_AMOUNT")) == .zeroAmount)
        #expect(issueOutcome(result(0, 0, skipped: "NOT_DRAFT")) == .notDraft)
        #expect(issueOutcome(result(0, 0, skipped: "something_new")) == .failed)
        #expect(issueOutcome(result(0, 0)) == .failed)
        #expect(issueError(APIError(kind: .invalidResponse)) == .network)
        #expect(issueError(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING")) == .payoutMissing)
    }
}

/// Cùng ca kiểm thử với `InvoiceReplacementViewModelTest` bên Android.
@MainActor
struct InvoiceReplacementModelTests {
    private final class Changed { var ids: [String] = [] }

    private let source = FakeFeesSource()
    private let changed = Changed()

    private func model(replaced: Bool = false) -> TeacherInvoiceModel {
        TeacherInvoiceModel(source: source, invoiceId: "i0", replaced: replaced) { [changed] in changed.ids.append($0.id) }
    }

    private func voiding(_ choice: VoidChoice? = .replace, reason: String = "Sai số buổi") async -> TeacherInvoiceModel {
        source.detail = detailInvoice(status: "issued")
        let m = model()
        await m.load()
        m.askVoid()
        if let choice { m.chooseVoid(choice) }
        m.setVoidReason(reason)
        return m
    }

    private func replacement(_ b: TeacherInvoiceDTO = replacementInvoice(), original: TeacherInvoiceDTO = originalInvoice()) async -> TeacherInvoiceModel {
        source.detail = b
        source.others["a0"] = original
        let m = model()
        await m.load()
        await m.loadOriginal()
        return m
    }

    private func openIssue(_ m: TeacherInvoiceModel) async {
        await m.askIssue()
        #expect(m.confirmingIssue)
    }

    // MARK: Hủy

    @Test func p1NoChoiceOrReasonDoesNotSend() async {
        let m = await voiding(nil, reason: " ")
        await m.confirmVoid()
        #expect(m.voidChoiceMissing)
        #expect(m.voidProblem == .required)
        m.setVoidReason(" ")
        #expect(m.voidProblem == .required)
        m.chooseVoid(.voidOnly)
        #expect(!m.voidChoiceMissing)
        await m.confirmVoid()
        #expect(source.voidBodies.isEmpty)
    }

    @Test(.timeLimit(.minutes(1))) func p2VoidWithReplacementOpensItOnce() async {
        let m = await voiding()
        let gate = FeesGate()
        source.writeGate = gate
        let first = Task { await m.confirmVoid() }
        while gate.waiting == 0 { await Task.yield() }
        await m.confirmVoid()
        gate.release()
        await first.value
        #expect(source.voidBodies == [VoidInvoiceRequest(reason: "Sai số buổi", createReplacementDraft: true)])
        #expect(m.openReplacement == "b1")
        #expect(m.notice == nil)
        #expect(!m.confirmingVoid)
        #expect(changed.ids == ["i0"])
        m.replacementOpened()
        #expect(m.openReplacement == nil)
    }

    @Test func replacedNoticeOnlyWhileDraftAndOnlyOnce() async {
        source.others["a0"] = originalInvoice()
        source.detail = replacementInvoice()
        let draft = model(replaced: true)
        #expect(draft.notice == nil)
        await draft.load()
        #expect(draft.notice == .replaced)
        #expect(teacherInvoiceNoticeText(.replaced) == "Đã hủy hóa đơn cũ. Xem lại hóa đơn thay thế rồi gửi.")
        draft.noticeShown()
        await draft.load()
        #expect(draft.notice == nil)
        source.detail = replacementInvoice(status: "issued")
        let sent = model(replaced: true)
        await sent.load()
        #expect(sent.invoice?.status == "issued")
        #expect(sent.notice == nil)
    }

    @Test func voidOnlyStaysWithoutReplacement() async {
        let m = await voiding(.voidOnly)
        await m.confirmVoid()
        #expect(source.voidBodies == [VoidInvoiceRequest(reason: "Sai số buổi")])
        #expect(m.openReplacement == nil)
        #expect(m.notice == .voided)
    }

    @Test func p2LostResponseReloadSeesVoidClosesDialogShowsLinkTellsT10() async {
        let m = await voiding()
        source.voidQueue = [.failure(APIError(kind: .offline))]
        source.detail = with(detailInvoice(status: "void")) { $0.replacementInvoiceId = "b1" }
        await m.confirmVoid()
        #expect(m.invoice?.replacementInvoiceId == "b1")
        #expect(!m.confirmingVoid)
        #expect(m.openReplacement == nil)
        #expect(changed.ids == ["i0"])
    }

    @Test func p2RetryKeepsKeyChangedChoiceOrReasonGetsNewKey() async {
        let m = await voiding()
        // Lần hai: 2xx không đọc được cũng chưa rõ kết quả.
        source.voidQueue = [.failure(APIError(kind: .offline)), .failure(APIError(kind: .invalidResponse)), .failure(APIError(kind: .timeout)), .failure(APIError(kind: .offline))]
        await m.confirmVoid()
        #expect(m.writeError == .network)
        #expect(m.voidChoice == .replace)
        await m.confirmVoid()
        #expect(m.writeError == .network)
        #expect(source.voidKeys[0] == source.voidKeys[1])
        m.chooseVoid(.voidOnly)
        #expect(m.writeError == nil)
        await m.confirmVoid()
        #expect(source.voidKeys[1] != source.voidKeys[2])
        m.setVoidReason("Lý do khác")
        await m.confirmVoid()
        #expect(source.voidKeys[2] != source.voidKeys[3])
    }

    @Test func lostResponseThenVoidOnlyStillOpensExistingReplacement() async {
        let m = await voiding()
        let voided = with(detailInvoice(status: "void")) { $0.replacementInvoiceId = "b1" }
        source.voidQueue = [.failure(APIError(kind: .offline)), .success(VoidInvoiceResultDTO(invoice: voided, replacementInvoiceId: "b1"))]
        await m.confirmVoid()
        m.chooseVoid(.voidOnly)
        await m.confirmVoid()
        #expect(m.openReplacement == "b1")
        #expect(m.notice == nil)
    }

    @Test(arguments: ["newer_period", "nothing_to_bill", "over_limit"])
    func p1ThreeReasonsKeepDialogChangingChoiceClearsErrorAndVoids(reason: String) async {
        let m = await voiding()
        source.voidQueue = [.failure(refused(reason))]
        let calls = source.invoiceCalls
        await m.confirmVoid()
        #expect(m.confirmingVoid)
        #expect(m.writeError == voidError(refused(reason)))
        #expect(m.voidReason == "Sai số buổi")
        #expect(source.invoiceCalls == calls)
        m.chooseVoid(.voidOnly)
        #expect(m.writeError == nil)
        await m.confirmVoid()
        #expect(m.notice == .voided)
    }

    @Test(arguments: ["not_issued", "carry_over", "already_void", "something_new", nil])
    func p1OtherReasonsCloseDialogNotifyReload(reason: String?) async {
        let m = await voiding()
        source.voidQueue = [.failure(refused(reason))]
        let calls = source.invoiceCalls
        await m.confirmVoid()
        #expect(!m.confirmingVoid)
        #expect(m.notice == .failed(voidError(refused(reason))))
        #expect(source.invoiceCalls == calls + 1)
    }

    @Test func oldServer422OnFlagShowsInDialogNotOnReasonVoidOnlyWorks() async {
        let m = await voiding()
        var flag = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        flag.fieldErrors = ["createReplacementDraft": ["x"]]
        var reason = flag
        reason.fieldErrors = ["reason": ["x"]]
        source.voidQueue = [.failure(flag), .failure(reason)]
        await m.confirmVoid()
        #expect(m.confirmingVoid)
        #expect(m.writeError == .generic)
        #expect(m.voidProblem == nil)
        await m.confirmVoid()
        #expect(m.voidProblem == .invalid)
        m.chooseVoid(.voidOnly)
        await m.confirmVoid()
        #expect(m.notice == .voided)
    }

    // MARK: Hóa đơn thay thế

    @Test(.timeLimit(.minutes(1))) func p3LoadingOriginalLocksButtonThenComparesAndListsManualLines() async {
        let gate = FeesGate()
        source.otherGate = gate
        source.detail = replacementInvoice()
        source.others["a0"] = originalInvoice([line("d", "manual_adjustment", -50_000), line("u", "surcharge", 30_000)])
        let m = model()
        await m.load()
        #expect(m.originalPending)
        #expect(!m.canIssue)
        await m.askIssue()
        #expect(!m.confirmingIssue)
        #expect(source.invoiceCalls == 1)
        gate.release()
        await m.loadOriginal()
        #expect(m.canIssue)
        #expect(m.original?.totalAmount == 780_000)
        #expect(m.missing.count == 2)
    }

    @Test func p3DifferentAmountStillRemindsExactAmountClears() async {
        let m = await replacement(original: originalInvoice([line("d", "manual_adjustment", -50_000)]))
        for (amount, left) in [("100000", 1), ("50000", 0)] {
            m.openAdjust(.discount)
            m.setAmount(amount)
            m.setDescription("Giảm")
            m.setReason("Học bổng")
            await m.saveAdjust()
            #expect(m.missing.count == left)
        }
    }

    @Test(.timeLimit(.minutes(1))) func p3OriginalFailsStillIssuableRetryCompares() async {
        source.failOther = APIError(kind: .offline)
        let m = await replacement()
        #expect(m.originalFailed)
        #expect(m.canIssue)
        await openIssue(m)
        m.dismissIssue()
        source.failOther = nil
        let gate = FeesGate()
        source.otherGate = gate
        let retry = Task { await m.loadOriginal() }
        while gate.waiting == 0 { await Task.yield() }
        #expect(!m.canIssue)
        gate.release()
        await retry.value
        #expect(m.original?.id == "a0")
        #expect(m.canIssue)
    }

    @Test(.timeLimit(.minutes(1))) func p4IssueSendsPeriodAndInvoiceDoubleTapSendsOnce() async {
        let m = await replacement()
        var gate = FeesGate()
        source.invoiceGate = gate
        let check = Task { await m.askIssue() }
        while gate.waiting == 0 { await Task.yield() }
        #expect(m.checkingIssue)
        await m.askIssue()
        gate.release()
        await check.value
        #expect(source.invoiceCalls == 2)
        #expect(m.confirmingIssue)
        #expect(source.issueBodies.isEmpty)

        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 700_000))]
        gate = FeesGate()
        source.writeGate = gate
        let send = Task { await m.issue() }
        while gate.waiting == 0 { await Task.yield() }
        #expect(m.issuing)
        await m.issue()
        source.detail = with(replacementInvoice(status: "issued")) { $0.code = "TH-25K7Q9" }
        gate.release()
        await send.value
        #expect(source.issuePeriods == ["p-old"])
        #expect(source.issueBodies == [IssueRequest(invoiceIds: ["i0"])])
        #expect(m.notice == .replacementSent)
        #expect(m.invoice?.code == "TH-25K7Q9")
        #expect(changed.ids == ["i0"])
    }

    /// Màn hiện lại (`reload`) lúc đang hỏi chốt hoặc đang chốt: không tải, bản cũ về muộn sẽ đè kết quả.
    @Test(.timeLimit(.minutes(1))) func reappearDoesNotReloadWhileConfirmingOrIssuing() async {
        let m = await replacement()
        await openIssue(m)
        var calls = source.invoiceCalls
        await m.reload()
        #expect(source.invoiceCalls == calls)
        #expect(m.confirmingIssue)

        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 700_000))]
        let gate = FeesGate()
        source.writeGate = gate
        let send = Task { await m.issue() }
        await gate.reached()
        #expect(m.issuing)
        calls = source.invoiceCalls
        await m.reload()
        #expect(source.invoiceCalls == calls)
        gate.release()
        await send.value
        #expect(m.notice == .replacementSent)
        await m.reload()
        #expect(source.invoiceCalls > calls)
    }

    @Test func issuedButReloadFailsNoLongerDraft() async {
        let m = await replacement()
        await openIssue(m)
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 700_000))]
        source.failInvoice = APIError(kind: .offline)
        await m.issue()
        #expect(m.invoice?.status == "issued")
        #expect(!m.canIssue)
    }

    /// Riêng iOS: `.task` tải lại khi quay về từ hóa đơn cũ, có thể trùng lúc đang chốt.
    @Test(.timeLimit(.minutes(1))) func lateOldGetDoesNotOverwriteIssued() async {
        let m = await replacement()
        await openIssue(m)
        let write = FeesGate(), read = FeesGate()
        source.writeGate = write
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 700_000))]
        let send = Task { await m.issue() }
        while write.waiting == 0 { await Task.yield() }
        source.invoiceGate = read
        let old = Task { await m.load() }
        while read.waiting == 0 { await Task.yield() }
        source.invoiceGate = nil
        source.detail = replacementInvoice(status: "issued")
        write.release()
        await send.value
        read.release()
        await old.value
        #expect(m.invoice?.status == "issued")
        #expect(changed.ids == ["i0"])
    }

    @Test func p3ZeroTotalWithIncurredSettles() async {
        let m = await replacement(replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        await openIssue(m)
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 0))]
        source.failInvoice = APIError(kind: .offline)
        await m.issue()
        #expect(m.notice == .replacementSettled)
        #expect(m.invoice?.status == "paid")
    }

    @Test func p3NothingIncurredLocksButton() async {
        let m = await replacement(replacementInvoice(line("s", "session", 0)))
        #expect(!m.canIssue)
        await m.askIssue()
        #expect(!m.confirmingIssue)
    }

    @Test func p3AskIssueReloadsFirstDialogFollowsNewNumbers() async throws {
        let m = await replacement(replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -700_000)))
        // Tổng đổi 0 → 200.000 đ: hộp gửi kèm VietQR.
        source.detail = replacementInvoice(line("s", "session", 700_000), line("c", "carry_over", -500_000))
        await openIssue(m)
        #expect(issueMode(try #require(m.invoice)) == .send)
        m.dismissIssue()
        // Phát sinh thành 0: không mở.
        source.detail = replacementInvoice(line("s", "session", 700_000), line("p", "prev_adjustment", -700_000))
        await m.askIssue()
        #expect(!m.confirmingIssue)
        #expect(issueMode(try #require(m.invoice)) == .blocked)
        #expect(m.notice == nil)
        await m.issue()
        #expect(source.issueBodies.isEmpty)
    }

    @Test func p3ReloadFailsOrNotDraftDoesNotOpenOrSend() async {
        let m = await replacement()
        source.failInvoice = APIError(kind: .offline)
        await m.askIssue()
        #expect(m.notice == .refreshFailed)
        #expect(teacherInvoiceNoticeText(.refreshFailed) == "Không làm mới được, thử lại sau.")
        #expect(!m.confirmingIssue)
        #expect(m.canIssue)
        source.failInvoice = nil
        source.detail = replacementInvoice(status: "issued")
        await m.askIssue()
        #expect(m.notice == .issueNotDraft)
        #expect(!m.confirmingIssue)
        #expect(changed.ids == ["i0"])
        #expect(source.issueBodies.isEmpty)
    }

    @Test func p3SkippedIsNotSuccessReloads() async {
        for (reason, notice) in [("ZERO_AMOUNT", TeacherInvoiceNotice.issueZeroAmount), ("NOT_DRAFT", .issueNotDraft)] {
            let m = await replacement()
            await openIssue(m)
            source.issueQueue = [.success(IssueResultDTO(issuedCount: 0, skipped: [IssueSkippedDTO(invoiceId: "i0", studentName: "Học viên Một", reason: reason)], totalAmount: 0))]
            let calls = source.invoiceCalls
            await m.issue()
            #expect(m.notice == notice)
            #expect(source.invoiceCalls == calls + 1)
            #expect(m.invoice?.status == "draft")
        }
        #expect(changed.ids.isEmpty)
    }

    @Test func issueNetworkReloadsKeepsKeyChangedLinesGetNewKey() async {
        let m = await replacement()
        func send(_ error: APIError) async {
            await openIssue(m)
            source.issueQueue = [.failure(error)]
            await m.issue()
        }
        let calls = source.invoiceCalls
        await send(APIError(kind: .offline))
        #expect(m.notice == .issueUnknown(settle: false))
        #expect(source.invoiceCalls == calls + 2)
        await send(APIError(kind: .invalidResponse))
        #expect(m.notice == .issueUnknown(settle: false))
        #expect(source.issueKeys[0] == source.issueKeys[1])
        source.detail = replacementInvoice(line("s", "session", 700_000), line("u", "surcharge", 50_000))
        await send(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING"))
        #expect(source.issueKeys[1] != source.issueKeys[2])
        #expect(m.notice == .issueFailed(.payoutMissing))
        #expect(m.canIssue)
        // Thêm tài khoản xong chốt lại: server đã từ chối hẳn nên là khóa mới.
        await openIssue(m)
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, totalAmount: 750_000))]
        await m.issue()
        #expect(source.issueKeys[2] != source.issueKeys[3])
        #expect(m.notice == .replacementSent)
    }

    @Test func reloadSeesNewLinesTellsT10() async {
        let m = await replacement()
        #expect(changed.ids.isEmpty)
        source.detail = replacementInvoice(line("s", "session", 700_000), line("u", "surcharge", 50_000))
        await m.load()
        #expect(changed.ids == ["i0"])
        await m.load()
        #expect(changed.ids == ["i0"])
    }

    @Test func cannotIssueWhileAdjustSheetOpenThenSaveUnlocksButton() async {
        let m = await replacement()
        m.openAdjust(.surcharge)
        let calls = source.invoiceCalls
        await m.askIssue()
        #expect(source.invoiceCalls == calls)
        #expect(!m.checkingIssue)
        #expect(!m.confirmingIssue)
        m.setAmount("50000")
        m.setDescription("Tài liệu")
        m.setReason("Phụ thu tài liệu")
        await m.saveAdjust()
        #expect(!m.checkingIssue)
        #expect(!m.confirmingIssue)
        #expect(m.adjusting == nil)
        #expect(m.canIssue)
    }

    /// Riêng iOS: lưu mất phản hồi, tải lại thấy đủ 20 dòng nên sheet tự ẩn; nút chốt không bị khóa theo.
    @Test func adjustSheetHiddenByReloadDoesNotLockIssue() async {
        let m = await replacement()
        m.openAdjust(.surcharge)
        m.setAmount("50000")
        m.setDescription("Tài liệu")
        m.setReason("Phụ thu tài liệu")
        source.adjustQueue = [APIError(kind: .offline)]
        source.detail.lines = [line("s", "session", 700_000)] + (1...20).map { line("u\($0)", "surcharge", 1_000) }
        await m.saveAdjust()
        #expect(m.invoice.map(canAdjust) == false)
        #expect(m.canIssue)
    }

    @Test(.timeLimit(.minutes(1))) func cannotOpenAdjustWhileCheckingOrIssuing() async {
        let m = await replacement()
        let read = FeesGate(), write = FeesGate()
        source.invoiceGate = read
        let check = Task { await m.askIssue() }
        while read.waiting == 0 { await Task.yield() }
        m.openAdjust(.discount)
        #expect(m.adjusting == nil)
        read.release()
        await check.value
        m.openAdjust(.discount)
        #expect(m.adjusting == nil)
        source.writeGate = write
        let send = Task { await m.issue() }
        while write.waiting == 0 { await Task.yield() }
        m.openAdjust(.discount)
        #expect(m.adjusting == nil)
        write.release()
        await send.value
    }
}
