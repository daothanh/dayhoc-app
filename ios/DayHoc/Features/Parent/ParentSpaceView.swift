import SwiftUI

/// Không gian phụ huynh: Bottom Nav `Parent` Con · Lịch · Học phí · Thông báo. Tab Con, Học phí (P03) và Thông báo chạy; Lịch
/// `Disabled` như P05 tới khi có màn (#47). Tab Thông báo có huy hiệu số chưa đọc. Chưa đồng ý điều khoản thì hiện P01a thay cho nội dung, ẩn Bottom Nav.
/// Đăng xuất, Xóa tài khoản: khối "Tài khoản" ở cuối tab Con (không gian phụ huynh không có tab Thêm).
struct ParentSpaceView: View {
    let app: AppModel
    @State private var model: ParentModel
    @State private var notifications: NotificationsModel
    @State private var tab = 0
    @Environment(\.scenePhase) private var scenePhase
    /// P04 đang mở (màn đẩy).
    @State private var absence: AbsenceRoute?
    /// P04 đang hiện xác nhận đã gửi (P04a).
    @State private var absenceSent = false
    @State private var invoices: InvoicesModel
    /// P03 chi tiết hóa đơn đang mở (màn đẩy từ tab Học phí hoặc thông báo).
    @State private var invoice: InvoiceRoute?
    /// Khối Điểm ở tab Con; P20 dùng chung.
    @State private var grades: FamilyGradesModel
    /// P20 đang mở (màn đẩy từ khối Điểm hoặc tin "có điểm mới").
    @State private var openGrades: ChildGradesRoute?
    @State private var online: Bool

    init(app: AppModel) {
        self.app = app
        let parent = ParentModel(
            source: ParentAPI(api: app.api),
            remembered: { [weak app] in app?.parentSelectedChild },
            remember: { [weak app] in app?.parentSelectedChild = $0 },
            cache: app.familyCache
        )
        _model = State(initialValue: parent)
        let scores = FamilyGradesModel(source: ParentAPI(api: app.api), cache: app.familyCache)
        scores.onError = { [weak parent] error in
            Task {
                await parent?.handleAPIError(error)
                // Máy khác vừa gỡ con: tải lại danh sách con để báo và sang con khác.
                if error.status == 404 { await parent?.refreshChildren() }
            }
        }
        _grades = State(initialValue: scores)
        _online = State(initialValue: app.connectivity.isOnline)
        let memberships = app.memberships
        let n = NotificationsModel(source: NotificationsAPI(api: app.api), membershipId: memberships.active?.id)
        n.onError = { [weak parent, weak memberships] error in
            await parent?.handleAPIError(error)
            memberships?.onRoleError(error)
        }
        _notifications = State(initialValue: n)
        let fees = InvoicesModel(source: ParentAPI(api: app.api))
        fees.onError = { [weak parent] in await parent?.handleAPIError($0) }
        _invoices = State(initialValue: fees)
    }

    private var items: [DhNavItem] {
        [
            DhNavItem(id: 0, label: "nav.child", icon: "person", systemIcon: true),
            DhNavItem(id: 1, label: "nav.schedule", icon: "calendar", enabled: false),
            DhNavItem(id: parentFeesTab, label: "nav.fees", icon: "wallet"),
            DhNavItem(id: parentNotificationsTab, label: "nav.notifications", icon: "bell", systemIcon: true, badge: notifications.unreadCount),
        ]
    }

    /// Chờ biết đã đồng ý điều khoản (Ready hoặc Failed) rồi mới gọi `/notifications`.
    private var canLoadNotifications: Bool { model.phase == .ready || model.phase == .failed }

    /// Con mà tab Con đang hiện (không bị màn đẩy che): điểm tải lại mỗi khi con này, tab hoặc mạng đổi.
    private var childOnScreen: String? {
        model.phase == .ready && tab == 0 && openGrades == nil && absence == nil && invoice == nil ? model.selectedId : nil
    }

