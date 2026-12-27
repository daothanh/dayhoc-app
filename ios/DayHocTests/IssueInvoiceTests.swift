import Foundation
import Testing
@testable import DayHoc

private let totalChangedError: APIError = {
    var e = APIError(kind: .http, status: 409, code: "CONFLICT_STALE")
    e.reason = "total_changed"
    return e
}()

/// Bản nháp thường của kỳ; tổng = max(0, Σ dòng) như server.
private func draft(_ lines: InvoiceLineDTO..., change: (inout TeacherInvoiceDTO) -> Void = { _ in }) -> TeacherInvoiceDTO {
    let lines = lines.isEmpty ? [line("s", "session", 1_600_000)] : lines
    var inv = TeacherInvoiceDTO(
        id: "i0", periodMonth: "2026-12-01", status: "draft", studentName: "Học viên Một", totalAmount: max(0, lines.map(\.amount).reduce(0, +)),
        dueDate: "2027-01-10", lines: lines, periodId: "p1"
    )
    change(&inv)
    return inv
}

private func covered() -> TeacherInvoiceDTO { draft(line("s", "session", 700_000), line("c", "carry_over", -700_000)) }

/// Khoản thu tháng 1 vừa đúng bằng 2 buổi tháng 12 sửa thành vắng có phép.
private func adjustedToZero(_ issuable: Bool?) -> TeacherInvoiceDTO {
    draft(line("s", "session", 400_000), line("a", "prev_adjustment", -400_000)) { $0.issuable = issuable }
}

/// Chốt từng hóa đơn nháp (Đợt 2, mục G): cùng ca kiểm thử với `IssueInvoiceRulesTest` bên Android.
struct IssueInvoiceRulesTests {
    @Test func buttonOnPlainDraftFollowsThreeModes() {
        #expect(showIssue(draft()))
        #expect(showIssue(covered()))
        // Không phát sinh: không nút, kể cả khi có dòng nợ kỳ trước (server trả tổng 0).
        #expect(!showIssue(draft(line("s", "session", 0))))
        #expect(!showIssue(draft(line("c", "carry_over", 300_000)) { $0.totalAmount = 0 }))
        #expect(!showIssue(draft { $0.status = "issued" }))
        #expect(!showIssue(draft { $0.periodId = nil }))
        // Hóa đơn thay thế giữ nút khóa kèm lý do.
        #expect(showIssue(replacementInvoice(line("s", "session", 0))))
    }

    @Test func issuableFromServerWinsOldServerFallsBackToLines() {
        #expect(issueMode(adjustedToZero(true)) == .settle)
        #expect(showIssue(adjustedToZero(true)))
        var paid = adjustedToZero(true)
        paid.status = "paid"
        #expect(!showIssue(paid))
        #expect(issueMode(adjustedToZero(false)) == .blocked)
        #expect(issueMode(adjustedToZero(nil)) == .blocked)
        // Bù trừ hết nhưng còn nợ kỳ trước: vẫn phải thu.
        let debt = draft(line("s", "session", 400_000), line("a", "prev_adjustment", -400_000), line("c", "carry_over", 300_000)) { $0.issuable = true }
        #expect(issueMode(debt) == .send)
        #expect(issueMode(draft { $0.issuable = false }) == .blocked)
        #expect(issueMode(draft()) == .send)
    }

