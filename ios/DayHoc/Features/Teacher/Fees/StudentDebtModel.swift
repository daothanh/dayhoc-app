import Foundation
import Observation

/// Kết quả của một lệnh, màn báo một lần rồi gọi `noticeShown()`.
enum DebtNotice: Equatable {
    case paymentVoided(Int), paymentGone, reminderSent, invoiceGone, paymentRecorded(Int)
    /// Gửi lại mới biết lần trước đã vào, nhưng khoản đó đã bị hủy.
    case recordedThenVoided
    /// `nil` = server không cho biết.
    case notRecorded(RecordBlock?)
    case attemptSeen(Int), attemptDiscarded(Int), resendOffline
    /// Không đọc hoặc xóa được dấu trên máy.
    case storeFailed
    case dunningChanged(Bool), dunningFailed
}

/// [T11d] Công nợ của một học sinh: xem, ghi thu (T11a), hủy khoản thu ghi nhầm (T11e), gửi lời nhắc (T11f).
/// Cùng ca kiểm thử với `StudentDebtViewModelTest`, `StudentDebtActionsViewModelTest`, `RecordPaymentViewModelTest` bên Android.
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
    private(set) var loading = false
    /// Lần tải gần nhất thành công và bắt đầu sau lần gửi gần nhất: mục Khoản thu đủ mới để đối chiếu.
    private(set) var fresh = false
    /// Sheet "Đánh dấu đã thu" (T11a). Hóa đơn của nó có dấu mà không `sending` thì sheet hiện lần ghi chưa rõ (TR21).
    private(set) var record: RecordForm?
    /// Lần ghi thu chưa rõ kết quả của học sinh này (L16b).
    private(set) var attempts: [UnsureAttempt] = []
    /// Không đọc được dấu trên máy: chưa biết có lần ghi nào treo không nên không cho ghi thu, nhắc.
    private(set) var attemptsUnread = false
    /// Hóa đơn đang gửi lại lần ghi trước.
    private(set) var resending: String?
    /// Hộp "Bỏ lần ghi" (TR67).
    private(set) var discarding: UnsureAttempt?
    /// Công tắc nhắc nợ của em (V23).
    private(set) var dunning = DunningSwitch()
    /// Ngày của lịch chuyển lớp đang chờ: khóa công tắc nhắc nợ.
    private(set) var transferOn: String?

    /// "Đã thấy khoản này" và "Không có, bỏ lần ghi này" bấm được.
    var canReconcile: Bool { fresh && resending == nil }

    private let source: any ReceivablesDataSource
    private let studentId: String
    private let store: any PaymentAttemptStore
    /// Người dùng và tenant đang mở; `nil` = chưa xác định được, không cho ghi thu.
    private let owner: @MainActor () async -> OutboxOwner?
    /// Múi giờ tenant.
    private let timeZone: TimeZone
    private let now: () -> Date
    private let online: @MainActor () -> Bool
    /// Ngày chuyển lớp đang chờ của em, từ hồ sơ (công nợ không trả).
    private let askTransfer: @MainActor () async throws -> String?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var invoiceTask: Task<Void, Never>?
    /// Thử lại cùng nội dung sau khi mất phản hồi thì dùng lại khóa: không hủy, không nhắc hai lần.
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Lần nhắc chưa rõ kết quả: id hóa đơn → lời nhắc tay đã có trước khi gửi.
    @ObservationIgnored private var unsureReminds: [String: Set<String>] = [:]
    /// Mỗi lúc một thao tác trên dấu, để danh sách đọc trước không đè lên thay đổi sau.
    @ObservationIgnored private var marks: Task<Bool, Never>?
    @ObservationIgnored private var recordAtOpen: RecordForm?
    /// Lần gửi lại vừa thành công: báo sau khi tải lại, vì khoản đó có thể đã bị hủy.
    @ObservationIgnored private var resent: (id: String, amount: Int)?
    /// Lần đổi nhắc nợ chờ dữ liệu mới để kết luận.
    @ObservationIgnored private var dunningChange: DunningChange?

    init(
        source: any ReceivablesDataSource, studentId: String, store: any PaymentAttemptStore,
        owner: @escaping @MainActor () async -> OutboxOwner?, timeZone: TimeZone, now: @escaping () -> Date = { .now },
        online: @escaping @MainActor () -> Bool = { true }, transferOn: @escaping @MainActor () async throws -> String? = { nil }
    ) {
        self.source = source
        self.studentId = studentId
        self.store = store
        self.owner = owner
        self.timeZone = timeZone
        self.now = now
        self.online = online
        askTransfer = transferOn
    }

    func attemptFor(_ invoiceId: String) -> UnsureAttempt? { attempts.first { $0.mark.invoiceId == invoiceId } }

    /// Hôm nay theo múi giờ tenant, `yyyy-MM-dd`.
    private var today: String { dayString(now(), timeZone) }

    /// Màn gọi mỗi lần hiện ra (mở, quay về từ T10a), sau khi ghi và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ.
    func refresh() async {
        task?.cancel()
        failed = false
        notFound = false
        refreshError = false
        loading = true
        fresh = false
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        // Dấu trước, số sau: không lúc nào hiện nút ghi thu mà chưa biết hóa đơn có lần ghi treo không.
        await loadAttempts()
        if Task.isCancelled { return }
        async let transfer: Void = loadTransfer()
        await loadDebt()
        await transfer
    }

    /// Lỗi thì giữ như cũ: server vẫn từ chối khi đang chờ chuyển lớp.
    private func loadTransfer() async {
        do {
            let on = try await askTransfer()
            if !Task.isCancelled { transferOn = on }
        } catch {}
    }

    private func loadDebt() async {
        do {
            let fresh = try await source.studentDebt(studentId: studentId)
            if Task.isCancelled { return }
            accept(fresh)
        } catch {
            if Task.isCancelled { return }
            loading = false
            let change = dunningChange
            if let change, let old = debt {
                // Tải lại lỗi sau khi đổi nhắc nợ: mọi lớp đã báo lưu thì vẫn là xong, còn lại thì chưa rõ.
                if change.clean {
                    dunningChange = nil
                    debt = old.withDunning(change.targets, change.on)
                    dunning = DunningSwitch()
                    notice = .dunningChanged(change.on)
                } else {
                    dunning = DunningSwitch(unknown: true)
                }
            }
            if let recorded = takeResent(nil) { notice = recorded }
            if (error as? APIError)?.status == 404 {
                debt = nil
                notFound = true
                dunning = DunningSwitch()
                voiding = nil
                reminding = nil
                record = nil
                discarding = nil
            } else if record?.reload == .loading {
                // Sheet tự báo và có nút Tải lại.
                record?.reload = .failed
            } else if debt != nil {
                // Công tắc đã nói là chưa rõ.
                refreshError = change == nil
            } else {
                failed = true
            }
        }
    }

    /// Lệnh mất phản hồi mà tải lại thấy đã vào (hoặc máy khác đã làm): đóng hộp và báo, không để gửi lại.
    private func accept(_ fresh: StudentDebtDTO) {
        loading = false
        self.fresh = true
        debt = fresh
        rebaseRecord(fresh)
        // Báo sau cùng: kết quả của lần gửi lại quan trọng hơn mọi thông báo khác của lượt tải.
        defer {
            concludeDunning(fresh)
            if let recorded = takeResent(fresh) { notice = recorded }
        }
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

    private func concludeDunning(_ debt: StudentDebtDTO) {
        let change = dunningChange
        dunningChange = nil
        dunning = dunning.concluded(change, debt)
        guard let change else { return }
        switch dunningOutcome(change, debt) {
        case .done: notice = .dunningChanged(change.on)
        case .failed: notice = .dunningFailed
        case .partial: break
        }
    }

    /// Bật hoặc tắt nhắc nợ của em: gọi lần lượt từng ghi danh chưa đúng, rồi luôn tải lại mới kết luận.
    func setDunning(_ on: Bool) async {
        let targets = dunning.targets(on, debt)
        guard !targets.isEmpty, online(), transferOn == nil else { return }
        // Lượt tải đang bay mang trạng thái trước khi đổi.
        task?.cancel()
        loading = false
        dunning = dunning.started(on)
        let source = source
        dunningChange = await sendDunning(on, targets) { try await source.setDunning($0, $1) }
        await refresh()
    }

    private func takeResent(_ debt: StudentDebtDTO?) -> DebtNotice? {
        guard let sent = resent else { return nil }
        resent = nil
        let voided = debt?.payments.contains { $0.id == sent.id && $0.voidedAt != nil } == true
        return voided ? .recordedThenVoided : .paymentRecorded(sent.amount)
    }

    /// Phiếu đang mở theo số mới. Nếu phụ huynh vừa báo chuyển khoản, giữ bản nháp để chờ xử lý.
    private func rebaseRecord(_ debt: StudentDebtDTO) {
        // Đang gửi, hoặc đang hiện lần ghi chưa rõ: nội dung đã gửi không được đổi.
        guard let form = record, !form.sending, attemptFor(form.invoice.id) == nil else { return }
        if let inv = debt.invoices.first(where: { $0.id == form.invoice.id }) {
            if canRecord(inv) || recordBlock(inv.status) == .claimPending {
                record = rebase(form, inv)
            } else {
                record = nil
                notice = .notRecorded(recordBlock(inv.status))
            }
        } else {
            record = nil
            notice = .invoiceGone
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
        // L20a: phụ huynh có thể vừa trả đúng khoản đang chưa rõ.
        guard !sending, canRemind(invoice), !attemptsUnread, attemptFor(invoice.id) == nil else { return }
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

    // MARK: - T11a, dấu trên máy

    /// Làm `change` rồi đọc lại dấu của chủ đang gắn. `false` = CSDL lỗi hoặc chưa biết chủ, dấu trên máy giữ nguyên.
    private func syncAttempts(_ change: @escaping @MainActor (OutboxOwner) async throws -> Void = { _ in }) async -> Bool {
        let previous = marks
        let t = Task { () -> Bool in
            _ = await previous?.value
            guard let owner = await owner() else { return false }
            do {
                try await change(owner)
                let time = millis(now())
                let list = try await store.paymentAttempts(owner: owner, studentId: studentId).map { try unsureAttempt($0, now: time) }
                attemptsUnread = false
                attempts = list.map { a in
                    var a = a
                    a.problem = attempts.first { $0.id == a.id }?.problem
                    return a
                }
                return true
            } catch {
                return false
            }
        }
        marks = t
        return await t.value
    }

    private func loadAttempts() async {
        if !(await syncAttempts()) { attemptsUnread = true }
    }

    /// Xóa hỏng thì dấu còn và màn vẫn hiện là chưa rõ: gửi lại cũng chỉ tính một lần.
    @discardableResult
    private func settle(_ mark: PaymentAttempt) async -> Bool {
        let store = store
        return await syncAttempts { _ in try await store.removePaymentAttempt(mark.idempotencyKey) }
    }

    private func millis(_ date: Date) -> Int64 { Int64(date.timeIntervalSince1970 * 1000) }

    // MARK: - T11a, sheet Đánh dấu đã thu

    var hasUnsavedRecord: Bool {
        guard let form = record, let original = recordAtOpen, attemptFor(form.id) == nil else { return false }
        return form.full != original.full || form.typed != original.typed || form.method != original.method
            || form.paidOn != original.paidOn || form.note != original.note
    }

    func askRecord(_ invoice: DebtInvoiceDTO) {
        guard !sending, record == nil, canRecord(invoice), !attemptsUnread, attemptFor(invoice.id) == nil else { return }
        let form = RecordForm(invoice: invoice, paidOn: today)
        recordAtOpen = form
        record = form
    }

    func dismissRecord() async {
        guard let form = record, !form.sending, resending != form.invoice.id else { return }
        record = nil
        if attemptFor(form.invoice.id) != nil { await refresh() }
    }

    /// Sửa nội dung: xóa lỗi của `field`, giữ banner "vừa đổi" tới lần ghi sau. SwiftUI ghi lại chuỗi cũ khi ô nhận focus:
    /// chưa sửa gì thì giữ câu lỗi.
    private func edit(_ field: RecordField?, _ change: (inout RecordForm) -> Void) {
        guard let old = record, !old.busy else { return }
        var f = old
        change(&f)
        guard f != old else { return }
        if let field { f.rejected.remove(field) }
        f.error = nil
        record = f
    }

    func setFull(_ full: Bool) {
        edit(.amount) {
            guard $0.full != full else { return }
            $0.full = full
            $0.typed = ""
            $0.missing = false
        }
    }

    func setAmount(_ v: String) {
        edit(.amount) {
            let digits = amountDigits(v, max: paymentAmountMax)
            guard !$0.full, digits != $0.typed else { return }
            $0.typed = digits
            $0.missing = false
        }
    }

    func setMethod(_ m: PayMethod) { edit(nil) { $0.method = m } }

    func setNote(_ v: String) { edit(.note) { $0.note = v } }

    /// `day` dạng `yyyy-MM-dd`; ngoài khoảng ngày phát hành … hôm nay thì không nhận.
    func setPaidOn(_ day: String) {
        edit(.paidOn) {
            if canPayOn($0.invoice, day, today: today, timeZone) { $0.paidOn = day }
        }
    }

    /// "Ghi đã thu X"; sau khi tải số mới lỗi thì nút này là "Tải lại".
    func submitRecord() async {
        guard var form = record, let debt, !form.busy, !form.claimPending, attemptFor(form.id) == nil else { return }
        if form.reload == .failed {
            record?.reload = .loading
            return await refresh()
        }
        form.missing = form.amount == 0
        guard amountNote(form, debt)?.blocks != true, !noteTooLong(form.note), form.rejected.isEmpty, let body = try? encodeBody(recordRequest(form)) else {
            record = form
            return
        }
        let inv = form.invoice
        let mark = PaymentAttempt(
            invoiceId: inv.id, studentId: studentId, invoiceCode: inv.code, idempotencyKey: UUID().uuidString.lowercased(),
            bodyJson: body, createdAt: millis(now())
        )
        form.error = nil
        form.stale = false
        form.changedFrom = nil
        record = form
        record?.sending = true
        let store = store
        guard await syncAttempts({ try await store.addPaymentAttempt(owner: $0, mark) }) else {
            // Có thể hóa đơn đã có dấu mà màn chưa biết.
            await loadAttempts()
            form.error = .notSaved
            record = form
            return
        }
        do {
            _ = try await source.recordPayment(invoiceId: inv.id, key: mark.idempotencyKey, body: mark.bodyJson)
            await settle(mark)
            record = nil
            notice = .paymentRecorded(form.amount)
            await refresh()
        } catch {
            let e = error as? APIError ?? APIError(kind: .invalidResponse)
            if let rejection = recordRejection(e) {
                await rejected(mark, form, rejection)
            } else {
                unsure(mark, resendProblem(e, recordRequest(form)))
                record = form
            }
        }
    }

    /// Lượt tải bắt đầu trước khi biết mất phản hồi không dùng để đối chiếu được.
    private func unsure(_ mark: PaymentAttempt, _ problem: ResendProblem?) {
        task?.cancel()
        loading = false
        fresh = false
        if let i = attempts.firstIndex(where: { $0.id == mark.idempotencyKey }) { attempts[i].problem = problem }
    }

    private func rejected(_ mark: PaymentAttempt, _ form: RecordForm, _ rejection: RecordRejection) async {
        await settle(mark)
        record = form
        switch rejection {
        case .stale: record?.reload = .loading
        case .blocked(let why):
            record = nil
            notice = .notRecorded(why)
        case .gone:
            record = nil
            notice = .invoiceGone
        case .fields(let fields):
            record?.rejected = fields
            return
        case .failed(let error):
            record?.error = error
            return
        }
        await refresh()
    }

    // MARK: - T11a, lần ghi chưa rõ

    /// "Gửi lại lần ghi trước": đúng nội dung và khóa cũ.
    func resend(_ invoiceId: String) async {
        guard let key = attemptFor(invoiceId)?.id, resending == nil, record?.sending != true else { return }
        resending = invoiceId
        // Đọc lại ngay trước khi gửi: đúng tài khoản, dấu chưa bị bỏ, chưa quá 47 giờ.
        let read = await syncAttempts()
        guard read, let attempt = attemptFor(invoiceId), attempt.resendable, attempt.id == key else {
            resending = nil
            if !read { notice = .storeFailed }
            return
        }
        do {
            let result = try await source.recordPayment(invoiceId: invoiceId, key: key, body: attempt.mark.bodyJson)
            await settle(attempt.mark)
            resent = (result.payment.id, attempt.body.amount)
            resending = nil
            closeRecord(invoiceId)
            await refresh()
        } catch {
            let problem = resendProblem(error as? APIError ?? APIError(kind: .invalidResponse), attempt.body)
            unsure(attempt.mark, problem)
            resending = nil
            if problem?.refused == true {
                closeRecord(invoiceId)
            } else if problem == nil, record?.invoice.id != invoiceId {
                notice = .resendOffline
            }
            // Sheet còn mở thì đóng nó mới tải lại.
            if record?.invoice.id != invoiceId { await refresh() }
        }
    }

    private func closeRecord(_ invoiceId: String) {
        if record?.invoice.id == invoiceId { record = nil }
    }

    /// "Đã thấy khoản này".
    func markSeen(_ invoiceId: String) async {
        guard canReconcile, let attempt = attemptFor(invoiceId) else { return }
        await drop(attempt, .attemptSeen(attempt.body.amount))
    }

    /// "Không có, bỏ lần ghi này": hỏi lại trước.
    func askDiscard(_ invoiceId: String) {
        guard canReconcile, let attempt = attemptFor(invoiceId) else { return }
        discarding = attempt
    }

    func dismissDiscard() { discarding = nil }

    func confirmDiscard() async {
        guard let attempt = discarding else { return }
        discarding = nil
        await drop(attempt, .attemptDiscarded(attempt.body.amount))
    }

    private func drop(_ attempt: UnsureAttempt, _ done: DebtNotice) async {
        notice = await settle(attempt.mark) ? done : .storeFailed
    }

    func dismissRejection() { rejection = nil }

    func noticeShown() { notice = nil }

    func refreshErrorShown() { refreshError = false }
}
