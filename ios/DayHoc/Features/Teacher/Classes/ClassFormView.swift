import SwiftUI

/// Màn đẩy [T06c] đang mở: `classId` = `nil` là tạo lớp, sửa thì `section` là khối được sửa (J02, J03, J05).
/// Mỗi lần mở là một `id` mới (model mới).
struct ClassFormRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String?
    var section: ClassSection?
}

/// Giữ `ClassFormModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct ClassFormHost: View {
    let onClose: () -> Void
    let onDone: (ClassFormDone) -> Void
    let onMessage: (String) -> Void

    @State private var model: ClassFormModel

    init(
        app: AppModel,
        classId: String?,
        section: ClassSection? = nil,
        onClose: @escaping () -> Void,
        onDone: @escaping (ClassFormDone) -> Void,
        onMessage: @escaping (String) -> Void
    ) {
        self.onClose = onClose
        self.onDone = onDone
        self.onMessage = onMessage
        _model = State(initialValue: ClassFormModel(source: ClassesAPI(api: app.api), classId: classId, section: section))
    }

    var body: some View {
        ClassFormView(model: model, onClose: onClose, onDone: onDone, onMessage: onMessage)
    }
}

let dmyFormat: DateFormatter = {
    let f = DateFormatter()
    f.calendar = Calendar(identifier: .gregorian)
    f.dateFormat = "dd/MM/yyyy"
    return f
}()

/// "17:30–19:00".
private func span(_ start: String, _ duration: Int) -> String {
    "\(start)–\(hhmm((minutesOf(start) + duration) % (24 * 60)))"
}

private func thousands(_ digits: String) -> String {
    String(digits.reversed().chunked(3).joined(separator: ".").reversed())
}

private extension Sequence where Element == Character {
    func chunked(_ n: Int) -> [String] {
        var out: [String] = []
        var cur = ""
        for c in self {
            cur.append(c)
            if cur.count == n {
                out.append(cur)
                cur = ""
            }
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }
}

private func errorKey(_ e: FormError) -> LocalizedStringKey {
    switch e {
    case .name: "classForm.errorName"
    case .subject: "classForm.errorSubject"
    case .grade: "classForm.errorGrade"
    case .location: "classForm.errorLocation"
    case .capacity: "classForm.errorCapacity"
    case .startDate: "classForm.errorStart"
    case .endDate: "classForm.errorEnd"
    case .rows: "classForm.errorRows"
    case .amount: "classForm.errorAmount"
    case .courseNeedsSchedule: "classForm.errorCourse"
    }
}

/// [T06c] Tạo lớp, [T06e] học phí (Figma I05–I12): một màn cuộn ba khối, App Bar `Modal` và nút lưu đứng yên.
/// Sửa lớp mở từng khối thành một màn riêng (Figma J02 Thông tin, J03 Lịch học, J05 Học phí; `ClassFormModel.section`).
/// Nhãn đặt trên ô, lỗi kèm icon dưới ô (I07). Lưu trữ lớp nằm ở tab Cài đặt.
/// J03/J05: nút lưu là "Xem thay đổi", có tác động thì mở sheet J04 (`ScheduleImpactSheet`) / J06 (`FeeImpactSheet`).
/// shortcut: chưa có dialog TT29 (US-9.3) và màn T14 khi chạm hạn mức gói (chỉ báo toast); làm khi có hai màn đó.
struct ClassFormView: View {
    @Bindable var model: ClassFormModel
    let onClose: () -> Void
    let onDone: (ClassFormDone) -> Void
    let onMessage: (String) -> Void

    @State private var confirmDiscard = false
    @Environment(\.dhColors) private var colors

    /// Đang lưu thì chưa cho rời màn; form đã đổi thì hỏi trước (Figma J07).
    private func close() {
        if model.saving { return }
        if model.dirty { confirmDiscard = true } else { onClose() }
    }

