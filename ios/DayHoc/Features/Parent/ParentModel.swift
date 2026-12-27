import Foundation
import Observation

/// Không gian phụ huynh (NA-11a): tab Con (P02 rút gọn) và P01a. Gọi thẳng các API `family`; 403 `CONSENT_REQUIRED`
/// ở bất kỳ lời gọi nào thì chuyển sang P01a, đồng ý xong thì tải lại. Cùng ca kiểm thử với `ParentViewModelTest` bên Android.
@Observable @MainActor
final class ParentModel {
    enum Phase: Equatable { case loading, consent, failed, ready }

    private(set) var phase: Phase = .loading
    /// Phiên bản điều khoản phụ huynh đang đọc ở P01a.
    private(set) var termsVersion: String?
    private(set) var accepting = false
    private(set) var consentError: ConsentError?
    private(set) var children: [FamilyStudentDTO] = []
    private(set) var selectedId: String?
    private(set) var week: WeekView?
    private(set) var weekLoading = false
    private(set) var weekFailed = false
    /// Lần gọi gần nhất lỗi vì mất mạng: banner ngoại tuyến (tính năng gia đình chỉ chạy khi có mạng).
    private(set) var offline = false
    /// Báo vắng đang hiệu lực của con đang xem (C15), buổi gần nhất trước.
    private(set) var absences: [AbsenceDTO] = []
    /// Báo vắng đang hủy.
    private(set) var cancelling: String?
    /// Lỗi hủy báo vắng; màn báo một lần rồi gọi `noticeShown()`.
    private(set) var notice: AbsenceError?
    /// P05a đang gửi mã mời ("Đang kiểm tra…").
    private(set) var redeeming = false
    private(set) var inviteError: InviteError?
    /// 429 `INVITE_CODE_LOCKED` (B29): khóa nhập tới lúc này, màn đếm ngược.
    private(set) var lockedUntil: Date?
    /// Tên con vừa thêm bằng lời mời: màn báo "Đã thêm …" một lần rồi gọi `addedShown()`.
    private(set) var added: String?

    var selected: FamilyStudentDTO? { children.first { $0.id == selectedId } }

    private let source: any ParentDataSource
    private let now: () -> Date
    /// shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác.
    let timeZone: TimeZone
    /// Con đang xem sống theo phiên app (AppModel) để đổi vai trò rồi quay lại vẫn đúng con.
    private let remembered: () -> String?
    private let remember: (String?) -> Void
    private let consent: ConsentSender
    /// `Idempotency-Key` của lần nhập mời gần nhất: chỉ dùng lại khi thử lại đúng mã đó sau lỗi có thể đã tới server.
    private var inviteKey: String?
    private var lastInvite: String?
    /// Cần tải lại danh sách con sau lần đang chạy.
    private var reloadPending = false
    private var loadingChildren = false
    private var weekTask: Task<Void, Never>?
    /// Lần tải báo vắng đang chạy: lần mới hoặc lệnh hủy báo vắng bỏ kết quả của lần cũ (danh sách cũ không được ghi đè).
    private var absencesTask: Task<Void, Never>?

    init(
        source: any ParentDataSource,
        remembered: @escaping () -> String? = { nil },
        remember: @escaping (String?) -> Void = { _ in },
        now: @escaping () -> Date = Date.init,
        timeZone: TimeZone = .current
    ) {
        self.timeZone = timeZone
        self.source = source
        consent = ConsentSender(source)
        self.remembered = remembered
        self.remember = remember
        self.now = now
    }

    /// Tải danh sách con: lần đầu, Thử lại, sau khi đồng ý điều khoản, sau khi nhận lời mời.
    /// Đang tải mà có `reloadPending` (vừa thêm con) thì lần đang chạy tải lại thêm một lượt khi xong.
    func load() async { await load(keepingContent: false) }

