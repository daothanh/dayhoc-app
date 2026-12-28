import SwiftUI

/// Khung chung của mỗi không gian vai trò: App Bar `Root` có C20 Chip vai trò mở [T00] Chuyển vai trò.
struct RoleSpace<Content: View, Trailing: View>: View {
    let app: AppModel
    /// Tiêu đề cạnh chip vai trò (Figma `Root`); `nil` thì chỉ có chip.
    var title: LocalizedStringKey?
    @ViewBuilder let trailing: () -> Trailing
    @ViewBuilder let content: () -> Content

    @State private var switcher = false
    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                DhAppBar(title: title, leading: { RoleChip(store: app.memberships) { switcher = true } }, trailing: trailing)
                content()
            }
            .toolbar(.hidden, for: .navigationBar)
            .dhScreen()
        }
        .sheet(isPresented: $switcher) {
            RoleSwitcher(store: app.memberships) { m in
                switcher = false
                Task { await app.switchTo(m) }
            } onAddRole: {
                switcher = false
                app.addRole()
            }
            .presentationDetents([.medium, .large])
        }
    }
}

extension RoleSpace where Trailing == EmptyView {
    init(app: AppModel, @ViewBuilder content: @escaping () -> Content) {
        self.init(app: app, title: nil, trailing: { EmptyView() }, content: content)
    }
}

/// C20 Chip vai trò, chạm mở T00. Một vai trò cũng mở được, để tới "Thêm vai trò".
private struct RoleChip: View {
    let store: MembershipStore
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let active = store.active {
            Button(action: onTap) {
                HStack(spacing: 6) {
                    RoleAvatar(role: active.role, size: 24)
                    Text(Roles.name(active.role)).font(.footnote.bold())
                    Image(systemName: "chevron.down").font(.caption2.bold())
                }
                .padding(.leading, 4)
                .padding(.trailing, 10)
                .frame(minHeight: 32)
                .fixedSize()
                .overlay(Capsule().stroke(colors.outlineVariant, lineWidth: 1.5))
                .foregroundStyle(colors.onSurface)
                // Chip cao 32: nới vùng chạm lên 44, kể cả khoảng trống giữa các chữ.
                .contentShape(Rectangle().inset(by: -6))
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("role.chipLabel \(String(localized: Roles.name(active.role)))"))
            .accessibilityHint(Text("role.chipHint"))
        }
    }
}

/// [T00] Chuyển vai trò: chỉ đổi vai trò đang mở ở shell rồi điều hướng, không đăng nhập lại,
/// nên dưới 1 giây (US-0.11 AC1). Dòng của vai trò hiện tại không bấm được.
private struct RoleSwitcher: View {
    let store: MembershipStore
    let onSelect: (MembershipDTO) -> Void
    let onAddRole: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        NavigationStack {
            List {
                ForEach(store.items, id: \.id) { m in
                    let current = m.id == store.active?.id
                    Button {
                        onSelect(m)
                    } label: {
                        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                            RoleAvatar(role: m.role, size: 36)
                            VStack(alignment: .leading) {
                                Text(Roles.name(m.role))
                                // Phạm vi lấy từ nhãn API ("Giáo viên · Cô Lan" → "Cô Lan"), không có thì mô tả vai trò.
                                if let range = m.label.range(of: " · ") {
                                    Text(m.label[range.upperBound...])
                                        .font(.footnote)
                                        .foregroundStyle(colors.onSurfaceVariant)
                                } else {
                                    Text(Roles.description(m.role))
                                        .font(.footnote)
                                        .foregroundStyle(colors.onSurfaceVariant)
                                }
                            }
                            Spacer()
                            if current { Image(systemName: "checkmark") }
                        }
                        .foregroundStyle(colors.onSurface)
                    }
                    .disabled(current)
                }
                Button(action: onAddRole) {
                    Label("role.add", systemImage: "plus").foregroundStyle(colors.onSurface)
                }
            }
            .navigationTitle("role.switchTitle")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}