    @Test(arguments: [(#","issuable":true"#, true), (#","issuable":false"#, false), ("", nil)] as [(String, Bool?)])
    func readsIssuableOnInvoiceAndSummary(extra: String, expected: Bool?) throws {
        let invoice = #"{"id":"i0","periodMonth":"2027-01-01","status":"draft","studentName":"Học viên Một","totalAmount":0,"paidAmount":0,"carriedAmount":0,"remainingAmount":0,"dueDate":"2027-02-05","lines":[]\#(extra)}"#
        #expect(try JSONDecoder().decode(TeacherInvoiceDTO.self, from: Data(invoice.utf8)).issuable == expected)
        let row = #"{"id":"i0","status":"draft","studentId":"s0","studentName":"Học viên Một","totalAmount":0\#(extra)}"#
        #expect(try JSONDecoder().decode(InvoiceSummaryDTO.self, from: Data(row.utf8)).issuable == expected)
    }

    @Test func onlyTotalChangedOfConflictStale() {
        #expect(totalChanged(totalChangedError))
        #expect(!totalChanged(APIError(kind: .http, status: 409, code: "CONFLICT_STALE")))
        var other = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        other.reason = "total_changed"
        #expect(!totalChanged(other))
        #expect(!totalChanged(APIError(kind: .offline)))
        // `reason` đọc từ body lỗi.
        let body = #"{"code":"CONFLICT_STALE","message":"","requestId":"r","details":{"reason":"total_changed","totalAmount":1440000}}"#
        #expect(totalChanged(APIError(status: 409, body: Data(body.utf8), retryAfterHeader: nil)))
    }

    @Test func bodyCarriesConfirmedTotalEvenZeroWholePeriodHasNone() throws {
        func body(_ r: IssueRequest) throws -> NSDictionary {
            try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(r)) as? NSDictionary)
        }
        #expect(try body(IssueRequest(invoiceIds: ["i0"], expectedTotalAmount: 1_600_000)) == ["invoiceIds": ["i0"], "expectedTotalAmount": 1_600_000])
        #expect(try body(IssueRequest(invoiceIds: ["i0"], expectedTotalAmount: 0)) == ["invoiceIds": ["i0"], "expectedTotalAmount": 0])
        #expect(try body(IssueRequest(invoiceIds: nil)) == ["invoiceIds": NSNull()])
    }

    @Test func noticeTextNamesStudentReplacementKeepsItsOwn() {
        #expect(teacherInvoiceNoticeText(.issueSent, draft()) == "Đã gửi hóa đơn của Học viên Một")
        #expect(teacherInvoiceNoticeText(.issueSettled, draft()) == "Đã chốt hóa đơn của Học viên Một. Phụ huynh không phải trả thêm.")
        #expect(teacherInvoiceNoticeText(.issueSent, replacementInvoice()) == "Đã gửi hóa đơn thay thế kèm VietQR")
        #expect(teacherInvoiceNoticeText(.issueFailed(.payoutMissing), draft()) == nil)
    }
}

/// Cùng ca kiểm thử với `IssueInvoiceViewModelTest` bên Android.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct IssueInvoiceModelTests {
    private final class Changed { var statuses: [String] = [] }

    private let source = FakeFeesSource()
    private let changed = Changed()
    private let online = FakeOnline()

    private func open(_ inv: TeacherInvoiceDTO = draft()) async -> TeacherInvoiceModel {
        source.detail = inv
        let m = TeacherInvoiceModel(source: source, invoiceId: "i0", connectivity: online) { [changed] in changed.statuses.append($0.status) }
        await m.load()
        return m
    }

    private func confirm(_ m: TeacherInvoiceModel, _ result: Result<IssueResultDTO, APIError>, after: () -> Void = {}) async {
        await m.askIssue()
        #expect(m.confirmingIssue)
        source.issueQueue = [result]
        after()
        await m.issue()
        // Bấm đúp: hộp thoại đã đóng nên không gửi nữa.
        await m.issue()
    }

