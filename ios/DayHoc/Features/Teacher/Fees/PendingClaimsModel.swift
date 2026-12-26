import Foundation
import Observation

/// Trên ba dòng thì gộp, giữ các lần báo lâu nhất.
func visibleClaims(_ items: [PendingClaimDTO], expanded: Bool) -> [PendingClaimDTO] { expanded ? items : Array(items.prefix(3)) }

/// "08:05 05/12"; khác năm nay thì thêm năm. `today` là `yyyy-MM-dd` theo múi giờ tenant.
func claimedAt(_ createdAt: String, today: String, _ zone: TimeZone) -> String? {
    guard let at = parseInstant(createdAt) else { return nil }
    let day = dayString(at, zone)
    return "\(formatTime(at, zone)) \(day.prefix(4) == today.prefix(4) ? invoiceDayMonth(day) : invoiceDayMonthYear(day))"
}

/// [T11] Mục "Phụ huynh báo đã chuyển". Tách khỏi `ReceivablesModel`: bên này lỗi thì bên kia vẫn dùng được (D2).
/// Cùng ca kiểm thử với `PendingClaimsViewModelTest` bên Android.
@Observable @MainActor
final class PendingClaimsModel {
    /// Báo lâu nhất lên trước; `nil` = chưa tải xong lần đầu.
    private(set) var items: [PendingClaimDTO]?
    private(set) var failed = false
    /// Làm mới lỗi khi đã có dữ liệu: màn báo rồi gọi `refreshErrorShown`.
    private(set) var refreshError = false

    private let source: any TransferClaimDataSource
    private var job: Task<Void, Never>?

    init(source: any TransferClaimDataSource) { self.source = source }

    /// Mở mục, quay lại từ màn khác, kéo để làm mới, Thử lại. Bỏ lượt đang bay: có thể còn lần báo vừa xử lý.
    func refresh() async {
        job?.cancel()
        failed = false
        refreshError = false
        let next = Task { await load() }
        job = next
        await next.value
    }

    private func load() async {
        do {
            let fresh = try await fetchAll()
            if Task.isCancelled { return }
            items = fresh
        } catch {
            if Task.isCancelled { return }
            failed = items == nil
            refreshError = items != nil
        }
    }

    /// Server trả mới trước nên phải đủ trang mới thấy lần báo lâu nhất. Danh sách đổi giữa hai trang thì tải lại một lần.
    private func fetchAll() async throws -> [PendingClaimDTO] {
        var (rows, total) = try await fetchPages()
        if rows.count != total { rows = try await fetchPages().rows }
        return rows.reversed()
    }

    private func fetchPages() async throws -> (rows: [PendingClaimDTO], total: Int) {
        var page = 1
        var last = try await source.pendingClaims(page: page)
        var rows = last.items
        while !last.items.isEmpty, page * claimsPageSize < last.total {
            page += 1
            last = try await source.pendingClaims(page: page)
            rows += last.items
        }
        var seen: Set<String> = []
        return (rows.filter { seen.insert($0.id).inserted }, last.total)
    }

    func refreshErrorShown() { refreshError = false }
}