    private var title: String {
        let name = model.fields.name
        return switch model.section {
        case .info: String(localized: "classForm.editInfoTitle \(name)")
        case .schedule: String(localized: "classForm.editScheduleTitle \(name)")
        case .fee: String(localized: "classForm.editFeeTitle \(name)")
        case nil: String(localized: "classForm.createTitle")
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: title,
                onBack: close,
                backIcon: "ic_close",
                backLabel: "classForm.close",
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            .accessibilityAddTraits(.isHeader)
            if model.loading {
                DhSpinner().frame(maxHeight: .infinity)
            } else if model.loadFailed {
                DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.load() } }
                    .frame(maxHeight: .infinity)
            } else {
                form
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, onDiscard: onClose)
        .task { await model.start() }
        .onChange(of: model.done) { _, d in if let d { onDone(d) } }
        .sheet(isPresented: Binding(get: { model.schedulePreview != nil }, set: { if !$0 { model.dismissPreview() } })) {
            if let impact = model.schedulePreview {
                ScheduleImpactSheet(impact: impact, onConfirm: { Task { await model.confirmSchedule() } }, onClose: model.dismissPreview)
                    .presentationDetents([.medium, .large])
                    .presentationBackground(colors.surface)
            }
        }
        .sheet(isPresented: Binding(get: { model.feePreview != nil }, set: { if !$0 { model.dismissPreview() } })) {
            if let change = model.feePreview {
                FeeImpactSheet(change: change, clearOverrides: $model.clearOverrides, onConfirm: { Task { await model.confirmFee() } }, onClose: model.dismissPreview)
                    .presentationDetents([.medium, .large])
                    .presentationBackground(colors.surface)
            }
        }
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
    }

    private var form: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    let section = model.section
                    if section == nil || section == .info { InfoBlock(model: model) }
                    if section == nil || section == .schedule { ScheduleBlock(model: model) }
                    if section == nil || section == .fee { FeeBlock(model: model) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom) {
                DhBottomActionBar {
                    DhPrimaryButton(
                        title: submitTitle,
                        isLoading: model.saving,
                        identifier: "classForm.submit"
                    ) {
                        Task {
                            if await !model.save() { scrollToFirstError(proxy) }
                        }
                    }
                }
            }
        }
    }

    private var submitTitle: LocalizedStringKey {
        switch model.section {
        case .schedule, .fee: "classForm.review"
        case .info: "classForm.save"
        case nil: model.editing ? "classForm.save" : "classForm.create"
        }
    }

    /// Khối, Ngày kết thúc nằm cùng hàng với Môn, Ngày bắt đầu: cuộn tới hàng đó.
    private func scrollToFirstError(_ proxy: ScrollViewProxy) {
        guard let first = formErrors(model.fields, section: model.section).first else { return }
        let target: FormError = switch first {
        case .grade: .subject
        case .endDate: .startDate
        default: first
        }
        withAnimation { proxy.scrollTo(target, anchor: .top) }
    }
}

extension View {
    /// Hỏi trước khi bỏ những gì vừa nhập (Figma J07); dùng ở form lớp và thêm học sinh.
    func discardChangesAlert(isPresented: Binding<Bool>, onDiscard: @escaping () -> Void) -> some View {
        alert("discardChanges.title", isPresented: isPresented) {
            Button("discardChanges.keep", role: .cancel) {}
            Button("discardChanges.confirm", role: .destructive, action: onDiscard)
        } message: {
            Text("discardChanges.body")
        }
    }
}

/// Dialog xác nhận lưu trữ lớp (Figma I13), mở từ tab Cài đặt.
struct ArchiveDialog: View {
    let name: String
    let onDismiss: () -> Void
    let onConfirm: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhDialog(onDismiss: onDismiss) {
            Text("classArchive.title \(name)").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
            Text("classArchive.body").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSecondaryButton(title: "classArchive.later", identifier: "classArchive.later", action: onDismiss)
                DhPrimaryButton(title: "classArchive.confirm", identifier: "classArchive.confirm", action: onConfirm)
            }
            .padding(.top, TeachHubTokens.Dimens.spacingInline)
        }
    }
}

