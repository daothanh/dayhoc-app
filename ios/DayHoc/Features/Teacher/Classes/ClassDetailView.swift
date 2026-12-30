import SwiftUI

/// Màn đẩy [T06] đang mở. Mỗi lần mở là một `id` mới (model mới).
struct ClassDetailRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
    /// Vừa hỏi Thông tư 29 ở màn tạo lớp: lần mở này không hỏi lại.
    var warned = false
    /// Chọn "Sửa lớp" ở màn tạo: mở luôn màn sửa thông tin trên chi tiết lớp.
    var edit = false
    /// Form đầu điểm hay bảng điểm đang dở khi app bị dừng: mở lại trên tab Điểm.
    var grade: GradeRoute?
}

/// Giữ `ClassDetailModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
/// Màn con (sửa lớp T06c, thêm học sinh T06a, nhập Excel T07c, hồ sơ học sinh T07) khai báo ở đây chứ không ngang hàng với T06 ở gốc: điểm đến
/// `item:` ngang hàng thì đóng màn con là SwiftUI bật luôn T06 về danh sách.
struct ClassDetailHost: View {
    let app: AppModel
    let classId: String
    let onBack: () -> Void
    let onFormDone: (ClassFormDone) -> Void
    let onStudentsChanged: () -> Void
    /// Hóa đơn đổi ở T10a mở từ hồ sơ học sinh.
    let onInvoiceChanged: (TeacherInvoiceDTO) -> Void
    let onMessage: (String) -> Void

    @State private var model: ClassDetailModel
    @State private var editing: ClassFormRoute?
    @State private var adding: AddStudentRoute?
    @State private var importing: StudentImportRoute?
    /// [T06i] Màn Thông báo cho phụ huynh, dùng chung `model`.
    @State private var notices = false
    /// [T14] Gói của bạn.
    @State private var plan = false
    @State private var profile: StudentProfileRoute?
    /// [T06i] Mời phụ huynh cả lớp.
    @State private var inviteAll: InviteAllRoute?
    /// [T20] Tab Điểm và màn đẩy của nó: [T20a] form thêm hoặc [T20b] bảng điểm.
    @State private var grades: GradeBookModel
    @State private var gradeRoute: GradeRoute?
    @State private var online: Bool
    private let startTab: Int

    init(
        app: AppModel,
        classId: String,
        warned: Bool = false,
        edit: Bool = false,
        grade: GradeRoute? = nil,
        onBack: @escaping () -> Void,
        onFormDone: @escaping (ClassFormDone) -> Void,
        onStudentsChanged: @escaping () -> Void,
        onInvoiceChanged: @escaping (TeacherInvoiceDTO) -> Void,
        onMessage: @escaping (String) -> Void
    ) {
        self.app = app
        self.classId = classId
        self.onBack = onBack
        self.onFormDone = onFormDone
        self.onStudentsChanged = onStudentsChanged
        self.onInvoiceChanged = onInvoiceChanged
        self.onMessage = onMessage
        _model = State(initialValue: ClassDetailModel(source: ClassesAPI(api: app.api), classId: classId, warned: warned))
        _editing = State(initialValue: edit ? ClassFormRoute(classId: classId, section: .info) : nil)
        _grades = State(initialValue: GradeBookModel(app: app, classId: classId))
        _gradeRoute = State(initialValue: grade)
        _online = State(initialValue: app.connectivity.isOnline)
        startTab = grade == nil ? 0 : ClassDetailView.gradesTab
    }

    @ViewBuilder private func gradePage(_ route: GradeRoute) -> some View {
        let name = model.detail?.name ?? ""
        if let item = route.item {
            GradeEntryHost(
                app: app, classId: classId, className: name, item: item, route: route,
                noParents: { !model.rows.isEmpty && !model.rows.contains { $0.state == .activated } },
                onBack: { gradeRoute = nil },
                onGone: { done in
                    gradeRoute = nil
                    if let done { grades.formClosed(done) }
                }
            )
        } else {
            GradeItemHost(
                app: app, classId: classId, className: name, route: GradeItemRoute(kept: route.form), onClose: { gradeRoute = nil },
                onDone: { _, saved in gradeRoute = saved.map { GradeRoute(item: $0) } }
            )
        }
    }

