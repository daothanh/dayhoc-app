import Foundation
import Observation

/// [T17] Tài khoản nhận tiền. Số đầy đủ chỉ nằm trong `form`, xóa ngay khi rời lần nhập.
/// `adding`: mở thẳng màn thêm từ Học phí (M18), lùi hoặc thêm xong thì đóng màn chứ không về danh sách.
/// Cùng ca kiểm thử với `PayoutViewModelTest` bên Android.
@Observable @MainActor
final class PayoutModel {
    enum Step {
        /// M11, M12.
        case list
        /// M13, M16.
        case form
        /// M15.
        case review
        /// Nhập mã, bố cục M08.
        case code
    }

    /// Báo một lần bằng toast.
    enum Message { case added, saved, primaryChanged, deleted, gone, limitReached, listChanged, deleteUnknown, loadFailed, notSent, rate, failed }

    /// Dòng lỗi ở màn đang mở.
    enum Notice { case notSent, rate, failed, unknown, codeUsed }

    enum AfterDiscard { case close, makePrimary, delete }

    enum Dialog: Equatable {
        /// Bỏ nội dung đang nhập rồi làm tiếp.
        case discard(AfterDiscard)
        /// M17; luôn mang `PayoutOp.delete`.
        case delete(PayoutOp)
    }

    /// `nil` = đang tải hoặc `failed`.
    private(set) var items: [PayoutAccountDTO]?
    private(set) var failed = false
    private(set) var banks: [BankDTO]?
    private(set) var banksFailed = false
    private(set) var email: String?
    private(set) var step = Step.list
    /// Tài khoản đang sửa; `nil` = đang thêm.
    private(set) var editing: PayoutAccountDTO?
    private(set) var form = PayoutForm()
    private(set) var showErrors = false
    private(set) var op: PayoutOp?
    private(set) var submitting = false
    /// Chưa rõ lệnh đã lưu chưa: khóa ô mã, chỉ cho "Thử lại".
    private(set) var unknown = false
    private(set) var notice: Notice?
    private(set) var dialog: Dialog?
    private(set) var message: Message?
    /// Tài khoản đã lưu từ lần gửi trước (`CONFLICT_STALE`).
    private(set) var savedBefore: String?
    /// Khác `nil` = đóng màn; `true` = vì vừa thêm xong. Chỉ khi mở thẳng màn thêm (M18).
    private(set) var closed: Bool?

    let otp: OtpEntry
    private let loadAccounts: @MainActor () async throws -> [PayoutAccountDTO]
    private let sender: PayoutSender
    private let loadBanks: @MainActor () async throws -> [BankDTO]
    private let loadEmail: @MainActor () async throws -> String
    private let newId: () -> String
    private let adding: Bool

    /// Lệnh có mã chưa rõ kết quả. Còn nó thì không mở việc mới: gửi lại đúng yêu cầu cũ trước.
    private var pending: PayoutCommand?
    /// Lệnh chỉ đổi tên chưa rõ kết quả: lưu lại y nguyên thì dùng lại khóa.
    private var pendingName: PayoutCommand?
    /// Một id cho cả lần nhập, giữ qua mọi mã.
    @ObservationIgnored private var draftId = ""
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    @ObservationIgnored private var banksTask: Task<Void, Never>?
    @ObservationIgnored private var emailTask: Task<Void, Never>?
    /// Đang tải lại danh sách để hỏi xóa hoặc đặt làm chính.
    @ObservationIgnored private var freshTask: Task<Void, Never>?

    init(
        loadAccounts: @escaping @MainActor () async throws -> [PayoutAccountDTO],
        sender: PayoutSender,
        loadBanks: @escaping @MainActor () async throws -> [BankDTO],
        loadEmail: @escaping @MainActor () async throws -> String,
        otp: OtpEntry,
        newId: @escaping () -> String = { UUID().uuidString.lowercased() },
        adding: Bool = false
    ) {
        self.loadAccounts = loadAccounts
        self.sender = sender
        self.loadBanks = loadBanks
        self.loadEmail = loadEmail
        self.otp = otp
        self.newId = newId
        self.adding = adding
        if adding {
            step = .form
            draftId = newId()
        }
    }