// MARK: - Thành phần form (Figma Inputs/Text Field, nhãn trên ô)

struct SectionTitle: View {
    let key: LocalizedStringKey
    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(key)
            .textCase(.uppercase)
            .dhText(TeachHubTokens.Typo.section)
            .foregroundStyle(colors.onSurfaceVariant)
            .padding(.top, TeachHubTokens.Dimens.spacingInline)
    }
}

/// Nhãn trên ô; dưới ô là dòng lỗi (icon + chữ đỏ) rồi tới dòng gợi ý (I07 giữ cả hai).
struct FormField<Content: View>: View {
    let label: LocalizedStringKey
    var required = false
    var error: FormError?
    var helper: LocalizedStringKey?
    @ViewBuilder let content: () -> Content

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            (required ? Text(label) + Text(verbatim: " *") : Text(label))
                .dhText(TeachHubTokens.Typo.label)
                .foregroundStyle(colors.onSurface)
            content()
            if let error {
                HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                    Image(systemName: "exclamationmark.circle").font(.system(size: 14))
                    Text(errorKey(error)).dhText(TeachHubTokens.Typo.caption)
                }
                .foregroundStyle(colors.error)
            }
            if let helper {
                Text(helper).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Ô chọn (Select, Figma I05): chạm mở bộ chọn; icon đầu tùy chọn (lịch cho ô ngày) và mũi tên xuống.
struct SelectBox: View {
    let value: String?
    var placeholder: LocalizedStringKey?
    var invalid = false
    /// Ký hiệu SF dẫn trước giá trị.
    var icon: String?

    @Environment(\.dhColors) private var colors
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        HStack(spacing: 6) {
            if let icon {
                Image(systemName: icon).font(.system(size: 18)).foregroundStyle(colors.onSurfaceVariant)
            }
            Group {
                if let value {
                    Text(value).foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
                } else if let placeholder {
                    Text(placeholder).foregroundStyle(colors.placeholder)
                }
            }
            .dhText(TeachHubTokens.Typo.body)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            Spacer(minLength: 0)
            Image(systemName: "chevron.down").foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
        .frame(maxWidth: .infinity, minHeight: 48)
        .background(isEnabled ? colors.surface : colors.surfaceContainerLow, in: shape)
        .overlay(shape.stroke(invalid ? colors.error : isEnabled ? colors.outline : colors.outlineVariant))
        .contentShape(shape)
    }
}

private struct MenuSelect: View {
    let value: String?
    var placeholder: LocalizedStringKey?
    var invalid = false
    let options: [String]
    let onPick: (Int) -> Void

    var body: some View {
        Menu {
            ForEach(options.indices, id: \.self) { i in Button(options[i]) { onPick(i) } }
        } label: {
            SelectBox(value: value, placeholder: placeholder, invalid: invalid)
        }
    }
}

/// Ô ngày: chạm mở bánh xe/lịch trong sheet với Hủy · Bỏ chọn (nếu xóa được) · Chọn.
struct DateSelect: View {
    let date: Date?
    var invalid = false
    var minDate: Date?
    /// Ngày mở sẵn khi chưa chọn.
    let fallback: Date
    var onClear: (() -> Void)?
    var placeholder: LocalizedStringKey = "classForm.dateHint"
    let onPick: (Date) -> Void

    @State private var open = false
    @State private var draft = Date.now
    @Environment(\.dhColors) private var colors

    var body: some View {
        Button {
            draft = date ?? fallback
            open = true
        } label: {
            SelectBox(value: date.map(dmyFormat.string), placeholder: placeholder, invalid: invalid, icon: "calendar")
        }
        .buttonStyle(.plain)
        .sheet(isPresented: $open) {
            VStack(spacing: 0) {
                HStack {
                    Button { open = false } label: { Text("cancel").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                    Spacer()
                    if let onClear {
                        Button {
                            onClear()
                            open = false
                        } label: { Text("date.clear").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                        Spacer()
                    }
                    Button {
                        onPick(Calendar(identifier: .gregorian).startOfDay(for: draft))
                        open = false
                    } label: { Text("ok").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                }
                .frame(minHeight: 44)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                .padding(.top, TeachHubTokens.Dimens.spacingControl)
                DatePicker("classForm.dateHint", selection: $draft, in: (minDate ?? .distantPast)..., displayedComponents: .date)
                    .datePickerStyle(.graphical)
                    .labelsHidden()
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
                    .environment(\.locale, Locale(identifier: "vi_VN"))
                Spacer(minLength: 0)
            }
            .presentationDetents([.height(460)])
            .presentationBackground(colors.surface)
        }
    }
}

// MARK: - Khối Thông tin lớp (I05, I07)

private struct InfoBlock: View {
    @Bindable var model: ClassFormModel

    @Environment(\.dhColors) private var colors

    private var f: ClassFields { model.fields }

    private func invalid(_ e: FormError) -> Bool { model.errors.contains(e) }
    private func error(_ e: FormError) -> FormError? { invalid(e) ? e : nil }

    private func text(_ path: WritableKeyPath<ClassFields, String>, max: Int, digitsOnly: Bool = false) -> Binding<String> {
        Binding(
            get: { model.fields[keyPath: path] },
            set: { v in
                let s = digitsOnly ? v.filter { $0.isASCII && $0.isNumber } : v
                model.fields[keyPath: path] = String(s.prefix(max))
            }
        )
    }

    var body: some View {
        SectionTitle(key: "classForm.sectionInfo")
        FormField(label: "classForm.name", required: true, error: error(.name)) {
            DhTextField(label: nil, text: text(\.name, max: 120), prompt: "classForm.nameHint", identifier: "classForm.name", invalid: invalid(.name))
        }
        .id(FormError.name)
        HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent) {
            FormField(label: "classForm.subject", required: true, error: error(.subject)) {
                MenuSelect(
                    value: f.subject.isEmpty ? nil : f.subject,
                    placeholder: "onboarding.subjectHint",
                    invalid: invalid(.subject),
                    options: subjects
                ) { model.fields.subject = subjects[$0] }
            }
            FormField(label: "classForm.grade", required: true, error: error(.grade)) {
                MenuSelect(
                    value: f.grade.map(String.init),
                    placeholder: "onboarding.gradeHint",
                    invalid: invalid(.grade),
                    options: (1...12).map(String.init)
                ) { model.fields.grade = $0 + 1 }
            }
        }
        .id(FormError.subject)
        FormField(label: "classForm.mode", required: true) {
            DhSegmented(
                options: [String(localized: "classes.mode.offline"), String(localized: "classes.mode.online")],
                selectedIndex: f.online ? 1 : 0,
                onSelect: { model.fields.online = $0 == 1 }
            )
        }
        if !f.online {
            FormField(label: "classForm.location", required: true, error: error(.location), helper: "classForm.locationHelper") {
                DhTextField(
                    label: nil,
                    text: text(\.location, max: 200),
                    prompt: "classForm.locationHint",
                    identifier: "classForm.location",
                    invalid: invalid(.location)
                )
            }
            .id(FormError.location)
        }
        FormField(label: "classForm.capacity", error: error(.capacity)) {
            DhTextField(
                label: nil,
                text: text(\.capacity, max: 3, digitsOnly: true),
                identifier: "classForm.capacity",
                invalid: invalid(.capacity)
            )
            .keyboardType(.numberPad)
        }
        .id(FormError.capacity)
        HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent) {
            FormField(
                label: "classForm.start",
                required: true,
                error: error(.startDate),
                helper: model.startLocked ? "classForm.startLocked" : nil
            ) {
                // Lớp đã bắt đầu từ trước vẫn giữ được ngày cũ: không chặn ngày quá khứ.
                DateSelect(
                    date: f.startDate,
                    invalid: invalid(.startDate),
                    fallback: Calendar(identifier: .gregorian).startOfDay(for: .now)
                ) { model.fields.startDate = $0 }
                .disabled(model.startLocked)
                .accessibilityIdentifier("classForm.startDate")
            }
            FormField(label: "classForm.end", error: error(.endDate)) {
                DateSelect(
                    date: f.endDate,
                    invalid: invalid(.endDate),
                    minDate: f.startDate,
                    fallback: Calendar.current.date(byAdding: .weekOfYear, value: 12, to: f.startDate ?? .now) ?? .now,
                    onClear: { model.fields.endDate = nil }
                ) { model.fields.endDate = $0 }
            }
        }
        .id(FormError.startDate)
        Text("classForm.endCaption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}

// MARK: - Khối Lịch học hằng tuần (I06, I08)

private struct ScheduleBlock: View {
    @Bindable var model: ClassFormModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        let f = model.fields
        SectionTitle(key: "classForm.sectionSchedule")
        ScheduleRowsEditor(
            rows: f.rows,
            minRows: 0,
            addTitle: "classForm.addRow",
            onChange: { model.updateRow($0, $1) },
            onAdd: { model.addRow() },
            onRemove: { model.removeRow($0) }
        )
        .id(FormError.rows)
        if model.errors.contains(.rows) {
            Text("classForm.errorRows").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
        }
        if let c = clashWith(f.rows, others: model.others, selfId: model.classId) {
            DhInfoBanner(
                title: "classForm.clash \(c.name)",
                description: String(
                    localized: "classForm.clashDetail \(weekdays[c.mine.weekday - 1]) \(span(c.mine.startTime, c.mine.durationMin)) \(span(c.theirs.startTime, c.theirs.durationMin))"
                ),
                warning: true
            )
        }
        preview(f)
    }

    /// Banner xem trước: buổi đầu tiên, kèm số buổi tới ngày kết thúc khi tạo lớp.
    @ViewBuilder
    private func preview(_ f: ClassFields) -> some View {
        let rules = rulesOf(f)
        if let start = f.startDate, !formErrors(f).contains(.rows), let first = firstSession(rules, start: start, today: .now) {
            let c = Calendar.current.dateComponents([.day, .month], from: first.date)
            let day = "\(weekdays[first.rule.weekday - 1]) \(c.day ?? 0)/\(c.month ?? 0)"
            let list = rules.map { "\(weekdays[$0.weekday - 1]) \($0.startTime)" }.joined(separator: " · ")
            DhInfoBanner(
                // J03: sửa lịch chỉ đổi từ buổi kế tiếp theo lịch mới.
                title: model.editing
                    ? "classForm.scheduleApplyFrom \(day)"
                    : "onboarding.firstSession \("\(day) · \(span(first.rule.startTime, first.rule.durationMin))")",
                description: model.editing
                    ? String(localized: "classForm.scheduleEditNote")
                    : f.endDate.map { String(localized: "classForm.previewEnd \(list) \(sessionCount(rules, start: start, end: $0)) \(dmyFormat.string(from: $0))") } ?? list
            )
        }
    }
}

// MARK: - Khối Học phí (I06, I09–I12)

private struct FeeBlock: View {
    @Bindable var model: ClassFormModel

    @Environment(\.dhColors) private var colors

    private static let options: [(type: String, label: LocalizedStringKey)] = [
        (FeeTypes.perSession, "feeType.perSession"),
        (FeeTypes.monthly, "feeType.monthly"),
        (FeeTypes.course, "feeType.course"),
    ]
    private static let maxInstallments = 12

    private var amountBinding: Binding<String> {
        Binding(
            get: { thousands(model.fields.amount) },
            set: { model.fields.amount = String($0.filter { $0.isASCII && $0.isNumber }.prefix(10)) }
        )
    }

    private var amountLabel: LocalizedStringKey {
        switch model.fields.feeType {
        case FeeTypes.monthly: "onboarding.feeAmountMonthly"
        case FeeTypes.course: "classForm.feeCourseTotal"
        default: "classForm.feePerSession"
        }
    }

    private var amountHelper: LocalizedStringKey? {
        switch model.fields.feeType {
        case FeeTypes.monthly: "classForm.feeMonthlyHelper"
        case FeeTypes.perSession: "classForm.feePerSessionHelper"
        default: nil
        }
    }

    var body: some View {
        let f = model.fields
        SectionTitle(key: "classForm.sectionFee")
        if model.editing {
            DhInfoBanner(title: "classForm.feeEditTitle", description: String(localized: "classForm.feeEditBody"))
        }
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text("classForm.feeHow").dhText(TeachHubTokens.Typo.label).foregroundStyle(colors.onSurface)
            ForEach(Self.options, id: \.type) { option in
                Button { model.fields.feeType = option.type } label: {
                    HStack(spacing: TeachHubTokens.Dimens.spacingPage) {
                        DhRadio(selected: f.feeType == option.type)
                        Text(option.label).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                        Spacer(minLength: 0)
                    }
                    .padding(.leading, TeachHubTokens.Dimens.spacingContent)
                    .frame(minHeight: 48)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(f.feeType == option.type ? [.isSelected] : [])
            }
        }
        FormField(
            label: amountLabel,
            error: model.errors.contains(.amount) ? .amount : nil,
            helper: amountHelper
        ) {
            DhTextField(
                label: nil,
                text: amountBinding,
                prompt: "0",
                identifier: "classForm.amount",
                suffix: "đ",
                invalid: model.errors.contains(.amount)
            )
            .keyboardType(.numberPad)
        }
        .id(FormError.amount)
        switch f.feeType {
        case FeeTypes.perSession:
            SectionTitle(key: "classForm.absenceRules")
            DhCard {
                SwitchRow(title: "classForm.chargeExcused", subtitle: "classForm.chargeExcusedSub", isOn: $model.fields.chargeExcused)
                Rectangle().fill(colors.surfaceContainerLow).frame(height: 1)
                SwitchRow(title: "classForm.chargeUnexcused", subtitle: "classForm.chargeUnexcusedSub", isOn: $model.fields.chargeUnexcused)
            }
            Text("classForm.absenceCaption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        case FeeTypes.monthly:
            SectionTitle(key: "classForm.onCancel")
            DhCard {
                SwitchRow(title: "classForm.deductCancelled", subtitle: "classForm.deductCancelledSub", isOn: $model.fields.deductCancelled)
            }
        default:
            let per = parseVnd(f.amount).map { formatVnd($0 / f.installments) }
            FormField(
                label: "classForm.installments",
                error: model.errors.contains(.courseNeedsSchedule) ? .courseNeedsSchedule : nil,
                helper: per.map { "classForm.installmentsEach \($0)" }
            ) {
                MenuSelect(
                    value: String(localized: "classForm.installmentsValue \(f.installments)"),
                    options: (1...Self.maxInstallments).map { String(localized: "classForm.installmentsValue \($0)") }
                ) { model.fields.installments = $0 + 1 }
            }
            .id(FormError.courseNeedsSchedule)
        }
    }
}

struct SwitchRow: View {
    let title: LocalizedStringKey
    let subtitle: LocalizedStringKey
    @Binding var isOn: Bool

    @Environment(\.dhColors) private var colors

    var body: some View {
        Toggle(isOn: $isOn) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
        }
        .toggleStyle(DhSwitchStyle(colors: colors))
        .frame(minHeight: 44)
    }
}
