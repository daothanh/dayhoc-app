import Foundation
import Observation

/// Không gian phụ huynh (NA-11a): tab Con (P02 rút gọn) và P01a. Gọi thẳng các API `family`; 403 `CONSENT_REQUIRED`
/// ở bất kỳ lời gọi nào thì chuyển sang P01a, đồng ý xong thì tải lại. Cùng ca kiểm thử với `ParentViewModelTest` bên Android.
@Observable @MainActor
final class ParentModel {
    enum Phase: Equatable { case loading, consent, failed, ready }
    enum ConsentError: Equatable { case network, stale, generic }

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

    var selected: FamilyStudentDTO? { children.first { $0.id == selectedId } }

    private let source: any ParentDataSource
    private let now: () -> Date
    /// shortcut: múi giờ máy thay cho múi giờ tenant tới khi API trả timezone (#24).
    let timeZone: TimeZone
    /// Con đang xem sống theo phiên app (AppModel) để đổi vai trò rồi quay lại vẫn đúng con.
    private let remembered: () -> String?
    private let remember: (String?) -> Void
    /// `Idempotency-Key` của lần đồng ý đang dở: giữ qua các lần thử lại sau lỗi mạng.
    private var consentKey: String?
    private var loadingChildren = false
    private var weekTask: Task<Void, Never>?

    init(
        source: any ParentDataSource,
        remembered: @escaping () -> String? = { nil },
        remember: @escaping (String?) -> Void = { _ in },
        now: @escaping () -> Date = Date.init,
        timeZone: TimeZone = .current
    ) {
        self.timeZone = timeZone
        self.source = source
        self.remembered = remembered
        self.remember = remember
        self.now = now
    }

    /// Tải danh sách con: lần đầu, Thử lại, sau khi đồng ý điều khoản.
    func load() async {
        guard !loadingChildren else { return }
        loadingChildren = true
        defer { loadingChildren = false }
        phase = .loading
        do {
            let list = try await source.students()
            let keep = remembered().flatMap { id in list.contains { $0.id == id } ? id : nil }
            let chosen = keep ?? list.first?.id
            // Đã hủy (đăng xuất, rời không gian) thì không ghi lại con vào kho của phiên.
            if Task.isCancelled { return }
            remember(chosen)
            children = list
            selectedId = chosen
            week = nil
            offline = false
            phase = .ready
            if let chosen { await loadWeek(chosen) }
        } catch {
            if error is CancellationError { return }
            let api = error as? APIError
            if await toConsent(api) { return }
            offline = api?.isOffline ?? false
            phase = .failed
        }
    }

    /// Chọn con ở sheet C18.
    func select(_ id: String) async {
        guard id != selectedId, children.contains(where: { $0.id == id }) else { return }
        remember(id)
        selectedId = id
        week = nil
        await loadWeek(id)
    }

    func retryWeek() async {
        if let selectedId { await loadWeek(selectedId) }
    }

    /// P01a "Đồng ý & tiếp tục".
    func accept() async {
        guard let version = termsVersion, !accepting else { return }
        let key = consentKey ?? UUID().uuidString.lowercased()
        consentKey = key
        accepting = true
        consentError = nil
        do {
            try await source.acceptConsent(termsVersion: version, key: key)
            consentKey = nil
            accepting = false
            termsVersion = nil
            await load()
        } catch {
            accepting = false
            let api = error as? APIError
            if api?.retryable != true { consentKey = nil }
            if api?.code == "CONFLICT_STALE" {
                // Điều khoản vừa đổi bản: lấy bản mới để phụ huynh đồng ý đúng văn bản hiện hành.
                if let fresh = try? await source.consentStatus().currentTermsVersion { termsVersion = fresh }
                consentError = .stale
            } else {
                consentError = api?.isOffline == true ? .network : .generic
            }
        }
    }

    private func loadWeek(_ id: String) async {
        weekTask?.cancel()
        weekLoading = true
        weekFailed = false
        let task = Task { [self] in
            do {
                let w = weekView(try await source.attendance(studentId: id), now: now(), timeZone: timeZone)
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
    }

    /// 403 `CONSENT_REQUIRED` → P01a với phiên bản từ lỗi (thiếu thì hỏi `consents/status`). `false` nếu không phải lỗi này.
    private func toConsent(_ error: APIError?) async -> Bool {
        guard let fromError = error?.consentTermsVersion else { return false }
        var version = fromError
        if version == nil { version = try? await source.consentStatus().currentTermsVersion }
        weekLoading = false
        guard let version else {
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

private extension APIError {
    var isOffline: Bool { kind == .offline || kind == .timeout }
}
