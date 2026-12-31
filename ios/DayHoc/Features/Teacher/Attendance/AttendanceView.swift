import SwiftUI

/// [T04] Điểm danh (Figma A03–A09, A26–A28). Màn đẩy, không có bottom nav. `endsAt` lấy từ thẻ buổi ở T03.
struct AttendanceView: View {
    let model: AttendanceModel
    let endsAt: Date?
    let timeZone: TimeZone
    let onClose: () -> Void
    /// Mở Công nợ của các em phải tự xử lý tiền, sau khi đọc hộp.
    let onOpenDebts: (AttendanceFollowUp) -> Void
    /// Mở [T14] từ banner lớp chỉ xem.
    let onOpenPlan: () -> Void

    @Environment(\.dhColors) private var colors
    @State private var confirmDiscardKept = false

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: title,
                subtitle: subtitle,
                onBack: back,
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            if model.loading {
                VStack(spacing: 0) {
                    ForEach(0..<6, id: \.self) { _ in DhSkeletonRow().padding(.vertical, TeachHubTokens.Dimens.spacingControl) }
                    Spacer()
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
                .accessibilityHidden(true)
            } else if model.loadFailed {
                ScrollView {
                    DhEmptyState(title: "attendance.loadFailed", description: nil, actionTitle: "today.retry") {
                        Task { await model.load() }
                    }
                }
            } else {
                if model.offline && model.readOnly == nil {
                    DhOfflineBanner(title: "attendance.offline.title", description: "attendance.offline.body")
                }
                list
                if let error = model.error { errorBar(error) }
                if model.readOnly == nil { actionBar }
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task { await model.load() }
        .task { await model.observeConnectivity() }
        .background(SwipeBackGate(allowed: model.canLeaveFreely))
        .reportUnsaved(!model.canLeaveFreely, saving: model.saving, .attendance)
        .onChange(of: model.done) { _, done in if done { onClose() } }
        .alert("attendance.discard.title", isPresented: Binding(get: { model.confirmDiscard }, set: { if !$0 { model.stay() } })) {
            Button("attendance.discard.stay", role: .cancel) { model.stay() }
            Button("attendance.discard.confirm", role: .destructive) { Task { await model.discard() } }
        } message: {
            Text("attendance.discard.body")
        }
        .alert("attendance.discardKept.title", isPresented: $confirmDiscardKept) {
            Button("attendance.discard.stay", role: .cancel) {}
            Button("attendance.discardKept", role: .destructive) { Task { await model.discardFailed() } }
        } message: {
            Text("attendance.discardKept.body")
        }
        .overlay {
            if let f = model.followUp {
                FollowUpDialog(followUp: f, onClose: { Task { await model.followUpRead() } }) {
                    Task {
                        await model.followUpRead()
                        onOpenDebts(f)
                    }
                }
            }
        }
    }

    private func back() {
        if model.saving { return }
        if model.canLeaveFreely { onClose() } else { model.askDiscard() }
    }

    private var title: String {
        let name = model.className ?? String(localized: "attendance.title")
        return model.editMode ? String(localized: "attendance.titleEdit \(name)") : name
    }

    private var subtitle: String? {
        guard let start = model.startsAt else { return nil }
        let time = endsAt.map { formatTimeRange(start, $0, timeZone) } ?? formatTime(start, timeZone)
        return "\(formatShortDay(start, timeZone)) · \(time)"
    }

    private var list: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                Group {
                    if planLocked {
                        // Lớp chỉ đọc vì vượt gói: lô (nếu có) vẫn nằm trong outbox, gửi khi nâng cấp hoặc khi bấm "Gửi lại".
                        let kept = model.failedCode == readOnlyPlanLimit
                        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                            DhInfoBanner(
                                title: "attendance.readonlyPlan.title",
                                description: String(localized: kept ? "attendance.readonlyPlan.kept" : "attendance.readonlyPlan.body"),
                                actionTitle: "plan.open",
                                onAction: onOpenPlan,
                                warning: true,
                                actionDescription: String(localized: "plan.openDescription")
                            )
                            if kept {
                                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                                    DhSecondaryButton(title: "attendance.resend", fullWidth: false, small: true) { Task { await model.resend() } }
                                    DhSecondaryButton(title: "attendance.discardKept", fullWidth: false, small: true) { confirmDiscardKept = true }
                                }
                                .disabled(model.saving)
                            }
                        }
                        .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                    }
                    if let ro = model.readOnly, ro != .planLimit {
                        switch ro {
                        case .cancelled: note("attendance.readonly.cancelled")
                        case .notYet: note("attendance.readonly.notYet")
                        default: note("attendance.readonly.expired")
                        }
                    }
                    if let code = model.failedCode, !planLocked {
                        DhInfoBanner(
                            title: "attendance.syncFailed.title", description: errorText(code),
                            actionTitle: "attendance.resend", onAction: { Task { await model.resend() } }
                        )
                        .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                    }
                    if model.editMode && model.readOnly == nil {
                        DhInfoBanner(
                            title: editBannerTitle,
                            description: String(localized: "attendance.editBanner.body")
                        )
                        .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                    }
                    if model.readOnly == nil && !model.editMode { note("attendance.hint") }
                }
                Section {
                    Text("attendance.legend")
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.onSurfaceVariant)
                        .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                    ForEach(model.rows, id: \.studentId) { row in
                        StudentRow(
                            row: row, expanded: model.expandedId == row.studentId, enabled: model.readOnly == nil,
                            onToggle: { model.toggle(row.studentId) },
                            onSelect: { model.select(row.studentId, $0) },
                            onNote: { model.editNote(row.studentId, $0) }
                        )
                    }
                } header: {
                    counters
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private func note(_ key: LocalizedStringKey) -> some View {
        Text(key)
            .dhText(TeachHubTokens.Typo.body)
            .foregroundStyle(colors.onSurfaceVariant)
            .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
    }

    /// Hàng bộ đếm dính trên khi cuộn (spec T04 mục 8).
    private var counters: some View {
        let c = model.counts
        return HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            DhChip(text: String(localized: "attendance.count.present \(c.present)"), style: .success)
            DhChip(text: String(localized: "attendance.count.absent \(c.absent)"), style: .danger)
            DhChip(text: String(localized: "attendance.count.late \(c.late)"), style: .warning)
            Spacer(minLength: 0)
        }
        .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.scaffoldBackground)
    }

    private var editBannerTitle: LocalizedStringKey {
        guard let at = model.lastEditedAt else { return "attendance.editBanner.none" }
        if let by = model.lastEditedBy { return "attendance.editBanner.titleBy \(by) \(stamp(at))" }
        return "attendance.editBanner.title \(stamp(at))"
    }

    private func stamp(_ date: Date) -> String {
        let d = dayString(date, timeZone).split(separator: "-")
        return "\(formatTime(date, timeZone)) \(d[2])/\(d[1])"
    }

    private var planLocked: Bool { model.readOnly == .planLimit || model.failedCode == readOnlyPlanLimit }

    private func errorText(_ code: String?) -> String {
        switch code {
        case readOnlyPlanLimit: String(localized: "attendance.error.readonly")
        case "ATTENDANCE_EDIT_WINDOW_CLOSED": String(localized: "attendance.error.windowClosed")
        case "SESSION_CANCELLED": String(localized: "attendance.error.cancelled")
        case "NOT_FOUND": String(localized: "attendance.error.notFound")
        case "CORRUPT": String(localized: "attendance.error.corrupt")
        case AttendanceLocalError.ownerMissing: String(localized: "attendance.error.owner")
        case AttendanceLocalError.discardFailed: String(localized: "attendance.error.discard")
        case AttendanceLocalError.undoSent: String(localized: "attendance.undo.tooLate")
        default: String(localized: "attendance.error.generic")
        }
    }

    private func errorBar(_ error: SaveError) -> some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            Text(errorText(error.code))
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(colors.onErrorContainer)
                .frame(maxWidth: .infinity, alignment: .leading)
            if error.retry {
                DhSecondaryButton(title: "today.retry", fullWidth: false, small: true) { Task { await model.save() } }
            }
        }
        .padding(TeachHubTokens.Dimens.spacingContent)
        .background(colors.errorContainer)
    }

    /// Bottom Action Bar (Figma C13): nút Primary; chế độ sửa disabled tới khi có thay đổi.
    private var actionBar: some View {
        let text: LocalizedStringKey = switch model.label {
        case .save: "attendance.save"
        case .notify(let n): "attendance.saveNotify \(n)"
        case .saveChanges: "attendance.saveChanges"
        case .saveLocal: "attendance.saveLocal"
        }
        return DhBottomActionBar {
            DhPrimaryButton(title: text, loadingTitle: "attendance.saving", isLoading: model.saving) {
                Task { await model.save() }
            }
            .disabled(!model.canSave)
        }
    }
}

