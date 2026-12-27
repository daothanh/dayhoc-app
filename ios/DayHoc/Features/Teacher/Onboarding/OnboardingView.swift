import ContactsUI
import SwiftUI

let weekdays = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]
private let durations = [60, 90, 120]
/// Tỉ lệ cột hàng lịch (Thứ · Thời lượng; Giờ lấy phần còn lại). Figma vẽ 80/112 cố định ở khung 390, nhưng iPhone SE/mini
/// có nút xóa thì ô giờ mất chữ; chia theo tỉ lệ nội dung để "CN" · "17:30" · "120 phút" luôn hiện đủ.
private let ruleDayShare: CGFloat = 0.26
private let ruleDurationShare: CGFloat = 0.41
let subjects = ["Toán", "Ngữ văn", "Tiếng Anh", "Vật lý", "Hóa học", "Sinh học", "Năng khiếu", "Khác"]

/// [T02] Thiết lập lớp học 3 bước (Figma B07–B09).
struct OnboardingView: View {
    let app: AppModel
    @Bindable var model: OnboardingModel
    let onFinished: () -> Void
    @State private var editClassRoute: ClassFormRoute?
    @Environment(\.dhColors) private var colors

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                appBar
                if model.loading {
                    ProgressView().frame(maxHeight: .infinity)
                } else if model.loadFailed {
                    RetryView(message: "onboarding.loadFailed") { await model.load() }
                } else if let step = model.step {
                    ProgressHeader(step: step)
                    StepBody(model: model, step: step)
                }
            }
            .dhScreen()
            .toolbar(.hidden, for: .navigationBar)
            .overlay(alignment: .bottom) { DhToast(text: $model.message) }
            .overlay { WarningDialog(ask: model.warning) }
            .overlay { PlanLimitDialog(gate: model.gate) }
            .navigationDestination(item: $editClassRoute) { route in
                ClassFormHost(
                    app: app,
                    classId: route.classId,
                    section: route.section,
                    onClose: { editClassRoute = nil },
                    onDone: { _ in
                        editClassRoute = nil
                        model.shown()
                    },
                    onMessage: { model.message = $0 }
                )
            }
        }
        .task { await model.load() }
        .task { model.shown() }
        .onChange(of: model.finished) { _, done in if done { onFinished() } }
        .onChange(of: model.editClass) { _, id in
            guard let id else { return }
            model.editClassShown()
            editClassRoute = ClassFormRoute(classId: id, section: .info)
        }
        .reportUnsaved(model.hasInput, saving: model.saving || model.adder.busy)
    }

    /// App Bar dùng chung `DhAppBar` (Figma `Navigation/App Bar`, B07–B09): tiêu đề, "Bỏ qua" chữ link bên phải.
    private var appBar: some View {
        DhAppBar(title: "onboarding.title") {
            // Bước 1 bắt buộc (US-0.2 AC2) nên không có nút bỏ qua; bước 2, 3 mới có (Figma B08, B09).
            if let step = model.step, !model.loading, step.skippable {
                Button { Task { await model.skip() } } label: {
                    Text("onboarding.skip")
                        .dhText(TeachHubTokens.Typo.buttonSmall)
                        .foregroundStyle(model.saving ? colors.onSurfaceVariant : colors.secondary)
                        .frame(minHeight: 44)
                        .padding(.horizontal, 8)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(model.saving)
            }
        }
        .accessibilityAddTraits(.isHeader)
    }
}

/// "Bước N/3" + thanh 3 đoạn, tô tới bước đang làm.
private struct ProgressHeader: View {
    let step: OnboardingStep
    @Environment(\.dhColors) private var colors

