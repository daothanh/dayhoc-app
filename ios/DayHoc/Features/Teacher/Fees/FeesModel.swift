import Foundation
import Observation

/// Kết quả "Chốt & gửi", màn báo một lần rồi gọi `noticeShown()`.
enum FeesNotice: Equatable {
    case sent(Int)
    case failed(IssueError)
    /// Kiểm lại trước khi mở T10b thì không còn bản nháp nào để gửi.
    case nothingToIssue
    /// "Mở" ở banner hóa đơn thay thế: không tìm được hóa đơn để mở.
    case replacementOpenFailed
    /// "Mở" ở banner nhưng các hóa đơn thay thế vừa được chốt hoặc hủy ở nơi khác.
    case replacementGone
}

/// [T10] Tab Học phí, mục Kỳ này: kỳ mới nhất, hóa đơn của kỳ (phân trang, lọc theo trạng thái), "Chốt & gửi" (T10b).
/// Cùng ca kiểm thử với `FeesViewModelTest` bên Android.
@Observable @MainActor
final class FeesModel {
    /// Kỳ đang xem, thường là kỳ mới nhất; `nil` khi chưa có kỳ nào (A30) hoặc chưa tải xong.
    private(set) var period: BillingPeriodDTO?
    /// [period] không phải kỳ mới nhất: thẻ kỳ có "Về kỳ mới nhất".
    private(set) var older = false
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
    /// Hộp thoại T10b đang mở: kỳ sẽ chốt với số vừa tính lại, không đổi theo lần tải danh sách.
    private(set) var confirmPeriod: BillingPeriodDTO?
    private(set) var sending = false
    private(set) var notice: FeesNotice?
    /// Hóa đơn bị bỏ qua ở lần chốt gần nhất (banner).
    private(set) var skipped: [IssueSkippedDTO] = []
    /// Hóa đơn thay thế chưa chốt ở kỳ cũ, hoặc ở kỳ mới nhất đã chốt.
    private(set) var replacement: ReplacementBanner?
    private(set) var openingReplacement = false
    /// Hóa đơn vừa sửa hoặc hủy ở T10a: dòng tô nổi (Figma A14) tới khi đổi chip hoặc sửa hóa đơn khác.
    private(set) var highlightId: String?

    var hasMore: Bool { invoices.count < total }
    var confirming: Bool { confirmPeriod != nil }

    private let source: any FeesDataSource
    /// Kỳ mở từ thông báo hoặc Tổng quan; `nil` = kỳ mới nhất. Không lưu xuống máy: mở lại app là kỳ mới nhất.
    @ObservationIgnored private var wanted: String?
    /// Một khóa cho mỗi lần xác nhận; giữ nguyên khi thử lại sau lỗi mạng, khóa mới sau lỗi server từ chối hẳn (vd. CONFLICT_STALE).
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var moreTask: Task<InvoicePageDTO, Error>?
    @ObservationIgnored private var nameTask: Task<Void, Never>?

    init(source: any FeesDataSource) {
        self.source = source
    }