    /// Điểm của tin, mở được ngay. Hóa đơn hoặc báo vắng đang nhập dở, đang gửi thì chờ đóng: nội dung ở đó không được mất.
    /// Xác nhận đã gửi báo vắng (P04a) cũng chờ phụ huynh tự đóng.
    private var gradeToOpen: GradeRef? {
        let busy = (invoice != nil || absence != nil) && (absenceSent || UnsavedChanges.shared.prompt != nil || UnsavedChanges.shared.saving)
        return model.phase == .ready && !busy ? model.openGrade : nil
    }

    private func showGrades() { if let childOnScreen { grades.show(childOnScreen) } }

    /// Chạm một tin, hoặc push vừa chạm có màn đích.
    private func open(_ item: NotificationItem) {
        if let id = item.invoiceId {
            invoice = InvoiceRoute(id: id)
        } else if let target = item.child {
            tab = 0
            Task { await model.openChild(target) }
        }
    }

    var body: some View {
        let consent = model.phase == .consent
        // Mất mạng mà chưa tải được gì: tab Con nói lý do thay cho banner.
        let noData = model.phase == .failed && model.offline
        RoleSpace(app: app, title: consent ? nil : (tab == parentNotificationsTab ? "nav.notifications" : tab == parentFeesTab ? "nav.fees" : "nav.child"), trailing: {
            if noData && tab == 0 {
                DhChip(text: String(localized: "today.sync.offline"), style: .dashed).padding(.trailing, TeachHubTokens.Dimens.spacingContent)
            }
            // "Đọc hết" như màn của giáo viên: gửi cả tin loại lạ chưa đọc để huy hiệu về đúng số server.
            if !consent && tab == parentNotificationsTab { NotificationsReadAllButton(model: notifications) }
        }) {
            // ZStack, không Group: `.task` trên Group gắn vào từng con, đổi P01a ↔ tab Con sẽ tải lại mãi khi tuần trả 403.
            ZStack {
                if consent {
                    ConsentContent(termsVersion: model.termsVersion, accepting: model.accepting, error: model.consentError, onAccept: { Task { await model.accept() } }) {
                        AccountTextButtons(onLogout: app.requestLogout, onDelete: deleteAccount)
                    }
                } else if tab == parentNotificationsTab {
                    VStack(spacing: 0) {
                        if model.offline || notifications.offline {
                            DhOfflineBanner(title: "parent.offline.title", description: "parent.offline.body")
                        }
                        NotificationsList(
                            model: notifications,
                            emptyBody: "notifications.parentEmpty.body",
                            onOpen: open
                        ) {
                            app.toast = String(localized: "notifications.refreshFailed")
                        }
                    }
                    .frame(maxHeight: .infinity, alignment: .top)
                    .safeAreaInset(edge: .bottom) { DhBottomNav(items: items, selected: $tab) }
                } else if tab == parentFeesTab {
                    VStack(spacing: 0) {
                        if model.offline || invoices.offline {
                            DhOfflineBanner(title: "parent.offline.title", description: "parent.offline.body")
                        }
                        InvoicesList(model: invoices, children: model.children, timeZone: model.timeZone) { invoice = InvoiceRoute(id: $0) }
                    }
                    .frame(maxHeight: .infinity, alignment: .top)
                    .safeAreaInset(edge: .bottom) { DhBottomNav(items: items, selected: $tab) }
                } else {
                    VStack(spacing: 0) {
                        if model.phase == .ready, grades.state.studentId == model.selectedId, grades.state.classes != nil, grades.state.offline || grades.state.stale {
                            SavedGradesBanner(loadedAt: grades.state.loadedAt, offline: grades.state.offline, timeZone: model.timeZone)
                        } else if model.offline && !noData {
                            DhOfflineBanner(title: "parent.offline.title", description: "parent.offline.body")
                        }
                        switch model.phase {
                        case .loading:
                            ParentSkeleton()
                        case .failed:
                            ScrollView {
                                DhEmptyState(
                                    title: noData ? "parent.offline.title" : "parent.loadFailed",
                                    description: noData ? String(localized: "parent.offline.body") : nil,
                                    actionTitle: "retry",
                                    illustration: noData ? .student : .calendar,
                                    loading: model.retrying
                                ) { Task { await model.load() } }
                                AccountSection(onLogout: app.requestLogout, onDelete: deleteAccount).padding(TeachHubTokens.Dimens.spacingPage)
                            }
                        default:
                            ChildTab(
                                model: model, grades: grades, onLogout: app.requestLogout, onDelete: deleteAccount, onInviteLink: app.invites.receive, onOpenFees: openFees,
                                onOpenGrades: { child, ref in openGrades = ChildGradesRoute(studentId: child.id, studentName: child.fullName, ref: ref) }
                            ) { child in
                                absence = AbsenceRoute(studentId: child.id, studentName: child.fullName)
                            }
                        }
                    }
                    .frame(maxHeight: .infinity, alignment: .top)
                    .safeAreaInset(edge: .bottom) { DhBottomNav(items: items, selected: $tab) }
                }
            }
            // Đóng màn đẩy thì `.task` chạy lại: danh sách con đã có, `refreshChildren` làm mới ngầm chứ không nháy khung tải.
            .task { if model.phase != .ready { await model.load() } }
            .trackOnline(app.connectivity, $online)
            .onChange(of: online) { _, on in
                if on, model.offline { Task { await model.reconnected() } }
                showGrades()
            }
            .onChange(of: childOnScreen, initial: true) { showGrades() }
            .onChange(of: gradeToOpen) { _, ref in
                guard let ref else { return }
                model.gradeOpened()
                // Đã sang tab khác trong lúc chờ thì thôi.
                guard tab == 0, let child = model.selected else { return }
                // Tải lại trước khi mở: bản đang có trong bộ nhớ cũ hơn tin, chưa có điểm này không có nghĩa là đã xóa.
                grades.show(child.id)
                (invoice, absence) = (nil, nil)
                openGrades = ChildGradesRoute(studentId: child.id, studentName: child.fullName, ref: ref)
            }
            .onChange(of: notifications.open) { _, item in
                guard let item else { return }
                notifications.opened()
                if tab == parentNotificationsTab { open(item) }
            }
            // Tải một lần cho huy hiệu khi đã qua P01a, và tải lại mỗi lần mở tab Thông báo.
            .task(id: "\(canLoadNotifications)-\(tab)") {
                let notLoaded = notifications.loading || notifications.failed
                guard canLoadNotifications, tab == parentNotificationsTab || notLoaded else { return }
                await notifications.refresh()
            }
            .onChange(of: tab) { if tab != parentNotificationsTab { notifications.forgetPushed() } }
            .task(id: tab) {
                if tab == 0 { await model.refreshChildren() }
            }
            // Tab Học phí tải lại mỗi lần mở (trạng thái hóa đơn đổi khi giáo viên ghi thu).
            .task(id: "fees-\(canLoadNotifications)-\(tab)") {
                if canLoadNotifications, tab == parentFeesTab { await invoices.refresh() }
            }
            // Chạm vào push (kể cả lúc app khởi động nguội) → tab Thông báo, tiêu thụ một lần.
            .onChange(of: app.push.openRequested(for: Roles.parent), initial: true) {
                let waiting = app.push.openRequested(for: Roles.parent)
                tab = parentTab(afterPush: app.push, current: tab)
                guard waiting, !app.push.openRequested(for: Roles.parent) else { return }
                openGrades = nil
                // Chưa qua P01a thì chỉ ghi nhớ để mở sau khi qua.
                notifications.expectPushed(app.push.takeNotificationId() ?? "")
                if canLoadNotifications { Task { await notifications.refresh() } }
            }
            // Push đến lúc app đang mở, hoặc quay lại từ nền: tải lại cho huy hiệu.
            .onChange(of: app.foregroundPushes) { if canLoadNotifications { Task { await notifications.refresh() } } }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await model.refreshChildren() } }
                if phase == .active { showGrades() }
                if phase == .active, canLoadNotifications { Task { await notifications.refresh() } }
                if phase == .active, canLoadNotifications, tab == parentFeesTab { Task { await invoices.refresh() } }
            }
            // Em đang lọc ở tab Học phí vừa bị gỡ (hoặc không còn chip để bỏ lọc): bỏ lọc kẻo kẹt.
            .onChange(of: model.phase == .ready ? model.children.map(\.id) : nil) { _, _ in
                guard model.phase == .ready else { return }
                Task { await invoices.select(invoiceFilter(invoices.studentId, model.children)) }
            }
            .navigationDestination(item: $absence) { route in
                AbsenceHost(app: app, route: route, onSent: { absenceSent = true }) { absence = nil }
            }
            .navigationDestination(item: $invoice) { route in
                InvoiceHost(app: app, route: route, timeZone: model.timeZone) { invoice = nil }
            }
            .navigationDestination(item: $openGrades) { route in
                ChildGradesView(
                    model: grades, route: route, online: online, timeZone: model.timeZone, onMessage: { app.toast = $0 },
                    onBack: { openGrades = nil }, onRefused: { openGrades = nil },
                    onClassGone: {
                        app.toast = String(localized: "parent.grades.gone")
                        openGrades = nil
                    }
                )
                // Tin khác mở khi P20 còn hiện: màn mới, cuộn lại từ đầu.
                .id(route.id)
                // `.task` của tab Con dừng khi bị màn này che.
                .trackOnline(app.connectivity, $online)
            }
            // Quay lại từ P03 (kể cả đóng vì CONSENT_REQUIRED): tải lại để mở P01a nếu cần và cập nhật trạng thái hóa đơn.
            .onChange(of: invoice) { _, now in
                guard now == nil else { return }
                Task {
                    await model.refreshAbsences()
                    if tab == parentFeesTab { await invoices.refresh() }
                }
            }
            // Quay lại từ P04 (gửi xong, hoặc đóng vì CONSENT_REQUIRED): tải lại danh sách báo vắng.
            .onChange(of: absence) { _, now in
                absenceSent = false
                if now == nil { Task { await model.refreshAbsences() } }
            }
            .onChange(of: model.notice) { _, notice in
                guard let notice else { return }
                app.toast = String(localized: notice == .generic || notice == .network ? "absence.cancel.failed" : notice.message)
                model.noticeShown()
            }
            .onChange(of: model.added) { _, name in
                guard let name else { return }
                app.toast = String(localized: "parent.invite.added \(name)")
                model.addedShown()
            }
            .onChange(of: model.goneChild) { _, gone in
                guard let gone else { return }
                app.toast = gone.name.map { String(localized: "parent.child.gone \($0)") } ?? String(localized: "parent.child.goneUnknown")
                model.goneShown()
            }
        }
    }

    /// Chỉ lọc khi có chip để bỏ lọc.
    private func openFees(_ studentId: String) {
        tab = parentFeesTab
        Task { await invoices.select(invoiceFilter(studentId, model.children)) }
    }

    private func deleteAccount() { app.deletingAccount = true }
}