    var body: some View {
        let total = OnboardingStep.allCases.count
        VStack(alignment: .leading, spacing: 8) {
            Text("onboarding.progress \(step.number) \(total)")
                .dhText(TeachHubTokens.Typo.label)
                .foregroundStyle(colors.onSurfaceVariant)
            HStack(spacing: 4) {
                ForEach(1...total, id: \.self) { i in
                    Capsule()
                        .fill(i <= step.number ? colors.onSurface : colors.surfaceContainerLow)
                        .frame(height: 5)
                }
            }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.top, 8)
    }
}

private struct StepBody: View {
    @Bindable var model: OnboardingModel
    let step: OnboardingStep

    var body: some View {
        if model.stepLoading {
            ProgressView().frame(maxHeight: .infinity)
        } else if model.stepLoadFailed {
            RetryView(message: "onboarding.loadFailed") { await model.retryStep() }
        } else if step == .createClass, model.classItem != nil {
            // Lớp đã có, đang ghi bước (ghi lỗi thì có thông báo + Thử lại ở dưới).
            VStack {
                Spacer()
                if !model.recordFailed { ProgressView() }
                Spacer()
                RecordNotice(model: model)
            }
        } else if step == .createClass {
            CreateClassStep(model: model)
        } else if model.noClass {
            RetryView(message: "onboarding.scheduleNoClass") { await model.retryStep() }
        } else if !model.classChoices.isEmpty {
            ChooseClass(classes: model.classChoices) { c in Task { await model.chooseClass(c) } }
        } else if model.classItem == nil {
            ProgressView().frame(maxHeight: .infinity)
        } else if step == .addStudents {
            AddStudentsStep(model: model)
        } else {
            ScheduleStep(model: model)
        }
    }
}

// MARK: - Bước 1 (Figma B07)

private struct CreateClassStep: View {
    @Bindable var model: OnboardingModel
    @Environment(\.tenantTimeZone) private var tenantZone

    private static let feeOptions: [(type: String, label: LocalizedStringKey)] = [
        (FeeTypes.perSession, "feeType.perSession"),
        (FeeTypes.monthly, "feeType.monthly"),
        (FeeTypes.course, "feeType.course"),
    ]

