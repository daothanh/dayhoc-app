import SwiftUI

/// Màn đẩy [T20a] đang mở: `item` `nil` là thêm. `kept` = form mở lại sau khi app bị dừng.
struct GradeItemRoute: Identifiable, Hashable {
    let id = UUID()
    var item: GradeItemDTO?
    var kept: KeptGradeItem?
}

/// Giữ `GradeItemModel` suốt đời của màn.
struct GradeItemHost: View {
    let app: AppModel
    let onClose: () -> Void
    /// `nil` = đầu điểm đã bị xóa ở máy khác. Kèm bản vừa lưu.
    let onDone: (GradeFormDone?, GradeItemDTO?) -> Void

    @State private var model: GradeItemModel
    @State private var online: Bool

    init(app: AppModel, classId: String, className: String, route: GradeItemRoute, onClose: @escaping () -> Void, onDone: @escaping (GradeFormDone?, GradeItemDTO?) -> Void) {
        self.app = app
        self.onClose = onClose
        self.onDone = onDone
        let store = app.gradeDrafts
        _model = State(initialValue: GradeItemModel(
            source: GradesAPI(api: app.api), classId: classId, className: route.kept?.className ?? className, item: route.item,
            today: dayString(.now, app.today.timeZone), kept: route.kept
        ) { await store.keep($0) })
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        GradeItemView(model: model, online: online, onClose: onClose, onDone: onDone)
            .trackOnline(app.connectivity, $online)
    }
}

/// [T20a] Thêm, sửa, xóa đầu điểm (Figma G05–G07).
private struct GradeItemView: View {
    let model: GradeItemModel
    let online: Bool
    let onClose: () -> Void
    let onDone: (GradeFormDone?, GradeItemDTO?) -> Void

    @State private var confirmDiscard = false
    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    private static let problems = "problems"

    private func close() {
        if model.locked { return }
        if model.unsaved { confirmDiscard = true } else { leave() }
    }

    private func leave() {
        model.leave()
        onClose()
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.base == nil ? String(localized: "gradeForm.addTitle \(model.className)") : String(localized: "gradeForm.editTitle"),
                onBack: close, backIcon: "ic_close", backLabel: "classForm.close", leading: { EmptyView() }, trailing: { EmptyView() }
            )
            form
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, prompt: model.unsure ? .sent : .form, onDiscard: leave)
        .reportUnsaved(model.unsaved, saving: model.sending != nil, model.unsure ? .sent : .form)
        .onChange(of: model.done) { _, done in if let done { onDone(done, model.base) } }
        .overlay { dialog }
    }

    private var form: some View {
        // Chữ lớn: dòng báo nằm trong phần cuộn, kẻo cùng thanh nút che hết form.
        let inside = typeSize >= .xxxLarge
        let problems = GradeProblems(model: model, online: online)
        return ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if inside { problems.id(Self.problems) }
                    GradeFieldsForm(model: model).disabled(model.locked)
                    if let base = model.base {
                        SectionTitle(key: "classForm.sectionDanger")
                        deleteRow(base)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: inside && problems.shown) { _, shown in if shown { withAnimation { proxy.scrollTo(Self.problems, anchor: .top) } } }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 0) {
                    if !inside, problems.shown {
                        problems
                            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                            .padding(.vertical, TeachHubTokens.Dimens.spacingContent)
                            .background(colors.scaffoldBackground)
                    }
                    DhBottomActionBar { saveButton(proxy) }
                }
            }
        }
    }

    private func saveButton(_ proxy: ScrollViewProxy) -> some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
            if !online {
                let text = String(localized: "settings.offlineBody")
                Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    .multilineTextAlignment(.center)
                    .announced(text)
            }
            DhPrimaryButton(title: saveTitle, loadingTitle: "onboarding.saving", isLoading: model.sending == .save, identifier: "gradeForm.save") {
                Task {
                    if await !model.save(), let first = firstGradeError(model.fields) { withAnimation { proxy.scrollTo(first, anchor: .top) } }
                }
            }
            .disabled(!model.canSave || !online)
        }
    }

    private var saveTitle: LocalizedStringKey {
        if model.saveUnsure { return "retry" }
        return switch model.problem {
        case .network, .later, .partly: "retry"
        default: model.base == nil ? "gradeForm.create" : "classForm.save"
        }
    }

    private func deleteRow(_ base: GradeItemDTO) -> some View {
        let deleting = model.sending == .delete
        let canDelete = online && !model.locked && !model.closed
        return DhListGroup {
            DhListRow(title: "gradeForm.delete", subtitle: gradedNow(base), onTap: model.askDelete) {
                if deleting { ProgressView() } else if canDelete { DhChevron() }
            }
            .disabled(!canDelete)
            .opacity(canDelete || deleting ? 1 : 0.38)
            .accessibilityIdentifier("gradeForm.delete")
        }
    }

    @ViewBuilder
    private var dialog: some View {
        if model.gone {
            DhDialog(onDismiss: { gone() }, buttons: { DhPrimaryButton(title: "gradeForm.gone.back", identifier: "gradeForm.gone.back", action: gone) }) {
                DialogTitle(text: "gradeForm.gone.title")
                if model.dirty { DialogText(text: String(localized: "gradeForm.gone.body")) }
            }
        } else if model.confirmDelete, let base = model.base {
            TextDialog(
                title: String(localized: "gradeForm.delete.title \(base.name)"), text: deleteBody(base),
                stay: "gradeForm.delete.keep", onStay: model.keepItem, confirm: "gradeForm.delete", onConfirm: { Task { await model.delete() } }
            )
        }
    }

    private func gone() {
        model.leave()
        onDone(nil, nil)
    }
}