private struct RoleAvatar: View {
    let role: String
    let size: CGFloat

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(String(String(localized: Roles.name(role)).prefix(1)))
            .font(.system(size: size * 0.45, weight: .bold))
            .foregroundStyle(colors.onPrimary)
            .frame(width: size, height: size)
            .background(colors.primary, in: Circle())
    }
}

/// Không gian giáo viên: 5 tab Hôm nay · Lịch · Lớp · Học phí · Thêm (Figma C02 `Teacher`).
/// Nội dung các tab làm ở NA-06, NA-08; Học phí có mục Kỳ này (T10) và Công nợ (T11); tab Thêm (T15).
struct TeacherSpaceView: View {
    let app: AppModel

    @State private var tab = 0
    /// Buổi đang mở ở sheet T05a, và buổi đang mở ở T04 (màn đẩy, không bottom nav).
    @State private var sheet: TodaySession?
    @State private var attendance: AttendanceRoute?
    /// [T05d] Lịch sử sửa điểm danh (màn đẩy từ sheet T05a).
    @State private var history: AttendanceHistoryRoute?
    @State private var online = true
    /// Việc cần báo sau khi điểm danh của em đã nghỉ gửi nền xong.
    @State private var followUps: [AttendanceFollowUp] = []
    /// T03b Thông báo (màn đẩy).
    @State private var notifications = false
    /// Như trên, phủ lên màn đẩy đang mở khi chạm push.
    @State private var notificationsOver = false
    /// T05b Dời buổi / Tạo buổi bù (màn đẩy) và buổi đang hỏi hủy T05c (dialog).
    @State private var change: SessionChangeRoute?
    @State private var cancelling: TodaySession?
    /// T06 Chi tiết lớp (màn đẩy).
    @State private var classDetail: ClassDetailRoute?
    /// T06c Tạo, sửa lớp (màn đẩy, mở từ danh sách lớp hoặc từ T06).
    @State private var classForm: ClassFormRoute?
    /// [T20] Sổ điểm của lớp đã lưu trữ (màn đẩy từ danh sách lớp).
    @State private var archivedGrades: ArchivedGradesRoute?
    /// Đang tìm form đầu điểm dở để mở lại; push chờ xong để phủ lên form chứ không bị form che.
    @State private var restoring = true
    /// [T06L] Danh sách lớp, giữ suốt đời không gian giáo viên để đổi tab không tải lại từ đầu.
    @State private var classes: ClassesModel
    /// [T05] Lịch tuần, giữ suốt đời không gian giáo viên.
    @State private var schedule: ScheduleModel
    /// [T10] Học phí · Kỳ này, giữ suốt đời không gian giáo viên.
    @State private var fees: FeesModel
    /// [T11] Học phí · Công nợ, giữ suốt đời không gian giáo viên.
    @State private var debts: ReceivablesModel
    @State private var claims: PendingClaimsModel
    /// [T12] Học phí · Tổng quan, giữ suốt đời không gian giáo viên.
    @State private var overview: OverviewModel
    @State private var feesSection = FeesSection.period
    /// [T15] Thêm, giữ suốt đời không gian giáo viên.
    @State private var more: MoreModel
    /// [T10a] Chi tiết hóa đơn (màn đẩy từ T10) và [T11d] Công nợ của học sinh (màn đẩy từ T11).
    @State private var invoiceRoute: TeacherInvoiceRoute?
    @State private var debtRoute: StudentDebtRoute?
    /// [T17] Tài khoản nhận tiền (màn đẩy từ T15, hoặc từ T10 khi chốt mà chưa có tài khoản).
    @State private var payout: PayoutRoute?
    /// [T11c] Xử lý báo chuyển khoản (màn đẩy từ T11).
    @State private var claimRoute: TransferClaimRoute?
    /// [T14] Gói của bạn (màn đẩy từ T15).
    @State private var plan = false
    /// [T18], [T19] Cài đặt chung của giáo viên (màn đẩy từ T15).
    @State private var dunning = false
    @State private var quietHours = false
    /// [T12b] Khoản thu của tháng (màn đẩy từ T12).
    @State private var paymentsRoute: PaymentsRoute?
    /// [T13] Tuân thủ & thuế (màn đẩy từ T15).
    @State private var compliance: ComplianceRoute?
    @Environment(\.dhColors) private var colors
    @Environment(\.scenePhase) private var scenePhase

