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

    private final class Device {
        let suite = UUID().uuidString
        let dir = FileManager.default.temporaryDirectory.appending(path: "dayhoc-start-\(UUID().uuidString)")
        let key = DatabaseKey(service: "vn.dayhoc.app.localdb.test.\(UUID().uuidString)")
        var defaults: UserDefaults { UserDefaults(suiteName: suite)! }
        deinit {
            key.delete()
            try? FileManager.default.removeItem(at: dir)
            UserDefaults.standard.removePersistentDomain(forName: suite)
        }
    }

    private let device = Device()

    private func makeModel(push: PushController = PushController(), _ handler: @escaping @Sendable (URLRequest) -> Stub) -> AppModel {
        // `AppModel` dùng `UserDefaults.standard`: bỏ vai trò mà lần chạy trước đã chọn.
        UserDefaults.standard.removeObject(forKey: "active_membership_id")
        let server = MockServer(handler: handler)
        return AppModel(env: environment(server.makeClient(tokenStore: store), store, device), push: push)
    }

    /// CSDL và cờ riêng của mỗi test: bản lưu vai trò của test khác không lẫn vào.
    private func environment(_ api: APIClient, _ tokens: InMemoryTokenStore, _ device: Device) -> AppEnvironment {
        let local = LocalStore(directory: device.dir, key: device.key, defaults: UserDefaults(suiteName: device.suite)!)
        return AppEnvironment(api: api, tokenStore: tokens, attendance: AttendanceServices(
            api: api, tokenStore: tokens, store: local, defaults: UserDefaults(suiteName: device.suite)!
        ))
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

    // MARK: Chạm push của vai trò không đang mở (`PushTapFlowTest` bên Android)

    private func signedIn(_ items: String) async -> AppModel {
        let model = makeModel { request in
            Stub(json: request.url?.path == "/v1/me/memberships" ? #"{"items":[\#(items)],"lastMembershipId":"m1"}"# : "{}")
        }
        await model.start()
        return model
    }

    private static let teacherRole = #"{"id":"m1","role":"tenant_owner","label":"A","tenantId":"t1"}"#
    private static let parentRole = #"{"id":"m2","role":"parent","label":"B"}"#

    @Test func pushCuaVaiTroKiaThiDoiVaiTroVaGiuLanCham() async {
        let model = await signedIn(Self.teacherRole + "," + Self.parentRole)
        model.push.tapped(opensNotifications: true, type: "billing_ready", notificationId: "n0")
        #expect(model.pushTurn == nil, "Không gian giáo viên tự nhận")
        model.push.tapped(opensNotifications: true, type: "student_absent", notificationId: "n1")
        #expect(model.pushTurn == .open(membershipId: "m2"))
        model.deletingAccount = true
        #expect(model.pushTurn == nil, "Màn Xóa tài khoản đang mở thì chờ")
        model.deletingAccount = false
        await model.openPushRole("m2")
        #expect(name(model.route) == "parent")
        #expect(model.pushTurn == nil)
        #expect(model.push.openRequested(for: Roles.parent))
        #expect(model.push.takeNotificationId() == "n1")
    }

    /// Còn bước thiết lập dở: tin vừa chạm phải mở được, không bị màn thiết lập thay mất.
    @Test func pushGiaoVienKhiConThietLapDoThiMoTin() async {
        let items = Self.parentRole + "," + Self.teacherRole
        let pending = Self.onboardingPending
        let model = makeModel { request in
            switch request.url?.path {
            case "/v1/me/memberships": Stub(json: #"{"items":[\#(items)],"lastMembershipId":"m2"}"#)
            case "/v1/onboarding": Stub(json: pending)
            default: Stub(json: "{}")
            }
        }
        await model.start()
        #expect(name(model.route) == "parent")
        model.push.tapped(opensNotifications: true, type: "billing_ready", notificationId: "n1")
        #expect(model.pushTurn == .open(membershipId: "m1"))
        await model.openPushRole("m1")
        #expect(name(model.route) == "teacher")
        #expect(model.push.openRequested(for: Roles.teacher))
    }

    @Test func pushCuaVaiTroKhongCoThiBo() async {
        let model = await signedIn(Self.teacherRole)
        model.push.tapped(opensNotifications: true, type: "student_absent", notificationId: "n1")
        #expect(model.pushTurn == .drop)
        // Loại lạ: không đoán vai trò.
        model.push.tapped(opensNotifications: true, type: "homework_v9", notificationId: "n2")
        #expect(model.pushTurn == nil)
    }

    // MARK: Form đầu điểm đang dở khi cả màn bị thay

    private static let kept = KeptGradeItem(
        classId: "c1", className: "Toán 9A", fields: GradeFields(name: "Giữa kỳ", date: "2026-11-12"), openedOn: "2026-11-12", base: nil,
        save: GradeCommand(key: "k1", itemId: nil, body: GradeItemBody(name: "Giữa kỳ"), maybeSent: true), delete: nil
    )

    /// App vừa mở lại ở vai trò giáo viên, trên máy còn form có lệnh tạo chưa rõ kết quả.
    private func reopenedWithDraft() async -> AppModel {
        device.defaults.set("u1", forKey: "attendance.userId")
        let items = Self.teacherRole + "," + Self.parentRole
        let model = makeModel { request in
            switch request.url?.path {
            case "/v1/me/memberships": Stub(json: #"{"items":[\#(items)],"lastMembershipId":"m1"}"#)
            case "/v1/invites/preview": Stub(json: #"{"teacherName":"Cô Giả","studentGivenName":"Nam","expiresAt":"2099-11-16T10:30:00Z"}"#)
            case "/v1/invites/accept": Stub(json: #"{"membershipId":"m2","studentId":"st1","studentName":"Nguyễn Nam"}"#)
            default: Stub(json: "{}")
            }
        }
        await model.start()
        await model.gradeDrafts.keep(Self.kept)
        return model
    }

    /// Push phụ huynh mở app: chưa hỏi gì thì form và khóa của lệnh chưa rõ phải còn, không thì nhập lại là tạo trùng.
    @Test func pushVaiTroKiaChuaHoiThiGiuFormDiemDangDo() async {
        let model = await reopenedWithDraft()
        await model.openPushRole("m2")
        #expect(name(model.route) == "parent")
        #expect(await model.gradeDrafts.load() == Self.kept)
        // Bỏ nội dung của màn phụ huynh không phải là bỏ form của giáo viên.
        await model.openPushRole("m1", discard: true)
        #expect(name(model.route) == "teacher")
        #expect(await model.gradeDrafts.load() == Self.kept)
    }

    @Test func pushVaiTroKiaDongYBoThiXoaFormDiem() async {
        let model = await reopenedWithDraft()
        let drafts = model.gradeDrafts
        await model.openPushRole("m2", discard: true)
        #expect(name(model.route) == "parent")
        await eventually { await drafts.load() == nil }
        #expect(await drafts.load() == nil)
    }

    @Test(arguments: [false, true])
    func nhanLoiMoiChiXoaFormDiemKhiDongYBo(agreed: Bool) async {
        let model = await reopenedWithDraft()
        let drafts = model.gradeDrafts
        let flow = model.invites
        flow.open("https://dayhoc.app/i/#t=tok1")
        flow.load()
        await eventually { flow.state?.phase == .card }
        flow.connect(discarding: agreed)
        await eventually { flow.state == nil }
        #expect(name(model.route) == "parent")
        if agreed { await eventually { await drafts.load() == nil } }
        #expect(await drafts.load() == (agreed ? nil : Self.kept))
    }

    /// Lệnh gửi từ trước xong muộn, sau khi người dùng đã bỏ form (mở kỳ từ thông báo): không được ghi lại bản giữ.
    @Test func formDaBoKhongGhiLaiBanGiu() async {
        let model = await reopenedWithDraft()
        let old = model.gradeDrafts
        model.dropGradeDraft()
        await old.keep(Self.kept)
        await eventually { await old.load() == nil }
        #expect(await old.load() == nil)
        // Form mở sau đó giữ như thường.
        await model.gradeDrafts.keep(Self.kept)
        #expect(await model.gradeDrafts.load() == Self.kept)
    }

    /// Bảng điểm đang nhập nằm riêng, không đè lên form; đồng ý bỏ thì mất cả hai, kể cả khi bản lớn còn đang ghi.
    @Test func bangDiemDangNhapTachKhoiFormVaCungBiBo() async {
        let model = await reopenedWithDraft()
        let cells = (0..<500).map { GradeCell(row: gradeRow("s\($0)"), comment: CommentEdit(base: nil, text: String(repeating: "ệ", count: 500))) }
        let entry = KeptGrades(
            classId: "c1", className: "Toán 9A", item: gradeItem(), scale: 10, cells: cells, command: nil, problem: nil, scaleFrom: nil, left: [], conflicts: [],
            resolving: false, savedSoFar: nil, loadedAt: Date(timeIntervalSince1970: 0)
        )
        await model.gradeEntryDrafts.keep(entry)
        #expect(await model.gradeEntryDrafts.load() == entry)
        #expect(await model.gradeDrafts.load() == Self.kept)
        let old = model.gradeEntryDrafts
        let writing = Task { await old.keep(entry) }
        await Task.yield()
        model.dropGradeDraft()
        await old.keep(entry)
        await writing.value
        await eventually { await old.load() == nil }
        #expect(await old.load() == nil)
        #expect(await model.gradeDrafts.load() == nil)
    }

    // MARK: Mở app khi mất mạng (`SplashViewModelTest` bên Android)

    /// Mở app trên `device` đã có `u1` đăng nhập; `reply` trả lời `GET me/memberships` và `auth/refresh`.
    private func launch(_ device: Device, tokens: InMemoryTokenStore, onLogout: @escaping @Sendable () -> Void = {}, _ reply: @escaping @Sendable () -> Stub) -> AppModel {
        UserDefaults.standard.removeObject(forKey: "active_membership_id")
        let server = MockServer { request in
            switch request.url?.path {
            case "/v1/me/memberships", "/v1/auth/refresh": return reply()
            case "/v1/auth/logout":
                onLogout()
                return .noContent
            default: return Stub(failure: URLError(.notConnectedToInternet))
            }
        }
        return AppModel(env: environment(server.makeClient(tokenStore: tokens), tokens, device))
    }

    @Test func chuaDangNhapThiVeDangNhap() async {
        let model = launch(device, tokens: InMemoryTokenStore()) { Stub(json: "{}") }
        await model.start()
        #expect(name(model.route) == "login")
    }

    @Test func matMangDaCoBanLuuThiVaoKhongGianChuaCoThiBaoLoiThuLaiVaoDuoc() async {
        device.defaults.set("u1", forKey: "attendance.userId")
        let online = OSAllocatedUnfairLock(initialState: false)
        let json = Self.memberships
        let reply: @Sendable () -> Stub = { online.withLock { $0 } ? Stub(json: json) : Stub(failure: URLError(.notConnectedToInternet)) }

        let first = launch(device, tokens: store, reply)
        await first.start()
        #expect(name(first.route) == "failed")
        online.withLock { $0 = true }
        await first.retry()
        #expect(name(first.route) == "teacher")
        #expect(!first.memberships.stale)

        online.withLock { $0 = false }
        let next = launch(device, tokens: store, reply)
        await next.start()
        #expect(name(next.route) == "teacher")
        #expect(next.memberships.stale)
        #expect(next.memberships.active?.id == "m1")
    }

    /// Vào bằng vai trò đã lưu thì không đổi sang bước thiết lập dở: giáo viên có thể đang điểm danh.
    @Test func vaoBangBanLuuThiKhongNhaySangThietLap() async {
        device.defaults.set("u1", forKey: "attendance.userId")
        let json = Self.memberships
        await launch(device, tokens: store) { Stub(json: json) }.start()
        let pending = Self.onboardingPending
        let model = makeModel { request in
            switch request.url?.path {
            case "/v1/me/memberships": Stub(failure: URLError(.notConnectedToInternet))
            case "/v1/onboarding": Stub(json: pending)
            default: Stub(json: "{}")
            }
        }
        await model.start()
        #expect(model.memberships.stale)
        #expect(name(model.route) == "teacher", "route thực tế: \(name(model.route))")
    }

    /// 401, kể cả khi làm mới token cũng bị từ chối: về Đăng nhập dù có bản lưu.
    @Test func bi401ThiVeDangNhapDuCoBanLuu() async throws {
        device.defaults.set("u1", forKey: "attendance.userId")
        let json = Self.memberships
        await launch(device, tokens: store) { Stub(json: json) }.start()
        let rejected = launch(device, tokens: store) { .error(401, "UNAUTHENTICATED") }
        await rejected.start()
        await eventually { name(rejected.route) == "login" }
        #expect(name(rejected.route) == "login")
        #expect(!rejected.memberships.loaded)
        #expect(store.load() == nil)
    }

    /// Đăng xuất: dấu cần dọn có trước khi chờ server, xong thì người sau mở app lúc mất mạng không vào bằng bản của người trước.
    @Test func dangXuatGhiDauNgayVaNguoiSauKhongThayBanCu() async {
        device.defaults.set("u1", forKey: "attendance.userId")
        let json = Self.memberships
        let suite = device.suite
        let marked = OSAllocatedUnfairLock<[String]?>(initialState: nil)
        let model = launch(device, tokens: store, onLogout: {
            let pending = UserDefaults(suiteName: suite)?.stringArray(forKey: "localdb.pendingWipes")
            marked.withLock { $0 = pending }
        }) { Stub(json: json) }
        await model.start()
        #expect(await model.attendance.store.cached(kind: "memberships", userId: "u1", tenantId: "") != nil)
        await model.logout()
        #expect(marked.withLock { $0 } == ["u1"], "dấu phải có trước khi gọi server")
        #expect(name(model.route) == "login")
        #expect(device.defaults.stringArray(forKey: "localdb.pendingWipes") == nil)

        device.defaults.set("u2", forKey: "attendance.userId")
        store.save(Tokens(accessToken: "a", refreshToken: "r"))
        let next = launch(device, tokens: store) { Stub(failure: URLError(.notConnectedToInternet)) }
        await next.start()
        #expect(name(next.route) == "failed")
        #expect(await next.attendance.store.cached(kind: "memberships", userId: "u1", tenantId: "") == nil)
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
