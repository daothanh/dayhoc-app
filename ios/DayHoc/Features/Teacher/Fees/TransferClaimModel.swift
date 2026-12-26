import CoreGraphics
import Foundation
import Observation

struct ClaimData: Equatable, Sendable {
    let claim: ClaimDTO
    let invoice: TeacherInvoiceDTO
    /// Số còn nợ và trạng thái mới nhất của `invoice`.
    var bill: DebtInvoiceDTO
    /// `nil` = chưa tải được: khóa Xác nhận vì chưa biết còn hóa đơn khác không.
    var debt: StudentDebtDTO?
    /// Khoản thu của lần báo đã xác nhận; `nil` = chưa tải được.
    let payment: DebtPaymentDTO?

    var mode: ClaimMode { claimMode(claim, bill) }

    /// Chưa tải được công nợ thì coi như đã nghỉ: không hứa biên nhận hay báo lại được.
    var studying: Bool { debt?.enrollments.isEmpty == false }
}

enum ReceiptPhoto { case loading, failed, ready(CGImage) }

enum ClaimDecision {
    case confirm, reject, close

    var outcome: String { self == .confirm ? claimConfirmed : claimRejected }
}

/// Chưa xử lý xong, lần báo chắc chắn còn gửi lại được.
enum ClaimIssue { case offline, stillPending, inProgress, rateLimited, generic }

/// Đã xử lý xong, màn trước báo một lần. `studying` `false` thì không nói tới biên nhận hay báo lại.
enum ClaimDone: Equatable {
    case confirmed(amount: Int, studying: Bool)
    case rejected(studying: Bool)
    case closed
}

/// [T11c] Xử lý một lần phụ huynh báo đã chuyển khoản. Không lưu dấu trên máy: server chỉ xử lý mỗi lần báo một lần,
/// nên mất phản hồi thì tải lại lần báo để biết kết quả thật (D14, D15). Cùng ca kiểm thử với `TransferClaimViewModelTest` bên Android.
@Observable @MainActor
final class TransferClaimModel {
    private(set) var data: ClaimData?
    private(set) var loading = true
    private(set) var failed = false
    private(set) var notFound = false
    /// Có cùng lúc với `data`; giữ số đã nhập qua các lần tải lại.
    private(set) var form: RecordForm?
    private(set) var photo = ReceiptPhoto.loading
    /// Đang gửi, kể cả lúc tự tải lại vì chưa rõ kết quả.
    private(set) var sending: ClaimDecision?
    /// Đã gửi mà chưa biết kết quả và tải lại cũng lỗi: chỉ còn "Tải lại".
    private(set) var unsure = false
    /// Hộp xác nhận ghi thu.
    private(set) var confirming = false
    /// Sheet Chưa nhận được.
    private(set) var rejecting = false
    /// Hộp Đóng lần báo.
    private(set) var closing = false
    private(set) var rejectReason = ""
    /// Lý do đóng đã sửa tay; `nil` = chưa sửa.
    private var closeTyped: String?
    /// Lỗi của ô lý do đang hiện.
    private(set) var reasonProblem: FieldProblem?
    private(set) var error: ClaimIssue?
    private(set) var done: ClaimDone?

    private let source: any TransferClaimDataSource
    private let images: any ImageLoading
    private let invoiceId: String
    /// `nil` = chưa biết lần nào (`pickClaim`); tải xong thì ghim, để không nhảy sang lần báo mới hơn.
    private var claimId: String?
    /// Múi giờ tenant.
    private let zone: TimeZone
    private let now: @MainActor () -> Date
    /// Lý do điền sẵn khi hóa đơn đã thu đủ.
    private let closePrefill: String

    private let keys = IdempotencyKeys()
    private var job: Task<Void, Never>?
    private var photoJob: Task<Void, Never>?

    /// Có lần gửi chưa rõ kết quả: lệnh đó còn có thể tới server, nên không lần nào sau được báo là chưa gửi.
    private var everUnsure = false

    init(
        source: any TransferClaimDataSource, images: any ImageLoading, invoiceId: String, claimId: String?, timeZone: TimeZone,
        now: @escaping @MainActor () -> Date = { .now }, closePrefill: String = String(localized: "transfer.close.reason")
    ) {
        self.source = source
        self.images = images
        self.invoiceId = invoiceId
        self.claimId = claimId
        zone = timeZone
        self.now = now
        self.closePrefill = closePrefill
    }

    var closeReason: String { closeTyped ?? (data?.mode == .settled ? closePrefill : "") }

    /// Khóa mọi ô và nút quyết định.
    var locked: Bool { sending != nil || unsure || done != nil }

    /// Đang tải lại thì chờ số mới rồi mới cho ghi tiền.
    var canConfirm: Bool { !locked && !loading && data?.mode == .open && data?.debt != nil }

