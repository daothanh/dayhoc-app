import SwiftUI

/// Màn đẩy [T07h], [T07i], [T07d]. `enrollmentId` khi rời một lớp hoặc chuyển lớp.
struct StudentChangeRoute: Identifiable, Hashable {
    let id = UUID()
    let kind: ChangeKind
    var enrollmentId: String?
}

/// Giữ `StudentChangeModel` suốt đời của màn.
struct StudentChangeHost: View {
    let app: AppModel
    let onClose: () -> Void
    let onDone: (EditResult) -> Void
    @State private var model: StudentChangeModel
    @State private var online: Bool

    init(app: AppModel, studentId: String, route: StudentChangeRoute, onClose: @escaping () -> Void, onDone: @escaping (EditResult) -> Void) {
        self.app = app
        self.onClose = onClose
        self.onDone = onDone
        _model = State(initialValue: StudentChangeModel(
            source: ClassesAPI(api: app.api),
            attendance: app.attendance.pending,
            plan: PlanClient(api: PlanAPI(api: app.api), onPro: app.attendance.resumeReadOnly),
            studentId: studentId, kind: route.kind, enrollmentId: route.enrollmentId
        ))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        StudentChangeView(model: model, online: online, onClose: onClose, onDone: onDone)
            .trackOnline(app.connectivity, $online)
            .task { if model.profile == nil { await model.load() } }
            .onDisappear { model.cancelWork() }
    }
}

/// [T07h] cho nghỉ hẳn, tạm nghỉ, rời lớp (W07–W10), [T07i] học lại (W14) và [T07d] chuyển lớp (W18, W19). Cùng màn với `StudentChangeScreen` bên Android.
struct StudentChangeView: View {
    let model: StudentChangeModel
    let online: Bool
    /// Bỏ form, chưa gửi gì.
    let onClose: () -> Void
    /// Đã gửi: T07 phải tải lại.
    let onDone: (EditResult) -> Void

    private enum Anchor: Hashable { case top, date, detail }

    @State private var confirmDiscard = false
    @State private var leavingUnsure = false
    @State private var askingDiscard = false
    @State private var pickingReason = false
    @FocusState private var typing: Bool
    @AccessibilityFocusState private var dateFocused: Bool
    @Environment(\.dhColors) private var colors

    private var noClass: Bool { model.classes?.allSatisfy(\.studying) == true }

    private func close() {
        if model.saving || model.result != nil { return }
        typing = false
        if model.unsure { leavingUnsure = true } else if model.dirty { confirmDiscard = true } else { discardForm() }
    }

