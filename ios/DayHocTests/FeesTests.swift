import Foundation
import Testing
@testable import DayHoc

func period(id: String = "p1", month: String = "2026-11-01", status: String = "drafting", draftCount: Int = 3, issuedCount: Int = 0, voidCount: Int = 0,
            draftTotal: Int? = nil, replacements: Int = 0) -> BillingPeriodDTO {
    BillingPeriodDTO(id: id, periodMonth: month, closeDate: "2026-11-30", dueDate: "2026-12-05", status: status,
                     draftCount: draftCount, issuedCount: issuedCount, voidCount: voidCount, draftTotalAmount: draftTotal ?? draftCount * 1_000_000,
                     issuedTotalAmount: issuedCount * 1_000_000, replacementDraftCount: replacements)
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
        // Đang soạn mà đã chốt một phần: cộng cả hóa đơn đã phát hành.
        #expect(periodTotal(period(draftCount: 3, issuedCount: 2)) == 5_000_000)
        #expect(periodInvoiceCount(period(draftCount: 3, issuedCount: 2)) == 5)
        #expect(periodTotal(period(status: "closed", draftCount: 0, issuedCount: 7)) == 7_000_000)
        #expect(periodInvoiceCount(period(status: "closed", draftCount: 0, issuedCount: 7)) == 7)
    }

    @Test func chipsMapToStatusAndUnknownStatusIsIssued() {
        #expect(chipStatus(.all) == nil)
        #expect(chipStatus(.draft) == "draft")
        #expect(chipStatus(.unpaid) == "issued")
        #expect(chipStatus(.partiallyPaid) == "partially_paid")
        #expect(chipStatus(.paid) == "paid")
        #expect(rowStatus("draft") == .draft)
        #expect(rowStatus("paid") == .paid)
        #expect(rowStatus("something_new") == .issued)
    }

    @Test func issueErrors() {
        #expect(issueError(APIError(kind: .offline)) == .network)
        #expect(issueError(APIError(kind: .timeout)) == .network)
        #expect(issueError(APIError(kind: .http, status: 503)) == .network)
        #expect(issueError(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING")) == .payoutMissing)
        #expect(issueError(APIError(kind: .http, status: 409, code: "CONFLICT_STALE")) == .stale)
        #expect(issueError(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")) == .inProgress)
        #expect(issueError(APIError(kind: .http, status: 429, code: "RATE_LIMITED")) == .rateLimited)
        #expect(issueError(APIError(kind: .http, status: 404, code: "NOT_FOUND")) == .notFound)
        #expect(issueError(APIError(kind: .http, status: 422, code: "IDEMPOTENCY_KEY_REUSED")) == .generic)
        // 2xx không giải mã được: server có thể đã chốt.
        #expect(issueError(APIError(kind: .invalidResponse)) == .network)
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

/// Giữ request "đang bay" tới khi `release()`.
final class FeesGate: @unchecked Sendable {
    private let lock = NSLock()
    private var waiters: [CheckedContinuation<Void, Never>] = []
    private var open = false

    var waiting: Int { lock.withLock { waiters.count } }

    func wait() async {
        await withCheckedContinuation { c in
            let resume = lock.withLock { () -> Bool in
                if open { return true }
                waiters.append(c)
                return false
            }
            if resume { c.resume() }
        }
    }

    func release() {
        let all = lock.withLock { () -> [CheckedContinuation<Void, Never>] in
            open = true
            defer { waiters = [] }
            return waiters
        }
        all.forEach { $0.resume() }
    }

    /// Chờ tới khi có request đang bay.
    func reached() async {
        while waiting < 1 { await Task.yield() }
    }
}

/// Dữ liệu giả rõ ràng (repo public): tên "Học viên N", số tiền tròn.
/// `@MainActor` như `FakeReceivables`: hai lượt tải song song không cùng ghi một mảng từ hai luồng.
@MainActor
final class FakeFeesSource: FeesDataSource {
    var periods: [BillingPeriodDTO] = [period()]
    /// Kỳ cũ hơn 12 kỳ gần nhất: chỉ lấy được theo id.
    var olderPeriods: [BillingPeriodDTO] = []
    var invoiceTotal = 3
    var periodsCalls = 0
    var detailCalls: [(Int, String?)] = []
    /// Mỗi lần `issue` lấy phần tử đầu: kết quả hoặc lỗi để ném.
    var issueQueue: [Result<IssueResultDTO, APIError>] = []
    var issueKeys: [String] = []
    var issueBodies: [IssueRequest] = []
    var failPeriods: APIError?
    var failDetail: APIError?
    var periodsGate: FeesGate?
    var detailGate: FeesGate?

    /// Bản nháp của kỳ khi tìm hóa đơn thay thế (`pageSize` 100), theo id kỳ; lần gọi ghi ở `draftCalls`.
    var drafts: [String: [InvoiceSummaryDTO]] = [:]
    var draftCalls: [String] = []
    var failDrafts: APIError?
    var draftsGate: FeesGate?
    /// Số tính lại của kỳ; `nil` = như danh sách kỳ.
    var totals: BillingPeriodDTO?
    var totalsCalls: [String] = []
    var failTotals: APIError?
    var totalsGate: FeesGate?

    func periods() async throws -> [BillingPeriodDTO] {
        periodsCalls += 1
        if let periodsGate { await periodsGate.wait() }
        if let failPeriods { throw failPeriods }
        return periods
    }

    func periodTotals(id: String) async throws -> BillingPeriodDTO {
        totalsCalls.append(id)
        let snapshot = totals ?? (periods + olderPeriods).first { $0.id == id }
        if let totalsGate { await totalsGate.wait() }
        if let failTotals { throw failTotals }
        guard let snapshot else { throw APIError(kind: .http, status: 404) }
        return snapshot
    }

    func invoices(periodId: String, page: Int, status: String?, pageSize: Int) async throws -> InvoicePageDTO {
        if pageSize == feesMaxPageSize {
            draftCalls.append("\(periodId) \(status ?? "")")
            let snapshot = drafts[periodId] ?? []
            if let draftsGate { await draftsGate.wait() }
            if let failDrafts { throw failDrafts }
            return InvoicePageDTO(items: snapshot, total: snapshot.count, page: page)
        }
        detailCalls.append((page, status))
        if let detailGate { await detailGate.wait() }
        if let failDetail { throw failDetail }
        let from = (page - 1) * feesPageSize
        let items = (from..<min(from + feesPageSize, invoiceTotal)).map {
            InvoiceSummaryDTO(id: "i\($0)", status: status ?? "draft", studentId: "s\($0)", studentName: "Học viên \($0)", totalAmount: 1_000_000)
        }
        return InvoicePageDTO(items: items, total: invoiceTotal, page: page)
    }

    var detail: TeacherInvoiceDTO = detailInvoice()
    var invoiceCalls = 0
    var failInvoice: APIError?
    /// `invoice` chụp dữ liệu lúc gọi rồi chờ (GET cũ về muộn).
    var invoiceGate: FeesGate?
    /// `adjust` / `voidInvoice` chờ (request đang bay khi bấm đúp).
    var writeGate: FeesGate?
    /// Mỗi lần `adjust` / `voidInvoice` lấy phần tử đầu: lỗi để ném; rỗng = thành công mặc định.
    var adjustQueue: [APIError] = []
    var adjustKeys: [String] = []
    var adjustBodies: [AdjustmentRequest] = []
    var voidQueue: [Result<VoidInvoiceResultDTO, APIError>] = []
    var voidKeys: [String] = []
    var voidBodies: [VoidInvoiceRequest] = []
    /// Hóa đơn khác `detail` (hóa đơn đã hủy mà nó thay thế), theo id.
    var others: [String: TeacherInvoiceDTO] = [:]
    var otherCalls: [String] = []
    var failOther: APIError?
    var otherGate: FeesGate?
    var issuePeriods: [String] = []

    func invoice(id: String) async throws -> TeacherInvoiceDTO {
        if let other = others[id] {
            otherCalls.append(id)
            if let otherGate { await otherGate.wait() }
            if let failOther { throw failOther }
            return other
        }
        invoiceCalls += 1
        let snapshot = detail
        if let invoiceGate { await invoiceGate.wait() }
        if let failInvoice { throw failInvoice }
        return snapshot
    }

    func adjust(invoiceId: String, _ body: AdjustmentRequest, key: String) async throws -> TeacherInvoiceDTO {
        adjustKeys.append(key)
        adjustBodies.append(body)
        if let writeGate { await writeGate.wait() }
        if !adjustQueue.isEmpty { throw adjustQueue.removeFirst() }
        detail.totalAmount += body.amount
        detail.lines.append(line("a\(adjustBodies.count)", body.kind, body.amount, reason: body.adjustmentReason))
        return detail
    }

    func voidInvoice(invoiceId: String, _ body: VoidInvoiceRequest, key: String) async throws -> VoidInvoiceResultDTO {
        voidKeys.append(key)
        voidBodies.append(body)
        if let writeGate { await writeGate.wait() }
        if !voidQueue.isEmpty { return try voidQueue.removeFirst().get() }
        let replacement = body.createReplacementDraft == true ? "b1" : nil
        detail.status = "void"
        detail.remainingAmount = 0
        detail.voidedAt = "2026-12-02T09:00:00+07:00"
        detail.voidReason = body.reason
        detail.replacementInvoiceId = replacement
        return VoidInvoiceResultDTO(invoice: detail, replacementInvoiceId: replacement)
    }

    func issue(periodId: String, _ body: IssueRequest, key: String) async throws -> IssueResultDTO {
        issueKeys.append(key)
        issueBodies.append(body)
        issuePeriods.append(periodId)
        if let writeGate { await writeGate.wait() }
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

    private func confirmIssue(_ model: FeesModel) async {
        await model.askIssue()
        await model.issue()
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
        await model.askIssue()
        #expect(!model.confirming)
    }

    @Test func openPeriodOlderThanRecentKeepsLatestButton() async {
        let source = FakeFeesSource()
        source.olderPeriods = [period(id: "cu", month: "2025-03-01", status: "closed", draftCount: 0, issuedCount: 2)]
        let model = FeesModel(source: source)
        await model.refresh()
        #expect(!model.older)
        await model.showPeriod("cu")
        #expect(model.period?.periodMonth == "2025-03-01")
        #expect(model.older)
        await model.showPeriod(nil)
        #expect(model.period?.id == "p1")
        #expect(!model.older)

        // Lỗi mạng khi lấy kỳ cũ: báo lỗi, không lặng lẽ hiện kỳ khác để chốt nhầm.
        source.failTotals = APIError(kind: .offline)
        await model.showPeriod("cu")
        #expect(model.failed)
        #expect(model.period == nil)
    }

    @Test func switchingPeriodDropsChipAndConfirmDialog() async {
        let source = FakeFeesSource()
        source.olderPeriods = [period(id: "cu", month: "2025-03-01", status: "closed", draftCount: 0, issuedCount: 2)]
        let model = FeesModel(source: source)
        await model.refresh()
        await model.select(.draft)
        await model.askIssue()
        #expect(model.confirming)
        await model.showPeriod("cu")
        #expect(!model.confirming)
        #expect(model.chip == .all)
        // Kỳ cũ không còn trên server: về kỳ mới nhất.
        await model.showPeriod("khong-con")
        #expect(model.period?.id == "p1")
        #expect(!model.older)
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
        await model.askIssue()
        #expect(model.confirming)
        await model.issue()
        #expect(!model.confirming)
        #expect(!model.sending)
        #expect(model.notice == .sent(3))
        #expect(model.skipped.isEmpty)
        #expect(source.issueBodies == [IssueRequest(invoiceIds: nil)])
        // Hộp thoại đọc số tính lại của đúng kỳ, chốt xong tải lại danh sách kỳ.
        #expect(source.totalsCalls == ["p1"])
        #expect(source.periodsCalls == 2)
    }

    @Test func skippedInvoicesShowBanner() async {
        let source = FakeFeesSource()
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 2, skipped: [skip("x", "Học viên X", "ZERO_AMOUNT")], totalAmount: 2_000_000))]
        let model = await loaded(source)
        await confirmIssue(model)
        #expect(model.notice == .sent(2))
        #expect(skippedSummary(model.skipped) == SkippedSummary(count: 1, names: ["Học viên X"], more: 0, reason: .zeroAmount))
    }

    @Test func payoutMissingFailsWithoutReload() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING"))]
        let model = await loaded(source)
        await confirmIssue(model)
        #expect(model.notice == .failed(.payoutMissing))
        #expect(!model.sending)
        #expect(source.periodsCalls == 1)
    }

    /// 2xx không giải mã được thì như lỗi mạng: tải lại và giữ khóa.
    @Test(arguments: [APIError.Kind.offline, .invalidResponse]) func networkRetryKeepsKey(kind: APIError.Kind) async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: kind))]
        let model = await loaded(source)
        await confirmIssue(model)
        #expect(model.notice == .failed(.network))
        // Chưa rõ đã gửi chưa: tải lại kỳ ngầm.
        #expect(source.periodsCalls == 2)
        model.noticeShown()
        await confirmIssue(model)
        #expect(model.notice == .sent(3))
        #expect(source.issueKeys.count == 2)
        #expect(source.issueKeys[0] == source.issueKeys[1])
    }

    @Test func conflictStaleReloadsAndUsesNewKey() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .http, status: 409, code: "CONFLICT_STALE"))]
        let model = await loaded(source)
        await confirmIssue(model)
        #expect(model.notice == .failed(.stale))
        #expect(source.periodsCalls == 2)
        await confirmIssue(model)
        #expect(source.issueKeys.count == 2)
        #expect(source.issueKeys[0] != source.issueKeys[1])
    }

    @Test func idempotencyInProgressKeepsKey() async {
        let source = FakeFeesSource()
        source.issueQueue = [.failure(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS"))]
        let model = await loaded(source)
        await confirmIssue(model)
        #expect(model.notice == .failed(.inProgress))
        await confirmIssue(model)
        #expect(source.issueKeys[0] == source.issueKeys[1])
    }

    @Test func draftingWithIssuedCountsBoth() async {
        let source = FakeFeesSource()
        source.periods = [period(draftCount: 2, issuedCount: 4)]
        let model = await loaded(source)
        let p = try! #require(model.period)
        #expect(periodInvoiceCount(p) == 6)
        #expect(periodTotal(p) == 6_000_000)
        #expect(issueCount(p) == 2)
    }

    @Test func askIssueRefetchesAndUsesFreshCount() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        source.periods = [period(draftCount: 5)]
        await model.askIssue()
        #expect(model.confirming)
        #expect(issueCount(model.period) == 5)
        #expect(model.period?.draftTotalAmount == 5_000_000)
    }

    @Test func askIssueWithNoDraftsLeftDoesNotOpen() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        source.periods = [period(status: "closed", draftCount: 0, issuedCount: 3)]
        await model.askIssue()
        #expect(!model.confirming)
        #expect(model.notice == .nothingToIssue)
        #expect(issueCount(model.period) == 0)
    }

    @Test func buttonStaysOffUntilReloadAfterIssue() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        let gate = FeesGate()
        source.periodsGate = gate
        let issuing = Task { await confirmIssue(model) }
        while gate.waiting < 1 { await Task.yield() }
        #expect(model.notice == .sent(3))
        #expect(!canIssue(model.period, sending: model.sending))
        gate.release()
        await issuing.value
    }

    @Test func chipChangeWhileOldRequestInFlightKeepsNewChip() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        let gate = FeesGate()
        source.detailGate = gate
        let first = Task { await model.select(.draft) }
        while gate.waiting < 1 { await Task.yield() }
        let second = Task { await model.select(.paid) }
        while gate.waiting < 2 { await Task.yield() }
        gate.release()
        await first.value
        await second.value
        #expect(model.chip == .paid)
        #expect(!model.invoices.isEmpty)
        #expect(model.invoices.allSatisfy { $0.status == "paid" })
        #expect(!model.listLoading)
    }

    @Test func loadMoreThenChipChangeDropsPendingPage() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 25
        let model = await loaded(source)
        let gate = FeesGate()
        source.detailGate = gate
        let more = Task { await model.loadMore() }
        while gate.waiting < 1 { await Task.yield() }
        let change = Task { await model.select(.draft) }
        while gate.waiting < 2 { await Task.yield() }
        gate.release()
        await more.value
        await change.value
        #expect(model.page == 1)
        #expect(model.invoices.count == 20)
        #expect(!model.loadingMore)
        #expect(source.detailCalls.last?.0 == 1)
        #expect(source.detailCalls.last?.1 == "draft")
    }

    @Test func chipChangeErrorShowsListErrorNotEmpty() async {
        let source = FakeFeesSource()
        let model = await loaded(source)
        source.failDetail = APIError(kind: .offline)
        await model.select(.paid)
        #expect(model.listFailed)
        #expect(model.refreshFailures == 0)
        source.failDetail = nil
        await model.refresh()
        #expect(!model.listFailed)
        #expect(model.invoices.count == 3)
    }

    @Test func loadMoreErrorShowsRetry() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 25
        let model = await loaded(source)
        source.failDetail = APIError(kind: .offline)
        await model.loadMore()
        #expect(model.loadMoreFailed)
        source.failDetail = nil
        await model.loadMore()
        #expect(!model.loadMoreFailed)
        #expect(model.invoices.count == 25)
    }

    // MARK: Quay về từ màn khác (M18)

    @Test func payoutMissingThenReturnReloadsOpenPagesAndNewKey() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 25
        source.issueQueue = [.failure(APIError(kind: .offline)), .failure(APIError(kind: .http, status: 422, code: "PAYOUT_ACCOUNT_MISSING"))]
        let model = await loaded(source)
        await confirmIssue(model)
        await confirmIssue(model)
        #expect(model.notice == .failed(.payoutMissing))
        #expect(feesNoticeText(.failed(.payoutMissing)) == nil, "Báo bằng hộp thoại, không bằng toast")
        await model.loadMore()
        let calls = source.periodsCalls
        model.noticeShown()
        // Tab hiện lại: số mới, đủ các trang đã mở (giữ vị trí cuộn), không tự chốt.
        source.periods = [period(draftCount: 4)]
        await model.refresh()
        #expect(model.period?.draftCount == 4)
        #expect(model.invoices.count == 25)
        #expect(!model.hasMore)
        #expect(source.periodsCalls == calls + 1)
        #expect(source.issueKeys.count == 2)
        // Số liệu đổi nên lần chốt sau là lệnh khác: trả lại số cũ để kiểm khóa theo lời từ chối.
        source.periods = [period()]
        await model.refresh()
        await confirmIssue(model)
        #expect(model.notice == .sent(3))
        #expect(source.issueKeys[0] == source.issueKeys[1])
        #expect(source.issueKeys[1] != source.issueKeys[2])
    }

    @Test func refreshWithManyPagesStopsEarlyOrStartsOverOnNewPeriod() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 45
        let model = await loaded(source)
        await model.loadMore()
        await model.loadMore()
        #expect(model.invoices.count == 45)
        source.invoiceTotal = 15
        source.detailCalls = []
        await model.refresh()
        #expect(model.invoices.count == 15)
        #expect(source.detailCalls.map(\.0) == [1])

        source.invoiceTotal = 45
        await model.refresh()
        await model.loadMore()
        source.periods = [period(id: "p2"), period()]
        await model.refresh()
        #expect(model.period?.id == "p2")
        #expect(model.invoices.count == 20)
        #expect(model.hasMore)
    }

    @Test func refreshIncludesPageThatFailedOrIsStillLoading() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 45
        let model = await loaded(source)
        source.failDetail = APIError(kind: .offline)
        await model.loadMore()
        #expect(model.loadMoreFailed)
        // Quay lại khi vẫn mất mạng: còn nút Thử lại ở cuối danh sách.
        await model.refresh()
        #expect(model.invoices.count == 20)
        #expect(model.loadMoreFailed)
        source.failDetail = nil
        await model.refresh()
        #expect(model.invoices.count == 40)
        #expect(model.page == 2)
        #expect(!model.loadMoreFailed)

        let gate = FeesGate()
        source.detailGate = gate
        let more = Task { await model.loadMore() }
        await gate.reached()
        #expect(model.loadingMore)
        let refresh = Task { await model.refresh() }
        while gate.waiting < 2 { await Task.yield() }
        gate.release()
        await more.value
        await refresh.value
        #expect(model.invoices.count == 45)
        #expect(!model.loadingMore)
    }

    @Test func replacedRefreshStillIncludesFailedPage() async {
        let source = FakeFeesSource()
        source.invoiceTotal = 45
        let model = await loaded(source)
        source.failDetail = APIError(kind: .offline)
        await model.loadMore()
        source.failDetail = nil
        // Tab hiện lại tự tải, rồi hóa đơn vừa đổi buộc tải lại ngay khi lượt đầu còn bay.
        let gate = FeesGate()
        source.detailGate = gate
        let first = Task { await model.refresh() }
        await gate.reached()
        source.detailGate = nil
        await model.markChanged(detailInvoice(status: "issued"))
        gate.release()
        await first.value
        #expect(model.invoices.count == 40)
        #expect(model.highlightId == "i0")
        #expect(!model.loadingMore)
        // Đổi chip thì về trang đầu.
        await model.select(.draft)
        #expect(model.invoices.count == 20)
    }
}
