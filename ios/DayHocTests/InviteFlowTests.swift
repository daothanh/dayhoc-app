import Foundation
import os
import Testing
@testable import DayHoc

private let link = "https://dayhoc.app/i/#t=tok1"
private let teacher = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"}"#
private let parent = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"#
/// 410: sai, hết hạn, đã dùng, bị thu hồi.
private let gone = APIError(kind: .http, status: 410, code: "INVITE_INVALID")
/// Chắc chắn chưa rời máy.
private let unsent = APIError(URLError(.cannotFindHost))
private let lost = APIError(URLError(.networkConnectionLost))

/// APP-5 (E1–E6): link mời → thẻ → Kết nối → đồng ý nếu cần → nhận → mở vai trò Phụ huynh. Cùng ca với `InviteFlowTest` bên Android.
@MainActor
struct InviteFlowTests {
    private let source = FakeParentSource()
    /// Server đã có vai trò Phụ huynh chưa, và `GET /me/memberships` có lỗi không.
    private let hasParent = OSAllocatedUnfairLock(initialState: false)
    private let rolesFail = OSAllocatedUnfairLock(initialState: false)
    private let selected = OSAllocatedUnfairLock<String?>(initialState: nil)
    private let store: MembershipStore

    init() {
        let server = MockServer { [hasParent, rolesFail] request in
            guard request.url?.path == "/v1/me/memberships" else { return .noContent }
            if rolesFail.withLock({ $0 }) { return Stub(failure: URLError(.notConnectedToInternet)) }
            return Stub(json: #"{"items":[\#(hasParent.withLock { $0 } ? "\(teacher),\(parent)" : teacher)],"lastMembershipId":"m1"}"#)
        }
        store = MembershipStore(
            api: server.makeClient(tokenStore: InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))), defaults: UserDefaults(suiteName: UUID().uuidString)!
        )
        accepts()
    }

    /// Như server: nhận xong mới có vai trò Phụ huynh. `error`: nhận xong rồi mất phản hồi.
    private func accepts(then error: APIError? = nil) {
        source.redeem = { [hasParent] _ in
            hasParent.withLock { $0 = true }
            if let error { throw error }
            return InviteAcceptedDTO(membershipId: "m2", studentId: "st1", studentName: "Nguyễn Nam")
        }
    }

    private func rejects(_ error: APIError) { source.redeem = { _ in throw error } }

    private func flow() async throws -> InviteFlow {
        try await store.load()
        return InviteFlow(source: source, memberships: store) { [selected] id in selected.withLock { $0 = id } }
    }

    /// Chờ việc đang chạy xong.
    private func settle(_ f: InviteFlow) async {
        for _ in 0..<1000 where f.state?.loading == true || f.state?.connecting == true { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func load(_ f: InviteFlow) async {
        f.load()
        await settle(f)
    }

    private func connect(_ f: InviteFlow) async {
        f.connect()
        await settle(f)
    }

    private func card() async throws -> InviteFlow {
        let f = try await flow()
        f.open(link)
        await load(f)
        #expect(f.state?.phase == .card)
        return f
    }

    private var roles: [String] { store.items.map(\.role) }

    @Test func strangeLinkIgnoredOwnLinkWaitsForScreen() async throws {
        let f = try await flow()
        #expect(!f.open("https://evil.app/i/#t=tok1"))
        #expect(!f.open(nil))
        #expect(f.state == nil)

        #expect(f.open(link))
        // Chưa đăng nhập: chỉ giữ lời mời.
        #expect(f.state?.phase == .loading)
        #expect(source.calls.isEmpty)

        await load(f)
        #expect(f.state?.preview?.teacherName == "Cô Minh Hạnh")
        #expect(source.calls == ["preview:tok1"])
        #expect(store.active?.id == "m1")
    }

    @Test func connectOpensParentRoleAndSelectsNewChild() async throws {
        let f = try await card()
        let opened = OSAllocatedUnfairLock<String?>(initialState: nil)
        f.onConnected = { name in opened.withLock { $0 = name } }
        f.connect()
        #expect(f.state?.connecting == true)
        f.connect()
        await settle(f)
        #expect(source.inviteKeys.count == 1, "bấm hai lần chỉ gửi một")
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(opened.withLock { $0 } == "Nguyễn Nam")
        #expect(selected.withLock { $0 } == "st1")
        #expect(store.active?.id == "m2")
        f.close()
        #expect(f.state == nil)
    }

    @Test func missingToken410And422AreUnusableWithoutNewRole() async throws {
        let f = try await flow()
        f.open("https://dayhoc.app/i/")
        #expect(f.state?.phase == .invalid)
        await load(f)
        #expect(source.calls.isEmpty)

        for e in [gone, APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")] {
            f.close()
            source.preview = { _ in throw e }
            f.open(link)
            await load(f)
            #expect(f.state?.phase == .invalid)
        }
        #expect(roles == [Roles.teacher])
        #expect(store.active?.id == "m1")
    }

    @Test func expiredWhenConnecting() async throws {
        let f = try await card()
        rejects(gone)
        await connect(f)
        #expect(f.state?.phase == .invalid)
        #expect(roles == [Roles.teacher])
    }

    @Test func offlinePreviewKeepsInviteAndRetries() async throws {
        let f = try await flow()
        source.preview = { _ in throw APIError(kind: .offline) }
        f.open(link)
        await load(f)
        #expect(f.state?.phase == .failed)
        #expect(f.state?.previewError == .offline)

        source.preview = { _ in throw APIError(kind: .http, status: 429, code: "RATE_LIMITED") }
        f.load()
        #expect(f.state?.loading == true)
        #expect(f.state?.phase == .failed, "giữ màn khi thử lại")
        await settle(f)
        #expect(f.state?.previewError == .rateLimited)

        source.preview = { _ in InvitePreviewDTO(teacherName: "Cô Lan", studentGivenName: "Nam", expiresAt: "2026-12-30T10:30:00Z") }
        await load(f)
        #expect(f.state?.phase == .card)
        #expect(f.state?.loading == false)
    }

    @Test func notSentIsNotConnectedLostReplyIsUnsureSameKey() async throws {
        let f = try await card()
        rejects(unsent)
        await connect(f)
        #expect(f.state?.error == .notConnected)

        accepts(then: lost)
        await connect(f)
        #expect(f.state?.error == .unsure)
        #expect(f.state?.phase == .card)

        // Lần sau chắc chắn chưa đi, nhưng lần trước vẫn có thể đã xong.
        rejects(unsent)
        await connect(f)
        #expect(f.state?.error == .unsure)

        accepts()
        await connect(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(source.inviteKeys.count == 4)
        #expect(Set(source.inviteKeys).count == 1)
    }

    @Test func serverErrorAndInProgressAreUnsureRateLimitIsNot() async throws {
        let f = try await card()
        rejects(APIError(kind: .http, status: 429, code: "RATE_LIMITED"))
        await connect(f)
        #expect(f.state?.error == .rateLimited)
        rejects(unsent)
        await connect(f)
        #expect(f.state?.error == .notConnected)
        rejects(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS"))
        await connect(f)
        #expect(f.state?.error == .unsure)
    }

    /// Gửi lại quá 10 phút server trả `CONFLICT_STALE`: đã nhận từ trước.
    @Test func conflictStaleMeansAlreadyAccepted() async throws {
        let f = try await card()
        accepts(then: lost)
        await connect(f)
        rejects(APIError(kind: .http, status: 409, code: "CONFLICT_STALE"))
        await connect(f)
        #expect(f.state?.connected == "Nam")
        #expect(store.active?.id == "m2")
    }

    @Test func acceptedButRolesNotLoadedOnlyReopens() async throws {
        let f = try await card()
        rolesFail.withLock { $0 = true }
        await connect(f)
        #expect(f.state?.error == .notOpened)
        #expect(f.state?.connected == nil)
        #expect(store.active?.id == "m1")

        rolesFail.withLock { $0 = false }
        await connect(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(source.inviteKeys.count == 1)
    }

    @Test func existingParentRoleOpensEvenIfReloadFails() async throws {
        hasParent.withLock { $0 = true }
        let f = try await card()
        rolesFail.withLock { $0 = true }
        await connect(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(store.active?.id == "m2")
    }

    @Test func consentThenAcceptsWithSameKey() async throws {
        let f = try await card()
        rejects(consentRequired("v1"))
        await connect(f)
        #expect(f.state?.phase == .consent)
        #expect(f.state?.termsVersion == "v1")
        #expect(f.state?.connecting == false)

        accepts()
        f.agree()
        f.agree()
        await settle(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(source.keys.count == 1)
        #expect(Set(source.inviteKeys).count == 1)
    }

    @Test func decliningConsentReturnsToCardWithoutError() async throws {
        let f = try await card()
        rejects(consentRequired())
        await connect(f)
        f.declineConsent()
        #expect(f.state?.phase == .card)
        #expect(f.state?.error == nil)
        #expect(source.keys.isEmpty)
        #expect(roles == [Roles.teacher])
        f.close()
        #expect(store.active?.id == "m1")
    }

    @Test func consentOfflineKeepsKeyExpiredAfterConsentIsUnusable() async throws {
        let f = try await card()
        rejects(consentRequired())
        await connect(f)
        source.accept = { throw APIError(kind: .offline) }
        f.agree()
        await settle(f)
        #expect(f.state?.consentError == .network)
        #expect(f.state?.phase == .consent)

        source.accept = {}
        rejects(gone)
        f.agree()
        await settle(f)
        #expect(f.state?.phase == .invalid)
        #expect(source.keys.count == 2 && Set(source.keys).count == 1)
        #expect(roles == [Roles.teacher])
    }

    @Test func newTermsVersionMustBeReadAgain() async throws {
        let f = try await card()
        rejects(consentRequired("v1"))
        await connect(f)
        source.accept = { throw APIError(kind: .http, status: 409, code: "CONFLICT_STALE") }
        source.status = { ConsentStatusDTO(currentTermsVersion: "v2") }
        f.agree()
        await settle(f)
        #expect(f.state?.consentError == .stale)
        #expect(f.state?.termsVersion == "v2")
    }

    @Test func sessionEndKeepsInviteAndKeyDropsOldError() async throws {
        let f = try await card()
        rejects(lost)
        await connect(f)
        f.sessionEnded()
        #expect(f.state?.phase == .card)
        #expect(f.state?.error == nil)
        accepts()
        await connect(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        #expect(Set(source.inviteKeys).count == 1)
    }

    /// Chỉ có ở iOS: hết phiên đúng lúc đang nhận thì kết quả về muộn không đổi vai trò của người đăng nhập sau.
    @Test func sessionEndWhileConnectingDropsLateResult() async throws {
        let f = try await card()
        f.connect()
        f.sessionEnded()
        store.clear()
        try await Task.sleep(for: .milliseconds(200))
        #expect(f.state?.connecting == false)
        #expect(f.state?.connected == nil)
        #expect(store.active == nil)
        #expect(selected.withLock { $0 } == nil)
    }

    @Test func sessionEndAfterAcceptDropsInvite() async throws {
        let f = try await card()
        rolesFail.withLock { $0 = true }
        await connect(f)
        f.sessionEnded()
        #expect(f.state == nil)
    }

    @Test func sameLinkKeepsCardOtherLinkReplacesCardAndKey() async throws {
        let f = try await card()
        rejects(APIError(kind: .offline))
        await connect(f)
        f.open(link)
        #expect(f.state?.phase == .card)
        await connect(f)

        let before = f.state?.id
        f.open("https://dayhoc.app/i/#t=tok2")
        #expect(f.state?.phase == .loading)
        #expect(f.state?.id != before, "màn tải thẻ mới theo id")
        await load(f)
        await connect(f)
        #expect(source.calls.last == "acceptInvite:tok2")
        #expect(source.inviteKeys[0] == source.inviteKeys[1])
        #expect(source.inviteKeys[0] != source.inviteKeys[2])
    }

    @Test func latePreviewDoesNotOverwriteNewLink() async throws {
        let f = try await flow()
        let slow = TestGate()
        source.preview = { token in
            if token == "tok1" { await slow.wait() }
            return InvitePreviewDTO(teacherName: "Cô \(token)", studentGivenName: "Nam", expiresAt: "2026-12-30T10:30:00Z")
        }
        f.open(link)
        f.load()
        for _ in 0..<500 where source.calls.isEmpty { try await Task.sleep(for: .milliseconds(2)) }
        f.open("https://dayhoc.app/i/#t=tok2")
        await load(f)
        slow.open()
        try await Task.sleep(for: .milliseconds(50))
        #expect(f.state?.preview?.teacherName == "Cô tok2")
    }

    @Test func linkDuringConnectWaitsItsTurn() async throws {
        let f = try await card()
        f.connect()
        f.open("https://dayhoc.app/i/#t=tok2")
        // Đang kết nối thì chưa đóng được: chưa biết kết quả.
        f.close()
        await settle(f)
        #expect(f.state?.connected == "Nguyễn Nam")
        f.close()
        #expect(f.state?.phase == .loading)
        await load(f)
        #expect(source.calls.last == "preview:tok2")
    }

    @Test func closingWhileUnsureReloadsRolesWithoutSwitching() async throws {
        let f = try await card()
        accepts(then: lost)
        await connect(f)
        f.close()
        #expect(f.state == nil)
        for _ in 0..<500 where roles.count == 1 { try await Task.sleep(for: .milliseconds(5)) }
        #expect(roles == [Roles.teacher, Roles.parent])
        #expect(store.active?.id == "m1")
    }

    @Test func stateNeverHoldsToken() async throws {
        let f = try await flow()
        f.open("https://dayhoc.app/i/#t=bimat")
        #expect(!String(reflecting: f.state).contains("bimat"))
        await load(f)
        #expect(!String(reflecting: f.state).contains("bimat"))
    }
}
