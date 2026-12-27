import SwiftUI

/// Màn đẩy [T07f]. `profile` vừa tải ngay trước khi mở form (A2).
struct StudentEditRoute: Identifiable, Hashable {
    let id = UUID()
    let profile: StudentProfileDTO

    static func == (a: Self, b: Self) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// Giữ `StudentEditModel` suốt đời của màn.
struct StudentEditHost: View {
    let app: AppModel
    let onClose: () -> Void
    let onDone: (EditResult) -> Void
    let onMessage: (String) -> Void
    @State private var model: StudentEditModel
    @State private var online: Bool

    init(app: AppModel, route: StudentEditRoute, onClose: @escaping () -> Void, onDone: @escaping (EditResult) -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        self.onClose = onClose
        self.onDone = onDone
        self.onMessage = onMessage
        _model = State(initialValue: StudentEditModel(source: ClassesAPI(api: app.api), profile: route.profile))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        StudentEditView(model: model, online: online, onClose: onClose, onDone: onDone, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
    }
}

/// [T07f] Sửa hồ sơ học sinh và phụ huynh (Figma V06–V08, V25). Chỉ gửi khi bấm Lưu. Cùng màn với `StudentEditScreen` bên Android.
struct StudentEditView: View {
    let model: StudentEditModel
    let online: Bool
    /// Bỏ form, chưa gửi gì.
    let onClose: () -> Void
    /// Đã gửi: T07 phải tải lại.
    let onDone: (EditResult) -> Void
    let onMessage: (String) -> Void

    @State private var confirmDiscard = false
    @State private var leavingUnsure = false
    @FocusState private var focus: EditField?

    private var changed: Bool { model.dirty || model.unsure }

    /// Đang lưu thì chưa cho rời màn.
    private func close() {
        if model.locked { return }
        focus = nil
        if model.unsure { leavingUnsure = true } else if model.dirty { confirmDiscard = true } else { onClose() }
    }

    private func save() {
        // Hạ bàn phím để thấy banner trên nút Lưu; có ô sai thì con trỏ về đúng ô đó.
        focus = nil
        Task { await model.save() }
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "studentEdit.title", onBack: close, backIcon: "ic_close", backLabel: "classForm.close", leading: { EmptyView() }, trailing: { EmptyView() })
            if !online { DhOfflineBanner(title: "today.offline.title", description: "studentEdit.offline") }
            form
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, onDiscard: onClose)
        .overlay { dialog }
        .reportUnsaved(changed, saving: model.saving, model.unsure ? .sent : .form)
        .onChange(of: model.result) { _, r in if let r { onDone(r) } }
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
    }

    @ViewBuilder private var dialog: some View {
        if leavingUnsure {
            TextDialog(
                title: String(localized: "studentEdit.leaveTitle"), text: String(localized: "studentEdit.leaveBody"),
                stay: "studentEdit.leaveStay", onStay: { leavingUnsure = false }, confirm: "studentEdit.leaveConfirm", onConfirm: { onDone(.unknown) }
            )
        } else if model.confirming {
            removeDialog
        }
    }

    /// Hỏi trước khi gỡ người đã kích hoạt (V08): họ mất quyền xem ngay khi lưu.
    private var removeDialog: some View {
        let names = removedActivated(model.edit).map { $0.original?.fullName ?? "" }
        let who = names.count > 1 ? String(localized: "names.and \(names[0]) \(names[1])") : names.first ?? ""
        let student = model.base.fullName
        let body = String(localized: "studentEdit.removeBody \(who) \(student)")
        return TextDialog(
            title: names.count > 1 ? String(localized: "studentEdit.removeTitleTwo") : String(localized: "studentEdit.removeTitle \(who)"),
            text: keepsActivated(model.edit) ? body : body + " " + String(localized: "studentEdit.removeLast \(student)"),
            stay: "studentEdit.removeBack", onStay: model.dismissConfirm,
            confirm: "studentEdit.removeConfirm", onConfirm: { Task { await model.confirmRemove() } }
        )
    }

