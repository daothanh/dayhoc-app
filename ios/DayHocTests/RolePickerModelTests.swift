import Foundation
import os
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `RolePickerViewModelTest` bên Android.
/// US-0.10 AC2, [T01c]: vai trò đã có thì mở luôn, chưa có thì tạo (Giáo viên tạo không gian;
/// Phụ huynh, Học sinh thêm vai trò) rồi mở.
/// Ở phạm vi tệp để dùng được trong handler `@Sendable` của `MockServer` (static của kiểu `@MainActor` bị cô lập).
private let teacherJSON = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan"}"#
private let parentJSON = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"#
private let studentJSON = #"{"id":"m3","role":"student","label":"Học sinh"}"#

@MainActor
struct RolePickerModelTests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))

    private func makeStore(_ server: MockServer) -> MembershipStore {
        MembershipStore(api: server.makeClient(tokenStore: store), defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    @Test func ownedRoleOpensWithoutCreating() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON)]}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        var opened: MembershipDTO?
        let model = RolePickerModel(store: store) { opened = $0 }

        #expect(model.owned == [Roles.teacher])
        model.select(Roles.teacher)
        await model.proceed()
        try await Task.sleep(for: .milliseconds(200))

        #expect(opened?.id == "m1")
        #expect(!model.busy)
        #expect(server.requests(to: "workspaces").isEmpty)
        #expect(server.requests(to: "me/active-membership").count == 1)
    }

    @Test func unownedRoleIsCreatedThenOpened() async throws {
        let loads = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/me/roles":
                return .noContent
            case "/v1/me/memberships":
                // Lần tải đầu chưa có vai trò; sau khi POST /me/roles, server trả vai trò mới.
                let n = loads.withLock { n -> Int in
                    n += 1
                    return n
                }
                return Stub(status: 200, json: n == 1 ? #"{"items":[]}"# : #"{"items":[\#(parentJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        try await store.load()
        var opened: MembershipDTO?
        let model = RolePickerModel(store: store) { opened = $0 }
        model.select(Roles.parent)

        await model.proceed()

        #expect(opened?.id == "m2")
        #expect(server.requests(to: "me/roles").first?.jsonBody == ["role": "parent"])
    }

    @Test func addRoleFailureReportsAndDoesNotOpen() async throws {
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/me/roles":
                return .error(422, "VALIDATION_FAILED")
            case "/v1/me/memberships":
                return Stub(status: 200, json: #"{"items":[]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        try await store.load()
        var opened: MembershipDTO?
        let model = RolePickerModel(store: store) { opened = $0 }

        model.select(Roles.parent)
        await model.proceed()

        #expect(model.failed)
        #expect(opened == nil)
        #expect(!model.busy)

        // Màn hình báo xong thì hạ cờ để lần sau hiện lại.
        model.failed = false
        #expect(!model.failed)
    }

    /// D1-14: người mới, và giáo viên mở "Thêm vai trò", không thấy Học sinh.
    @Test(arguments: ["", teacherJSON])
    func studentIsHiddenWhenNotOwned(items: String) async throws {
        let store = makeStore(MockServer { _ in Stub(status: 200, json: #"{"items":[\#(items)]}"#) })
        try await store.load()

        #expect(RolePickerModel(store: store) { _ in }.roles == [Roles.teacher, Roles.parent])
    }

    @Test func ownedStudentIsShownAndOpensWithoutCreating() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/me/memberships"
                ? Stub(status: 200, json: #"{"items":[\#(teacherJSON),\#(studentJSON)]}"#)
                : .noContent
        }
        let store = makeStore(server)
        try await store.load()
        var opened: MembershipDTO?
        let model = RolePickerModel(store: store) { opened = $0 }

        #expect(model.roles == [Roles.teacher, Roles.parent, Roles.student])
        model.select(Roles.student)
        await model.proceed()

        #expect(opened?.id == "m3")
        #expect(server.requests(to: "me/roles").isEmpty)
        #expect(server.requests(to: "workspaces").isEmpty)
    }

    /// Danh sách vai trò tới sau khi màn đã dựng: thẻ Học sinh vẫn phải hiện.
    @Test func rolesFollowStoreAfterPickerIsCreated() async throws {
        let store = makeStore(MockServer { _ in Stub(status: 200, json: #"{"items":[\#(studentJSON)]}"#) })
        let model = RolePickerModel(store: store) { _ in }
        #expect(!model.roles.contains(Roles.student))

        try await store.load()

        #expect(model.roles.contains(Roles.student))
    }

    @Test func busyProceedDoesNotSubmitAgain() async throws {
        let loads = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/me/roles":
                return .noContent
            case "/v1/me/memberships":
                let n = loads.withLock { n -> Int in
                    n += 1
                    return n
                }
                return Stub(status: 200, json: n == 1 ? #"{"items":[]}"# : #"{"items":[\#(parentJSON)]}"#)
            default:
                return .noContent
            }
        }
        let store = makeStore(server)
        try await store.load()
        let model = RolePickerModel(store: store) { _ in }
        model.select(Roles.parent)

        let first = Task { await model.proceed() }
        try await Task.sleep(for: .milliseconds(20))
        await model.proceed()
        await first.value

        #expect(server.requests(to: "me/roles").count == 1)
    }
}
