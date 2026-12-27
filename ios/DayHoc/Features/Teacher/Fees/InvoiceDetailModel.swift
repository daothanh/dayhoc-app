import Foundation
import Observation

/// Kết quả điều chỉnh / hủy, màn báo một lần rồi gọi `noticeShown()`.
enum TeacherInvoiceNotice: Equatable {
    case adjusted
    case voided
    /// Lỗi đã đóng sheet / hộp thoại; còn mở thì báo tại chỗ bằng `writeError`.
    case failed(InvoiceWriteError)
    /// Vừa hủy hóa đơn cũ, màn này là hóa đơn thay thế.
    case replaced
    case issueSent
    case issueSettled
    case issueZeroAmount
    case issueNotDraft
    /// Chưa rõ đã chốt chưa; `settle` = hóa đơn 0 đ.
    case issueUnknown(settle: Bool)
    case issueFailed(IssueError)
    case refreshFailed
}

/// [T10a] Chi tiết hóa đơn của giáo viên: các dòng, thêm giảm trừ / phụ thu (bản nháp), hủy hóa đơn (đã phát hành, chưa có khoản thu).
/// Bản nháp chốt riêng được. Hóa đơn thay thế: tải thêm hóa đơn đã hủy để so. `replaced` = vừa mở ra sau khi hủy hóa đơn cũ.
/// `onChanged` báo T10 sau khi lưu điều chỉnh, hủy, chốt, hoặc tải lại thấy trạng thái hay các dòng đã đổi: tô dòng và tải lại kỳ.
/// Cùng ca kiểm thử với `InvoiceDetailViewModelTest`, `InvoiceReplacementViewModelTest`, `IssueInvoiceViewModelTest` bên Android.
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
    private(set) var voidChoice: VoidChoice?
    /// Bấm hủy khi chưa chọn cách hủy.
    private(set) var voidChoiceMissing = false
    private(set) var voidReason = ""
    private(set) var voidProblem: FieldProblem?
    private(set) var voiding = false
    /// Hủy xong có hóa đơn thay thế: màn mở nó rồi gọi `replacementOpened()`.
    private(set) var openReplacement: String?
    /// Hóa đơn đã hủy mà hóa đơn này thay thế, để so tổng và liệt kê khoản chưa thêm lại.
    private(set) var original: TeacherInvoiceDTO?
    private(set) var originalFailed = false
    /// Đang tải lại trước khi mở hộp chốt.
    private(set) var checkingIssue = false
    private(set) var confirmingIssue = false
    private(set) var issuing = false
    /// Tổng giáo viên đã xem trước khi server báo số khác; còn tới khi chốt lại hoặc giáo viên tự điều chỉnh.
    private(set) var changedFrom: Int?
    /// Biết số đã đổi nhưng chưa tải được số mới: khóa nút chốt tới khi `loadNewTotal()` xong.
    private(set) var newTotalFailed = false
    private(set) var offline: Bool
    private(set) var notice: TeacherInvoiceNotice?

    var originalPending: Bool { invoice?.replacesInvoiceId != nil && original == nil && !originalFailed }

    var totalChanged: Bool {
        if newTotalFailed { return true }
        guard let changedFrom, let invoice else { return false }
        return invoice.totalAmount != changedFrom
    }

    var canIssue: Bool {
        guard let invoice, showIssue(invoice), issueMode(invoice) != .blocked else { return false }
        // Sheet điều chỉnh đang mở thì không chốt; tải lại thấy hết điều chỉnh được thì sheet đã tự ẩn, không khóa nút.
        let adjustOpen = adjusting != nil && canAdjust(invoice)
        return !originalPending && !checkingIssue && !issuing && !saving && !adjustOpen && !newTotalFailed && !offline
    }

    /// Khoản tay của hóa đơn cũ chưa thêm lại; rỗng khi chưa tải được hóa đơn cũ.
    var missing: [InvoiceLineDTO] {
        guard let invoice, let original else { return [] }
        return missingAdjustments(original: original, replacement: invoice)
    }

    /// Sheet điều chỉnh hoặc hộp hủy đang hiện và đã gõ gì đó.
    var hasUnsavedChanges: Bool {
        guard let invoice else { return false }
        return adjusting != nil && canAdjust(invoice) && !(amount.isBlank && description.isBlank && reason.isBlank)
            || confirmingVoid && voidAction(invoice) == .enabled && !voidReason.isBlank
    }

    private let source: any FeesDataSource
    private let invoiceId: String
    private let replaced: Bool
    private let connectivity: any ConnectivityMonitor
    @ObservationIgnored private let onChanged: (TeacherInvoiceDTO) -> Void
    /// Một khóa cho mỗi nội dung gửi: thử lại sau lỗi mạng / đang xử lý dùng lại khóa, server trả lời hẳn thì khóa mới.
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    @ObservationIgnored private var originalTask: Task<Void, Never>?

    init(
        source: any FeesDataSource, invoiceId: String, replaced: Bool = false, connectivity: any ConnectivityMonitor,
        onChanged: @escaping (TeacherInvoiceDTO) -> Void = { _ in }
    ) {
        self.source = source
        self.invoiceId = invoiceId
        self.replaced = replaced
        self.connectivity = connectivity
        offline = !connectivity.isOnline
        self.onChanged = onChanged
    }

    func watchConnectivity() async {
        for await online in connectivity.updates() { offline = !online }
    }

    /// Lần đầu, Thử lại, tải lại sau khi ghi lỗi. Đang tải thì chờ lần đang chạy.
    func load() async { await load(notify: false) }

    /// Màn hiện ra: mở, hoặc quay về từ T11d và hóa đơn khác; tải lại lỗi thì báo, giữ hóa đơn cũ.
    /// Đang ghi hoặc sắp chốt thì thôi: bản đọc trước lúc ghi về sau sẽ đè kết quả.
    func reload() async {
        guard !saving, !voiding, !issuing, !confirmingIssue else { return }
        await load(notify: true)
    }

    /// "Thử lại" khi chưa tải được số mới.
    func loadNewTotal() async { await load(notify: false, seen: changedFrom) }

    /// `seen`: tổng server vừa từ chối; nút chốt khóa tới khi có số mới.
    private func load(notify: Bool, seen: Int? = nil) async {
        if let loadTask { return await loadTask.value }
        checkingIssue = seen != nil
        await runLoad { await self.fetch(notify: notify, seen: seen) }
    }

    private func runLoad(_ work: @escaping @MainActor () async -> Void) async {
        let t = Task { await work() }
        loadTask = t
        await t.value
        if loadTask == t { loadTask = nil }
    }

    /// Trước mỗi lần ghi: GET đang bay có thể trả hóa đơn trước lần ghi này.
    private func cancelLoad() {
        loadTask?.cancel()
        loadTask = nil
        checkingIssue = false
    }

    private func fetch(notify: Bool, seen: Int?) async {
        if invoice == nil { loading = true }
        failed = false
        notFound = false
        do {
            let fresh = try await source.invoice(id: invoiceId)
            if Task.isCancelled { return }
            accept(fresh)
            if let seen {
                changedFrom = seen
                if !isDraftInvoice(fresh) {
                    notice = .issueNotDraft
                } else if fresh.totalAmount == seen {
                    // Tải lại vẫn ra số cũ: không có số mới để hiện.
                    notice = .issueFailed(.stale)
                }
            }
        } catch {
            if Task.isCancelled { return }
            if (error as? APIError)?.status == 404 {
                notFound = true
                invoice = nil
            } else if let seen {
                changedFrom = seen
                newTotalFailed = true
            } else if invoice == nil {
                failed = true
            } else if notify {
                notice = .refreshFailed
            }
        }
        loading = false
        if seen != nil { checkingIssue = false }
    }

    /// Hóa đơn vừa tải: hộp thoại hủy tự đóng khi không còn hủy được, báo T10 khi trạng thái hoặc các dòng đã đổi (vd. lệnh trước mất phản hồi).
    private func accept(_ fresh: TeacherInvoiceDTO) {
        let before = invoice
        invoice = fresh
        newTotalFailed = false
        if voidAction(fresh) != .enabled { confirmingVoid = false }
        if replaced, before == nil, isDraftInvoice(fresh) { notice = .replaced }
        if let before, before.status != fresh.status || before.lines != fresh.lines { onChanged(fresh) }
        if !originalFailed { startOriginal() }
    }

    /// Tải hóa đơn đã hủy (không đổi nữa nên chỉ tải một lần); "Thử lại" khi lỗi.
    func loadOriginal() async {
        startOriginal()
        await originalTask?.value
    }

    private func startOriginal() {
        guard let id = invoice?.replacesInvoiceId, original == nil, originalTask == nil else { return }
        originalFailed = false
        originalTask = Task {
            do { original = try await source.invoice(id: id) } catch { originalFailed = true }
            originalTask = nil
        }
    }

    func openAdjust(_ type: AdjustType) {
        guard let invoice, canAdjust(invoice), !checkingIssue, !confirmingIssue, !issuing else { return }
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
        amount = amountDigits(v, max: adjustAmountMax)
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
            changedFrom = nil
            newTotalFailed = false
            notice = .adjusted
            onChanged(updated)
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
        voidChoice = nil
        voidChoiceMissing = false
        voidReason = ""
        voidProblem = nil
        writeError = nil
        confirmingVoid = true
    }

    func dismissVoid() {
        guard !voiding else { return }
        confirmingVoid = false
    }

    func chooseVoid(_ choice: VoidChoice) {
        guard !voiding else { return }
        if voidChoice != choice { writeError = nil }
        voidChoice = choice
        voidChoiceMissing = false
    }

    /// Ô vừa nhận focus, SwiftUI ghi lại đúng chuỗi cũ: chưa sửa gì thì giữ câu lỗi.
    func setVoidReason(_ v: String) {
        guard v != voidReason else { return }
        voidReason = v
        voidProblem = nil
    }

    func confirmVoid() async {
        guard !voiding, confirmingVoid else { return }
        voidChoiceMissing = voidChoice == nil
        voidProblem = textProblem(voidReason, max: reasonMax)
        guard let voidChoice, voidProblem == nil else { return }
        let body = voidRequest(voidChoice, reason: voidReason)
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
            // Có thể có cả khi chọn "Chỉ hủy": lần gửi trước mất phản hồi đã tạo hóa đơn thay thế.
            openReplacement = result.replacementInvoiceId ?? result.invoice.replacementInvoiceId
            notice = openReplacement == nil ? .voided : nil
            onChanged(result.invoice)
        } catch {
            voiding = false
            let apiError = error as? APIError ?? APIError(kind: .invalidResponse)
            let e = voidError(apiError)
            if e == .validation {
                // 422 không phải do lý do: server cũ chưa nhận cờ tạo hóa đơn thay thế, hóa đơn chưa bị hủy, vẫn chọn "Chỉ hủy" được.
                if body.createReplacementDraft == true, apiError.fieldErrors["reason"] == nil { writeError = .generic } else { voidProblem = .invalid }
            } else if keepsVoidDialog(e) {
                // Chưa rõ đã hủy chưa: giữ hộp thoại và khóa, tải lại; đã hủy thì hộp thoại tự đóng.
                writeError = e
            } else {
                confirmingVoid = false
                notice = .failed(e)
            }
            switch e {
            case .network, .notFound, .stale, .notIssued, .carryOver, .alreadyVoid: await load()
            default: break
            }
        }
    }

    func replacementOpened() { openReplacement = nil }

    /// Chạm nút chốt riêng: tải lại rồi mới mở hộp thoại, vì nợ chuyển kỳ và điều chỉnh có thể vừa đổi.
    func askIssue() async {
        guard canIssue else { return }
        cancelLoad()
        checkingIssue = true
        await runLoad { await self.checkIssue() }
    }

    private func checkIssue() async {
        let seen = invoice?.totalAmount
        do {
            let fresh = try await source.invoice(id: invoiceId)
            if Task.isCancelled { return }
            accept(fresh)
            confirmingIssue = isDraftInvoice(fresh) && issueMode(fresh) != .blocked
            // Nút sắp biến mất: màn nói vì sao.
            if !isDraftInvoice(fresh) { notice = .issueNotDraft } else if issueMode(fresh) == .blocked { changedFrom = seen }
        } catch {
            if Task.isCancelled { return }
            notice = .refreshFailed
        }
        checkingIssue = false
    }

    func dismissIssue() { confirmingIssue = false }

    /// Chốt riêng hóa đơn này, kể cả khi kỳ đã `closed`.
    func issue() async {
        guard let inv = invoice, let periodId = inv.periodId, confirmingIssue, !issuing else { return }
        let settle = issueMode(inv) == .settle
        let body = IssueRequest(invoiceIds: [invoiceId], expectedTotalAmount: inv.totalAmount)
        let source = source
        cancelLoad()
        confirmingIssue = false
        issuing = true
        changedFrom = nil
        do {
            // Khóa gắn với các khoản đang chốt: thêm phụ thu rồi chốt lại không được nhận kết quả cũ của khóa trước.
            let result = try await keys.run("issue:\(invoiceId)", (body, inv.lines.map { "\($0.kind) \($0.amount)" })) {
                try await source.issue(periodId: periodId, body, key: $0)
            }
            let outcome = issueOutcome(result)
            // GET mở lại màn trong lúc chốt có thể còn trả bản nháp cũ.
            cancelLoad()
            issuing = false
            notice = switch outcome {
            case .sent: .issueSent
            case .settled: .issueSettled
            case .zeroAmount: .issueZeroAmount
            case .notDraft: .issueNotDraft
            case .failed: .issueFailed(.generic)
            }
            if outcome == .sent || outcome == .settled {
                // Hết là bản nháp ngay trên máy, phòng khi tải lại lỗi.
                var issued = inv
                issued.status = (result.totalAmount == 0 ? InvoiceStatus.paid : .issued).rawValue
                issued.totalAmount = result.totalAmount
                issued.remainingAmount = result.totalAmount
                invoice = issued
                onChanged(issued)
            }
            await load()
        } catch {
            cancelLoad()
            issuing = false
            let apiError = error as? APIError ?? APIError(kind: .invalidResponse)
            if DayHoc.totalChanged(apiError) { return await load(notify: false, seen: inv.totalAmount) }
            let e = issueError(apiError)
            notice = e == .network ? .issueUnknown(settle: settle) : .issueFailed(e)
            if e == .network || e == .stale || e == .notFound { await load() }
        }
    }

    func noticeShown() { notice = nil }
}