    init(app: AppModel) {
        self.app = app
        _online = State(initialValue: app.connectivity.isOnline)
        _classes = State(initialValue: ClassesModel(source: ClassesAPI(api: app.api), onAllWritable: app.attendance.resumeReadOnly))
        _schedule = State(initialValue: ScheduleModel(source: ScheduleAPI(api: app.api), timeZone: app.today.timeZone, savedSchedule: app.savedSchedule))
        _fees = State(initialValue: FeesModel(source: FeesAPI(api: app.api)))
        _more = State(initialValue: MoreModel(
            timeZone: app.today.timeZone, loadPayouts: PayoutAPI(api: app.api).list, loadBanks: app.banks.get,
            settings: SettingsAPI(api: app.api), compliance: ComplianceAPI(api: app.api)
        ) { [api = app.api] in try await api.request("GET", "plan-usage") })
        _debts = State(initialValue: ReceivablesModel(source: ReceivablesAPI(api: app.api)))
        _claims = State(initialValue: PendingClaimsModel(source: TransferClaimAPI(api: app.api)))
        _overview = State(initialValue: OverviewModel(source: ReportsAPI(api: app.api)))
    }

    private var today: TodayModel { app.today }

    private var feesContext: FeesContext {
        FeesContext(app: app, onChanged: { invoice in Task { await fees.markChanged(invoice) } }, onToast: { app.toast = $0 })
    }

    /// Form lớp đóng sau khi lưu (tạo ở danh sách, sửa từ T06): toast + tải lại danh sách.
    /// Lưu trữ xong thì lớp không còn để xem: về thẳng danh sách. Lưu thường: về T06, T06 tự tải lại.
    private func classFormDone(_ done: ClassFormDone) {
        if done == .archived { classDetail = nil }
        app.toast = switch done {
        case .created: String(localized: "classForm.doneCreated")
        case .createdWithPro: String(localized: "plan.savedClass")
        case .saved: String(localized: "classForm.doneSaved")
        case .archived: String(localized: "classForm.doneArchived")
        }
        Task { await classes.refresh() }
    }

    private let items = [
        DhNavItem(id: 0, label: "nav.today", icon: "home-2"),
        DhNavItem(id: 1, label: "nav.schedule", icon: "calendar"),
        DhNavItem(id: 2, label: "nav.classes", icon: "users-group-rounded"),
        DhNavItem(id: 3, label: "nav.fees", icon: "wallet"),
        DhNavItem(id: 4, label: "nav.more", icon: "widget"),
    ]

    var body: some View {
        RoleSpace(
            app: app,
            title: items[tab].label,
            trailing: { TeacherAppBarActions(model: today, onBell: { notifications = true }) },
            content: { teacherTail }
        )
        .environment(\.coverCloses, app.coverCloses)
        .trackOnline(app.connectivity, $online)
    }

