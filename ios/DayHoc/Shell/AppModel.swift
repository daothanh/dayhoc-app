import Foundation
import Observation
import UserNotifications

/// Điều hướng gốc của app: khởi động, đăng nhập, chọn vai trò, không gian vai trò, onboarding, hết phiên.
@Observable @MainActor
final class AppModel {
    enum Route {
        case launching
        case login(LoginModel)
        /// [T01c] Chưa có vai trò đang mở.
        case rolePicker(RolePickerModel)
        case teacher
        /// [T02] Giáo viên còn bước onboarding dở.
        case onboarding(OnboardingModel)
        case parent
        case student
        /// Không tải được vai trò; `offline` để chọn câu báo.
        case failed(offline: Bool)
    }

    private(set) var route: Route = .launching
    /// Bản cài thấp hơn `minSupportedVersion` (Technical Spec 5.1): chặn mọi màn.
    private(set) var updateRequired = false
    /// "Thêm vai trò" mở từ T00: T01c hiện dạng sheet trên không gian đang mở.
    var addingRole: RolePickerModel?
    /// Toast ngắn ("Đang ở vai trò …").
    var toast: String? { didSet { toastId &+= 1 } }
    /// Đổi mỗi lần đặt `toast` (kể cả cùng chữ) để toast mới chạy lại đồng hồ tự ẩn.
    private(set) var toastId = 0
    /// Nút của toast đang hiện (vd. "Hoàn tác" điểm danh); chỉ hiện khi `toast` đúng chữ của nút.
    var toastAction: DhToastAction?
    /// Con phụ huynh đang xem (C18): nhớ trong phiên app, đổi vai trò rồi quay lại vẫn đúng con.
    var parentSelectedChild: String?

    /// Lời mời từ link; chỉ trong bộ nhớ, sống qua lần đăng nhập.
    @ObservationIgnored private(set) lazy var invites: InviteFlow = {
        let flow = InviteFlow(source: ParentAPI(api: env.api), memberships: memberships) { [weak self] in self?.parentSelectedChild = $0 }
        flow.onConnected = { [weak self] in self?.inviteConnected($0) }
        return flow
    }()
    /// Đổi mỗi lần nhận xong lời mời: dựng lại không gian phụ huynh để thấy con mới.
    private(set) var parentSpace = 0

    /// Lời mời chờ tới khi đã vào app; màn Xóa tài khoản đang gửi lệnh thì phải ở trên cùng để báo kết quả.
    var inviteShown: Bool {
        invites.state != nil && inside
    }

    /// Đã vào app và không có màn nào phải ở trên cùng để báo kết quả.
    private var inside: Bool {
        guard !deletingAccount, !updateRequired else { return false }
        return switch route {
        case .launching, .login, .failed: false
        case .rolePicker, .teacher, .onboarding, .parent, .student: true
        }
    }

    /// Việc cần làm với push vừa chạm khi nó thuộc vai trò không đang mở (`PushTapEffect` bên Android).
    enum PushTurn: Equatable {
        /// Tin của vai trò tài khoản này không có: không mở gì.
        case drop
        case open(membershipId: String)
        /// Rời màn sẽ mất nội dung: hỏi trước.
        case ask(membershipId: String, role: String, sent: Bool)
    }

    /// `nil`: không có push nào, hoặc không gian đang mở tự nhận, hoặc phải chờ (lời mời đang mở, form đang gửi, vai trò còn từ bản lưu).
    /// shortcut: đang thiết lập (T02) mà chạm push giáo viên thì chờ thiết lập xong mới mở, Android mở chồng lên; làm tiếp khi có người gặp.
    var pushTurn: PushTurn? {
        guard push.openNotificationsRequested, inside, invites.state == nil, !UnsavedChanges.shared.saving,
              let role = notificationRole(push.openNotificationsType), role != memberships.active?.role else { return nil }
        guard let target = memberships.items.first(where: { $0.role == role }) else { return memberships.stale ? nil : .drop }
        guard let prompt = UnsavedChanges.shared.prompt else { return .open(membershipId: target.id) }
        return .ask(membershipId: target.id, role: role, sent: prompt == .sent)
    }

