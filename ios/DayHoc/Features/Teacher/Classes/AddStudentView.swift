import SwiftUI

/// Màn đẩy [T06a] Nhập thủ công đang mở. Mỗi lần mở là một `id` mới (form mới).
struct AddStudentRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
    /// Mở bộ chọn liên hệ ngay khi vào.
    var fromContacts = false
}

/// Một người vừa chọn trong danh bạ; `phones` là số thô, theo thứ tự của máy.
struct PickedContact {
    let name: String
    let phones: [String]
}

private let maxPending = 200

/// Nguồn gốc của một nháp / em trong form: tên và số GỐC (số đã chuẩn hóa), nhận ra người đã chọn dù đã sửa tên.
struct ContactSource: Hashable {
    let name: String
    let phone: String?
}

/// Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2).
struct StudentDraft: Identifiable, Equatable {
    let id: Int
    var name: String
    let source: ContactSource
    /// Liên hệ có mấy số khác nhau; nháp dùng số đầu.
    var phoneCount = 1
    var phone: String? { source.phone }
}

/// [T06a] Nhập thủ công + danh sách nháp từ danh bạ, lưu lần lượt qua `StudentAdder`.
@Observable @MainActor
final class AddStudentModel {
    let adder: StudentAdder
    let gate: PlanGate
    var drafts: [StudentDraft] = [] { didSet { if drafts != oldValue { gate.edited() } } }
    /// Nguồn của em từ danh bạ đang nằm trong form (bị dừng giữa chừng).
    private(set) var formSource: ContactSource?
    /// Nguồn của các em đã thêm xong ở màn này.
    private(set) var addedSources: [ContactSource] = []
    private(set) var savingAll = false
    /// Số lần "Lưu" dừng ở một em: màn cuộn lên ô lỗi.
    private(set) var saveStops = 0
    /// Thông báo một lần (toast) của màn chứa.
    @ObservationIgnored var onMessage: (String) -> Void = { _ in }
    @ObservationIgnored private var nextId = 0

    init(adder: StudentAdder, gate: PlanGate) {
        self.adder = adder
        self.gate = gate
        adder.waitingCount = { [weak self] in self.map { $0.batch == nil ? 0 : $0.drafts.count } ?? 0 }
        adder.resume = { [weak self] again in
            guard let self, let batch else { return await again() }
            await saveRest(guardian: batch, first: again)
        }
        adder.onFormEdited = { [weak self] in self?.formClearedIfNeeded() }
        adder.onAdded = { [weak self] in self?.formStudentAdded() }
    }

    /// Còn em từ danh bạ chưa lưu, kể cả em đang ở form: nút đáy là "Lưu".
    var fromContacts: Bool { !drafts.isEmpty || formSource != nil }

    /// Form còn một em (từ danh bạ hoặc gõ tay).
    var hasFormStudent: Bool {
        formSource != nil || !adder.name.trimmingCharacters(in: .whitespaces).isEmpty || !adder.phone.trimmingCharacters(in: .whitespaces).isEmpty
    }

    /// Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form.
    var pendingCount: Int { drafts.count + (hasFormStudent ? 1 : 0) }

    /// Đủ `maxPending` em chờ lưu thì không gõ thêm em mới.
    var canEditForm: Bool { hasFormStudent || drafts.count < maxPending }

    /// Còn nháp hoặc ô đang có chữ: rời màn phải hỏi (Figma J07).
    var dirty: Bool { pendingCount > 0 }

    /// Số em đã lưu trong lượt "Lưu n học sinh" này.
    var savedCount: Int { adder.added.count - addedBefore }

    @ObservationIgnored private var addedBefore = 0
    /// Tên phụ huynh mặc định của lượt "Lưu n học sinh" chưa xong; `nil` = không có lượt nào.
    @ObservationIgnored private var batch: ((String) -> String)?

