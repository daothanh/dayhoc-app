import SwiftUI

/// Mở T17 từ tab Thêm; `adding` = mở thẳng màn thêm từ Học phí (M18). Số tài khoản không được nằm trong route.
struct PayoutRoute: Identifiable, Hashable {
    let id = UUID()
    var adding = false
}

/// Giữ `PayoutModel` suốt đời màn T17.
struct PayoutHost: View {
    let app: AppModel
    /// `true` khi mở thẳng màn thêm và vừa thêm xong.
    let onClose: (_ added: Bool) -> Void
    @State private var model: PayoutModel

    init(app: AppModel, adding: Bool = false, onClose: @escaping (_ added: Bool) -> Void) {
        self.app = app
        self.onClose = onClose
        _model = State(initialValue: app.makePayoutModel(adding: adding))
    }

    var body: some View {
        PayoutView(model: model, onToast: { app.toast = $0 }, onClose: onClose)
            .onAppear { model.start() }
            .onDisappear { model.close() }
    }
}

/// [T17] Tài khoản nhận tiền (Figma M11…M17): danh sách, thêm, sửa, xem lại, nhập mã trong một màn để giữ nội dung khi lùi.
struct PayoutView: View {
    let model: PayoutModel
    let onToast: (String) -> Void
    let onClose: (_ added: Bool) -> Void

    @State private var picking = false
    @FocusState private var focus: PayoutField?
    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                DhAppBar(
                    title: title, onBack: { if !model.back() { onClose(false) } },
                    leading: { EmptyView() }, trailing: { EmptyView() }
                )
                ScrollView {
                    VStack(alignment: .leading, spacing: model.step == .list ? TeachHubTokens.Dimens.spacingContent : TeachHubTokens.Dimens.spacingPage) {
                        content { submit(proxy) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                // Sang bước khác thì cuộn về đầu.
                .id(model.step)
                .scrollDismissesKeyboard(.interactively)
                .safeAreaInset(edge: .bottom, spacing: 0) { actions { submit(proxy) } }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .overlay { if let dialog = model.dialog { self.dialog(dialog) } }
        .reportUnsaved(model.hasUnsavedChanges, saving: model.sending, model.resultUnknown ? .sent : .payout)
        .sheet(isPresented: $picking) {
            BankSheet(model: model) { picking = false }
                .presentationDetents([.large])
                .presentationBackground(colors.surface)
        }
        .onChange(of: model.closed) { _, added in if let added { onClose(added) } }
        .onChange(of: model.step) { AccessibilityNotification.ScreenChanged().post() }
        // Cắt ở đây chứ không trong `setName`: giá trị không đổi thì ô vẫn hiện phần gõ thừa.
        .onChange(of: model.form.accountName) { _, name in if name.count > maxAccountName { model.setName(String(name.prefix(maxAccountName))) } }
        .onChange(of: focus) { old, _ in if old == .name { model.normalizeName() } }
        .onChange(of: model.message) { _, message in
            guard let message else { return }
            let text = String(localized: Self.text(message))
            onToast(text)
            // `ScreenChanged` phát cùng lúc sẽ nuốt mất thông báo: chờ nó xong, và không để câu khác cắt ngang.
            var spoken = AttributedString(text)
            spoken.accessibilitySpeechAnnouncementPriority = .high
            Task {
                try? await Task.sleep(for: .milliseconds(500))
                AccessibilityNotification.Announcement(spoken).post()
            }
            model.messageShown()
        }
    }

    private var title: LocalizedStringKey {
        switch model.step {
        case .list: "payout.title"
        case .form: model.editing == nil ? "payout.addTitle" : "payout.editTitle"
        case .review: "payout.review"
        case .code: "payout.codeTitle"
        }
    }

    private static func text(_ message: PayoutModel.Message) -> LocalizedStringResource {
        switch message {
        case .added: "payout.added"
        case .saved: "payout.saved"
        case .primaryChanged: "payout.primaryChanged"
        case .deleted: "payout.deleted"
        case .gone: "payout.gone"
        case .limitReached: "payout.full"
        case .listChanged: "payout.listChanged"
        case .deleteUnknown: "payout.deleteUnknown"
        case .loadFailed: "payout.loadFailed"
        case .notSent: "payout.notSent"
        case .rate: "fees.error.rate"
        case .failed: "payout.failed"
        }
    }

    private func submit(_ proxy: ScrollViewProxy) {
        let wrong = model.submitForm()
        focus = wrong == .bank ? nil : wrong
        if wrong == .bank { withAnimation { proxy.scrollTo(PayoutField.bank, anchor: .top) } }
    }

    @ViewBuilder private func content(_ submit: @escaping () -> Void) -> some View {
        switch model.step {
        case .list: list
        case .form: form(submit)
        case .review: if let op = model.op { review(op) }
        case .code: if let op = model.op { code(op) }
        }
    }

    @ViewBuilder private func actions(_ submit: @escaping () -> Void) -> some View {
        switch model.step {
        case .list: listActions
        case .form: formActions(submit)
        case .review:
            DhBottomActionBar {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    DhPrimaryButton(title: "payout.reviewConfirm", action: model.confirmReview)
                    DhSecondaryButton(title: "payout.reviewEdit") { _ = model.back() }
                }
            }
        case .code: codeActions
        }
    }

    private func bank(_ bin: String) -> String { bankTitle(bankShortName(model.banks, bin), bin) }

    // MARK: M11, M12

    @ViewBuilder private var list: some View {
        if model.failed {
            DhEmptyState(
                title: "payout.loadFailed", description: String(localized: "payout.loadFailedBody"), actionTitle: "retry", illustration: .error,
                action: model.load
            )
        } else if let items = model.items {
            if items.isEmpty {
                DhEmptyState(
                    title: "payout.emptyTitle", description: String(localized: "payout.emptyBody"), actionTitle: "payout.add", illustration: .wallet,
                    action: model.openAdd
                )
            } else {
                if let saved = items.first(where: { $0.id == model.savedBefore }) {
                    let body = String(localized: "payout.savedBeforeBody")
                    DhInfoBanner(title: "payout.savedBeforeTitle \(last4(saved.accountNoMasked))", description: body)
                        .accessibilityElement(children: .combine)
                        .announced(String(localized: "payout.savedBeforeTitle \(last4(saved.accountNoMasked))"))
                }
                DhListGroup { ForEach(items) { row($0) } }
                DhInfoBanner(title: "payout.bannerTitle", description: String(localized: "payout.bannerBody"))
                    .accessibilityElement(children: .combine)
            }
        } else {
            ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }
        }
    }