    /// Form đầu điểm đang dở của người và vai trò đang mở.
    var gradeDrafts: GradeDraftStore<KeptGradeItem> { drafts("grade_item_form") }
    /// Bảng điểm đang nhập dở, tách khỏi form để không đè nhau.
    var gradeEntryDrafts: GradeDraftStore<KeptGrades> { drafts("grade_draft") }

    private func drafts<Kept>(_ kind: String) -> GradeDraftStore<Kept> {
        GradeDraftStore(kind: kind, cache: env.attendance.store, owner: env.attendance.currentOwner, queue: draftQueue) { [weak self, mine = gradeDrops] in
            self?.gradeDrops == mine
        }
    }

    @ObservationIgnored private let draftQueue = DraftQueue()
    /// Đổi mỗi lần bỏ nội dung dở: màn mở từ trước đó không được ghi bản giữ nữa.
    @ObservationIgnored private var gradeDrops = 0

    /// Người dùng đã đồng ý bỏ phần chưa lưu và cả màn bị thay: lần mở sau không mở lại form hay bảng điểm nữa.
    /// Chỉ khi đang ở không gian giáo viên: đồng ý bỏ nội dung của màn vai trò khác không phải là bỏ của sổ điểm.
    func dropGradeDraft() {
        guard case .teacher = route else { return }
        gradeDrops += 1
        let (form, entry) = (gradeDrafts, gradeEntryDrafts)
        Task {
            await form.keep(nil)
            await entry.keep(nil)
        }
    }

    /// Đổi sang vai trò của push; không gian mới tự nhận lần chạm khi hiện ra. `discard`: người dùng đã đồng ý bỏ nội dung chưa lưu.
    func openPushRole(_ membershipId: String, discard: Bool = false) async {
        guard let target = memberships.items.first(where: { $0.id == membershipId }) else { return }
        if discard { dropGradeDraft() }
        addingRole = nil
        await switchTo(target)
    }

    /// [T16] Xóa tài khoản đang mở (phủ lên không gian của mọi vai trò).
    var deletingAccount = false
    /// Hỏi trước khi đăng xuất vì còn điểm danh chưa đồng bộ hoặc lần ghi thu chưa rõ kết quả.
    var unsyncedPrompt: UnsyncedPrompt?
    /// Mở tab Lớp ở không gian giáo viên (xóa tài khoản bị chặn vì còn lớp); không gian đó mở rồi đặt lại `false`.
    var openClassesTab = false
    /// Email đang đăng nhập, chỉ để hiện; `nil` khi chưa tải được thì ẩn dòng đó.
    private(set) var accountEmail: String?
    private(set) var accountEmailFailed = false
    /// Đổi khi hết phiên: email của người cũ về muộn thì bỏ.
    @ObservationIgnored private var session = 0
    /// Lệnh xóa tài khoản, sống theo phiên app để giữ khóa của lệnh chưa rõ kết quả.
    @ObservationIgnored private(set) lazy var deletion = AccountDeletion.live(
        api: env.api, tokens: env.auth.tokenStore,
        userId: { [attendance] in attendance.userId },
        cleanUp: { [weak self] in await self?.cleanUpDeletedAccount($0) }
    )

    /// Danh mục ngân hàng, dùng chung cho cả phiên app.
    @ObservationIgnored private(set) lazy var banks = BankCatalog(api: env.api)

    /// Danh sách con và điểm lưu trên máy để xem khi mất mạng.
    @ObservationIgnored private(set) lazy var familyCache = FamilyCache(env.attendance.store)