    /// Trạng thái học và hạn còn xem của các con có thể đã đổi khi app ở nền.
    func refreshOnForeground() async {
        guard phase == .ready else { return }
        reloadPending = true
        await load(keepingContent: true)
    }

    private func load(keepingContent: Bool) async {
        guard !loadingChildren else { return }
        loadingChildren = true
        defer { loadingChildren = false }
        repeat {
            reloadPending = false
            await loadOnce(keepingContent: keepingContent && phase == .ready)
        } while reloadPending && !Task.isCancelled
    }

    private func loadOnce(keepingContent: Bool) async {
        if !keepingContent { phase = .loading }
        do {
            let list = try await source.students()
            let keep = (remembered() ?? selectedId).flatMap { id in list.contains { $0.id == id } ? id : nil }
            let chosen = keep ?? list.first?.id
            // Đã hủy (đăng xuất, rời không gian) thì không ghi lại con vào kho của phiên.
            if Task.isCancelled { return }
            remember(chosen)
            weekTask?.cancel()
            absencesTask?.cancel()
            children = list
            selectedId = chosen
            week = nil
            absences = []
            weekLoading = false
            weekFailed = false
            offline = false
            phase = .ready
            if let chosen { await loadWeek(chosen) }
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            let api = error as? APIError
            if await toConsent(api) { return }
            offline = api?.isOffline ?? false
            if !keepingContent { phase = .failed }
        }
    }

    /// Chọn con ở sheet C18.
    func select(_ id: String) async {
        guard id != selectedId, children.contains(where: { $0.id == id }) else { return }
        remember(id)
        selectedId = id
        week = nil
        absences = []
        await loadWeek(id)
    }

    func retryWeek() async {
        if let selectedId { await loadWeek(selectedId) }
    }

    /// Tải lại báo vắng của con đang xem: quay lại từ P04, sau khi hủy. Lỗi mạng giữ danh sách cũ.
    func refreshAbsences() async {
        await startAbsences()?.value
    }

    /// Chạy riêng (song song với tuần) và hủy lần trước; kết quả chỉ ghi khi chưa bị hủy và vẫn đúng con.
    @discardableResult
    private func startAbsences() -> Task<Void, Never>? {
        guard phase == .ready, let child = selected, !child.away else { return nil }
        let id = child.id
        absencesTask?.cancel()
        let task = Task { [self] in
            do {
                let items = try await source.absences(studentId: id)
                guard !Task.isCancelled, selectedId == id else { return }
                absences = items
            } catch {
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                _ = await toConsent(error as? APIError)
            }
        }
        absencesTask = task
        return task
    }

    /// "Hủy báo vắng" sau khi xác nhận. 204 (cả khi đã hủy trước đó) → bỏ khỏi danh sách; 409 đã bắt đầu, 404 → báo và tải lại.
    func cancelAbsence(_ absenceId: String) async {
        guard cancelling == nil else { return }
        // Danh sách đang tải có thể vẫn chứa dòng sắp hủy: bỏ kết quả đó.
        absencesTask?.cancel()
        cancelling = absenceId
        notice = nil
        do {
            try await source.cancelAbsence(id: absenceId)
            cancelling = nil
            absences.removeAll { $0.id == absenceId }
        } catch {
            cancelling = nil
            let api = error as? APIError ?? APIError(kind: .invalidResponse)
            if await toConsent(api) { return }
            let e = AbsenceError(api)
            notice = e
            if e.needsRefresh { await refreshAbsences() }
        }
    }

    func noticeShown() { notice = nil }

