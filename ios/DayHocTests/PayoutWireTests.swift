import Foundation
import os
import Testing
@testable import DayHoc

/// Qua `APIClient` thật, server giả. Cùng ca kiểm thử với `PayoutWireTest` bên Android.
@MainActor
struct PayoutWireTests {
    private let tokens = InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt"))
    private let create = PayoutWrite.create(CreatePayoutRequest(id: "i", bankBin: "970436", accountNo: "0123456", accountName: "LAN", otpCode: "123456"))

    private func sender(_ client: APIClient) -> PayoutSender {
        let api = PayoutAPI(api: client)
        return PayoutSender(
            tokens: tokens, refresh: { _ = try await client.refreshedToken(replacing: $0) }, write: { try await api.send($0, key: $1, token: $2) }
        )
    }

    @Test func wrongCodeIsSentOnceWithoutRefreshing() async throws {
        let body = OSAllocatedUnfairLock<[String: String]>(initialState: [:])
        let server = MockServer { r in
            let sent = r.jsonBody
            body.withLock { $0 = sent }
            return .error(401, "OTP_INVALID", attemptsLeft: 4)
        }
        let command = PayoutCommand(op: .add(id: "i"), write: create)
        let result = await sender(server.makeClient(tokenStore: tokens)).send(command)
        guard case .refused(let error) = result else {
            Issue.record("phải bị từ chối: \(result)")
            return
        }
        #expect(error.attemptsLeft == 4)
        let sent = try #require(server.requests.single)
        #expect(sent.httpMethod == "POST")
        #expect(sent.url?.path == "/v1/payout-accounts")
        #expect(sent.value(forHTTPHeaderField: "Authorization") == "Bearer at")
        #expect(sent.value(forHTTPHeaderField: "Idempotency-Key") == command.key)
        #expect(command.key.count == 36)
        #expect(body.withLock { $0 } == ["id": "i", "bankBin": "970436", "accountNo": "0123456", "accountName": "LAN", "otpCode": "123456"])
    }

    @Test func expiredTokenRefreshesOnceAndKeepsKey() async {
        let server = MockServer { r in
            if r.url?.path == "/v1/auth/refresh" { return Stub(status: 200, json: #"{"access_token":"at2","refresh_token":"rt2"}"#) }
            return r.value(forHTTPHeaderField: "Authorization") == "Bearer at2" ? Stub(status: 201, json: "{}") : .error(401, "TOKEN_EXPIRED")
        }
        #expect(await sender(server.makeClient(tokenStore: tokens)).send(PayoutCommand(op: .add(id: "i"), write: create)) == .done)
        let sent = server.requests(to: "payout-accounts")
        #expect(sent.count == 2)
        #expect(Set(sent.map { $0.value(forHTTPHeaderField: "Idempotency-Key") }).count == 1)
    }

    @Test func onlyChangedFieldsAreSentAndCodelessDeleteHasEmptyBody() async throws {
        let bodies = OSAllocatedUnfairLock<[[String: String]]>(initialState: [])
        let server = MockServer { r in
            let body = r.jsonBody
            bodies.withLock { $0.append(body) }
            return r.httpMethod == "DELETE" ? .noContent : Stub(status: 200, json: #"{"id":"a"}"#)
        }
        let sender = sender(server.makeClient(tokenStore: tokens))
        #expect(await sender.send(PayoutCommand(op: .edit(payout1), write: .update(id: "a1", UpdatePayoutRequest(accountName: "LAN")))) == .done)
        #expect(await sender.send(PayoutCommand(op: .delete(payout2, successor: nil, last: false), write: .delete(id: "a2", DeletePayoutRequest()))) == .done)
        #expect(bodies.withLock { $0 } == [["accountName": "LAN"], [:]])
        #expect(server.requests.map { "\($0.httpMethod ?? "") \($0.url?.path ?? "")" } == ["PATCH /v1/payout-accounts/a1", "DELETE /v1/payout-accounts/a2"])
        #expect(try String(decoding: JSONEncoder().encode(DeletePayoutRequest()), as: UTF8.self) == "{}")
        #expect(try String(decoding: JSONEncoder().encode(UpdatePayoutRequest(isPrimary: true)), as: UTF8.self) == #"{"isPrimary":true}"#)
    }

    /// Trang chặn mạng trả 200 không phải là đã lưu.
    @Test func successOtherThanExpectedIsUnknown() async {
        let server = MockServer { _ in Stub(status: 200, json: "<html>") }
        #expect(await sender(server.makeClient(tokenStore: tokens)).send(PayoutCommand(op: .add(id: "i"), write: create)) == .unknown)
    }

    @Test func listAndCatalogTolerateNewAndMissingFieldsAndCatalogLoadsOnce() async throws {
        let bankCalls = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { r in
            if r.url?.path == "/v1/payout-accounts" {
                return Stub(status: 200, json: #"""
                {"items":[{"id":"a","bankBin":"970436","accountNoMasked":"******6789","accountName":"LAN","isPrimary":true,"moi":1},
                {"id":"b","bankBin":"1","accountNoMasked":"******1","accountName":"B"}]}
                """#)
            }
            let n = bankCalls.withLock { calls in
                calls += 1
                return calls
            }
            return n == 1 ? Stub(status: 500, json: "{}")
                : Stub(status: 200, json: #"{"items":[{"bin":"970436","shortName":"Vietcombank","name":"N","transferSupported":true,"moi":1},{"bin":"1"}]}"#)
        }
        let client = server.makeClient(tokenStore: tokens)
        let items = try await PayoutAPI(api: client).list()
        #expect(items.first == PayoutAccountDTO(id: "a", bankBin: "970436", accountNoMasked: "******6789", accountName: "LAN", isPrimary: true))
        #expect(items.last?.isPrimary == false)
        let catalog = BankCatalog(api: client)
        #expect((try? await catalog.get()) == nil)
        #expect(try await catalog.get().count == 2)
        #expect(try await catalog.get()[1].transferSupported == false)
        #expect(bankCalls.withLock { $0 } == 2)
    }

    @Test func payoutCodeUsesItsOwnPurpose() async throws {
        let purpose = OSAllocatedUnfairLock<String?>(initialState: nil)
        let server = MockServer { r in
            let sent = r.jsonBody["purpose"]
            purpose.withLock { $0 = sent }
            return .noContent
        }
        try await AuthRepository(api: server.makeClient(tokenStore: tokens), tokenStore: tokens).sendPayoutOtp(email: "lan@example.com")
        #expect(purpose.withLock { $0 } == "payout_account")
    }
}