    private func sent(_ total: Int) -> Result<IssueResultDTO, APIError> { .success(IssueResultDTO(issuedCount: 1, totalAmount: total)) }
    private let changedTotal: Result<IssueResultDTO, APIError> = .failure(totalChangedError)
    private let payoutMissing: Result<IssueResultDTO, APIError> = .failure(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING"))

    @Test func issuesOneDraftWithConfirmedTotalOnceAndTellsT10() async {
        let m = await open()
        #expect(m.canIssue)
        await confirm(m, sent(1_600_000)) { source.detail = draft { $0.status = "issued" } }
        #expect(source.issuePeriods == ["p1"])
        #expect(source.issueBodies == [IssueRequest(invoiceIds: ["i0"], expectedTotalAmount: 1_600_000)])
        #expect(m.notice == .issueSent)
        #expect(m.invoice?.status == "issued")
        #expect(changed.statuses == ["issued"])
    }

    @Test func zeroByCreditSettlesWithZero() async {
        let m = await open(covered())
        await confirm(m, sent(0)) { source.failInvoice = APIError(kind: .offline) }
        #expect(source.issueBodies == [IssueRequest(invoiceIds: ["i0"], expectedTotalAmount: 0)])
        #expect(m.notice == .issueSettled)
        #expect(m.invoice?.status == "paid")
    }

    @Test func zeroByPreviousAdjustmentSettlesWhenServerAllows() async {
        let m = await open(adjustedToZero(true))
        #expect(m.canIssue)
        await confirm(m, sent(0)) {
            source.detail = adjustedToZero(false)
            source.detail.status = "paid"
        }
        #expect(source.issueBodies == [IssueRequest(invoiceIds: ["i0"], expectedTotalAmount: 0)])
        #expect(m.notice == .issueSettled)
        #expect(!m.canIssue)
    }

    @Test func tapWhenIssuedElsewhereOnlyNotifiesNotTotalChanged() async {
        let m = await open()
        source.detail = draft(line("s", "session", 1_440_000)) { ($0.status, $0.issuable) = ("issued", false) }
        await m.askIssue()
        #expect(!m.confirmingIssue)
        #expect(m.notice == .issueNotDraft)
        #expect(m.changedFrom == nil)
    }

    @Test func zeroWithoutPayoutStaysDraftThenNewKey() async {
        let m = await open(covered())
        await confirm(m, payoutMissing)
        #expect(m.notice == .issueFailed(.payoutMissing))
        #expect(m.invoice?.status == "draft")
        #expect(m.canIssue)
        await confirm(m, sent(0))
        #expect(source.issueKeys[0] != source.issueKeys[1])
        #expect(m.notice == .issueSettled)
    }

    @Test func nothingIncurredCannotIssueZeroAmountReloads() async throws {
        let m = await open(draft(line("s", "session", 0)))
        await m.askIssue()
        #expect(!m.confirmingIssue)
        let other = await open()
        let skipped = IssueSkippedDTO(invoiceId: "i0", studentName: "Học viên Một", reason: "ZERO_AMOUNT")
        await confirm(other, .success(IssueResultDTO(issuedCount: 0, skipped: [skipped], totalAmount: 0))) { source.detail = draft(line("s", "session", 0)) }
        #expect(other.notice == .issueZeroAmount)
        #expect(!showIssue(try #require(other.invoice)))
    }

    @Test func totalChangedDoesNotIssueShowsNewTotalThenNewKey() async {
        let m = await open()
        await confirm(m, changedTotal) { source.detail = draft(line("s", "session", 1_440_000)) }
        #expect(source.issueBodies.count == 1)
        #expect(!m.confirmingIssue)
        #expect(!m.issuing)
        #expect(m.notice == nil)
        #expect(m.totalChanged)
        #expect(m.changedFrom == 1_600_000)
        #expect(m.invoice?.totalAmount == 1_440_000)
        #expect(m.canIssue)
        await confirm(m, sent(1_440_000)) { source.detail = draft(line("s", "session", 1_440_000)) { $0.status = "issued" } }
        #expect(source.issueBodies[1].expectedTotalAmount == 1_440_000)
        #expect(source.issueKeys[0] != source.issueKeys[1])
        #expect(!m.totalChanged)
        #expect(m.notice == .issueSent)
    }

    @Test func newTotalFailsLocksButtonRetryShowsIt() async {
        let m = await open()
        await confirm(m, changedTotal) { source.failInvoice = APIError(kind: .offline) }
        #expect(m.newTotalFailed)
        #expect(m.totalChanged)
        #expect(!m.canIssue)
        await m.askIssue()
        #expect(!m.confirmingIssue)
        await m.loadNewTotal()
        #expect(m.newTotalFailed)
        #expect(!m.checkingIssue)
        source.failInvoice = nil
        source.detail = draft(line("s", "session", 1_440_000))
        await m.loadNewTotal()
        #expect(!m.newTotalFailed)
        #expect(m.changedFrom == 1_600_000)
        #expect(m.canIssue)
    }

    @Test func newTotalFollowsThreeModesIssuedElsewhereNotifies() async throws {
        let settle = await open()
        await confirm(settle, changedTotal) { source.detail = covered() }
        #expect(issueMode(try #require(settle.invoice)) == .settle)
        #expect(settle.canIssue)
        let blocked = await open()
        await confirm(blocked, changedTotal) { source.detail = draft(line("s", "session", 0)) }
        #expect(blocked.totalChanged)
        #expect(!blocked.canIssue)
        let issued = await open()
        await confirm(issued, changedTotal) { source.detail = draft { $0.status = "issued" } }
        #expect(issued.notice == .issueNotDraft)
        // Tải lại vẫn đúng số cũ: không có số mới để so.
        let same = await open()
        await confirm(same, changedTotal)
        #expect(!same.totalChanged)
        #expect(same.notice == .issueFailed(.stale))
    }

    @Test func tapWhenTotalJustBecameZeroRemembersOldTotal() async {
        let m = await open()
        source.detail = draft(line("s", "session", 0))
        await m.askIssue()
        #expect(!m.confirmingIssue)
        #expect(m.changedFrom == 1_600_000)
    }

    @Test func lostReplyKeepsKeyRefusalGetsNewKey() async {
        let m = await open()
        await confirm(m, .failure(APIError(kind: .timeout)))
        #expect(m.notice == .issueUnknown(settle: false))
        await confirm(m, payoutMissing)
        #expect(source.issueKeys[0] == source.issueKeys[1])
        #expect(m.notice == .issueFailed(.payoutMissing))
        await confirm(m, sent(1_600_000))
        #expect(source.issueKeys[1] != source.issueKeys[2])
        #expect(m.notice == .issueSent)
    }

    @Test func lostReplyButIssuedIsSeenAfterReload() async {
        let m = await open()
        await confirm(m, .failure(APIError(kind: .offline))) { source.detail = draft { $0.status = "issued" } }
        #expect(m.invoice?.status == "issued")
        #expect(changed.statuses.count == 1)
        #expect(!m.canIssue)
    }

    @Test func ownDiscountAfterTotalChangedClearsBanner() async {
        let m = await open()
        await confirm(m, changedTotal) { source.detail = draft(line("s", "session", 1_440_000)) }
        #expect(m.totalChanged)
        m.openAdjust(.discount)
        m.setAmount("40000")
        m.setDescription("Giảm")
        m.setReason("Học bổng")
        await m.saveAdjust()
        #expect(m.invoice?.totalAmount == 1_400_000)
        #expect(m.changedFrom == nil)
        #expect(!m.totalChanged)
    }

    @Test func reloadDoesNotChangeNumberInOpenDialog() async {
        let m = await open()
        // Lượt tải cũ còn bay khi chạm chốt cũng không được đè số trong hộp.
        let gate = FeesGate()
        source.invoiceGate = gate
        let old = Task { await m.reload() }
        await gate.reached()
        source.invoiceGate = nil
        await m.askIssue()
        #expect(m.confirmingIssue)
        source.detail = draft(line("s", "session", 1_440_000))
        let calls = source.invoiceCalls
        await m.reload()
        gate.release()
        await old.value
        #expect(source.invoiceCalls == calls)
        #expect(m.invoice?.totalAmount == 1_600_000)
        source.issueQueue = [changedTotal]
        await m.issue()
        #expect(source.issueBodies.map(\.expectedTotalAmount) == [1_600_000])
    }

    @Test func offlineLocksButtonOnlineUnlocks() async {
        online.set(false)
        let m = await open()
        #expect(m.offline)
        #expect(!m.canIssue)
        let watcher = Task { await m.watchConnectivity() }
        online.set(true)
        while m.offline { await Task.yield() }
        #expect(m.canIssue)
        watcher.cancel()
    }

    @Test func loadingNewTotalLocksButtonAndAdjustments() async {
        let m = await open()
        await m.askIssue()
        source.issueQueue = [changedTotal]
        source.detail = draft(line("s", "session", 1_440_000))
        let gate = FeesGate()
        source.invoiceGate = gate
        let send = Task { await m.issue() }
        await gate.reached()
        #expect(m.checkingIssue)
        #expect(!m.canIssue)
        m.openAdjust(.discount)
        #expect(m.adjusting == nil)
        gate.release()
        await send.value
        #expect(!m.checkingIssue)
        #expect(m.totalChanged)
    }
}