    private var form: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    StudentFields(model: model, focus: $focus)
                    GuardianFields(model: model, focus: $focus)
                    // Bàn phím đang mở: nhường chỗ cho ô nhập.
                    if focus != nil { problem }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: model.focus) { _, field in
                guard let field else { return }
                withAnimation { proxy.scrollTo(field, anchor: .center) }
                focus = field
                model.focus = nil
            }
            .safeAreaInset(edge: .bottom) {
                DhBottomActionBar {
                    VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                        if focus == nil { problem }
                        DhPrimaryButton(title: "studentEdit.save", loadingTitle: "onboarding.saving", isLoading: model.saving, identifier: "studentEdit.save", action: save)
                            .disabled(!model.canSave || !online)
                    }
                }
            }
        }
    }

    @ViewBuilder private var problem: some View {
        switch model.problem {
        case nil: EmptyView()
        case .guardiansStale:
            banner(
                String(localized: "studentEdit.conflictTitle \(model.base.fullName)"), String(localized: "studentEdit.conflictBody"),
                action: "studentDunning.reload"
            )
        case .unsure: banner(String(localized: "studentEdit.unsure"))
        case .rateLimited: banner(String(localized: "invite.rateLimited"))
        case .generic: banner(String(localized: "onboarding.errorGeneric"))
        }
    }

    private func banner(_ title: String, _ body: String? = nil, action: LocalizedStringKey? = nil) -> some View {
        DhInfoBanner(
            title: "\(title)", description: body, actionTitle: action, onAction: { Task { await model.reloadGuardians() } }, warning: true,
            actionEnabled: !model.locked
        )
        .announced([title, body].compactMap { $0 }.joined(separator: ". "))
        .id(title)
    }
}

/// Hộp thoại chỉ có chữ và hai nút.
struct TextDialog: View {
    let title: String
    let text: String
    let stay: LocalizedStringKey
    let onStay: () -> Void
    let confirm: LocalizedStringKey
    let onConfirm: () -> Void

    var body: some View {
        DhDialog(onDismiss: onStay, buttons: {
            DhDialogButtons(dismissTitle: stay, onDismiss: onStay, confirmTitle: confirm, onConfirm: onConfirm, dismissIdentifier: "dialog.stay",
                            confirmIdentifier: "dialog.confirm")
        }) {
            DialogTitle(text: "\(title)")
            DialogText(text: text)
        }
    }
}

/// Câu lỗi của ô: lỗi app tự thấy, hoặc server báo 422.
@MainActor
private func errorText(_ model: StudentEditModel, _ field: EditField) -> String? {
    let server = model.serverErrors[field]
    guard server != nil || model.errors.contains(field) else { return nil }
    return switch field.name {
    case "fullName": field.guardian == nil ? String(localized: "studentEdit.errorName") : String(localized: "studentEdit.errorGuardian")
    case "phone": String(localized: "studentEdit.errorPhone")
    case "email": String(localized: "studentEdit.errorEmail")
    default: server
    }
}

private struct EditText: View {
    let model: StudentEditModel
    let field: EditField
    let label: LocalizedStringKey
    let value: String
    let max: Int
    var focus: FocusState<EditField?>.Binding
    var required = false
    var prompt: LocalizedStringResource?
    var helper: LocalizedStringKey?
    var maxLines = 1
    var keyboard = UIKeyboardType.default
    var capitalization = TextInputAutocapitalization.sentences
    let onChange: (String) -> Void

    /// Chữ đang hiện: gõ quá trần thì cắt ngay trên ô, không để ô hiện nhiều hơn phần sẽ gửi.
    @State private var typed = ""

    var body: some View {
        let problem = errorText(model, field)
        FormField(label: label, required: required, errorText: problem, helper: helper) {
            DhTextField(label: nil, text: $typed, prompt: prompt, identifier: identifier, invalid: problem != nil, maxLines: maxLines)
                .keyboardType(keyboard)
                .textInputAutocapitalization(capitalization)
                .autocorrectionDisabled(keyboard != .default)
                .focused(focus, equals: field)
                .accessibilityLabel(Text(label))
                .accessibilityHint(Text(verbatim: problem ?? ""))
        }
        .disabled(model.locked)
        .id(field)
        .onAppear { typed = value }
        .onChange(of: value) { _, v in if v != typed { typed = v } }
        .onChange(of: typed) { _, v in
            let cut = String(v.prefix(max))
            if cut != v { typed = cut }
            if cut != value { onChange(cut) }
        }
    }

