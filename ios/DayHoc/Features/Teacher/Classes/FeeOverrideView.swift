import SwiftUI

/// Màn đẩy [T07e] Học phí riêng đang mở. Mỗi lần mở là một `id` mới (model mới).
struct FeeOverrideRoute: Identifiable, Hashable {
    let id = UUID()
    let enrollmentId: String
}

/// Giữ `FeeOverrideModel` suốt đời của màn.
struct FeeOverrideHost: View {
    let app: AppModel
    let onClose: () -> Void
    let onDone: (EditResult) -> Void
    @State private var model: FeeOverrideModel
    @State private var online: Bool

    init(app: AppModel, studentId: String, route: FeeOverrideRoute, onClose: @escaping () -> Void, onDone: @escaping (EditResult) -> Void) {
        self.app = app
        self.onClose = onClose
        self.onDone = onDone
        _model = State(initialValue: FeeOverrideModel(source: ClassesAPI(api: app.api), studentId: studentId, enrollmentId: route.enrollmentId))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        FeeOverrideView(model: model, online: online, onClose: onClose, onDone: onDone)
            .trackOnline(app.connectivity, $online)
            .task { if model.base == nil && !model.failed { await model.load() } }
    }
}

/// [T07e] Học phí riêng của em ở một lớp (Figma W03–W05). Chỉ gửi khi bấm Lưu ở sheet xác nhận.
struct FeeOverrideView: View {
    @Bindable var model: FeeOverrideModel
    let online: Bool
    let onClose: () -> Void
    let onDone: (EditResult) -> Void

    @State private var confirmDiscard = false
    @State private var leavingUnsure = false
    @FocusState private var amountFocused: Bool
    @Environment(\.dhColors) private var colors