    /// Đuôi chuỗi modifier: đổi tab từ push, báo lỗi tải, đồng bộ khi app hoạt động lại.
    @ViewBuilder
    private var teacherTail: some View {
        teacherNavigation
            .onChange(of: app.openClassesTab, initial: true) { _, open in
                guard open else { return }
                app.openClassesTab = false
                tab = 2
            }
            // Chạm vào push (kể cả lúc app khởi động nguội) → mở Thông báo, tiêu thụ một lần.
            // Màn Xóa tài khoản đang mở thì chờ nó đóng.
            .onChange(of: app.push.openRequested(for: Roles.teacher) && !app.deletingAccount && !restoring, initial: true) { _, due in if due { openPushed() } }
            .onChange(of: today.refreshFailures) { app.toast = String(localized: "today.refreshFailed") }
            .onChange(of: classes.errorCount) { app.toast = String(localized: "today.refreshFailed") }
            .onChange(of: fees.refreshFailures) { app.toast = String(localized: "today.refreshFailed") }
            .onChange(of: fees.notice) { _, notice in
                // Thiếu tài khoản nhận tiền: `FeesView` hỏi bằng hộp thoại.
                guard let notice, let text = feesNoticeText(notice) else { return }
                app.toast = text
                fees.noticeShown()
            }
            .onChange(of: scenePhase) { _, phase in
                guard phase == .active else { return }
                app.attendance.requestSync()
                if tab == 0 { Task { await today.refresh() } }
            }
            .onChange(of: online) { reload() }
            .onChange(of: app.memberships.refreshes) { reload() }
            .safeAreaInset(edge: .bottom) { DhBottomNav(items: items, selected: $tab) }
    }

    /// Các điểm đến đẩy màn và hộp thoại theo trạng thái.
    @ViewBuilder
    private var teacherNavigation: some View {
        teacherContent
            .onChange(of: schedule.notice) { _, notice in
                guard let notice else { return }
                app.toast = scheduleNoticeText(notice)
                schedule.noticeShown()
                if !isFailed(notice) { Task { await today.refresh() } }
            }
            .navigationDestination(isPresented: $notifications) {
                NotificationsHost(app: app, context: feesContext, onClose: { notifications = false }, onOpenPeriod: openPeriod, onOpenDebts: openDebts)
            }
            .navigationDestination(isPresented: $plan) {
                PlanHost(app: app, onBack: { plan = false }, onMessage: { app.toast = $0 })
            }
            .navigationDestination(item: $classDetail) { route in
                ClassDetailHost(
                    app: app,
                    classId: route.classId,
                    warned: route.warned,
                    edit: route.edit,
                    grade: route.grade,
                    onBack: { classDetail = nil },
                    onFormDone: classFormDone,
                    // Sĩ số ở danh sách lớp đổi theo.
                    onStudentsChanged: { Task { await classes.refresh() } },
                    onInvoiceChanged: feesContext.onChanged,
                    onMessage: { app.toast = $0 }
                )
            }
            .navigationDestination(item: $archivedGrades) { route in
                ArchivedGradesHost(app: app, route: route, onBack: { archivedGrades = nil }, onMessage: { app.toast = $0 })
            }
            .navigationDestination(item: $invoiceRoute) { route in
                TeacherInvoiceHost(context: feesContext, invoiceId: route.invoiceId, onClose: { invoiceRoute = nil })
            }
            .navigationDestination(item: $debtRoute) { route in
                StudentDebtHost(context: feesContext, route: route, onClose: { debtRoute = nil })
            }
            .navigationDestination(item: $payout) { route in
                PayoutHost(app: app, adding: route.adding, onClose: { added in
                    payout = nil
                    if added { app.toast = payoutAddedText(String(localized: "fees.issue.confirm")) }
                })
            }
            .navigationDestination(isPresented: $dunning) {
                DunningHost(app: app, onBack: { dunning = false }, onMessage: { app.toast = $0 })
            }
            .navigationDestination(isPresented: $quietHours) {
                QuietHoursHost(app: app, onBack: { quietHours = false }, onMessage: { app.toast = $0 })
            }
            .navigationDestination(item: $claimRoute) { route in
                TransferClaimHost(context: feesContext, route: route, onClose: { claimRoute = nil })
            }
            .navigationDestination(item: $paymentsRoute) { route in
                PaymentsHost(context: feesContext, reports: ReportsAPI(api: app.api), route: route, onClose: { paymentsRoute = nil })
            }
            .notificationsCover(app: app, context: feesContext, isPresented: $notificationsOver, onOpenPeriod: openPeriod, onOpenDebts: openDebts)
            .navigationDestination(item: $compliance) { route in
                ComplianceHost(app: app, context: feesContext, year: route.year, onBack: { compliance = nil })
            }
            .navigationDestination(item: $classForm) { route in
                ClassFormHost(
                    app: app,
                    classId: route.classId,
                    onClose: { classForm = nil },
                    onDone: { done in
                        classForm = nil
                        classFormDone(done)
                    },
                    onMessage: { app.toast = $0 },
                    onOpenCreated: { created in
                        classForm = nil
                        classDetail = ClassDetailRoute(classId: created.id, warned: !created.edit, edit: created.edit)
                    }
                )
            }
    }

