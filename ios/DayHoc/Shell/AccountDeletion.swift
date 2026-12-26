import Foundation
import Observation

enum DeletionBlock: Equatable { case classes, staff }

enum DeletionResult: Equatable {
    /// Chắc chắn đã xóa, máy đã dọn xong.
    case deleted
    /// Chưa rõ đã xóa chưa (A9). `signedIn` = còn phiên để gửi lại; không thì phải đăng nhập lại để kiểm tra.
    case unconfirmed(signedIn: Bool)

    // Từ đây trở xuống: chắc chắn chưa xóa.

    /// `attemptsLeft` `nil` = mã hết hạn hoặc không còn dùng được.
    case wrongCode(attemptsLeft: Int?)
    case locked(seconds: Int?)
    case blocked(DeletionBlock)
    case rejected
}

/// Lệnh `DELETE /me` không hoàn tác được nên không đoán kết quả (A9). Sống theo phiên app: rời màn rồi quay lại vẫn gửi lại
/// đúng khóa cũ, và một lần gửi đang chạy luôn chạy hết kể cả khi màn đã đóng. Khóa chỉ trong bộ nhớ, gắn với người đang
/// đăng nhập, `reset` khi đăng xuất hoặc hết phiên. Cùng luật và ca kiểm thử với `AccountDeletion` bên Android.
@Observable @MainActor
final class AccountDeletion {
    struct Request: Equatable {
        let token: String
        let key: String
        let otp: String
    }

    private final class Command {
        let userId: String?
        let otp: String
        let key: String
        /// Có lần gửi mất phản hồi mà server có thể đã nhận.
        var maybeSent = false

        init(userId: String?, otp: String, key: String) {
            self.userId = userId
            self.otp = otp
            self.key = key
        }
    }

    /// Có lệnh xóa đang chạy hoặc chưa rõ kết quả.
    private(set) var pending = false
    /// Phiên hết trong lúc lệnh chưa rõ kết quả: màn xóa chuyển sang "Đăng nhập lại".
    private(set) var sessionLost = false

    /// Gửi đúng một lần; `nil` = 204.
    private let send: (Request) async throws -> SendFailure?
    private let tokens: any TokenStore
    /// Làm mới phiên cho token vừa bị từ chối; ném = không được.
    private let refresh: (String) async throws -> Void
    private let userId: () -> String?
    /// Dọn mọi dữ liệu của người này trên máy rồi về Đăng nhập.
    private let cleanUp: (String?) async -> Void
    private let newKey: () -> String
    private let retryDelay: Duration

    @ObservationIgnored private var command: Command?
    @ObservationIgnored private var completed = false
    @ObservationIgnored private var running: Task<DeletionResult, Never>?

    init(
        send: @escaping (Request) async throws -> SendFailure?,
        tokens: any TokenStore,
        refresh: @escaping (String) async throws -> Void,
        userId: @escaping () -> String?,
        cleanUp: @escaping (String?) async -> Void,
        newKey: @escaping () -> String = { UUID().uuidString.lowercased() },
        retryDelay: Duration = .seconds(1)
    ) {
        self.send = send
        self.tokens = tokens
        self.refresh = refresh
        self.userId = userId
        self.cleanUp = cleanUp
        self.newKey = newKey
        self.retryDelay = retryDelay
    }

    func start(otp: String) async -> DeletionResult {
        await launch { [self] in
            guard command == nil else { return }
            command = Command(userId: userId(), otp: otp, key: newKey())
            completed = false
            pending = true
        }
    }

    /// "Kiểm tra lại": gửi lại đúng lệnh cũ, cùng khóa.
    func resend() async -> DeletionResult { await launch {} }

    func reset() {
        command = nil
        pending = false
        sessionLost = false
    }

    func sessionExpired() { sessionLost = true }

    /// Task riêng nên màn đóng không hủy lệnh; lần sau chờ lần trước xong.
    private func launch(_ prepare: @escaping () -> Void) async -> DeletionResult {
        let previous = running
        let task = Task {
            _ = await previous?.value
            prepare()
            return await run()
        }
        running = task
        return await task.value
    }

    private func run() async -> DeletionResult {
        guard let c = command else { return completed ? .deleted : unconfirmed }
        var lostOnce = false
        var refreshed = false
        while true {
            // Không gửi khi thiếu token: 401 của lần gửi đó không nói gì về tài khoản.
            guard let token = tokens.load()?.accessToken else { return unconfirmed }
            let failure: SendFailure?
            do {
                failure = try await send(Request(token: token, key: c.key, otp: c.otp))
            } catch {
                // URLSession hủy giữa chừng: có thể đã gửi.
                failure = SendFailure(APIError(kind: .invalidResponse))
            }
            // Đã đăng xuất hoặc đổi người trong lúc chờ: kết quả không còn thuộc về phiên này.
            guard command === c else { return unconfirmed }
            if failure?.maybeApplied == true { c.maybeSent = true }
            guard let error = failure?.error, !(error.code == "UNAUTHENTICATED" && c.maybeSent) else {
                await cleanUp(c.userId)
                completed = true
                reset()
                return .deleted
            }
            switch error.code {
            // Lần gửi đầu đã 401: phiên không dùng được nữa, chưa có gì chứng tỏ lệnh này đã xóa.
            case "UNAUTHENTICATED": return .unconfirmed(signedIn: false)
            case "TOKEN_EXPIRED":
                if refreshed { return unconfirmed }
                do { try await refresh(token) } catch { return unconfirmed }
                guard command === c else { return unconfirmed }
                refreshed = true
                continue
            case "OTP_INVALID": return notDeleted(.wrongCode(attemptsLeft: error.attemptsLeft))
            case "OTP_LOCKED": return notDeleted(.locked(seconds: error.retryAfterSec))
            default: break
            }
            switch error.reason {
            case "TENANT_HAS_ACTIVE_CLASSES": return notDeleted(.blocked(.classes))
            case "OWNER_HAS_STAFF": return notDeleted(.blocked(.staff))
            default: break
            }
            if error.status == 429 || error.status == 401 {
                // Bị chặn trước khi tới lệnh xóa: không nói gì về lần gửi trước.
                return c.maybeSent ? unconfirmed : notDeleted(.rejected)
            }
            if error.retryable {
                if lostOnce { return unconfirmed }
                lostOnce = true
                try? await Task.sleep(for: retryDelay)
                guard command === c else { return unconfirmed }
                continue
            }
            // Từng mất phản hồi mà nay nhận mã lạ hoặc rỗng thì không suy ra là chưa xóa.
            return c.maybeSent && error.code != "VALIDATION_FAILED" ? unconfirmed : notDeleted(.rejected)
        }
    }

    private var unconfirmed: DeletionResult { .unconfirmed(signedIn: tokens.load() != nil) }

    private func notDeleted(_ result: DeletionResult) -> DeletionResult {
        reset()
        return result
    }
}

struct DeleteAccountRequest: Encodable, Sendable { let otp: String }

extension AccountDeletion {
    static func live(
        api: APIClient, tokens: any TokenStore, userId: @escaping () -> String?, cleanUp: @escaping (String?) async -> Void
    ) -> AccountDeletion {
        AccountDeletion(
            send: {
                try await api.sendOnce(
                    "DELETE", "me", body: DeleteAccountRequest(otp: $0.otp), headers: ["Idempotency-Key": $0.key], token: $0.token, expected: 204
                )
            },
            tokens: tokens, refresh: { _ = try await api.refreshedToken(replacing: $0) }, userId: userId, cleanUp: cleanUp
        )
    }
}