    /// Mở tab, kéo làm mới, Thử lại. Lần gọi mới hủy lần đang chạy; lần bị hủy không ghi gì.
    func refresh() async {
        task?.cancel()
        // Trang kế của bộ lọc cũ không được ghi đè trang đầu mới.
        moreTask?.cancel()
        nameTask?.cancel()
        // Trang kế tải lỗi hoặc đang tải dở: tải lại gồm cả trang đó, kẻo cuối danh sách không còn gì để tải tiếp.
        // Giữ `loadingMore` trong lúc tải để lượt tải khác thay lượt này vẫn biết.
        loadingMore = loadMoreFailed || loadingMore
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
            let periods = try await source.periods()
            let latest = periods.first
            var shown = periods.first { $0.id == wanted }
            if shown == nil, let w = wanted { shown = try await olderPeriod(w) }
            if shown == nil { shown = latest }
            var banner = replacementBanner(periods)
            var first: InvoicePageDTO?
            if let shown { first = try await loadPages(shown.id, chip, shown.id == period?.id ? page + (loadingMore ? 1 : 0) : 1) }
            try Task.checkCancellation()
            guard chip == self.chip else { return }
            period = shown
            older = shown != nil && shown?.id != latest?.id
            invoices = first?.items ?? []
            total = first?.total ?? 0
            page = first?.page ?? 1
            loadingMore = false
            loaded = true
            if let id = banner?.periodId {
                // Cùng kỳ, cùng số: giữ tên đang hiện trong lúc tải lại tên.
                if let old = replacement, old.periodId == id, old.count == banner?.count { banner?.studentName = old.studentName }
                nameTask = Task { await loadReplacementName(id) }
            }
            replacement = banner
        } catch {
            if Task.isCancelled || error is CancellationError || chip != self.chip { return }
            // Đổi chip lỗi: danh sách rỗng không có nghĩa là "không có hóa đơn".
            if listLoading { listFailed = true } else if loaded { refreshFailures += 1 } else { failed = true }
            loadMoreFailed = loadingMore
            loadingMore = false
        }
        loading = false
        listLoading = false
    }

    /// `nil` = kỳ không còn. Lỗi khác thì ném lại: hiện nhầm kỳ mới nhất là dễ chốt nhầm.
    private func olderPeriod(_ id: String) async throws -> BillingPeriodDTO? {
        do { return try await source.periodTotals(id: id) }
        catch let e as APIError where e.status == 404 { return nil }
    }

    /// Tải lại đủ `pages` trang đã mở, để quay về từ màn khác vẫn đúng vị trí cuộn; danh sách ngắn đi thì dừng sớm.
    private func loadPages(_ periodId: String, _ chip: FeeChip, _ pages: Int) async throws -> InvoicePageDTO {
        var items: [InvoiceSummaryDTO] = []
        var n = 0
        while true {
            n += 1
            let next = try await source.invoices(periodId: periodId, page: n, status: chipStatus(chip), pageSize: feesPageSize)
            let known = Set(items.map(\.id))
            items += next.items.filter { !known.contains($0.id) }
            if n >= pages || n * feesPageSize >= next.total { return InvoicePageDTO(items: items, total: next.total, page: n) }
        }
    }

    /// Tên trên banner; lỗi thì banner bỏ tên, phần còn lại của T10 không ảnh hưởng.
    private func loadReplacementName(_ periodId: String) async {
        let name = try? await findReplacement(periodId)?.studentName
        if !Task.isCancelled { replacement?.studentName = name }
    }

    /// Hóa đơn thay thế chốt được của kỳ, theo `issuable`; bỏ qua bản không chốt được (mở nó thì banner không bao giờ hết).
    /// Server cũ không trả `issuable`: tổng > 0 thì chắc chắn chốt được, chỉ còn bản 0 đ thì đọc từng hóa đơn.
    /// shortcut: chỉ đọc 100 bản nháp đầu của kỳ, thêm phân trang khi có kỳ cũ còn hơn 100 bản nháp.
    private func findReplacement(_ periodId: String) async throws -> InvoiceSummaryDTO? {
        let page = try await source.invoices(periodId: periodId, page: 1, status: InvoiceStatus.draft.rawValue, pageSize: feesMaxPageSize)
        let drafts = page.items.filter { $0.replacesInvoiceId != nil }
        if let found = drafts.first(where: { $0.issuable ?? ($0.totalAmount > 0) }) { return found }
        for draft in drafts where draft.issuable == nil {
            if issueMode(try await source.invoice(id: draft.id)) != .blocked { return draft }
        }
        return nil
    }

    /// "Mở" ở banner: tải lại rồi trả id hóa đơn thay thế cần mở; `nil` = đang tìm, đã hủy, hoặc không mở được (đã báo qua `notice`).
    func openReplacement() async -> String? {
        guard !openingReplacement else { return nil }
        openingReplacement = true
        defer { openingReplacement = false }
        do {
            let banner = replacementBanner(try await source.periods())
            var found: InvoiceSummaryDTO?
            if let banner { found = try await findReplacement(banner.periodId) }
            if Task.isCancelled { return nil }
            if let found { return found.id }
            notice = banner == nil ? .replacementGone : .replacementOpenFailed
            if banner == nil { await refresh() }
        } catch {
            if !Task.isCancelled { notice = .replacementOpenFailed }
        }
        return nil
    }

    /// T10a vừa điều chỉnh, chốt hoặc hủy `invoice`: tô dòng, tải lại thẻ kỳ và danh sách.
    func markChanged(_ invoice: TeacherInvoiceDTO) async {
        highlightId = invoice.id
        skipped = dropSkipped(skipped, invoice)
        // Số trong hộp thoại lấy trước khi hóa đơn đổi.
        confirmPeriod = nil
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
        loadingMore = false
        loadMoreFailed = false
        listLoading = loaded
        await refresh()
    }

    /// Xem kỳ [periodId], kể cả kỳ cũ hơn 12 kỳ gần nhất; kỳ không còn thì hiện kỳ mới nhất. `nil` = về kỳ mới nhất.
    func showPeriod(_ periodId: String?) async {
        guard wanted != periodId else { return }
        wanted = periodId
        // Bỏ hết của kỳ đang hiện, kể cả hộp thoại chốt: không để số kỳ này lẫn sang kỳ kia.
        if let shown = period?.id, shown != periodId {
            loaded = false
            loading = true
            period = nil
            older = false
            invoices = []
            total = 0
            page = 0
            chip = .all
            listLoading = false
            listFailed = false
            loadingMore = false
            loadMoreFailed = false
            confirmPeriod = nil
            notice = nil
            skipped = []
            replacement = nil
            highlightId = nil
        }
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
        let t = Task { try await source.invoices(periodId: period.id, page: next, status: chipStatus(chip), pageSize: feesPageSize) }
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

    /// Chạm "Chốt & gửi N hóa đơn": tính lại số liệu của kỳ rồi mới mở T10b, vì `invoiceIds: null` chốt mọi bản nháp đang có lúc gửi.
    /// Không còn bản nháp thì báo và tải lại; lỗi tải thì báo làm mới lỗi, không mở hộp thoại.
    func askIssue() async {
        guard let id = period?.id, canIssue(period, sending: sending || checking) else { return }
        checking = true
        do {
            let fresh = try await source.periodTotals(id: id)
            checking = false
            // Danh sách vừa tải lại đã sang kỳ mới: không mở hộp thoại của kỳ cũ.
            guard period?.id == id else { return }
            period = fresh
            if issueCount(fresh) > 0 {
                confirmPeriod = fresh
            } else {
                notice = .nothingToIssue
                await refresh()
            }
        } catch {
            checking = false
            refreshFailures += 1
        }
    }

    func dismissIssue() { confirmPeriod = nil }

    /// "Chốt & gửi" trong T10b: chốt mọi bản nháp của kỳ rồi tải lại.
    func issue() async {
        guard let period = confirmPeriod, canIssue(period, sending: sending) else { return }
        confirmPeriod = nil
        sending = true
        skipped = []
        let source = source
        let body = IssueRequest(invoiceIds: nil)
        do {
            // Khóa gắn với số liệu trong hộp thoại: lần trước mất phản hồi rồi kỳ đổi (hủy kèm hóa đơn thay thế) thì không được nhận kết quả cũ.
            let result = try await keys.run("issue:\(period.id)", (body, period)) { try await source.issue(periodId: period.id, body, key: $0) }
            // Hết bản nháp ngay trên máy: nút tắt cho tới khi tải lại xong.
            self.period?.draftCount = 0
            sending = false
            notice = result.issuedCount > 0 ? .sent(result.issuedCount) : nil
            skipped = result.skipped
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