let parentFeesTab = 2
let parentNotificationsTab = 3

/// Có lần chạm push đang chờ thì tiêu thụ và trả tab Thông báo; không thì giữ `current`.
/// Push của vai trò giáo viên thì để nguyên cho không gian giáo viên mở khi người dùng chuyển vai trò.
@MainActor
func parentTab(afterPush push: PushController, current: Int) -> Int {
    guard push.openRequested(for: Roles.parent) else { return current }
    return push.consumeOpenRequest() ? parentNotificationsTab : current
}

/// Giữ `AbsenceModel` suốt đời màn P04.
private struct AbsenceHost: View {
    let route: AbsenceRoute
    let onSent: () -> Void
    let onClose: () -> Void
    @State private var model: AbsenceModel

    init(app: AppModel, route: AbsenceRoute, onSent: @escaping () -> Void, onClose: @escaping () -> Void) {
        self.route = route
        self.onSent = onSent
        self.onClose = onClose
        _model = State(initialValue: AbsenceModel(
            source: ParentAPI(api: app.api), studentId: route.studentId, preferredSessionId: route.sessionId, connectivity: app.connectivity
        ))
    }

    var body: some View {
        AbsenceView(model: model, studentName: route.studentName, onClose: onClose)
            .onChange(of: model.phase) { if model.phase == .done { onSent() } }
    }
}