    var body: some View {
        let f = model.classForm
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Heading(title: "onboarding.stepCreateClass", caption: "onboarding.classCaption")
                DhTextField(label: "onboarding.className", text: $model.classForm.name, prompt: "onboarding.classNameHint", identifier: "onboarding.className")
                HStack(alignment: .top, spacing: 12) {
                    MenuField(
                        label: "onboarding.subject",
                        value: f.subject.isEmpty ? nil : f.subject,
                        placeholder: "onboarding.subjectHint",
                        options: subjects,
                        identifier: "onboarding.subject"
                    ) { model.classForm.subject = subjects[$0] }
                    MenuField(
                        label: "onboarding.grade",
                        value: f.grade.map(String.init),
                        placeholder: "onboarding.gradeHint",
                        options: (1...12).map(String.init),
                        identifier: "onboarding.grade"
                    ) { model.classForm.grade = $0 + 1 }
                }
                Text("onboarding.feeSection").font(.subheadline.bold()).padding(.top, 4)
                ForEach(Self.feeOptions, id: \.type) { option in
                    Button {
                        model.classForm.feeType = option.type
                        // Trọn khóa cần ngày kết thúc: gợi ý sau 90 ngày, giáo viên sửa được.
                        if option.type == FeeTypes.course, model.classForm.endDate == nil {
                            model.classForm.endDate = Calendar.current.date(byAdding: .day, value: 90, to: calendarToday(in: tenantZone))
                        }
                    } label: {
                        HStack(spacing: 12) {
                            // Figma B07: đang chọn là nền lime và chấm mực (DS v2).
                            DhRadio(selected: f.feeType == option.type)
                            Text(option.label)
                                .dhText(TeachHubTokens.Typo.body)
                            Spacer()
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(f.feeType == option.type ? [.isSelected] : [])
                }
                if f.feeType == FeeTypes.course {
                    DatePicker(
                        "onboarding.endDate",
                        selection: Binding(get: { model.classForm.endDate ?? .now }, set: { model.classForm.endDate = $0 }),
                        in: calendarToday(in: tenantZone)...,
                        displayedComponents: .date
                    )
                }
                DhMoneyField(
                    label: amountLabel(f.feeType), digits: { model.classForm.amount }, prompt: "0", helper: "onboarding.feeCaption", identifier: "onboarding.amount",
                    onInput: model.setAmount
                )
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .safeAreaInset(edge: .bottom) {
            ActionBar(title: model.saving ? "onboarding.saving" : "onboarding.continue", enabled: f.valid && !model.saving, identifier: "onboarding.continue") {
                await model.createClass()
            }
        }
    }

    private func amountLabel(_ type: String) -> LocalizedStringKey {
        switch type {
        case FeeTypes.monthly: "onboarding.feeAmountMonthly"
        case FeeTypes.course: "onboarding.feeAmountCourse"
        default: "onboarding.feeAmountPerSession"
        }
    }
}

// MARK: - Bước 2 (Figma B08)

private struct AddStudentsStep: View {
    @Bindable var model: OnboardingModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Heading(title: "onboarding.studentsTitle", caption: "onboarding.studentsCaption")
                StudentEntryFields(adder: model.adder, note: model.gate.note)
                AddedStudents(added: model.adder.added)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 8) {
                if model.adder.enrollFailed {
                    Notice(message: "onboarding.studentNotEnrolled") { await model.adder.retryEnroll() }
                }
                RecordNotice(model: model)
                ActionBar(
                    title: "onboarding.studentsContinue \(model.adder.added.count)",
                    enabled: !model.adder.added.isEmpty && model.adder.idle && !model.adder.enrollFailed
                        && !model.saving && !model.recordFailed,
                    identifier: "onboarding.studentsContinue"
                ) { await model.finishStudents() }
            }
        }
        .studentDuplicateAlert(model.adder)
        .studentJoinBlockedAlert(model.adder)
    }
}

/// Ô họ tên, SĐT phụ huynh (+ chọn từ danh bạ), nút "+ Thêm học sinh". Dùng ở B08 và [T06a].
struct StudentEntryFields: View {
    @Bindable var adder: StudentAdder
    var note: SaveNote?
    @Environment(\.dhColors) private var colors

    var body: some View {
        DhTextField(
            label: "onboarding.studentName",
            text: $adder.name,
            prompt: "onboarding.studentNameHint",
            error: adder.nameError ? "students.fullNameRequired" : nil,
            identifier: "onboarding.studentName"
        )
        // Em đã tạo hồ sơ mà chưa ghi danh: sửa chữ lúc này sẽ gắn tên khác vào hồ sơ đó.
        .disabled(adder.busy || adder.enrollFailed)
        HStack(alignment: .bottom, spacing: 8) {
            DhTextField(
                label: "onboarding.guardianPhone",
                text: $adder.phone,
                prompt: "09xx xxx xxx",
                error: adder.phoneError ? "students.phoneInvalid" : nil
            )
            .keyboardType(.phonePad)
            .textContentType(.telephoneNumber)
            // Chọn 1 số từ danh bạ hệ thống: không cần quyền danh bạ (US-0.2 AC5).
            Button {
                ContactPhonePicker.shared.present { adder.pickedPhone($0) }
            } label: {
                // Solar "User Id" Linear, cùng bộ với icon điều hướng.
                Image("ic_address_book")
                    .resizable()
                    .frame(width: 24, height: 24)
                    .frame(width: 44, height: 44)
                    .overlay(
                        RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
                            .stroke(colors.outlineVariant, lineWidth: 1.5)
                    )
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("contacts.pickPhone"))
            .padding(.bottom, adder.phoneError ? 22 : 0)
        }
        // Em đã tạo hồ sơ mà chưa ghi danh: sửa chữ lúc này sẽ gắn tên khác vào hồ sơ đó.
        .disabled(adder.busy || adder.enrollFailed)
        PlanNoteLine(note: note, subject: .student, button: String(localized: "onboarding.addStudent"))
        // Đã nhập tên: viền đậm dần và nút nảy nhẹ một lần để báo đây là bước tiếp theo.
        let ready = !adder.name.trimmingCharacters(in: .whitespaces).isEmpty && !adder.busy && !adder.enrollFailed
        DhSecondaryButton(
            title: adder.busy ? "onboarding.saving" : note == .unsure ? "retry" : "onboarding.addStudent",
            icon: "plus",
            identifier: "onboarding.addStudent",
            emphasized: ready
        ) {
            let name = adder.name.trimmingCharacters(in: .whitespaces)
            let guardian = String(localized: "onboarding.guardianDefaultName \(name)")
            Task { await adder.add(guardian: guardian) }
        }
        .disabled(adder.busy || adder.enrollFailed)
        .scaleEffect(ready ? 1 : 0.97)
        .animation(.spring(response: 0.35, dampingFraction: 0.55), value: ready)
    }
}

