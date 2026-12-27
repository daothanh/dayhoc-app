import Foundation
import Observation

/// Một khối của màn, tải và lỗi riêng. Làm mới lỗi thì [data] cũ còn nguyên.
struct Block<T> {
    var data: T?
    var error: APIError?

    var failed: Bool { data == nil && error != nil }
}

/// Hai ô theo tháng đang xem.
struct MonthNumbers: Equatable {
    let billed: Billed
    let collected: Int
}

/// Hai ô "Hiện tại": không theo tháng nên giữ khi đổi tháng.
struct NowNumbers: Equatable {
    let debt: Int
    let students: Int
}

/// [T12] Tổng quan. Tháng luôn theo server, không theo đồng hồ máy. Nơi gọi gọi [refresh] mỗi lần mục hiện ra.
/// Cùng ca kiểm thử với `OverviewViewModelTest` bên Android.
@Observable @MainActor
final class OverviewModel {
    /// Tháng đang xem và tháng hiện tại ở server, `YYYY-MM`; `nil` = chưa có trả lời nào.
    private(set) var month: String?
    private(set) var current: String?
    private(set) var numbers = Block<MonthNumbers>()
    private(set) var now: NowNumbers?
    private(set) var classes = Block<[ClassRevenueDTO]>()
    private(set) var chart = Block<[MonthRevenueDTO]>()
    /// Tháng của cột đang chạm.
    private(set) var picked: String?
    private(set) var refreshing = false
    /// Làm mới lỗi khi đã có số: màn báo rồi gọi [refreshErrorShown].
    private(set) var refreshError = false

    var canGoBack: Bool { month != nil }
    var canGoForward: Bool {
        if let month, let current { month < current } else { false }
    }

    /// Chưa có số nào và cả ba báo cáo đều lỗi: màn lỗi thay cả nội dung.
    var dead: Bool { now == nil && numbers.failed && classes.failed && chart.failed }
    var offline: Bool {
        [numbers.error, classes.error, chart.error].allSatisfy { $0?.kind == .offline }
    }

    private let source: any ReportsDataSource
    @ObservationIgnored private var numbersTask: Task<Void, Never>?
    @ObservationIgnored private var classesTask: Task<Void, Never>?
    @ObservationIgnored private var chartTask: Task<Void, Never>?

    init(source: any ReportsDataSource) {
        self.source = source
    }

    func refresh() async {
        refreshErrorShown()
        retryNumbers()
        retryClasses()
        retryChart()
        for job in [numbersTask, classesTask, chartTask].compactMap({ $0 }) { await job.value }
    }

    func pull() async {
        refreshing = true
        await refresh()
        refreshing = false
    }

    func previous() async { await go(by: -1) }

    func next() async {
        if canGoForward { await go(by: 1) }
    }

    private func go(by: Int) async {
        guard let month else { return }
        self.month = shiftMonth(month, by: by)
        numbers = Block()
        classes = Block()
        picked = nil
        retryNumbers()
        retryClasses()
        for job in [numbersTask, classesTask].compactMap({ $0 }) { await job.value }
    }

    /// Chạm cột: chỉ xem số của tháng đó, không đổi tháng của màn.
    func pick(_ month: String) { picked = month }

    func refreshErrorShown() { refreshError = false }

    @discardableResult
    func retryNumbers() -> Task<Void, Never>? {
        load(&numbersTask, read: { self.numbers }, write: { self.numbers = $0 }) {
            // Đã biết tháng thì hỏi kỳ cùng lúc; lần đầu phải chờ server cho biết tháng.
            let asked = self.month
            async let early = self.periodsOf(asked)
            let r = try await self.ofMonth({ try await self.source.monthOverview(month: $0) }) { $0.month }
            let periods: [BillingPeriodDTO]? = asked == nil ? await self.periodsOf(r.month) : await early
            try Task.checkCancellation()
            self.now = NowNumbers(debt: r.outstandingAmount, students: r.activeStudentCount)
            return MonthNumbers(billed: billedOf(r.month, r.billedAmount, periods), collected: r.collectedAmount)
        }
    }

    @discardableResult
    func retryClasses() -> Task<Void, Never>? {
        load(&classesTask, read: { self.classes }, write: { self.classes = $0 }) {
            try await self.ofMonth({ try await self.source.revenueByClass(month: $0) }) { $0.month }.items
        }
    }

    @discardableResult
    func retryChart() -> Task<Void, Never>? {
        load(&chartTask, read: { self.chart }, write: { self.chart = $0 }) {
            let months = try await self.source.revenue12m().months
            try Task.checkCancellation()
            try self.settle(months.last?.month)
            return months
        }
    }

    /// Lần tải mới hủy lần cũ của cùng khối, nên trả lời của tháng trước về muộn không ghi đè.
    private func load<T>(
        _ old: inout Task<Void, Never>?, read: @escaping () -> Block<T>, write: @escaping (Block<T>) -> Void,
        fetch: @escaping () async throws -> T
    ) -> Task<Void, Never>? {
        old?.cancel()
        var block = read()
        block.error = nil
        write(block)
        let task = Task {
            do {
                let data = try await fetch()
                try Task.checkCancellation()
                write(Block(data: data, error: nil))
            } catch {
                guard !Task.isCancelled else { return }
                let e = error as? APIError ?? APIError(kind: .invalidResponse)
                var b = read()
                b.error = e
                write(b)
                if b.data != nil { refreshError = true }
            }
        }
        old = task
        return task
    }

    /// Báo cáo của tháng đang xem. Chưa biết tháng thì để server chọn; khối khác vừa chốt tháng khác (qua nửa đêm) thì hỏi lại đúng tháng đó.
    private func ofMonth<T>(_ call: (String?) async throws -> T, monthOf: (T) -> String) async throws -> T {
        let asked = month
        let r = try await call(asked)
        try Task.checkCancellation()
        if asked != nil { return r }
        try settle(monthOf(r))
        let m = month
        return monthOf(r) == m ? r : try await call(m)
    }

    /// Trả lời của lệnh không kèm tháng cho biết tháng hiện tại của server; tháng đang xem chỉ đặt ở lần đầu.
    private func settle(_ serverMonth: String?) throws {
        guard let serverMonth, parseMonth(serverMonth) != nil else { throw APIError(kind: .invalidResponse) }
        month = month ?? serverMonth
        current = max(current ?? serverMonth, serverMonth)
    }

    /// `nil` = tra lỗi.
    private func periodsOf(_ month: String?) async -> [BillingPeriodDTO]? {
        guard let month else { return nil }
        return (try? await source.periodsOf(month: month))?.items
    }
}