    let memberships: MembershipStore
    private let env: AppEnvironment
    var api: APIClient { env.api }
    var attendance: AttendanceServices { env.attendance }
    /// Trạng thái mạng của máy (dùng chung, không cần biết tới dịch vụ điểm danh).
    var connectivity: any ConnectivityMonitor { env.connectivity }
    /// [T03] của phiên hiện tại: tạo một lần cho mỗi phiên (đăng nhập lại thì tạo mới, không giữ dữ liệu của người cũ).
    private(set) var today: TodayModel
    /// Vai trò và tenant mà `today` đang tính cho (múi giờ, chuông, dữ liệu).
    @ObservationIgnored private var todayMembership: String?
    @ObservationIgnored private var todayTenant: String?
    /// Lịch lưu trên máy của vai trò đang mở, dùng chung cho Hôm nay và Lịch.
    let savedSchedule: OfflineSchedule

    /// Vòng nghe hết phiên do model giữ: nếu để `.task` của view giữ, view dựng lại sẽ hủy task
    /// và `AsyncStream` kết thúc, từ đó không còn nhận sự kiện nào.
    let push: PushController
    @ObservationIgnored private var pushRegistration = PushRegistrationState()
    /// Đếm push đến khi app đang mở: không gian phụ huynh theo dõi để tải lại huy hiệu Thông báo.
    private(set) var foregroundPushes = 0
    /// Đếm số lần đóng màn Thông báo phủ lên: màn bên dưới không ẩn rồi hiện lại nên phải tự tải lại theo số này.
    var coverCloses = 0
    @ObservationIgnored private var expiryListener: Task<Void, Never>?

    init(env: AppEnvironment, push: PushController = .shared) {
        self.env = env
        self.push = push
        let memberships = MembershipStore(api: env.api, cache: env.attendance.store)
        self.memberships = memberships
        savedSchedule = OfflineSchedule(
            api: ScheduleAPI(api: env.api), attendance: env.attendance.service, cache: env.attendance.store, roster: env.attendance.store,
            owner: { [attendance = env.attendance] in attendance.currentOwner },
            alreadyWaited: { [weak memberships] in memberships?.stale == true }
        )
        today = Self.makeToday(env, memberships: memberships, savedSchedule: savedSchedule)
        memberships.onRemoved = { [weak self] _ in Task { await self?.handleRemovedRole() } }
        expiryListener = Task { [weak self, stream = env.api.sessionExpired] in
            for await _ in stream { self?.sessionEnded() }
        }
        push.onToken = { [weak self] in Task { await self?.registerPush() } }
        push.onForegroundPush = { [weak self] in
            guard let self else { return }
            foregroundPushes += 1
            guard case .teacher = route else { return }
            Task { await self.today.refresh() }
        }
        push.isLoggedIn = { [weak self] in self?.env.auth.hasSession ?? false }
    }

    /// Có token thì tải vai trò rồi mở đúng nơi, không thì vào Đăng nhập.
    func start() async {
        // Không chờ, lỗi thì bỏ qua: app phải mở được khi mất mạng (NFR-17); lần mở sau kiểm lại.
        Task { await checkVersion() }
        await enter()
    }

    func retry() async { await enter() }

    /// Đăng xuất xóa điểm danh chưa gửi và dấu ghi thu chưa rõ của người này trên máy: còn gì, hoặc không đọc được, thì hỏi trước.
    func requestLogout() async {
        unsyncedPrompt = await UnsyncedPrompt.make(env.attendance.unsyncedSessions, env.attendance.unsurePayments)
        if unsyncedPrompt == nil { await logout() }
    }

    func logout() async {
        // Hết phiên giữa chừng thì quên người dùng: lấy trước để chỉ xóa dữ liệu của họ, giữ điểm danh chưa gửi của người khác.
        let userId = env.attendance.userId
        // Ghi dấu trước mọi việc phải chờ: app bị tắt giữa chừng thì lần mở sau vẫn dọn.
        env.attendance.recordWipe(userId: userId)
        // Trước khi thu hồi phiên (cần token); không bao giờ chặn đăng xuất.
        await unregisterPush()
        await env.auth.logout()
        // Hết phiên thì không qua đây: giữ lô để gửi sau khi đăng nhập lại.
        await env.attendance.wipe(userId: userId)
        showLogin()
    }

