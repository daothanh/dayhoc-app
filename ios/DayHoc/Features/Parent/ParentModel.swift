import Foundation
import Observation

/// Không còn xem được em vừa chọn (bị gỡ liên kết ở máy khác, hoặc chạm thông báo của em đã gỡ).
struct GoneChild: Equatable, Sendable {
    let name: String?
}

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
    /// Một ngày (`YYYY-MM-DD`) trong tuần đang xem khi mở từ tin đổi lịch; `nil` = tuần này.
    private(set) var weekDay: String?
    private(set) var weekLoading = false
    private(set) var weekFailed = false
    /// Lần gọi gần nhất lỗi vì mất mạng: banner ngoại tuyến (tính năng gia đình chỉ chạy khi có mạng).
    private(set) var offline = false
    /// Đang thử lại khi mất mạng mà chưa có gì: giữ màn, nút Thử lại chạy.
    private(set) var retrying = false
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
    /// Em không còn xem được: màn báo một lần rồi gọi `goneShown()`.
    private(set) var goneChild: GoneChild?
    /// Tin "có điểm mới" của con đang chọn: màn mở P20 rồi gọi `gradeOpened()`.
    private(set) var openGrade: GradeRef?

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
    /// Em phải mở theo thông báo, chờ danh sách con tải xong.
    @ObservationIgnored private var opening: ChildTarget?
    /// Danh sách con để vào được tab Con khi mất mạng.
    private let cache: FamilyCache?
    private let wait: Duration
    /// Lượt tải danh sách con của `load()`; `nil` = không có lượt nào đang chạy.
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    /// Hiện bản lưu khi mạng chậm, của `loadTask`.
    @ObservationIgnored private var slowTask: Task<Void, any Error>?
    /// Lượt tải ngầm của `refreshChildren()`.
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    private var weekTask: Task<Void, Never>?
    /// Lần tải báo vắng đang chạy: lần mới hoặc lệnh hủy báo vắng bỏ kết quả của lần cũ (danh sách cũ không được ghi đè).
    private var absencesTask: Task<Void, Never>?

    init(
        source: any ParentDataSource,
        remembered: @escaping () -> String? = { nil },
        remember: @escaping (String?) -> Void = { _ in },
        now: @escaping () -> Date = Date.init,
        timeZone: TimeZone = .current,
        cache: FamilyCache? = nil,
        wait: Duration = APIError.cacheWait
    ) {
        self.cache = cache
        self.wait = wait
        self.timeZone = timeZone
        self.source = source
        consent = ConsentSender(source)
        self.remembered = remembered
        self.remember = remember
        self.now = now
    }

    /// Tải danh sách con: lần đầu, Thử lại, sau khi đồng ý điều khoản, sau khi nhận lời mời. Chờ cả tuần của em được chọn.
    /// Nơi gọi bị hủy (đăng xuất, rời không gian) thì lượt tải bị hủy theo.
    func load() async {
        if let loadTask {
            await loadTask.value
        } else {
            refreshTask?.cancel()
            refreshTask = nil
            if phase == .failed, offline { retrying = true } else { phase = .loading }
            slowTask?.cancel()
            slowTask = Task {
                try await Task.sleep(for: wait)
                guard let saved = await cache?.children(), !Task.isCancelled else { return }
                show(saved, fresh: false)
            }
            let task = Task { await loadOnce() }
            loadTask = task
            await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
            // Bị hủy vì nơi gọi bị hủy, không phải vì lượt khác thay.
            if loadTask == task { cancelLoad() }
        }
        await weekLoaded()
    }

    private func cancelLoad() {
        loadTask?.cancel()
        slowTask?.cancel()
        loadTask = nil
    }

    private func loadOnce() async {
        // Bị hủy thì lượt thay nó đã ghi `loadTask` của mình.
        defer { if !Task.isCancelled { loadTask = nil } }
        do {
            let list = try await fetchChildren()
            if Task.isCancelled { return }
            slowTask?.cancel()
            if phase == .ready { merge(list) } else { show(list, fresh: true) }
        } catch {
            if Task.isCancelled { return }
            slowTask?.cancel()
            retrying = false
            let api = error as? APIError
            if await toConsent(api) { return }
            let saved = api?.allowsCache == true ? await cache?.children() : nil
            if Task.isCancelled { return }
            let noNetwork = api?.isOffline ?? false
            if let saved, phase != .ready { return show(saved, fresh: false, offline: noNetwork) }
            offline = noNetwork
            if saved == nil { phase = .failed }
        }
    }

    /// Tải danh sách con và lưu lại. 403: không còn quyền xem con nào, bỏ bản lưu. Lượt đã bị hủy thì không ghi gì.
    private func fetchChildren() async throws -> [FamilyStudentDTO] {
        let user = cache?.userId()
        do {
            let list = try await source.students()
            try Task.checkCancellation()
            await cache?.saveChildren(user, list)
            return list
        } catch {
            if !Task.isCancelled, (error as? APIError)?.status == 403 { await cache?.clear(user) }
            throw error
        }
    }

    /// `fresh` `false` = bản lưu: em của thông báo chưa có trong đó thì có thể vừa được thêm, chờ bản mới chứ không báo mất.
    private func show(_ list: [FamilyStudentDTO], fresh: Bool, offline noNetwork: Bool = false) {
        let target = opening
        let current = remembered() ?? selectedId
        let wanted = target.flatMap { childToOpen(ids: $0.studentIds, children: list, selected: current) }
        if fresh || wanted != nil { opening = nil }
        let found = wanted == nil ? nil : target
        let chosen = wanted ?? childToOpen(ids: [], children: list, selected: current)
        // Bản lưu có thể thiếu con vừa thêm: chỉ đổi con đang chọn khi tin nói rõ con nào.
        if fresh || target?.studentIds.contains(where: { $0 == chosen }) == true { remember(chosen) }
        weekTask?.cancel()
        absencesTask?.cancel()
        children = list
        if chosen != selectedId { absences = [] }
        selectedId = chosen
        (week, weekLoading, weekFailed) = (nil, false, false)
        weekDay = otherWeek(found?.day, today: dayString(now(), timeZone))
        (offline, retrying, phase) = (noNetwork, false, .ready)
        openGrade = found?.grade
        if fresh, let target, wanted == nil, !target.studentIds.isEmpty { goneChild = GoneChild(name: target.name) }
        if let chosen { startWeek(chosen) }
    }

    /// Danh sách mới khi tab Con đang hiện: em đang xem còn đó thì giữ tuần, bị gỡ thì báo rồi sang em khác.
    private func merge(_ list: [FamilyStudentDTO]) {
        if opening != nil { return show(list, fresh: true) }
        // Con đã chọn chưa có trong bản lưu thì giờ mới sang được; không thì giữ con đang hiện.
        let kept = remembered().flatMap { id in list.contains { $0.id == id } ? id : nil } ?? selectedId
        let chosen = childToOpen(ids: [], children: list, selected: kept)
        remember(chosen)
        let before = selected
        let after = list.first { $0.id == chosen }
        let backOnline = offline
        children = list
        offline = false
        if after?.id == before?.id && after?.away == before?.away {
            if backOnline, weekFailed, let chosen { startWeek(chosen) }
            return
        }
        weekTask?.cancel()
        absencesTask?.cancel()
        selectedId = chosen
        (week, weekDay, weekLoading, weekFailed, absences) = (nil, nil, false, false, [])
        // Điểm chờ mở là của con vừa rời.
        if chosen != before?.id { openGrade = nil }
        if let before, !list.contains(where: { $0.id == before.id }) { goneChild = GoneChild(name: before.fullName) }
        if let chosen { startWeek(chosen) }
    }

    /// Mở em của thông báo. Luôn tải lại danh sách con: em có thể vừa đổi lớp, vừa được thêm hoặc vừa bị gỡ.
    func openChild(_ target: ChildTarget) async {
        opening = target
        // Lời gọi đang treo không giải quyết được tin này khi nó lỗi.
        cancelLoad()
        await load()
    }

    /// Tab Con hiện lại, app trở lại: máy khác có thể vừa gỡ hoặc thêm con. Tải ngầm, lỗi thì giữ danh sách cũ.
    func refreshChildren() async {
        guard phase == .ready, refreshTask == nil else { return }
        let task = Task {
            defer { if !Task.isCancelled { refreshTask = nil } }
            do {
                let list = try await fetchChildren()
                if Task.isCancelled { return }
                // Lượt đầu có thể còn treo: lỗi muộn của nó không được báo ngoại tuyến đè lên bản mới.
                cancelLoad()
                merge(list)
            } catch {
                if Task.isCancelled { return }
                let api = error as? APIError
                if await toConsent(api) { return }
                if !Task.isCancelled, api?.isOffline == true { offline = true }
            }
        }
        refreshTask = task
        await task.value
        await weekLoaded()
    }

    /// Mạng vừa có lại.
    func reconnected() async {
        if phase == .failed { await load() } else { await refreshChildren() }
    }

    func gradeOpened() { openGrade = nil }

    /// Rời tuần của tin đổi lịch.
    func showThisWeek() async {
        week = nil
        weekDay = nil
        await retryWeek()
    }

    func goneShown() { goneChild = nil }

    /// Chọn con ở sheet C18.
    func select(_ id: String) async {
        guard children.contains(where: { $0.id == id }) else { return }
        // Tự chọn con thì thôi sang em của thông báo, em vừa thêm còn đang chờ mạng.
        opening = nil
        remember(id)
        guard id != selectedId else { return }
        selectedId = id
        week = nil
        weekDay = nil
        absences = []
        startWeek(id)
        await weekLoaded()
    }

    func retryWeek() async {
        if let selectedId { startWeek(selectedId) }
        await weekLoaded()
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
            cancelLoad()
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

    /// Chờ tuần và báo vắng đang tải.
    private func weekLoaded() async {
        await weekTask?.value
        await absencesTask?.value
    }

    private func startWeek(_ id: String) {
        weekTask?.cancel()
        // Đang nghỉ: không có lịch, không có báo vắng để hỏi.
        if selected?.away == true {
            absencesTask?.cancel()
            (week, weekLoading, weekFailed, absences) = (nil, false, false, [])
            return
        }
        startAbsences()
        weekLoading = true
        weekFailed = false
        let day = weekDay
        weekTask = Task {
            do {
                let w = weekView(try await source.attendance(studentId: id, week: day), now: now(), timeZone: timeZone)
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