    /// Nội dung theo tab, tác vụ nền và sheet điểm danh.
    @ViewBuilder
    private var teacherContent: some View {
        Group {
            if tab == 0 {
                TodayView(
                    model: today,
                    followUps: followUps,
                    onFollowUpRead: { f in Task { try? await app.attendance.followUps.done(f) } },
                    onFollowUpDebts: openDebts,
                    onOverdue: {
                        debts.preselect(.overdue)
                        feesSection = .debts
                        tab = 3
                    },
                    onSession: { s in if !missingRoster(s) { sheet = s } },
                    onAttendance: { s in if !missingRoster(s) { attendance = AttendanceRoute(sessionId: s.id, endsAt: s.end) } },
                    onOpenSchedule: { tab = 1 },
                    onContinueSetup: { app.openOnboarding(startingAt: $0) }
                )
            } else if tab == 1 {
                ScheduleView(
                    model: schedule,
                    pending: today.pendingSessions,
                    failed: today.failedSessions,
                    awaitingUpgrade: today.awaitingUpgradeSessions,
                    onSession: { sheet = $0 }
                )
            } else if tab == 2 {
                ClassesView(
                    model: classes,
                    onOpenClass: { classDetail = ClassDetailRoute(classId: $0) },
                    onOpenArchived: { archivedGrades = ArchivedGradesRoute(classId: $0.id, className: $0.name) },
                    onCreate: { classForm = ClassFormRoute(classId: nil) }
                )
            } else if tab == 3 {
                FeesView(
                    model: fees,
                    debts: debts,
                    claims: claims,
                    overview: overview,
                    timeZone: today.timeZone,
                    section: $feesSection,
                    toast: Binding(get: { app.toast }, set: { app.toast = $0 }),
                    // Chạm nhanh hai lần, hai dòng: giữ màn đang mở, không đổi route giữa chừng.
                    onOpenStudent: { if debtRoute == nil { debtRoute = StudentDebtRoute(studentId: $0.studentId, studentName: $0.studentName) } },
                    onOpenClaim: { if claimRoute == nil { claimRoute = TransferClaimRoute(invoiceId: $0.invoiceId, claimId: $0.id) } },
                    onOpenInvoice: { if invoiceRoute == nil { invoiceRoute = TeacherInvoiceRoute(invoiceId: $0) } },
                    onAddPayout: { payout = PayoutRoute(adding: true) },
                    onOpenPeriod: { periodId in
                        Task { await fees.showPeriod(periodId) }
                        feesSection = .period
                    },
                    onOpenDebts: { feesSection = .debts },
                    onOpenPayments: { if paymentsRoute == nil { paymentsRoute = PaymentsRoute(month: $0) } },
                    onOpenClass: { if classDetail == nil { classDetail = ClassDetailRoute(classId: $0) } }
                )
            } else {
                MoreView(
                    model: more,
                    onPlan: { plan = true },
                    onPayout: { payout = PayoutRoute() },
                    onDunning: { dunning = true },
                    onQuietHours: { quietHours = true },
                    onCompliance: { compliance = ComplianceRoute(year: nil) },
                    onLogout: app.requestLogout,
                    onDeleteAccount: { app.deletingAccount = true }
                )
            }
        }
        .task(id: tab) {
            if tab == 0 { await today.refresh() }
            if tab == 1 { await schedule.refresh() }
            if tab == 2 { await classes.refresh() }
            if tab == 3 { await fees.refresh() }
            if tab == 4 { await more.refresh() }
            // Vào thẳng tab khác (mở từ màn Xóa tài khoản): chuông và nhãn đồng bộ ở mọi tab đọc từ Hôm nay.
            if tab != 0, today.data == nil, !Task.isCancelled { await today.refresh() }
        }
        .task { app.attendance.requestSync() }
        .task { await restoreGrades() }
        // Đồng bộ nền xong một lô: tải lại Hôm nay; lô bị xóa vì lỗi không thử lại được thì báo.
        .task {
            for await event in app.attendance.engine.events() {
                switch event {
                case .synced(_, let rejected):
                    if rejected > 0 { app.toast = String(localized: "attendance.partlyRejected \(rejected)") }
                    await today.refresh()
                    await schedule.refresh()
                case .dropped(_, let code): app.toast = droppedText(code)
                }
            }
        }
        .task {
            let store = app.attendance.followUps
            let changes = store.changes()
            followUps = await store.items()
            for await _ in changes { followUps = await store.items() }
        }
        .sheet(item: $sheet) { session in
            SessionSheet(
                session: session,
                timeZone: today.timeZone,
                loadRepeat: { [service = app.attendance.service] classId in
                    (try? await service.repeatWeekdays(classId: classId)).flatMap(repeatLabel)
                },
                onAttend: {
                    sheet = nil
                    attendance = AttendanceRoute(sessionId: session.id, endsAt: session.end)
                },
                onDismiss: { sheet = nil },
                onReschedule: {
                    sheet = nil
                    change = SessionChangeRoute(session: session, makeup: false)
                },
                onMakeup: {
                    sheet = nil
                    change = SessionChangeRoute(session: session, makeup: true)
                },
                onCancel: {
                    sheet = nil
                    cancelling = session
                },
                online: online,
                usingSaved: tab == 1 ? schedule.usingSaved : today.usingSaved,
                onHistory: {
                    sheet = nil
                    let day = formatShortDay(session.start, today.timeZone)
                    history = AttendanceHistoryRoute(
                        sessionId: session.id,
                        subtitle: "\(session.className) · \(day) · \(formatTimeRange(session.start, session.end, today.timeZone))",
                        pending: session.pending
                    )
                }
            )
            .presentationDetents([.medium, .large])
            .presentationBackground(colors.surface)
        }
        .navigationDestination(item: $attendance) { route in
            AttendanceHost(app: app, route: route, timeZone: today.timeZone, onClose: { attendance = nil }, onUndo: { attendance = $0 }, onOpenDebts: openDebts)
        }
        .navigationDestination(item: $history) { route in
            AttendanceHistoryHost(app: app, route: route, timeZone: today.timeZone, onClose: { history = nil })
        }
        .navigationDestination(item: $change) { route in
            SessionChangeView(
                session: route.session,
                makeup: route.makeup,
                timeZone: schedule.timeZone,
                busy: schedule.busy,
                onClose: { change = nil },
                onConfirm: { startsAt in
                    Task { await schedule.reschedule(route.session, startsAt: startsAt, makeup: route.makeup) { change = nil } }
                }
            )
        }
        .overlay {
            if let session = cancelling {
                CancelSessionDialog(
                    session: session,
                    timeZone: schedule.timeZone,
                    busy: schedule.busy,
                    onDismiss: { cancelling = nil },
                    onConfirm: { Task { await schedule.cancel(session) { cancelling = nil } } }
                )
            }
        }
    }