    /// Đang xóa tài khoản thì hết phiên có thể vì đã xóa xong: màn đó tự báo (M09), không kéo về Đăng nhập.
    private func sessionEnded() {
        if deletingAccount && deletion.pending { deletion.sessionExpired() } else { showLogin() }
    }

    /// M09 "Đăng nhập lại": phiên không dùng được nữa mà chưa rõ đã xóa chưa. Bỏ phiên, giữ mọi dữ liệu trên máy.
    func dropSession() {
        env.auth.tokenStore.clear()
        showLogin()
    }

    /// Tài khoản đã xóa trên server (server cũng đã gỡ thiết bị nhận push): dọn mọi dữ liệu của người này trên máy.
    /// Không gọi server vì phiên đã chết.
    private func cleanUpDeletedAccount(_ userId: String?) async {
        env.attendance.recordWipe(userId: userId)
        env.auth.tokenStore.clear()
        await env.attendance.wipe(userId: userId)
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        showLogin()
        toast = String(localized: "delete.done")
    }

    /// Nguồn của màn Xóa tài khoản.
    var deleteAccountSource: DeleteAccountSource {
        let (api, auth, attendance) = (env.api, env.auth, env.attendance)
        return DeleteAccountSource(
            // Tải thẳng, không qua MembershipStore: chỉ đọc, không đổi vai trò đang mở.
            roles: {
                let res: MembershipsDTO = try await api.request("GET", "me/memberships")
                return res.items.map(\.role)
            },
            // Ghi luôn mã người dùng nếu máy chưa có, để tìm đúng điểm danh chưa gửi của họ.
            email: {
                let me = try await auth.me()
                if attendance.userId == nil { attendance.rememberUser(me.id) }
                return me.email
            },
            sendOtp: { try await auth.sendDeleteAccountOtp(email: $0) },
            countActiveClasses: { try await ClassesAPI(api: api).activeCount() },
            unsynced: { try await attendance.unsyncedSessions() },
            sync: { try await attendance.syncAllTenants() }
        )
    }

    /// [T17] Mỗi lần mở màn Tài khoản nhận tiền.
    func makePayoutModel(adding: Bool = false) -> PayoutModel {
        let (payout, auth) = (PayoutAPI(api: env.api), env.auth)
        let email: @MainActor () async throws -> String = { [weak self] in
            if let known = self?.accountEmail { return known }
            return try await auth.me().email
        }
        return PayoutModel(
            loadAccounts: payout.list,
            sender: PayoutSender(
                tokens: auth.tokenStore, refresh: { [api] in _ = try await api.refreshedToken(replacing: $0) },
                write: { try await payout.send($0, key: $1, token: $2) }
            ),
            loadBanks: banks.get, loadEmail: email,
            otp: OtpEntry(loadEmail: email, send: { try await auth.sendPayoutOtp(email: $0) }),
            adding: adding
        )
    }

    /// M05 "Mở danh sách lớp" / "Mở không gian Giáo viên".
    func openClasses() async {
        openClassesTab = true
        if memberships.active?.role != Roles.teacher {
            if let teacher = memberships.items.first(where: { $0.role == Roles.teacher }) {
                memberships.select(teacher)
                await open(teacher.role)
            } else {
                // Vai trò trên máy đã cũ: tải lại từ đầu.
                await enter()
            }
        }
        deletingAccount = false
    }

    func loadAccountEmail() async {
        guard accountEmail == nil else { return }
        let mine = session
        accountEmailFailed = false
        let email = try? await env.auth.me().email
        guard mine == session, !Task.isCancelled else { return }
        if let email { accountEmail = email } else if accountEmail == nil { accountEmailFailed = true }
    }

