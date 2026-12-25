import Foundation
import Testing
@testable import DayHoc

private func period(status: String = "drafting", draftCount: Int = 3, issuedCount: Int = 0) -> BillingPeriodDTO {
    BillingPeriodDTO(id: "p1", periodMonth: "2026-11-01", closeDate: "2026-11-30", dueDate: "2026-12-05", status: status,
                     draftCount: draftCount, issuedCount: issuedCount, draftTotalAmount: 3_000_000, issuedTotalAmount: 1_000_000)
}

private func skip(_ id: String, _ name: String, _ reason: String) -> IssueSkippedDTO {
    IssueSkippedDTO(invoiceId: id, studentName: name, reason: reason)
}

/// Cùng ca kiểm thử với `FeesRulesTest` bên Android.
struct FeesRulesTests {
    @Test func issueButtonFollowsPeriodState() {
        #expect(issueCount(period()) == 3)
        #expect(canIssue(period(), sending: false))
        #expect(!canIssue(period(), sending: true))
        #expect(issueCount(period(draftCount: 0)) == 0)
        #expect(!canIssue(period(draftCount: 0), sending: false))
        #expect(issueCount(period(status: "closed", draftCount: 2)) == 0)
        #expect(!canIssue(period(status: "closed", draftCount: 2), sending: false))
        #expect(issueCount(nil) == 0)
        #expect(!canIssue(nil, sending: false))
    }

    @Test func totalsFollowPeriodState() {
        #expect(periodTotal(period()) == 3_000_000)
        #expect(periodInvoiceCount(period()) == 3)
        #expect(periodTotal(period(status: "closed", issuedCount: 7)) == 1_000_000)
        #expect(periodInvoiceCount(period(status: "closed", issuedCount: 7)) == 7)
    }

    @Test func chipsMapToStatusAndUnknownStatusIsIssued() {
        #expect(chipStatus(.all) == nil)
        #expect(chipStatus(.draft) == "draft")
        #expect(chipStatus(.unpaid) == "issued")
        #expect(chipStatus(.paid) == "paid")
        #expect(rowStatus("draft") == .draft)
        #expect(rowStatus("paid") == .paid)
        #expect(rowStatus("something_new") == .issued)
    }

    @Test func issueErrors() {
        #expect(issueError(APIError(kind: .offline)) == .network)
        #expect(issueError(APIError(kind: .timeout)) == .network)
        #expect(issueError(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING")) == .payoutMissing)
        #expect(issueError(APIError(kind: .http, status: 409, code: "CONFLICT_STALE")) == .stale)
        #expect(issueError(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")) == .inProgress)
        #expect(issueError(APIError(kind: .http, status: 429, code: "RATE_LIMITED")) == .rateLimited)
        #expect(issueError(APIError(kind: .http, status: 404, code: "NOT_FOUND")) == .notFound)
        #expect(issueError(APIError(kind: .http, status: 422, code: "IDEMPOTENCY_KEY_REUSED")) == .generic)
        #expect(issueError(APIError(kind: .invalidResponse)) == .generic)
    }

    @Test func skippedSummaryText() {
        #expect(skippedSummary([]) == nil)
        #expect(skippedSummary([skip("a", "Học viên A", "ZERO_AMOUNT"), skip("b", "Học viên B", "ZERO_AMOUNT")])
            == SkippedSummary(count: 2, names: ["Học viên A", "Học viên B"], more: 0, reason: .zeroAmount))
        #expect(skippedSummary([skip("a", "Học viên A", "NOT_DRAFT")])?.reason == .notDraft)
        let mixed = ["ZERO_AMOUNT", "NOT_DRAFT", "ZERO_AMOUNT", "ZERO_AMOUNT", "ZERO_AMOUNT"].enumerated().map { skip("\($0)", "Học viên \($0)", $1) }
        #expect(skippedSummary(mixed) == SkippedSummary(count: 5, names: ["Học viên 0", "Học viên 1", "Học viên 2"], more: 2, reason: .mixed))
    }

    @Test func issueBodyAlwaysHasInvoiceIdsEvenNull() throws {
        let json = String(data: try JSONEncoder().encode(IssueRequest(invoiceIds: nil)), encoding: .utf8)
        #expect(json == #"{"invoiceIds":null}"#)
    }
}

/// Dữ liệu giả rõ ràng (repo public): tên "Học viên N", số tiền tròn.
private final class FakeFeesSource: FeesDataSource, @unchecked Sendable {
    var periods: [BillingPeriodDTO] = [period()]
    var invoiceTotal = 3
    var periodsCalls = 0
    var detailCalls: [(Int, String?)] = []
    /// Mỗi lần `issue` lấy phần tử đầu: kết quả hoặc lỗi để ném.
    var issueQueue: [Result<IssueResultDTO, APIError>] = []
    var issueKeys: [String] = []
    var issueBodies: [IssueRequest] = []
    var failPeriods: APIError?

