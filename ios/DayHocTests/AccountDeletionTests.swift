import Foundation
import Testing
@testable import DayHoc

func apiError(_ status: Int, _ code: String?, attemptsLeft: Int? = nil, retryAfterSec: Int? = nil, reason: String? = nil) -> APIError {
    var e = APIError(kind: .http, status: status, code: code, retryAfterSec: retryAfterSec)
    e.attemptsLeft = attemptsLeft
    e.reason = reason
    return e
}

let lostReply = APIError(kind: .offline)
let neverSent = {
    var e = APIError(kind: .offline)
    e.neverLeftDevice = true
    return e
}()

/// Trả lời lần lượt theo `replies`: lỗi, hoặc `nil` = 204. Hết kịch bản thì hỏng test.
@MainActor
final class FakeAccountAPI {
    var replies: [APIError?]
    private(set) var calls: [AccountDeletion.Request] = []
    var gate: AsyncGate?

    init(_ replies: [APIError?] = []) { self.replies = replies }

    func send(_ r: AccountDeletion.Request) async -> SendFailure? {
        calls.append(r)
        await gate?.wait()
        guard !replies.isEmpty else {
            Issue.record("gửi thừa một lần DELETE")
            return SendFailure(lostReply)
        }
        return replies.removeFirst().map(SendFailure.init)
    }
}

/// A9, D1-10, D1-22: chỉ báo đã xóa khi chắc chắn. Cùng ca kiểm thử với `AccountDeletionTest` bên Android.
@MainActor
final class AccountDeletionTests {
    private let tokens = InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt"))
    private var cleaned: [String?] = []
    private var user: String? = "u1"
    private var refresh: () throws -> Void = { Issue.record("không được làm mới phiên") }
    private var keys = 0

    private func make(_ replies: APIError?...) -> (FakeAccountAPI, AccountDeletion) {
        let api = FakeAccountAPI(replies)
        return (api, deletion { await api.send($0) })
    }

    private func deletion(_ send: @escaping (AccountDeletion.Request) async throws -> SendFailure?) -> AccountDeletion {
        AccountDeletion(
            send: send, tokens: tokens, refresh: { [unowned self] _ in try refresh() }, userId: { [unowned self] in user },
            cleanUp: { [unowned self] in cleaned.append($0) },
            newKey: { [unowned self] in
                keys += 1
                return "key-\(keys)"
            },
            retryDelay: .zero
        )
    }

    private var unauthenticated: APIError { apiError(401, "UNAUTHENTICATED") }

    @Test func noContentCleansThatUserAndReportsDeleted() async {
        let (api, d) = make(nil)
        #expect(await d.start(otp: "123456") == .deleted)
        #expect(api.calls == [.init(token: "at", key: "key-1", otp: "123456")])
        #expect(cleaned == ["u1"])
        #expect(!d.pending)
    }

    @Test func lostReplyResendsSameKey() async {
        let (api, d) = make(lostReply, nil)
        #expect(await d.start(otp: "123456") == .deleted)
        #expect(api.calls.count == 2)
        #expect(api.calls[0] == api.calls[1])
    }

    @Test func lostReplyThenUnauthenticatedMeansDeleted() async {
        let (_, d) = make(lostReply, unauthenticated)
        #expect(await d.start(otp: "123456") == .deleted)
        #expect(cleaned.count == 1)
    }