    /// Liên hệ vừa chọn thành nháp, nằm trên cùng. Mỗi người một nháp với số đầu tiên; người đã chọn trước đó
    /// (nháp, form hay đã thêm) thì chỉ báo, không thêm bản thứ hai. Số chuẩn hóa về 0xxx, số không đọc được thì bỏ.
    func addDrafts(_ contacts: [PickedContact]) {
        guard canPickMore() else { return }
        if pendingCount == 0 { batch = nil }
        let room = maxPending - pendingCount
        var known = Set(drafts.map(\.source) + addedSources)
        if let formSource { known.insert(formSource) }
        var named = false
        var repeated: [String] = []
        var fresh: [StudentDraft] = []
        var limitReached = false
        for c in contacts {
            let name = String(c.name.trimmingCharacters(in: .whitespaces).prefix(120))
            guard !name.isEmpty else { continue }
            named = true
            var phones: [String] = []
            for p in c.phones.compactMap({ normalizePhone($0) }) where !phones.contains(p) { phones.append(p) }
            let source = ContactSource(name: name, phone: phones.first)
            if !known.insert(source).inserted {
                repeated.append(name)
            } else if fresh.count == room {
                limitReached = true
                break
            } else {
                nextId += 1
                fresh.append(StudentDraft(id: nextId, name: name, source: source, phoneCount: phones.count))
            }
        }
        if !fresh.isEmpty { drafts.insert(contentsOf: fresh, at: 0) }
        if !named {
            onMessage(String(localized: "contacts.readFailed"))
        } else if limitReached {
            onMessage(String(localized: "contacts.pendingLimit"))
        } else if repeated.count == 1 {
            onMessage(String(localized: "contacts.alreadyOne \(repeated[0])"))
        } else if !repeated.isEmpty {
            onMessage(String(localized: "contacts.alreadyMany \(repeated.count)"))
        }
    }

    func canPickMore() -> Bool {
        if pendingCount < maxPending { return true }
        onMessage(String(localized: "contacts.pendingLimit"))
        return false
    }

    func renameDraft(_ id: Int, _ name: String) {
        if let i = drafts.firstIndex(where: { $0.id == id }) { drafts[i].name = String(name.prefix(120)) }
    }

    func removeDraft(_ id: Int) { drafts.removeAll { $0.id == id } }

    /// Lưu lần lượt: em đang trong form trước, rồi từng nháp. Dừng ở em trùng tên, lỗi hoặc sai số (em đó nằm lại
    /// trong form để sửa); bấm "Lưu" lần nữa thì chạy tiếp. `guardian` = "Phụ huynh của <tên>".
    func saveAll(guardian: @escaping (String) -> String) async {
        guard !savingAll, !adder.busy else { return }
        if batch == nil { addedBefore = adder.added.count }
        batch = guardian
        await saveRest(guardian: guardian, first: nil)
    }

    private func saveRest(guardian: @escaping (String) -> String, first: (() async -> Void)?) async {
        savingAll = true
        var again = first
        while true {
            if again == nil, !hasFormStudent {
                guard !drafts.isEmpty else { break }
                let next = drafts.removeFirst()
                adder.name = next.name
                adder.phone = next.source.phone ?? ""
                formSource = next.source
            }
            let before = adder.added.count
            if let pending = again {
                await pending()
                again = nil
            } else {
                await adder.add(guardian: guardian(adder.name.trimmingCharacters(in: .whitespaces)))
            }
            if adder.added.count == before {
                saveStops += 1
                break
            }
        }
        let left = pendingCount > 0
        if !left { batch = nil }
        gate.paused(note: left ? .partly : nil)
        savingAll = false
    }

    /// Em trong form vừa vào lớp, bằng bất cứ nút nào.
    private func formStudentAdded() {
        if let formSource { addedSources.append(formSource) }
        formSource = nil
    }

    /// Form vừa bị xóa sạch: em từ danh bạ đó coi như chưa chọn, chọn lại được.
    private func formClearedIfNeeded() {
        let blank = adder.name.trimmingCharacters(in: .whitespaces).isEmpty && adder.phone.trimmingCharacters(in: .whitespaces).isEmpty
        if formSource != nil, blank { formSource = nil }
    }
}