    func latestPeriod() async throws -> BillingPeriodDTO? {
        periodsCalls += 1
        if let failPeriods { throw failPeriods }
        return periods.first
    }

    func invoices(periodId: String, page: Int, status: String?) async throws -> InvoicePageDTO {
        detailCalls.append((page, status))
        let from = (page - 1) * feesPageSize
        let items = (from..<min(from + feesPageSize, invoiceTotal)).map {
            InvoiceSummaryDTO(id: "i\($0)", status: status ?? "draft", studentId: "s\($0)", studentName: "Học viên \($0)", totalAmount: 1_000_000)
        }
        return InvoicePageDTO(items: items, total: invoiceTotal, page: page)
    }

    func issue(periodId: String, _ body: IssueRequest, key: String) async throws -> IssueResultDTO {
        issueKeys.append(key)
        issueBodies.append(body)
        let next = issueQueue.isEmpty ? .success(IssueResultDTO(issuedCount: 3, totalAmount: 3_000_000)) : issueQueue.removeFirst()
        return try next.get()
    }
}

/// Cùng ca kiểm thử với `FeesViewModelTest` bên Android.
@MainActor
struct FeesModelTests {
    private func loaded(_ source: FakeFeesSource) async -> FeesModel {
        let model = FeesModel(source: source)
        await model.refresh()
        return model
    }

    @Test func loadsLatestPeriodAndPages() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 25
        let model = await loaded(source)
        #expect(model.period?.id == "p1")
        #expect(model.invoices.count == 20)
        #expect(model.hasMore)
        #expect(!model.loading)
        await model.loadMoreIfLast("i19")
        #expect(model.invoices.count == 25)
        #expect(!model.hasMore)
        #expect(source.detailCalls.map(\.0) == [1, 2])
        #expect(source.detailCalls.allSatisfy { $0.1 == nil })
    }

    @Test func noPeriodShowsEmptyAndButtonOff() async {
        let source = FakeFeesSource()
        source.periods = []
        let model = await loaded(source)
        #expect(model.loaded)
        #expect(model.period == nil)
        #expect(source.detailCalls.isEmpty)
        model.askIssue()
        #expect(!model.confirming)
    }

    @Test func firstLoadFailsThenChipSendsStatus() async {
        let source = FakeFeesSource()
        source.failPeriods = APIError(kind: .offline)
        let model = await loaded(source)
        #expect(model.failed)
        source.failPeriods = nil
        await model.refresh()
        await model.select(.draft)
        #expect(source.detailCalls.last?.0 == 1)
        #expect(source.detailCalls.last?.1 == "draft")
        #expect(model.chip == .draft)
    }

    @Test func issueSuccessNotifiesAndReloads() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        model.askIssue()
        #expect(model.confirming)
        await model.issue()
        #expect(!model.confirming)
        #expect(!model.sending)
        #expect(model.notice == .sent(3))
        #expect(model.skipped == nil)
        #expect(source.issueBodies == [IssueRequest(invoiceIds: nil)])
        #expect(source.periodsCalls == 2)
    }

    @Test func skippedInvoicesShowBanner() async {
        let source = FakeFeesSource()
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 2, skipped: [skip("x", "Học viên X", "ZERO_AMOUNT")], totalAmount: 2_000_000))]
        let model = await loaded(source)
        await model.issue()
        #expect(model.notice == .sent(2))
        #expect(model.skipped == SkippedSummary(count: 1, names: ["Học viên X"], more: 0, reason: .zeroAmount))
    }

    @Test func payoutMissingFailsWithoutReload() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING"))]
        let model = await loaded(source)
        await model.issue()
        #expect(model.notice == .failed(.payoutMissing))
        #expect(!model.sending)
        #expect(source.periodsCalls == 1)
    }

    @Test func networkRetryKeepsKey() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .offline))]
        let model = await loaded(source)
        await model.issue()
        #expect(model.notice == .failed(.network))
        model.noticeShown()
        await model.issue()
        #expect(model.notice == .sent(3))
        #expect(source.issueKeys.count == 2)
        #expect(source.issueKeys[0] == source.issueKeys[1])
    }

    @Test func conflictStaleReloadsAndUsesNewKey() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .http, status: 409, code: "CONFLICT_STALE"))]
        let model = await loaded(source)
        await model.issue()
        #expect(model.notice == .failed(.stale))
        #expect(source.periodsCalls == 2)
        await model.issue()
        #expect(source.issueKeys.count == 2)
        #expect(source.issueKeys[0] != source.issueKeys[1])
    }
}
