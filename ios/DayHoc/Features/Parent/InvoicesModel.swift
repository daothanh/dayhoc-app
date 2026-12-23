import Foundation
import Observation

/// [P03] Tab Học phí: danh sách hóa đơn của các con, phân trang con trỏ, lọc theo con.
/// `onError` nhận lỗi API (403 `CONSENT_REQUIRED` → P01a qua `ParentModel.handleAPIError`). Cùng ca kiểm thử với `InvoicesViewModel` bên Android.
@Observable @MainActor
final class InvoicesModel {
    private(set) var items: [FamilyInvoiceSummaryDTO] = []
    /// Lọc theo con (chip khi có ≥ 2 con); `nil` = mọi con.
    private(set) var studentId: String?
    /// Chưa có dữ liệu cho bộ lọc hiện tại: skeleton.
    private(set) var loading = true
    private(set) var loaded = false
    private(set) var loadingMore = false
    /// Lần tải đầu lỗi: trạng thái lỗi + Thử lại. Làm mới lỗi khi đã có dữ liệu thì giữ dữ liệu cũ.
    private(set) var failed = false
    private(set) var offline = false

    @ObservationIgnored var onError: (APIError) async -> Void = { _ in }

    private(set) var nextCursor: String?
    private let source: any ParentDataSource
    /// Lần tải trang đầu đang chạy: đổi bộ lọc thì hủy.
    private var refreshTask: Task<Void, Never>?

    init(source: any ParentDataSource) {
        self.source = source
    }

    /// Trang đầu của bộ lọc hiện tại: mở tab, quay lại từ chi tiết, Thử lại. Đang tải thì chờ lần đang chạy.
    func refresh() async {
        if let refreshTask { return await refreshTask.value }
        let task = Task { await loadFirst() }
        refreshTask = task
        await task.value
        if refreshTask == task { refreshTask = nil }
    }

    private func loadFirst() async {
        let filter = studentId
        if !loaded { loading = true }
        failed = false
        do {
            let page = try await source.invoices(studentId: filter, cursor: nil)
            guard !Task.isCancelled, filter == studentId else { return }
            items = page.items
            nextCursor = page.nextCursor
            loaded = true
            offline = false
        } catch {
            guard !Task.isCancelled, !(error is CancellationError), filter == studentId else { return }
            let api = error as? APIError
            offline = api?.isOffline ?? false
            if !loaded { failed = true }
            if let api { await onError(api) }
        }
        loading = false
    }

    /// Chọn chip con (`nil` = Tất cả): bỏ trang đang tải của bộ lọc cũ rồi tải lại từ đầu.
    func select(_ id: String?) async {
        guard id != studentId else { return }
        refreshTask?.cancel()
        refreshTask = nil
        studentId = id
        items = []
        nextCursor = nil
        loaded = false
        loading = true
        await refresh()
    }

    /// Dòng cuối hiện ra thì tải trang kế. Lỗi thì giữ con trỏ, cuộn lại sẽ thử lại.
    func loadMoreIfLast(_ id: String) async {
        guard id == items.last?.id, let cursor = nextCursor, !loadingMore, refreshTask == nil else { return }
        let filter = studentId
        loadingMore = true
        defer { loadingMore = false }
        do {
            let page = try await source.invoices(studentId: filter, cursor: cursor)
            guard filter == studentId else { return }
            let known = Set(items.map(\.id))
            items += page.items.filter { !known.contains($0.id) }
            nextCursor = page.nextCursor
        } catch {
            if let api = error as? APIError { await onError(api) }
        }
    }
}

/// [P03] Chi tiết hóa đơn kèm VietQR (Figma C07, C09, C10, C23).
@Observable @MainActor
final class InvoiceDetailModel {
    private(set) var invoice: FamilyInvoiceDTO?
    private(set) var loading = true
    private(set) var failed = false
    /// 404: không phải hóa đơn của con đã liên kết.
    private(set) var notFound = false
    private(set) var offline = false
    /// 403 `CONSENT_REQUIRED`: đóng màn, tab của phụ huynh tải lại và mở P01a.
    private(set) var consentRequired = false
    /// Đếm lần sao chép: màn báo toast mỗi lần tăng; `copied` là trường vừa chép.
    private(set) var copyCount = 0
    private(set) var copied: CopyField?

    private let source: any ParentDataSource
    let invoiceId: String
    private var inFlight = false

    init(source: any ParentDataSource, invoiceId: String) {
        self.source = source
        self.invoiceId = invoiceId
    }

    /// Lần đầu, Thử lại (cả khi chưa tạo được mã QR).
    func load() async {
        guard !inFlight else { return }
        inFlight = true
        defer { inFlight = false }
        loading = invoice == nil
        failed = false
        notFound = false
        do {
            invoice = try await source.invoice(id: invoiceId)
            offline = false
        } catch {
            let api = error as? APIError
            if api?.consentTermsVersion != nil {
                consentRequired = true
            } else if api?.status == 404 {
                notFound = true
            } else {
                offline = api?.isOffline ?? false
                if invoice == nil { failed = true }
            }
        }
        loading = false
    }

    /// Giá trị đưa vào clipboard cho `field`; `nil` khi chưa có (không báo).
    func copy(_ field: CopyField) -> String? {
        guard let invoice, let value = copyValue(invoice, field) else { return nil }
        copied = field
        copyCount += 1
        return value
    }
}