/// Giữ `InvoiceDetailModel` suốt đời màn P03.
private struct InvoiceHost: View {
    let app: AppModel
    let timeZone: TimeZone
    let onClose: () -> Void
    @State private var model: InvoiceDetailModel
    @State private var claim: PaymentClaimModel

    init(app: AppModel, route: InvoiceRoute, timeZone: TimeZone, onClose: @escaping () -> Void) {
        self.app = app
        self.timeZone = timeZone
        self.onClose = onClose
        let source = ParentAPI(api: app.api)
        _model = State(initialValue: InvoiceDetailModel(source: source, invoiceId: route.id))
        _claim = State(initialValue: PaymentClaimModel(
            source: source, uploader: FileUploader(source: FilesAPI(api: app.api)), invoiceId: route.id, connectivity: app.connectivity
        ))
    }

    var body: some View {
        InvoiceDetailView(
            model: model, claim: claim, timeZone: timeZone, testReceipt: UITestLaunch.receipt, loadBanks: app.banks.get,
            onToast: { app.toast = $0 }, onClose: onClose
        )
    }
}

private struct ParentSkeleton: View {
    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSkeletonRow()
            DhSkeletonCard()
            DhSkeletonCard()
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
    }
}

/// [P01a] Đồng ý xử lý dữ liệu (Figma C16): tick rồi mới bấm được "Đồng ý & tiếp tục". Dùng chung với thẻ lời mời.
struct ConsentContent<Footer: View>: View {
    let termsVersion: String?
    let accepting: Bool
    let error: ConsentError?
    let onAccept: () -> Void
    @ViewBuilder let footer: () -> Footer

