import SwiftUI

/// [T13] Tuân thủ & thuế. [year] = năm của thông báo đã mở màn; `nil` = mở từ tab Thêm.
struct ComplianceRoute: Identifiable, Hashable {
    let id = UUID()
    let year: Int?
}

/// [T13b] Sổ doanh thu của năm [year].
struct RevenueBookRoute: Identifiable, Hashable {
    let id = UUID()
    let year: Int
}

/// Giữ `ComplianceModel` suốt đời của màn đẩy T13.
struct ComplianceHost: View {
    private let app: AppModel
    private let context: FeesContext
    let onBack: () -> Void

    @State private var model: ComplianceModel
    @State private var online: Bool
    @State private var book: RevenueBookRoute?

    init(app: AppModel, context: FeesContext, year: Int?, onBack: @escaping () -> Void) {
        self.app = app
        self.context = context
        self.onBack = onBack
        let source = ComplianceAPI(api: app.api)
        _model = State(initialValue: ComplianceModel(source: source, notifiedYear: year) { app.connectivity.isOnline })
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        ComplianceScreen(model: model, onBack: onBack, onOpenBook: { book = RevenueBookRoute(year: $0) })
            .trackOnline(app.connectivity, $online)
            .navigationDestination(item: $book) { route in
                RevenueBookHost(context: context, source: ComplianceAPI(api: app.api), year: route.year, onClose: { book = nil })
            }
            .onChange(of: model.notice) { _, notice in
                guard let notice else { return }
                let text = complianceNoticeText(notice)
                if case .markUnsure(let done) = notice {
                    app.toastAction = DhToastAction(text: text, label: String(localized: "retry"), run: { model.mark(done) },
                                                     // Không thử lại: tải để thấy server đã lưu hay chưa.
                                                     onExpire: { model.loadChecklist() })
                }
                app.toast = text
                model.noticeShown()
            }
    }
}

func complianceNoticeText(_ notice: ComplianceNotice) -> String {
    switch notice {
    case .refreshFailed: String(localized: "ov.refresh.failed")
    case .dismissFailed: String(localized: "tax.dismissFailed")
    case .markFailed: String(localized: "compliance.saveFailed")
    case .markInProgress: String(localized: "fees.error.inProgress")
    case .markUnsure: String(localized: "todo.markUnsure")
    case .numberSaved: String(localized: "reg.saved")
    case .numberRemoved: String(localized: "reg.removed")
    }
}

/// [T13] Tuân thủ & thuế (O08–O11, O14).
struct ComplianceScreen: View {
    let model: ComplianceModel
    let onBack: () -> Void
    let onOpenBook: (Int) -> Void

    @Environment(\.dhColors) private var colors

    private var sheetShown: Bool { model.number.map { !$0.closing && !$0.removing } ?? false }

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "tax.title", onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            if model.offline {
                DhEmptyState(
                    title: "ov.offline.title",
                    description: String(localized: "tax.offlineBody"),
                    actionTitle: "retry",
                    illustration: .error
                ) { Task { await model.refresh() } }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        Revenue(model: model, onOpenBook: onOpenBook)
                        Todos(model: model)
                        OverviewCaption(text: String(localized: "tax.disclaimer"))
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                .refreshable { await model.refresh(pull: true) }
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task { await model.refresh() }
        .reportUnsaved(model.number?.dirty == true, saving: model.number?.sending == true, model.number?.unsure == true ? .sent : .form)
        .overlay {
            if let form = model.number {
                if form.closing {
                    TextDialog(
                        title: String(localized: "discardChanges.title"),
                        text: String(localized: form.unsure ? "discardChanges.sentBody" : "discardChanges.body"),
                        stay: "discardChanges.keep", onStay: { model.stayInNumber() },
                        confirm: "discardChanges.confirm", onConfirm: { model.closeNumber() }
                    )
                } else if form.removing {
                    RemoveDialog(model: model, form: form)
                }
            }
        }
        // Hộp thoại thay chỗ sheet, như Android; sheet tự ẩn thì không tính là người dùng đóng.
        .sheet(isPresented: Binding(get: { sheetShown }, set: { if !$0, sheetShown { model.leaveNumber() } })) {
            NumberSheet(model: model)
                .presentationDetents([.medium, .large])
                .presentationBackground(colors.surface)
                .interactiveDismissDisabled(model.number?.dirty == true || model.number?.sending == true)
        }
    }
}