    private var identifier: String { "studentEdit.\(field.name)" + (field.guardian.map { ".\($0)" } ?? "") }
}

/// Hai ô cạnh nhau; chữ lớn thì xếp dọc (V25).
private struct FieldPair<First: View, Second: View>: View {
    @ViewBuilder let first: () -> First
    @ViewBuilder let second: () -> Second

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let layout = typeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent))
            : AnyLayout(HStackLayout(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent))
        layout {
            first()
            second()
        }
    }
}

private struct StudentFields: View {
    let model: StudentEditModel
    var focus: FocusState<EditField?>.Binding

    @Environment(\.tenantTimeZone) private var zone

    var body: some View {
        let e = model.edit
        // Nhãn có sẵn dấu *.
        text("fullName", "onboarding.studentName", e.fullName, nameMax, capitalization: .words) { $0.fullName = $1 }
        FieldPair {
            dob(e.dob)
        } second: {
            text("schoolClass", "studentEdit.schoolClass", e.schoolClass, schoolClassMax) { $0.schoolClass = $1 }
        }
        text("school", "studentEdit.school", e.school, schoolMax) { $0.school = $1 }
        text("note", "studentEdit.note", e.note, studentNoteMax, helper: "studentEdit.noteCount \(String(e.note.count)) \(String(studentNoteMax))", maxLines: 5) { $0.note = $1 }
    }

    private func text(_ name: String, _ label: LocalizedStringKey, _ value: String, _ max: Int, helper: LocalizedStringKey? = nil, maxLines: Int = 1,
                      capitalization: TextInputAutocapitalization = .sentences, _ set: @escaping (inout StudentEdit, String) -> Void) -> some View {
        let field = EditField(name)
        return EditText(model: model, field: field, label: label, value: value, max: max, focus: focus, helper: helper, maxLines: maxLines,
                        capitalization: capitalization) { v in
            model.update(field) { set(&$0, v) }
        }
    }

    private func dob(_ value: String) -> some View {
        let field = EditField("dob")
        let problem = errorText(model, field)
        let today = calendarToday(in: zone)
        func set(_ v: String) { model.update(field) { $0.dob = v } }
        return FormField(label: "studentEdit.dob", errorText: problem) {
            DateSelect(
                date: parseIsoDate(value), invalid: problem != nil, maxDate: today, fallback: today, onClear: value.isEmpty ? nil : { set("") },
                clearTitle: "studentEdit.dobClear", placeholder: "studentEdit.dobHint", onPick: { set(isoDate($0)) }
            )
            .accessibilityElement(children: .combine)
            .accessibilityLabel(Text("studentEdit.dob"))
            .accessibilityValue(value.isEmpty ? Text("studentEdit.dobHint") : Text(verbatim: formatDay(value)))
            .accessibilityHint(Text(verbatim: problem ?? ""))
            .accessibilityIdentifier("studentEdit.dob")
        }
        .disabled(model.locked)
        .id(field)
    }
}

private struct GuardianFields: View {
    let model: StudentEditModel
    var focus: FocusState<EditField?>.Binding

    var body: some View {
        let kept = model.edit.kept.count
        SectionLabel(key: "studentEdit.guardians \(kept) \(maxGuardians)")
        if model.edit.guardians.isEmpty { DebtCaption(text: String(localized: "studentProfile.noGuardian")) }
        ForEach(Array(model.edit.guardians.enumerated()), id: \.element.key) { i, g in
            if g.removed {
                RemovedCard(guardian: g, full: kept >= maxGuardians, model: model)
            } else {
                GuardianCard(guardian: g, index: i, model: model, focus: focus)
            }
        }
        if kept < maxGuardians {
            DhTextButton(title: "studentEdit.add", action: model.addGuardian).disabled(model.locked).accessibilityIdentifier("studentEdit.add")
        }
    }
}

private func shownName(_ g: GuardianEdit) -> String { g.fullName.isBlank ? g.original?.fullName ?? "" : g.fullName }