    @State private var checked = false
    @State private var details = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    Text("parent.consent.title").dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                    Text("parent.consent.body").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                    DhCard(style: checked ? .emphasis : .default) {
                        Button { checked.toggle() } label: {
                            HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingControl) {
                                RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.checkboxRadius)
                                    .fill(checked ? colors.primary : colors.surface)
                                    .overlay(RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.checkboxRadius)
                                        .stroke(checked ? colors.primary : colors.outline, lineWidth: 1.5))
                                    .overlay { if checked { Image("ic_check").renderingMode(.template).resizable().padding(3).foregroundStyle(colors.onPrimary) } }
                                    .frame(width: 20, height: 20)
                                Text("parent.consent.check").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(.isToggle)
                        .accessibilityAddTraits(checked ? .isSelected : [])
                        .accessibilityIdentifier("parent.consent.check")
                        DhTextButton(title: "parent.consent.details") { details = true }
                    }
                    if let error {
                        Text(errorKey(error)).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                DhPrimaryButton(title: "parent.consent.accept", isLoading: accepting, identifier: "parent.consent.accept", action: onAccept)
                    .disabled(!checked)
                footer()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .onChange(of: termsVersion) { checked = false }
        .sheet(isPresented: $details) {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "parent.consent.sheetTitle") { details = false }
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        // shortcut: tóm tắt cố định; thay bằng văn bản chính sách theo `termsVersion` khi backend có endpoint nội dung.
                        Text("parent.consent.sheetBody").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                        if let version = termsVersion {
                            Text("parent.consent.version \(version)").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .scrollBounceBehavior(.basedOnSize)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .presentationDetents([.medium, .large])
            .presentationBackground(colors.surface)
        }
    }

    private func errorKey(_ e: ConsentError) -> LocalizedStringKey {
        switch e {
        case .network: "error.offline"
        case .stale: "parent.consent.errorStale"
        case .generic: "parent.consent.errorGeneric"
        }
    }
}