/// "ĐÃ THÊM (n)": các em đã vào lớp ở màn này.
struct AddedStudents: View {
    let added: [AddedStudent]
    @Environment(\.dhColors) private var colors

    var body: some View {
        if !added.isEmpty {
            Text("onboarding.addedCount \(added.count)")
                .dhText(TeachHubTokens.Typo.section)
                .foregroundStyle(colors.onSurfaceVariant)
                .padding(.top, 8)
            ForEach(Array(added.enumerated()), id: \.offset) { _, s in AddedRow(student: s) }
        }
    }
}

extension View {
    /// Hồ sơ trùng họ tên (409 `STUDENT_POSSIBLE_DUPLICATE`): chọn đúng em, thêm em mới, hoặc quay lại sửa.
    func studentDuplicateAlert(_ adder: StudentAdder) -> some View {
        alert(
            "students.duplicateTitle",
            isPresented: Binding(get: { adder.duplicates != nil }, set: { if !$0 { adder.duplicates = nil } }),
            presenting: adder.duplicates
        ) { candidates in
            ForEach(candidates) { c in
                Button(c.fullName + " · " + String(localized: "students.duplicateSame")) {
                    Task { await adder.pickExisting(c) }
                }
            }
            Button("students.duplicateNew") { Task { await adder.confirmNew() } }
            Button("students.duplicateCancel", role: .cancel) {}
        } message: { _ in
            Text("students.duplicateBody")
        }
    }

    /// Tháng này đã gửi hóa đơn cho em: hỏi cho vào lớp từ tháng sau. Không có ngày đề nghị thì chỉ báo câu của server.
    func studentJoinBlockedAlert(_ adder: StudentAdder) -> some View {
        alert(
            joinBlockedTitle(adder.blocked),
            isPresented: Binding(get: { adder.blocked != nil }, set: { if !$0 { adder.closeBlocked() } }),
            presenting: adder.blocked
        ) { block in
            if let from = block.from {
                Button("studentJoin.blockedConfirm \(dayMonth(from))") { Task { await adder.joinLater(block) } }
            }
            Button(block.from == nil ? "classForm.close" : "studentJoin.blockedLater", role: .cancel) { adder.dismissBlocked() }
        } message: { block in
            if let from = block.from {
                Text("studentJoin.blockedBody \(dayMonth(from)) \(previousMonthOf(from)) \(monthOf(from))")
            }
        }
    }
}

private func joinBlockedTitle(_ block: EnrollBlock?) -> LocalizedStringKey {
    if let from = block?.from { return "studentJoin.blockedTitle \(previousMonthOf(from))" }
    return "\(block?.message ?? "")"
}

private func monthOf(_ iso: String) -> Int { iso.split(separator: "-").dropFirst().first.flatMap { Int($0) } ?? 0 }

