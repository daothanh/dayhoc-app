import SwiftUI

/// Màn đẩy [T06i].
struct InviteAllRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
    let className: String
}

/// Giữ `InviteAllModel` (và các link chỉ lấy được một lần) suốt đời của màn, kể cả khi mở hồ sơ học sinh lên trên.
struct InviteAllHost: View {
    let app: AppModel
    let route: InviteAllRoute
    let onBack: () -> Void
    let onInvoiceChanged: (TeacherInvoiceDTO) -> Void
    let onMessage: (String) -> Void
    @State private var model: InviteAllModel
    @State private var online: Bool
    @State private var profile: StudentProfileRoute?

    init(app: AppModel, route: InviteAllRoute, onBack: @escaping () -> Void, onInvoiceChanged: @escaping (TeacherInvoiceDTO) -> Void,
         onMessage: @escaping (String) -> Void) {
        self.app = app
        self.route = route
        self.onBack = onBack
        self.onInvoiceChanged = onInvoiceChanged
        self.onMessage = onMessage
        let connectivity = app.connectivity
        _model = State(initialValue: InviteAllModel(source: ClassesAPI(api: app.api), classId: route.classId, online: { connectivity.isOnline }))
        _online = State(initialValue: connectivity.isOnline)
    }

    var body: some View {
        InviteAllView(model: model, className: route.className, online: online, onBack: onBack, onOpenStudent: { profile = StudentProfileRoute(studentId: $0) }, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
            .navigationDestination(item: $profile) { next in
                StudentProfileHost(app: app, studentId: next.studentId, onBack: { profile = nil }, onInvoiceChanged: onInvoiceChanged, onMessage: onMessage)
            }
    }
}

/// [T06i] Mời phụ huynh cả lớp (Figma V10–V13, V24): trước khi tạo, đang tạo, rồi chia sẻ từng link. Cùng màn với `InviteAllScreen` bên Android.
struct InviteAllView: View {
    let model: InviteAllModel
    let className: String
    let online: Bool
    let onBack: () -> Void
    let onOpenStudent: (String) -> Void
    let onMessage: (String) -> Void

    @State private var leaving = false
    @State private var shareHeight: CGFloat = 250
    @Environment(\.coverCloses) private var coverCloses
    @Environment(\.dhColors) private var colors

    private var pending: [LinkRow] { unshared(model.links) }

