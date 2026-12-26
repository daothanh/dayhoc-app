import Foundation
import Observation

/// Kết quả "Chốt & gửi", màn báo một lần rồi gọi `noticeShown()`.
enum FeesNotice: Equatable {
    case sent(Int)
    case failed(IssueError)
    /// Kiểm lại trước khi mở T10b thì không còn bản nháp nào để gửi.
    case nothingToIssue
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
    /// Đổi chip mà tải danh sách lỗi: dòng lỗi + Thử lại thay cho "Không có hóa đơn".
    private(set) var listFailed = false
    /// Lần tải trang kế gần nhất lỗi: dòng "Thử lại" ở cuối danh sách.
    private(set) var loadMoreFailed = false
    /// Đang tải lại kỳ trước khi mở T10b (số N, tổng tiền phải là số hiện tại).
    private(set) var checking = false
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
    /// Hóa đơn vừa sửa hoặc hủy ở T10a: dòng tô nổi (Figma A14) tới khi đổi chip hoặc sửa hóa đơn khác.
    private(set) var highlightId: String?

    var hasMore: Bool { invoices.count < total }

    private let source: any FeesDataSource
    /// Một khóa cho mỗi lần xác nhận; giữ nguyên khi thử lại sau lỗi mạng, khóa mới sau lỗi server từ chối hẳn (vd. CONFLICT_STALE).
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var moreTask: Task<InvoicePageDTO, Error>?

    init(source: any FeesDataSource) {
        self.source = source
    }

    /// Mở tab, kéo làm mới, Thử lại. Lần gọi mới hủy lần đang chạy; lần bị hủy không ghi gì.
    func refresh() async {
        task?.cancel()
        // Trang kế của bộ lọc cũ không được ghi đè trang đầu mới.
        moreTask?.cancel()
        loadingMore = false
        loadMoreFailed = false
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        let chip = chip
        if !loaded { loading = true }
        failed = false
        listFailed = false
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
            // Đổi chip lỗi: danh sách rỗng không có nghĩa là "không có hóa đơn".
            if listLoading { listFailed = true } else if loaded { refreshFailures += 1 } else { failed = true }
        }
        loading = false
        listLoading = false
    }

    /// T10a vừa lưu điều chỉnh hoặc hủy `invoiceId`: tô dòng, tải lại thẻ kỳ và danh sách.
    func markChanged(_ invoiceId: String) async {
        highlightId = invoiceId
        await refresh()
    }

    /// Chọn chip trạng thái: tải lại trang đầu theo bộ lọc mới.
    func select(_ chip: FeeChip) async {
        guard chip != self.chip else { return }
        self.chip = chip
        highlightId = nil
        invoices = []
        total = 0
        page = 0
        listLoading = loaded
        await refresh()
    }

    /// Dòng cuối hiện ra thì tải trang kế.
    func loadMoreIfLast(_ id: String) async {
        guard id == invoices.last?.id, !loadMoreFailed else { return }
        await loadMore()
    }

    /// Trang kế; "Thử lại" ở cuối danh sách gọi lại khi lỗi. Đổi chip hoặc làm mới thì hủy.
    func loadMore() async {
        guard let period, hasMore, !loadingMore, loaded else { return }
        let source = source
        let chip = chip
        let next = page + 1
        loadingMore = true
        loadMoreFailed = false
        let t = Task { try await source.invoices(periodId: period.id, page: next, status: chipStatus(chip)) }
        moreTask = t
        do {
            let more = try await t.value
            guard !t.isCancelled, chip == self.chip, page == next - 1 else { return }
            let known = Set(invoices.map(\.id))
            invoices += more.items.filter { !known.contains($0.id) }
            total = more.total
            page = next
            loadingMore = false
        } catch {
            guard !t.isCancelled else { return }
            loadingMore = false
            loadMoreFailed = true
        }
    }

    /// Chạm "Chốt & gửi N hóa đơn": tải lại kỳ rồi mới mở T10b, vì `invoiceIds: null` chốt mọi bản nháp đang có lúc gửi.
    /// Không còn bản nháp thì báo và tải lại; lỗi tải thì báo làm mới lỗi, không mở hộp thoại.
    func askIssue() async {
        guard canIssue(period, sending: sending || checking) else { return }
        let old = period?.id
        checking = true
        do {
            let fresh = try await source.latestPeriod()
            checking = false
            period = fresh
            let ok = issueCount(fresh) > 0
            if ok { confirming = true } else { notice = .nothingToIssue }
            if !ok || fresh?.id != old { await refresh() }
        } catch {
            checking = false
            refreshFailures += 1
        }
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
            // Hết bản nháp ngay trên máy: nút tắt cho tới khi tải lại xong.
            self.period?.draftCount = 0
            sending = false
            notice = result.issuedCount > 0 ? .sent(result.issuedCount) : nil
            skipped = skippedSummary(result.skipped)
            await refresh()
        } catch {
            sending = false
            let e = issueError(error as? APIError ?? APIError(kind: .invalidResponse))
            notice = .failed(e)
            // Kỳ đã đổi, không còn, hoặc chưa rõ đã gửi chưa (lỗi kết nối, giữ khóa): tải lại cho đúng số liệu.
            if e == .stale || e == .notFound || e == .network { await refresh() }
        }
    }

    func noticeShown() { notice = nil }
}