    private func row(_ account: PayoutAccountDTO) -> some View {
        let digits = last4(account.accountNoMasked)
        let spoken = [
            bank(account.bankBin), account.isPrimary ? String(localized: "payout.primarySpoken") : nil, account.accountName, maskedSpoken(digits),
        ]
        return DhListRow(
            title: "\(bank(account.bankBin))", subtitle: "\(account.accountName) · \(maskedNumber(digits))", onTap: { model.openAccount(account) }
        ) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                if account.isPrimary { DhChip(text: String(localized: "payout.primary"), style: .filled) }
                DhChevron()
            }
        }
        .accessibilityLabel(spoken.compactMap { $0 }.joined(separator: ", "))
    }

    @ViewBuilder private var listActions: some View {
        if let count = model.items?.count, count > 0 {
            let full = count >= maxPayoutAccounts
            DhBottomActionBar {
                note(full ? String(localized: "payout.full") : String(localized: "payout.count \(count) \(maxPayoutAccounts)"))
                DhPrimaryButton(title: "payout.add", identifier: "payout.add", action: model.openAdd).disabled(full)
            }
        }
    }

    // MARK: M13, M16

    @ViewBuilder private func form(_ submit: @escaping () -> Void) -> some View {
        let form = model.form, editing = model.editing
        let invalid = model.showErrors ? invalidFields(form, editing) : []
        let required = numberRequired(form, editing)
        labeled("payout.bankLabel") { bankField(invalid.contains(.bank)) }.id(PayoutField.bank)
        labeled(required ? "payout.numberLabel" : "payout.number") {
            DhTextField(
                label: nil,
                // Truyền thẳng model.setNumber làm trình biên dịch Swift 6.3 (Xcode 26.6 trên CI) sập.
                text: Binding(get: { model.form.accountNo }, set: { model.setNumber($0) }),
                prompt: required ? nil : editing.map { "payout.masked \(last4($0.accountNoMasked))" },
                helper: editing == nil ? nil : required ? "payout.numberAgain" : "payout.numberKeep",
                error: invalid.contains(.number) ? "payout.numberInvalid" : nil,
                identifier: "payout.number",
                spokenLabel: "payout.number"
            )
            .keyboardType(.numberPad)
            .autocorrectionDisabled()
            .focused($focus, equals: .number)
            .disabled(model.submitting)
        }
        labeled("payout.nameLabel") {
            DhTextField(
                label: nil,
                text: Binding(get: { model.form.accountName }, set: { model.setName($0) }),
                helper: "payout.nameHint",
                error: invalid.contains(.name) ? "payout.nameRequired" : nil,
                identifier: "payout.name",
                spokenLabel: "payout.name"
            )
            .textInputAutocapitalization(.characters)
            .autocorrectionDisabled()
            .submitLabel(.done)
            .onSubmit { if editing == nil || isDirty(model.form, editing) { submit() } }
            .focused($focus, equals: .name)
            .disabled(model.submitting)
        }
        if let editing {
            DhListGroup {
                if !editing.isPrimary {
                    DhListRow(title: "payout.makePrimary", subtitle: String(localized: "payout.makePrimaryHint"), onTap: model.makePrimary) { DhChevron() }
                }
                DhListRow(title: "payout.delete", onTap: model.askDelete) { DhChevron() }
            }
        } else if model.items?.isEmpty == true {
            caption(String(localized: "payout.firstNote"))
        }
    }

    private func labeled(_ label: LocalizedStringKey, @ViewBuilder field: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            // Ô bên dưới tự đọc nhãn.
            Text(label).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).accessibilityHidden(true)
            field()
        }
    }

    @ViewBuilder private func bankField(_ invalid: Bool) -> some View {
        let name = model.form.bankBin.map(bank)
        Button {
            focus = nil
            picking = true
        } label: {
            SelectBox(value: name, placeholder: "payout.bankRequired", invalid: invalid)
        }
        .buttonStyle(.plain)
        .disabled(model.submitting)
        .accessibilityLabel([String(localized: "payout.bank"), name].compactMap { $0 }.joined(separator: ", "))
        .accessibilityIdentifier("payout.bank")
        if invalid {
            let error = String(localized: "payout.bankRequired")
            Text(error).font(.footnote).foregroundStyle(colors.error).announced(error)
        }
    }

    private func formActions(_ submit: @escaping () -> Void) -> some View {
        let editing = model.editing
        let target = editing.map { changesTarget(model.form, $0) } ?? true
        let dirty = isDirty(model.form, editing)
        return DhBottomActionBar {
            noticeText
            if editing != nil { note(String(localized: target ? "payout.codeNote" : "payout.nameOnlyNote")) }
            DhPrimaryButton(
                title: target ? "payout.review" : "payout.save", loadingTitle: "payout.saving",
                // Đang tải lại danh sách để hỏi xóa cũng khóa nút, nhưng không phải đang lưu.
                isLoading: model.submitting && editing != nil && dirty, identifier: "payout.submit", action: submit
            )
            .disabled(editing != nil && !dirty)
        }
    }

    // MARK: M15

    @ViewBuilder private func review(_ op: PayoutOp) -> some View {
        let (target, current): (PayoutAccountDTO?, PayoutAccountDTO?) = if case .makePrimary(let a, let c) = op { (a, c) } else { (nil, nil) }
        let old: PayoutAccountDTO? = if case .edit(let a) = op { a } else { nil }
        let bin = target?.bankBin ?? model.form.bankBin ?? ""
        let full = model.banks?.first { $0.bin == bin }.flatMap { isBlank($0.name) ? nil : $0.name }
        let bankText = [bank(bin), full].compactMap { $0 }.joined(separator: " · ")
        let name = target?.accountName ?? model.form.accountName
        // Số đang có trên server chỉ biết 4 số cuối.
        let masked = last4((target ?? old)?.accountNoMasked ?? "")
        let typed = target == nil && !model.form.accountNo.isEmpty ? model.form.accountNo : nil

        Text(target == nil ? "payout.reviewHeading" : "payout.primaryHeading")
            .dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
        DhListGroup {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                fact("payout.number", typed.map(groupAccountNo) ?? maskedNumber(masked), spoken: typed.map(spellDigits) ?? maskedSpoken(masked), TeachHubTokens.Typo.h1)
                if old != nil {
                    caption(String(localized: "payout.oldNumber \(masked)"))
                }
                fact("payout.bank", bankText, spoken: bankText)
                fact("payout.name", name, spoken: name)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        if target == nil {
            DhInfoBanner(title: "payout.warningTitle", description: String(localized: "payout.warningBody"), warning: true)
                .accessibilityElement(children: .combine)
        } else if let current {
            caption(String(localized: "payout.replaces \(bank(current.bankBin)) \(last4(current.accountNoMasked))"))
        }
        caption(String(localized: use(op)))
        if let email = model.email ?? model.otp.email { caption(String(localized: "payout.codeTo \(email)")) }
    }

    /// Tài khoản này sẽ được dùng thế nào sau khi lưu.
    private func use(_ op: PayoutOp) -> LocalizedStringResource {
        switch op {
        case .edit(let account) where account.isPrimary: "payout.isPrimary"
        case .makePrimary: "payout.willBePrimary"
        case .add where model.items?.isEmpty == true: "payout.willBePrimary"
        default: "payout.notPrimary"
        }
    }

    /// Nhãn nhỏ trên giá trị; VoiceOver đọc liền một mục.
    private func fact(
        _ label: LocalizedStringResource, _ value: String, spoken: String, _ style: TeachHubTokens.Typo.Spec = TeachHubTokens.Typo.bodyBold
    ) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            caption(String(localized: label))
            Text(verbatim: value).dhText(style).foregroundStyle(colors.onSurface)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(String(localized: label)), \(spoken)")
    }

    // MARK: Nhập mã (bố cục M08)

    private func code(_ op: PayoutOp) -> some View {
        let form = model.form
        let title: LocalizedStringKey
        var (bin, digits) = ("", "")
        switch op {
        case .add:
            title = "payout.codeAdd"
            (bin, digits) = (form.bankBin ?? "", form.accountNo)
        case .edit(let account):
            title = "payout.codeEdit"
            (bin, digits) = (form.bankBin ?? account.bankBin, form.accountNo.isEmpty ? account.accountNoMasked : form.accountNo)
        case .makePrimary(let account, _):
            title = "payout.codePrimary"
            (bin, digits) = (account.bankBin, account.accountNoMasked)
        case .delete(let account, _, _):
            title = "payout.codeDelete"
            (bin, digits) = (account.bankBin, account.accountNoMasked)
        }
        return OtpForm(
            title: title,
            subtitle: ("\(bank(bin)) · \(maskedNumber(last4(digits)))", "\(bank(bin)), \(maskedSpoken(last4(digits)))"),
            otp: model.otp, busy: model.submitting || model.unknown, onCode: model.enterCode, onSendCode: model.resendCode
        )
    }

    private var codeActions: some View {
        let (label, running): (LocalizedStringKey, LocalizedStringKey) = switch model.op {
        case .edit: ("payout.codeEditAction", "payout.saving")
        case .makePrimary: ("payout.codePrimaryAction", "payout.codePrimaryRunning")
        case .delete: ("payout.codeDeleteAction", "delete.running")
        default: ("payout.add", "payout.adding")
        }
        return DhBottomActionBar {
            noticeText
            DhPrimaryButton(
                title: model.unknown ? "retry" : label, loadingTitle: running, isLoading: model.submitting, identifier: "payout.confirm",
                action: model.submitCode
            )
            .disabled(!model.unknown && !model.otp.canSubmit)
        }
    }

    // MARK: Hộp thoại

    private func dialog(_ dialog: PayoutModel.Dialog) -> some View {
        Group {
            switch dialog {
            case .discard:
                DhDialog(onDismiss: model.dismissDialog) {
                    DhDialogButtons(
                        dismissTitle: "attendance.discard.stay", onDismiss: model.dismissDialog,
                        confirmTitle: "payout.discardConfirm", onConfirm: model.confirmDiscard
                    )
                } content: { dialogTitle("payout.discardTitle") }
            case .delete(let op):
                if case .delete(let account, let successor, let last) = op { deleteDialog(account, successor, last) }
            }
        }
    }

    private func deleteDialog(_ account: PayoutAccountDTO, _ successor: PayoutAccountDTO?, _ last: Bool) -> some View {
        DhDialog(onDismiss: model.dismissDialog) {
            DhDialogButtons(
                dismissTitle: "delete.drop.keep", onDismiss: model.dismissDialog,
                confirmTitle: successor == nil ? "payout.deleteConfirm" : "role.continue", onConfirm: model.confirmDelete,
                loading: model.submitting, loadingTitle: "delete.running", confirmIdentifier: "payout.deleteConfirm"
            )
        } content: {
            if let successor {
                dialogTitle("payout.deletePrimaryTitle")
                dialogBody(String(localized: "payout.deletePrimaryBody \(describe(account)) \(describe(successor))"))
            } else {
                dialogTitle("payout.deleteTitle")
                dialogBody(String(localized: "payout.deleteBody \(describe(account))"))
            }
            if last { dialogBody(String(localized: "payout.deleteLast")) }
        }
    }

    private func describe(_ a: PayoutAccountDTO) -> String { "\(bank(a.bankBin)) · \(a.accountName) · \(maskedNumber(last4(a.accountNoMasked)))" }

    private func dialogTitle(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
    }

    private func dialogBody(_ text: String) -> some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
    }

    // MARK: Chữ nhỏ

    private func caption(_ text: String) -> some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }

    private func note(_ text: String) -> some View {
        caption(text).multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.bottom, TeachHubTokens.Dimens.spacingControl)
    }

    @ViewBuilder private var noticeText: some View {
        if let notice = model.notice {
            let text = String(localized: noticeKey(notice))
            Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                .announced(text)
                .id(text)
        }
    }

    private func noticeKey(_ notice: PayoutModel.Notice) -> LocalizedStringResource {
        // "Không tạo tài khoản trùng", "nội dung đã nhập" chỉ đúng khi thêm hoặc sửa.
        let adding = if case .add = model.op { true } else { false }
        let editing = if case .edit = model.op { true } else { false }
        return switch notice {
        case .notSent: "payout.notSent"
        case .rate: "fees.error.rate"
        case .failed: "payout.failed"
        case .unknown: adding ? "payout.unknown" : "payout.unknownOther"
        case .codeUsed: adding || editing ? "payout.codeUsed" : "payout.codeUsedOther"
        }
    }
}