    var body: some View {
        ClassDetailView(
            model: model,
            grades: grades,
            online: online,
            startTab: startTab,
            onBack: onBack,
            onEdit: { editing = ClassFormRoute(classId: classId, section: $0) },
            onAddStudent: { adding = AddStudentRoute(classId: classId, fromContacts: $0) },
            onImportExcel: { importing = StudentImportRoute(classId: classId) },
            onNotices: { notices = true },
            onOpenPlan: { plan = true },
            onOpenStudent: { profile = StudentProfileRoute(studentId: $0) },
            onInviteAll: { inviteAll = InviteAllRoute(classId: classId, className: model.detail?.name ?? "") },
            onGradeItem: { gradeRoute = GradeRoute(item: $0) },
            onMessage: onMessage,
            onArchived: { onFormDone(.archived) }
        )
        .trackOnline(app.connectivity, $online)
        .onChange(of: grades.message) { _, m in
            if let m {
                onMessage(m)
                grades.message = nil
            }
        }
        // Ở host (cha của cả T06 lẫn màn Thông báo): lỗi PATCH trên màn con vẫn báo ngay.
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
        .onChange(of: model.editInfo) { _, edit in
            guard edit else { return }
            model.editInfoShown()
            editing = ClassFormRoute(classId: classId, section: .info)
        }
        .overlay { WarningDialog(ask: model.warning) }
        .navigationDestination(item: $gradeRoute) { route in
            // `id`: tạo xong thì bảng điểm thế chỗ form, với model mới.
            gradePage(route).id(route.id)
        }
        .navigationDestination(isPresented: $notices) {
            ParentNoticesView(model: model) { notices = false }
        }
        .navigationDestination(isPresented: $plan) {
            PlanHost(app: app, onBack: { plan = false }, onMessage: onMessage)
        }
        .navigationDestination(item: $editing) { route in
            ClassFormHost(
                app: app,
                classId: route.classId,
                section: route.section,
                onClose: { editing = nil },
                onDone: { done in
                    editing = nil
                    onFormDone(done)
                },
                onMessage: onMessage
            )
        }
        .navigationDestination(item: $adding) { route in
            AddStudentHost(
                app: app,
                route: route,
                onDone: {
                    adding = nil
                    onStudentsChanged()
                },
                onMessage: onMessage
            )
        }
        .navigationDestination(item: $importing) { route in
            StudentImportHost(
                app: app,
                route: route,
                onDone: {
                    importing = nil
                    onStudentsChanged()
                },
                onMessage: onMessage
            )
        }
        // Quay lại: T06 tự tải lại roster khi hiện (trạng thái mời có thể đã đổi).
        .navigationDestination(item: $profile) { route in
            StudentProfileHost(app: app, studentId: route.studentId, onBack: { profile = nil }, onInvoiceChanged: onInvoiceChanged, onMessage: onMessage)
        }
        .navigationDestination(item: $inviteAll) { route in
            InviteAllHost(app: app, route: route, onBack: { inviteAll = nil }, onInvoiceChanged: onInvoiceChanged, onMessage: onMessage)
        }
    }
}

/// Bảng chia sẻ của hệ thống.
struct ActivityView: UIViewControllerRepresentable {
    let items: [Any]
    /// Đã chọn xong một cách chia sẻ; hủy thì không gọi.
    var onShared: (UIActivity.ActivityType?) -> Void = { _ in }

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: items, applicationActivities: nil)
        controller.completionWithItemsHandler = { type, completed, _, _ in if completed { onShared(type) } }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// [T06] Chi tiết lớp (Figma D07, I16): App Bar Detail, thẻ tóm tắt (chạm mở tab Cài đặt), tab Học sinh | Điểm | Cài đặt (dính khi cuộn).
/// Tab Học sinh: tìm (bỏ dấu), lọc "PH chưa kích hoạt", mời / gửi lại link phụ huynh qua bảng chia sẻ của hệ thống.
/// Mời / gửi lại mở sheet [T06b] (InviteShareSheet); chạm dòng học sinh mở hồ sơ [T07]. Tab Cài đặt: `ClassSettingsTab`.
/// Lớp chỉ đọc (`readOnly`, Figma D35, I22): banner "Xem gói", chip "Chỉ xem", khóa thêm/mời học sinh và mọi chỗ sửa trừ lưu trữ.
/// Tab Điểm: `GradeBook` ([T20], Figma G01–G03).
struct ClassDetailView: View {
    static let gradesTab = 1