    /// Lần báo chưa xử lý mà giáo viên đã sửa số điền sẵn, gõ lý do, hoặc đã gửi mà chưa rõ kết quả.
    var hasUnsavedChanges: Bool {
        guard done == nil, let data, let form, data.mode == .open || data.mode.closable else { return false }
        if unsure { return true }
        let filled = claimForm(data.claim, form.invoice, today: today, zone)
        return form.typed != filled.typed || form.paidOn != filled.paidOn || !rejectReason.isBlank || closeTyped != nil
    }

    private var today: String { dayString(now(), zone) }

    /// Màn gọi mỗi lần hiện ra (mở, quay về từ T11d) và ở các nút Thử lại, Tải lại. Chạy ngoài task của màn: màn bị che thì vẫn tải nốt.
    func refresh() async {
        if sending != nil || done != nil || confirming || closing { return }
        job?.cancel()
        loading = true
        failed = false
        notFound = false
        let sent: ClaimIssue? = unsure ? .stillPending : nil
        let next = Task { await load(sent) }
        job = next
        await next.value
    }

    /// `sent` khác `nil`: đã gửi mà chưa rõ kết quả, là câu báo nếu lần báo vẫn chờ.
    private func load(_ sent: ClaimIssue?) async {
        do {
            let fresh = try await fetch()
            if Task.isCancelled { return }
            claimId = fresh.claim.id
            data = fresh
            form = form.map { rebaseClaim($0, fresh.claim, fresh.bill) } ?? claimForm(fresh.claim, fresh.bill, today: today, zone)
            loading = false
            sending = nil
            unsure = false
            rejecting = rejecting && fresh.mode == .open
            error = fresh.mode == .open || fresh.mode.closable ? sent ?? error : nil
            loadPhoto()
        } catch {
            if Task.isCancelled { return }
            if (error as? APIError)?.status == 404 { return gone() }
            loading = false
            sending = nil
            if sent != nil {
                unsure = true
                rejecting = false
                self.error = nil
            } else if data == nil {
                failed = true
            } else {
                // Số đang có đã cũ: khóa Xác nhận tới khi tải lại được.
                data?.debt = nil
            }
        }
    }

    private func gone() {
        data = nil
        notFound = true
        loading = false
        sending = nil
        unsure = false
        rejecting = false
    }

    /// Lần báo tải sau hóa đơn và công nợ: trạng thái của nó luôn là phần mới nhất.
    private func fetch() async throws -> ClaimData {
        let invoice = try await source.invoice(id: invoiceId)
        var debt: StudentDebtDTO?
        if let id = invoice.studentId { debt = try? await source.studentDebt(studentId: id) }
        guard let claim = pickClaim(try await source.claims(invoiceId: invoiceId), claimId) else {
            throw APIError(kind: .http, status: 404, code: "NOT_FOUND")
        }
        var payment: DebtPaymentDTO?
        if let id = claim.paymentId { payment = try? await source.payments(invoiceId: invoiceId).first { $0.id == id } }
        return ClaimData(claim: claim, invoice: invoice, bill: claimBill(invoice, debt), debt: debt, payment: payment)
    }

    /// Ảnh tải riêng: lỗi ảnh không chặn xử lý (D6).
    @discardableResult
    func loadPhoto() -> Task<Void, Never>? {
        guard let fileId = data?.claim.receiptFileId, photoJob == nil else { return photoJob }
        if case .ready = photo { return nil }
        photo = .loading
        photoJob = Task {
            photo = (try? await images.load(fileId: fileId)).map(ReceiptPhoto.ready) ?? .failed
            photoJob = nil
        }
        return photoJob
    }

    private func edit(_ field: RecordField, _ change: (inout RecordForm) -> Void) {
        guard var next = form, !locked, !confirming else { return }
        change(&next)
        next.rejected.remove(field)
        form = next
        error = nil
    }

    func setAmount(_ v: String) {
        // Ô tiền của SwiftUI gửi lại cùng giá trị khi đổi focus: không coi là đã sửa.
        let digits = amountDigits(v, max: paymentAmountMax)
        if digits == form?.typed { return }
        edit(.amount) {
            $0.typed = digits
            $0.missing = false
        }
    }

    func setPaidOn(_ day: String) {
        edit(.paidOn) { if canPayOn($0.invoice, day, today: today, zone) { $0.paidOn = day } }
    }

    /// "Xác nhận đã nhận X": ô sai thì báo ở ô, đúng thì mở hộp xác nhận.
    func askConfirm() {
        guard var checked = form, let debt = data?.debt, canConfirm else { return }
        checked.missing = checked.amount == 0
        if recordHasProblem(checked, debt) {
            form = checked
        } else {
            confirming = true
            error = nil
        }
    }

    func dismissConfirm() { confirming = false }

    func confirm() async {
        guard let form, confirming, canConfirm else { return }
        await send(.confirm, ResolveClaimRequest(decision: "confirm", amount: form.amount, paidOn: form.paidOn))
    }

    func askReject() {
        guard !locked, data?.mode == .open else { return }
        rejecting = true
        reasonProblem = nil
        error = nil
    }

    /// Giữ lý do đang gõ tới khi rời màn.
    func dismissReject() {
        // Sheet tự đóng khi xử lý xong cũng gọi tới đây.
        guard sending == nil, rejecting else { return }
        rejecting = false
        reasonProblem = nil
        error = nil
    }