private func previousMonthOf(_ iso: String) -> Int { let m = monthOf(iso); return m == 1 ? 12 : m - 1 }

private struct AddedRow: View {
    let student: AddedStudent
    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhAvatar(name: student.name)
            VStack(alignment: .leading) {
                Text(student.name).dhText(TeachHubTokens.Typo.bodyBold)
                if let phone = student.phone {
                    Text("onboarding.addedPhone \(phone)")
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
        }
        .padding(.vertical, 8)
    }
}

// MARK: - Bước 3 (Figma B09)

private struct ScheduleStep: View {
    @Bindable var model: OnboardingModel
    @Environment(\.dhColors) private var colors
    @Environment(\.tenantTimeZone) private var tenantZone

    var body: some View {
        let valid = rowsValid(model.rows)
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Heading(title: "onboarding.scheduleTitle", caption: "onboarding.scheduleCaption")
                if model.pendingCourseFee != nil {
                    Text("onboarding.courseFeePending").font(.footnote).foregroundStyle(colors.onSurfaceVariant)
                }
                (Text("onboarding.rulesLabel") + Text(verbatim: " *")).dhText(TeachHubTokens.Typo.label)
                ScheduleRowsEditor(
                    rows: model.rows,
                    addTitle: "onboarding.ruleAdd",
                    onChange: { model.rows[$0] = $1 },
                    onAdd: { model.addRow() },
                    onRemove: { model.removeRow($0) }
                )
                if valid, let cls = model.classItem, let first = firstSessionText(cls) {
                    DhInfoBanner(title: "onboarding.firstSession \(first)", description: summary)
                        .padding(.top, 8)
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 8) {
                RecordNotice(model: model)
                ActionBar(
                    title: model.saving ? "onboarding.saving" : "onboarding.finishSetup",
                    enabled: valid && !model.saving && !model.recordFailed,
                    identifier: "onboarding.finishSetup"
                ) { await model.saveSchedule() }
            }
        }
    }

    private var rules: [RuleDTO] {
        model.rows.compactMap { r in r.weekday.map { RuleDTO(weekday: $0, startTime: r.start, durationMin: r.duration) } }
    }

    /// "T4 11/11 · 17:30–19:00".
    private func firstSessionText(_ cls: ClassDTO) -> String? {
        guard let start = parseIsoDate(cls.startDate), let first = firstSession(rules, start: start, today: calendarToday(in: tenantZone)) else {
            return nil
        }
        let c = Calendar.current.dateComponents([.day, .month], from: first.date)
        let end = hhmm(minutesOf(first.rule.startTime) + first.rule.durationMin)
        return "\(weekdays[first.rule.weekday - 1]) \(c.day ?? 0)/\(c.month ?? 0) · \(first.rule.startTime)–\(end)"
    }

    private var summary: String {
        rules.sorted { ($0.weekday, minutesOf($0.startTime)) < ($1.weekday, minutesOf($1.startTime)) }
            .map { "\(weekdays[$0.weekday - 1]) \($0.startTime)" }
            .joined(separator: " · ")
    }
}

/// Các hàng lịch hằng tuần (Figma B09 Schedule/Rule Row): dùng chung bước 3 onboarding và form lớp T06c.
/// `minRows` = số hàng tối thiểu: có nhiều hơn thì mỗi hàng có nút xóa.
struct ScheduleRowsEditor: View {
    let rows: [ScheduleRow]
    var minRows = 1
    var maxRows = OnboardingModel.maxRules
    let addTitle: LocalizedStringKey
    let onChange: (Int, ScheduleRow) -> Void
    let onAdd: () -> Void
    let onRemove: (Int) -> Void

    @Environment(\.dhColors) private var colors
    @State private var contentWidth: CGFloat = 0

