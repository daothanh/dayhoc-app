import SwiftUI

/// Màn đẩy [T06] đang mở. Mỗi lần mở là một `id` mới (model mới).
struct ClassDetailRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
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
    let onMessage: (String) -> Void

    @State private var model: ClassDetailModel
    @State private var editing: ClassFormRoute?
    @State private var adding: AddStudentRoute?
    @State private var importing: StudentImportRoute?
    @State private var profile: StudentProfileRoute?

    init(
        app: AppModel,
        classId: String,
        onBack: @escaping () -> Void,
        onFormDone: @escaping (ClassFormDone) -> Void,
        onStudentsChanged: @escaping () -> Void,
        onMessage: @escaping (String) -> Void
    ) {
        self.app = app
        self.classId = classId
        self.onBack = onBack
        self.onFormDone = onFormDone
        self.onStudentsChanged = onStudentsChanged
        self.onMessage = onMessage
        _model = State(initialValue: ClassDetailModel(source: ClassesAPI(api: app.api), classId: classId))
    }

    var body: some View {
        ClassDetailView(
            model: model,
            onBack: onBack,
            onEdit: { editing = ClassFormRoute(classId: classId) },
            onAddStudent: { adding = AddStudentRoute(classId: classId, fromContacts: $0) },
            onImportExcel: { importing = StudentImportRoute(classId: classId) },
            onOpenStudent: { profile = StudentProfileRoute(studentId: $0) },
            onMessage: onMessage,
            onArchived: { onFormDone(.archived) }
        )
        .navigationDestination(item: $editing) { route in
            ClassFormHost(
                app: app,
                classId: route.classId,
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
            StudentProfileHost(app: app, studentId: route.studentId, onBack: { profile = nil }, onMessage: onMessage)
        }
    }
}

/// Bảng chia sẻ của hệ thống.
struct ActivityView: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// [T06] Chi tiết lớp (Figma D07, I16): App Bar Detail + "Sửa", thẻ tóm tắt, tab Học sinh | Bài tập | Cài đặt (dính khi cuộn).
/// Tab Học sinh: tìm (bỏ dấu), lọc "PH chưa kích hoạt", mời / gửi lại link phụ huynh qua bảng chia sẻ của hệ thống.
/// Mời / gửi lại mở sheet [T06b] (InviteShareSheet); chạm dòng học sinh mở hồ sơ [T07]. Tab Cài đặt: `ClassSettingsTab`.
/// shortcut: tab Bài tập hiện "đang hoàn thiện". Làm khi có màn đó.
struct ClassDetailView: View {
    @Bindable var model: ClassDetailModel
    let onBack: () -> Void
    let onEdit: () -> Void
    /// `true` = mở bộ chọn liên hệ ngay khi vào.
    let onAddStudent: (Bool) -> Void
    let onImportExcel: () -> Void
    let onOpenStudent: (String) -> Void
    let onMessage: (String) -> Void
    /// Lưu trữ từ tab Cài đặt xong.
    let onArchived: () -> Void

    @State private var tab = 0
    @State private var preview: ParentNotice?
    @State private var confirmArchive = false
    @State private var reminderSheet = false
    /// [T06a] đang mở; chọn mục nào thì làm sau khi sheet đóng hẳn (đẩy màn lúc sheet còn mở dễ hỏng điều hướng).
    @State private var addSheet = false
    /// Chiều cao thật của sheet chia sẻ: chữ lớn (Dynamic Type) thì sheet cao theo, không cắt nội dung.
    @State private var shareHeight: CGFloat = 250
    @State private var afterSheet: (() -> Void)?
    @Environment(\.dhColors) private var colors

    var body: some View {
        let d = model.detail
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: d?.name ?? "",
                subtitle: d.map(classInfo),
                onBack: onBack,
                leading: { EmptyView() },
                trailing: {
                    if d != nil {
                        Button(action: onEdit) {
                            Text("classDetail.edit")
                                .dhText(TeachHubTokens.Typo.buttonSmall)
                                .foregroundStyle(colors.secondary)
                                .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("classDetail.edit")
                    }
                }
            )
            .accessibilityAddTraits(.isHeader)
            if model.failed {
                DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refresh() } }
                    .frame(maxHeight: .infinity)
            } else if let d {
                content(d)
            } else {
                ProgressView().frame(maxHeight: .infinity)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        // Cả lần đầu lẫn quay lại từ form sửa: tải lại thông tin lớp.
        .onAppear { Task { await model.refresh() } }
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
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
            ReminderSheet(current: d?.reminderMinutes) { m in
                reminderSheet = false
                Task { await model.setReminder(m) }
            }
            .presentationDetents([.large])
            .presentationBackground(colors.surface)
        }
        .sheet(item: $preview) { n in
            NoticePreviewSheet(notice: n, model: model) { preview = nil }
                .presentationDetents([.medium])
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
            .presentationDetents([.medium])
        }
    }

    private func classInfo(_ d: ClassEditDTO) -> String {
        let mode = d.mode == "online" ? String(localized: "classes.mode.online") : String(localized: "classes.mode.offline")
        return String(localized: "classes.info \(d.subject) \(d.grade) \(mode)")
    }

    private func content(_ d: ClassEditDTO) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                SummaryCard(detail: d, enrolled: model.rows.count)
                    .padding(TeachHubTokens.Dimens.spacingPage)
                Section {
                    if tab == 0 {
                        StudentsTab(model: model, onAdd: { addSheet = true }, onOpen: onOpenStudent)
                    } else if tab == 2 {
                        ClassSettingsTab(
                            detail: d,
                            model: model,
                            onEdit: onEdit,
                            onPreview: { preview = $0 },
                            onReminder: { reminderSheet = true },
                            onArchive: { confirmArchive = true }
                        )
                    } else {
                        Text("space.coming")
                            .dhText(TeachHubTokens.Typo.body)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .padding(TeachHubTokens.Dimens.spacingPage)
                    }
                } header: {
                    Tabs(selected: tab) { tab = $0 }
                }
            }
        }
        .refreshable { await model.refresh() }
        .safeAreaInset(edge: .bottom) {
            if tab == 0 {
                DhBottomActionBar { DhPrimaryButton(title: "classDetail.addStudent", identifier: "classDetail.addStudent") { addSheet = true } }
            }
        }
    }
}

