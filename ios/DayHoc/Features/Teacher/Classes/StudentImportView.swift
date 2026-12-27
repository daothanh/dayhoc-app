import SwiftUI
import UniformTypeIdentifiers

/// Màn đẩy [T07c] Nhập từ Excel đang mở. Mỗi lần mở là một `id` mới (model mới).
struct StudentImportRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
}

/// File lớn hơn thế này không phải danh sách ≤ 1.000 học sinh.
private let maxFileBytes = 5_000_000

/// Giữ `StudentImportModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct StudentImportHost: View {
    let onDone: () -> Void
    let onMessage: (String) -> Void
    @State private var model: StudentImportModel

    init(app: AppModel, route: StudentImportRoute, onDone: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.onDone = onDone
        self.onMessage = onMessage
        _model = State(initialValue: StudentImportModel(
            source: ClassesAPI(api: app.api),
            plan: PlanClient(api: PlanAPI(api: app.api), onPro: app.attendance.resumeReadOnly),
            classId: route.classId
        ))
    }

    var body: some View { StudentImportView(model: model, onDone: onDone, onMessage: onMessage) }
}

/// [T07c] Nhập từ Excel (Figma H16): chọn file .xlsx/.csv (hoặc tải file mẫu) → bản xem trước chia "Cần xem lại" ·
/// "Đã trong lớp" · "Hợp lệ"; chạm dòng lỗi để sửa; "Nhập n học sinh". Xong thì báo số em và về T06.
struct StudentImportView: View {
    @Bindable var model: StudentImportModel
    let onDone: () -> Void
    let onMessage: (String) -> Void

    private struct EditTarget: Identifiable { let id: Int }

    @State private var picking = false
    @State private var editing: EditTarget?
    @State private var template: TemplateFile?
    @Environment(\.dhColors) private var colors

