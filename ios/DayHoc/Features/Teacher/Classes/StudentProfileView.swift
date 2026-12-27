import SwiftUI

/// Màn đẩy [T07] đang mở. Mỗi lần mở là một `id` mới (model mới).
struct StudentProfileRoute: Identifiable, Hashable {
    let id = UUID()
    let studentId: String
}

/// Giữ `StudentProfileModel` suốt đời của màn.
struct StudentProfileHost: View {
    let app: AppModel
    let onBack: () -> Void
    let onInvoiceChanged: (TeacherInvoiceDTO) -> Void
    let onMessage: (String) -> Void
    @State private var model: StudentProfileModel
    /// [T11d] Công nợ của học sinh. Quay lại: hồ sơ tự tải lại khi hiện.
    @State private var debt: StudentDebtRoute?
    /// [T07f]
    @State private var editing: StudentEditRoute?
    @State private var online: Bool

    init(app: AppModel, studentId: String, onBack: @escaping () -> Void, onInvoiceChanged: @escaping (TeacherInvoiceDTO) -> Void,
         onMessage: @escaping (String) -> Void) {
        self.app = app
        self.onBack = onBack
        self.onInvoiceChanged = onInvoiceChanged
        self.onMessage = onMessage
        _model = State(initialValue: StudentProfileModel(source: ClassesAPI(api: app.api), studentId: studentId))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        StudentProfileView(
            model: model,
            online: online,
            onBack: onBack,
            onOpenDebt: { if debt == nil { debt = StudentDebtRoute(studentId: model.studentId, studentName: $0) } },
            onMessage: onMessage
        )
        .trackOnline(app.connectivity, $online)
        // Hồ sơ vừa tải lại: mở form sửa.
        .onChange(of: model.editReady) { _, ready in
            guard ready else { return }
            model.editReady = false
            if let p = model.profile { editing = StudentEditRoute(profile: p) }
        }
        .navigationDestination(item: $editing) { route in
            StudentEditHost(app: app, route: route, onClose: { editing = nil }, onDone: { result in
                editing = nil
                Task { await model.edited(result) }
            }, onMessage: onMessage)
        }
        .navigationDestination(item: $debt) { route in
            StudentDebtHost(context: FeesContext(app: app, onChanged: onInvoiceChanged, onToast: onMessage), route: route, onClose: { debt = nil })
        }
    }
}

/// [T07] Hồ sơ học sinh (Figma D14, US-1.4, US-1.7): header, phụ huynh (trạng thái mời + Mời/Gửi lại),
/// học phí, công tắc nhắc nợ và công nợ, lớp đang học, lịch sử trạng thái. "Sửa" mở form [T07f].
/// shortcut: [T07a] đổi trạng thái học và card Chuyên cần chờ backend bổ sung API.
struct StudentProfileView: View {
    @Environment(\.coverCloses) private var coverCloses
    @Bindable var model: StudentProfileModel
    let online: Bool
    let onBack: () -> Void
    /// Công nợ của học sinh (T11d); nhận tên học sinh.
    let onOpenDebt: (String) -> Void
    let onMessage: (String) -> Void