private struct Revenue: View {
    let model: ComplianceModel
    let onOpenBook: (Int) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let years = model.years
        if !years.isEmpty {
            let large = typeSize >= .xxxLarge
            DhSegmented(
                options: years.map { large ? String($0) : String(localized: "tax.year \(String($0))") },
                selectedIndex: model.year.flatMap { years.firstIndex(of: $0) } ?? 0,
                onSelect: { model.select(years[$0]) }
            )
        }
        if model.canReturnToNow {
            DhTextButton(title: "tax.backNow") { if let now = model.nowYear { model.select(now) } }
        }
        if let banner = model.banner {
            DhInfoBanner(
                title: banner.level == .exceeded
                    ? LocalizedStringKey("tax.bannerReached \(String(model.book?.year ?? 0)) \(shortVnd(banner.thresholdAmount))")
                    : LocalizedStringKey("tax.bannerNear \(String(model.book?.year ?? 0)) \(shortVnd(banner.thresholdAmount))"),
                description: String(localized: "tax.bannerSum \(formatVnd(model.book?.cumulativeAmount ?? 0))"),
                actionTitle: "classForm.close",
                onAction: { model.dismissBanner() },
                warning: true,
                actionDescription: String(localized: "tax.bannerClose"),
                actionEnabled: !model.dismissing
            )
        }
        sectionLabel
        if let book = model.book {
            DhCard {
                Text(verbatim: formatVnd(book.cumulativeAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                OverviewCaption(text: String(localized: "tax.sumNote \(String(book.year))"))
                if let bar = barThreshold(book.thresholds) { Progress(bar: bar, thresholds: book.thresholds) }
            }
            DhListGroup {
                DhListRow(title: "book.title", subtitle: String(localized: "tax.bookRow \(String(book.year))"), onTap: { onOpenBook(book.year) }) { DhChevron() }
            }
        } else if model.bookError != nil {
            FailedCard(text: String(localized: "tax.bookFailed")) { model.loadBook() }
        } else {
            DhCard {
                DhSkeletonBar(width: 180, height: 20)
                DhSkeletonBar(width: 240, height: 9)
                DhSkeletonBar(height: 12)
                DhSkeletonBar(width: 280, height: 9)
            }
        }
    }

    private var sectionLabel: some View {
        Text((model.year.map { String(localized: "tax.section \(String($0))") } ?? String(localized: "tax.sectionUnknown")).uppercased())
            .dhText(TeachHubTokens.Typo.section)
            .foregroundStyle(colors.onSurfaceVariant)
            .accessibilityAddTraits(.isHeader)
    }
}

private struct Progress: View {
    let bar: TaxThresholdDTO
    let thresholds: [TaxThresholdDTO]

    @Environment(\.dhColors) private var colors

    var body: some View {
        let percent = percentText(bar.progressPercent)
        let limit = shortVnd(bar.thresholdAmount)
        let warn = shortVnd(bar.warnAmount)
        let warning = bar.level != .below
        let spoken = String(localized: warning ? "tax.barSpokenPassed \(percent) \(limit) \(warn)" : "tax.barSpokenBelow \(percent) \(limit) \(warn)")
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            HStack {
                Text("\(percent)%").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                Spacer()
                OverviewCaption(text: String(localized: "tax.barLimit \(limit)"))
            }
            ThresholdBar(progress: bar.progressPercent / 100, mark: bar.thresholdAmount > 0 ? Double(bar.warnAmount) / Double(bar.thresholdAmount) : 1, warning: warning)
            OverviewCaption(text: caption)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: spoken))
    }

    private var caption: String {
        let all = thresholds.sorted { $0.thresholdAmount < $1.thresholdAmount }.map { shortVnd($0.thresholdAmount) }
        let reached = thresholds.filter { $0.level == .exceeded }
        let two = all.count == 2
        var parts: [String] = []
        if !reached.isEmpty {
            if two && reached.count == 2 { parts.append(String(localized: "tax.barBoth \(all[0]) \(all[1])")) }
            else { parts.append(String(localized: "tax.barOne \(shortVnd(reached.map(\.thresholdAmount).max() ?? 0))")) }
        }
        parts.append(String(localized: "tax.barWarn \(shortVnd(bar.warnAmount))"))
        if two && reached.count < 2 { parts.append(String(localized: "tax.barTwo \(all[0]) \(all[1])")) }
        return parts.joined(separator: " ")
    }
}

/// Thanh tiến độ tới một ngưỡng, có vạch mốc: rãnh cao 12, vạch cao 20 nhô khỏi rãnh.
private struct ThresholdBar: View {
    let progress: Double
    let mark: Double
    let warning: Bool

    @Environment(\.dhColors) private var colors