    private static let types: [UTType] = [UTType(filenameExtension: "xlsx"), .commaSeparatedText, .plainText].compactMap { $0 }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                title: "import.title",
                subtitle: model.fileName.flatMap { n in model.rows.isEmpty ? nil : String(localized: "import.subtitle \(n) \(model.rows.count)") },
                onBack: { if !model.saving { onDone() } },
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            ZStack {
                content
                if model.loading { DhSpinner() }
            }
            .frame(maxHeight: .infinity)
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .safeAreaInset(edge: .bottom) { bottomBar }
        .reportUnsaved(!model.rows.isEmpty && model.done == nil, saving: model.saving, model.gate.lost ? .sent : .form)
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: Self.types) { result in
            guard case .success(let url) = result else { return }
            Task { await model.load(fileName: url.lastPathComponent) { Self.read(url) } }
        }
        .sheet(item: $editing) { target in
            if let row = model.row(target.id) {
                EditRowSheet(row: row) { updated in
                    editing = nil
                    Task { await model.edit(updated) }
                }
                .presentationDetents([.large])
                .presentationBackground(colors.surface)
            }
        }
        .sheet(item: $template) { url in ActivityView(items: [url.url]) }
        .overlay { PlanLimitDialog(gate: model.gate) }
    }

    @ViewBuilder
    private var content: some View {
        if let done = model.done {
            DhEmptyState(title: "import.doneTitle \(done)", description: String(localized: "import.doneBody"), illustration: .notebook)
        } else if let preview = model.preview {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if preview.plan.exceeds {
                        DhInfoBanner(
                            title: "import.planTitle",
                            description: String(localized: "import.planBody \(max((preview.plan.limit ?? 0) - preview.plan.current, 0)) \(preview.plan.adding)"),
                            warning: true
                        )
                        .padding(TeachHubTokens.Dimens.spacingPage)
                    }
                    section("import.sectionReview \(model.invalid.count)", model.invalid) { r in
                        DhListRow(title: title(r), subtitle: r.errors.map(\.message).joined(separator: " · "), onTap: model.saving ? nil : { editing = EditTarget(id: r.row) }) {
                            DhChip(text: String(localized: "import.tagFix"), style: .danger)
                        }
                    }
                    section("import.sectionEnrolled \(model.enrolled.count)", model.enrolled) { r in
                        DhListRow(title: title(r), subtitle: schoolLine(model.row(r.row))) {
                            DhChip(text: String(localized: "import.tagEnrolled"), style: .outline)
                        }
                    }
                    section("import.sectionValid \(model.valid.count)", model.valid) { r in
                        DhListRow(title: title(r), subtitle: validLine(r)) {
                            if r.returning != nil {
                                DhChip(text: String(localized: "status.return"), style: .dashed)
                            } else if r.status == "existing" {
                                DhChip(text: String(localized: "import.tagExisting"), style: .outline)
                            } else {
                                DhChip(text: String(localized: "import.tagValid"), style: .success)
                            }
                        }
                    }
                    if model.valid.contains(where: { $0.returning != nil }) {
                        Text("studentImport.returningNote")
                            .dhText(TeachHubTokens.Typo.caption)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                            .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
                    }
                }
                .padding(.bottom, TeachHubTokens.Dimens.spacingPage)
            }
        } else if model.loading {
            EmptyView()
        } else if model.previewFailed {
            DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refreshPreview() } }
        } else {
            pickFile
        }
    }

    /// Chưa chọn file: hướng dẫn ngắn, "Chọn file", "Tải file mẫu"; file lỗi thì báo lý do ở trên.
    private var pickFile: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            if let error = model.fileError {
                DhInfoBanner(title: "import.fileErrorTitle", description: Self.fileErrorText(error), warning: true)
            }
            DhEmptyState(title: "import.pickTitle", description: String(localized: "import.pickBody"), illustration: .notebook)
            DhPrimaryButton(title: "import.pickFile", identifier: "import.pickFile") {
                if let data = UITestLaunch.studentFile { Task { await model.load(fileName: "hs.csv") { data } } } else { picking = true }
            }
            DhSecondaryButton(title: "import.template", identifier: "import.template") {
                template = Bundle.main.url(forResource: "mau-nhap-hoc-sinh", withExtension: "xlsx").map { TemplateFile(url: $0) }
                if template == nil { onMessage(String(localized: "onboarding.errorGeneric")) }
            }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .frame(maxHeight: .infinity)
    }

    @ViewBuilder
    private var bottomBar: some View {
        if model.done != nil {
            DhBottomActionBar { DhPrimaryButton(title: "addStudent.done", identifier: "import.done", action: onDone) }
        } else if let preview = model.preview {
            let n = model.valid.count
            DhBottomActionBar {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    if model.gate.note != nil {
                        PlanNoteLine(note: model.gate.note, subject: .import, button: String(localized: "import.commit \(n)"))
                    } else if !preview.plan.exceeds, let note {
                        Text(note)
                            .dhText(TeachHubTokens.Typo.caption)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .multilineTextAlignment(.center)
                            .frame(maxWidth: .infinity)
                            .padding(.bottom, TeachHubTokens.Dimens.spacingInline)
                    }
                    DhPrimaryButton(
                        title: model.saving ? "onboarding.saving" : model.gate.note == .unsure ? "retry" : "import.commit \(n)",
                        isLoading: model.saving || model.gate.opening,
                        identifier: "import.commit"
                    ) {
                        Task { await model.commit() }
                    }
                    .disabled(n == 0 || model.saving || model.loading)
                }
            }
        }
    }

    private func validLine(_ r: ImportRowResultDTO) -> String? {
        guard let back = r.returning else { return schoolLine(model.row(r.row)) }
        return back.leftOn.map { String(localized: "studentImport.returningSub \(formatDay($0))") } ?? String(localized: "studentImport.returningSubNoDate")
    }

    private var note: String? {
        if !model.invalid.isEmpty { return String(localized: "import.invalidNote \(model.invalid.count)") }
        if !model.enrolled.isEmpty { return String(localized: "import.enrolledNote \(model.enrolled.count)") }
        return nil
    }

    private func section(
        _ header: LocalizedStringKey, _ rows: [ImportRowResultDTO], @ViewBuilder row: @escaping (ImportRowResultDTO) -> some View
    ) -> some View {
        Group {
            if !rows.isEmpty {
                Text(header)
                    .dhText(TeachHubTokens.Typo.section)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                    .padding(.top, TeachHubTokens.Dimens.spacingPage)
                    .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                ForEach(rows, id: \.row) { r in row(r).padding(.horizontal, TeachHubTokens.Dimens.spacingPage) }
            }
        }
    }

    private func title(_ r: ImportRowResultDTO) -> LocalizedStringKey {
        let name = model.row(r.row)?.fullName ?? ""
        return "import.rowTitle \(r.row) \(name.isEmpty ? String(localized: "import.rowNoName") : name)"
    }

    private func schoolLine(_ r: ImportRow?) -> String? {
        let s = [r?.school, r?.schoolClass].compactMap { $0 }.joined(separator: " · ")
        return s.isEmpty ? nil : s
    }

    private static func fileErrorText(_ r: ImportFileResult.Reason) -> String {
        switch r {
        case .unreadable: String(localized: "import.fileUnreadable")
        case .notUtf8: String(localized: "import.fileNotUtf8")
        case .tooLarge: String(localized: "import.fileTooLarge")
        case .empty: String(localized: "import.fileEmpty")
        case .tooMany: String(localized: "import.fileTooMany")
        }
    }

    /// Đọc tối đa `maxFileBytes`: lớn hơn thì `nil` (báo file quá lớn); không đọc được thì trả rỗng
    /// (báo "không dùng được file này").
    /// Chạy ngoài main actor; quyền truy cập file (security-scoped) mở và đóng ngay trong lần đọc.
    nonisolated private static func read(_ url: URL) -> Data? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        guard size <= maxFileBytes else { return nil }
        guard let data = try? Data(contentsOf: url) else { return Data() }
        return data.count <= maxFileBytes ? data : nil
    }
}