    func setRejectReason(_ v: String) {
        guard !locked, v != rejectReason else { return }
        rejectReason = v
        reasonProblem = nil
        error = nil
    }

    func reject() async {
        guard rejecting, !locked else { return }
        reasonProblem = textProblem(rejectReason, max: reasonMax)
        guard reasonProblem == nil else { return }
        await send(.reject, ResolveClaimRequest(decision: "reject", reason: rejectReason.trimmingCharacters(in: .whitespacesAndNewlines)))
    }

    func setCloseReason(_ v: String) {
        guard !locked, !closing, v != closeReason else { return }
        closeTyped = v
        reasonProblem = nil
        error = nil
    }

    func askClose() {
        guard !locked, data?.mode.closable == true else { return }
        reasonProblem = textProblem(closeReason, max: reasonMax)
        closing = reasonProblem == nil
        error = nil
    }

    func dismissClose() { closing = false }

    func close() async {
        guard closing, !locked else { return }
        await send(.close, ResolveClaimRequest(decision: "reject", reason: closeReason.trimmingCharacters(in: .whitespacesAndNewlines)))
    }

    private func send(_ decision: ClaimDecision, _ body: ResolveClaimRequest) async {
        guard let data else { return }
        // Lượt tải đang bay có thể trả số trước lần xử lý này.
        job?.cancel()
        sending = decision
        loading = false
        confirming = false
        closing = false
        reasonProblem = nil
        error = nil
        form?.stale = false
        form?.changedFrom = nil
        let next = Task { await resolve(decision, body, data) }
        job = next
        await next.value
    }

    private func resolve(_ decision: ClaimDecision, _ body: ResolveClaimRequest, _ data: ClaimData) async {
        do {
            let status = try await keys.run("resolve:\(data.claim.id)", body) { key in
                do {
                    return try await source.resolve(claimId: data.claim.id, key: key, body)
                } catch {
                    // Trả lời không đọc được, kể cả 4xx không có mã của proxy: chưa rõ kết quả, để `IdempotencyKeys` giữ khóa.
                    guard let e = error as? APIError, e.kind != .http || e.code?.isEmpty == false else { throw APIError(kind: .invalidResponse) }
                    throw e
                }
            }
            // 2xx mà trạng thái không như đã gửi thì không báo thành công.
            guard status == decision.outcome else { return await load(.stillPending) }
            sending = nil
            rejecting = false
            done = switch decision {
            case .confirm: .confirmed(amount: body.amount ?? 0, studying: data.studying)
            case .reject: .rejected(studying: data.studying)
            case .close: .closed
            }
        } catch {
            let e = error as? APIError ?? APIError(kind: .invalidResponse)
            if e.neverLeftDevice { await notSent(.offline) } else { await rejected(e) }
        }
    }

    /// Lần này chắc chắn không ghi; lần trước chưa rõ thì vẫn phải tải lại mới biết.
    private func notSent(_ issue: ClaimIssue) async {
        if everUnsure { return await load(.stillPending) }
        sending = nil
        error = issue
    }

    private func rejected(_ e: APIError) async {
        // Đã được xử lý ở nơi khác: tải lại rồi hiện kết quả thật.
        if e.code == "CONFLICT_STALE" { return await load(.stillPending) }
        switch recordRejection(e) {
        case nil:
            everUnsure = true
            await load(e.code == "IDEMPOTENCY_IN_PROGRESS" ? .inProgress : .stillPending)
        case .stale:
            await load(.stillPending)
        // Server nói hóa đơn hết nợ, lần báo vẫn chờ: sang nhánh đóng lần báo.
        case .blocked(let why):
            guard let data else { return }
            // Trạng thái vẫn thu được mà hết nợ: phần còn lại vừa chuyển sang hóa đơn kỳ sau.
            let bill = data.bill.settled(status: refusedStatus(e), carried: why == .carried || why == .claimPending)
            form = form.map { rebaseClaim($0, data.claim, bill) }
            self.data?.bill = bill
            sending = nil
            rejecting = false
        case .gone:
            gone()
        case .fields(let fields):
            sending = nil
            form?.rejected = fields
        case .failed(let failure):
            if e.fieldErrors["reason"] != nil {
                sending = nil
                reasonProblem = .invalid
            } else if failure == .rateLimited {
                sending = nil
                error = .rateLimited
            } else {
                await notSent(.generic)
            }
        }
    }
}

private extension DebtInvoiceDTO {
    /// Hết nợ; `carried`: phần còn lại sang hóa đơn kỳ sau.
    func settled(status: String?, carried: Bool) -> DebtInvoiceDTO {
        DebtInvoiceDTO(
            id: id, code: code, periodMonth: periodMonth, status: status ?? self.status, totalAmount: totalAmount, paidAmount: paidAmount,
            remainingAmount: 0, dueDate: dueDate, carriedAmount: carriedAmount + (carried ? remainingAmount : 0), issuedAt: issuedAt
        )
    }
}
