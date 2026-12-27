import Foundation
import Observation

enum ComplianceNotice: Equatable {
    case refreshFailed, dismissFailed, markFailed, markInProgress
    case markUnsure(Bool)
    case numberSaved, numberRemoved
}

/// T13a. Chỉ nằm trong bộ nhớ.
struct NumberForm: Equatable {
    var saved: String?
    var text: String
    var sending = false
    var error: WriteError?
    /// Có lần gửi chưa rõ kết quả: server có thể đang giữ số khác [saved].
    var unsure = false
    /// Đang hỏi "Bỏ thay đổi?".
    var closing = false
    /// Đang hỏi "Bỏ số giấy đã lưu?"; [error] khi đó là lỗi của lệnh bỏ.
    var removing = false

    var value: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
    var dirty: Bool { unsure || value != saved.orEmpty }
    var canSave: Bool { !sending && dirty && !value.isEmpty }
}

/// [T13] Tuân thủ & thuế. Cùng ca kiểm thử với `ComplianceViewModelTest` bên Android.
@Observable @MainActor
final class ComplianceModel {
    /// Năm nay theo server; `nil` = chưa biết.
    private(set) var nowYear: Int?
    /// Năm của thông báo đã mở màn; `nil` = mở từ tab Thêm.
    private(set) var notifiedYear: Int?
    /// Năm đang xem; `nil` = chưa có trả lời đầu tiên.
    private(set) var year: Int?
    private(set) var book: RevenueBookDTO?
    private(set) var bookError: APIError?
    private(set) var checklist: ChecklistDTO?
    private(set) var checklistError: APIError?
    private(set) var refreshing = false
    private(set) var dismissing = false
    private(set) var marking = false
    private(set) var number: NumberForm?
    var notice: ComplianceNotice?

    private var dismissed: Set<String> = []

    var years: [Int] { yearOptions(nowYear, notifiedYear, year) }
    var canReturnToNow: Bool { notifiedYear != nil && nowYear != nil && notifiedYear != nowYear && year != nowYear }

    /// Hai mốc cùng lúc thì chỉ hiện mốc cao.
    var banner: TaxThresholdDTO? { book.flatMap { openAlerts($0, dismissed).last?.threshold } }

    /// Mất mạng mà chưa có gì để hiện.
    var offline: Bool { book == nil && checklist == nil && bookError?.kind == .offline && checklistError != nil }

    private let source: any ComplianceService
    private let isOnline: () -> Bool
    private let keys = IdempotencyKeys()

    @ObservationIgnored private var bookTask: Task<Void, Never>?
    @ObservationIgnored private var nowTask: Task<Void, Never>?
    @ObservationIgnored private var listTask: Task<Void, Never>?
    @ObservationIgnored private var refreshFailed = false
    /// Có lần đánh dấu chưa rõ kết quả, tới khi server trả checklist: lỗi của lần thử lại không nói gì về lần đó.
    @ObservationIgnored private var markUnsure = false

    init(source: any ComplianceService, notifiedYear: Int?, online: @escaping () -> Bool) {
        self.source = source
        self.notifiedYear = notifiedYear
        year = notifiedYear
        isOnline = online
    }

    /// Mỗi lần màn hiện, kéo để làm mới, và Thử lại khi mất mạng. Lỗi thì giữ số cũ và báo một lần.
    func refresh(pull: Bool = false) async {
        refreshFailed = false
        refreshing = pull
        let book = loadBook()
        let list = loadChecklist()
        await book.value
        await list.value
        refreshing = false
        if refreshFailed { notice = .refreshFailed }
    }

    func select(_ year: Int) {
        guard year != self.year else { return }
        self.year = year
        book = nil
        loadBook(checkNow: false)
    }

    /// Năm đang xem là năm nay (hoặc chưa biết) thì gọi không kèm năm để biết năm nay theo server.
    @discardableResult
    func loadBook(checkNow: Bool = true) -> Task<Void, Never> {
        bookTask?.cancel()
        nowTask?.cancel()
        let asked = year
        let other = asked != nil && asked != nowYear
        bookError = nil
        // Hỏi song song: năm đang xem không phải chờ. Lỗi thì chỉ có năm của thông báo, làm mới thì thử lại.
        let now = other && checkNow ? Task { [self] in
            if let now = try? await source.revenueBook(year: nil, page: 1, pageSize: 1), !Task.isCancelled { nowYear = now.year }
        } : nil
        nowTask = now
        let task = Task { [self] in
            do {
                var book = try await source.revenueBook(year: other ? asked : nil, page: 1, pageSize: 1)
                try Task.checkCancellation()
                if !other {
                    nowYear = book.year
                    // Vừa sang năm mới: vẫn xem năm cũ.
                    if let asked, book.year != asked {
                        book = try await source.revenueBook(year: asked, page: 1, pageSize: 1)
                    }
                }
                try Task.checkCancellation()
                year = asked ?? book.year
                self.book = book
            } catch {
                guard !Task.isCancelled else { return }
                if self.book == nil { bookError = (error as? APIError) ?? APIError(kind: .invalidResponse) } else { refreshFailed = true }
            }
            await now?.value
        }
        bookTask = task
        return task
    }

