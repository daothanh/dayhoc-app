import SwiftUI

/// "Trước hạn 1 ngày" | "Đúng ngày đến hạn" | "Quá hạn 3 ngày".
private func offsetText(_ offset: Int) -> String {
    if offset < 0 { return String(localized: "dunning.before \(-offset)") }
    if offset == 0 { return String(localized: "dunning.dueDay") }
    return String(localized: "dunning.after \(offset)")
}

/// "21:30 đến 07:00 hôm sau" | "12:00 đến 13:30".
func quietRange(_ q: QuietHoursDTO) -> String {
    String(localized: overnight(q) ? "quiet.rangeOvernight \(q.start) \(q.end)" : "quiet.range \(q.start) \(q.end)")
}

private struct Caption: View {
    let text: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}

/// Vì sao chưa lưu được, trên nút Lưu của T18, T19.
private struct SaveHint: View {
    let online: Bool
    let error: SettingSaveError?

    @Environment(\.dhColors) private var colors

    var body: some View {
        if !online {
            Caption(text: String(localized: "settings.offlineBody"))
        } else if let error {
            let text = switch error {
            case .unknown: String(localized: "settings.errorUnknown")
            case .rateLimited: String(localized: "fees.error.rate")
            case .failed: String(localized: "settings.errorFailed")
            }
            Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error).announced(text)
        }
    }
}

// --- T18: nhắc nợ tự động (V18–V21) ---

struct DunningScreen: View {
    let model: SettingModel<DunningSettingsDTO>
    let preview: DunningPreviewModel
    let online: Bool
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var adding = false
    @State private var confirmOff = false
    @State private var leaving = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        let s = model.state
        VStack(spacing: 0) {
            DhAppBar(title: "debt.autoDunning", onBack: back, leading: { EmptyView() }, trailing: { EmptyView() })
            if !online { DhOfflineBanner(title: "today.offline.title", description: "settings.offlineBody") }
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if let draft = s.draft {
                        content(draft: draft, state: s)
                    } else if s.failed {
                        DhEmptyState(title: "settings.loadFailed", description: String(localized: "debts.checkNetwork"), actionTitle: "retry", illustration: .error) {
                            Task { await model.refresh() }
                        }
                    } else {
                        ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
        .safeAreaInset(edge: .bottom) { if !s.failed { bottomBar(s) } }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .task { await model.refresh() }
        .reportUnsaved(s.dirty, saving: s.saving, s.unsure ? .sent : .form)
        .onChange(of: s.done) { _, done in
            guard let done else { return }
            onMessage(String(localized: done.enabled ? "dunning.saved" : "dunning.savedOff"))
            model.doneShown()
        }
        .overlay {
            if leaving {
                TextDialog(
                    title: String(localized: "discardChanges.title"),
                    text: String(localized: s.unsure ? "discardChanges.sentBody" : "discardChanges.body"),
                    stay: "discardChanges.keep", onStay: { leaving = false },
                    confirm: "discardChanges.confirm", onConfirm: { leaving = false; onBack() }
                )
            }
        }
        .overlay {
            if confirmOff {
                TextDialog(
                    title: String(localized: "dunning.offTitle"),
                    text: String(localized: "dunning.offBody"),
                    stay: "dunning.offKeep", onStay: { confirmOff = false; model.setEnabled(true) },
                    confirm: "dunning.offConfirm", onConfirm: { confirmOff = false; Task { await model.save() } }
                )
            }
        }
        .sheet(isPresented: $adding) {
            AddOffsetSheet(offsets: model.state.draft?.offsetsDays ?? [], onAdd: { model.add($0) }, onDismiss: { adding = false })
                .presentationDetents([.medium, .large])
                .presentationBackground(colors.surface)
        }
        .sheet(item: Binding(get: { preview.preview }, set: { if $0 == nil { preview.close() } })) { p in
            PreviewSheet(
                state: p, onRetry: { preview.open(p.offset) }, onDismiss: { preview.close() }
            )
            .presentationDetents([.medium, .large])
            .presentationBackground(colors.surface)
        }
    }

    private func back() {
        let s = model.state
        if s.saving { return }
        if s.dirty { leaving = true } else { onBack() }
    }

    @ViewBuilder private func content(draft: DunningSettingsDTO, state: SettingState<DunningSettingsDTO>) -> some View {
        let enabled = !state.saving
        DhListGroup {
            SettingToggleRow(title: "debt.autoDunning", subtitle: "dunning.scope", on: draft.enabled, enabled: enabled) { on in
                model.setEnabled(on)
            }
        }
        if draft.enabled {
            Offsets(offsets: draft.offsetsDays, enabled: enabled, onPreview: { preview.open($0) }, onRemove: { model.remove($0) }, onAdd: { adding = true })
        }
        let wasOn = enabledOnServer(state)
        let (title, body, warning): (LocalizedStringKey, String, Bool) = {
            if draft.enabled && wasOn { return ("dunning.bannerTitle", String(localized: "dunning.bannerBody"), false) }
            if draft.enabled { return ("dunning.bannerOnTitle", String(localized: "dunning.bannerOnBody"), false) }
            if wasOn { return ("dunning.bannerOffTitle", String(localized: "dunning.bannerOffBody"), true) }
            return ("dunning.bannerStillOffTitle", String(localized: "dunning.bannerStillOffBody"), false)
        }()
        DhInfoBanner(title: title, description: body, warning: warning)
    }

    private func bottomBar(_ s: SettingState<DunningSettingsDTO>) -> some View {
        DhBottomActionBar {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                SaveHint(online: online, error: s.error)
                DhPrimaryButton(title: "classForm.save", loadingTitle: "payout.saving", isLoading: s.saving, identifier: "settings.save") {
                    if s.saved?.enabled == true && s.draft?.enabled == false {
                        confirmOff = true
                    } else {
                        Task { await model.save() }
                    }
                }
                .disabled(!online || s.draft == nil || !s.dirty)
            }
        }
    }
}