private struct RemovedCard: View {
    let guardian: GuardianEdit
    let full: Bool
    let model: StudentEditModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        let name = shownName(guardian)
        DhCard {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: name).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    DebtCaption(text: guardian.original?.inviteStatus == "invited"
                        ? String(localized: "studentEdit.removedInvited") : String(localized: "studentEdit.removed"))
                    if full { DebtCaption(text: String(localized: "studentEdit.full")) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                DhTextButton(title: "studentEdit.undo") { model.undoRemove(guardian.key) }
                    .disabled(full || model.locked)
                    .accessibilityLabel(Text("studentEdit.undoA11y \(name)"))
                    .accessibilityIdentifier("studentEdit.undo.\(guardian.key)")
            }
        }
    }
}

private struct GuardianCard: View {
    let guardian: GuardianEdit
    let index: Int
    let model: StudentEditModel
    var focus: FocusState<EditField?>.Binding

    @Environment(\.dhColors) private var colors

    var body: some View {
        let g = guardian
        DhCard {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                Text(g.original == nil ? LocalizedStringKey("studentEdit.guardianNew") : "studentEdit.guardianN \(index + 1)")
                    .dhText(TeachHubTokens.Typo.bodyBold)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let old = g.original { inviteChip(old, now: .now) }
            }
            text("fullName", "studentEdit.guardianName", g.fullName, nameMax, required: true, capitalization: .words) { $0.fullName = $1 }
            FieldPair {
                relation
            } second: {
                text("phone", "studentEdit.phone", g.phone, phoneMax, prompt: "studentEdit.optional", keyboard: .phonePad) { $0.phone = $1 }
            }
            if losesInvite(g) { contactWarning }
            text("email", "studentEdit.email", g.email, emailMax, prompt: "studentEdit.optional", keyboard: .emailAddress, capitalization: .never) { $0.email = $1 }
            if let old = g.original {
                DhTextButton(title: "studentEdit.remove") { model.removeGuardian(g.key) }
                    .disabled(model.locked)
                    .accessibilityLabel(Text("studentEdit.removeA11y \(old.fullName)"))
                    .accessibilityIdentifier("studentEdit.remove.\(g.key)")
            } else {
                DhTextButton(title: "studentEdit.drop") { model.removeGuardian(g.key) }
                    .disabled(model.locked)
                    .accessibilityIdentifier("studentEdit.remove.\(g.key)")
            }
        }
    }

    private var contactWarning: some View {
        let name = shownName(guardian)
        let title = String(localized: "studentEdit.contactTitle")
        let body = switch (phoneChanged(guardian), emailChanged(guardian)) {
        case (true, true): String(localized: "studentEdit.contactBoth \(name)")
        case (true, _): String(localized: "studentEdit.contactPhone \(name)")
        default: String(localized: "studentEdit.contactEmail \(name)")
        }
        return DhInfoBanner(title: "\(title)", description: body, warning: true).announced("\(title). \(body)")
    }

    private func text(_ name: String, _ label: LocalizedStringKey, _ value: String, _ max: Int, required: Bool = false, prompt: LocalizedStringResource? = nil,
                      keyboard: UIKeyboardType = .default, capitalization: TextInputAutocapitalization = .sentences,
                      _ set: @escaping (inout GuardianEdit, String) -> Void) -> some View {
        let key = guardian.key
        return EditText(model: model, field: EditField(name, key), label: label, value: value, max: max, focus: focus, required: required, prompt: prompt,
                        keyboard: keyboard, capitalization: capitalization) { v in
            model.updateGuardian(key, name) { set(&$0, v) }
        }
    }

    private var relation: some View {
        let options = ["father", "mother", "guardian"]
        let field = EditField("relation", guardian.key)
        let problem = errorText(model, field)
        let value = guardianRelationText(guardian.relation)
        return FormField(label: "studentEdit.relation", errorText: problem) {
            MenuSelect(value: value, invalid: problem != nil, options: options.map(guardianRelationText)) { i in
                model.updateGuardian(guardian.key, "relation") { $0.relation = options[i] }
            }
            .accessibilityLabel(Text("studentEdit.relation"))
            .accessibilityValue(Text(verbatim: value))
            .accessibilityIdentifier("studentEdit.relation.\(guardian.key)")
        }
        .disabled(model.locked)
        .id(field)
    }
}
