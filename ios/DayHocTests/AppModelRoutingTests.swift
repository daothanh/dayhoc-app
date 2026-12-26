import Foundation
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
}