/// Tab Con (P02 rút gọn, Figma C17): đầu trang chọn con, thẻ chuyên cần tuần.
private struct ChildTab: View {
    let model: ParentModel
    let grades: FamilyGradesModel
    let onLogout: () async -> Void
    let onDelete: () -> Void
    /// Dán link ở P05a: mở thẻ lời mời với mã trong link.
    let onInviteLink: (String) -> Void
    /// Tab Học phí của em đang nghỉ.
    let onOpenFees: (_ studentId: String) -> Void
    let onOpenGrades: (FamilyStudentDTO, GradeRef) -> Void
    let onReportAbsence: (FamilyStudentDTO) -> Void

    @State private var picker = false
    @State private var confirmCancel: AbsenceDTO?
    /// P05a (#45), mở từ màn trống P05 và "Kết nối thêm con" ở C18.
    @State private var invite = false
    /// Bấm "Kết nối thêm con": mở P05a sau khi C18 đóng hẳn (SwiftUI không mở sheet chồng lúc sheet kia đang đóng).
    @State private var inviteAfterPicker = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                if let child = model.selected {
                    // Luôn mở được C18 để tới "Kết nối thêm con", kể cả khi mới có một con.
                    ChildHeader(child: child, canPick: true) { picker = true }
                    // C15: báo vắng đang hiệu lực ở đầu trang, mỗi dòng có "Hủy".
                    ForEach(model.absences) { a in
                        ReportedAbsence(absence: a, timeZone: model.timeZone, cancelling: model.cancelling == a.id) { confirmCancel = a }
                    }
                    if child.away { AwayCard(child: child) { onOpenFees(child.id) } } else {
                        WeekCard(model: model, onRetry: {
                            grades.refresh()
                            Task { await model.retryWeek() }
                        }) { onReportAbsence(child) }
                    }
                    GradesBlock(state: grades.state, studentId: child.id, timeZone: model.timeZone, onRetry: { grades.refresh() }) {
                        onOpenGrades(child, GradeRef(classId: $0.classId, className: $0.className, itemId: nil))
                    }
                } else {
                    // P05 (Figma B16): ẩn quét QR và nhắn giáo viên, chỉ còn nhập mã/dán link.
                    DhEmptyState(
                        title: "parent.empty.title", description: String(localized: "parent.empty.body"),
                        actionTitle: "parent.invite.open", illustration: .student
                    ) { invite = true }
                }
                AccountSection(onLogout: onLogout, onDelete: onDelete)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .sheet(isPresented: $picker, onDismiss: {
            if inviteAfterPicker { invite = true }
            inviteAfterPicker = false
        }) {
            ChildPicker(model: model) { id in
                picker = false
                Task { await model.select(id) }
            } onAddChild: {
                inviteAfterPicker = true
                picker = false
            } onClose: { picker = false }
            // Từ bốn con, sheet nửa màn che mất nút cuối: mở hết chiều cao như Android.
            .presentationDetents(model.children.count > 3 ? [.large] : [.medium, .large])
        }
        .sheet(isPresented: $invite) { InviteSheetView(model: model, onLink: onInviteLink) { invite = false } }
        .onChange(of: model.added) { _, name in if name != nil { invite = false } }
        .overlay {
            if let a = confirmCancel {
                CancelAbsenceDialog(day: isoDate(a.sessionStartsAt).map { formatDay($0, timeZone: model.timeZone) } ?? "") {
                    confirmCancel = nil
                } onConfirm: {
                    confirmCancel = nil
                    Task { await model.cancelAbsence(a.id) }
                }
            }
        }
    }
}

/// Một báo vắng đang hiệu lực (Figma C15): "Đã báo vắng T6 13/11 · Lý do cá nhân", giờ gửi, nút "Hủy".
private struct ReportedAbsence: View {
    let absence: AbsenceDTO
    let timeZone: TimeZone
    let cancelling: Bool
    let onCancel: () -> Void