    /// Nhận xong lời mời: đóng mọi thứ đang mở, sang không gian phụ huynh mới.
    private func inviteConnected(_ child: String) {
        if invites.discardAgreed { dropGradeDraft() }
        invites.close()
        addingRole = nil
        toastAction = nil
        toast = String(localized: "parent.invite.added \(child)")
        parentSpace += 1
        route = .parent
    }

    /// [T00] Đổi vai trò: không đăng nhập lại, chỉ đổi không gian.
    func switchTo(_ membership: MembershipDTO) async {
        memberships.select(membership)
        // Nút "Hoàn tác" thuộc không gian cũ: bỏ.
        toastAction = nil
        Task { await loadAccountEmail() }
        toast = String(localized: "role.switchedTo \(String(localized: Roles.name(membership.role)))")
        await open(membership.role)
    }

    func addRole() {
        addingRole = RolePickerModel(store: memberships) { [weak self] m in
            self?.addingRole = nil
            await self?.open(m.role)
        }
    }

    /// Banner ở T03: mở lại onboarding đúng bước đã bỏ qua.
    func openOnboarding(startingAt step: OnboardingStep) {
        guard case .teacher = route else { return }
        route = .onboarding(OnboardingModel(
            api: OnboardingAPI(api: env.api),
            plan: PlanClient(api: PlanAPI(api: env.api), onPro: env.attendance.resumeReadOnly),
            startStep: step
        ))
    }

    func finishOnboarding() {
        // Phiên có thể vừa hết (route đã về Đăng nhập): callback đến muộn không được mở lại không gian.
        guard case .onboarding = route else { return }
        route = .teacher
        Task { await startPush() }
    }

    /// Giáo viên đã vào không gian chính (không còn onboarding dở): xin quyền thông báo rồi đăng ký token.
    private func startPush() async {
        guard case .teacher = route else { return }
        await PushPermission.requestAndRegister()
        await registerPush()
    }

    /// Gửi FCM token lên backend; trùng token trong phiên thì thôi, lỗi thì im lặng (lần sau thử lại).
    private func registerPush() async {
        guard let token = push.fcmToken, env.auth.hasSession, let userId = env.attendance.userId,
              pushRegistration.claim(userId: userId, token: token) else { return }
        do {
            try await env.api.send("POST", "push/register", body: PushRegisterBody(userId: userId, deviceToken: token))
        } catch {
            pushRegistration.reset()
        }
    }

    /// Best effort, chờ tối đa 3 giây; xong thì xóa token FCM trên máy.
    private func unregisterPush() async {
        defer { pushRegistration.reset() }
        if let token = push.fcmToken, let userId = env.attendance.userId {
            let api = env.api
            await withTaskGroup(of: Void.self) { group in
                group.addTask { try? await api.send("POST", "push/unregister", body: PushUnregisterBody(userId: userId, deviceToken: token)) }
                group.addTask { try? await Task.sleep(for: .seconds(3)) }
                await group.next()
                group.cancelAll()
            }
        }
        await FirebasePush.deleteToken()
        push.receive(token: nil)
    }

    private func enter() async {
        guard env.auth.hasSession else { return showLogin() }
        route = .launching
        do {
            try await memberships.open()
        } catch {
            return fail(error)
        }
        // Đăng xuất, hết phiên trong lúc chờ: đừng mở lại không gian.
        guard env.auth.hasSession, memberships.loaded else { return showLogin() }
        Task { await loadAccountEmail() }
        if let active = memberships.active {
            await open(active.role)
        } else {
            route = .rolePicker(RolePickerModel(store: memberships) { [weak self] m in await self?.open(m.role) })
        }
    }

