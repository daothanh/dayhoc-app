import Foundation
import Testing
@testable import DayHoc

/// Báo cáo giả: "bây giờ" ở server là [now], cố ý xa đồng hồ máy. Số tiền suy từ tháng nên lẫn tháng là thấy ngay.
@MainActor
final class FakeReports: ReportsDataSource {
    var now = "2031-05"
    /// Khác `nil`: riêng `revenue-by-class` đã sang tháng này khi gọi không kèm tháng.
    var classNow: String?
    var classes: [ClassRevenueDTO]?
    var calls: [String] = []
    var fail: (String) -> APIError? = { _ in nil }
    /// Lời gọi của tháng này (`nil` = không kèm tháng) chờ tới khi hoàn tất.
    var gates: [String?: FeesGate] = [:]
    var periodGate: FeesGate?
    /// Riêng `revenue-by-class` không kèm tháng về sau các khối khác.
    var classGate: FeesGate?
    var periods: [BillingPeriodDTO] = []
    /// Khác `nil`: trả nguyên thay cho số suy từ tháng.
    var forcedOverview: MonthOverviewDTO?

    func collected(_ month: String) -> Int { Int(month.replacingOccurrences(of: "-", with: ""))! * 1_000 }
    func billed(_ month: String) -> Int { collected(month) * 2 }

    private func call(_ name: String, _ month: String?) async throws {
        calls.append("\(name):\(month ?? "nil")")
        if let gate = gates[month] { await gate.wait() }
        if let e = fail("\(name):\(month ?? "nil")") { throw e }
    }

    func monthOverview(month: String?) async throws -> MonthOverviewDTO {
        try await call("overview", month)
        if let forcedOverview { return forcedOverview }
        let m = month ?? now
        return MonthOverviewDTO(month: m, billedAmount: billed(m), collectedAmount: collected(m), outstandingAmount: 9_150_000, activeStudentCount: 46)
    }

    func revenueByClass(month: String?) async throws -> RevenueByClassDTO {
        try await call("class", month)
        if month == nil, let classGate { await classGate.wait() }
        let m = month ?? classNow ?? now
        let rows = classes ?? [ClassRevenueDTO(classId: "c1", className: "Lớp \(m)", archived: false, collectedAmount: collected(m), attendancePercent: 92.0)]
        return RevenueByClassDTO(month: m, items: rows)
    }

    func revenue12m() async throws -> Revenue12mDTO {
        try await call("chart", nil)
        return Revenue12mDTO(months: (0...11).reversed().map { shiftMonth(now, by: -$0) }.map { MonthRevenueDTO(month: $0, collectedAmount: collected($0)) })
    }

    func payments(month: String, page: Int, pageSize: Int) async throws -> RevenueEntryPageDTO {
        fatalError("không dùng")
    }

    func periodsOf(month: String) async throws -> BillingPeriodPageDTO {
        try await call("period", month)
        if let periodGate { await periodGate.wait() }
        return BillingPeriodPageDTO(items: periods)
    }
}

/// Giá trị trang khoản thu, dựng trên MainActor vì `RevenueListModel.fetch` là `@MainActor`.
@MainActor
final class RevenuePages {
    var total = 45
    var amount = 45_000
    var shift = 0
    var fail: APIError?
    var pages: [Int] = []
    var onPage: () -> Void = {}

    func page(_ n: Int) throws -> RevenueEntryPageDTO {
        pages.append(n)
        onPage()
        if let fail { throw fail }
        let from = (n - 1) * reportsPageSize - shift
        let items = (from..<min(from + reportsPageSize, total)).filter { $0 >= -shift }.map { entry("e\($0)") }
        return RevenueEntryPageDTO(items: items, total: total, page: n, totalAmount: amount)
    }
}

func entry(_ id: String, kind: String = "payment", amount: Int = 1_000) -> RevenueEntryDTO {
    RevenueEntryDTO(id: id, kind: kind, invoiceId: "i-\(id)", invoiceCode: "TH-MAU001", studentName: "Học viên \(id)",
                    method: "bank_transfer", entryDate: "2026-11-28", amount: amount)
}

