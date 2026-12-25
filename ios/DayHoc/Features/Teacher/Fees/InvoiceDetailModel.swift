import Foundation
import Observation

/// Kết quả điều chỉnh / hủy, màn báo một lần rồi gọi `noticeShown()`.
enum TeacherInvoiceNotice: Equatable {
    case adjusted
    case voided
    /// Lỗi đã đóng sheet / hộp thoại; còn mở thì báo tại chỗ bằng `writeError`.
    case failed(InvoiceWriteError)
}

/// [T10a] Chi tiết hóa đơn của giáo viên: các dòng, thêm giảm trừ / phụ thu (bản nháp), hủy hóa đơn (đã phát hành, chưa có khoản thu).
/// `onChanged` báo T10 sau khi lưu điều chỉnh hoặc hủy: tô dòng và tải lại kỳ. Cùng ca kiểm thử với `InvoiceDetailViewModelTest` bên Android.
@Observable @MainActor
final class TeacherInvoiceModel {
    private(set) var invoice: TeacherInvoiceDTO?
    private(set) var loading = true
    private(set) var failed = false
    private(set) var notFound = false
    var sessionsExpanded = false
    /// Sheet điều chỉnh đang mở (giảm trừ hay phụ thu); `nil` = đóng.
    var adjusting: AdjustType?
    /// Chỉ chữ số; màn hiện kèm dấu chấm nghìn.
    private(set) var amount = ""
    private(set) var description = ""
    private(set) var reason = ""
    /// Lỗi theo ô: hiện sau lần bấm Lưu đầu tiên hoặc khi server trả 422.
    private(set) var problems: [AdjustField: FieldProblem] = [:]
    private(set) var saving = false
    /// Lỗi ghi khi sheet hoặc hộp thoại hủy còn mở: hiện ngay trong đó, toast bị sheet che.
    private(set) var writeError: InvoiceWriteError?
    /// Hộp thoại "Hủy hóa đơn" đang mở.
    private(set) var confirmingVoid = false
    private(set) var voidReason = ""
    private(set) var voidProblem: FieldProblem?
    private(set) var voiding = false
    private(set) var notice: TeacherInvoiceNotice?

    private let source: any FeesDataSource
    private let invoiceId: String
    @ObservationIgnored private let onChanged: (String) -> Void
    /// Một khóa cho mỗi nội dung gửi: thử lại sau lỗi mạng / đang xử lý dùng lại khóa, server trả lời hẳn thì khóa mới.
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var loadTask: Task<Void, Never>?

    init(source: any FeesDataSource, invoiceId: String, onChanged: @escaping (String) -> Void = { _ in }) {
        self.source = source
        self.invoiceId = invoiceId
        self.onChanged = onChanged
    }

    /// Lần đầu, Thử lại, tải lại sau khi ghi lỗi. Đang tải thì chờ lần đang chạy.
    func load() async {
        if let loadTask { return await loadTask.value }
        let t = Task { await fetch() }
        loadTask = t
        await t.value
        if loadTask == t { loadTask = nil }
    }

    /// Trước mỗi lần ghi: GET đang bay có thể trả hóa đơn trước lần ghi này.
    private func cancelLoad() {
        loadTask?.cancel()
        loadTask = nil
    }

    private func fetch() async {
        if invoice == nil { loading = true }
        failed = false
        notFound = false
        do {
            let fresh = try await source.invoice(id: invoiceId)
            if Task.isCancelled { return }
            invoice = fresh
        } catch {
            if Task.isCancelled { return }
            if (error as? APIError)?.status == 404 {
                notFound = true
                invoice = nil
            } else if invoice == nil {
                failed = true
            }
        }
        loading = false
    }

    func openAdjust(_ type: AdjustType) {
        guard let invoice, canAdjust(invoice) else { return }
        amount = ""
        description = ""
        reason = ""
        problems = [:]
        writeError = nil
        adjusting = type
    }

    func dismissAdjust() {
        guard !saving else { return }
        adjusting = nil
    }

    func setAmount(_ v: String) {
        amount = String(v.filter { $0.isASCII && $0.isNumber }.prefix(10))
        problems[.amount] = nil
    }

    func setDescription(_ v: String) {
        description = v
        problems[.description] = nil
    }

    /// Gõ tay hoặc chọn chip gợi ý.
    func setReason(_ v: String) {
        reason = v
        problems[.reason] = nil
    }

    /// Chip gợi ý: điền lý do, và mô tả nếu còn trống.
    func pickSuggestion(_ text: String) {
        if description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { setDescription(text) }
        setReason(text)
    }

    func saveAdjust() async {
        guard let type = adjusting, !saving else { return }
        let found = adjustProblems(amount: amount, description: description, reason: reason)
        guard found.isEmpty, let value = parseAmount(amount) else {
            problems = found
            return
        }
        let body = adjustmentRequest(type, amount: value, description: description, reason: reason)
        let source = source
        let id = invoiceId
        cancelLoad()
        saving = true
        writeError = nil
        do {
            let updated = try await keys.run("adjust:\(id)", body) { try await source.adjust(invoiceId: id, body, key: $0) }
            invoice = updated
            saving = false
            adjusting = nil
            notice = .adjusted
            onChanged(id)
        } catch {
            saving = false
            let apiError = error as? APIError ?? APIError(kind: .invalidResponse)
            let e = invoiceWriteError(apiError)
            switch e {
            case .validation:
                // Nội dung giữ nguyên trong sheet: sửa rồi lưu lại.
                let fields = adjustFieldErrors(apiError)
                problems = fields.isEmpty ? [.amount: .invalid] : fields
            case .immutable, .notFound:
                // Không sửa được nữa: đóng sheet, tải lại để thấy trạng thái mới.
                adjusting = nil
                notice = .failed(e)
            default:
                // Chưa rõ đã lưu chưa: giữ sheet và khóa, lưu lại cùng nội dung thì server không ghi hai lần.
                writeError = e
            }
            if e == .immutable || e == .notFound || e == .network || e == .validation { await load() }
        }
    }

    func askVoid() {
        guard let invoice, voidAction(invoice) == .enabled else { return }
        voidReason = ""
        voidProblem = nil
        writeError = nil
        confirmingVoid = true
    }

    func dismissVoid() {
        guard !voiding else { return }
        confirmingVoid = false
    }

    func setVoidReason(_ v: String) {
        voidReason = v
        voidProblem = nil
    }

    func confirmVoid() async {
        guard !voiding, confirmingVoid else { return }
        if let p = textProblem(voidReason, max: reasonMax) {
            voidProblem = p
            return
        }
        let body = VoidInvoiceRequest(reason: voidReason.trimmingCharacters(in: .whitespacesAndNewlines))
        let source = source
        let id = invoiceId
        cancelLoad()
        voiding = true
        writeError = nil
        do {
            let result = try await keys.run("void:\(id)", body) { try await source.voidInvoice(invoiceId: id, body, key: $0) }
            invoice = result.invoice
            voiding = false
            confirmingVoid = false
            notice = .voided
            onChanged(id)
        } catch {
            voiding = false
            let e = invoiceWriteError(error as? APIError ?? APIError(kind: .invalidResponse))
            switch e {
            case .validation: voidProblem = .invalid
            // Chưa rõ đã hủy chưa: giữ hộp thoại và khóa, tải lại; đã hủy thì hộp thoại tự ẩn.
            case .network, .inProgress, .rateLimited: writeError = e
            default:
                confirmingVoid = false
                notice = .failed(e)
            }
            if e == .stale || e == .notFound || e == .network { await load() }
        }
    }

    func noticeShown() { notice = nil }
}