    /// Mạng hoặc vai trò vừa đổi: bỏ lần tải đang chạy, tải lại Hôm nay (tab nào cũng đọc) và Lịch nếu đang mở.
    private func reload() {
        Task { await today.refresh() }
        if tab == 1 { Task { await schedule.refresh() } }
    }

    /// Máy chưa có danh sách học sinh của buổi: báo thay cho mở.
    private func missingRoster(_ s: TodaySession) -> Bool {
        if s.needsNetwork { app.toast = String(localized: "session.needsNetwork") }
        return s.needsNetwork
    }

    /// [L11] [A22] App bị dừng khi form đầu điểm hay bảng điểm còn dở: mở lại đúng lớp và màn đó. Chạy một lần cho mỗi không gian.
    private func restoreGrades() async {
        guard restoring else { return }
        let (entry, form) = (await app.gradeEntryDrafts.load(), await app.gradeDrafts.load())
        if let classId = entry?.classId ?? form?.classId, classDetail == nil {
            tab = 2
            classDetail = ClassDetailRoute(classId: classId, grade: entry.map { GradeRoute(entry: $0) } ?? form.map { GradeRoute(form: $0) })
        }
        restoring = false
    }

    /// Màn Thông báo đang mở thì nó tự nhận push. Đang ở màn đẩy khác thì phủ lên, không đóng việc đang làm.
    private func openPushed() {
        guard !notifications, !notificationsOver, app.push.consumeOpenRequest() else { return }
        sheet = nil
        let pushed = attendance != nil || change != nil || classDetail != nil || classForm != nil || invoiceRoute != nil || debtRoute != nil || claimRoute != nil
            || archivedGrades != nil || payout != nil || paymentsRoute != nil || history != nil || plan || dunning || quietHours || compliance != nil
        if pushed { notificationsOver = true } else { notifications = true }
    }