private struct SettingToggleRow: View {
    let title: LocalizedStringKey
    let subtitle: LocalizedStringKey
    let on: Bool
    let enabled: Bool
    let onChange: (Bool) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text(subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Toggle("", isOn: Binding(get: { on }, set: { onChange($0) }))
                .labelsHidden()
                .toggleStyle(DhSwitchStyle(colors: colors))
                .fixedSize()
                .disabled(!enabled)
                .accessibilityLabel(Text(title))
                .accessibilityHint(Text(subtitle))
                .accessibilityIdentifier("settings.toggle")
        }
        .padding(TeachHubTokens.Dimens.spacingControl)
        .contentShape(Rectangle())
        .onTapGesture { if enabled { onChange(!on) } }
    }
}

private struct Offsets: View {
    let offsets: [Int]
    let enabled: Bool
    let onPreview: (Int) -> Void
    let onRemove: (Int) -> Void
    let onAdd: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        SectionLabel(key: "dunning.offsets \(offsets.count) \(maxOffsets)")
        DhListGroup {
            ForEach(offsets, id: \.self) { offset in
                let title = offsetText(offset)
                DhListRow(title: LocalizedStringKey(title), onTap: { if enabled { onPreview(offset) } }) {
                    if offsets.count > 1 {
                        DhIconButton(icon: "ic_close", label: "dunning.remove \(title)", action: { onRemove(offset) })
                    } else {
                        EmptyView()
                    }
                }
            }
        }
        Caption(text: String(localized: "dunning.offsetsHint"))
        if offsets.count == 1 { Caption(text: String(localized: "dunning.min")) }
        if offsets.count < maxOffsets {
            DhTextButton(title: "dunning.add", action: onAdd).disabled(!enabled)
        } else {
            Caption(text: String(localized: "dunning.max"))
        }
    }
}

/// T18a: chỉ đưa mốc vào form, chưa lưu.
private struct AddOffsetSheet: View {
    let offsets: [Int]
    let onAdd: (Int) -> Void
    let onDismiss: () -> Void

    @State private var side = OffsetSide.after
    @State private var days = ""
    @State private var problem: OffsetProblem?
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "dunning.addTitle", onClose: onDismiss)
            DhSegmented(
                options: [String(localized: "dunning.sideBefore"), String(localized: "dunning.sideDue"), String(localized: "dunning.sideAfter")],
                selectedIndex: sideIndex,
                onSelect: { side = side(for: $0); problem = nil }
            )
            if side == .dueDay {
                if let problemText { Text(verbatim: problemText).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error) }
            } else {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                    Text(verbatim: String(localized: "dunning.days") + " *").dhText(TeachHubTokens.Typo.label).foregroundStyle(colors.onSurface)
                    DhTextField(
                        label: nil,
                        text: Binding(get: { days }, set: { days = String($0.filter(\.isNumber).prefix(2)); problem = nil }),
                        error: problemText.map { LocalizedStringKey($0) },
                        identifier: "dunning.days",
                        invalid: problem != nil,
                        spokenLabel: "dunning.days"
                    )
                    .keyboardType(.numberPad)
                }
            }
            DhPrimaryButton(title: "dunning.addConfirm") { submit() }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
    }

    private var sideIndex: Int {
        switch side {
        case .before: 0
        case .dueDay: 1
        case .after: 2
        }
    }

    private func side(for index: Int) -> OffsetSide {
        switch index {
        case 0: .before
        case 1: .dueDay
        default: .after
        }
    }

    private var problemText: String? {
        switch problem {
        case nil: nil
        case .beforeRange: String(localized: "dunning.daysRange \(beforeMaxDays)")
        case .afterRange: String(localized: "dunning.daysRange \(afterMaxDays)")
        case .duplicate: String(localized: side == .dueDay ? "dunning.duplicateDue" : "dunning.duplicate")
        }
    }

    private func submit() {
        switch offsetInput(side, days, offsets) {
        case .bad(let p): problem = p
        case .ok(let offset):
            onAdd(offset)
            onDismiss()
        }
    }
}

