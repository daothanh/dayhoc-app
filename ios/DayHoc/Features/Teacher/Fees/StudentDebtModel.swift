import Foundation
import Observation

/// Kết quả hủy khoản thu / gửi lời nhắc, màn báo một lần rồi gọi `noticeShown()`.
enum DebtNotice: Equatable { case paymentVoided(Int), paymentGone, reminderSent, invoiceGone }

/// [T11d] Công nợ của một học sinh: xem, hủy khoản thu ghi nhầm (T11e), gửi lời nhắc (T11f).
/// Cùng ca kiểm thử với `StudentDebtViewModelTest`, `StudentDebtActionsViewModelTest` bên Android.
@Observable @MainActor
final class StudentDebtModel {
    /// `nil` = đang tải lần đầu, trừ khi `failed` hoặc `notFound`.
    private(set) var debt: StudentDebtDTO?
    private(set) var failed = false
    private(set) var notFound = false
    /// Tải lại lỗi khi đã có dữ liệu: màn báo rồi gọi `refreshErrorShown()`. Tải lại lần nữa thì xóa.
    private(set) var refreshError = false
    /// Hộp "Hủy khoản thu" (T11e) đang mở cho khoản này.
    private(set) var voiding: DebtPaymentDTO?
    /// Hóa đơn của `voiding`; `nil` = chưa tải được, hộp nói hậu quả chung.
    private(set) var voidInvoice: DebtInvoiceDTO?
    private(set) var voidReason = ""
    private(set) var voidProblem: FieldProblem?
    /// Hộp "Gửi lời nhắc" (T11f) đang mở cho hóa đơn này.
    private(set) var reminding: DebtInvoiceDTO?
    /// Hộp "Chưa gửi lời nhắc".
    private(set) var rejection: RemindRejection?
    /// Đang gửi lệnh của hộp đang mở: khóa hộp.
    private(set) var sending = false
    /// Lỗi hiện trong hộp đang mở.
    private(set) var writeError: InvoiceWriteError?
    private(set) var notice: DebtNotice?

    private let source: any ReceivablesDataSource
    private let studentId: String
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var invoiceTask: Task<Void, Never>?
    /// Thử lại cùng nội dung sau khi mất phản hồi thì dùng lại khóa: không hủy, không nhắc hai lần.
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Lần nhắc chưa rõ kết quả: id hóa đơn → lời nhắc tay đã có trước khi gửi.
    @ObservationIgnored private var unsureReminds: [String: Set<String>] = [:]

    init(source: any ReceivablesDataSource, studentId: String) {
        self.source = source
        self.studentId = studentId
    }

    /// Màn gọi mỗi lần hiện ra (mở, quay về từ T10a), sau khi ghi và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ.
    func refresh() async {
        task?.cancel()
        failed = false
        notFound = false
        refreshError = false
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        do {
            let fresh = try await source.studentDebt(studentId: studentId)
            if Task.isCancelled { return }
            accept(fresh)
        } catch {
            if Task.isCancelled { return }
            if (error as? APIError)?.status == 404 {
                debt = nil
                notFound = true
                voiding = nil
                reminding = nil
            } else if debt != nil {
                refreshError = true
            } else {
                failed = true
            }
        }
    }

    /// Lệnh mất phản hồi mà tải lại thấy đã vào (hoặc máy khác đã làm): đóng hộp và báo, không để gửi lại.
    private func accept(_ fresh: StudentDebtDTO) {
        debt = fresh
        if let p = voiding { voidInvoice = fresh.invoices.first { $0.id == p.invoiceId } ?? voidInvoice }
        if let r = reminding { reminding = fresh.invoices.first { $0.id == r.id } ?? r }
        // Đang gửi lại thì khóa còn dùng, kết quả của lần gửi đó quyết định.
        guard !sending else { return }
        for (id, before) in unsureReminds where !manualReminderTimes(fresh, invoiceId: id).isSubset(of: before) {
            settleRemind(id)
            guard reminding?.id == id else { continue }
            reminding = nil
            writeError = nil
            notice = .reminderSent
        }
        if let p = voiding, fresh.payments.contains(where: { $0.id == p.id && $0.voidedAt != nil }) {
            voiding = nil
            writeError = nil
            notice = .paymentVoided(p.amount)
        }
    }