    /// Bề rộng ô Thứ/Thời lượng; `nil` trước lần đo đầu.
    private func ruleWidth(_ share: CGFloat) -> CGFloat? {
        guard contentWidth > 0 else { return nil }
        let fields = contentWidth - 16 - (rows.count > minRows ? 52 : 0)
        return (fields * share).rounded(.down)
    }

    var body: some View {
        let overlap = findOverlap(rows)
        VStack(alignment: .leading, spacing: 16) {
            if !rows.isEmpty {
                HStack(spacing: 8) {
                    (Text("onboarding.ruleWeekday") + Text(verbatim: " *")).frame(width: ruleWidth(ruleDayShare), alignment: .leading)
                    (Text("onboarding.ruleStart") + Text(verbatim: " *")).frame(maxWidth: .infinity, alignment: .leading)
                    Text("onboarding.ruleDuration").frame(width: ruleWidth(ruleDurationShare), alignment: .leading)
                    if rows.count > minRows { Spacer().frame(width: 44) }
                }
                .dhText(TeachHubTokens.Typo.label)
            }
            ForEach(Array(rows.enumerated()), id: \.element.id) { index, row in
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        CompactMenu(
                            text: row.weekday.map { weekdays[$0 - 1] } ?? String(localized: "onboarding.ruleWeekday"),
                            placeholder: row.weekday == nil,
                            options: weekdays
                        ) {
                            var r = row
                            r.weekday = $0 + 1
                            onChange(index, r)
                        }
                        .frame(width: ruleWidth(ruleDayShare))
                        TimeField(value: row.start) {
                            var r = row
                            r.start = $0
                            onChange(index, r)
                        }
                        CompactMenu(
                            text: String(localized: "onboarding.ruleDurationValue \(row.duration)"),
                            options: durations.map { String(localized: "onboarding.ruleDurationValue \($0)") }
                        ) {
                            var r = row
                            r.duration = durations[$0]
                            onChange(index, r)
                        }
                        .frame(width: ruleWidth(ruleDurationShare))
                        if rows.count > minRows {
                            Button { onRemove(row.id) } label: {
                                Image(systemName: "xmark").frame(width: 44, height: 44)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(Text("onboarding.ruleRemove \(index + 1)"))
                        }
                    }
                    if let overlap, overlap.index == index, let day = overlap.other.weekday {
                        Text("onboarding.ruleOverlap \(weekdays[day - 1]) \(overlap.other.start)")
                            .font(.footnote)
                            .foregroundStyle(colors.error)
                    }
                }
            }
            // Nút phụ trung tính (DS v2); Figma: chép giờ và thời lượng của hàng cuối, thứ để trống.
            DhSecondaryButton(title: addTitle, fullWidth: false, small: true, icon: "plus", action: onAdd)
                .disabled(rows.count >= maxRows)
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { contentWidth = $0 }
    }
}

private struct ChooseClass: View {
    let classes: [ClassDTO]
    let onChoose: (ClassDTO) -> Void

    var body: some View {
        List {
            Section {
                ForEach(classes, id: \.id) { c in Button(c.name) { onChoose(c) } }
            } header: {
                Text("onboarding.scheduleChooseClass")
            }
        }
    }
}

// MARK: - Thành phần chung

private struct Heading: View {
    let title: LocalizedStringKey
    let caption: LocalizedStringKey
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).dhText(TeachHubTokens.Typo.h1)
            Text(caption)
                .dhText(TeachHubTokens.Typo.body)
                .foregroundStyle(colors.onSurfaceVariant)
        }
        .padding(.bottom, 4)
    }
}

/// Thanh hành động đáy: một nút chính (Figma Bottom Action Bar), nền surface, vạch kẻ trên.
private struct ActionBar: View {
    let title: LocalizedStringKey
    let enabled: Bool
    let identifier: String
    let action: () async -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            Rectangle().fill(colors.outlineVariant).frame(height: 1.5)
            DhPrimaryButton(title: title, identifier: identifier) { Task { await action() } }
                .disabled(!enabled)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                .padding(.top, 12)
                .padding(.bottom, TeachHubTokens.Dimens.spacingPage)
        }
        .background(colors.surface)
    }
}

