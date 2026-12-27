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
    /// [T07h], [T07i]
    @State private var change: StudentChangeRoute?
    /// [T07e]
    @State private var feeOverride: FeeOverrideRoute?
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
            onChangeStatus: { kind, id in if change == nil { change = StudentChangeRoute(kind: kind, enrollmentId: id) } },
            onOpenFee: { id in if feeOverride == nil { feeOverride = FeeOverrideRoute(enrollmentId: id) } },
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
        .navigationDestination(item: $change) { route in
            StudentChangeHost(app: app, studentId: model.studentId, route: route, onClose: { change = nil }, onDone: { result in
                change = nil
                Task { await model.edited(result) }
            })
        }
        .navigationDestination(item: $feeOverride) { route in
            FeeOverrideHost(app: app, studentId: model.studentId, route: route, onClose: { feeOverride = nil }, onDone: { result in
                feeOverride = nil
                Task { await model.edited(result) }
            })
        }
        .navigationDestination(item: $debt) { route in
            StudentDebtHost(context: FeesContext(app: app, onChanged: onInvoiceChanged, onToast: onMessage), route: route, onClose: { debt = nil })
        }
    }
}

/// [T07] Hồ sơ học sinh (Figma D14, US-1.4, US-1.7): header, phụ huynh (trạng thái mời + Mời/Gửi lại),
/// học phí, công tắc nhắc nợ và công nợ, lớp đang học, lịch sử trạng thái. "Sửa" mở form [T07f].
/// Đổi trạng thái học ở sheet [T07a], rời một lớp ở [T07g]; có lịch chờ thì hủy ở banner.
/// shortcut: card Chuyên cần chờ backend bổ sung API.
struct StudentProfileView: View {
    @Environment(\.coverCloses) private var coverCloses
    @Bindable var model: StudentProfileModel
    let online: Bool
    let onBack: () -> Void
    /// Công nợ của học sinh (T11d); nhận tên học sinh.
    let onOpenDebt: (String) -> Void
    /// Form [T07h], [T07i]; `enrollmentId` khi rời một lớp.
    let onChangeStatus: (ChangeKind, _ enrollmentId: String?) -> Void
    /// Học phí riêng của một ghi danh ([T07e]).
    let onOpenFee: (String) -> Void
    let onMessage: (String) -> Void