    /// Chiều cao thật của sheet chia sẻ: chữ lớn (Dynamic Type) thì sheet cao theo, không cắt nội dung.
    @State private var shareHeight: CGFloat = 250
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "studentProfile.title", onBack: onBack, leading: { EmptyView() }, trailing: { editButton.padding(.trailing, TeachHubTokens.Dimens.spacingContent) })
            if model.notFound {
                DhEmptyState(title: "studentProfile.notFound").frame(maxHeight: .infinity)
            } else if model.failed {
                DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refresh() } }
                    .frame(maxHeight: .infinity)
            } else if let p = model.profile {
                content(p)
            } else {
                ProgressView().frame(maxHeight: .infinity)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task(id: coverCloses) { await model.refresh() }
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
        .sheet(item: Binding(get: { model.share }, set: { model.share = $0 })) { s in
            InviteShareSheet(invite: s, onMessage: onMessage) { model.share = nil }
                .fixedSize(horizontal: false, vertical: true)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { shareHeight = $0 }
                .presentationDetents([.height(shareHeight)])
                .presentationDragIndicator(.visible)
                .presentationBackground(colors.surface)
        }
    }

    @ViewBuilder private var editButton: some View {
        if model.opening {
            DhSpinner()
        } else if let p = model.profile, canEditProfile(p) {
            DhTextButton(title: "studentProfile.edit") { Task { await model.openEdit() } }
                .disabled(model.busy)
                .accessibilityIdentifier("studentProfile.edit")
        }
    }

    private func content(_ p: StudentProfileDTO) -> some View {
        let now = Date.now
        return ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                header(p)
                card("studentProfile.sectionGuardians") { guardians(p.guardians, now: now) }
                card("studentProfile.sectionFee") { fee(p) }
                card("studentProfile.sectionClasses") { classes(p.enrollments) }
                card("studentProfile.sectionHistory") { history(p.statusHistory) }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.bottom, TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
    }

    private func header(_ p: StudentProfileDTO) -> some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhAvatar(name: p.fullName, size: 56)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                Text(verbatim: p.fullName).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).lineLimit(1)
                let school = [p.schoolClass, p.school].compactMap { $0?.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                if !school.isEmpty {
                    Text(verbatim: school.joined(separator: " · ")).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            DhChip(text: studentStatusText(p.status), style: p.status == "paused" ? .dashed : p.status == "left" ? .outline : .success)
        }
        .padding(.vertical, TeachHubTokens.Dimens.spacingPage)
    }

    private func card(_ title: LocalizedStringKey, @ViewBuilder _ body: () -> some View) -> some View {
        let content = body()
        return DhCard {
            Text(title).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
            content
        }
    }

    private func caption(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }

    private var divider: some View { Rectangle().fill(colors.outlineVariant).frame(height: 1) }

    @ViewBuilder
    private func guardians(_ list: [GuardianDTO], now: Date) -> some View {
        if list.isEmpty {
            caption("studentProfile.noGuardian")
        } else {
            ForEach(Array(list.enumerated()), id: \.element.id) { i, g in
                if i > 0 { divider }
                guardianRow(g, now: now)
            }
        }
    }

    private func guardianRow(_ g: GuardianDTO, now: Date) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                    Text(verbatim: g.fullName).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).lineLimit(1)
                    let sub = [guardianRelationText(g.relation), g.phone].compactMap { $0 }.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
                    Text(verbatim: sub.joined(separator: " · ")).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                inviteChip(g, now: now)
            }
            if model.invitingGuardianId == g.id {
                DhSpinner()
            } else if inviteActionFor(g) != nil {
                Group { switch g.inviteStatus {
                case "not_invited":
                    DhPrimaryButton(title: "studentProfile.invite", small: true, identifier: "studentProfile.invite") { invite(g) }
                        .fixedSize(horizontal: true, vertical: false)
                case "expired":
                    DhSecondaryButton(title: "studentProfile.resend", fullWidth: false, small: true, identifier: "studentProfile.resend") { invite(g) }
                default:
                    Button { invite(g) } label: {
                        Text("studentProfile.resend")
                            .dhText(TeachHubTokens.Typo.buttonSmall)
                            .foregroundStyle(colors.secondary)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("studentProfile.resend")
                } }
                .disabled(model.busy)
            }
        }
    }

    private func invite(_ g: GuardianDTO) {
        Task { await model.invite(g) }
    }

    @ViewBuilder
    private func fee(_ p: StudentProfileDTO) -> some View {
        let lines = p.enrollments.compactMap { e in feeLine(e).map { (e.enrollmentId, e.className, $0) } }
        if lines.isEmpty {
            caption("studentProfile.feeNone")
        } else {
            ForEach(lines, id: \.0) { _, className, line in
                infoRow(
                    line.overridden ? String(localized: "studentProfile.feeOverride \(className)") : className,
                    formatVnd(line.amount) + "/" + feeUnitText(line.feeType)
                )
            }
        }
        divider
        StudentDunningRow(debt: p.receivables, dunning: model.dunning, online: online, locked: model.busy, reloading: model.refreshing) { on in
            Task { await model.setDunning(on) }
        } onReload: {
            Task { await model.refresh() }
        }
        debtLine(p)
    }

    /// Mở T11d, kể cả khi số nợ là 0 (để xem lại khoản đã thu).
    private func debtLine(_ p: StudentProfileDTO) -> some View {
        let amount = p.receivables.outstandingAmount
        return Button { onOpenDebt(p.fullName) } label: {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("studentProfile.outstanding").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    caption("studentProfile.outstandingSub")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                LineAmount(amount: amount)
                DhChevron()
            }
            .multilineTextAlignment(.leading)
            .frame(minHeight: TeachHubTokens.Dimens.touchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("studentProfile.outstandingA11y \(thousands(String(amount)))"))
        .accessibilityIdentifier("studentProfile.debt")
    }

    @ViewBuilder
    private func classes(_ enrollments: [StudentProfileEnrollmentDTO]) -> some View {
        let current = enrollments.filter { $0.leftOn == nil }
        if current.isEmpty {
            caption("studentProfile.noClasses")
        } else {
            ForEach(current, id: \.enrollmentId) { e in
                Text("studentProfile.classLine \(e.className) \(e.subject)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
        }
    }

    @ViewBuilder
    private func history(_ list: [StudentStatusChangeDTO]) -> some View {
        if list.isEmpty {
            caption("studentProfile.noHistory")
        } else {
            ForEach(Array(list.enumerated()), id: \.offset) { _, h in
                Text("studentProfile.historyLine \(studentStatusText(h.fromStatus)) \(studentStatusText(h.toStatus)) \(formatDay(h.changedAt))")
                    .dhText(TeachHubTokens.Typo.body)
                    .foregroundStyle(colors.onSurface)
            }
        }
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack {
            Text(verbatim: label).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            Spacer(minLength: TeachHubTokens.Dimens.spacingControl)
            Text(verbatim: value).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
        }
    }
}

/// Trạng thái mời của một phụ huynh (T07, T07f).
func inviteChip(_ g: GuardianDTO, now: Date) -> DhChip {
    switch g.inviteStatus {
    case "activated": DhChip(text: String(localized: "studentProfile.inviteActivated"), style: .success)
    case "expired": DhChip(text: String(localized: "studentProfile.inviteExpired"), style: .warning)
    case "invited":
        if let days = invitedDaysAgo(g, now: now), days > 0 {
            DhChip(text: String(localized: "studentProfile.invitedDays \(days)"), style: .dashed)
        } else {
            DhChip(text: String(localized: "studentProfile.invitedToday"), style: .dashed)
        }
    default: DhChip(text: String(localized: "studentProfile.inviteNotInvited"), style: .outline)
    }
}
