import Foundation
import Testing
@testable import DayHoc

private let today = "2026-12-07"

/// Lọc và phân trang như server; `summary` tính trên toàn bộ `debtors`. Dữ liệu giả rõ ràng (repo public).
/// `@MainActor`: hai lượt tải song song không cùng ghi một mảng từ hai luồng (từng làm sập bộ test).
@MainActor
final class FakeReceivables: ReceivablesDataSource {
    var debtors = [debtor(1, days: 40), debtor(2, days: 2), debtor(3)]
    /// `trang sortField sortOrder agingBucket overdue`, `-` = không gửi.
    var calls: [String] = []
    var fail: APIError?
    /// Khác `nil`: chụp dữ liệu lúc gọi rồi chờ (phản hồi về muộn).
    var gate: FeesGate?
    var debt: StudentDebtDTO = makeDebt()
    var debtCalls: [String] = []

    var pages: [String] { calls.map { String($0.prefix(1)) } }

    func receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?) async throws -> ReceivablesDTO {
        calls.append("\(page) \(sortField) \(sortOrder) \(agingBucket ?? "-") \(overdue ?? "-")")
        let all = debtors
        if let gate { await gate.wait() }
        if let fail { throw fail }
        let rows = all.filter { (agingBucket == nil || bucketOf($0) == agingBucket) && (overdue == nil || $0.overdueDays > 0) }
        let late = all.filter { $0.overdueDays > 0 }
        func sum(_ rows: [ReceivableRowDTO]) -> Int { rows.map(\.outstandingAmount).reduce(0, +) }
        return ReceivablesDTO(
            items: Array(rows.dropFirst((page - 1) * receivablesPageSize).prefix(receivablesPageSize)),
            total: rows.count,
            summary: ReceivablesSummaryDTO(
                totalAmount: sum(all),
                buckets: ["0-30", "31-60", "over-60"].map { b in
                    let r = all.filter { bucketOf($0) == b }
                    return AgingBucketDTO(agingBucket: b, studentCount: r.count, totalAmount: sum(r))
                },
                overdue: OverdueDebtDTO(studentCount: late.count, totalAmount: sum(late))
            )
        )
    }

    func studentDebt(studentId: String) async throws -> StudentDebtDTO {
        debtCalls.append(studentId)
        let snapshot = debt
        if let gate { await gate.wait() }
        if let fail { throw fail }
        return snapshot
    }

    /// (id, khóa, lý do) của `voidPayment`; (id hóa đơn, khóa) của `remind`.
    var voidCalls: [(id: String, key: String, reason: String)] = []
    var remindCalls: [(id: String, key: String)] = []
    /// Mỗi lệnh ghi lấy một phần tử đầu để ném trước khi ghi; rỗng = ghi được.
    var writeErrors: [APIError] = []
    /// Ghi xong rồi mất phản hồi, một lần.
    var loseReply = false
    var writeGate: FeesGate?
    private var doneKeys: Set<String> = []

    func voidPayment(id: String, _ body: VoidPaymentRequest, key: String) async throws {
        voidCalls.append((id, key, body.reason))
        try await write(key) {
            debt.payments = debt.payments.map {
                guard $0.id == id, $0.voidedAt == nil else { return $0 }
                var p = $0
                p.voidedAt = "2026-12-07T09:00:00+07:00"
                p.voidReason = body.reason
                return p
            }
        }
    }

    func remind(invoiceId: String, key: String) async throws {
        remindCalls.append((invoiceId, key))
        try await write(key) {
            debt.reminders.insert(manualReminder(invoiceId, at: "2026-12-07T09:00:0\(doneKeys.count)+07:00"), at: 0)
        }
    }

    private func write(_ key: String, _ apply: () -> Void) async throws {
        if let writeGate { await writeGate.wait() }
        if !writeErrors.isEmpty { throw writeErrors.removeFirst() }
        if doneKeys.insert(key).inserted { apply() }
        if loseReply {
            loseReply = false
            throw APIError(kind: .timeout)
        }
    }

    var invoices: [String: TeacherInvoiceDTO] = [:]
    var invoiceGate: FeesGate?

    func invoice(id: String) async throws -> TeacherInvoiceDTO {
        if let invoiceGate { await invoiceGate.wait() }
        guard let found = invoices[id] else { throw APIError(kind: .offline) }
        return found
    }
}

func debtPayment(_ id: String, _ amount: Int = 200_000, invoice: String = "i1", voidedAt: String? = nil, voidReason: String? = nil) -> DebtPaymentDTO {
    DebtPaymentDTO(id: id, invoiceId: invoice, amount: amount, method: "cash", paidOn: "2026-12-01", voidedAt: voidedAt, voidReason: voidReason,
                   invoiceCode: "TH-\(invoice)")
}

