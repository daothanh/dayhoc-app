import Foundation
import Observation

enum InvitePhase { case loading, failed, card, consent, invalid }

enum PreviewError { case offline, rateLimited, generic }

enum ConnectError {
    /// Chắc chắn chưa nhận.
    case notConnected
    /// Mất phản hồi: có thể đã nhận, gửi lại cùng khóa mới biết.
    case unsure
    case rateLimited
    /// Đã nhận xong, chỉ chưa mở được vai trò Phụ huynh.
    case notOpened
}

/// Không chứa mã mời: mã chỉ nằm trong `InviteFlow`.
struct InviteUIState: Equatable {
    /// Đổi theo từng lời mời để màn biết phải tải lại; không phải mã mời.
    let id: String
    var phase: InvitePhase
    var preview: InvitePreviewDTO?
    /// Đang tải xem trước.
    var loading = false
    var previewError: PreviewError?
    /// Đang nhận lời mời hoặc gửi đồng ý: chưa đóng được.
    var connecting = false
    var error: ConnectError?
    var termsVersion: String?
    var consentError: ConsentError?
    /// Nhận xong, vai trò Phụ huynh đã mở: tên con để báo "Đã thêm …".
    var connected: String?
}

/// Lời mời từ link (E1–E6): giữ mã trong bộ nhớ → `load` khi đã đăng nhập → thẻ → `connect` → đồng ý nếu cần → nhận → mở vai trò Phụ huynh.
/// Vai trò chỉ đổi sau khi server nhận xong. Sống theo tiến trình app để lần nhận đang chạy không mất khi màn đóng; app bị tắt thì mất, bấm lại link.
/// Mã mời không được ghi log, ghi đĩa hay đưa vào `InviteUIState`. Cùng ca kiểm thử với `InviteFlowTest` bên Android.
@Observable @MainActor
final class InviteFlow {
    private final class Invite {
        let token: String?
        /// `Idempotency-Key` của lệnh nhận, một khóa cho cả đời lời mời (server tách khóa theo người dùng).
        let key = UUID().uuidString.lowercased()
        let stateId = UUID().uuidString
        /// Có lần gửi mất phản hồi.
        var unsure = false
        var accepted: Accepted?

        init(_ token: String?) { self.token = token }
    }

    /// `studentId` `nil` = server chỉ còn báo là đã nhận.
    private struct Accepted {
        let studentId: String?
        let name: String
    }

    /// `nil` = không có lời mời.
    private(set) var state: InviteUIState?

    /// Người dùng đã đồng ý bỏ nội dung chưa lưu để nhận lời mời này; hỏi một lần.
    @ObservationIgnored private(set) var discardAgreed = false

    /// Vừa mở xong vai trò Phụ huynh (tên con): app đóng lời mời và mở không gian phụ huynh.
    @ObservationIgnored var onConnected: (String) -> Void = { _ in }

    private let source: any ParentDataSource
    private let memberships: MembershipStore
    private let selectChild: (String) -> Void
    private let consent: ConsentSender
    @ObservationIgnored private var current: Invite?
    /// Link đến khi lời mời trước chưa xong.
    @ObservationIgnored private var next: Invite?
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var reloading: Task<Void, Never>?

    init(source: any ParentDataSource, memberships: MembershipStore, selectChild: @escaping (String) -> Void) {
        self.source = source
        self.memberships = memberships
        self.selectChild = selectChild
        consent = ConsentSender(source)
    }

    /// Link hệ thống đưa tới; `false` = không phải link mời, bỏ qua.
    @discardableResult
    func open(_ link: String?) -> Bool {
        guard let invite = parseInviteLink(link) else { return false }
        receive(invite.token)
        return true
    }

    /// `token` `nil` = link mời hỏng.
    func receive(_ token: String?) {
        if let current, token == current.token {
            // Chạm lại đúng link đang mở: giữ thẻ và khóa.
            load()
        } else if let state, state.connecting || state.connected != nil {
            next = Invite(token)
        } else {
            forget()
            start(Invite(token))
        }
    }

    private func start(_ invite: Invite) {
        current = invite
        discardAgreed = false
        state = InviteUIState(id: invite.stateId, phase: invite.token == nil ? .invalid : .loading)
    }

    /// Tải xem trước: khi thẻ hiện (đã đăng nhập) và "Thử lại".
    func load() {
        guard let token = current?.token, let state, !state.loading, state.phase == .loading || state.phase == .failed else { return }
        self.state?.loading = true
        job = Task {
            do {
                let preview = try await source.previewInvite(token: token)
                if Task.isCancelled { return }
                edit {
                    $0.phase = .card
                    $0.preview = preview
                    $0.loading = false
                    $0.previewError = nil
                }
            } catch {
                if Task.isCancelled { return }
                let e = error as? APIError ?? APIError(kind: .invalidResponse)
                edit {
                    $0.phase = e.inviteUnusable ? .invalid : .failed
                    $0.loading = false
                    $0.previewError = e.isOffline ? .offline : e.status == 429 ? .rateLimited : .generic
                }
            }
        }
    }