    var body: some View {
        let day = isoDate(absence.sessionStartsAt).map { formatDay($0, timeZone: timeZone) } ?? ""
        let reason = AbsenceReason(rawValue: absence.reason).map { String(localized: $0.label) } ?? absence.reason
        let sent = isoDate(absence.reportedAt).map { formatTimeDay($0, timeZone: timeZone) } ?? ""
        DhInfoBanner(
            title: "absence.reported.title \(day) \(reason)",
            description: String(localized: "absence.reported.body \(sent)"),
            actionTitle: cancelling ? nil : "absence.cancel",
            onAction: onCancel
        )
    }
}

/// Hỏi trước khi hủy báo vắng (chưa có thiết kế: hộp thoại theo DS).
private struct CancelAbsenceDialog: View {
    let day: String
    let onDismiss: () -> Void
    let onConfirm: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhDialog(onDismiss: onDismiss, buttons: {
            DhDialogButtons(dismissTitle: "absence.cancel.keep", onDismiss: onDismiss, confirmTitle: "absence.cancel.confirm", onConfirm: onConfirm,
                            confirmIdentifier: "absence.cancel.confirm")
        }) {
            Text("absence.cancel.title").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
            Text("absence.cancel.body \(day)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }
}

private struct ChildHeader: View {
    let child: FamilyStudentDTO
    let canPick: Bool
    let onPick: () -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let row = HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhAvatar(name: child.fullName, size: 48)
            VStack(alignment: .leading, spacing: 2) {
                Text(canPick ? "\(child.fullName) ▾" : child.fullName).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                let line = classLine(child)
                if !line.isEmpty { Text(line).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant) }
                if child.away, typeSize >= .xxxLarge { AwayChip(child: child) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if child.away, typeSize < .xxxLarge { AwayChip(child: child) }
        }
        .contentShape(Rectangle())
        if canPick {
            Button(action: onPick) { row }
                .buttonStyle(.plain)
                .accessibilityHint(Text("parent.pickChild"))
                .accessibilityIdentifier("parent.child.header")
        } else {
            row
        }
    }
}

private struct AwayChip: View {
    let child: FamilyStudentDTO

    var body: some View { DhChip(text: awayText(child), style: .dashed) }
}

private func awayText(_ c: FamilyStudentDTO) -> String {
    c.status == "paused" ? String(localized: "studentProfile.statusPaused") : String(localized: "studentProfile.statusLeft")
}

/// Em tạm nghỉ hoặc đã nghỉ (W15, W16): thay thẻ tuần.
private struct AwayCard: View {
    let child: FamilyStudentDTO
    let onOpenFees: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let paused = child.status == "paused"
        let title = awayDay(child).map { paused ? String(localized: "status.pausedTitle \($0)") : String(localized: "status.leftTitle \($0)") }
        DhCard {
            Text(verbatim: title ?? awayText(child)).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
            Text(paused ? "parent.pausedBody" : "parent.leftBody").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
            DhSecondaryButton(title: "parent.openFees", fullWidth: false, small: true, identifier: "parent.openFees", action: onOpenFees)
        }
    }
}