    /// Đang ghi hoặc đang mở T13a thì thôi: bản tải về có thể cũ hơn lệnh vừa gửi.
    @discardableResult
    func loadChecklist() -> Task<Void, Never> {
        guard !marking, number == nil else { return Task {} }
        listTask?.cancel()
        checklistError = nil
        let task = Task { [self] in
            do {
                let list = try await source.checklist()
                try Task.checkCancellation()
                // Đã thấy server đang giữ gì: lệnh sau là lệnh mới.
                keys.forget(REGISTERED)
                keys.forget(REGISTRATION_NO)
                markUnsure = false
                checklist = list
            } catch {
                guard !Task.isCancelled else { return }
                if checklist == nil { checklistError = (error as? APIError) ?? APIError(kind: .invalidResponse) } else { refreshFailed = true }
            }
        }
        listTask = task
        return task
    }

    /// Đóng mốc thấp trước, mốc cao sau; lỗi thì dừng, giữ banner.
    func dismissBanner() {
        let alerts = book.flatMap { openAlerts($0, dismissed) } ?? []
        guard !dismissing, !alerts.isEmpty else { return }
        dismissing = true
        Task { [self] in
            do {
                for alert in alerts {
                    try await source.dismissAlert(id: alert.alert.id)
                    dismissed.insert(alert.alert.id)
                }
            } catch {
                if (error as? APIError)?.status == 404 { loadBook() } else { notice = .dismissFailed }
            }
            dismissing = false
        }
    }

    /// Mục "Đăng ký hộ kinh doanh"; dấu chỉ đổi khi server nhận.
    func mark(_ done: Bool) {
        guard !marking, number == nil, checklist?.items.first(where: { $0.itemKey == REGISTERED })?.done != done else { return }
        func failed() -> ComplianceNotice { markUnsure ? .markUnsure(done) : .markFailed }
        guard isOnline() else { notice = failed(); return }
        listTask?.cancel()
        marking = true
        Task { [self] in
            do {
                let list = try await update(REGISTERED, UpdateItemRequest(status: done ? DONE : TODO))
                markUnsure = false
                marking = false
                checklist = list
            } catch {
                let error = writeError(error as? APIError ?? APIError(kind: .invalidResponse))
                if error == .unsure || error == .inProgress { markUnsure = true }
                let notice: ComplianceNotice = error == .inProgress ? .markInProgress : failed()
                marking = false
                self.notice = notice
            }
        }
    }

    private func update(_ itemKey: String, _ body: UpdateItemRequest) async throws -> ChecklistDTO {
        try await keys.run(itemKey, body) { key in
            try await source.updateItem(itemKey: itemKey, key: key, body: body)
        }
    }

    // --- T13a ---

    func openNumber() {
        guard number == nil, !marking, let checklist else { return }
        listTask?.cancel()
        let saved = savedNumber(checklist)
        number = NumberForm(saved: saved, text: saved.orEmpty)
    }

    private func form(_ change: (NumberForm) -> NumberForm) {
        number = number.map(change)
    }

    func editNumber(_ text: String) {
        form { f in
            if f.sending { return f }
            var f = f
            f.text = String(text.prefix(REGISTRATION_MAX))
            f.error = nil
            return f
        }
    }

    func saveNumber() {
        guard let f = number, f.canSave else { return }
        send(UpdateItemRequest(status: DONE, data: RegistrationDTO(registrationNo: f.value)), .numberSaved)
    }

    func askRemove() {
        form { f in
            if f.sending { return f }
            var f = f
            f.removing = true
            f.error = nil
            return f
        }
    }

    func removeNumber() {
        guard let f = number, f.removing, !f.sending else { return }
        send(UpdateItemRequest(status: TODO), .numberRemoved)
    }

    /// "Giữ lại": về sheet. Lệnh bỏ chưa rõ kết quả thì đóng hẳn và tải lại để thấy số còn hay không.
    func keepNumber() {
        guard let f = number, !f.sending else { return }
        if f.unsure { closeNumber() } else { form { g in var g = g; g.removing = false; g.error = nil; return g } }
    }

    private func send(_ body: UpdateItemRequest, _ done: ComplianceNotice) {
        guard isOnline() else {
            form { var f = $0; f.error = .offline; return f }
            return
        }
        form { var f = $0; f.sending = true; f.error = nil; return f }
        Task { [self] in
            do {
                let list = try await update(REGISTRATION_NO, body)
                markUnsure = false
                checklist = list
                number = nil
                notice = done
            } catch {
                let error = writeError(error as? APIError ?? APIError(kind: .invalidResponse))
                // 422 là server từ chối hẳn. 401, 403, 429 bị chặn trước khi tra khóa: không nói gì về lần gửi trước.
                form { f in
                    var f = f
                    f.sending = false
                    f.error = error
                    f.unsure = error == .unsure || error == .inProgress || (f.unsure && !error.isInvalid)
                    return f
                }
            }
        }
    }

    /// Đóng, vuốt xuống hoặc Back ở T13a.
    func leaveNumber() {
        guard let f = number else { return }
        if f.sending { return }
        if f.dirty { form { var g = $0; g.closing = true; return g } } else { closeNumber() }
    }

    func stayInNumber() { form { var g = $0; g.closing = false; return g } }

    func closeNumber() {
        let unsure = number?.unsure == true
        number = nil
        if unsure || markUnsure { loadChecklist() }
    }

    func noticeShown() { notice = nil }
}

private extension Optional where Wrapped == String {
    var orEmpty: String { self ?? "" }
}