    @Bindable var model: ClassDetailModel
    let grades: GradeBookModel
    let online: Bool
    let onBack: () -> Void
    /// Mở màn sửa một khối của lớp (J02, J03, J05).
    let onEdit: (ClassSection) -> Void
    /// `true` = mở bộ chọn liên hệ ngay khi vào.
    let onAddStudent: (Bool) -> Void
    let onImportExcel: () -> Void
    /// Mở màn Thông báo cho phụ huynh ([T06i], Figma I18).
    let onNotices: () -> Void
    /// Mở [T14] từ banner lớp chỉ xem.
    let onOpenPlan: () -> Void
    let onOpenStudent: (String) -> Void
    let onInviteAll: () -> Void
    /// Mở form đầu điểm; `nil` = thêm.
    let onGradeItem: (GradeItemDTO?) -> Void
    let onMessage: (String) -> Void
    /// Lưu trữ từ tab Cài đặt xong.
    let onArchived: () -> Void

    @State private var tab: Int
    @State private var confirmArchive = false
    @State private var reminderSheet = false
    /// [T06a] đang mở; chọn mục nào thì làm sau khi sheet đóng hẳn (đẩy màn lúc sheet còn mở dễ hỏng điều hướng).
    @State private var addSheet = false
    /// Chiều cao thật của sheet chia sẻ: chữ lớn (Dynamic Type) thì sheet cao theo, không cắt nội dung.
    @State private var shareHeight: CGFloat = 250
    @State private var afterSheet: (() -> Void)?
    @Environment(\.dhColors) private var colors

    init(
        model: ClassDetailModel, grades: GradeBookModel, online: Bool, startTab: Int, onBack: @escaping () -> Void,
        onEdit: @escaping (ClassSection) -> Void, onAddStudent: @escaping (Bool) -> Void, onImportExcel: @escaping () -> Void,
        onNotices: @escaping () -> Void, onOpenPlan: @escaping () -> Void, onOpenStudent: @escaping (String) -> Void, onInviteAll: @escaping () -> Void,
        onGradeItem: @escaping (GradeItemDTO?) -> Void, onMessage: @escaping (String) -> Void, onArchived: @escaping () -> Void
    ) {
        (self.model, self.grades, self.online) = (model, grades, online)
        (self.onBack, self.onEdit, self.onAddStudent, self.onImportExcel) = (onBack, onEdit, onAddStudent, onImportExcel)
        (self.onNotices, self.onOpenPlan, self.onOpenStudent, self.onInviteAll) = (onNotices, onOpenPlan, onOpenStudent, onInviteAll)
        (self.onGradeItem, self.onMessage, self.onArchived) = (onGradeItem, onMessage, onArchived)
        _tab = State(initialValue: startTab)
    }

    private var gradesOffline: Bool { !online || grades.offline }