    /// Mỗi lần màn hiện: tải phần còn thiếu.
    func start() {
        if items == nil, !failed, !submitting { load() }
        if banks == nil, !banksFailed { retryBanks() }
        guard email == nil else { return }
        emailTask?.cancel()
        emailTask = Task {
            // Lỗi thì màn xem lại bỏ dòng email; bước gửi mã sẽ tải lại.
            let email = try? await loadEmail()
            if !Task.isCancelled { self.email = email }
        }
    }

    /// Màn đóng hoặc bị màn khác phủ lên: dừng tải, không gửi email mã. Lệnh ghi đã gửi vẫn chạy tiếp.
    func close() {
        for task in [loadTask, banksTask, emailTask, freshTask] { task?.cancel() }
        if freshTask != nil { submitting = false }
        banksTask = nil
        freshTask = nil
        if submitting { return otp.close() }
        dialog = nil
        if step == .code, !unknown { leaveCode() } else { otp.close() }
    }

    func load() {
        loadTask?.cancel()
        failed = false
        loadTask = Task {
            guard let items = await reload(), !Task.isCancelled, !submitting else { return }
            if let pending, isApplied(pending.op, items) { finish(pending.op, items) }
            // Mở thẳng màn thêm mà đã có tài khoản (vd. app bị tắt sau khi server lưu): cho xem trước, không mời nhập trùng.
            if adding, step == .form, editing == nil, form == PayoutForm(), closed == nil, !items.isEmpty { toList(nil) }
        }
    }

    func retryBanks() {
        guard banksTask == nil else { return }
        banksFailed = false
        banksTask = Task {
            let banks = try? await loadBanks()
            if Task.isCancelled { return }
            self.banks = banks
            banksFailed = banks == nil
            banksTask = nil
        }
    }

    /// Danh sách mới nhất; lỗi thì `nil` và bỏ danh sách cũ, không để người dùng quyết định theo dữ liệu cũ.
    private func reload() async -> [PayoutAccountDTO]? {
        let fresh = try? await loadAccounts()
        // Lần tải đã bị thay: không ghi đè.
        if Task.isCancelled { return nil }
        items = fresh
        failed = fresh == nil
        return fresh
    }

    // MARK: Nhập

    func openAdd() {
        guard !resumePending(), !submitting, let items, items.count < maxPayoutAccounts else { return }
        draftId = newId()
        open(nil, PayoutForm())
    }

    func openAccount(_ account: PayoutAccountDTO) {
        guard !resumePending(), !submitting else { return }
        open(account, Self.form(of: account))
    }

    private func open(_ editing: PayoutAccountDTO?, _ form: PayoutForm) {
        self.editing = editing
        self.form = form
        showErrors = false
        op = nil
        notice = nil
        savedBefore = nil
        step = .form
    }

    private func resumePending() -> Bool {
        guard let pending else { return false }
        op = pending.op
        unknown = true
        notice = .unknown
        step = .code
        return true
    }

    func setBank(_ bin: String) { edit { $0 = pickBank($0, bin) } }
    func setNumber(_ input: String) { edit { $0.accountNo = cleanAccountNo(input) } }
    func setName(_ input: String) { edit { $0.accountName = input } }

    /// Rời ô tên: hiện đúng tên sẽ gửi. Không đổi chữ lúc đang gõ vì làm hỏng bộ gõ Telex.
    func normalizeName() { edit { $0.accountName = cleanAccountName($0.accountName) } }

    /// Chỉ ở màn nhập: ô chữ báo muộn không được đổi nội dung đã đưa lên màn xem lại.
    private func edit(_ change: (inout PayoutForm) -> Void) {
        guard step == .form, !submitting else { return }
        var next = form
        change(&next)
        guard next != form else { return }
        form = next
        notice = nil
    }