private func kỳ(_ status: String = "drafting", draft: Int = 0, issued: Int = 0, void: Int = 0) -> BillingPeriodDTO {
    period(status: status, draftCount: draft, issuedCount: issued, voidCount: void)
}

/// T12, T12b: luật và model, cùng ca với `OverviewTest` bên Android.
struct OverviewRulesTests {
    @Test func spokenMonthKeepsYearWithoutSeparator() {
        #expect(spokenMonth("2026-11") == "tháng 11 năm 2026")
    }

    @Test func billedFollowsPeriod() {
        // a, b: không có kỳ; server cũ bỏ qua tham số month thì kỳ khác tháng cũng coi như không có.
        #expect(billedOf("2026-11", 0, []) == .none)
        #expect(billedOf("2026-10", 0, [kỳ(draft: 3)]) == .none)
        // c, d
        #expect(billedOf("2026-11", 0, [kỳ(draft: 3)]) == .unsent(periodId: "p1"))
        #expect(billedOf("2026-11", 2_000_000, [kỳ(draft: 3, issued: 2)]) == .amount(2_000_000, periodId: "p1", hasDrafts: true))
        // e, f
        #expect(billedOf("2026-11", 0, [kỳ(issued: 2)]) == .amount(0, periodId: "p1", hasDrafts: false))
        #expect(billedOf("2026-11", 0, [kỳ("closed", void: 1)]) == .amount(0, periodId: "p1", hasDrafts: false))
        // g: không đoán nhãn, không chạm được.
        #expect(billedOf("2026-11", 5, nil) == .amount(5, periodId: nil, hasDrafts: false))
        // h: kỳ đã chốt còn nháp 0 đ.
        #expect(billedOf("2026-11", 7, [kỳ("closed", draft: 1, issued: 2)]) == .amount(7, periodId: "p1", hasDrafts: false))
        #expect(billedOf("2026-11", 0, [kỳ("closed", draft: 1)]) == .amount(0, periodId: "p1", hasDrafts: false))
        // Kỳ không có hóa đơn nào, kể cả đã chốt.
        #expect(billedOf("2026-11", 0, [kỳ()]) == .none)
        #expect(billedOf("2026-11", 0, [kỳ("closed")]) == .none)
    }

    @Test func monthAndAttendance() {
        #expect(shiftMonth("2026-01", by: -1) == "2025-12")
        #expect(shiftMonth("2026-12", by: 1) == "2027-01")
        #expect(monthLabel("2026-09") == "9/2026")
        #expect(percentText(92.0) == "92")
        #expect(percentText(90.5) == "90,5")
        #expect(percentText(0.0) == "0")
    }

    @Test func barFractionHeights() {
        #expect(barFractions([0, 200, 100, -5]) == [0, 1, 0.5, 0])
        #expect(barFractions([0, 0]) == [0, 0])
    }

    @Test func nearestBar() {
        #expect([-9, 0, 60, 119, 500].map { nearest(CGFloat($0), width: 120, count: 12) } == [0, 0, 6, 11, 11])
    }

    @Test func serverExtraFieldsStillDecode() throws {
        let json = #"{"id":"e1","kind":"refund","paymentId":"p","invoiceId":"i","invoiceCode":null,"studentId":"s","studentName":"Học viên Một","method":"momo","entryDate":"2026-11-28","amount":5,"new":1}"#
        let e = try JSONDecoder().decode(RevenueEntryDTO.self, from: Data(json.utf8))
        #expect(!e.reversal)
        #expect(e.copy(kind: "reversal").reversal)
    }
}

@MainActor
struct OverviewModelTests {
    private let api = FakeReports()

    private func loaded() async -> OverviewModel {
        let vm = OverviewModel(source: api)
        await vm.refresh()
        return vm
    }