struct TemplateFile: Identifiable {
    let url: URL
    var id: URL { url }
}

/// Sửa dòng lỗi (US-1.5 AC3 "sửa trực tiếp"): họ tên, ngày sinh, SĐT phụ huynh.
private struct EditRowSheet: View {
    let row: ImportRow
    let onSave: (ImportRow) -> Void

    @State private var name: String
    @State private var dob: String
    @State private var phone: String
    @Environment(\.dhColors) private var colors

    init(row: ImportRow, onSave: @escaping (ImportRow) -> Void) {
        self.row = row
        self.onSave = onSave
        _name = State(initialValue: row.fullName)
        _dob = State(initialValue: row.dob ?? "")
        _phone = State(initialValue: row.guardianPhone ?? "")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            Text("import.editTitle \(row.row)").dhText(TeachHubTokens.Typo.h2)
            DhTextField(label: "onboarding.studentName", text: $name.limited(120))
            DhTextField(label: "import.fieldDob", text: $dob.limited(20), prompt: "dd/mm/yyyy")
            DhTextField(label: "onboarding.guardianPhone", text: $phone.limited(20), prompt: "09xx xxx xxx")
            DhPrimaryButton(title: "import.editSave", identifier: "import.editSave") {
                var r = row
                r.fullName = name.trimmingCharacters(in: .whitespaces)
                r.dob = Self.orNil(dob)
                r.guardianPhone = Self.orNil(phone)
                onSave(r)
            }
            Spacer(minLength: 0)
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
    }

    private static func orNil(_ s: String) -> String? {
        let t = s.trimmingCharacters(in: .whitespaces)
        return t.isEmpty ? nil : t
    }
}

private extension Binding where Value == String {
    func limited(_ n: Int) -> Binding<String> {
        Binding(get: { wrappedValue }, set: { wrappedValue = String($0.prefix(n)) })
    }
}