/// Kết quả lần lưu, lần xóa gần nhất (Figma G12).
private struct GradeProblems: View {
    let model: GradeItemModel
    let online: Bool

    var shown: Bool { model.sending == nil && (save != nil || delete != nil) }

    private var delete: (title: LocalizedStringResource, body: LocalizedStringResource)? {
        if model.deleteUnsure { return ("gradeForm.deleteUnsure.title", "gradeForm.deleteUnsure.body") }
        guard let problem = model.deleteProblem else { return nil }
        let body: LocalizedStringResource = switch problem {
        case .network: "gradeForm.notDeleted.network"
        case .readOnly: "gradeForm.readOnly"
        case .archived: "gradeForm.archived"
        default: "gradeForm.notDeleted.later"
        }
        return ("gradeForm.notDeleted.title", body)
    }

    private var save: (title: LocalizedStringResource, body: LocalizedStringResource)? {
        if model.saveUnsure { return ("gradeForm.unsure.title", "gradeForm.unsure.body") }
        // Lý do lớp chỉ xem đã nêu ở lần xóa.
        guard let problem = model.problem, !(model.closed && delete != nil) else { return nil }
        return switch problem {
        case .scaleKept: ("gradeForm.scaleKept.title", "gradeForm.scaleKept.body")
        case .network: ("gradeForm.notSaved.title", "gradeForm.notSaved.network")
        case .later: ("gradeForm.notSaved.title", "gradeForm.notSaved.later")
        case .partly: ("gradeForm.notSaved.title", "gradeForm.notSaved.partly")
        case .readOnly: ("gradeForm.notSaved.title", "gradeForm.readOnly")
        case .archived: ("gradeForm.notSaved.title", "gradeForm.archived")
        }
    }

    var body: some View {
        if shown {
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                if let save { banner(save) }
                if let delete { banner(delete, retry: !model.closed || model.deleteUnsure) }
            }
        }
    }

    private func banner(_ text: (title: LocalizedStringResource, body: LocalizedStringResource), retry: Bool = false) -> some View {
        let (title, body) = (String(localized: text.title), String(localized: text.body))
        return DhInfoBanner(
            title: "\(title)", description: body, actionTitle: retry ? "retry" : nil, onAction: { Task { await model.delete() } }, warning: true, actionEnabled: online
        )
        .announced("\(title). \(body)")
        // Chữ đổi thì đọc lại.
        .id(title + body)
    }
}