/// T18b: nội dung email do server dựng.
private struct PreviewSheet: View {
    let state: PreviewState
    let onRetry: () -> Void
    let onDismiss: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "dunning.previewTitle \(offsetText(state.offset))", onClose: onDismiss)
            Caption(text: String(localized: "dunning.previewSample"))
            if let body = state.body {
                DhCard {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                        Caption(text: String(localized: "dunning.previewEmail"))
                        Text(body.title).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                        Text(body.body).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    }
                }
            } else if state.failed {
                HStack {
                    Caption(text: String(localized: "dunning.previewFailed"))
                    Spacer()
                    DhTextButton(title: "retry", action: onRetry)
                }
            } else {
                DhSkeletonText()
            }
            Caption(text: String(localized: "dunning.previewNote"))
            DhSecondaryButton(title: "classForm.close", action: onDismiss)
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
    }
}

// --- T19: giờ yên lặng (V22) ---

private enum QuietField: Identifiable { case start, end; var id: Self { self } }

struct QuietHoursScreen: View {
    let model: SettingModel<QuietHoursDTO>
    let online: Bool
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var picking: QuietField?
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var leaving = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        let s = model.state
        VStack(spacing: 0) {
            DhAppBar(title: "quiet.title", onBack: back, leading: { EmptyView() }, trailing: { EmptyView() })
            if !online { DhOfflineBanner(title: "today.offline.title", description: "settings.offlineBody") }
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if let draft = s.draft {
                        content(draft: draft, state: s)
                    } else if s.failed {
                        DhEmptyState(title: "settings.loadFailed", description: String(localized: "debts.checkNetwork"), actionTitle: "retry", illustration: .error) {
                            Task { await model.refresh() }
                        }
                    } else {
                        ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
        .safeAreaInset(edge: .bottom) { if !s.failed { bottomBar(s) } }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .task { await model.refresh() }
        .reportUnsaved(s.dirty, saving: s.saving, s.unsure ? .sent : .form)
        .onChange(of: s.done) { _, done in
            guard done != nil else { return }
            onMessage(String(localized: "quiet.saved"))
            model.doneShown()
        }
        .overlay {
            if leaving {
                TextDialog(
                    title: String(localized: "discardChanges.title"),
                    text: String(localized: s.unsure ? "discardChanges.sentBody" : "discardChanges.body"),
                    stay: "discardChanges.keep", onStay: { leaving = false },
                    confirm: "discardChanges.confirm", onConfirm: { leaving = false; onBack() }
                )
            }
        }
        .sheet(item: $picking) { field in
            TimeSheet(initial: field == .start ? model.state.draft?.start : model.state.draft?.end) { time in
                model.edit { var c = $0; if field == .start { c.start = time } else { c.end = time }; return c }
            } onDismiss: { picking = nil }
        }
    }

    private func back() {
        let s = model.state
        if s.saving { return }
        if s.dirty { leaving = true } else { onBack() }
    }

    @ViewBuilder private func content(draft: QuietHoursDTO, state: SettingState<QuietHoursDTO>) -> some View {
        let same = quietMinutes(draft) == 0
        let enabled = !state.saving
        Text("quiet.intro").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
        // Chữ lớn: hai ô giờ xếp dọc.
        let fields = typeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent))
            : AnyLayout(HStackLayout(alignment: .top, spacing: TeachHubTokens.Dimens.spacingContent))
        fields {
            QuietTimeField(label: String(localized: "quiet.start"), value: draft.start, enabled: enabled) { picking = .start }
            QuietTimeField(label: String(localized: "quiet.end"), value: draft.end, error: same ? String(localized: "quiet.same") : nil, enabled: enabled) { picking = .end }
        }
        if !same {
            let minutes = quietMinutes(draft)
            let length = [
                (minutes / 60) > 0 ? String(localized: "quiet.hours \(minutes / 60)") : nil,
                (minutes % 60) > 0 ? String(localized: "quiet.minutes \(minutes % 60)") : nil,
            ].compactMap { $0 }.joined(separator: " ")
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                Caption(text: String(localized: overnight(draft) ? "quiet.summaryOvernight \(draft.start) \(draft.end) \(length)" : "quiet.summary \(draft.start) \(draft.end) \(length)"))
                if holdsDunning(draft) { Caption(text: String(localized: "quiet.holdsDunning \(draft.end)")) }
            }
        }
        SectionLabel(key: "quiet.stillSent")
        DhListGroup {
            DhListRow(title: "quiet.sentAbsent") { EmptyView() }
            DhListRow(title: "quiet.sentChange") { EmptyView() }
        }
        DhInfoBanner(title: "quiet.bannerTitle", description: String(localized: "quiet.bannerBody"))
    }

    private func bottomBar(_ s: SettingState<QuietHoursDTO>) -> some View {
        DhBottomActionBar {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                SaveHint(online: online, error: s.error)
                DhPrimaryButton(title: "classForm.save", loadingTitle: "payout.saving", isLoading: s.saving, identifier: "settings.save") {
                    Task { await model.save() }
                }
                .disabled(!online || s.draft == nil || !s.dirty || !(s.draft.map { quietMinutes($0) > 0 } ?? false))
            }
        }
    }
}