    var body: some View {
        let d = model.detail
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: d?.name ?? "",
                subtitle: d.map { infoLine($0, withCapacity: false) },
                onBack: onBack,
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            .accessibilityAddTraits(.isHeader)
            if model.failed {
                DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refresh() } }
                    .frame(maxHeight: .infinity)
            } else if let d {
                content(d)
            } else {
                DhSpinner().frame(maxHeight: .infinity)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        // Cả lần đầu lẫn quay lại từ form sửa: tải lại thông tin lớp.
        .onAppear { Task { await model.refresh() } }
        .refreshesWhenShown(visible: tab == Self.gradesTab, online: online) { await grades.refresh() }
        .onChange(of: model.archived) { _, done in if done { onArchived() } }
        .overlay {
            if confirmArchive, let d {
                ArchiveDialog(name: d.name, onDismiss: { confirmArchive = false }) {
                    confirmArchive = false
                    Task { await model.archive() }
                }
            }
        }
        .sheet(isPresented: $reminderSheet) {
            ReminderSheet(current: d?.reminderMinutes, onSave: { m in
                reminderSheet = false
                Task { await model.setReminder(m) }
            }, onClose: { reminderSheet = false })
            .presentationDetents([.large])
            .presentationBackground(colors.surface)
        }
        .sheet(item: Binding(get: { model.share }, set: { model.share = $0 })) { s in
            InviteShareSheet(invite: s, onMessage: onMessage) { model.share = nil }
                .fixedSize(horizontal: false, vertical: true)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { shareHeight = $0 }
                .presentationDetents([.height(shareHeight)])
                .presentationDragIndicator(.visible)
                .presentationBackground(colors.surface)
        }
        .sheet(isPresented: $addSheet, onDismiss: {
            afterSheet?()
            afterSheet = nil
        }) {
            AddStudentSheet(
                onManual: { afterSheet = { onAddStudent(false) }; addSheet = false },
                onContacts: { afterSheet = { onAddStudent(true) }; addSheet = false },
                onExcel: { afterSheet = onImportExcel; addSheet = false }
            )
            .presentationDetents([.medium, .large])
        }
    }

    private func content(_ d: ClassEditDTO) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                SummaryCard(detail: d, enrolled: model.rows.count) { tab = 2 }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                if d.readOnly {
                    DhInfoBanner(
                        title: "classReadOnly.title",
                        description: String(localized: "classReadOnly.body"),
                        actionTitle: "plan.open",
                        onAction: onOpenPlan,
                        warning: true,
                        actionDescription: String(localized: "plan.openDescription")
                    )
                    .padding([.horizontal, .bottom], TeachHubTokens.Dimens.spacingPage)
                }
                Section {
                    if tab == 0 {
                        StudentsTab(model: model, editable: editable(d), onAdd: { addSheet = true }, onOpen: onOpenStudent, onInviteAll: onInviteAll)
                    } else if tab == 2 {
                        ClassSettingsTab(
                            detail: d,
                            model: model,
                            editable: editable(d),
                            onEdit: onEdit,
                            onNotices: onNotices,
                            onReminder: { reminderSheet = true },
                            onArchive: { confirmArchive = true }
                        )
                    } else {
                        GradeBook(model: grades, offline: gradesOffline, writable: editable(d), onOpen: { onGradeItem($0) })
                    }
                } header: {
                    DhTabs(labels: ["classDetail.tabStudents", "classDetail.tabGrades", "classDetail.tabSettings"], selected: tab) { tab = $0 }
                }
            }
        }
        .refreshable {
            if tab == Self.gradesTab {
                async let list: Void = grades.refresh()
                await model.refresh()
                await list
            } else {
                await model.refresh()
            }
        }
        .safeAreaInset(edge: .bottom) {
            if tab == Self.gradesTab {
                DhBottomActionBar {
                    VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                        if gradesOffline, editable(d) {
                            Text("grades.addOffline").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).multilineTextAlignment(.center)
                        }
                        DhPrimaryButton(title: "grades.add", identifier: "grades.add") { onGradeItem(nil) }
                            .disabled(!editable(d) || gradesOffline)
                    }
                }
            }
            if tab == 0 {
                DhBottomActionBar {
                    DhPrimaryButton(title: "classDetail.addStudent", identifier: "classDetail.addStudent") { addSheet = true }
                        .disabled(!editable(d))
                }
            }
        }
    }
}

/// Thẻ tóm tắt D07: lịch, sĩ số, học phí; chạm mở tab Cài đặt (nơi sửa lịch, học phí).
private struct SummaryCard: View {
    let detail: ClassEditDTO
    let enrolled: Int
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let cap = detail.capacity
        let size = cap.map { String(localized: "classes.size.of \(enrolled) \($0)") } ?? String(localized: "classes.size \(enrolled)")
        DhCard(onTap: onTap) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                Text(scheduleLine(detail.scheduleRules) ?? String(localized: "classDetail.noSchedule"))
                    .dhText(TeachHubTokens.Typo.bodyBold)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if detail.readOnly {
                    DhChip(text: String(localized: "classReadOnly.chip"), style: .dashed)
                } else {
                    DhChip(text: size, style: cap.map { enrolled >= $0 } == true ? .warning : .outline)
                }
                DhChevron()
            }
            Text(feeLine(detail, withType: false)).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
        .accessibilityHint(Text("classDetail.openSettings"))
        .accessibilityIdentifier("classDetail.summary")
    }
}