/// [T06a] Sheet Thêm học sinh: Nhập thủ công · Chọn từ danh bạ · Nhập từ Excel theo mẫu.
struct AddStudentSheet: View {
    let onManual: () -> Void
    let onContacts: () -> Void
    let onExcel: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                Text("classDetail.addStudentTitle").dhText(TeachHubTokens.Typo.h2)
                DhListRow(title: "addStudent.manual", onTap: onManual) { DhChevron() }
                DhListRow(title: "addStudent.contacts", onTap: onContacts) { DhChevron() }
                DhListRow(title: "addStudent.excel", subtitle: String(localized: "addStudent.excelHint"), onTap: onExcel) { DhChevron() }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.vertical, TeachHubTokens.Dimens.spacingSection)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}

/// Giữ `AddStudentModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct AddStudentHost: View {
    let fromContacts: Bool
    let onDone: () -> Void
    @State private var model: AddStudentModel

    init(app: AppModel, route: AddStudentRoute, onDone: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        fromContacts = route.fromContacts
        self.onDone = onDone
        let adder = StudentAdder(api: OnboardingAPI(api: app.api))
        let classId = route.classId
        adder.classId = { classId }
        adder.onMessage = onMessage
        adder.today = { dayString(.now, tenantTimeZone(app.memberships.active)) }
        let gate = PlanGate(client: PlanClient(api: PlanAPI(api: app.api), onPro: app.attendance.resumeReadOnly))
        adder.gate = gate
        let model = AddStudentModel(adder: adder, gate: gate)
        model.onMessage = onMessage
        _model = State(initialValue: model)
    }

    var body: some View {
        AddStudentView(model: model, fromContacts: fromContacts, onDone: onDone)
    }
}

/// [T06a] Nhập thủ công / chọn từ danh bạ: họ tên + SĐT phụ huynh, thêm từng em; liên hệ chọn từ danh bạ thành
/// danh sách nháp sửa được, "Lưu n học sinh" lưu lần lượt. "Xong" về lại T06 (T06 tự tải lại roster khi hiện).
struct AddStudentView: View {
    @Bindable var model: AddStudentModel
    let fromContacts: Bool
    let onDone: () -> Void

    @State private var opened = false
    @State private var confirmDiscard = false
    @State private var keyboardShown = false
    @Environment(\.dhColors) private var colors

    private func close() {
        if model.dirty { confirmDiscard = true } else { onDone() }
    }