    private func close() {
        if model.saving || model.result != nil { return }
        amountFocused = false
        if model.unsure { leavingUnsure = true } else if model.unsaved { confirmDiscard = true } else { onClose() }
    }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.studentName.isEmpty ? String(localized: "feeOverride.row") : String(localized: "feeOverride.title \(model.studentName)"),
                onBack: close, backIcon: "ic_close", backLabel: "classForm.close",
                leading: { EmptyView() }, trailing: { EmptyView() }
            )
            if !online { DhOfflineBanner(title: "today.offline.title", description: "studentEdit.offline") }
            form
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: $confirmDiscard, onDiscard: onClose)
        .overlay {
            if leavingUnsure {
                TextDialog(
                    title: String(localized: "studentEdit.leaveTitle"), text: String(localized: "studentEdit.leaveBody"),
                    stay: "studentEdit.leaveStay", onStay: { leavingUnsure = false }, confirm: "studentEdit.leaveConfirm",
                    onConfirm: {
                        leavingUnsure = false
                        onDone(.unknown)
                    }
                )
            }
        }
        .sheet(isPresented: Binding(get: { model.adding != nil }, set: { if !$0 { model.closeDiscount() } })) { discountSheet }
        .sheet(isPresented: Binding(get: { model.preview != nil }, set: { if !$0 { model.dismissPreview() } })) {
            if let p = model.preview { confirmSheet(p).interactiveDismissDisabled(model.saving) }
        }
        .reportUnsaved(model.unsaved, saving: model.saving, model.unsure ? .sent : .form)
        .onChange(of: model.result) { _, r in if let r { onDone(r) } }
    }

    private var form: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) { content }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: model.showErrors) { _, show in
                guard show, model.base != nil else { return }
                withAnimation { proxy.scrollTo("amount", anchor: .center) }
                amountFocused = true
            }
            .safeAreaInset(edge: .bottom) {
                if !model.failed { bottomBar }
            }
        }
    }

    @ViewBuilder private var content: some View {
        if model.failed {
            DhEmptyState(title: "feeOverride.loadFailed", actionTitle: "retry") { Task { await model.load() } }
        } else if let base = model.base {
            fields(base)
        } else {
            ForEach(0..<4, id: \.self) { _ in DhSkeletonRow() }.accessibilityHidden(true)
        }
    }

    private func amountLabel() -> LocalizedStringKey {
        switch model.base?.feeType {
        case FeeTypes.monthly: "feeOverride.amountMonthly"
        case FeeTypes.course: "feeOverride.amountCourse"
        default: "feeOverride.amountPerSession"
        }
    }

    @ViewBuilder private func fields(_ base: StudentProfileEnrollmentDTO) -> some View {
        let wrong = model.showErrors && feeAmountWrong(model.edit)
        let helper = String(localized: "feeOverride.amountHelper \(base.className) \(formatVnd(base.classFeeAmount ?? 0) + "/" + feeUnitText(base.feeType ?? FeeTypes.perSession))")
        DhMoneyField(
            label: amountLabel(),
            digits: { model.edit.amount },
            helper: "\(helper)",
            error: wrong ? "feeOverride.amountZero" : nil,
            identifier: "feeOverride.amount",
            onInput: { model.setAmount($0) }
        )
        .id("amount")
        .focused($amountFocused)
        .disabled(model.locked)

        if base.feeType == FeeTypes.perSession, let rules = base.classFeeRules {
            SectionLabel(key: "feeOverride.rules")
            DhCard {
                ruleRow("classForm.chargeExcused", own: model.edit.chargeExcused, classRule: rules.chargeExcused) { model.setChargeExcused($0) }
                Rectangle().fill(colors.surfaceContainerLow).frame(height: 1)
                ruleRow("classForm.chargeUnexcused", own: model.edit.chargeUnexcused, classRule: rules.chargeUnexcused) { model.setChargeUnexcused($0) }
            }
        }

        discounts(base)

        if let after = model.after, !(after.discounts ?? []).isEmpty {
            afterBlock(base, after)
        }
        if model.edit.custom {
            DhTextButton(title: "feeOverride.useClass") { model.useClassFee() }
                .disabled(model.locked)
        }
    }

    private func ruleRow(_ title: LocalizedStringKey, own: Bool?, classRule: Bool, set: @escaping (Bool) -> Void) -> some View {
        let on = own ?? classRule
        let sub: LocalizedStringKey = on == classRule
            ? (on ? "feeOverride.ruleClassOn" : "feeOverride.ruleClassOff")
            : (on ? "feeOverride.ruleOwnOn" : "feeOverride.ruleOwnOff")
        return Toggle(isOn: Binding(get: { on }, set: { set($0) })) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text(sub).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .multilineTextAlignment(.leading)
        }
        .toggleStyle(DhSwitchStyle(colors: colors))
        .padding(TeachHubTokens.Dimens.spacingControl)
        .frame(minHeight: 56)
        .background(colors.surface)
        .disabled(model.locked)
    }

    @ViewBuilder private func discounts(_ base: StudentProfileEnrollmentDTO) -> some View {
        let type = base.feeType ?? FeeTypes.perSession
        SectionLabel(key: "feeOverride.discounts \(model.edit.discounts.count) \(maxDiscounts)")
        if model.edit.discounts.isEmpty {
            Text("feeOverride.discountsNone").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
        } else {
            DhListGroup {
                ForEach(Array(model.edit.discounts.enumerated()), id: \.offset) { i, d in
                    DhListRow(title: "\(d.description ?? "")", subtitle: discountText(d, type: type)) {
                        DhTextButton(title: "feeOverride.discountRemove") { model.removeDiscount(i) }
                            .accessibilityLabel(Text("feeOverride.discountRemoveA11y \(d.description ?? "")"))
                            .disabled(model.locked)
                    }
                }
            }
        }
        if model.edit.discounts.count < maxDiscounts {
            DhTextButton(title: "feeOverride.discountAdd") { model.openDiscount() }
                .accessibilityIdentifier("feeOverride.discountAdd")
                .disabled(model.locked)
        } else {
            Text("feeOverride.discountsFull").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
    }

    private func discountText(_ d: FeeDiscountDTO, type: String) -> String? {
        if let percent = d.percent { return String(localized: "feeOverride.discountPercent \(percent)") }
        if let amount = d.amount { return String(localized: "feeOverride.discountAmount \(formatVnd(amount)) \(discountUnit(type))") }
        return nil
    }

    @ViewBuilder private func afterBlock(_ base: StudentProfileEnrollmentDTO, _ o: FeeOverrideDTO) -> some View {
        let a = feeAfter(base, o)
        let type = base.feeType ?? FeeTypes.perSession
        let perSession = type == FeeTypes.perSession
        let unitLabel: LocalizedStringKey = switch type {
        case FeeTypes.monthly: "feeOverride.afterMonthly"
        case FeeTypes.course: "feeOverride.afterInstallment"
        default: "feeOverride.afterPerSession"
        }
        let minus = (o.discounts ?? []).compactMap { d -> String? in
            if let percent = d.percent { return "\(percent)%" }
            if !perSession, let amount = d.amount { return formatVnd(amount) }
            return nil
        }
        SectionLabel(key: "feeOverride.after")
        DhListGroup {
            DhListRow(
                title: unitLabel,
                subtitle: minus.isEmpty ? nil : ([formatVnd(a.base)] + minus).joined(separator: " − ")
            ) {
                Text(verbatim: formatVnd(a.amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            }
            if a.monthlyOff > 0 {
                DhListRow(title: "feeOverride.monthlyOff \(formatVnd(a.monthlyOff))") { EmptyView() }
            }
        }
        if a.odd {
            Text("feeOverride.odd").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
        if a.free {
            DhInfoBanner(title: "feeOverride.freeTitle", description: String(localized: "feeOverride.freeBody"))
        }
    }

    private var bottomBar: some View {
        DhBottomActionBar {
            if model.readOnly {
                Text("classSettings.readOnly").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
            } else {
                VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                    if model.preview == nil { problemBanner }
                    DhPrimaryButton(
                        title: "classForm.review",
                        loadingTitle: "onboarding.saving",
                        isLoading: model.previewing,
                        identifier: "feeOverride.preview"
                    ) {
                        amountFocused = false
                        Task { await model.preview() }
                    }
                    .disabled(!model.canPreview || !online)
                }
            }
        }
    }

    @ViewBuilder private var problemBanner: some View {
        switch model.problem {
        case nil: EmptyView()
        case .conflict:
            DhInfoBanner(
                title: "\(String(localized: "feeOverride.conflict \(model.studentName)"))",
                actionTitle: "studentDunning.reload",
                onAction: { Task { await model.load() } },
                warning: true
            )
        case .previewFailed: banner(String(localized: "feeOverride.previewFailed"))
        case .unsure: banner(String(localized: "feeOverride.unsure"))
        case .rateLimited: banner(String(localized: "invite.rateLimited"))
        case .saveFailed: banner(String(localized: "feeOverride.saveFailed"))
        case .rejected(let message): banner(message)
        }
    }

    private func banner(_ text: String) -> some View {
        DhInfoBanner(title: "\(text)", warning: true)
            .announced(text)
    }

    // MARK: Sheet thêm giảm trừ (W04)

    private var discountSheet: some View {
        let d = model.adding ?? DiscountDraft()
        let course = model.base?.feeType == FeeTypes.course
        let valueError: LocalizedStringKey? = d.showErrors && d.valueWrong
            ? (d.percent ? "discount.percentError" : "discount.amountError") : nil
        return ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "discount.title", onClose: { model.closeDiscount() })
                DhTextField(
                    label: "discount.name",
                    text: Binding(get: { model.adding?.name ?? "" }, set: { model.setDiscountName($0) }),
                    helper: "discount.nameHelper",
                    error: d.showErrors && d.nameWrong ? "discount.nameError" : nil,
                    identifier: "discount.name"
                )
                .textInputAutocapitalization(.sentences)
                DhSegmented(
                    options: [String(localized: "discount.kindPercent"), String(localized: "discount.kindAmount")],
                    selectedIndex: d.percent ? 0 : 1
                ) { model.setDiscountPercent($0 == 0) }
                if d.percent {
                    DhTextField(
                        label: "discount.percent",
                        text: Binding(get: { model.adding?.value ?? "" }, set: { model.setDiscountValue($0) }),
                        error: valueError,
                        identifier: "discount.value",
                        suffix: "%"
                    )
                    .keyboardType(.numberPad)
                } else {
                    DhMoneyField(
                        label: course ? "discount.amountInstallment" : "discount.amountMonthly",
                        digits: { model.adding?.value ?? "" },
                        helper: course ? "discount.amountHelperInstallment" : "discount.amountHelperMonthly",
                        error: valueError,
                        identifier: "discount.value",
                        onInput: { model.setDiscountValue($0) }
                    )
                }
                DhPrimaryButton(title: "discount.title", identifier: "discount.add") { model.addDiscount() }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    // MARK: Sheet xác nhận (W05)

    private func confirmSheet(_ p: FeePreview) -> some View {
        let base = model.base
        let change = base.map { feeChangeText($0, p.after).joined(separator: "\n") } ?? ""
        return ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "feeConfirm.title", onClose: { if !model.saving { model.dismissPreview() } })
                DhListGroup {
                    DhListRow(title: "feeConfirm.who \(model.studentName) \(base?.className ?? "")", subtitle: change) { EmptyView() }
                    if p.result.refreshedPeriods.isEmpty {
                        DhListRow(title: "feeConfirm.monthOpen \(periodLabel(p.result.appliesFromMonth))", subtitle: String(localized: "feeConfirm.wholeMonth")) { EmptyView() }
                    } else {
                        ForEach(p.result.refreshedPeriods, id: \.self) { period in
                            DhListRow(title: "feeConfirm.month \(periodLabel(period))", subtitle: String(localized: "feeConfirm.draft")) { EmptyView() }
                        }
                    }
                    if let next = nextPeriod(p.result) {
                        DhListRow(title: "feeConfirm.from \(periodLabel(next))", subtitle: String(localized: "feeConfirm.fromSub")) { EmptyView() }
                    }
                }
                if let base, !(p.after.discounts ?? []).isEmpty, feeAfter(base, p.after).odd {
                    Text("feeOverride.odd").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                let note = String(localized: "feeConfirm.sentNote")
                Text(verbatim: p.result.refreshedPeriods.isEmpty ? note : note + " " + String(localized: "feeConfirm.draftNote"))
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                problemBanner
                if !online {
                    Text("studentEdit.offline").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                DhPrimaryButton(
                    title: "feeConfirm.save",
                    loadingTitle: "onboarding.saving",
                    isLoading: model.saving,
                    identifier: "feeOverride.save"
                ) {
                    Task { await model.save() }
                }
                .disabled(!online)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}