    var body: some View {
        Canvas { ctx, size in
            let trackH: CGFloat = 12
            let top = (size.height - trackH) / 2
            let fill = warning ? colors.warning : colors.onSurface
            let trackPath = Path(roundedRect: CGRect(x: 0, y: top, width: size.width, height: trackH), cornerRadius: trackH / 2)
            ctx.drawLayer { track in
                track.clip(to: trackPath)
                track.fill(Path(CGRect(origin: .zero, size: size)), with: .color(colors.surfaceContainerLow))
                let w = size.width * CGFloat(min(max(progress, 0), 1))
                track.fill(Path(CGRect(x: 0, y: 0, width: w, height: size.height)), with: .color(fill))
            }
            ctx.stroke(trackPath, with: .color(progress >= 1 ? fill : colors.outline), lineWidth: 1.5)
            let mw: CGFloat = 2
            let mx = min(max(size.width * CGFloat(min(max(mark, 0), 1)), mw / 2), size.width - mw / 2) - mw / 2
            ctx.fill(Path(CGRect(x: mx - 1, y: 0, width: mw + 2, height: size.height)), with: .color(colors.surface))
            ctx.fill(Path(CGRect(x: mx, y: 0, width: mw, height: size.height)), with: .color(colors.onSurface))
        }
        .frame(height: 20)
        .accessibilityHidden(true)
    }
}

private struct Todos: View {
    let model: ComplianceModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        SectionLabel(key: "todo.section")
        if let list = model.checklist {
            let items = visibleItems(list)
            DhListGroup {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                    Text(verbatim: String(localized: "todo.progress \(items.filter(\.done).count)/\(items.count)"))
                        .dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    if let next = items.first(where: { !$0.done }) {
                        OverviewCaption(text: String(localized: "todo.next \(next.title)"))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                .padding(.vertical, TeachHubTokens.Dimens.spacingContent)
                Rectangle().fill(colors.surfaceContainerLow).frame(height: 1)
                ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                    if item.itemKey == REGISTERED { registeredRow(item) } else { numberRow(item) }
                }
            }
            OverviewCaption(text: String(localized: "todo.later"))
        } else if model.checklistError != nil {
            FailedCard(text: String(localized: "todo.failed")) { model.loadChecklist() }
        } else {
            DhCard {
                ForEach(0..<2, id: \.self) { _ in
                    DhSkeletonBar(width: 180, height: 12)
                    DhSkeletonBar(width: 240, height: 9)
                }
            }
        }
    }

    private func registeredRow(_ item: ChecklistItemDTO) -> some View {
        Button {
            model.mark(!item.done)
        } label: {
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("\(item.title)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    Text(item.done ? String(localized: "todo.regDone") : item.description)
                        .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                CheckBox(checked: item.done)
            }
            .padding(TeachHubTokens.Dimens.spacingControl)
            .frame(minHeight: 56)
            .contentShape(Rectangle())
        }
        .buttonStyle(DhPressableStyle())
        .disabled(model.marking)
        .overlay(alignment: .bottom) { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
        .accessibilityAddTraits(.isToggle)
        .accessibilityLabel(Text(verbatim: [item.title, item.done ? String(localized: "todo.regDone") : item.description].joined(separator: ", ")))
        .accessibilityValue(Text(item.done ? "switch.on" : "switch.off"))
        .accessibilityIdentifier("todo.registered")
    }

    private func numberRow(_ item: ChecklistItemDTO) -> some View {
        let number = savedNumber(model.checklist)
        return DhListRow(
            title: "\(item.title)",
            subtitle: number != nil ? String(localized: "todo.noDone \(number!)") : item.description,
            onTap: { model.openNumber() }
        ) { DhChevron() }
        .accessibilityIdentifier("todo.number")
    }
}

private struct CheckBox: View {
    let checked: Bool

    @Environment(\.dhColors) private var colors

    var body: some View {
        RoundedRectangle(cornerRadius: 4)
            .fill(checked ? colors.primary : colors.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 4)
                    .stroke(checked ? colors.primary : colors.outline, lineWidth: 1.5)
            )
            .overlay {
                if checked {
                    Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).foregroundStyle(colors.onPrimary)
                }
            }
            .frame(width: 20, height: 20)
            .accessibilityHidden(true)
    }
}

private struct FailedCard: View {
    let text: String
    let onRetry: () -> Void

    var body: some View {
        DhCard {
            HStack {
                Text(verbatim: text).dhText(TeachHubTokens.Typo.body).frame(maxWidth: .infinity, alignment: .leading).announced(text)
                DhTextButton(title: "retry", action: onRetry)
            }
        }
    }
}