    /// Vai trò đang mở vừa bị thu hồi: báo rồi rời sang vai trò còn lại (hoặc T01c).
    func handleRemovedRole() async {
        guard env.auth.hasSession, let removed = memberships.removed else { return }
        memberships.removed = nil
        addingRole = nil
        toastAction = nil
        toast = String(localized: "role.removed \(String(localized: Roles.name(removed.role)))")
        if let active = memberships.active {
            await open(active.role)
        } else {
            route = .rolePicker(RolePickerModel(store: memberships) { [weak self] m in await self?.open(m.role) })
        }
    }

    private func open(_ role: String) async {
        switch role {
        case Roles.teacher:
            // Gắn chủ dữ liệu trước khi vào không gian giáo viên (và mỗi khi đổi tenant).
            await bindAttendanceOwner(tenantId: memberships.active?.tenantId)
            // Hôm nay tính theo vai trò và múi giờ tenant; đổi vai trò hay tenant thì dữ liệu cũ không dùng lại được.
            let active = memberships.active
            if active?.id != todayMembership || active?.tenantId != todayTenant {
                today = Self.makeToday(env, memberships: memberships, savedSchedule: savedSchedule, membership: active)
                todayMembership = active?.id
                todayTenant = active?.tenantId
            }
            route = .teacher
            await openOnboardingIfPending()
            await startPush()
        case Roles.parent: route = .parent
        default: route = .student
        }
    }

    /// Chủ của dữ liệu ngoại tuyến = người dùng (lưu bền từ lúc đăng nhập; chưa có thì hỏi `auth/me`) + tenant đang mở.
    /// Chưa xác định được thì không gắn: T04 không cho lưu và SyncEngine không gửi gì (đóng kín khi chưa biết chủ).
    private func bindAttendanceOwner(tenantId: String?) async {
        guard let tenantId else { return }
        var userId = env.attendance.userId
        if userId == nil, let me = try? await env.auth.me() {
            env.attendance.rememberUser(me.id)
            userId = me.id
        }
        guard let userId else { return }
        await env.attendance.adopt(OutboxOwner(userId: userId, tenantId: tenantId))
    }

    /// Chủ hiện tại; chưa gắn thì thử gắn lại theo vai trò đang mở (nút "Thử lại" của T04).
    func currentOwner() async -> OutboxOwner? {
        if let owner = env.attendance.currentOwner { return owner }
        await bindAttendanceOwner(tenantId: memberships.active?.tenantId)
        return env.attendance.currentOwner
    }

    private static func makeToday(
        _ env: AppEnvironment, memberships: MembershipStore, savedSchedule: OfflineSchedule, membership: MembershipDTO? = nil
    ) -> TodayModel {
        TodayModel(
            source: TodayAPI(api: env.api),
            timeZone: tenantTimeZone(membership),
            outbox: env.attendance.store.batches(),
            owner: env.attendance.ownerStream(),
            membershipId: membership?.id,
            onNotificationsError: { [weak memberships] in memberships?.onRoleError($0) },
            savedSchedule: savedSchedule
        )
    }

    /// Giáo viên mới hoặc còn bước onboarding dở: vào onboarding, tiếp đúng bước dở (US-0.2 AC1, AC3).
    private func openOnboardingIfPending() async {
        let api = OnboardingAPI(api: env.api)
        // Mạng chậm, vào bằng vai trò đã lưu: giáo viên có thể đang điểm danh, đổi màn sẽ mất phần chưa lưu. Lần mở sau kiểm lại.
        if memberships.stale { return }
        // Vừa chạm push của giáo viên: không gian giáo viên sắp mở đúng tin đó, thiết lập để lần mở sau.
        if push.openRequested(for: Roles.teacher) { return }
        // Lỗi mạng: vào màn chính, lần mở sau kiểm lại.
        guard (try? await api.get())?.current != nil, case .teacher = route else { return }
        // Trả lời chậm: trong lúc chờ, giáo viên đã kịp nhập hoặc đang gửi thì không thay màn.
        guard UnsavedChanges.shared.prompt == nil, !UnsavedChanges.shared.saving else { return }
        route = .onboarding(OnboardingModel(
            api: api,
            plan: PlanClient(api: PlanAPI(api: env.api), onPro: env.attendance.resumeReadOnly)
        ))
    }