func manualReminder(_ invoiceId: String, at: String) -> DebtReminderDTO {
    DebtReminderDTO(invoiceId: invoiceId, invoiceCode: "TH-\(invoiceId)", offsetDays: 2, scheduledFor: at, status: "sent", sentAt: at, kind: "manual")
}

private func bucketOf(_ r: ReceivableRowDTO) -> String { r.overdueDays > 60 ? "over-60" : r.overdueDays > 30 ? "31-60" : "0-30" }

func debtor(_ n: Int, days: Int = 0) -> ReceivableRowDTO {
    ReceivableRowDTO(studentId: "s\(n)", studentName: "Học viên \(n)", classNames: ["Toán 9A"], outstandingAmount: 100_000,
                     oldestDueDate: "2026-12-05", overdueDays: days)
}

/// T11: cùng ca kiểm thử với `ReceivablesRulesTest` bên Android.
struct ReceivablesRulesTests {
    @Test func dueStates() {
        #expect(dueState(oldestDueDate: "2026-12-05", overdueDays: 2, today: today) == .overdue(2))
        #expect(dueState(oldestDueDate: "2026-12-07", overdueDays: 0, today: today) == .today)
        #expect(dueState(oldestDueDate: "2027-01-05", overdueDays: 0, today: today) == .due("2027-01-05"))
    }

    /// Chưa rõ hạn thì không báo gì, không coi là chưa quá hạn.
    @Test func unknownDueDateSaysNothing() {
        #expect(dueState(oldestDueDate: nil, overdueDays: 0, today: today) == nil)
        #expect(dueState(oldestDueDate: "không phải ngày", overdueDays: 0, today: today) == nil)
        #expect(dueState(oldestDueDate: nil, overdueDays: 3, today: today) == .overdue(3))
    }

    @Test func cardAndChipNumbersComeFromSummary() {
        var s = ReceivablesSummaryDTO(
            totalAmount: 600,
            buckets: [AgingBucketDTO(agingBucket: "0-30", studentCount: 3, totalAmount: 300), AgingBucketDTO(agingBucket: "over-60", studentCount: 1, totalAmount: 300)],
            overdue: OverdueDebtDTO(studentCount: 2, totalAmount: 400)
        )
        #expect([DebtChip.upTo30, .upTo60, .over60].map { bucketAmount(s, $0) } == [300, 0, 300])
        #expect(DebtChip.allCases.map { debtorCount(s, $0) } == [4, 2, 3, 0, 1])
        s.overdue = nil
        #expect(debtorCount(s, .overdue) == nil)
    }

    @Test func oldServerMissingFieldsStillDecodes() throws {
        let json = #"{"items":[{"studentId":"s","studentName":"Học viên","outstandingAmount":5,"agingBucket":"la"}],"total":1,"page":1,"summary":{"totalAmount":5,"buckets":[]}}"#
        let r = try JSONDecoder().decode(ReceivablesDTO.self, from: Data(json.utf8))
        #expect(r.summary.overdue == nil)
        #expect(r.items.first == ReceivableRowDTO(studentId: "s", studentName: "Học viên", outstandingAmount: 5))
    }
}

/// Cùng ca kiểm thử với `ReceivablesViewModelTest` bên Android.
@MainActor
struct ReceivablesModelTests {
    private let api = FakeReceivables()

    private func loaded() async -> ReceivablesModel {
        let m = ReceivablesModel(source: api)
        await m.refresh()
        return m
    }

    @Test func defaultSortIsAmountDescending() async {
        let m = await loaded()
        #expect(api.calls == ["1 amount desc - -"])
        #expect(m.rows.map(\.studentId) == ["s1", "s2", "s3"])
        #expect(m.summary?.totalAmount == 300_000)
        #expect(!m.updating)
    }

    @Test func chipSendsRightQueryAndKeepsSummary() async {
        let m = await loaded()
        let summary = m.summary
        let gate = FeesGate()
        api.gate = gate
        let selecting = Task { await m.select(.overdue) }
        await gate.reached()
        #expect(m.listLoading)
        #expect(m.rows.isEmpty)
        gate.release()
        await selecting.value
        #expect(api.calls.last == "1 amount desc - true")
        #expect(m.summary == summary)
        #expect(m.total == summary?.overdue?.studentCount)
        await m.select(.upTo60)
        #expect(api.calls.last == "1 amount desc 31-60 -")
        #expect(m.rows.map(\.studentId) == ["s1"])
    }

    @Test func sortKeepsChipAndSameChoiceDoesNotReload() async {
        let m = await loaded()
        await m.select(.overdue)
        await m.sortBy(.overdue)
        #expect(api.calls.last == "1 overdueDays desc - true")
        await m.sortBy(.name)
        #expect(api.calls.last == "1 studentName asc - true")
        let n = api.calls.count
        await m.sortBy(.name)
        await m.select(.overdue)
        #expect(api.calls.count == n)
    }