    private func leave() {
        if model.busy { model.stop() } else if !pending.isEmpty { leaving = true } else { onBack() }
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "inviteAll.title", subtitle: className, onBack: leave, leading: { EmptyView() }, trailing: { EmptyView() })
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) { content }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .safeAreaInset(edge: .bottom) { if !model.failed { bottomActions } }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .task(id: coverCloses) { await model.refresh() }
        .overlay {
            if leaving, !pending.isEmpty {
                TextDialog(
                    title: String(localized: "inviteAll.leaveTitle \(pending.count)"),
                    text: String(localized: "inviteAll.leaveBody \(namesText(studentNames(pending)))"),
                    stay: "studentEdit.leaveStay", onStay: { leaving = false }, confirm: "studentEdit.leaveConfirm", onConfirm: onBack
                )
            }
        }
        .reportUnsaved(!pending.isEmpty, saving: model.progress != nil, .links)
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
        .sheet(item: Binding(get: { model.links.first { $0.id == model.sharing } }, set: { if $0 == nil { model.closeShare() } })) { row in
            if case .ready(let invite, _) = row.state {
                let who = row.who
                InviteShareSheet(
                    invite: invite,
                    title: String(localized: "inviteAll.shareTitle \(who.guardianName) \(guardianRelationText(who.relation)) \(who.studentName)"),
                    onMessage: onMessage, onShared: { model.shared(who.guardianId, $0) }, onClose: model.closeShare
                )
                .fixedSize(horizontal: false, vertical: true)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { shareHeight = $0 }
                .presentationDetents([.height(shareHeight)])
                .presentationDragIndicator(.visible)
                .presentationBackground(colors.surface)
            }
        }
    }

    @ViewBuilder private var content: some View {
        if model.failed {
            DhEmptyState(title: "inviteAll.loadFailed", actionTitle: "retry") { Task { await model.refresh() } }.frame(maxWidth: .infinity)
        } else if let plan = model.plan {
            if !model.links.isEmpty { links }
            if !model.batchRunning {
                if model.batchRun { invited(model.invitedElsewhere) } else { beforeCreate(plan) }
            }
        } else {
            ForEach(0..<5, id: \.self) { _ in DhSkeletonRow() }.accessibilityHidden(true)
        }
    }

    // MARK: - Nút đáy

    @ViewBuilder private var bottomActions: some View {
        let create = model.toCreate.count
        let batch = !model.batchRun && create > 0
        let retry = model.retryable.count
        let loading = model.plan == nil
        if loading || model.busy || batch || !model.links.isEmpty {
            DhBottomActionBar {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                    if let p = model.progress {
                        DhPrimaryButton(title: "inviteAll.creating \(min(p.done + 1, p.total)) \(p.total)", isLoading: true) {}
                    } else if loading || batch || model.preparing || retry >= 2 {
                        if !online { DebtCaption(text: String(localized: "inviteAll.offline")) }
                        if loading || batch || model.preparing {
                            DhPrimaryButton(title: loading ? "inviteAll.createLoading" : "inviteAll.create \(create)", isLoading: model.preparing, identifier: "inviteAll.create") {
                                Task { await model.createAll() }
                            }
                            .disabled(!online || loading)
                        } else {
                            DhPrimaryButton(title: "inviteAll.retryN \(retry)", identifier: "inviteAll.retryAll") { Task { await model.retryAll() } }.disabled(!online)
                        }
                    }
                    if !model.links.isEmpty, !model.busy {
                        if pending.isEmpty, !batch, retry < 2 {
                            DhPrimaryButton(title: "addStudent.done", identifier: "inviteAll.done", action: leave)
                        } else {
                            DhSecondaryButton(title: "addStudent.done", identifier: "inviteAll.done", action: leave)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Các dòng đã bấm tạo (V11 khi đang tạo cả lớp, V12 khi chia sẻ)

    @ViewBuilder private var links: some View {
        let ready = model.links.filter { if case .ready = $0.state { true } else { false } }.count
        let shared = model.links.filter { if case .ready(_, .some) = $0.state { true } else { false } }.count
        if model.batchRunning {
            Text("inviteAll.keepOpen").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
        } else if ready > shared {
            DhInfoBanner(title: "inviteAll.bannerTitle", description: String(localized: "inviteAll.bannerBody"), warning: true)
        } else if ready > 0, pending.isEmpty {
            DhInfoBanner(title: "inviteAll.sharedAll").announced(String(localized: "inviteAll.sharedAll"))
        }
        let count = model.batchRunning || ready == 0
            ? String(localized: "inviteAll.created \(ready) \(model.links.count)") : String(localized: "inviteAll.shared \(shared) \(ready)")
        SectionLabel(key: "\(count)")
            .onChange(of: count) { _, now in AccessibilityNotification.Announcement(now).post() }
        DhListGroup {
            ForEach(Array(model.links.enumerated()), id: \.element.id) { i, row in
                if i > 0 { RowDivider() }
                linkRow(row)
            }
        }
    }

    private func linkRow(_ row: LinkRow) -> some View {
        let sharable = !model.batchRunning
        var chip: String?
        if sharable, case .ready(_, let way?) = row.state { chip = way == .copied ? String(localized: "inviteAll.copied") : String(localized: "inviteAll.sent") }
        return PersonRow(title: row.who.studentName, subtitle: relationAndName(row.who), chip: chip, note: note(row, sharable)) { trailing(row, sharable) }
    }

    private func note(_ row: LinkRow, _ sharable: Bool) -> String? {
        switch row.state {
        case .notCreated: String(localized: "inviteAll.notCreated")
        case .failed: String(localized: "inviteAll.failed")
        case .unsure: String(localized: "inviteAll.unsure")
        case .activated: String(localized: "inviteAll.activated")
        case .readOnly: String(localized: "inviteAll.readOnly")
        case .familyEnded: String(localized: "invite.familyEnded \(row.who.studentName)")
        case .ready(_, .copied) where sharable: String(localized: "inviteAll.pasteFirst")
        default: nil
        }
    }

    @ViewBuilder private func trailing(_ row: LinkRow, _ sharable: Bool) -> some View {
        let who = row.who
        switch row.state {
        case .waiting: DhChip(text: String(localized: "inviteAll.waiting"), style: .dashed)
        case .creating: DhChip(text: String(localized: "inviteAll.creatingOne"))
        case .ready where !sharable: DhChip(text: String(localized: "inviteAll.ready"), style: .success)
        case .ready(_, .some):
            DhTextButton(title: "classDetail.resend") { model.openShare(who.id) }.accessibilityLabel(Text("inviteAll.reshareA11y \(who.studentName)"))
        case .ready:
            smallButton("inviteAll.share", spoken: "inviteAll.shareA11y \(who.studentName)") { model.openShare(who.id) }
        case .notCreated where sharable:
            smallButton("inviteAll.createOne", spoken: "inviteAll.createOneA11y \(who.studentName)") { create(who) }.disabled(!canCreate)
        case .failed where sharable, .unsure where sharable:
            smallButton("inviteAll.retry", spoken: "inviteAll.retryA11y \(who.studentName)") { create(who) }.disabled(!canCreate)
        default: EmptyView()
        }
    }

    private var canCreate: Bool { online && !model.busy }

    private func create(_ who: Invitee) { Task { await model.create(who) } }

    private func smallButton(_ title: LocalizedStringKey, spoken: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        DhSecondaryButton(title: title, fullWidth: false, small: true, action: action).accessibilityLabel(Text(spoken))
    }

    private func relationAndName(_ who: Invitee) -> String { guardianRelationText(who.relation) + " · " + who.guardianName }

    // MARK: - Trước khi tạo (V10). Khối rỗng thì ẩn.

    @ViewBuilder private func beforeCreate(_ plan: InvitePlan) -> some View {
        let toCreate = model.toCreate
        let invited = model.invited
        if toCreate.isEmpty, invited.isEmpty, model.links.isEmpty {
            DhEmptyState(title: "inviteAll.emptyTitle", description: String(localized: "inviteAll.emptyBody")).frame(maxWidth: .infinity)
        }
        if !toCreate.isEmpty {
            Text("inviteAll.intro").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
            SectionLabel(key: "inviteAll.toCreate \(toCreate.count)")
            DhListGroup {
                ForEach(Array(toCreate.enumerated()), id: \.element.id) { i, who in
                    if i > 0 { RowDivider() }
                    PersonRow(title: who.studentName, subtitle: relationAndName(who)) {
                        if who.state == .expired {
                            DhChip(text: String(localized: "studentProfile.inviteExpired"), style: .warning)
                        } else {
                            DhChip(text: String(localized: "studentProfile.inviteNotInvited"), style: .outline)
                        }
                    }
                }
            }
        }
        self.invited(invited)
        if !plan.activatedIds.isEmpty, !toCreate.isEmpty || !invited.isEmpty {
            DebtCaption(text: String(localized: "inviteAll.activatedCount \(plan.activatedIds.count)"))
        }
        if !plan.noGuardian.isEmpty {
            SectionLabel(key: "inviteAll.noGuardian \(plan.noGuardian.count)")
            DhListGroup {
                ForEach(plan.noGuardian) { s in
                    DhListRow(title: "\(s.name)", subtitle: String(localized: "inviteAll.noGuardianSub"), onTap: { if !model.busy { onOpenStudent(s.id) } }) {
                        DhAvatar(name: s.name)
                    } trailing: {
                        DhChevron()
                    }
                }
            }
        }
    }

    /// Đang giữ link còn hạn: chỉ tạo lại khi bấm từng người.
    @ViewBuilder private func invited(_ list: [Invitee]) -> some View {
        if !list.isEmpty {
            SectionLabel(key: "inviteAll.invited \(list.count)")
            DhListGroup {
                ForEach(Array(list.enumerated()), id: \.element.id) { i, who in
                    if i > 0 { RowDivider() }
                    let days = who.invitedDaysAgo ?? 0
                    let since = days > 0 ? String(localized: "inviteAll.invitedDays \(days)") : String(localized: "inviteAll.invitedToday")
                    PersonRow(title: who.studentName, subtitle: guardianRelationText(who.relation) + " · " + since) {
                        smallButton("inviteAll.renew", spoken: "inviteAll.renewA11y \(who.studentName)") { create(who) }.disabled(!canCreate)
                    }
                }
            }
            DebtCaption(text: String(localized: "inviteAll.renewNote"))
        }
    }
}

/// "A", "A và B", "A, B và C", "A, B và 3 em khác".
func namesText(_ names: [String]) -> String {
    guard let last = names.last, names.count > 1 else { return names.first ?? "" }
    if names.count <= 3 { return String(localized: "names.and \(names.dropLast().joined(separator: ", ")) \(last)") }
    return String(localized: "inviteAll.namesMore \(names[0]) \(names[1]) \(names.count - 2)")
}

private struct RowDivider: View {
    @Environment(\.dhColors) private var colors

    var body: some View { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1).padding(.horizontal, TeachHubTokens.Dimens.spacingControl) }
}

/// Dòng một phụ huynh: `chip` và `note` dưới phụ đề; chữ lớn thì `trailing` xuống dưới cùng.
private struct PersonRow<Trailing: View>: View {
    let title: String
    let subtitle: String
    var chip: String?
    var note: String?
    @ViewBuilder let trailing: () -> Trailing

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let stacked = typeSize >= .xxxLarge
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhAvatar(name: title)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text(verbatim: subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                if let chip { DhChip(text: chip, style: .success) }
                if let note { Text(verbatim: note).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant) }
                if stacked { trailing() }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !stacked { trailing() }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
        .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
        .frame(minHeight: 56)
    }
}