    /// "Xem lại" hoặc "Lưu". Trả ô sai đầu tiên để màn đưa con trỏ tới.
    @discardableResult
    func submitForm() -> PayoutField? {
        guard step == .form, !submitting else { return nil }
        form.accountName = cleanAccountName(form.accountName)
        if let first = invalidFields(form, editing).first {
            showErrors = true
            return first
        }
        if let editing {
            if changesTarget(form, editing) {
                review(.edit(editing))
            } else if nameChanged(form, editing) {
                saveName(editing)
            }
        } else {
            review(.add(id: draftId))
        }
        return nil
    }

    private func review(_ op: PayoutOp) {
        self.op = op
        showErrors = false
        notice = nil
        step = .review
    }

    private func saveName(_ account: PayoutAccountDTO) {
        var next = command(.edit(account), code: nil)
        if let old = pendingName, old.op == next.op, old.write == next.write { next = old }
        pendingName = next
        run(next)
    }

    // MARK: Mã xác nhận

    /// "Đúng rồi, gửi mã".
    func confirmReview() {
        guard step == .review else { return }
        notice = nil
        step = .code
        otp.open()
    }

    func enterCode(_ input: String) {
        guard !submitting, !unknown, input != otp.code else { return }
        notice = nil
        otp.enterCode(input)
    }

    func resendCode() {
        guard !submitting, !unknown else { return }
        notice = nil
        otp.sendCode()
    }

    /// Nút chính ở màn mã; đang chưa rõ kết quả thì là "Thử lại".
    func submitCode() {
        guard step == .code, !submitting else { return }
        if let pending { return run(pending) }
        guard let op, otp.canSubmit else { return }
        run(command(op, code: otp.code))
    }

    private func command(_ op: PayoutOp, code: String?) -> PayoutCommand {
        let write: PayoutWrite = switch op {
        case .add(let id):
            .create(CreatePayoutRequest(
                id: id, bankBin: form.bankBin ?? "", accountNo: form.accountNo, accountName: cleanAccountName(form.accountName), otpCode: code ?? ""
            ))
        case .edit(let account): .update(id: account.id, editBody(form, account, otp: code))
        case .makePrimary(let account, _): .update(id: account.id, UpdatePayoutRequest(isPrimary: true, otpCode: code))
        case .delete(let account, _, _): .delete(id: account.id, DeletePayoutRequest(otpCode: code))
        }
        return PayoutCommand(op: op, write: write)
    }

    // MARK: Đặt làm chính, xóa

    func makePrimary() {
        guard let account = editing, !submitting else { return }
        if isDirty(form, account) {
            dialog = .discard(.makePrimary)
            return
        }
        withFresh(account) { [self] items, current in
            // Máy khác vừa đặt làm chính rồi: không còn gì để đổi.
            if current.isPrimary { return toList(.listChanged) }
            editing = current
            form = Self.form(of: current)
            review(.makePrimary(current, current: items.first(where: \.isPrimary)))
        }
    }

    func askDelete() {
        guard let account = editing, !submitting else { return }
        if isDirty(form, account) {
            dialog = .discard(.delete)
            return
        }
        withFresh(account) { [self] items, current in
            toList(nil)
            dialog = .delete(.delete(current, successor: successorOf(items, current.id), last: items.count == 1))
        }
    }

    /// Tải lại danh sách trước khi hỏi: phải nêu đúng số, ngân hàng và tài khoản bị thay hoặc lên thay ở server lúc này.
    private func withFresh(_ account: PayoutAccountDTO, _ next: @escaping ([PayoutAccountDTO], PayoutAccountDTO) -> Void) {
        loadTask?.cancel()
        submitting = true
        notice = nil
        freshTask = Task {
            let items = await reload()
            if Task.isCancelled { return }
            freshTask = nil
            submitting = false
            guard let items else {
                message = .loadFailed
                return
            }
            guard let current = items.first(where: { $0.id == account.id }) else { return toList(.gone) }
            next(items, current)
        }
    }

    // MARK: Nội dung chưa lưu