private struct QuietTimeField: View {
    let label: String
    let value: String
    var error: String?
    var enabled = true
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text(verbatim: label).dhText(TeachHubTokens.Typo.label).foregroundStyle(colors.onSurface)
            Button(action: onTap) {
                HStack(spacing: 4) {
                    Image("ic_clock").resizable().frame(width: 20, height: 20).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: value).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface).lineLimit(1)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 8)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(colors.surface, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius))
                .overlay(
                    RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
                        .stroke(error != nil ? colors.error : colors.outline, lineWidth: 1.5)
                )
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!enabled)
            .accessibilityLabel(Text(verbatim: "\(label), \(value)"))
            if let error {
                Text(verbatim: error).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct TimeSheet: View {
    let initial: String?
    let onPick: (String) -> Void
    let onDismiss: () -> Void

    @State private var draft = Date.now
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { onDismiss() } label: { Text("cancel").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                Spacer()
                Button {
                    let c = Calendar.current.dateComponents([.hour, .minute], from: draft)
                    onPick(hhmm((c.hour ?? 0) * 60 + (c.minute ?? 0)))
                    onDismiss()
                } label: { Text("ok").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
            }
            .frame(minHeight: 44)
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.top, 8)
            DatePicker("quiet.title", selection: $draft, displayedComponents: .hourAndMinute)
                .datePickerStyle(.wheel)
                .labelsHidden()
                .environment(\.locale, Locale(identifier: "vi_VN"))
        }
        .presentationDetents([.height(300)])
        .presentationBackground(colors.surface)
        .onAppear {
            let m = initial.map(minutesOf) ?? 0
            draft = Calendar.current.date(bySettingHour: m / 60, minute: m % 60, second: 0, of: .now) ?? .now
        }
    }
}

// MARK: - Host

/// Giữ model suốt đời của màn đẩy T18.
struct DunningHost: View {
    private let app: AppModel
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var model: SettingModel<DunningSettingsDTO>
    @State private var preview: DunningPreviewModel
    @State private var online: Bool

    init(app: AppModel, onBack: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        self.onBack = onBack
        self.onMessage = onMessage
        let source = SettingsAPI(api: app.api)
        _model = State(initialValue: SettingModel(
            load: { try await sorted(source.dunning()) },
            save: { try await sorted(source.putDunning($0)) }
        ))
        _preview = State(initialValue: DunningPreviewModel { try await source.dunningPreview(offsetDays: $0) })
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        DunningScreen(model: model, preview: preview, online: online, onBack: onBack, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
    }
}

/// Giữ model suốt đời của màn đẩy T19.
struct QuietHoursHost: View {
    private let app: AppModel
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var model: SettingModel<QuietHoursDTO>
    @State private var online: Bool

    init(app: AppModel, onBack: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        self.onBack = onBack
        self.onMessage = onMessage
        let source = SettingsAPI(api: app.api)
        _model = State(initialValue: SettingModel(
            load: { try await checked(source.quietHours()) },
            save: { try await checked(source.putQuietHours($0)) }
        ))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        QuietHoursScreen(model: model, online: online, onBack: onBack, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
    }
}