    var body: some View {
        let adder = model.adder
        // Đang tạo / ghi danh dở: chưa cho rời màn, kẻo học viên đã tạo mà không vào lớp.
        let locked = adder.busy || adder.enrollFailed || model.savingAll
        VStack(spacing: 0) {
            DhAppBar(
                title: "classDetail.addStudentTitle",
                onBack: { if !locked { close() } },
                leading: { EmptyView() },
                trailing: {
                    if !model.fromContacts {
                        DhTextButton(title: "addStudent.contacts", action: pickContacts)
                            .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                            .disabled(locked)
                            .accessibilityIdentifier("addStudent.contacts")
                    }
                }
            )
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingPage) {
                        StudentEntryFields(adder: adder, note: model.fromContacts ? nil : model.gate.note)
                            .disabled(model.savingAll || adder.enrollFailed || !model.canEditForm)
                        if !model.drafts.isEmpty {
                            Text("addStudent.drafts \(model.drafts.count)")
                                .dhText(TeachHubTokens.Typo.section)
                                .foregroundStyle(colors.onSurfaceVariant)
                                .padding(.top, TeachHubTokens.Dimens.spacingControl)
                                .accessibilityAddTraits(.isHeader)
                            Text("addStudent.draftsHint")
                                .dhText(TeachHubTokens.Typo.caption)
                                .foregroundStyle(colors.onSurfaceVariant)
                            ForEach(model.drafts) { d in
                                DraftRow(draft: d, onRename: { model.renameDraft(d.id, $0) }) { model.removeDraft(d.id) }
                                    .disabled(locked)
                            }
                        }
                        AddedStudents(added: adder.added)
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                    .id("top")
                }
                // Lưu dừng ở một em: em đó nằm trong form ở đầu màn.
                .onChange(of: model.saveStops) { if model.hasFormStudent { withAnimation { proxy.scrollTo("top", anchor: .top) } } }
            }
            .onChange(of: model.drafts.count) { old, new in
                if new > old { AccessibilityNotification.Announcement(String(localized: "addStudent.drafts \(new)")).post() }
            }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboardShown = true }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in keyboardShown = false }
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    if adder.enrollFailed {
                        Notice(message: "onboarding.studentNotEnrolled") { await adder.retryEnroll() }
                    }
                    DhBottomActionBar {
                        if !model.fromContacts {
                            DhPrimaryButton(
                                title: adder.added.isEmpty ? "addStudent.done" : "addStudent.doneCount \(adder.added.count)",
                                identifier: "addStudent.done",
                                action: close
                            )
                            .disabled(locked)
                        } else {
                            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                                // Bàn phím mở thì nhường chỗ cho ô đang gõ.
                                if !keyboardShown {
                                    DhSecondaryButton(title: "addStudent.contactsMore", identifier: "addStudent.contactsMore", action: pickContacts)
                                        .disabled(locked)
                                }
                                PlanNoteLine(
                                    note: model.gate.note,
                                    subject: .student,
                                    button: String(localized: "addStudent.saveAll \(model.pendingCount)"),
                                    savedCount: model.savedCount,
                                    left: model.pendingCount
                                )
                                DhPrimaryButton(
                                    title: model.savingAll ? "onboarding.saving" : model.gate.note == .unsure ? "retry" : "addStudent.saveAll \(model.pendingCount)",
                                    identifier: "addStudent.saveAll"
                                ) {
                                    Task { await model.saveAll { String(localized: "onboarding.guardianDefaultName \($0)") } }
                                }
                                .disabled(locked)
                            }
                        }
                    }
                }
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, prompt: model.gate.lost ? .sent : .form, onDiscard: onDone)
        .reportUnsaved(adder.enrollFailed || model.dirty || model.gate.lost, saving: adder.busy || model.savingAll, model.gate.lost ? .sent : .form)
        .studentDuplicateAlert(adder)
        .studentJoinBlockedAlert(adder)
        .overlay { PlanLimitDialog(gate: model.gate) }
        .onAppear {
            // Chỉ lần vào đầu: quay lại từ nền không mở lại.
            if fromContacts, !opened {
                opened = true
                pickContacts()
            }
        }
    }

    private func pickContacts() {
        guard model.canPickMore() else { return }
        if let contacts = UITestLaunch.contacts {
            model.addDrafts(contacts)
        } else {
            ContactsMultiPicker.shared.present { model.addDrafts($0) }
        }
    }
}

/// Một nháp từ danh bạ: sửa tên tại chỗ, SĐT hiện dưới, × bỏ khỏi danh sách.
private struct DraftRow: View {
    let draft: StudentDraft
    let onRename: (String) -> Void
    let onRemove: () -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        // Chỉ ô tên và × chung hàng (× canh giữa ô); SĐT nằm dưới, không kéo × lệch xuống.
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                DhTextField(label: nil, text: Binding(get: { draft.name }, set: { onRename($0) }), prompt: "onboarding.studentNameHint")
                Button(action: onRemove) {
                    Image(systemName: "xmark")
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(colors.onSurfaceVariant)
                .accessibilityLabel(Text("addStudent.removeDraft \(draft.name)"))
            }
            phoneLine
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(colors.onSurfaceVariant)
                .padding(.leading, TeachHubTokens.Dimens.spacingContent)
        }
    }

    private var phoneLine: Text {
        guard let phone = draft.phone else { return Text("contacts.noPhone") }
        return draft.phoneCount > 1 ? Text("contacts.manyPhones \(draft.phoneCount) \(phone)") : Text(verbatim: phone)
    }
}