private struct GradeFieldsForm: View {
    let model: GradeItemModel

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let f = model.fields
        let scaleLocked = model.base?.scaleLocked == true
        FormField(label: "gradeForm.name", required: true, errorText: error(.name)) {
            DhTextField(
                label: nil, text: Binding(get: { model.fields.name }, set: { v in model.update { $0.name = v } }), prompt: "gradeForm.name.hint",
                identifier: "gradeForm.name", invalid: model.errors[.name] != nil, spokenLabel: "gradeForm.name"
            )
            .textInputAutocapitalization(.sentences)
            .accessibilityHint(Text(verbatim: error(.name) ?? ""))
        }
        .id(GradeField.name)
        FormField(label: "gradeForm.kind", required: true) {
            DhSegmented(options: gradeKinds.map { String(localized: $0.title) }, selectedIndex: gradeKinds.firstIndex { $0.kind == f.kind } ?? -1) { i in
                model.update { $0.kind = gradeKinds[i].kind }
            }
        }
        FormField(label: "gradeForm.date", required: true) {
            DateSelect(date: parseIsoDate(f.date), fallback: .now) { picked in model.update { $0.date = isoDate(picked) } }
                .accessibilityLabel(Text("gradeForm.date"))
                .accessibilityValue(Text(verbatim: gradeDay(f.date)))
                .accessibilityIdentifier("gradeForm.date")
        }
        let layout = typeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent))
            : AnyLayout(HStackLayout(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent))
        layout {
            FormField(
                label: "gradeForm.scale", required: true, errorText: error(.scale),
                helper: scaleLocked ? "gradeForm.scaleLocked" : "gradeForm.max \(gradeScaleMax)", enabled: !scaleLocked
            ) {
                CleanedInput(label: "gradeForm.scale", value: f.scale, error: error(.scale), identifier: "gradeForm.scale", clean: decimalInput) { v in model.update { $0.scale = v } }
                    .keyboardType(.decimalPad)
                    .disabled(scaleLocked)
            }
            .id(GradeField.scale)
            FormField(label: "gradeForm.weight", required: true, errorText: error(.weight), helper: "gradeForm.max \(gradeWeightMax)") {
                CleanedInput(label: "gradeForm.weight", value: f.weight, error: error(.weight), identifier: "gradeForm.weight", clean: decimalInput) { v in model.update { $0.weight = v } }
                    .keyboardType(.decimalPad)
            }
            .id(GradeField.weight)
        }
        if scaleLocked { Text("gradeForm.scaleNote").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant) }
    }

    private func error(_ field: GradeField) -> String? {
        switch model.errors[field] {
        case nil: nil
        case .nameEmpty: String(localized: "gradeForm.error.name")
        case .nameLong: String(localized: "gradeForm.error.nameLong")
        case .decimals: String(localized: "gradeForm.error.decimals")
        case .range: String(localized: "gradeForm.error.range \(field == .scale ? gradeScaleMax : gradeWeightMax)")
        }
    }
}

/// Ô nhập có lọc chữ. `onChange` luôn nhận chữ đã lọc (`clean`), còn chữ trong ô thì để tới lúc rời ô mới viết lại:
/// viết lại lúc đang gõ có thể nuốt phím kế tiếp hoặc phá bộ gõ tiếng Việt. `rewrites`: chữ có phần phải bỏ ngay.
struct CleanedInput: View {
    let label: LocalizedStringKey
    let value: String
    let error: String?
    let identifier: String
    var prompt: LocalizedStringResource?
    var maxLines = 1
    let clean: (String) -> String
    var rewrites: (String) -> Bool = dropsDecimalInput
    let onChange: (String) -> Void

    @State private var text = ""
    @FocusState private var focused: Bool
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        DhTextField(label: nil, text: $text, prompt: prompt, identifier: identifier, invalid: error != nil, maxLines: maxLines, spokenLabel: label)
            .focused($focused)
            .accessibilityHint(Text(verbatim: error ?? ""))
            .onChange(of: value, initial: true) { _, v in if v != clean(text) { text = v } }
            .onChange(of: text) { _, typed in
                // Ô đã khóa để gửi: tự sửa chính tả đến muộn không được làm chữ hiện khác chữ đã gửi.
                guard isEnabled else { return text = value }
                let kept = clean(typed)
                if rewrites(typed) { text = kept }
                if kept != value { onChange(kept) }
            }
            .onChange(of: focused) { _, now in if !now { text = clean(text) } }
            .onChange(of: isEnabled) { text = value }
    }
}