private struct WeekCard: View {
    let model: ParentModel
    let onRetry: () -> Void
    let onReportAbsence: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhCard {
            HStack {
                let title = model.weekDay.map { String(localized: "parent.week.other \(weekRange($0))") }
                    ?? String(localized: "parent.week.title")
                Text(verbatim: title).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let week = model.week, week.recorded > 0 {
                    DhChip(
                        text: String(localized: "parent.week.attended \(week.attended) \(week.recorded)"),
                        style: week.attended == week.recorded ? .success : .warning
                    )
                }
            }
            if let week = model.week {
                HStack(spacing: 0) {
                    ForEach(week.days, id: \.weekday) { DayCell(day: $0, today: isToday($0)) }
                }
                let legend = String(localized: "parent.week.legend")
                let next = week.next.map { String(localized: "parent.week.next \($0)") }
                Text([legend, next].compactMap { $0 }.joined(separator: " · "))
                    .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            } else if model.weekFailed {
                Text("parent.week.failed").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                DhTextButton(title: "retry", action: onRetry)
            } else {
                DhSkeletonBar(height: 48, radius: 10)
                DhSkeletonBar(width: 200, height: 9)
            }
            if model.weekDay != nil {
                DhTextButton(title: "parent.week.back") { Task { await model.showThisWeek() } }
            }
            DhSecondaryButton(title: "absence.report", fullWidth: false, small: true, identifier: "parent.absence.report", action: onReportAbsence)
        }
    }

    private func isToday(_ d: WeekDay) -> Bool {
        guard model.weekDay == nil else { return false }
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = model.timeZone
        let c = cal.dateComponents([.day, .month], from: Date())
        return c.day == d.day && c.month == d.month
    }
}

private struct DayCell: View {
    let day: WeekDay
    let today: Bool

    @Environment(\.dhColors) private var colors

    var body: some View {
        let (glyph, tint): (String, Color) = switch day.mark {
        case .present: ("●", colors.success)
        case .late: ("●", colors.warning)
        case .absent: ("○", colors.error)
        case .excused: ("P", colors.warning)
        case .notRecorded: ("–", colors.onSurfaceVariant)
        case .upcoming: ("◌", colors.onSurface)
        case .cancelled: ("×", colors.onSurfaceVariant)
        case .none: ("·", colors.onSurfaceVariant)
        }
        let label = weekdayShort(day.weekday)
        VStack(spacing: 4) {
            Text(label).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            Text(glyph).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(tint)
        }
        .frame(maxWidth: .infinity, minHeight: 56)
        .background(
            day.mark == .absent ? colors.error.opacity(0.08) : (today ? colors.surfaceContainerLow : colors.surface),
            in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("\(label) \(day.day)/\(day.month): \(String(localized: markKey))"))
    }

    private var markKey: String.LocalizationValue {
        switch day.mark {
        case .present: "parent.mark.present"
        case .late: "parent.mark.late"
        case .absent: "parent.mark.absent"
        case .excused: "parent.mark.excused"
        case .notRecorded: "parent.mark.notRecorded"
        case .upcoming: "parent.mark.upcoming"
        case .cancelled: "parent.mark.cancelled"
        case .none: "parent.mark.none"
        }
    }
}

/// [C18] Sheet chọn con: con đang xem nổi bật kèm chip "Đang xem", cuối sheet "Kết nối thêm con" mở P05a.
private struct ChildPicker: View {
    let model: ParentModel
    let onSelect: (String) -> Void
    let onAddChild: () -> Void
    let onClose: () -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "parent.pickChild", onClose: onClose)
            // Nhiều con, chữ lớn: cuộn được tới nút cuối; sheet kéo lên được hết chiều cao.
            ScrollView { rows }.scrollBounceBehavior(.basedOnSize)
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .presentationBackground(colors.surface)
    }

    private var rows: some View {
        let stacked = typeSize >= .xxxLarge
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            ForEach(model.children) { c in
                let current = c.id == model.selectedId
                let line = classLine(c)
                DhListRow(
                    title: "\(c.fullName)",
                    subtitle: line.isEmpty ? nil : line,
                    onTap: { current ? onClose() : onSelect(c.id) },
                    highlighted: current,
                    // Chữ to: hai nhãn cạnh nhau ép tên thành cột một chữ.
                    below: c.away && stacked ? AnyView(AwayChip(child: c)) : nil,
                    leading: { DhAvatar(name: c.fullName) },
                    trailing: {
                        if c.away, !stacked { AwayChip(child: c) }
                        if current { DhChip(text: String(localized: "parent.viewing"), style: .filled) } else { DhChevron() }
                    }
                )
            }
            DhSecondaryButton(title: "parent.addChild", icon: "plus", identifier: "parent.addChild", action: onAddChild)
        }
    }
}
