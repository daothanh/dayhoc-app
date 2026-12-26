import Foundation
import Observation

/// [T11] Mục Công nợ của tab Học phí: học viên còn nợ, lọc theo tuổi nợ hoặc quá hạn, sắp xếp, phân trang.
/// Cùng ca kiểm thử với `ReceivablesViewModelTest` bên Android.
@Observable @MainActor
final class ReceivablesModel {
    /// `nil` = chưa tải xong lần đầu: skeleton, hoặc lỗi khi `failed`.
    private(set) var summary: ReceivablesSummaryDTO?
    private(set) var rows: [ReceivableRowDTO] = []
    /// Tổng số học viên của chip hiện tại (server).
    private(set) var total = 0
    /// Số trang đã tải.
    private(set) var page = 0
    private(set) var chip: DebtChip = .all
    private(set) var sort: DebtSort = .amount
    private(set) var failed = false
    /// Đang tải lại từ đầu, kể cả tải ngầm.
    private(set) var updating = false
    /// Đổi chip hoặc sắp xếp: giữ thẻ tổng, danh sách đang tải.
    private(set) var listLoading = false
    private(set) var listFailed = false
    /// Làm mới lỗi khi đã có dữ liệu: màn báo rồi gọi `refreshErrorShown()`. Làm mới lại thì xóa.
    private(set) var refreshError = false
    private(set) var loadingMore = false
    private(set) var loadMoreFailed = false

    /// Tính theo trang: danh sách đổi giữa hai lần tải thì vẫn dừng được.
    var hasMore: Bool { page * receivablesPageSize < total }

    private let source: any ReceivablesDataSource
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var moreTask: Task<ReceivablesDTO, Error>?

    init(source: any ReceivablesDataSource) {
        self.source = source
    }

    /// Mở mục, quay lại từ màn khác, kéo làm mới, Thử lại. Bỏ lượt đang bay: số trong đó có thể lấy trước khi hóa đơn đổi.
    /// Tải lại đủ số trang đang có, để quay về từ T11d vẫn giữ được vị trí cuộn.
    func refresh() async {
        cancelTasks()
        failed = false
        updating = true
        refreshError = false
        listLoading = listLoading || listFailed
        listFailed = false
        let pages = max(page, 1)
        let t = Task { await load(pages: pages) }
        task = t
        await t.value
    }

    func select(_ chip: DebtChip) async {
        guard chip != self.chip else { return }
        preselect(chip)
        await refresh()
    }

    /// Đặt chip trước khi mở mục (từ Hôm nay); mục tự tải khi hiện ra.
    func preselect(_ chip: DebtChip) {
        guard chip != self.chip else { return }
        self.chip = chip
        resetList()
    }

    func sortBy(_ sort: DebtSort) async {
        guard sort != self.sort else { return }
        self.sort = sort
        resetList()
        await refresh()
    }

    private func cancelTasks() {
        task?.cancel()
        moreTask?.cancel()
        loadingMore = false
        loadMoreFailed = false
    }

    private func resetList() {
        cancelTasks()
        rows = []
        total = 0
        page = 0
        listLoading = summary != nil
        listFailed = false
    }

    private func load(pages: Int) async {
        do {
            var last = try await fetch(1)
            var all = last.items
            var n = 1
            while n < pages, n * receivablesPageSize < last.total {
                n += 1
                last = try await fetch(n)
                all += last.items
            }
            summary = last.summary
            rows = unique(all)
            total = last.total
            page = n
        } catch {
            if Task.isCancelled { return }
            if summary == nil { failed = true } else if listLoading { listFailed = true } else { refreshError = true }
        }
        updating = false
        listLoading = false
    }

    /// Cuộn tới cuối hoặc "Thử lại" ở cuối danh sách.
    func loadMore() async {
        guard !updating, !loadingMore, hasMore else { return }
        let next = page + 1
        loadingMore = true
        loadMoreFailed = false
        let t = Task { try await fetch(next) }
        moreTask = t
        let result = await t.result
        // Đã làm mới hoặc đổi chip: lượt mới tự đặt trạng thái.
        guard !t.isCancelled else { return }
        loadingMore = false
        switch result {
        case .success(let more):
            summary = more.summary
            rows = unique(rows + more.items)
            total = more.total
            page = next
        case .failure: loadMoreFailed = true
        }
    }

    /// Lượt đã bị hủy thì ném lỗi, kể cả khi phản hồi vẫn về.
    private func fetch(_ page: Int) async throws -> ReceivablesDTO {
        let result = try await source.receivables(
            page: page, sortField: sort.field, sortOrder: sort.order, agingBucket: chip.bucket, overdue: chip == .overdue ? "true" : nil
        )
        try Task.checkCancellation()
        return result
    }

    private func unique(_ all: [ReceivableRowDTO]) -> [ReceivableRowDTO] {
        var seen = Set<String>()
        return all.filter { seen.insert($0.studentId).inserted }
    }

    func refreshErrorShown() { refreshError = false }
}