    /// Rời màn lúc này sẽ bỏ nội dung đang nhập, bước nhập mã, hoặc yêu cầu chưa rõ kết quả mà chỉ màn này gửi lại được.
    var hasUnsavedChanges: Bool {
        closed == nil && (resultUnknown || step == .code || step != .list && isDirty(form, editing))
    }

    /// Đang gửi lệnh. Thêm xong mà chờ đóng màn thì nút vẫn khóa (`submitting`) nhưng không còn gì đang gửi.
    var sending: Bool { submitting && closed == nil }

    /// Có lệnh đã gửi mà chưa rõ đã lưu chưa, kể cả khi đã lùi về danh sách.
    var resultUnknown: Bool {
        pending != nil || step == .form && pendingName?.maybeSent == true && pendingName?.op == editing.map(PayoutOp.edit)
    }

    private static func form(of account: PayoutAccountDTO) -> PayoutForm {
        PayoutForm(bankBin: account.bankBin, accountName: account.accountName)
    }

    func confirmDelete() {
        guard case .delete(let op) = dialog, case .delete(_, let successor, _) = op, !submitting else { return }
        if successor == nil { return run(command(op, code: nil)) }
        dialog = nil
        self.op = op
        notice = nil
        step = .code
        otp.open()
    }

    func dismissDialog() {
        if !submitting { dialog = nil }
    }

    func confirmDiscard() {
        guard case .discard(let next) = dialog else { return }
        dialog = nil
        showErrors = false
        form = editing.map(Self.form) ?? PayoutForm()
        switch next {
        case .close: closeForm()
        case .makePrimary: makePrimary()
        case .delete: askDelete()
        }
    }

    // MARK: Lùi

    private func closeForm() {
        if adding, editing == nil {
            closed = false
            return
        }
        toList(nil)
        // Lần lưu tên chưa rõ kết quả: danh sách mới cho biết tên nào đang lưu.
        if pendingName != nil { load() }
    }

    func messageShown() { message = nil }

    /// `false` = đang ở danh sách, màn tự đóng.
    func back() -> Bool {
        if submitting { return true }
        switch step {
        case .list: return false
        case .form: if isDirty(form, editing) { dialog = .discard(.close) } else { closeForm() }
        case .review:
            op = nil
            step = .form
        case .code: leaveCode()
        }
        return true
    }

    private func leaveCode() {
        otp.close()
        if unknown {
            // Danh sách cho biết đã lưu chưa; chưa rõ thì `pending` và nội dung vẫn giữ, mở lại là gửi tiếp yêu cầu cũ.
            let (form, editing) = (form, editing)
            toList(nil)
            (self.form, self.editing) = (form, editing)
            load()
        } else if case .delete = op {
            toList(nil)
        } else {
            notice = nil
            step = .review
        }
    }

    private func toList(_ message: Message?) {
        step = .list
        editing = nil
        form = PayoutForm()
        showErrors = false
        op = nil
        submitting = false
        unknown = false
        notice = nil
        dialog = nil
        self.message = message
    }

    // MARK: Gửi lệnh

    private func run(_ command: PayoutCommand) {
        // Kết quả tải cũ không được ghi đè danh sách tải sau lệnh này.
        loadTask?.cancel()
        submitting = true
        notice = nil
        Task {
            let result: SendResult = if let refusal = command.refusal { .refused(refusal) } else { await sender.send(command) }
            switch result {
            case .done: finish(command.op, nil)
            case .notSent: stay(.notSent, .notSent)
            case .unknown: await becomeUnknown(command)
            case .refused(let error): await refused(command, error)
            }
        }
    }

    /// `items`: danh sách vừa tải; `nil` = phải tải lại.
    private func finish(_ op: PayoutOp, _ items: [PayoutAccountDTO]?) {
        pending = nil
        pendingName = nil
        otp.close()
        otp.consumed()
        // Giữ màn đang mở, khóa nút, cho tới khi đóng hẳn; nội dung mất theo model.
        if adding, case .add = op {
            submitting = true
            closed = true
            return
        }
        switch op {
        case .add: toList(.added)
        case .edit: toList(.saved)
        case .makePrimary: toList(.primaryChanged)
        case .delete: toList(.deleted)
        }
        self.items = items
        if items == nil { load() }
    }