/// M14: chọn ngân hàng nhận được VietQR.
private struct BankSheet: View {
    let model: PayoutModel
    let onClose: () -> Void

    @State private var query = ""
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingPage) {
            DhSheetHeader(title: "payout.banksTitle", onClose: onClose)
            if let banks = model.banks {
                DhTextField(
                    label: nil, text: $query, prompt: "payout.banksSearch", identifier: "payout.banksSearch", leadingIcon: "magnifyingglass",
                    spokenLabel: "payout.banksSearch"
                )
                .autocorrectionDisabled()
                rows(searchBanks(banks, query))
            } else {
                ScrollView {
                    if model.banksFailed {
                        DhEmptyState(
                            title: "payout.banksFailed", description: String(localized: "payout.loadFailedBody"), actionTitle: "retry",
                            illustration: .error, action: model.retryBanks
                        )
                    } else {
                        VStack(spacing: TeachHubTokens.Dimens.spacingPage) { ForEach(0..<6, id: \.self) { _ in DhSkeletonRow() } }
                    }
                }
            }
        }
        .padding([.horizontal, .top], TeachHubTokens.Dimens.spacingPage)
        .frame(maxHeight: .infinity, alignment: .top)
    }

    private func rows(_ shown: [BankDTO]) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                ForEach(shown) { bank in
                    let on = bank.bin == model.form.bankBin
                    DhListRow(
                        title: "\(isBlank(bank.shortName) ? bank.name : bank.shortName)", subtitle: bank.name,
                        onTap: {
                            model.setBank(bank.bin)
                            onClose()
                        },
                        highlighted: on, leading: { EmptyView() }
                    ) { if on { DhChip(text: String(localized: "payout.banksSelected"), style: .filled) } }
                    .accessibilityIdentifier("payout.bank.\(bank.bin)")
                }
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                    let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
                    if shown.isEmpty, !trimmed.isEmpty {
                        let text = String(localized: "payout.banksNotFound \(trimmed)")
                        Text(verbatim: text).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).announced(text)
                    }
                    Text("payout.banksNote").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                .padding(.vertical, TeachHubTokens.Dimens.spacingPage)
            }
            // Viền của dòng đang chọn vẽ lấn ra ngoài nửa nét.
            .padding(.horizontal, 1)
        }
        .scrollDismissesKeyboard(.immediately)
    }
}
