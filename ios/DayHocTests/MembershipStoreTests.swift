import Foundation
import os
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `MembershipStoreTest` bên Android.
/// US-0.11: đổi vai trò chỉ đổi vai trò đang mở trên máy và báo server, không đổi phiên đăng nhập.
/// `Idempotency-Key` của lệnh thêm vai trò phải giữ qua các lần thử lại sau lỗi mạng để không tạo
/// hai không gian giáo viên.
/// Ở phạm vi tệp để dùng được trong handler `@Sendable` của `MockServer` (static của kiểu `@MainActor` bị cô lập).
private let teacherJSON = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan"}"#
private let parentJSON = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"#

@MainActor
struct MembershipStoreTests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))
    private let defaults = UserDefaults(suiteName: UUID().uuidString)!

    private func makeStore(_ server: MockServer) -> MembershipStore {
        MembershipStore(api: server.makeClient(tokenStore: store), defaults: defaults)
    }

    /// Chờ lời báo `PUT /me/active-membership` chạy trong `Task` của `select` (máy chủ giả trả lời trễ 0,05 giây).
    private func settle() async throws {
        try await Task.sleep(for: .milliseconds(200))
    }

    @Test func selectSavesIdOnDeviceForNextLaunch() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON),\#(parentJSON)],"lastMembershipId":"m1"}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()

        store.select(store.items[1])
        try await settle()

        #expect(defaults.string(forKey: "active_membership_id") == "m2")
        #expect(server.requests(to: "me/active-membership").first?.jsonBody == ["membershipId": "m2"])
        #expect(store.active?.id == "m2")

        // Mở lại app: máy nhớ vai trò đã chọn (ưu tiên hơn lần dùng gần nhất trên server).
        let reopened = makeStore(server)
        try await reopened.load()
        #expect(reopened.active?.id == "m2")
    }

    @Test func revokedRoleReloadsAndLeavesIt() async throws {
        let body = OSAllocatedUnfairLock(initialState: #"{"items":[\#(teacherJSON),\#(parentJSON)],"lastMembershipId":"m2"}"#)
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships" ? Stub(json: body.withLock { $0 }) : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        let parent = try #require(store.active)
        #expect(parent.id == "m2")

        body.withLock { $0 = #"{"items":[\#(teacherJSON)],"lastMembershipId":"m1"}"# }
        // Lỗi khác không nói gì về vai trò.
        for e in [APIError(kind: .offline), APIError(kind: .http, status: 500, code: "X"), APIError(kind: .http, status: 403, code: "X")] {
            store.onRoleError(e)
        }
        try await settle()
        #expect(store.removed == nil)

        store.onRoleError(APIError(kind: .http, status: 404, code: "NOT_FOUND"))
        try await settle()
        #expect(store.active?.id == "m1")
        #expect(store.removed == parent)
    }

    @Test func selectingJustRevokedRoleAlsoLeavesIt() async throws {
        let body = OSAllocatedUnfairLock(initialState: #"{"items":[\#(teacherJSON),\#(parentJSON)],"lastMembershipId":"m1"}"#)
        let activeError = OSAllocatedUnfairLock<Stub?>(initialState: nil)
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(json: body.withLock { $0 })
                : activeError.withLock { $0 } ?? .noContent
        }
        let store = makeStore(server)
        try await store.load()
        let parent = store.items[1]

        body.withLock { $0 = #"{"items":[\#(teacherJSON)],"lastMembershipId":"m1"}"# }
        activeError.withLock { $0 = .error(404, "NOT_FOUND") }
        store.select(parent)
        try await settle()
        #expect(store.active?.id == "m1")
        #expect(store.removed == parent)
    }

    @Test func loadUsesLastMembershipIdWhenDeviceHasNoChoice() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON),\#(parentJSON)],"lastMembershipId":"m2"}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        #expect(store.active?.id == "m2")
    }

    @Test func loadPicksSingleMembership() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        #expect(store.active?.id == "m1")
    }

    @Test func addTeacherCreatesWorkspaceAndKeepsKeyOnRetry() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/workspaces":
                return attempts.withLock { n in
                    n += 1
                    return n == 1 ? .error(503, "SERVICE_UNAVAILABLE") : .noContent
                }
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        await #expect(throws: APIError.self) { try await store.addRole(Roles.teacher) }

        let created = try await store.addRole(Roles.teacher)

        #expect(created.id == "m1")
        let keys = server.requests(to: "workspaces").map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
        #expect(keys.count == 2)
        #expect(keys[0] == keys[1])
        #expect(store.active?.id == "m1")
    }

    @Test func addTeacherKeepsKeyWhenNewRoleNotVisible() async throws {
        let loads = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/workspaces":
                return .noContent
            case "/v1/me/memberships":
                // Lần tải đầu chưa thấy vai trò mới; bấm lại thì server phát lại kết quả của cùng khóa.
                let n = loads.withLock { n -> Int in
                    n += 1
                    return n
                }
                return Stub(status: 200, json: n == 1 ? #"{"items":[]}"# : #"{"items":[\#(teacherJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        await #expect(throws: APIError.self) { try await store.addRole(Roles.teacher) }

        _ = try await store.addRole(Roles.teacher)

        let keys = server.requests(to: "workspaces").map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
        #expect(keys[0] == keys[1])
    }

    @Test func addParentCallsMeRoles() async throws {
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/me/roles":
                return .noContent
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[\#(parentJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)

        let created = try await store.addRole(Roles.parent)

        #expect(created.id == "m2")
        #expect(server.requests(to: "me/roles").first?.jsonBody == ["role": "parent"])
        #expect(server.requests(to: "workspaces").isEmpty)
        #expect(store.active?.id == "m2")
    }

    @Test func conflictReloadsAndOpensExistingRole() async throws {
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/workspaces":
                return .error(409, "CONFLICT_STALE")
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)

        let created = try await store.addRole(Roles.teacher)

        #expect(created.id == "m1")
        #expect(server.requests(to: "workspaces").count == 1)
        #expect(store.active?.id == "m1")
    }

    @Test func hardRejectionResetsKeyForNextAttempt() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/workspaces":
                return attempts.withLock { n in
                    n += 1
                    return n == 1 ? .error(422, "VALIDATION_FAILED") : .noContent
                }
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        await #expect(throws: APIError.self) { try await store.addRole(Roles.teacher) }

        _ = try await store.addRole(Roles.teacher)

        let keys = server.requests(to: "workspaces").map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
        #expect(keys[0] != keys[1])
    }

    @Test func resetPendingAddClearsKey() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/workspaces":
                return attempts.withLock { n in
                    n += 1
                    return n == 1 ? .error(503, "SERVICE_UNAVAILABLE") : .noContent
                }
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        _ = try? await store.addRole(Roles.teacher)

        store.resetPendingAdd()
        _ = try await store.addRole(Roles.teacher)

        let keys = server.requests(to: "workspaces").map { $0.value(forHTTPHeaderField: "Idempotency-Key") }
        #expect(keys[0] != keys[1])
    }

    /// Lần tải nền của link mời 1 về muộn sau khi link 2 nhận xong: không ghi đè vai trò mới.
    @Test func lateLoadDoesNotOverwriteANewerOne() async throws {
        let loads = OSAllocatedUnfairLock(initialState: 0)
        let release = DispatchSemaphore(value: 0)
        let server = MockServer { request in
            guard request.url?.path == "/v1/me/memberships" else { return .noContent }
            let n = loads.withLock { n -> Int in
                n += 1
                return n
            }
            guard n == 1 else { return Stub(json: #"{"items":[\#(teacherJSON),\#(parentJSON)],"lastMembershipId":"m2"}"#) }
            release.wait()
            return Stub(json: #"{"items":[\#(teacherJSON)],"lastMembershipId":"m1"}"#)
        }
        let store = makeStore(server)
        let late = Task { try await store.load() }
        while loads.withLock({ $0 }) == 0 { try await Task.sleep(for: .milliseconds(10)) }
        try await store.load()
        store.select(store.items[1])

        release.signal()
        try await late.value

        #expect(store.items.map(\.id) == ["m1", "m2"])
        #expect(store.active?.id == "m2")
    }

    /// Đăng xuất trong lúc đang tải: kết quả của phiên cũ bị bỏ dù tác vụ không bị hủy.
    @Test func loadFinishingAfterClearIsDropped() async throws {
        let loads = OSAllocatedUnfairLock(initialState: 0)
        let release = DispatchSemaphore(value: 0)
        let server = MockServer { _ in
            loads.withLock { $0 += 1 }
            release.wait()
            return Stub(json: #"{"items":[\#(teacherJSON)]}"#)
        }
        let store = makeStore(server)
        let late = Task { try await store.load() }
        while loads.withLock({ $0 }) == 0 { try await Task.sleep(for: .milliseconds(10)) }
        store.clear()
        release.signal()
        try await late.value
        #expect(store.items.isEmpty && store.active == nil)
    }

    @Test func clearForgetsSessionRole() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        store.select(store.items[0])
        try await settle()

        store.clear()

        #expect(store.active == nil)
        #expect(store.items.isEmpty)
        #expect(defaults.string(forKey: "active_membership_id") == nil)
    }
}

/// Cùng ca kiểm thử với `MembershipZoneTest` bên Android (#24).
struct MembershipZoneTests {
    private let device = TimeZone(identifier: "Europe/Paris")!
    private func m(_ tz: String?) throws -> MembershipDTO {
        let field = tz.map { #","timezone":"\#($0)""# } ?? ""
        return try JSONDecoder().decode(MembershipDTO.self, from: Data(#"{"id":"m1","role":"tenant_owner","label":"GV","tenantId":"t1"\#(field)}"#.utf8))
    }

    @Test func picksTenantZoneElseDevice() throws {
        #expect(tenantTimeZone(try m("Asia/Ho_Chi_Minh"), device: device).identifier == "Asia/Ho_Chi_Minh")
        #expect(tenantTimeZone(try m(nil), device: device) == device)
        #expect(tenantTimeZone(try m("Not/AZone"), device: device) == device)
        #expect(tenantTimeZone(nil, device: device) == device)
    }

    /// Hôm nay của form lớp theo múi giờ tenant: 17:30Z ngày 9/11 là ngày 10/11 ở VN, dù máy ở múi giờ nào.
    @Test func calendarTodayUsesTenantDay() throws {
        let at = try #require(ISO8601DateFormatter().date(from: "2026-11-09T17:30:00Z"))
        #expect(isoDate(calendarToday(in: TimeZone(identifier: "Asia/Ho_Chi_Minh")!, now: at)) == "2026-11-10")
        #expect(isoDate(calendarToday(in: TimeZone(identifier: "UTC")!, now: at)) == "2026-11-09")
    }

    @Test func decodesMembershipsWithAndWithoutTimezone() throws {
        let json = #"{"items":[{"id":"a","role":"tenant_owner","label":"GV","tenantId":"t","timezone":"Asia/Ho_Chi_Minh","studentId":null},{"id":"b","role":"parent","label":"PH","tenantId":null,"timezone":null,"studentId":null},{"id":"c","role":"tenant_owner","label":"GV cũ","tenantId":"t"}],"lastMembershipId":null}"#
        let res = try JSONDecoder().decode(MembershipsDTO.self, from: Data(json.utf8))
        #expect(res.items.map(\.timezone) == ["Asia/Ho_Chi_Minh", nil, nil])
    }
}