    private func discardForm() {
        model.cancelWork()
        onClose()
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(verbatimTitle: title, onBack: close, backIcon: "ic_close", backLabel: "classForm.close", leading: { EmptyView() }, trailing: { EmptyView() })
            if !online { DhOfflineBanner(title: "today.offline.title", description: "studentEdit.offline") }
            form
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, onDiscard: discardForm)
        .overlay { dialog }
        .overlay { PlanLimitDialog(gate: model.gate) }
        .sheet(isPresented: $pickingReason) { reasonSheet }
        .reportUnsaved(model.unsaved, saving: model.saving, model.unsure ? .sent : .form)
        .onChange(of: model.result) { _, r in if let r { onDone(r) } }
    }

    private var title: String {
        guard model.profile != nil else { return String(localized: "status.section") }
        return switch model.kind {
        case .leave: String(localized: "change.titleLeave \(model.name)")
        case .pause: String(localized: "change.titlePause \(model.name)")
        case .leaveClass: String(localized: "change.titleLeaveClass \(model.name) \(model.leavingName ?? "")")
        case .transfer: String(localized: "change.titleTransfer \(model.name)")
        default: String(localized: "change.titleReturn \(model.name)")
        }
    }

    private var form: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) { content }
                    .id(Anchor.top)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            // Banner điểm danh chờ gửi ở trên cùng: đưa về đó, kể cả khi vừa bấm nút ở dưới.
            .onChange(of: model.waiting) { _, waiting in if !waiting.isEmpty { withAnimation { proxy.scrollTo(Anchor.top, anchor: .top) } } }
            // Ngày bị chặn: đưa cả ô ngày lẫn lý do vào màn, ô ngày nhận focus.
            .onChange(of: model.dateBlock) { _, block in
                guard block != nil else { return }
                typing = false
                withAnimation { proxy.scrollTo(Anchor.date, anchor: .center) }
                dateFocused = true
            }
            .onChange(of: model.showErrors) { _, show in
                guard show, model.reason == .other else { return }
                withAnimation { proxy.scrollTo(Anchor.detail, anchor: .center) }
                typing = true
            }
            .safeAreaInset(edge: .bottom) { if !model.loadFailed, !noClass { bottomBar } }
        }
    }

    @ViewBuilder private var content: some View {
        if model.loadFailed {
            DhEmptyState(title: "change.loadFailed", actionTitle: "retry") { Task { await model.load() } }
        } else if let p = model.profile {
            if noClass {
                DhEmptyState(title: "change.noClassTitle", description: String(localized: "change.noClassBody"))
            } else {
                fields(p)
            }
        } else {
            skeleton
        }
    }

    private var skeleton: some View {
        ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }.accessibilityHidden(true)
    }

    @ViewBuilder private func fields(_ p: StudentProfileDTO) -> some View {
        let transfer = model.kind == .transfer
        if !model.waiting.isEmpty { waitingBanner }
        if transfer {
            DebtCaption(text: String(localized: "change.transferNow \(model.name) \(model.leavingName ?? "")"))
        }
        if let classes = model.classes { classPicker(classes, transfer: transfer) }
        if model.classes != nil, model.classId == nil {
            muted("change.pickClassHint")
        } else if model.overLimit {
            if model.classes == nil { muted("plan.limitReturnWait") }
        } else {
            dateField.id(Anchor.date)
            if model.asksDiscounts { keepDiscounts }
            if model.kind != .return, !transfer { reasonField }
            impact(p)
        }
    }

    /// Chuyển lớp: mang giảm trừ sang lớp mới (D4).
    @ViewBuilder private var keepDiscounts: some View {
        let names = discountNames(model.discounts, feeType: model.leaving?.feeType)
        DhListGroup {
            Toggle(isOn: Binding(get: { model.keepDiscounts }, set: { _ = model.setKeepDiscounts($0) })) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("change.keepDiscounts").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    if !names.isEmpty { DebtCaption(text: names) }
                }
                .multilineTextAlignment(.leading)
            }
            .toggleStyle(DhSwitchStyle(colors: colors))
            .padding(TeachHubTokens.Dimens.spacingControl)
            .frame(minHeight: 56)
            .background(colors.surface)
            .accessibilityIdentifier("change.keepDiscounts")
            .disabled(model.locked)
        }
        if model.keepDiscounts, let date = model.date, let cap = discountCap(model.discounts, effectiveOn: date) {
            DebtCaption(text: cap)
        }
    }

    private func muted(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
    }

    // MARK: Điểm danh chờ gửi

    private var waitingBanner: some View {
        let planLimited = model.waiting.allSatisfy(\.planLimited)
        let title = String(localized: "change.waitingTitle \(model.name)")
        let body = waitingText(model.kind, model.waiting)
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhInfoBanner(
                title: "\(title)", description: body,
                actionTitle: model.sending ? "change.waitingSending" : planLimited ? "attendance.discardKept" : "change.waitingSend",
                onAction: { if planLimited { askingDiscard = true } else { Task { await model.sendWaiting() } } },
                warning: true, actionEnabled: !model.locked && (online || planLimited)
            )
            .announced("\(title). \(body)")
            if model.sendFailed, !planLimited {
                Text("change.waitingFailed").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                    .announced(String(localized: "change.waitingFailed"))
            }
        }
    }

    // MARK: Lớp để học lại hoặc chuyển tới

    @ViewBuilder private func classPicker(_ classes: [ReturnClass], transfer: Bool) -> some View {
        SectionLabel(key: transfer ? "change.pickClassTransfer" : "change.pickClass")
        DhListGroup {
            ForEach(classes) { c in
                let sub = transfer ? transferClassText(c, discounted: !model.discounts.isEmpty) : returnClassText(c)
                RadioRow(title: c.name, subtitle: sub, selected: c.id == model.classId) { model.pickClass(c.id) }
                    .accessibilityIdentifier("change.class.\(c.id)")
                    .disabled(model.locked || !c.open)
            }
        }
    }

    // MARK: Ngày

    private var dateField: some View {
        let label: LocalizedStringKey = switch model.kind {
        case .pause: "change.datePause"
        case .return: "change.dateReturn"
        case .transfer: "change.dateTransfer"
        default: "change.dateLeave"
        }
        // Chưa chọn được ngày nào mà server chưa nói vì sao: dòng gợi ý đã đủ.
        let block = model.dateBlock.flatMap { b in
            let late = if let date = model.date, let latest = b.latestOn { date > latest } else { false }
            return b.kind != nil || b.message != nil || late ? b : nil
        }
        let problem = block.map { blockText($0, date: model.date, className: model.picked?.name) }
        let helper = problem == nil ? dateHelper(model.kind, earliestOn: model.earliestOn, latestOn: model.latestOn) : nil
        let date = model.date.flatMap(parseIsoDate)
        let min = model.earliestOn.flatMap(parseIsoDate)
        let max = model.latestOn.flatMap(parseIsoDate)
        // Chưa có ngày nào hợp lệ thì để chọn tự do, server nói lý do.
        let open = if let min, let max { min > max } else { false }
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
            FormField(label: label, required: true, errorText: problem, helper: helper.map { "\($0)" }) {
                DateSelect(date: date, invalid: problem != nil, minDate: open ? nil : min, maxDate: open ? nil : max, fallback: date ?? .now) { day in
                    model.setDate(isoDate(day))
                }
                .accessibilityLabel(Text(label))
                .accessibilityValue(Text(verbatim: [model.date.map { formatDay($0) }, problem].compactMap { $0 }.joined(separator: ". ")))
                .accessibilityIdentifier("change.date")
                .accessibilityFocused($dateFocused)
                .disabled(model.locked || date == nil)
            }
            if model.dateMoved, let day = model.date {
                let moved = String(localized: "change.dateMoved \(dayMonth(day))")
                Text(verbatim: moved).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).announced(moved)
            }
        }
    }

    // MARK: Lý do

    @ViewBuilder private var reasonField: some View {
        if model.reasonRequired {
            let problem = model.showErrors && model.reason == nil ? String(localized: "change.reasonPick") : nil
            FormField(label: "change.reason", required: true, errorText: problem) {
                Button { pickingReason = true } label: {
                    SelectBox(value: model.reason?.label, placeholder: "change.reasonPick", invalid: problem != nil)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("change.reason"))
                .accessibilityValue(Text(verbatim: model.reason?.label ?? problem ?? ""))
                .accessibilityIdentifier("change.reason")
                .disabled(model.locked)
            }
            if model.reason == .other {
                let missing = model.showErrors && model.reasonText.isBlank ? String(localized: "change.reasonDetailError") : nil
                FormField(label: "change.reasonDetail", required: true, errorText: missing) {
                    reasonText("change.reasonDetail", prompt: nil, invalid: missing != nil)
                }
                .id(Anchor.detail)
            }
        } else {
            FormField(label: "change.reason") { reasonText("change.reason", prompt: "change.reasonOptional", invalid: false) }
        }
    }

    private func reasonText(_ label: LocalizedStringKey, prompt: LocalizedStringResource?, invalid: Bool) -> some View {
        DhTextField(label: nil, text: Binding(get: { model.reasonText }, set: { model.setReasonText($0) }), prompt: prompt, identifier: "change.reasonText",
                    invalid: invalid, maxLines: 3)
            .focused($typing)
            .accessibilityLabel(Text(label))
            .disabled(model.locked)
    }

    private var reasonSheet: some View {
        ActionSheet(title: String(localized: "change.reason"), onClose: { pickingReason = false }) {
            DhListGroup {
                ForEach(LeaveReason.allCases, id: \.self) { r in
                    RadioRow(title: r.label, subtitle: nil, selected: model.reason == r) {
                        model.setReason(r)
                        pickingReason = false
                    }
                }
            }
        }
    }

    // MARK: Khối "KHI…": số của server, hoặc vì sao chưa có

    @ViewBuilder private func impact(_ p: StudentProfileDTO) -> some View {
        switch model.kind {
        case .pause: SectionLabel(key: "change.whenPause \(model.name)")
        case .leaveClass: SectionLabel(key: "change.whenLeaveClass \(model.name)")
        case .return: SectionLabel(key: "change.whenReturn \(model.name)")
        case .transfer: SectionLabel(key: "change.whenTransfer")
        default: SectionLabel(key: "change.whenLeave \(model.name)")
        }
        if model.previewing {
            skeleton
        } else if model.dateBlock != nil {
            muted("change.waitDate")
        } else if model.previewFailed {
            muted("change.impactFailed").announced(String(localized: "change.impactFailed"))
            DhTextButton(title: "retry") { Task { await model.retryPreview() } }
                .accessibilityIdentifier("change.retry")
                .disabled(model.locked)
        } else if !model.waiting.isEmpty {
            muted("change.waitAttendance")
        } else if let i = model.impact {
            let rows = impactRows(model.kind, p, enrollmentId: model.enrollmentId, className: model.picked?.name, i)
            if !rows.isEmpty {
                DhListGroup { ForEach(Array(rows.enumerated()), id: \.offset) { ImpactLine(row: $1) } }
            }
            let notes = impactNotes(
                model.kind, p, enrollmentId: model.enrollmentId, effectiveOn: i.effectiveOn,
                returning: model.picked, missing: model.missing, today: shiftIsoDate(i.latestOn, by: -1)
            )
            ForEach(notes, id: \.self) { DebtCaption(text: $0) }
        }
    }

    // MARK: Nút chính và lỗi ngay trên nút

    private var bottomBar: some View {
        DhBottomActionBar {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                problem
                DhPrimaryButton(
                    title: model.gate.note == .unsure ? "retry" : "\(buttonText)",
                    loadingTitle: "onboarding.saving",
                    isLoading: (model.saving && !model.confirming) || model.gate.opening,
                    identifier: "change.submit"
                ) {
                    typing = false
                    Task { await model.submit() }
                }
                .disabled(!model.canSubmit || !online)
            }
        }
    }

    /// "Nghỉ hẳn từ 27/12"; chưa chọn lớp hoặc chưa có ngày dùng được thì bỏ ngày.
    private var buttonText: String {
        let on = model.dateBlock == nil && (model.classes == nil || model.classId != nil) ? model.date.map { dayMonth($0) } : nil
        return switch model.kind {
        case .leave: on.map { String(localized: "change.leaveFrom \($0)") } ?? String(localized: "status.leave")
        case .pause: on.map { String(localized: "change.pauseFrom \($0)") } ?? String(localized: "status.pause")
        case .leaveClass: on.map { String(localized: "change.leaveClassFromButton \($0)") } ?? String(localized: "change.confirmLeaveClassAction")
        case .transfer: on.map { String(localized: "change.transferFromButton \($0)") } ?? String(localized: "change.confirmTransferAction")
        default: on.map { String(localized: "change.returnFrom \($0)") } ?? String(localized: "status.return")
        }
    }

    @ViewBuilder private var problem: some View {
        if let locked = model.lockedClass {
            banner(String(localized: "change.returnLocked \(locked) \(model.name)"))
        } else if model.gate.note != nil {
            PlanNoteLine(note: model.gate.note, subject: .return, button: buttonText)
        } else {
            switch model.problem {
            case nil: EmptyView()
            case .conflict: banner(String(localized: "change.conflict \(model.name)"), String(localized: "change.conflictBody"))
            case .unsure: banner(String(localized: "change.unsure"))
            case .rateLimited: banner(String(localized: "invite.rateLimited"))
            case .planLimit: banner(String(localized: "plan.limitOver"))
            case .readOnlyClass: banner(String(localized: "classSettings.readOnly"))
            case .classChanged(let name): banner(String(localized: "change.classChanged \(name)"))
            case .saveFailed: banner(String(localized: "onboarding.errorGeneric"))
            case .rejected(let message): banner(message)
            }
        }
    }

    private func banner(_ title: String, _ body: String? = nil) -> some View {
        DhInfoBanner(title: "\(title)", description: body, warning: true)
            .announced([title, body].compactMap { $0 }.joined(separator: ". "))
            .id(title)
    }

    // MARK: Hộp thoại

    @ViewBuilder private var dialog: some View {
        if leavingUnsure {
            TextDialog(
                title: String(localized: "studentEdit.leaveTitle"), text: String(localized: "studentEdit.leaveBody"),
                stay: "studentEdit.leaveStay", onStay: { leavingUnsure = false }, confirm: "studentEdit.leaveConfirm", onConfirm: {
                    model.cancelWork()
                    onDone(.unknown)
                }
            )
        } else if askingDiscard {
            TextDialog(
                title: String(localized: "attendance.discardKept.title"), text: String(localized: "attendance.discardKept.body"),
                stay: "attendance.discard.stay", onStay: { askingDiscard = false }, confirm: "attendance.discardKept",
                onConfirm: {
                    askingDiscard = false
                    Task { await model.discardWaiting() }
                }
            )
        } else if model.confirming, let p = model.profile, let i = model.impact {
            // Hộp W09, W19: số vừa tính lại.
            let title: String = switch model.kind {
            case .transfer: String(localized: "change.confirmTransferTitle \(model.name) \(model.picked?.name ?? "")")
            case .leaveClass: String(localized: "change.confirmLeaveClassTitle \(model.name) \(model.leavingName ?? "")")
            default: String(localized: "change.confirmLeaveTitle \(model.name)")
            }
            let action: LocalizedStringKey = switch model.kind {
            case .transfer: "change.confirmTransferAction"
            case .leaveClass: "change.confirmLeaveClassAction"
            default: "status.leave"
            }
            DhDialog(onDismiss: model.dismissConfirm, buttons: {
                DhDialogButtons(
                    dismissTitle: "change.review", onDismiss: model.dismissConfirm,
                    confirmTitle: action, onConfirm: { Task { await model.confirm() } },
                    loading: model.saving, loadingTitle: "onboarding.saving", dismissIdentifier: "dialog.stay", confirmIdentifier: "dialog.confirm"
                )
            }) {
                DialogTitle(text: "\(title)")
                DialogText(text: confirmBody(model.kind, p, enrollmentId: model.enrollmentId, i, to: model.picked, keepDiscounts: model.keepDiscounts))
            }
        }
    }
}

private struct ImpactLine: View {
    let row: ImpactRow

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhListRow(title: "\(row.title)", subtitle: row.subtitle, stackTrailingAt: .xxxLarge) {
            if let amount = row.amount {
                Text(verbatim: signedVnd(amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Chạm cả hàng; hàng khóa vẫn đọc được lý do ở phụ đề.
private struct RadioRow: View {
    let title: String
    let subtitle: String?
    let selected: Bool
    let onTap: () -> Void

    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: TeachHubTokens.Dimens.spacingPage) {
                DhRadio(selected: selected)
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: title).dhText(TeachHubTokens.Typo.body).foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
                    if let subtitle { DebtCaption(text: subtitle) }
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(TeachHubTokens.Dimens.spacingContent)
            .frame(minHeight: 56)
            .overlay(alignment: .bottom) { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Sheet vài việc để chọn: cao theo nội dung, chữ lớn quá màn thì cuộn.
struct ActionSheet<Content: View>: View {
    let title: String
    let onClose: () -> Void
    @ViewBuilder let content: () -> Content

    @Environment(\.dhColors) private var colors
    @State private var height: CGFloat = 300

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "\(title)", onClose: onClose)
                content()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.height(height)])
        .presentationBackground(colors.surface)
    }
}