    /// Chiều cao thật của sheet chia sẻ: chữ lớn (Dynamic Type) thì sheet cao theo, không cắt nội dung.
    @State private var shareHeight: CGFloat = 250
    @State private var openClass: StudentProfileEnrollmentDTO?
    @State private var choosing = false
    @State private var askingCancel = false
    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.tenantTimeZone) private var zone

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
        .sheet(item: $openClass) { e in if let p = model.profile { classSheet(p, e) } }
        .sheet(isPresented: $choosing) { if let p = model.profile { statusSheet(p) } }
        .overlay {
            if askingCancel, let p = model.profile, let pending = p.pendingChange {
                let text = cancelText(p, pending)
                TextDialog(title: text.title, text: text.body, stay: "change.review", onStay: { askingCancel = false }, confirm: "change.cancel") {
                    askingCancel = false
                    Task { await model.cancelChange() }
                }
            }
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
                if let b = statusBanner(p) { banner(b) }
                card("studentProfile.sectionGuardians") { guardians(p.guardians, now: now) }
                card("studentProfile.sectionFee") { fee(p) }
                if p.status == "left", p.changes != nil {
                    let past = (p.pastEnrollments ?? []).map(\.className)
                    if !past.isEmpty { card("studentProfile.sectionPastClasses") { pastClasses(past) } }
                } else {
                    card("studentProfile.sectionClasses") { classes(p) }
                }
                if canChangeStatus(p), p.status != "left" { card("status.section") { statusRow(p) } }
                card("studentProfile.sectionHistory") { history(p) }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.bottom, TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
    }

    private func header(_ p: StudentProfileDTO) -> some View {
        beside {
            DhAvatar(name: p.fullName, size: 56)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                Text(verbatim: p.fullName).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                let school = [p.schoolClass, p.school].compactMap { $0?.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                if !school.isEmpty {
                    Text(verbatim: school.joined(separator: " · ")).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            DhChip(text: studentStatusText(p.status), style: p.status == "paused" || p.status == "left" ? .dashed : .success)
        }
        .padding(.vertical, TeachHubTokens.Dimens.spacingPage)
    }

    /// Tên và nhãn cạnh nhau; chữ lớn thì xếp dọc để không cắt tên, số điện thoại.
    private func beside(@ViewBuilder _ content: () -> some View) -> some View {
        let layout = typeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl))
            : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingContent))
        return layout(content)
    }

    private func banner(_ b: StatusBanner) -> some View {
        DhInfoBanner(
            title: "\(b.title)", description: b.body, actionTitle: b.action.map { $0 == .cancel ? "change.cancel" : "status.return" },
            onAction: { if b.action == .cancel { askingCancel = true } else { onChangeStatus(.return, nil) } },
            warning: b.warning, actionEnabled: !model.busy && online
        )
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
            beside {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                    Text(verbatim: g.fullName).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    let sub = [guardianRelationText(g.relation), g.phone].compactMap { $0 }.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
                    Text(verbatim: sub.joined(separator: " · ")).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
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
                .disabled(model.busy || model.inviteLocked)
                if model.inviteLocked {
                    Text("inviteAll.readOnly").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
            }
        }
    }

    private func invite(_ g: GuardianDTO) {
        Task { await model.invite(g) }
    }

    @ViewBuilder
    private func fee(_ p: StudentProfileDTO) -> some View {
        StudentDunningRow(debt: p.receivables, dunning: model.dunning, online: online, locked: model.busy, reloading: model.refreshing, lockedUntil: transferDate(p)) { on in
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
        // Form sửa sắp mở: không để nó đè lên màn Công nợ.
        .disabled(model.opening)
    }

    @ViewBuilder
    private func classes(_ p: StudentProfileDTO) -> some View {
        let current = currentEnrollments(p)
        if current.isEmpty {
            caption("studentProfile.noClasses")
        } else {
            ForEach(Array(current.enumerated()), id: \.element.enrollmentId) { i, e in
                if i > 0 { divider }
                let sub = classRowNote(p, e) ?? feeText(e)
                if canEditFee(e) || canChangeStatus(p) {
                    openRow(e.className, sub: sub, identifier: "studentProfile.class.\(e.enrollmentId)") { openClass = e }
                } else {
                    rowText(e.className, sub: sub).accessibilityElement(children: .combine)
                }
            }
        }
    }

    private func pastClasses(_ names: [String]) -> some View {
        let distinct = names.enumerated().filter { i, n in names.firstIndex(of: n) == i }.map(\.element)
        return ForEach(distinct, id: \.self) { Text(verbatim: $0).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface) }
    }

    /// Mở [T07a]. Có lịch chờ hoặc đã nghỉ hẳn thì banner lo việc này.
    private func statusRow(_ p: StudentProfileDTO) -> some View {
        openRow(studentStatusText(p.status), sub: p.status == "paused" ? String(localized: "status.pausedSub") : String(localized: "status.activeSub"),
                identifier: "studentProfile.status") { choosing = true }
    }

    private func rowText(_ title: String, sub: String?) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(verbatim: title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            if let sub, !sub.isEmpty { DebtCaption(text: sub) }
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func openRow(_ title: String, sub: String?, identifier: String, onTap: @escaping () -> Void) -> some View {
        Button(action: onTap) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                rowText(title, sub: sub)
                DhChevron()
            }
            .frame(minHeight: TeachHubTokens.Dimens.touchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
        .disabled(model.busy)
    }

    /// [T07a] (W06).
    private func statusSheet(_ p: StudentProfileDTO) -> some View {
        func row(_ title: LocalizedStringKey, _ sub: String?, _ kind: ChangeKind) -> some View {
            DhListRow(title: title, subtitle: sub, onTap: {
                choosing = false
                onChangeStatus(kind, nil)
            }) { DhChevron() }
                .accessibilityIdentifier("status.\(kind.rawValue)")
        }
        return ActionSheet(title: String(localized: "status.sheetTitle \(p.fullName)"), onClose: { choosing = false }) {
            DhListGroup {
                if p.status == "paused" {
                    let names = currentEnrollments(p).map(\.className)
                    row("status.return", names.isEmpty ? nil : String(localized: "status.returnSub \(names.joined(separator: ", "))"), .return)
                } else {
                    row("status.pause", String(localized: "status.pauseSub"), .pause)
                }
                row("status.leave", String(localized: "status.leaveSub"), .leave)
            }
            caption("status.sheetNote")
        }
    }

    /// [T07g] Việc của em ở một lớp (W02).
    private func classSheet(_ p: StudentProfileDTO, _ e: StudentProfileEnrollmentDTO) -> some View {
        let others = currentEnrollments(p).filter { $0.enrollmentId != e.enrollmentId }.map(\.className)
        let paused = p.status == "paused"
        let transferOn = transferDate(p)
        return ActionSheet(title: e.className, onClose: { openClass = nil }) {
            if let joined = e.joinedOn { caption("class.actionsSince \(p.fullName) \(formatDay(joined))") }
            DhListGroup {
                if canEditFee(e) {
                    DhListRow(
                        title: "feeOverride.row",
                        subtitle: transferOn == nil ? feeText(e, short: true) : String(localized: "class.lockedTransfer \(dayMonth(transferOn!))"),
                        onTap: transferOn == nil ? {
                            openClass = nil
                            onOpenFee(e.enrollmentId)
                        } : nil
                    ) { if transferOn == nil { DhChevron() } }
                        .accessibilityIdentifier("class.feeOverride")
                }
                if canChangeStatus(p) {
                    if paused || changeAllowed(p, .transfer, e.enrollmentId) {
                        DhListRow(
                            title: "class.transfer",
                            subtitle: paused ? String(localized: "class.transferPaused") : String(localized: "class.transferSub \(e.className)"),
                            onTap: paused ? nil : {
                                openClass = nil
                                onChangeStatus(.transfer, e.enrollmentId)
                            }
                        ) { if !paused { DhChevron() } }
                            .accessibilityIdentifier("class.transfer")
                    }
                    DhListRow(
                        title: others.isEmpty ? "status.leave" : "class.leave",
                        subtitle: others.isEmpty ? String(localized: "class.leaveOnly") : String(localized: "class.leaveSub \(others.joined(separator: ", "))"),
                        onTap: {
                            openClass = nil
                            if others.isEmpty { onChangeStatus(.leave, nil) } else { onChangeStatus(.leaveClass, e.enrollmentId) }
                        }
                    ) { DhChevron() }
                        .accessibilityIdentifier("class.leave")
                }
            }
        }
    }

    @ViewBuilder
    private func history(_ p: StudentProfileDTO) -> some View {
        // Server cũ chỉ có lần đổi trạng thái đã xảy ra.
        // Ghi rõ kiểu: Xcode 26 (CI) suy ra cặp không tên từ nhánh `??`.
        let lines: [(title: String, sub: String)] = p.changes?.map { historyLine($0, pendingId: p.pendingChange?.id, zone: zone) } ?? p.statusHistory.map {
            (String(localized: "studentProfile.historyLine \(studentStatusText($0.fromStatus)) \(studentStatusText($0.toStatus)) \(formatDay($0.changedAt))"), "")
        }
        if lines.isEmpty {
            caption("studentProfile.noHistory")
        } else {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                rowText(line.title, sub: line.sub).accessibilityElement(children: .combine)
            }
        }
    }
}

extension StudentProfileEnrollmentDTO: Identifiable {
    var id: String { enrollmentId }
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