private struct RecordNotice: View {
    let model: OnboardingModel

    var body: some View {
        if model.recordFailed {
            Notice(message: "onboarding.saved") { await model.retryRecord() }
        }
    }
}

/// Thông báo "đã lưu nhưng chưa xong" kèm Thử lại, nằm trên thanh hành động.
struct Notice: View {
    let message: LocalizedStringKey
    let retry: () async -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(message)
            DhSecondaryButton(title: "retry") { Task { await retry() } }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
    }
}

private struct RetryView: View {
    let message: LocalizedStringKey
    let retry: () async -> Void

    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            Text(message).multilineTextAlignment(.center)
            DhPrimaryButton(title: "retry") { Task { await retry() } }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .frame(maxHeight: .infinity)
    }
}

/// Ô có nhãn phía trên, chạm mở menu chọn (môn, khối).
private struct MenuField: View {
    let label: LocalizedStringKey
    let value: String?
    let placeholder: LocalizedStringKey
    let options: [String]
    /// Định danh cho UI test; `nil` thì không gắn.
    var identifier: String?
    let onPick: (Int) -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text(label).font(.subheadline.weight(.medium))
            Menu {
                ForEach(options.indices, id: \.self) { i in Button(options[i]) { onPick(i) } }
            } label: {
                HStack {
                    if let value {
                        Text(value).foregroundStyle(colors.onSurface)
                    } else {
                        Text(placeholder).foregroundStyle(colors.placeholder)
                    }
                    Spacer()
                    Image(systemName: "chevron.down").foregroundStyle(colors.onSurfaceVariant)
                }
                .padding(TeachHubTokens.Dimens.spacingContent)
                .background(colors.surface, in: shape)
                .overlay(shape.stroke(colors.outline))
            }
            .accessibilityIdentifier(identifier ?? "")
        }
    }
}

/// Ô gọn cho hàng lịch (cao 44, viền outline), chạm mở menu.
private struct CompactMenu: View {
    let text: String
    var placeholder = false
    let options: [String]
    let onPick: (Int) -> Void
    @Environment(\.dhColors) private var colors

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        Menu {
            ForEach(options.indices, id: \.self) { i in Button(options[i]) { onPick(i) } }
        } label: {
            HStack(spacing: 4) {
                Text(text)
                    .dhText(TeachHubTokens.Typo.body)
                    .lineLimit(1)
                    .foregroundStyle(placeholder ? colors.onSurfaceVariant : colors.onSurface)
                Spacer(minLength: 0)
                Image(systemName: "chevron.down").font(.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(colors.surface, in: shape)
            .overlay(shape.stroke(colors.outline, lineWidth: 1.5))
        }
    }
}

/// Ô "Giờ bắt đầu" (Figma Inputs/Select trong Schedule/Rule Row): cùng kiểu ô với Thứ/Thời lượng; chạm mở
/// bánh xe chọn giờ trong sheet với Hủy/Chọn. `DatePicker` compact của hệ thống là viên xám, không theo DS.
struct TimeField: View {
    let value: String
    /// Chữ nối sau giờ trong ô (vd " · 90 phút"); chỉ để hiển thị.
    var suffix = ""
    let onPick: (String) -> Void
    @State private var open = false
    @State private var draft = Date.now
    @Environment(\.dhColors) private var colors

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        Button {
            let m = minutesOf(value)
            draft = Calendar.current.date(bySettingHour: m / 60, minute: m % 60, second: 0, of: .now) ?? .now
            open = true
        } label: {
            // Icon đồng hồ đã báo chạm để chọn giờ; bỏ mũi tên để nhường chỗ cho chữ.
            HStack(spacing: 4) {
                Image("ic_clock").resizable().frame(width: 20, height: 20).foregroundStyle(colors.onSurfaceVariant)
                Text(verbatim: value + suffix).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface).lineLimit(1)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(colors.surface, in: shape)
            .overlay(shape.stroke(colors.outline, lineWidth: 1.5))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("onboarding.ruleStart"))
        .accessibilityValue(Text(verbatim: value))
        .sheet(isPresented: $open) {
            VStack(spacing: 0) {
                HStack {
                    Button { open = false } label: { Text("cancel").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                    Spacer()
                    Button {
                        let c = Calendar.current.dateComponents([.hour, .minute], from: draft)
                        onPick(hhmm((c.hour ?? 0) * 60 + (c.minute ?? 0)))
                        open = false
                    } label: { Text("ok").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                }
                .frame(minHeight: 44)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                .padding(.top, 8)
                DatePicker("onboarding.ruleStart", selection: $draft, displayedComponents: .hourAndMinute)
                    .datePickerStyle(.wheel)
                    .labelsHidden()
                    .environment(\.locale, Locale(identifier: "vi_VN"))
            }
            .presentationDetents([.height(300)])
            .presentationBackground(colors.surface)
        }
    }
}

/// Chọn 1 số điện thoại từ danh bạ hệ thống. `CNContactPickerViewController` chạy ngoài app nên
/// không cần quyền danh bạ; chỉ trả đúng số người dùng chạm.
@MainActor
final class ContactPhonePicker: NSObject, CNContactPickerDelegate {
    static let shared = ContactPhonePicker()
    private var completion: ((String?) -> Void)?

