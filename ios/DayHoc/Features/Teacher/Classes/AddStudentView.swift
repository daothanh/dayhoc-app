import SwiftUI

/// Màn đẩy [T06a] Nhập thủ công đang mở. Mỗi lần mở là một `id` mới (form mới).
struct AddStudentRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
    /// Mở bộ chọn liên hệ ngay khi vào.
    var fromContacts = false
}

/// Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2).
struct StudentDraft: Identifiable, Equatable {
    let id: Int
    var name: String
    let phone: String?
}

/// [T06a] Nhập thủ công + danh sách nháp từ danh bạ, lưu lần lượt qua `StudentAdder`.
@Observable @MainActor
final class AddStudentModel {
    let adder: StudentAdder
    var drafts: [StudentDraft] = []
    private(set) var savingAll = false
    @ObservationIgnored private var nextId = 0

    init(adder: StudentAdder) {
        self.adder = adder
    }

    /// Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form.
    /// Còn nháp hoặc ô đang có chữ: rời màn phải hỏi (Figma J07).
    var dirty: Bool {
        !drafts.isEmpty || [adder.name, adder.phone].contains { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
    }

    var pendingCount: Int { drafts.count + (adder.name.trimmingCharacters(in: .whitespaces).isEmpty ? 0 : 1) }

    /// Liên hệ đã chọn thành nháp; số chuẩn hóa về 0xxx, số không đọc được thì bỏ, trùng thì bỏ.
    func addDrafts(_ contacts: [(name: String, phone: String?)]) {
        for c in contacts {
            let name = String(c.name.trimmingCharacters(in: .whitespaces).prefix(120))
            let phone = normalizePhone(c.phone)
            guard !name.isEmpty, !drafts.contains(where: { $0.name == name && $0.phone == phone }) else { continue }
            nextId += 1
            drafts.append(StudentDraft(id: nextId, name: name, phone: phone))
        }
    }

    func removeDraft(_ id: Int) { drafts.removeAll { $0.id == id } }

    /// Lưu lần lượt: em đang trong form trước, rồi từng nháp. Dừng ở em trùng tên, lỗi hoặc sai số (em đó nằm lại
    /// trong form để sửa); bấm "Lưu" lần nữa thì chạy tiếp. `guardian` = "Phụ huynh của <tên>".
    func saveAll(guardian: (String) -> String) async {
        guard !savingAll else { return }
        savingAll = true
        defer { savingAll = false }
        while true {
            if adder.name.trimmingCharacters(in: .whitespaces).isEmpty {
                guard !drafts.isEmpty else { break }
                let next = drafts.removeFirst()
                adder.name = next.name
                adder.phone = next.phone ?? ""
            }
            let before = adder.added.count
            await adder.add(guardian: guardian(adder.name.trimmingCharacters(in: .whitespaces)))
            if adder.added.count == before { break }
        }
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
        _model = State(initialValue: AddStudentModel(adder: adder))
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
                    DhTextButton(title: "addStudent.contacts", action: pickContacts)
                        .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                        .disabled(locked)
                    .accessibilityIdentifier("addStudent.contacts")
                }
            )
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingPage) {
                    StudentEntryFields(adder: adder)
                    if !model.drafts.isEmpty {
                        Text("addStudent.drafts \(model.drafts.count)")
                            .dhText(TeachHubTokens.Typo.section)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .padding(.top, TeachHubTokens.Dimens.spacingControl)
                        ForEach($model.drafts) { $d in
                            DraftRow(draft: $d) { model.removeDraft(d.id) }
                                .disabled(model.savingAll)
                        }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    if adder.enrollFailed {
                        Notice(message: "onboarding.studentNotEnrolled") { await adder.retryEnroll() }
                    }
                    DhBottomActionBar {
                        if model.drafts.isEmpty {
                            DhPrimaryButton(
                                title: adder.added.isEmpty ? "addStudent.done" : "addStudent.doneCount \(adder.added.count)",
                                identifier: "addStudent.done",
                                action: close
                            )
                            .disabled(locked)
                        } else {
                            DhPrimaryButton(
                                title: model.savingAll ? "onboarding.saving" : "addStudent.saveAll \(model.pendingCount)",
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
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, onDiscard: onDone)
        .reportUnsaved(adder.enrollFailed || model.dirty, saving: adder.busy || model.savingAll)
        .studentDuplicateAlert(adder)
        .studentJoinBlockedAlert(adder)
        .onAppear {
            // Chỉ lần vào đầu: quay lại từ nền không mở lại.
            if fromContacts, !opened {
                opened = true
                pickContacts()
            }
        }
    }

    private func pickContacts() {
        ContactsMultiPicker.shared.present { model.addDrafts($0) }
    }
}

/// Một nháp từ danh bạ: sửa tên tại chỗ, SĐT hiện dưới, × bỏ khỏi danh sách.
private struct DraftRow: View {
    @Binding var draft: StudentDraft
    let onRemove: () -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        // Chỉ ô tên và × chung hàng (× canh giữa ô); SĐT nằm dưới, không kéo × lệch xuống.
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                DhTextField(label: nil, text: $draft.name, prompt: "onboarding.studentNameHint")
                Button(action: onRemove) {
                    Image(systemName: "xmark")
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(colors.onSurfaceVariant)
                .accessibilityLabel(Text("addStudent.removeDraft \(draft.name)"))
            }
            (draft.phone.map { Text(verbatim: $0) } ?? Text("contacts.noPhone"))
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(colors.onSurfaceVariant)
                .padding(.leading, TeachHubTokens.Dimens.spacingContent)
        }
    }
}