private struct StudentsTab: View {
    @Bindable var model: ClassDetailModel
    let editable: Bool
    let onAdd: () -> Void
    let onOpen: (String) -> Void
    let onInviteAll: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.rows.isEmpty {
            DhEmptyState(
                title: "classDetail.emptyTitle",
                description: String(localized: "classDetail.emptyBody"),
                actionTitle: editable ? "classDetail.addStudent" : nil,
                illustration: .notebook,
                action: editable ? onAdd : nil
            )
            .frame(maxWidth: .infinity)
            .padding(.top, TeachHubTokens.Dimens.spacingSection)
        } else {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhTextField(label: nil, text: $model.query, prompt: "classDetail.search", identifier: "classDetail.search", leadingIcon: "magnifyingglass")
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    DhFilterPill(text: String(localized: "classDetail.filterAll \(model.rows.count)"), selected: !model.notActivatedOnly) {
                        model.notActivatedOnly = false
                    }
                    DhFilterPill(text: String(localized: "classDetail.filterNotActivated \(model.notActivatedCount)"), selected: model.notActivatedOnly) {
                        model.notActivatedOnly = true
                    }
                }
                if model.inviteAllCount > 0 {
                    DhListGroup {
                        DhListRow(title: "inviteAll.entry", subtitle: String(localized: "inviteAll.entrySub \(model.inviteAllCount)"), onTap: onInviteAll) { DhChevron() }
                            .accessibilityIdentifier("classDetail.inviteAll")
                    }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            let rows = model.visible
            if rows.isEmpty {
                let q = model.query.trimmingCharacters(in: .whitespaces)
                Text(q.isEmpty ? LocalizedStringKey("classDetail.allActivated") : "classDetail.noResult \(q)")
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            }
            ForEach(rows) { r in
                RosterRowView(
                    row: r, inviting: model.inviting.contains(r.id), editable: editable,
                    onInvite: { Task { await model.invite(r) } }, onOpen: { onOpen(r.id) }
                )
            }
        }
    }
}

private struct RosterRowView: View {
    let row: RosterRow
    let inviting: Bool
    let editable: Bool
    let onInvite: () -> Void
    let onOpen: () -> Void

    @Environment(\.dhColors) private var colors

    private var status: String {
        switch row.state {
        case .activated: String(localized: "classDetail.phActivated")
        case .invited:
            if let days = row.invitedDaysAgo, days > 0 {
                String(localized: "classDetail.phInvitedDays \(days)")
            } else {
                String(localized: "classDetail.phInvitedToday")
            }
        case .notInvited: String(localized: "classDetail.phNotInvited")
        case .expired: String(localized: "classDetail.phExpired")
        }
    }

    var body: some View {
        let subtitle = row.customFee ? status + " · " + String(localized: "classDetail.customFee") : status
        VStack(spacing: 0) {
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhAvatar(name: row.name)
                VStack(alignment: .leading, spacing: 0) {
                    Text(row.name).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface).lineLimit(1)
                    Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                trailing
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
            .frame(minHeight: 64)
            Rectangle().fill(colors.surfaceContainerLow).frame(height: 1).padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        }
        .background(colors.surface)
        .contentShape(Rectangle())
        .onTapGesture(perform: onOpen)
    }

    @ViewBuilder
    private var trailing: some View {
        if row.paused {
            DhChip(text: String(localized: "classDetail.chipPaused"), style: .dashed)
        } else if inviting {
            DhSpinner()
        } else if row.state == .activated {
            DhChip(text: String(localized: "classDetail.chipActivated"), style: .success)
        } else if row.state == .invited {
            DhChip(text: String(localized: "classDetail.chipInvited"))
        } else {
            DhSecondaryButton(
                title: row.state == .expired ? "classDetail.resend" : "classDetail.invite",
                fullWidth: false,
                small: true,
                identifier: "classDetail.invite",
                action: onInvite
            )
            .disabled(!editable)
        }
    }
}