    func present(_ completion: @escaping (String?) -> Void) {
        self.completion = completion
        let picker = CNContactPickerViewController()
        picker.delegate = self
        picker.displayedPropertyKeys = [CNContactPhoneNumbersKey]
        picker.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0")
        picker.predicateForSelectionOfProperty = NSPredicate(format: "key == 'phoneNumbers'")
        Self.topController()?.present(picker, animated: true)
    }

    nonisolated func contactPicker(_ picker: CNContactPickerViewController, didSelect contactProperty: CNContactProperty) {
        let number = (contactProperty.value as? CNPhoneNumber)?.stringValue
        MainActor.assumeIsolated {
            completion?(number)
            completion = nil
        }
    }

    nonisolated func contactPickerDidCancel(_ picker: CNContactPickerViewController) {
        MainActor.assumeIsolated { completion = nil }
    }

    static func topController() -> UIViewController? {
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)
        var top = window?.rootViewController
        while let presented = top?.presentedViewController { top = presented }
        return top
    }
}

/// Chọn nhiều liên hệ (US-1.4 AC2) bằng bộ chọn hệ thống: không cần quyền danh bạ, chỉ trả những người được chọn.
/// Delegate riêng: có `didSelect contacts` thì bộ chọn chuyển sang chế độ chọn nhiều.
@MainActor
final class ContactsMultiPicker: NSObject, CNContactPickerDelegate {
    static let shared = ContactsMultiPicker()
    private var completion: (([PickedContact]) -> Void)?

    func present(_ completion: @escaping ([PickedContact]) -> Void) {
        self.completion = completion
        let picker = CNContactPickerViewController()
        picker.delegate = self
        picker.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0")
        ContactPhonePicker.topController()?.present(picker, animated: true)
    }

    nonisolated func contactPicker(_ picker: CNContactPickerViewController, didSelect contacts: [CNContact]) {
        let picked = contacts.map { c in
            let name = CNContactFormatter.string(from: c, style: .fullName) ?? "\(c.familyName) \(c.givenName)"
            return PickedContact(name: name, phones: c.phoneNumbers.map(\.value.stringValue))
        }
        MainActor.assumeIsolated {
            completion?(picked)
            completion = nil
        }
    }

    nonisolated func contactPickerDidCancel(_ picker: CNContactPickerViewController) {
        MainActor.assumeIsolated { completion = nil }
    }
}