    private func settleRemind(_ invoiceId: String) {
        unsureReminds[invoiceId] = nil
        keys.forget("remind:\(invoiceId)")
    }

    // MARK: - T11e

    /// Mở hộp ngay; hóa đơn nằm ngoài danh sách thì tải thêm, lỗi thì hộp vẫn nói hậu quả chung và không chặn hủy.
    func askVoid(_ payment: DebtPaymentDTO) async {
        guard !sending, payment.voidedAt == nil else { return }
        invoiceTask?.cancel()
        voiding = payment
        voidInvoice = debt?.invoices.first { $0.id == payment.invoiceId }
        voidReason = ""
        voidProblem = nil
        writeError = nil
        guard voidInvoice == nil else { return }
        let t = Task {
            guard let i = try? await source.invoice(id: payment.invoiceId), !Task.isCancelled else { return }
            voidInvoice = DebtInvoiceDTO(
                id: i.id, code: i.code, periodMonth: i.periodMonth, status: i.status, totalAmount: i.totalAmount, paidAmount: i.paidAmount,
                remainingAmount: i.remainingAmount, dueDate: i.dueDate
            )
        }
        invoiceTask = t
        await t.value
    }

    func dismissVoid() async {
        guard !sending else { return }
        invoiceTask?.cancel()
        voiding = nil
        await closed()
    }

    /// Đóng hộp khi lệnh vừa lỗi: có thể đã vào server, tải lại để danh sách nói đúng.
    private func closed() async {
        guard writeError != nil else { return }
        writeError = nil
        await refresh()
    }

    /// Ô vừa nhận focus, SwiftUI ghi lại đúng chuỗi cũ: chưa sửa gì thì giữ câu lỗi.
    func setVoidReason(_ v: String) {
        guard v != voidReason else { return }
        voidReason = v
        voidProblem = nil
    }

    func confirmVoid() async {
        guard let payment = voiding, !sending else { return }
        if let problem = textProblem(voidReason, max: reasonMax) {
            voidProblem = problem
            return
        }
        let body = VoidPaymentRequest(reason: voidReason.trimmingCharacters(in: .whitespacesAndNewlines))
        sending = true
        writeError = nil
        do {
            let source = source
            try await keys.run("void:\(payment.id)", body) { try await source.voidPayment(id: payment.id, body, key: $0) }
            sending = false
            voiding = nil
            notice = .paymentVoided(payment.amount)
            await refresh()
        } catch {
            let e = invoiceWriteError(error as? APIError ?? APIError(kind: .invalidResponse))
            sending = false
            switch e {
            case .notFound:
                voiding = nil
                notice = .paymentGone
            case .validation: voidProblem = .invalid
            default: writeError = e
            }
            if e == .network || e == .notFound { await refresh() }
        }
    }

    // MARK: - T11f

    func askRemind(_ invoice: DebtInvoiceDTO) {
        guard !sending, canRemind(invoice) else { return }
        reminding = invoice
        writeError = nil
    }

    func dismissRemind() async {
        guard !sending else { return }
        reminding = nil
        await closed()
    }

    func confirmRemind() async {
        guard let invoice = reminding, !sending else { return }
        if unsureReminds[invoice.id] == nil { unsureReminds[invoice.id] = debt.map { manualReminderTimes($0, invoiceId: invoice.id) } ?? [] }
        sending = true
        writeError = nil
        do {
            let source = source
            try await keys.run("remind:\(invoice.id)", "") { try await source.remind(invoiceId: invoice.id, key: $0) }
            settleRemind(invoice.id)
            sending = false
            reminding = nil
            notice = .reminderSent
            await refresh()
        } catch {
            let api = error as? APIError ?? APIError(kind: .invalidResponse)
            if !api.retryable { settleRemind(invoice.id) }
            let rejected = remindRejection(api)
            let e = invoiceWriteError(api)
            sending = false
            if let rejected {
                reminding = nil
                rejection = rejected
            } else if e == .notFound {
                reminding = nil
                notice = .invoiceGone
            } else {
                writeError = e
            }
            if rejected != nil || e == .network || e == .notFound { await refresh() }
        }
    }

    func dismissRejection() { rejection = nil }

    func noticeShown() { notice = nil }

    func refreshErrorShown() { refreshError = false }
}