    /// Lỗi ở lại màn đang mở; ở danh sách thì báo bằng toast.
    private func stay(_ notice: Notice?, _ message: Message) {
        pending = nil
        if step == .list { return toList(message) }
        submitting = false
        unknown = false
        self.notice = notice
    }

    private func becomeUnknown(_ command: PayoutCommand) async {
        switch step {
        case .code:
            pending = command
            submitting = false
            unknown = true
            notice = .unknown
        // Đổi tên: lưu lại y nguyên thì dùng lại khóa.
        case .form:
            submitting = false
            notice = .unknown
        // Xóa không cần mã: danh sách cho biết đã xóa chưa.
        default:
            if let items = await reload(), isApplied(command.op, items) { finish(command.op, items) } else { toList(.deleteUnknown) }
        }
    }

    /// Lỗi về mã hoặc tốc độ: chưa đụng tới tài khoản, không cần tải lại danh sách.
    private static let codeErrors: Set<String> = ["OTP_INVALID", "OTP_LOCKED", "RATE_LIMITED"]

    private func refused(_ command: PayoutCommand, _ error: APIError) async {
        if pendingName === command { pendingName = nil }
        let code = error.code ?? ""
        if command.maybeSent || !Self.codeErrors.contains(code) {
            let items = await reload()
            // Chưa đối chiếu được thì chưa cho xin mã mới; "Thử lại" chỉ tải lại danh sách.
            if items == nil, command.maybeSent, step == .code {
                command.refusal = error
                return await becomeUnknown(command)
            }
            let applied = items.map { isApplied(command.op, $0) }
            switch command.op {
            case .add(let id):
                if applied ?? (code == "CONFLICT_STALE") {
                    // Đúng số vừa xem lại thì coi như thêm xong; khác (bản lưu là lần nhập trước) thì phải cho giáo viên thấy.
                    if adding, let saved = items?.first(where: { $0.id == id }), saved.bankBin == form.bankBin,
                       last4(saved.accountNoMasked) == last4(form.accountNo) {
                        return finish(command.op, items)
                    }
                    pending = nil
                    otp.close()
                    toList(nil)
                    savedBefore = id
                    return
                }
                if error.status == 404 { return leave(.gone) }
                if let items, items.count >= maxPayoutAccounts { return leave(.limitReached) }
                if code == "CONFLICT_STALE" {
                    // id đã có ở nơi khác: lần gửi sau dùng id mới.
                    draftId = newId()
                    op = .add(id: draftId)
                }
            case .delete:
                if error.status == 404 || applied == true {
                    return command.maybeSent ? finish(command.op, items) : leave(.gone)
                }
                if code == "VALIDATION_FAILED" { return leave(.listChanged) }
            case .edit, .makePrimary:
                if error.status == 404 { return leave(.gone) }
            }
        }
        switch code {
        case "OTP_INVALID":
            otp.rejected(attemptsLeft: error.attemptsLeft)
            // Mã đã dùng ở lần gửi trước mà lệnh chưa lưu.
            stay(error.attemptsLeft == nil && command.maybeSent ? .codeUsed : nil, .failed)
        case "OTP_LOCKED":
            otp.locked(seconds: error.retryAfterSec)
            stay(nil, .failed)
        case "RATE_LIMITED": stay(.rate, .rate)
        default: stay(.failed, .failed)
        }
    }

    private func leave(_ message: Message) {
        pending = nil
        otp.close()
        toList(message)
    }

    /// Danh sách cho thấy lệnh đã có hiệu lực. Đổi số thì không đối chiếu chắc được bằng 4 số cuối.
    private func isApplied(_ op: PayoutOp, _ items: [PayoutAccountDTO]) -> Bool {
        switch op {
        case .add(let id): items.contains { $0.id == id }
        case .edit: false
        case .makePrimary(let account, _): items.contains { $0.id == account.id && $0.isPrimary }
        case .delete(let account, _, _): !items.contains { $0.id == account.id }
        }
    }
}