struct StudentRow: View {
    let row: AttRow
    let expanded: Bool
    let enabled: Bool
    let onToggle: () -> Void
    let onSelect: (AttStatus) -> Void
    let onNote: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhExpandableRow(expanded: expanded, highlighted: row.changed, onTap: enabled ? onToggle : nil) {
            DhAvatar(name: row.name)
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: row.name)
                    .dhText(expanded ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body)
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(1)
                // Dòng riêng, không giới hạn số dòng: lý do phải đọc được trọn.
                if let reported {
                    Text(reported).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let sub = subtitle {
                    Text(sub).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            chip
        } expandedContent: {
            DhSegmented(
                options: AttStatus.allCases.map(\.title),
                selectedIndex: AttStatus.allCases.firstIndex(of: row.status) ?? 0,
                onSelect: { onSelect(AttStatus.allCases[$0]) }
            )
            let note = row.note ?? ""
            DhTextField(
                label: "attendance.note.label",
                text: Binding(get: { note }, set: { onNote($0) }),
                helper: "attendance.note.count \(note.count) \(noteMax)",
                identifier: "attendance.note",
                maxLines: 4
            )
            .textInputAutocapitalization(.sentences)
        }
        .accessibilityElement(children: .contain)
    }

    /// Ghi chú hiện một dòng dưới tên khi hàng thu (Figma A28); hàng mở đã có ô ghi chú.
    private var subtitle: String? {
        let changed = row.changed && !row.parentReported ? String(localized: "attendance.row.changed") : nil
        let parts = [changed, expanded ? nil : cleanNote(row.note)].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var reported: String? {
        guard row.parentReported else { return nil }
        let base = String(localized: "attendance.row.parentReported")
        let reason: String? = switch row.parentReason.flatMap(ParentReason.init(rawValue:)) {
        case .sick: String(localized: "attendance.reason.sick")
        case .family: String(localized: "attendance.reason.family")
        case .other: String(localized: "attendance.reason.other")
        case nil: nil
        }
        return reason.map { "\(base) · \($0)" } ?? base
    }

    private var chip: DhChip {
        let style: DhChipStyle = switch row.status {
        case .present: .success
        case .late: .warning
        case .excused: .warningFilled
        case .unexcused: .dangerFilled
        }
        return DhChip(text: row.status.title, style: style)
    }
}

extension AttStatus {
    /// Nhãn hiển thị (Có mặt · Muộn · Vắng CP · Vắng KP).
    var title: String {
        switch self {
        case .present: String(localized: "attendance.status.present")
        case .late: String(localized: "attendance.status.late")
        case .excused: String(localized: "attendance.status.excused")
        case .unexcused: String(localized: "attendance.status.unexcused")
        }
    }
}

/// Bật/tắt cử chỉ vuốt cạnh trái để quay lại của UINavigationController theo `allowed`: ẩn nav bar thì SwiftUI tắt cử
/// chỉ này; ở đây bật lại khi không có gì để mất (không dirty, không đang lưu) và chặn khi có.
private struct SwipeBackGate: UIViewControllerRepresentable {
    let allowed: Bool

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var allowed = true
        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool { allowed }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Probe: UIViewController {
        var coordinator: Coordinator?
        private weak var previousDelegate: (any UIGestureRecognizerDelegate)?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard let gesture = navigationController?.interactivePopGestureRecognizer, let coordinator else { return }
            previousDelegate = gesture.delegate
            gesture.delegate = coordinator
            gesture.isEnabled = true
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            navigationController?.interactivePopGestureRecognizer?.delegate = previousDelegate
        }
    }

    func makeUIViewController(context: Context) -> Probe {
        let probe = Probe()
        probe.coordinator = context.coordinator
        context.coordinator.allowed = allowed
        return probe
    }

    func updateUIViewController(_ controller: Probe, context: Context) { context.coordinator.allowed = allowed }
}
