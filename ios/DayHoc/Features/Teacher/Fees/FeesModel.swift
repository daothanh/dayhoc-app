import Foundation
import Observation

/// Kết quả "Chốt & gửi", màn báo một lần rồi gọi `noticeShown()`.
enum FeesNotice: Equatable {
    case sent(Int)
    case failed(IssueError)
}

/// [T10] Tab Học phí, mục Kỳ này: kỳ mới nhất, hóa đơn của kỳ (phân trang, lọc theo trạng thái), "Chốt & gửi" (T10b).
/// Cùng ca kiểm thử với `FeesViewModelTest` bên Android.
@Observable @MainActor
final class FeesModel {
    /// Kỳ mới nhất; `nil` khi chưa có kỳ nào (A30) hoặc chưa tải xong.
    private(set) var period: BillingPeriodDTO?
    private(set) var invoices: [InvoiceSummaryDTO] = []
    /// Tổng số hóa đơn của bộ lọc hiện tại (server).
    private(set) var total = 0
    private(set) var page = 0
    private(set) var chip: FeeChip = .all
    /// Chưa có dữ liệu: skeleton.
    private(set) var loading = true
    private(set) var loaded = false
    /// Đổi chip: thẻ kỳ giữ nguyên, danh sách đang tải.
    private(set) var listLoading = false
    /// Lần tải đầu lỗi: trạng thái lỗi + Thử lại.
    private(set) var failed = false
    /// Làm mới lỗi khi đã có dữ liệu: tăng một, màn báo toast.
    private(set) var refreshFailures = 0
    private(set) var loadingMore = false
    /// Hộp thoại T10b đang mở.
    var confirming = false
    private(set) var sending = false
    private(set) var notice: FeesNotice?
    /// Hóa đơn bị bỏ qua ở lần chốt gần nhất (banner).
    private(set) var skipped: SkippedSummary?

    var hasMore: Bool { invoices.count < total }

    private let source: any FeesDataSource
    /// Một khóa cho mỗi lần xác nhận; giữ nguyên khi thử lại sau lỗi mạng, khóa mới sau lỗi server từ chối hẳn (vd. CONFLICT_STALE).
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var task: Task<Void, Never>?

    init(source: any FeesDataSource) {
        self.source = source
    }

    /// Mở tab, kéo làm mới, Thử lại. Lần gọi mới hủy lần đang chạy; lần bị hủy không ghi gì.
    func refresh() async {
        task?.cancel()
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        let chip = chip
        if !loaded { loading = true }
        failed = false
        do {
            let latest = try await source.latestPeriod()
            var first: InvoicePageDTO?
            if let latest { first = try await source.invoices(periodId: latest.id, page: 1, status: chipStatus(chip)) }
            try Task.checkCancellation()
            guard chip == self.chip else { return }
            period = latest
            invoices = first?.items ?? []
            total = first?.total ?? 0
            page = 1
            loaded = true
        } catch {
            if Task.isCancelled || error is CancellationError || chip != self.chip { return }
            if loaded { refreshFailures += 1 } else { failed = true }
        }
        loading = false
        listLoading = false
    }

    /// Chọn chip trạng thái: tải lại trang đầu theo bộ lọc mới.
    func select(_ chip: FeeChip) async {
        guard chip != self.chip else { return }
        self.chip = chip
        invoices = []
        total = 0
        page = 0
        listLoading = loaded
        await refresh()
    }

    /// Dòng cuối hiện ra thì tải trang kế. Lỗi thì giữ trang, cuộn lại sẽ thử lại.
    func loadMoreIfLast(_ id: String) async {
        guard id == invoices.last?.id, let period, hasMore, !loadingMore, loaded else { return }
        let chip = chip
        let next = page + 1
        loadingMore = true
        defer { loadingMore = false }
        guard let more = try? await source.invoices(periodId: period.id, page: next, status: chipStatus(chip)), chip == self.chip else { return }
        let known = Set(invoices.map(\.id))
        invoices += more.items.filter { !known.contains($0.id) }
        total = more.total
        page = next
    }

    /// Chạm "Chốt & gửi N hóa đơn": mở T10b.
    func askIssue() {
        if canIssue(period, sending: sending) { confirming = true }
    }

    /// "Chốt & gửi" trong T10b: chốt mọi bản nháp của kỳ rồi tải lại.
    func issue() async {
        guard let period, canIssue(period, sending: sending) else { return }
        confirming = false
        sending = true
        skipped = nil
        let source = source
        let body = IssueRequest(invoiceIds: nil)
        do {
            let result = try await keys.run("issue:\(period.id)", "all") { try await source.issue(periodId: period.id, body, key: $0) }
            sending = false
            notice = result.issuedCount > 0 ? .sent(result.issuedCount) : nil
            skipped = skippedSummary(result.skipped)
            await refresh()
        } catch {
            sending = false
            let e = issueError(error as? APIError ?? APIError(kind: .invalidResponse))
            notice = .failed(e)
            // Kỳ đã đổi hoặc không còn: tải lại cho đúng số liệu.
            if e == .stale || e == .notFound { await refresh() }
        }
    }

    func noticeShown() { notice = nil }
}