    @Test func preselectBeforeOpeningLoadsOnce() async {
        let m = ReceivablesModel(source: api)
        m.preselect(.overdue)
        #expect(api.calls.isEmpty)
        await m.refresh()
        #expect(api.calls == ["1 amount desc - true"])
        #expect(m.chip == .overdue)
    }

    @Test func pagingAndRefreshKeepsLoadedPages() async {
        api.debtors = (1...250).map { debtor($0, days: 1) }
        let m = await loaded()
        #expect(m.rows.count == 100)
        #expect(m.summary.flatMap { debtorCount($0, .overdue) } == 250)
        #expect(m.hasMore)
        // Hai lần gọi chồng nhau chỉ tải một trang.
        async let first: Void = m.loadMore()
        async let second: Void = m.loadMore()
        _ = await (first, second)
        #expect(m.rows.count == 200)
        #expect(api.pages == ["1", "2"])

        let gate = FeesGate()
        api.gate = gate
        let refreshing = Task { await m.refresh() }
        await gate.reached()
        #expect(m.rows.count == 200)
        gate.release()
        await refreshing.value
        api.gate = nil
        #expect(m.rows.count == 200)
        #expect(api.pages == ["1", "2", "1", "2"])
        await m.loadMore()
        #expect(m.rows.count == 250)
        #expect(!m.hasMore)

        // Danh sách ngắn lại trong lúc đi xem: dừng ở trang cuối thật.
        api.debtors = Array(api.debtors.prefix(3))
        await m.refresh()
        #expect(m.rows.count == 3)
        #expect(m.page == 1)
    }

    @Test func loadMoreFailureKeepsRowsAndRetries() async {
        api.debtors = (1...150).map { debtor($0) }
        let m = await loaded()
        api.fail = APIError(kind: .offline)
        await m.loadMore()
        #expect(m.loadMoreFailed)
        #expect(m.rows.count == 100)
        api.fail = nil
        await m.loadMore()
        #expect(m.rows.count == 150)
        #expect(!m.loadMoreFailed)
    }

    @Test func nobodyOwes() async {
        api.debtors = []
        let m = await loaded()
        #expect(m.summary?.totalAmount == 0)
        #expect(!m.failed)
    }

    @Test(arguments: [APIError(kind: .offline), APIError(kind: .http, status: 429, code: "RATE_LIMITED"), APIError(kind: .http, status: 503),
                      APIError(kind: .invalidResponse)])
    func firstLoadFailureThenRetry(error: APIError) async {
        api.fail = error
        let m = await loaded()
        #expect(m.failed)
        #expect(!m.refreshError)
        api.fail = nil
        await m.refresh()
        #expect(!m.failed)
        #expect(m.rows.count == 3)
    }

    @Test func chipFailureKeepsCardAndReportsListError() async {
        let m = await loaded()
        api.fail = APIError(kind: .offline)
        await m.select(.over60)
        #expect(m.listFailed)
        #expect(!m.refreshError)
        #expect(m.summary?.totalAmount == 300_000)
        api.fail = nil
        let gate = FeesGate()
        api.gate = gate
        let retry = Task { await m.refresh() }
        await gate.reached()
        #expect(m.listLoading)
        gate.release()
        await retry.value
        #expect(!m.listFailed)
        #expect(!m.listLoading)
    }

    /// Làm mới lại thì xóa cờ lỗi cũ: tải thành công không báo "Không làm mới được".
    @Test func refreshFailureKeepsRowsAndNextRefreshClearsFlag() async {
        let m = await loaded()
        api.fail = APIError(kind: .timeout)
        await m.refresh()
        #expect(m.refreshError)
        #expect(!m.updating)
        #expect(m.rows.count == 3)
        m.refreshErrorShown()
        #expect(!m.refreshError)

        await m.refresh()
        #expect(m.refreshError)
        api.fail = nil
        await m.refresh()
        #expect(!m.refreshError)
    }

    @Test func lateResponseDoesNotOverwriteNewer() async {
        let m = ReceivablesModel(source: api)
        let slow = FeesGate()
        api.gate = slow
        let old = Task { await m.refresh() }
        await slow.reached()
        // Học viên 1 vừa hết nợ rồi quay lại mục Công nợ.
        api.gate = nil
        api.debtors.removeFirst()
        await m.refresh()
        slow.release()
        await old.value
        #expect(m.rows.map(\.studentId) == ["s2", "s3"])

        api.debtors = (1...150).map { debtor($0, days: $0 == 150 ? 1 : 0) }
        await m.refresh()
        let more = FeesGate()
        api.gate = more
        let loadingMore = Task { await m.loadMore() }
        await more.reached()
        api.gate = nil
        await m.select(.overdue)
        more.release()
        await loadingMore.value
        #expect(m.rows.map(\.studentId) == ["s150"])
        #expect(!m.loadingMore)
        #expect(!m.loadMoreFailed)
    }
}