    /// Một em phải tự xử lý tiền: thẳng Công nợ của em đó; nhiều em: mục Công nợ. Mở từ T04 hay từ Hôm nay đều về đúng chỗ.
    private func openDebts(_ f: AttendanceFollowUp) {
        // shortcut: điểm danh mở từ Thông báo phủ lên màn đang làm dở thì chỉ về màn đó, không bỏ nó để sang Công nợ; làm tiếp khi có người gặp.
        if notificationsOver {
            notificationsOver = false
            return
        }
        attendance = nil
        notifications = false
        notificationsOver = false
        if f.byHand.count == 1, let one = f.byHand.first {
            debtRoute = StudentDebtRoute(studentId: one.studentId, studentName: one.name)
        } else {
            feesSection = .debts
            tab = 3
        }
    }

    /// Thông báo `billing_ready`: đóng Thông báo, về tab Học phí và mở kỳ đó (`nil` = kỳ mới nhất).
    /// Mở từ màn Thông báo phủ lên (push lúc đang ở màn đẩy khác) thì cũng về gốc tab để thấy kỳ vừa mở.
    private func openPeriod(_ periodId: String?) {
        app.dropGradeDraft()
        attendance = nil
        history = nil
        change = nil
        classDetail = nil
        classForm = nil
        archivedGrades = nil
        invoiceRoute = nil
        debtRoute = nil
        payout = nil
        claimRoute = nil
        paymentsRoute = nil
        plan = false
        dunning = false
        quietHours = false
        compliance = nil
        notifications = false
        notificationsOver = false
        feesSection = .period
        tab = 3
        Task { await fees.showPeriod(periodId) }
    }

    private func isFailed(_ n: ScheduleNotice) -> Bool {
        if case .failed = n { true } else { false }
    }

    private func droppedText(_ code: String) -> String {
        switch code {
        case "ATTENDANCE_EDIT_WINDOW_CLOSED": String(localized: "attendance.error.windowClosed")
        case "SESSION_CANCELLED": String(localized: "attendance.error.cancelled")
        default: String(localized: "attendance.dropped")
        }
    }
}

/// Không gian học sinh ở trạng thái chưa có lời mời (US-0.10 AC3).
/// shortcut: chỉ có chip vai trò và khối Tài khoản; màn thật và bottom nav `Student` làm ở NA-12.
struct PlaceholderSpaceView: View {
    let app: AppModel

    var body: some View {
        RoleSpace(app: app) {
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    Text("space.noInvite")
                    AccountSection(onLogout: app.requestLogout, onDelete: { app.deletingAccount = true })
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
    }
}
