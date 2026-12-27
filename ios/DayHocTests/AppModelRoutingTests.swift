import Foundation
import Security
import os
import Testing
@testable import DayHoc

/// Điều hướng gốc khi mở app với phiên có sẵn: giáo viên còn bước onboarding dở thì phải vào onboarding
/// chứ không dừng ở màn chính. Đây là điểm UI test onboarding dựa vào.
@MainActor
struct AppModelRoutingTests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))

    private static let memberships = #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"}],"lastMembershipId":"m1"}"#
    private static let onboardingPending = #"{"steps":[{"step":"create_class","status":"pending"},{"step":"add_students","status":"pending"},{"step":"set_schedule","status":"pending"}],"currentStep":"create_class"}"#

    private func makeModel(_ handler: @escaping @Sendable (URLRequest) -> Stub) -> AppModel {
        // `AppModel` dùng `UserDefaults.standard`: bỏ vai trò mà lần chạy trước đã chọn.
        UserDefaults.standard.removeObject(forKey: "active_membership_id")
        let server = MockServer(handler: handler)
        let api = server.makeClient(tokenStore: store)
        return AppModel(env: AppEnvironment(api: api, tokenStore: store))
    }

    private func name(_ route: AppModel.Route) -> String {
        switch route {
        case .launching: "launching"
        case .login: "login"
        case .rolePicker: "rolePicker"
        case .teacher: "teacher"
        case .onboarding: "onboarding"
        case .parent: "parent"
        case .student: "student"
        case .failed: "failed"
        }
    }

    @Test func teacherWithPendingOnboardingOpensOnboarding() async {
        let memberships = Self.memberships
        let pending = Self.onboardingPending
        let model = makeModel { request in
            switch request.url?.path {
            case "/v1/me/memberships": Stub(status: 200, json: memberships)
            case "/v1/onboarding": Stub(status: 200, json: pending)
            default: Stub(status: 200, json: "{}")
            }
        }

        await model.start()

        #expect(name(model.route) == "onboarding", "route thực tế: \(name(model.route))")
    }

    /// D1-14: mở lại app từ đầu mà tải vai trò lỗi thì không hiện màn chọn vai trò thiếu Học sinh;
    /// tải lại được, chưa rõ vai trò dùng gần nhất, thì màn chọn có thẻ Học sinh.
    @Test func coldStartNeverHidesOwnedStudent() async {
        let online = OSAllocatedUnfairLock(initialState: false)
        let model = makeModel { request in
            guard request.url?.path == "/v1/me/memberships" else { return Stub(status: 200, json: "{}") }
            guard online.withLock({ $0 }) else { return .error(503, "UNAVAILABLE") }
            return Stub(status: 200, json: #"{"items":[{"id":"m1","role":"tenant_owner","label":"A","tenantId":"t1"},{"id":"m3","role":"student","label":"Học sinh"}],"lastMembershipId":null}"#)
        }

        await model.start()
        #expect(name(model.route) == "failed")

        online.withLock { $0 = true }
        await model.retry()

        guard case .rolePicker(let picker) = model.route else {
            Issue.record("route thực tế: \(name(model.route))")
            return
        }
        #expect(picker.roles.contains(Roles.student))
    }

    /// #24: vào không gian giáo viên thì Hôm nay dùng múi giờ tenant của vai trò.
    @Test func teacherSpaceUsesTenantTimeZone() async {
        let memberships = #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Tokyo"}],"lastMembershipId":"m1"}"#
        let model = makeModel { request in
            request.url?.path == "/v1/me/memberships" ? Stub(status: 200, json: memberships) : Stub(status: 200, json: "{}")
        }

        await model.start()

        #expect(model.today.timeZone.identifier == "Asia/Tokyo")
    }

    /// Đổi sang vai trò giáo viên ở tenant khác (cùng múi giờ): Hôm nay tạo mới, không giữ dữ liệu của tenant cũ.
    @Test func switchingTenantRebuildsToday() async throws {
        let memberships = #"{"items":[{"id":"m1","role":"tenant_owner","label":"A","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"},{"id":"m2","role":"tenant_owner","label":"B","tenantId":"t2","timezone":"Asia/Ho_Chi_Minh"}],"lastMembershipId":"m1"}"#
        let model = makeModel { request in
            request.url?.path == "/v1/me/memberships" ? Stub(status: 200, json: memberships) : Stub(status: 200, json: "{}")
        }
        await model.start()
        let first = model.today
        let m2 = try #require(model.memberships.items.first { $0.id == "m2" })
        await model.switchTo(m2)
        #expect(model.today !== first)
    }

    @Test func mockOnboardingResponseDecodes() throws {
        UITestBackend.shared.configure(for: .onboardingStudents)
        var request = URLRequest(url: URL(string: "https://uitest.dayhoc.local/v1/onboarding")!)
        request.httpMethod = "GET"
        let stub = UITestBackend.shared.respond(to: request, mode: .onboardingStudents)
        let dto = try JSONDecoder().decode(OnboardingDTO.self, from: Data(stub.json.utf8))
        #expect(dto.current == .addStudents, "json: \(stub.json)")
    }

    /// NA-11a: vai trò Phụ huynh mở không gian phụ huynh (RootView → ParentSpaceView), Học sinh vẫn màn chờ.
    @Test(arguments: [("parent", "parent"), ("student", "student")])
    func roleOpensItsSpace(role: String, expected: String) async {
        let memberships = #"{"items":[{"id":"m1","role":"\#(role)","label":"x"}],"lastMembershipId":"m1"}"#
        let model = makeModel { request in
            request.url?.path == "/v1/me/memberships" ? Stub(status: 200, json: memberships) : Stub(status: 200, json: "{}")
        }

        await model.start()

        #expect(name(model.route) == expected, "route thực tế: \(name(model.route))")
    }

    // MARK: Tab Thêm, xóa tài khoản (APP-2)

    @Test func unsyncedPromptAsksWhenAnythingIsLeftOrUnknown() async {
        let broken = KeychainError(status: errSecNotAvailable)
        #expect(await UnsyncedPrompt.make({ OutboxSessions() }, { 0 }) == nil)
        #expect(await UnsyncedPrompt.make({ OutboxSessions(pending: ["a", "b"]) }, { 0 }) == UnsyncedPrompt(count: 2))
        // AC34: còn lần ghi thu chưa rõ thì hỏi, kể cả khi không còn buổi nào.
        #expect(await UnsyncedPrompt.make({ OutboxSessions() }, { 1 }) == UnsyncedPrompt(count: 0, attempts: 1))
        #expect(await UnsyncedPrompt.make({ OutboxSessions(pending: ["a"]) }, { 2 }) == UnsyncedPrompt(count: 1, attempts: 2))
        #expect(await UnsyncedPrompt.make({ throw broken }, { 0 }) == UnsyncedPrompt(count: nil))
        #expect(await UnsyncedPrompt.make({ OutboxSessions() }, { throw broken }) == UnsyncedPrompt(count: nil))
    }

    @Test func unsyncedPromptMergesAttendanceAndPaymentsInOneBox() {
        let unknown = UnsyncedPrompt(count: nil), sessions = UnsyncedPrompt(count: 2)
        let payments = UnsyncedPrompt(count: 0, attempts: 1), both = UnsyncedPrompt(count: 1, attempts: 2)
        #expect(unknown.title == "Có thể còn buổi chưa đồng bộ")
        #expect(unknown.body.contains("xem mục Khoản thu"))
        #expect(sessions.title == "Còn 2 buổi chưa đồng bộ")
        #expect(sessions.body == "Đăng xuất sẽ xóa điểm danh chưa gửi trên máy này.")
        #expect(payments.title == "Còn 1 lần ghi thu chưa rõ kết quả")
        #expect(!payments.body.contains("điểm danh"))
        #expect(both.title == "Còn dữ liệu chưa xử lý xong")
        #expect(both.body.hasPrefix("Còn 1 buổi chưa đồng bộ.") && both.body.contains("lần ghi này"))
    }

    /// Còn lớp mà đang ở vai trò khác: chuyển sang Giáo viên rồi mở tab Lớp, đóng màn xóa.
    @Test func openClassesSwitchesToTeacherAndClosesDelete() async throws {
        let memberships = #"{"items":[{"id":"p1","role":"parent","label":"P"},{"id":"m1","role":"tenant_owner","label":"GV","tenantId":"t1"}],"lastMembershipId":"p1"}"#
        let model = makeModel { $0.url?.path == "/v1/me/memberships" ? Stub(status: 200, json: memberships) : Stub(status: 200, json: "{}") }
        await model.start()
        #expect(name(model.route) == "parent")
        model.deletingAccount = true
        await model.openClasses()
        #expect(name(model.route) == "teacher")
        #expect(model.openClassesTab)
        #expect(!model.deletingAccount)
    }

    /// Hết phiên khi lệnh xóa chưa rõ kết quả thì ở lại M09; "Đăng nhập lại" mới về Đăng nhập, không gọi server.
    @Test func sessionLostWhileDeletionUnconfirmedStaysUntilSignInAgain() async throws {
        let memberships = Self.memberships
        let model = makeModel { request in
            switch (request.httpMethod, request.url?.path) {
            case ("DELETE", "/v1/me"): .error(401, "TOKEN_EXPIRED")
            case (_, "/v1/auth/refresh"): .error(401, "UNAUTHENTICATED")
            case (_, "/v1/me/memberships"): Stub(status: 200, json: memberships)
            default: Stub(status: 200, json: "{}")
            }
        }
        await model.start()
        model.deletingAccount = true
        #expect(await model.deletion.start(otp: "123456") == .unconfirmed(signedIn: false))
        for _ in 0..<200 where !model.deletion.sessionLost { try await Task.sleep(for: .milliseconds(10)) }
        #expect(model.deletion.sessionLost)
        #expect(name(model.route) == "teacher")
        model.dropSession()
        #expect(name(model.route) == "login")
        #expect(!model.deletingAccount)
        #expect(!model.deletion.pending)
    }

    @Test func deletedAccountReturnsToLoginWithToast() async {
        let memberships = Self.memberships
        let model = makeModel { request in
            switch (request.httpMethod, request.url?.path) {
            case ("DELETE", "/v1/me"): .noContent
            case (_, "/v1/me/memberships"): Stub(status: 200, json: memberships)
            default: Stub(status: 200, json: "{}")
            }
        }
        await model.start()
        model.deletingAccount = true
        #expect(await model.deletion.start(otp: "123456") == .deleted)
        #expect(name(model.route) == "login")
        #expect(model.toast == "Đã xóa tài khoản")
        #expect(store.load() == nil)
        #expect(!model.deletingAccount)
    }

    /// Link đến lúc chưa đăng nhập thì chờ; nhận xong mở không gian phụ huynh mới.
    @Test func inviteWaitsForLoginThenOpensParentSpace() async throws {
        let roles = OSAllocatedUnfairLock(initialState: "")
        let model = makeModel { request in
            switch request.url?.path {
            case "/v1/auth/login": Stub(json: #"{"access_token":"a","refresh_token":"r","user":{"id":"u1","email":"ph@example.com","permissions":[]}}"#)
            case "/v1/me/memberships": Stub(json: #"{"items":[\#(roles.withLock { $0 })]}"#)
            case "/v1/invites/preview": Stub(json: #"{"teacherName":"Cô Giả","studentGivenName":"Nam","expiresAt":"2099-11-16T10:30:00Z"}"#)
            case "/v1/invites/accept":
                roles.withLock { value in
                    value = #"{"id":"m2","role":"parent","label":"Phụ huynh"}"#
                    return Stub(json: #"{"membershipId":"m2","studentId":"st1","studentName":"Nguyễn Nam"}"#)
                }
            default: Stub(json: "{}")
            }
        }
        #expect(model.invites.open("https://dayhoc.app/i/#t=tok1"))
        #expect(!model.inviteShown)
        await model.start()
        #expect(name(model.route) == "rolePicker")
        #expect(model.inviteShown)
        let flow = model.invites
        flow.load()
        for _ in 0..<500 where flow.state?.phase != .card { try await Task.sleep(for: .milliseconds(10)) }
        let space = model.parentSpace
        flow.connect()
        for _ in 0..<500 where flow.state != nil { try await Task.sleep(for: .milliseconds(10)) }
        #expect(name(model.route) == "parent")
        #expect(model.parentSelectedChild == "st1")
        #expect(model.parentSpace == space + 1)
        #expect(model.toast == "Đã thêm Nguyễn Nam")
        #expect(!model.inviteShown)
    }

    /// Hết phiên thì giữ lời mời, thẻ ẩn; đang xóa tài khoản cũng không che màn đó.
    @Test func inviteSurvivesSessionEndButHidden() async {
        let memberships = Self.memberships
        let model = makeModel { $0.url?.path == "/v1/me/memberships" ? Stub(json: memberships) : Stub(json: "{}") }
        await model.start()
        model.invites.open("https://dayhoc.app/i/#t=tok1")
        #expect(model.inviteShown)
        model.deletingAccount = true
        #expect(!model.inviteShown)
        model.deletingAccount = false
        model.dropSession()
        #expect(name(model.route) == "login")
        #expect(!model.inviteShown)
        #expect(model.invites.state != nil)
    }

    /// Lỗi tải tài khoản thì báo để thẻ lời mời khóa Kết nối; thử lại được.
    @Test func accountEmailFailureCanBeRetried() async {
        let down = OSAllocatedUnfairLock(initialState: true)
        let model = makeModel { request in
            guard request.url?.path == "/v1/auth/me" else { return Stub(json: "{}") }
            return down.withLock { $0 } ? .error(500, "INTERNAL_ERROR") : Stub(json: #"{"id":"u1","email":"ph@example.com","permissions":[]}"#)
        }
        await model.loadAccountEmail()
        #expect(model.accountEmailFailed)
        down.withLock { $0 = false }
        await model.loadAccountEmail()
        #expect(model.accountEmail == "ph@example.com")
        #expect(!model.accountEmailFailed)
    }

    /// Vai trò đang mở bị thu hồi (404 từ lời gọi theo vai trò): rời vai trò đó về vai trò còn lại và báo toast.
    @Test func revokedRoleLeavesRevokedSpaceToRemainingRole() async throws {
        let roles = OSAllocatedUnfairLock(initialState: #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"},{"id":"m2","role":"parent","label":"Phụ huynh"}],"lastMembershipId":"m2"}"#)
        let model = makeModel { request in
            request.url?.path == "/v1/me/memberships" ? Stub(status: 200, json: roles.withLock { $0 }) : Stub(status: 200, json: "{}")
        }
        await model.start()
        #expect(name(model.route) == "parent")

        roles.withLock { $0 = #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"}],"lastMembershipId":"m1"}"# }
        model.memberships.onRoleError(APIError(kind: .http, status: 404, code: "NOT_FOUND"))
        for _ in 0..<40 where name(model.route) != "teacher" { try await Task.sleep(for: .milliseconds(25)) }

        #expect(name(model.route) == "teacher")
        #expect(model.memberships.active?.id == "m1")
        #expect(model.toast == "Bạn không còn vai trò Phụ huynh.")
    }
}