    @Test func firstMonthIsServerMonthAndCannotGoForward() async {
        let vm = OverviewModel(source: api)
        #expect(vm.month == nil)
        #expect(!vm.canGoBack)
        let gate = FeesGate()
        api.gates[nil] = gate
        let loading = Task { await vm.refresh() }
        await gate.reached()
        #expect(api.calls == ["overview:nil", "class:nil", "chart:nil"])
        gate.release()
        await loading.value
        #expect(vm.month == "2031-05")
        #expect(api.calls.last == "period:2031-05")
        #expect(!vm.canGoForward)
        await vm.next()
        #expect(vm.month == "2031-05")

        await vm.previous()
        #expect(vm.month == "2031-04")
        #expect(vm.canGoForward)
        await vm.next()
        #expect(!vm.canGoForward)
    }

    @Test func crossingMidnightKeepsMonthAndAllowsForward() async {
        let vm = await loaded()
        api.now = "2031-06"
        await vm.refresh()
        #expect(vm.month == "2031-05")
        #expect(vm.canGoForward)
        #expect(vm.numbers.data?.collected == api.collected("2031-05"))
    }

    @Test func monthChangeMidFirstLoadKeepsBlocksConsistent() async {
        api.classNow = "2031-06"
        let gate = FeesGate()
        let late = FeesGate()
        // Cả ba lệnh đều đi khi chưa biết tháng, rồi riêng khối lớp về cuối.
        api.gates[nil] = gate
        api.classGate = late
        let vm = OverviewModel(source: api)
        let loading = Task { await vm.refresh() }
        let end = ContinuousClock.now + .seconds(5)
        while gate.waiting < 3, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(2)) }
        gate.release()
        while vm.numbers.data == nil, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(2)) }
        late.release()
        await loading.value
        #expect(api.calls.contains("class:nil"))
        #expect(vm.month == "2031-05")
        #expect(api.calls.last { $0.hasPrefix("class") } == "class:2031-05")
        #expect(vm.classes.data?.first?.className == "Lớp 2031-05")
    }

    @Test func changingMonthKeepsNowAndChart() async {
        let vm = await loaded()
        vm.pick("2031-01")
        let chart = vm.chart.data
        let gate = FeesGate()
        api.gates["2031-04"] = gate
        let prev = Task { await vm.previous() }
        await gate.reached()
        #expect(vm.picked == nil)
        #expect(vm.numbers.data == nil)
        #expect(vm.classes.data == nil)
        #expect(vm.now == NowNumbers(debt: 9_150_000, students: 46))
        gate.release()
        await prev.value
        #expect(vm.now == NowNumbers(debt: 9_150_000, students: 46))
        #expect(vm.numbers.data?.collected == api.collected("2031-04"))
        #expect(vm.chart.data == chart)
        #expect(api.calls.filter { $0.hasPrefix("chart") }.count == 1)
    }

    @Test func rapidMonthChangeDropsLateReply() async {
        let vm = await loaded()
        let april = FeesGate()
        let march = FeesGate()
        api.gates["2031-04"] = april
        api.gates["2031-03"] = march
        let first = Task { await vm.previous() }
        await april.reached()
        let second = Task { await vm.previous() }
        await march.reached()
        await vm.previous()
        april.release()
        march.release()
        await first.value
        await second.value
        #expect(vm.month == "2031-02")
        // Trả lời tháng 3 và 4 về muộn: bỏ, không ghi đè tháng 2.
        #expect(vm.numbers.data?.collected == api.collected("2031-02"))
        #expect(vm.classes.data?.first?.className == "Lớp 2031-02")
    }

    @Test func oneBlockFailsOthersShowAndRetryLoadsOnlyIt() async {
        api.fail = { $0.hasPrefix("class") ? APIError(kind: .http, status: 500) : nil }
        let vm = await loaded()
        #expect(vm.classes.failed)
        #expect(vm.numbers.data != nil)
        #expect(vm.chart.data != nil)
        #expect(!vm.dead)
        #expect(!vm.refreshError)
        api.fail = { _ in nil }
        api.calls.removeAll()
        await vm.retryClasses()?.value
        #expect(api.calls == ["class:2031-05"])
        #expect(!vm.classes.failed)
    }

    @Test func periodLookupFailureKeepsAmountWithoutLabel() async {
        api.fail = { $0.hasPrefix("period") ? APIError(kind: .http, status: 500) : nil }
        let vm = await loaded()
        #expect(vm.numbers.data?.billed == .amount(api.billed("2031-05"), periodId: nil, hasDrafts: false))
        #expect(!vm.refreshError)
    }

    @Test func zeroRowsStillShowAttendance() async {
        let vm = OverviewModel(source: api)
        let rows = [ClassRevenueDTO(classId: "c1", className: "Lớp Mẫu", archived: false, collectedAmount: 0, attendancePercent: 90.5)]
        api.classes = rows
        api.forcedOverview = MonthOverviewDTO(month: "2031-05", billedAmount: 0, collectedAmount: 0, outstandingAmount: 0, activeStudentCount: 3)
        await vm.refresh()
        #expect(vm.classes.data == rows)
        #expect(vm.numbers.data == MonthNumbers(billed: .none, collected: 0))
    }

    @Test func waitsForPeriodBeforeShowingBilled() async {
        let gate = FeesGate()
        api.periodGate = gate
        let vm = OverviewModel(source: api)
        let loading = Task { await vm.refresh() }
        await gate.reached()
        #expect(vm.numbers.data == nil)
        gate.release()
        await loading.value
        #expect(vm.numbers.data?.billed == Billed.none)
    }

    @Test func changingMonthWhilePullingStillEndsSpinner() async {
        let vm = await loaded()
        let gate = FeesGate()
        api.gates["2031-05"] = gate
        let pull = Task { await vm.pull() }
        await gate.reached()
        #expect(vm.refreshing)
        await vm.previous()
        gate.release()
        await pull.value
        #expect(!vm.refreshing)
        #expect(vm.numbers.data?.collected == api.collected("2031-04"))
    }

    @Test func offlineOrAllFailedIsDead() async {
        api.fail = { _ in APIError(kind: .offline) }
        let vm = await loaded()
        #expect(vm.dead)
        #expect(vm.offline)
        api.fail = { _ in APIError(kind: .http, status: 503) }
        await vm.refresh()
        #expect(vm.dead)
        #expect(!vm.offline)
        api.fail = { _ in nil }
        await vm.refresh()
        #expect(!vm.dead)
        #expect(vm.month == "2031-05")
    }

    @Test func offlineAfterDataKeepsDataAndFlagsOnce() async {
        let vm = await loaded()
        let beforeNumbers = vm.numbers.data
        let beforeClasses = vm.classes.data
        let beforeChart = vm.chart.data
        api.fail = { _ in APIError(kind: .offline) }
        await vm.pull()
        #expect(!vm.refreshing)
        #expect(vm.refreshError)
        #expect(vm.numbers.data == beforeNumbers)
        #expect(vm.classes.data == beforeClasses)
        #expect(vm.chart.data == beforeChart)
        #expect(!vm.numbers.failed)
        vm.refreshErrorShown()
        #expect(!vm.refreshError)
    }

    @Test func refreshClearsErrorAndFailingAgainFlagsAgain() async {
        let vm = await loaded()
        api.fail = { _ in APIError(kind: .offline) }
        await vm.refresh()
        #expect(vm.refreshError)
        api.fail = { _ in nil }
        await vm.refresh()
        #expect(!vm.refreshError)
        api.fail = { _ in APIError(kind: .offline) }
        await vm.refresh()
        #expect(vm.refreshError)
    }

    @Test func offlineMonthChangeOnlyLosesMonthBlocks() async {
        let vm = await loaded()
        api.fail = { _ in APIError(kind: .offline) }
        await vm.previous()
        #expect(vm.numbers.failed)
        #expect(vm.classes.failed)
        #expect(vm.now != nil)
        #expect(vm.chart.data != nil)
        #expect(!vm.dead)
        #expect(!vm.refreshError)
    }
}