    /// "Kết nối", cả khi thử lại. `discarding`: vừa đồng ý bỏ nội dung chưa lưu.
    func connect(discarding: Bool = false) {
        guard let current, let state, state.phase == .card, !state.connecting else { return }
        if discarding { discardAgreed = true }
        edit {
            $0.connecting = true
            $0.error = nil
        }
        job = Task { await accept(current) }
    }

    /// P01a "Đồng ý & tiếp tục": ghi nhận xong thì nhận lời mời luôn.
    func agree() {
        guard let current, let state, let version = state.termsVersion, state.phase == .consent, !state.connecting else { return }
        edit {
            $0.connecting = true
            $0.consentError = nil
        }
        job = Task {
            let failure = await consent.send(version)
            if Task.isCancelled { return }
            if let failure {
                edit {
                    $0.connecting = false
                    $0.consentError = failure.error
                    $0.termsVersion = failure.termsVersion ?? version
                }
            } else {
                edit {
                    $0.phase = .card
                    $0.termsVersion = nil
                }
                await accept(current)
            }
        }
    }

    /// Lùi ở P01a: về thẻ, không báo lỗi.
    func declineConsent() {
        guard let state, state.phase == .consent, !state.connecting else { return }
        edit {
            $0.phase = .card
            $0.termsVersion = nil
            $0.consentError = nil
        }
    }

    /// "Để sau", ✕, hoặc đã mở xong không gian phụ huynh: bỏ lời mời. Đang kết nối thì chưa đóng.
    func close() {
        if state?.connecting == true { return }
        forget()
        startNext()
    }

    /// Hết phiên: giữ lời mời cho lần đăng nhập sau, bỏ những gì thuộc về người vừa rời đi.
    func sessionEnded() {
        reloading?.cancel()
        discardAgreed = false
        guard let current else { return }
        job?.cancel()
        if current.accepted != nil {
            forget(reload: false)
            startNext()
            return
        }
        if state?.connecting == true { current.unsure = true }
        edit {
            if $0.phase == .consent { $0.phase = .card }
            $0.loading = false
            $0.connecting = false
            $0.error = nil
            $0.termsVersion = nil
            $0.consentError = nil
        }
    }

    private func startNext() {
        guard let invite = next else { return }
        next = nil
        start(invite)
    }

    private func forget(reload: Bool = true) {
        let left = current
        let opened = state?.connected != nil
        job?.cancel()
        current = nil
        state = nil
        // Có thể đã có vai trò Phụ huynh mà app chưa biết: tải lại để chip vai trò thấy, không đổi vai trò đang mở. Lỗi thì lần mở app sau tải lại.
        guard reload, let left, !opened, left.unsure || left.accepted != nil else { return }
        reloading = Task { try? await memberships.load() }
    }

    private func accept(_ invite: Invite) async {
        do {
            if invite.accepted == nil { invite.accepted = try await send(invite) }
            guard let accepted = invite.accepted else { return }
            try await openParent(accepted)
            edit {
                $0.connecting = false
                $0.connected = accepted.name
            }
            onConnected(accepted.name)
        } catch {
            if Task.isCancelled { return }
            let e = error as? APIError ?? APIError(kind: .invalidResponse)
            let needed = await consent.needed(e)
            if Task.isCancelled { return }
            edit {
                $0.connecting = false
                if let version = needed?.termsVersion {
                    $0.phase = .consent
                    $0.termsVersion = version
                    $0.consentError = nil
                } else if invite.accepted == nil, e.inviteUnusable {
                    $0.phase = .invalid
                } else {
                    $0.error = if invite.accepted != nil { .notOpened }
                        else if e.status == 429 { .rateLimited }
                        else if invite.unsure { .unsure }
                        else { .notConnected }
                }
            }
        }
    }

    private func send(_ invite: Invite) async throws -> Accepted {
        do {
            let dto = try await source.acceptInvite(token: invite.token ?? "", key: invite.key)
            try Task.checkCancellation()
            return Accepted(studentId: dto.studentId, name: dto.studentName)
        } catch {
            if Task.isCancelled { throw error }
            let e = error as? APIError ?? APIError(kind: .invalidResponse)
            // Khóa này đã nhận xong từ trước, server chỉ không phát lại nội dung nữa.
            if e.code == "CONFLICT_STALE" { return Accepted(studentId: nil, name: state?.preview?.studentGivenName ?? "") }
            if SendFailure(e).maybeApplied { invite.unsure = true }
            throw e
        }
    }

    private func openParent(_ accepted: Accepted) async throws {
        func parent() -> MembershipDTO? { memberships.items.first { $0.role == Roles.parent } }
        do {
            try await memberships.load()
        } catch {
            if parent() == nil || Task.isCancelled { throw error }
        }
        guard let role = parent() else { throw APIError(kind: .invalidResponse) }
        if let id = accepted.studentId { selectChild(id) }
        memberships.select(role)
    }

    private func edit(_ change: (inout InviteUIState) -> Void) {
        guard var next = state else { return }
        change(&next)
        state = next
    }
}