    /// P05a "Tiếp tục" với mã ngắn (link thì đi qua thẻ lời mời, `InviteFlow`). Thành công thì tải lại danh sách con và chọn con mới.
    /// Membership phụ huynh đã có sẵn (đang ở không gian phụ huynh) nên không cần tải lại danh sách vai trò.
    func redeem(_ raw: String) async {
        guard !redeeming, (lockedUntil.map { $0 <= now() } ?? true) else { return }
        guard case .code(let code) = parseInviteInput(raw) else {
            inviteError = .format
            return
        }
        let key = lastInvite == code ? inviteKey ?? UUID().uuidString.lowercased() : UUID().uuidString.lowercased()
        inviteKey = key
        lastInvite = code
        redeeming = true
        inviteError = nil
        lockedUntil = nil
        do {
            let accepted = try await source.redeemCode(code, key: key)
            inviteKey = nil
            redeeming = false
            remember(accepted.studentId)
            added = accepted.studentName
            reloadPending = true
            await load()
        } catch {
            redeeming = false
            let api = error as? APIError ?? APIError(kind: .invalidResponse)
            // 410 giữ khóa: gửi lại y hệt thì server phát lại 410 đã lưu, không tính thêm một lần sai.
            if !api.retryable, api.status != 410 { inviteKey = nil }
            if await toConsent(api) { return }
            if api.status == 429, api.code == ParentAPI.inviteCodeLocked {
                // Thiếu retryAfterSec thì khóa 15 phút như cửa sổ đếm sai của server.
                lockedUntil = now().addingTimeInterval(TimeInterval(api.retryAfterSec ?? 900))
                return
            }
            inviteError = if api.isOffline { .network }
                else if api.status == 410 { .invalid }
                else if api.status == 422, api.code == "VALIDATION_FAILED" { .format }
                else { .generic }
        }
    }

    /// Sửa ô nhập thì bỏ lỗi cũ.
    func clearInviteError() { inviteError = nil }

    func addedShown() { added = nil }

    /// P01a "Đồng ý & tiếp tục".
    func accept() async {
        guard let version = termsVersion, !accepting else { return }
        accepting = true
        consentError = nil
        let failure = await consent.send(version)
        accepting = false
        if let failure {
            consentError = failure.error
            if let fresh = failure.termsVersion { termsVersion = fresh }
        } else {
            termsVersion = nil
            await load()
        }
    }

    private func loadWeek(_ id: String) async {
        // Đang nghỉ: không có lịch, không có báo vắng để hỏi.
        if selected?.away == true {
            weekTask?.cancel()
            absencesTask?.cancel()
            (week, weekLoading, weekFailed, absences) = (nil, false, false, [])
            return
        }
        // Báo vắng chạy song song; không chờ gì trước khi thay `weekTask`, để lần tải của con cũ không hủy được tuần của con mới.
        let absencesLoad = startAbsences()
        weekTask?.cancel()
        weekLoading = true
        weekFailed = false
        let task = Task { [self] in
            do {
                let w = weekView(try await source.attendance(studentId: id, week: nil), now: now(), timeZone: timeZone)
                guard !Task.isCancelled, selectedId == id else { return }
                week = w
                weekLoading = false
                offline = false
            } catch {
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                let api = error as? APIError
                if await toConsent(api) { return }
                weekLoading = false
                weekFailed = true
                offline = api?.isOffline ?? false
            }
        }
        weekTask = task
        await task.value
        await absencesLoad?.value
    }

    /// Lỗi từ màn khác của không gian phụ huynh (tab Thông báo): 403 `CONSENT_REQUIRED` → P01a, lỗi khác bỏ qua.
    func handleAPIError(_ error: APIError) async {
        _ = await toConsent(error)
    }

    /// 403 `CONSENT_REQUIRED` → P01a với phiên bản từ lỗi (thiếu thì hỏi `consents/status`). `false` nếu không phải lỗi này.
    private func toConsent(_ error: APIError?) async -> Bool {
        guard let error, let needed = await consent.needed(error) else { return false }
        weekLoading = false
        guard let version = needed.termsVersion else {
            offline = false
            phase = .failed
            return true
        }
        termsVersion = version
        consentError = nil
        phase = .consent
        return true
    }
}

extension APIError {
    var isOffline: Bool { kind == .offline || kind == .timeout }
}