@MainActor
struct RevenueListModelTests {
    @Test func firstPageMoreDoubleTapLoadsOnce() async {
        let pages = RevenuePages()
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        #expect(vm.entries.count == 20)
        #expect(vm.total == 45)
        #expect(vm.totalAmount == 45_000)
        #expect(vm.hasMore)
        let first = Task { await vm.more() }
        let second = Task { await vm.more() }
        await first.value
        await second.value
        await vm.more()
        #expect(pages.pages == [1, 2, 3])
        #expect(vm.entries.count == 45)
        #expect(!vm.hasMore)
        await vm.refresh()
        #expect(pages.pages == [1, 2, 3, 1, 2, 3])
        #expect(vm.entries.count == 45)
    }

    @Test func anotherDeviceRecordedThenReloadWithoutDuplicates() async {
        let pages = RevenuePages()
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        pages.shift = 1
        pages.total = 45
        pages.amount = 46_000
        await vm.more()
        #expect(pages.pages == [1, 2, 1, 2])
        #expect(vm.entries.first?.id == "e-1")
        #expect(Set(vm.entries.map(\.id)).count == 40)
        #expect(vm.totalAmount == 46_000)
        #expect(!vm.loadingMore)
    }

    @Test func firstPageErrorLaterPageErrorRefreshError() async {
        let pages = RevenuePages()
        pages.fail = APIError(kind: .offline)
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        #expect(vm.error == APIError(kind: .offline))
        #expect(vm.totalAmount == nil)
        pages.fail = nil
        await vm.refresh()
        #expect(vm.error == nil)
        pages.fail = APIError(kind: .http, status: 500)
        await vm.more()
        #expect(vm.moreFailed)
        #expect(vm.entries.count == 20)
        await vm.refresh()
        #expect(vm.refreshError)
        #expect(vm.error == nil)
        #expect(vm.entries.count == 20)
        pages.fail = nil
        await vm.more()
        #expect(vm.entries.count == 40)
        #expect(!vm.moreFailed)
    }