    @Test func firstReplyUnauthenticatedIsUnconfirmed() async {
        let (_, d) = make(unauthenticated)
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: false))
        #expect(cleaned.isEmpty)
    }

    @Test func neverLeftDeviceThenUnauthenticatedIsNotDeleted() async {
        let (_, d) = make(neverSent, unauthenticated)
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: false))
        #expect(cleaned.isEmpty)
    }

    @Test func lostTwiceKeepsKeyAndRecheckSendsSameCommand() async {
        let (api, d) = make(lostReply, lostReply, nil)
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(d.pending)
        #expect(cleaned.isEmpty)
        #expect(await d.resend() == .deleted)
        #expect(api.calls.count == 3)
        #expect(Set(api.calls.map(\.key)) == ["key-1"])
    }

    @Test func serverErrorsAreUnconfirmed() async {
        let (_, d) = make(apiError(500, "INTERNAL"), apiError(503, "SERVICE_UNAVAILABLE"))
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
    }

    @Test func inProgressIsNotReportedAsFailure() async {
        let (_, d) = make(lostReply, apiError(409, "IDEMPOTENCY_IN_PROGRESS"), unauthenticated)
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(await d.resend() == .deleted)
    }

    @Test func withoutTokenNothingIsResent() async {
        let (api, d) = make(lostReply, lostReply)
        _ = await d.start(otp: "123456")
        tokens.clear()
        #expect(await d.resend() == .unconfirmed(signedIn: false))
        #expect(api.calls.count == 2)
        #expect(cleaned.isEmpty)
    }

    @Test func expiredTokenRefreshesAndResendsSameKey() async {
        let (api, d) = make(apiError(401, "TOKEN_EXPIRED"), nil)
        refresh = { [tokens] in tokens.save(Tokens(accessToken: "at2", refreshToken: "rt2")) }
        #expect(await d.start(otp: "123456") == .deleted)
        #expect(api.calls.map(\.token) == ["at", "at2"])
        #expect(Set(api.calls.map(\.key)).count == 1)
    }

    @Test func refreshReplyLostIsUnconfirmedStillSignedIn() async {
        let (_, d) = make(apiError(401, "TOKEN_EXPIRED"))
        refresh = { throw lostReply }
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(cleaned.isEmpty)
    }

    @Test func lostThenRefreshRejectedIsUnconfirmedSignedOut() async {
        let (_, d) = make(lostReply, apiError(401, "TOKEN_EXPIRED"))
        refresh = { [tokens] in
            tokens.clear()
            throw apiError(401, "UNAUTHENTICATED")
        }
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: false))
        #expect(cleaned.isEmpty)
        #expect(d.pending)
    }

    @Test func wrongCodeDropsKeySoNextUsesNewKey() async {
        let (api, d) = make(apiError(401, "OTP_INVALID", attemptsLeft: 3), apiError(401, "OTP_INVALID"), nil)
        #expect(await d.start(otp: "111111") == .wrongCode(attemptsLeft: 3))
        #expect(!d.pending)
        #expect(await d.start(otp: "222222") == .wrongCode(attemptsLeft: nil))
        #expect(await d.start(otp: "333333") == .deleted)
        #expect(api.calls.map(\.key) == ["key-1", "key-2", "key-3"])
    }

    @Test func lostThenWrongCodeMeansNotDeleted() async {
        let (_, d) = make(lostReply, apiError(401, "OTP_INVALID"))
        #expect(await d.start(otp: "123456") == .wrongCode(attemptsLeft: nil))
        #expect(cleaned.isEmpty)
        #expect(!d.pending)
    }

    @Test func lockClassesStaffAndOtherRejections() async {
        let (_, d) = make(
            apiError(429, "OTP_LOCKED", retryAfterSec: 900),
            apiError(409, "CONFLICT_STALE", reason: "TENANT_HAS_ACTIVE_CLASSES"),
            apiError(409, "CONFLICT_STALE", reason: "OWNER_HAS_STAFF"),
            apiError(422, "VALIDATION_FAILED"),
            apiError(429, "RATE_LIMITED")
        )
        #expect(await d.start(otp: "1") == .locked(seconds: 900))
        #expect(await d.start(otp: "1") == .blocked(.classes))
        #expect(await d.start(otp: "1") == .blocked(.staff))
        #expect(await d.start(otp: "1") == .rejected)
        #expect(await d.start(otp: "1") == .rejected)
        #expect(!d.pending)
        #expect(cleaned.isEmpty)
    }

    @Test func lostThenRateLimitedIsStillUnconfirmed() async {
        let (_, d) = make(lostReply, apiError(429, "RATE_LIMITED"))
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(d.pending)
    }

    @Test func signingOutWhileWaitingDoesNotCleanTheNextUser() async {
        let (api, d) = make(nil)
        let gate = AsyncGate()
        api.gate = gate
        let result = Task { await d.start(otp: "123456") }
        while api.calls.isEmpty { await Task.yield() }
        d.reset()
        user = "u2"
        await gate.open()
        #expect(await result.value == .unconfirmed(signedIn: true))
        #expect(cleaned.isEmpty)
    }

    @Test func closingScreenMidwayStillFinishesAndCleans() async {
        let (api, d) = make(nil)
        let gate = AsyncGate()
        api.gate = gate
        let screen = Task { await d.start(otp: "123456") }
        while api.calls.isEmpty { await Task.yield() }
        screen.cancel()
        await gate.open()
        _ = await screen.value
        #expect(cleaned == ["u1"])
    }

    @Test(arguments: [(404, nil), (403, "FORBIDDEN"), (409, "IDEMPOTENCY_KEY_REUSED"), (409, "CONFLICT_STALE")] as [(Int, String?)])
    func lostThenOddCodeIsStillUnconfirmed(status: Int, code: String?) async {
        let (_, d) = make(lostReply, apiError(status, code))
        #expect(await d.start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(d.pending)
    }

    @Test func lostThenValidationErrorIsRejected() async {
        let (_, d) = make(lostReply, apiError(422, "VALIDATION_FAILED"))
        #expect(await d.start(otp: "123456") == .rejected)
    }

    // MARK: Qua APIClient (server giả)

    private func overNetwork(_ client: APIClient) -> AccountDeletion {
        AccountDeletion.live(api: client, tokens: tokens, userId: { "u1" }, cleanUp: { [unowned self] in cleaned.append($0) })
    }

    /// Trang chặn mạng, proxy: 200 hay chuyển hướng không phải là đã xóa.
    @Test(arguments: [Stub(status: 200, json: "<html>"), Stub(status: 302, location: "/v1/other"), Stub(status: 307, location: "/v1/other")])
    func okAndRedirectsAreNotDeletedAndNotFollowed(odd: Stub) async {
        let server = MockServer { $0.url?.path == "/v1/me" ? odd : .noContent }
        #expect(await overNetwork(server.makeClient(tokenStore: tokens)).start(otp: "123456") == .unconfirmed(signedIn: true))
        #expect(server.requests.count == 2)
        #expect(server.requests(to: "me").count == 2)
        #expect(cleaned.isEmpty)
    }

    /// 401 `OTP_INVALID` không kéo theo làm mới phiên và gửi lại: mỗi lần gửi tốn một lượt nhập.
    @Test func wrongCodeSendsExactlyOneDelete() async throws {
        let server = MockServer { _ in .error(401, "OTP_INVALID", attemptsLeft: 4) }
        #expect(await overNetwork(server.makeClient(tokenStore: tokens)).start(otp: "123456") == .wrongCode(attemptsLeft: 4))
        #expect(server.requests.count == 1)
        let sent = try #require(server.requests.first)
        #expect(sent.httpMethod == "DELETE")
        #expect(sent.url?.path == "/v1/me")
        #expect(sent.value(forHTTPHeaderField: "Authorization") == "Bearer at")
        #expect(UUID(uuidString: sent.value(forHTTPHeaderField: "Idempotency-Key") ?? "") != nil)
        #expect(sent.jsonBody == ["otp": "123456"])
    }

    @Test func refreshRejectedOverNetworkIsNotDeletedThenNoContentIs() async {
        let expired = MockServer { $0.url?.path == "/v1/me" ? .error(401, "TOKEN_EXPIRED") : .error(401, "UNAUTHENTICATED") }
        #expect(await overNetwork(expired.makeClient(tokenStore: tokens)).start(otp: "123456") == .unconfirmed(signedIn: false))
        #expect(cleaned.isEmpty)
        #expect(tokens.load() == nil)

        tokens.save(Tokens(accessToken: "at", refreshToken: "rt"))
        let ok = MockServer { _ in .noContent }
        #expect(await overNetwork(ok.makeClient(tokenStore: tokens)).start(otp: "123456") == .deleted)
    }
}
