import Foundation
import Observation

/// Danh sách khoản thu phân trang: khoản thu của tháng (T12b). [fetch] tải một trang, đếm từ 1.
/// Cùng ca kiểm thử với `RevenueListViewModelTest` bên Android.
@Observable @MainActor
final class RevenueListModel {
    /// Tổng tiền của mọi trang (server); `nil` = chưa tải được.
    private(set) var totalAmount: Int?
    private(set) var total = 0
    private(set) var entries: [RevenueEntryDTO] = []
    private(set) var page = 0
    /// Lỗi khi chưa có gì để hiện.
    private(set) var error: APIError?
    private(set) var loadingMore = false
    private(set) var moreFailed = false
    private(set) var refreshError = false

    /// Tính theo trang: danh sách đổi giữa hai lần tải thì vẫn dừng được.
    var hasMore: Bool { page * reportsPageSize < total }

    private let fetch: @MainActor (Int) async throws -> RevenueEntryPageDTO
    @ObservationIgnored private var task: Task<Void, Never>?
    /// Lượt tải đang chạy (làm mới hoặc xem thêm); chặn chạm hai lần.
    @ObservationIgnored private var updating = false

    init(fetch: @escaping @MainActor (Int) async throws -> RevenueEntryPageDTO) {
        self.fetch = fetch
    }

    /// Mở màn, quay về từ hóa đơn, Thử lại: tải lại đủ số trang đang có để giữ chỗ đang đọc.
    func refresh() async {
        task?.cancel()
        error = nil
        refreshError = false
        loadingMore = false
        moreFailed = false
        updating = true
        let pages = max(page, 1)
        let t = Task {
            do {
                try await reload(pages: pages)
            } catch {
                guard !Task.isCancelled else { return }
                let e = (error as? APIError) ?? APIError(kind: .invalidResponse)
                if totalAmount == nil { self.error = e } else { refreshError = true }
            }
            updating = false
        }
        task = t
        await t.value
    }

    func more() async {
        guard !updating, !loadingMore, hasMore else { return }
        loadingMore = true
        moreFailed = false
        let nextPage = page + 1
        let t = Task {
            do {
                let next = try await fetch(nextPage)
                try Task.checkCancellation()
                // Có khoản vừa ghi hoặc vừa hủy: các trang đã lệch, tải lại từ đầu.
                if next.moved(fromTotal: total, totalAmount: totalAmount) {
                    try await reload(pages: nextPage)
                } else {
                    show(entries: unique(entries + next.items), last: next, page: nextPage)
                }
            } catch {
                guard !Task.isCancelled else { return }
                loadingMore = false
                moreFailed = true
            }
        }
        task = t
        await t.value
    }

    /// Số đổi giữa hai trang thì đọc lại từ đầu, một lần thôi: số đổi liên tục vẫn phải dừng.
    private func reload(pages: Int, again: Bool = true) async throws {
        var entries: [RevenueEntryDTO] = []
        var page = 0
        var last: RevenueEntryPageDTO?
        while true {
            page += 1
            let next = try await fetch(page)
            try Task.checkCancellation()
            if again, let last, next.moved(fromTotal: last.total, totalAmount: last.totalAmount) {
                return try await reload(pages: pages, again: false)
            }
            last = next
            entries += next.items
            if !(page < pages && page * reportsPageSize < next.total) { break }
        }
        show(entries: unique(entries), last: last!, page: page)
    }

    private func show(entries: [RevenueEntryDTO], last: RevenueEntryPageDTO, page: Int) {
        totalAmount = last.totalAmount
        total = last.total
        self.entries = entries
        self.page = page
        loadingMore = false
    }

    private func unique(_ all: [RevenueEntryDTO]) -> [RevenueEntryDTO] {
        var seen = Set<String>()
        return all.filter { seen.insert($0.id).inserted }
    }

    func refreshErrorShown() { refreshError = false }
}

private extension RevenueEntryPageDTO {
    func moved(fromTotal oldTotal: Int, totalAmount oldAmount: Int?) -> Bool {
        total != oldTotal || totalAmount != oldAmount
    }
}