/// [T13a] O16, O17.
private struct NumberSheet: View {
    let model: ComplianceModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let form = model.number {
            content(form)
        }
    }

    @ViewBuilder
    private func content(_ form: NumberForm) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            HStack(spacing: 0) {
                Text(form.saved == nil ? "reg.titleNew" : "reg.titleEdit")
                    .dhText(TeachHubTokens.Typo.h2)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                DhIconButton(icon: "ic_close", label: "classForm.close", action: { model.leaveNumber() })
            }
            field(form)
            errorArea(form)
            DhPrimaryButton(
                title: form.unsure ? "reg.saveAgain" : "reg.save",
                loadingTitle: "payout.saving",
                isLoading: form.sending,
                identifier: "reg.save"
            ) { model.saveNumber() }
            .disabled(!form.canSave && !form.sending)
            if form.saved != nil && !form.unsure {
                DhSecondaryButton(title: "reg.remove", action: { model.askRemove() })
                    .disabled(form.sending)
            }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
    }

    private func field(_ form: NumberForm) -> some View {
        let isInvalid = form.error?.isInvalid == true
        let invalidMessage: String? = {
            if case .invalid(let m) = form.error { return m }
            return nil
        }()
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text("reg.field").dhText(TeachHubTokens.Typo.label).foregroundStyle(colors.onSurface)
            DhTextField(
                label: nil,
                text: Binding(get: { model.number?.text ?? "" }, set: { model.editNumber($0) }),
                helper: isInvalid ? nil : LocalizedStringKey("reg.hint \(REGISTRATION_MAX)"),
                identifier: "reg.field",
                invalid: isInvalid,
                spokenLabel: "reg.field"
            )
            // Bàn phím không học số giấy.
            .autocorrectionDisabled()
            .submitLabel(.done)
            .onSubmit { model.saveNumber() }
            .disabled(form.sending)
            if isInvalid {
                let text = (invalidMessage?.isEmpty == false) ? invalidMessage! : String(localized: "reg.invalid")
                Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error).announced(text)
            }
        }
    }

    @ViewBuilder
    private func errorArea(_ form: NumberForm) -> some View {
        if let error = form.error {
            switch error {
            case .offline: errorText(String(localized: "error.offline"))
            case .inProgress: errorText(String(localized: "fees.error.inProgress"))
            case .failed: errorText(String(localized: "compliance.saveFailed"))
            default: if form.unsure { unsureBanner }
            }
        } else if form.unsure {
            unsureBanner
        }
    }

    private var unsureBanner: some View {
        DhInfoBanner(title: "reg.unsureTitle", description: String(localized: "reg.unsureBody"), warning: true)
    }

    private func errorText(_ text: String) -> some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error).announced(text)
    }
}

/// O18.
private struct RemoveDialog: View {
    let model: ComplianceModel
    let form: NumberForm

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhDialog(onDismiss: { model.keepNumber() }, buttons: {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                if let text = removeError {
                    Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error).announced(text)
                }
                DhDialogButtons(
                    dismissTitle: "reg.removeKeep",
                    onDismiss: { model.keepNumber() },
                    confirmTitle: "reg.removeConfirm",
                    onConfirm: { model.removeNumber() },
                    loading: form.sending,
                    loadingTitle: "reg.removing"
                )
            }
        }) {
            Text("reg.removeTitle").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text(verbatim: String(localized: "reg.removeBody \(form.saved ?? "")"))
                .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }

    private var removeError: String? {
        switch form.error {
        case nil: nil
        case .offline: String(localized: "error.offline")
        case .inProgress: String(localized: "fees.error.inProgress")
        case .unsure: String(localized: "reg.removeUnsure")
        default: String(localized: "reg.removeFailed")
        }
    }
}

/// [T13b] Sổ doanh thu của [year] (O13): chung danh sách với T12b.
struct RevenueBookHost: View {
    private let context: FeesContext
    private let year: Int
    let onClose: () -> Void

    @State private var model: RevenueListModel
    @State private var invoice: TeacherInvoiceRoute?

    init(context: FeesContext, source: any ComplianceService, year: Int, onClose: @escaping () -> Void) {
        self.context = context
        self.year = year
        self.onClose = onClose
        _model = State(initialValue: RevenueListModel { [source] page in
            try await source.revenueBook(year: year, page: page, pageSize: reportsPageSize).entries
        })
    }

    var body: some View {
        RevenueBookView(model: model, year: year, onBack: onClose) {
            if invoice == nil { invoice = TeacherInvoiceRoute(invoiceId: $0) }
        }
        .overviewRefreshToast(model.refreshError, context.toast, onShown: model.refreshErrorShown)
        .navigationDestination(item: $invoice) { next in
            TeacherInvoiceHost(context: context, invoiceId: next.invoiceId, onClose: { invoice = nil })
        }
    }
}

struct RevenueBookView: View {
    let model: RevenueListModel
    let year: Int
    let onBack: () -> Void
    let onOpenInvoice: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "book.title", subtitle: String(localized: "tax.year \(String(year))"), onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            RevenueList(
                model: model,
                totalTitle: String(localized: "book.total \(String(year))"),
                emptyText: String(localized: "book.empty \(String(year))"),
                note: String(localized: "book.note"),
                onOpenInvoice: onOpenInvoice
            )
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task { await model.refresh() }
    }
}