private struct SummaryCard: View {
    let detail: ClassEditDTO
    let enrolled: Int

    @Environment(\.dhColors) private var colors

    var body: some View {
        let cap = detail.capacity
        let size = cap.map { String(localized: "classes.size.of \(enrolled) \($0)") } ?? String(localized: "classes.size \(enrolled)")
        DhCard {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                Text(scheduleLine(detail.scheduleRules) ?? String(localized: "classDetail.noSchedule"))
                    .dhText(TeachHubTokens.Typo.bodyBold)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                DhChip(text: size, style: cap.map { enrolled >= $0 } == true ? .warning : .outline)
            }
            Text(feeLine).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
    }

    private var feeLine: String {
        guard let f = feeSummary(detail) else { return String(localized: "classDetail.feeNone") }
        let amount = formatVnd(f.amount)
        switch f.type {
        case FeeTypes.monthly: return String(localized: "classDetail.feeMonthly \(amount)")
        case FeeTypes.course: return String(localized: "classDetail.feeCourse \(amount) \(f.installments)")
        default:
            let rule: String = if f.excused && f.unexcused {
                String(localized: "classDetail.ruleAll")
            } else if f.excused {
                String(localized: "classDetail.ruleExcused")
            } else if f.unexcused {
                String(localized: "classDetail.ruleUnexcused")
            } else {
                String(localized: "classDetail.ruleNone")
            }
            return String(localized: "classDetail.feePerSession \(amount)") + " · " + rule
        }
    }
}

/// Tab gạch chân (Figma D07 C): cao 44, mục chọn đậm + gạch 2. Nền màn để dính lên đầu khi cuộn.
private struct Tabs: View {
    let selected: Int
    let onSelect: (Int) -> Void

    @Environment(\.dhColors) private var colors

    private static let labels: [LocalizedStringKey] = ["classDetail.tabStudents", "classDetail.tabHomework", "classDetail.tabSettings"]

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(Self.labels.indices, id: \.self) { i in
                    let on = i == selected
                    Button { onSelect(i) } label: {
                        VStack(spacing: 0) {
                            Spacer(minLength: 0)
                            Text(Self.labels[i])
                                .dhText(on ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body)
                                .foregroundStyle(on ? colors.onSurface : colors.onSurfaceVariant)
                                .padding(.vertical, 10)
                            Rectangle().fill(on ? colors.onSurface : .clear).frame(height: 2)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            Rectangle().fill(colors.outlineVariant).frame(height: 1)
        }
        .background(colors.scaffoldBackground)
    }
}

private struct StudentsTab: View {
    @Bindable var model: ClassDetailModel
    let onAdd: () -> Void
    let onOpen: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.rows.isEmpty {
            DhEmptyState(
                title: "classDetail.emptyTitle",
                description: String(localized: "classDetail.emptyBody"),
                actionTitle: "classDetail.addStudent",
                illustration: .notebook,
                action: onAdd
            )
            .frame(maxWidth: .infinity)
            .padding(.top, TeachHubTokens.Dimens.spacingSection)
        } else {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhTextField(label: nil, text: $model.query, prompt: "classDetail.search", identifier: "classDetail.search", leadingIcon: "magnifyingglass")
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    FilterPill(text: String(localized: "classDetail.filterAll \(model.rows.count)"), selected: !model.notActivatedOnly) {
                        model.notActivatedOnly = false
                    }
                    FilterPill(text: String(localized: "classDetail.filterNotActivated \(model.notActivatedCount)"), selected: model.notActivatedOnly) {
                        model.notActivatedOnly = true
                    }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            let rows = model.visible
            if rows.isEmpty {
                Text("classDetail.noResult \(model.query.trimmingCharacters(in: .whitespaces))")
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            }
            ForEach(rows) { r in
                RosterRowView(row: r, inviting: model.inviting.contains(r.id), onInvite: { Task { await model.invite(r) } }, onOpen: { onOpen(r.id) })
            }
        }
    }
}

/// Chip lọc (Figma D07 E): chọn = nền primary; không chọn = nền surface viền mảnh.
private struct FilterPill: View {
    let text: String
    let selected: Bool
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: onTap) {
            Text(text)
                .dhText(TeachHubTokens.Typo.label)
                .foregroundStyle(selected ? colors.onPrimary : colors.onSurface)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(selected ? colors.primary : colors.surface, in: Capsule())
                .overlay { if !selected { Capsule().stroke(colors.outlineVariant, lineWidth: 1.5) } }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct RosterRowView: View {
    let row: RosterRow
    let inviting: Bool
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
            ProgressView()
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
        }
    }
}