    @Test func refreshClearsErrorAndFailingAgainFlagsAgain() async {
        let pages = RevenuePages()
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        for _ in 0..<2 {
            pages.fail = APIError(kind: .offline)
            await vm.refresh()
            #expect(vm.refreshError)
        }
        pages.fail = nil
        await vm.refresh()
        #expect(!vm.refreshError)
    }

    @Test func shiftingWhileReloadingRetriesAtMostOnce() async {
        let pages = RevenuePages()
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        await vm.more()
        pages.pages.removeAll()
        pages.onPage = { if pages.pages.count == 2 { pages.shift = 1; pages.amount += 1_000 } }
        await vm.refresh()
        #expect(pages.pages == [1, 2, 1, 2])
        #expect(vm.entries.first?.id == "e-1")
        #expect(vm.entries.count == 40)

        pages.pages.removeAll()
        pages.onPage = { pages.amount += 1_000 }
        await vm.refresh()
        #expect(pages.pages == [1, 2, 1, 2])
        #expect(vm.totalAmount == pages.amount)
    }

    @Test func emptyMonth() async {
        let pages = RevenuePages()
        pages.total = 0
        pages.amount = 0
        let vm = RevenueListModel { page in try pages.page(page) }
        await vm.refresh()
        #expect(vm.totalAmount == 0)
        #expect(vm.entries.isEmpty)
        #expect(!vm.hasMore)
    }
}

private extension RevenueEntryDTO {
    func copy(kind: String) -> RevenueEntryDTO {
        RevenueEntryDTO(id: id, kind: kind, invoiceId: invoiceId, invoiceCode: invoiceCode, studentName: studentName,
                        method: method, entryDate: entryDate, amount: amount)
    }
}