    private func checkVersion() async {
        guard let config: AppConfigDTO = try? await env.api.request("GET", "app-config", authorized: false) else { return }
        let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        updateRequired = isVersionBelow(current, config.minSupportedVersion.ios)
    }

    private func fail(_ error: any Error) {
        // Hết phiên thì APIClient đã xóa token và phát sự kiện: về Đăng nhập.
        guard env.auth.hasSession else { return showLogin() }
        let kind = (error as? APIError)?.kind
        route = .failed(offline: kind == .offline || kind == .timeout)
    }

    /// Về Đăng nhập và quên mọi trạng thái của phiên trên máy.
    private func showLogin() {
        invites.sessionEnded()
        session += 1
        deletion.reset()
        deletingAccount = false
        unsyncedPrompt = nil
        openClassesTab = false
        accountEmail = nil
        accountEmailFailed = false
        // Học phí Trọn khóa đang chờ thì giữ: chỉ có id lớp và số tiền, đăng nhập lại vẫn ghi được ở bước 3.
        memberships.clear()
        addingRole = nil
        toastAction = nil
        parentSelectedChild = nil
        push.clearOpenRequest()
        pushRegistration.reset()
        // Mất phiên (kể cả hết hạn, không gọi được /push/unregister): xóa token FCM để push của người cũ không tới máy nữa.
        if push.fcmToken != nil {
            Task { await FirebasePush.deleteToken(); push.receive(token: nil) }
        }
        // Hết phiên hay đăng xuất: bỏ gắn chủ để SyncEngine không gửi gì; lô giữ nguyên chờ chủ đó đăng nhập lại.
        env.attendance.unbindOwner()
        today = Self.makeToday(env, memberships: memberships, savedSchedule: savedSchedule)
        todayMembership = nil
        todayTenant = nil
        if case .login = route { return }
        route = .login(LoginModel(auth: env.auth, google: env.google) { [weak self] user in
            // Đăng nhập xong: tải vai trò rồi mở đúng nơi.
            self?.env.attendance.rememberUser(user.id)
            await self?.enter()
        })
    }
}

/// Hộp hỏi trước khi đăng xuất. `count` `nil` = không đọc được máy còn gì: vẫn hỏi.
struct UnsyncedPrompt: Equatable {
    let count: Int?
    /// Lần ghi thu chưa rõ kết quả.
    var attempts = 0

    var title: String {
        guard let count else { return String(localized: "logout.pending.titleUnknown") }
        if attempts == 0 { return String(localized: "logout.pending.title \(count)") }
        return count == 0 ? String(localized: "logout.attempts.title \(attempts)") : String(localized: "logout.both.title")
    }

    var body: String {
        var parts: [String] = []
        if count == nil || attempts == 0 {
            parts.append(String(localized: "logout.pending.body"))
        } else if let count, count > 0 {
            parts.append(String(localized: "logout.both.body \(count)"))
        }
        if attempts > 0 { parts.append(String(localized: "logout.attempts.body")) }
        // Không đọc được thì có thể cũng còn lần ghi thu.
        if attempts > 0 || count == nil { parts.append(String(localized: "logout.attempts.check")) }
        return parts.joined(separator: "\n\n")
    }

    /// `nil` = chắc chắn không còn gì, đăng xuất luôn.
    @MainActor static func make(_ unsynced: () async throws -> OutboxSessions, _ attempts: () async throws -> Int) async -> UnsyncedPrompt? {
        do {
            let prompt = UnsyncedPrompt(count: try await unsynced().pending.count, attempts: try await attempts())
            return prompt == UnsyncedPrompt(count: 0) ? nil : prompt
        } catch {
            return UnsyncedPrompt(count: nil)
        }
    }
}
