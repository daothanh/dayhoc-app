import SwiftUI

/// [T11c] Màn đẩy. `claimId` `nil` = mở từ hóa đơn: lần báo đang chờ của hóa đơn đó.
struct TransferClaimRoute: Identifiable, Hashable {
    let id = UUID()
    let invoiceId: String
    var claimId: String?
}

/// Một chỗ trong ngăn xếp T11c. Xử lý xong thì báo kết quả ở toast rồi về màn trước.
/// Mở công nợ mà T11d của học sinh đó đã có bên dưới (`debtBelow`) thì quay về màn đó.
struct TransferClaimHost: View {
    let context: FeesContext
    let debtBelow: OpenStudentDebt?
    let onClose: () -> Void

    @State private var model: TransferClaimModel
    @State private var debt: StudentDebtRoute?

    init(context: FeesContext, route: TransferClaimRoute, debtBelow: OpenStudentDebt? = nil, onClose: @escaping () -> Void) {
        self.context = context
        self.debtBelow = debtBelow
        self.onClose = onClose
        _model = State(initialValue: TransferClaimModel(
            source: context.claims, images: context.images, invoiceId: route.invoiceId, claimId: route.claimId, timeZone: context.timeZone
        ))
    }

    var body: some View {
        TransferClaimView(model: model, timeZone: context.timeZone, onBack: onClose, onOpenDebt: openDebt)
            .onChange(of: model.done) { _, done in
                guard let done else { return }
                if let invoice = model.data?.invoice { context.onChanged(invoice) }
                context.onToast(claimDoneText(done))
                onClose()
            }
            .navigationDestination(item: $debt) { next in
                StudentDebtHost(context: context, route: next, onClose: { debt = nil })
            }
    }

    private func openDebt(_ studentId: String, _ name: String) {
        if let debtBelow, debtBelow.studentId == studentId {
            debtBelow.pop()
        } else if debt == nil {
            debt = StudentDebtRoute(studentId: studentId, studentName: name)
        }
    }
}

private func claimDoneText(_ done: ClaimDone) -> String {
    switch done {
    case .confirmed(let amount, true): String(localized: "transfer.done.confirmed \(formatVnd(amount))")
    case .confirmed(let amount, false): String(localized: "transfer.done.confirmed.left \(formatVnd(amount))")
    case .rejected(true): String(localized: "transfer.done.rejected")
    case .rejected(false): String(localized: "transfer.done.rejected.left")
    case .closed: String(localized: "transfer.done.closed")
    }
}

/// "Phụ huynh đã báo chuyển khoản" kèm lối mở T11c, dùng ở T10a và T11d.
struct PendingClaimEntry: View {
    let onOpen: () -> Void

    var body: some View {
        DhInfoBanner(title: "debt.pending.title", description: String(localized: "debt.pending.body"))
        DhPrimaryButton(title: "transfer.open", identifier: "transfer.open", action: onOpen)
    }
}

/// "Lê Chi · Toán 9A".
private func studentText(_ inv: TeacherInvoiceDTO) -> String {
    var seen: Set<String> = []
    let classes = inv.lines.compactMap(\.className).filter { seen.insert($0).inserted }.joined(separator: ", ")
    return [inv.studentName, classes].filter { !$0.isEmpty }.joined(separator: " · ")
}

/// [T11c] Xử lý báo chuyển khoản. Đang gửi thì không rời màn: phải thấy kết quả. Cùng màn với `TransferClaimScreen` bên Android.
struct TransferClaimView: View {
    let model: TransferClaimModel
    let timeZone: TimeZone
    let onBack: () -> Void
    let onOpenDebt: (_ studentId: String, _ name: String) -> Void

    @Environment(\.coverCloses) private var coverCloses
    @State private var viewing = false

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                title: "transfer.title", subtitle: model.data.map { studentText($0.invoice) },
                onBack: { if model.sending == nil { onBack() } }, leading: { EmptyView() }, trailing: { EmptyView() }
            )
            content.frame(maxHeight: .infinity, alignment: .top)
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .overlay { dialog }
        .sheet(isPresented: Binding(get: { model.rejecting }, set: { if !$0 { model.dismissReject() } })) { RejectSheet(model: model) }
        .fullScreenCover(isPresented: $viewing) {
            if let data = model.data {
                ReceiptViewer(
                    photo: model.photo, studentName: data.invoice.studentName,
                    caption: String(localized: "transfer.viewer.sent \(timeDay(data.claim.createdAt, timeZone)) \(formatVnd(data.claim.amount))"),
                    onRetry: { model.loadPhoto() }, onClose: { viewing = false }
                )
            }
        }
        // Lần báo không còn thì ảnh đang phóng to cũng đóng, không để lại màn trống.
        .onChange(of: model.notFound) { _, gone in if gone { viewing = false } }
        .task(id: coverCloses) { await model.refresh() }
        .reportUnsaved(model.hasUnsavedChanges, saving: model.sending != nil, model.unsure ? .sent : .form)
    }

    @ViewBuilder private var content: some View {
        if let data = model.data, let form = model.form {
            ClaimBody(data: data, form: form, model: model, timeZone: timeZone, onOpenDebt: onOpenDebt, onViewPhoto: { viewing = true })
        } else if model.notFound {
            ScrollView { DhEmptyState(title: "transfer.not.found", actionTitle: "back", illustration: .wallet, action: onBack) }
        } else if model.failed {
            ScrollView {
                DhEmptyState(title: "transfer.load.failed", description: String(localized: "debts.checkNetwork"), actionTitle: "retry", illustration: .wallet) {
                    Task { await model.refresh() }
                }
            }
        } else {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                ForEach(0..<2, id: \.self) { _ in DhSkeletonCard() }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        }
    }

    @ViewBuilder private var dialog: some View {
        if let data = model.data, let debt = data.debt, let form = model.form, model.confirming {
            ConfirmDialog(data: data, debt: debt, form: form, model: model)
        } else if model.closing {
            DhDialog(onDismiss: model.dismissClose, buttons: {
                DhDialogButtons(
                    dismissTitle: "transfer.dialog.back", onDismiss: model.dismissClose, confirmTitle: "transfer.close",
                    onConfirm: { Task { await model.close() } }, confirmIdentifier: "transfer.close.confirm"
                )
            }) {
                DialogTitle(text: "transfer.close.title")
                DialogText(text: String(localized: "transfer.close.body \(model.closeReason.trimmingCharacters(in: .whitespacesAndNewlines))"))
            }
        }
    }
}

private struct ClaimBody: View {
    let data: ClaimData
    let form: RecordForm
    let model: TransferClaimModel
    let timeZone: TimeZone
    let onOpenDebt: (_ studentId: String, _ name: String) -> Void
    let onViewPhoto: () -> Void

    private enum Anchor { case amount, date, reason }

    @Environment(\.dhColors) private var colors
    @FocusState private var amountFocused: Bool
    @FocusState private var reasonFocused: Bool
    @AccessibilityFocusState private var dateFocused: Bool
    @State private var height: CGFloat = .infinity
    /// Vùng thấp hơn mức này (nhân theo cỡ chữ) thì banner của thanh đáy cuộn cùng nội dung.
    @ScaledMetric private var compactHeight: CGFloat = 340

    private var mode: ClaimMode { data.mode }
    private var banner: ClaimBanner? { data.debt.flatMap { claimBanner(form, $0, claimed: data.claim.amount) } }

    var body: some View {
        let compact = height < compactHeight
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        sections
                        if compact { bottomBanner }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(TeachHubTokens.Dimens.spacingPage)
                    // Cách thanh đáy ít nhất 24, tránh bấm nhầm.
                    .padding(.bottom, TeachHubTokens.Dimens.spacingContent)
                }
                .scrollDismissesKeyboard(.interactively)
                if mode == .open || mode.closable {
                    DhBottomActionBar {
                        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                            if !compact { bottomBanner }
                            if !model.rejecting, let error = model.error { ClaimErrorView(error: error).id(error) }
                            actionButton(proxy)
                        }
                    }
                }
            }
            .onChange(of: form.rejected) { _, rejected in
                if rejected.contains(.amount) { reveal(proxy, .amount) } else if rejected.contains(.paidOn) { reveal(proxy, .date) }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
    }

    /// Đợi khối vừa hiện có trong bố cục rồi mới cuộn.
    private func reveal(_ proxy: ScrollViewProxy, _ anchor: Anchor) {
        Task { withAnimation { proxy.scrollTo(anchor, anchor: .center) } }
    }

    // MARK: - Nội dung cuộn

    @ViewBuilder private var sections: some View {
        topBanner
        ClaimCard(data: data, timeZone: timeZone, loading: model.loading) { Task { await model.refresh() } }
        if mode == .rejected, let reason = data.claim.rejectReason, !reason.isEmpty {
            SectionLabel(key: "transfer.rejected.reason")
            DhCard { DialogText(text: reason) }
        }
        if mode != .open { debtRow }
        SectionLabel(key: "transfer.receipt")
        PhotoCard(data: data, photo: model.photo, timeZone: timeZone, onRetry: { model.loadPhoto() }, onView: onViewPhoto)
        if mode == .open {
            amountForm
            if case .splitOther = banner { debtRow }
            if !model.unsure {
                SectionLabel(key: "transfer.not.arrived").padding(.top, TeachHubTokens.Dimens.spacingContent)
                DebtCaption(text: String(localized: "transfer.not.arrived.body"))
                DhSecondaryButton(title: "transfer.not.received", identifier: "transfer.reject", action: model.askReject)
                    .accessibilityLabel(Text("transfer.not.received.description"))
                    .disabled(model.locked)
            }
        }
        if mode.closable {
            SectionLabel(key: "transfer.close")
            ReasonField(text: model.closeReason, problem: model.reasonProblem, identifier: "transfer.close.reason", onChange: model.setCloseReason)
                .focused($reasonFocused)
                .disabled(model.locked)
                .id(Anchor.reason)
            DebtCaption(text: String(localized: "transfer.close.notice"))
        }
    }

    @ViewBuilder private var topBanner: some View {
        switch mode {
        case .open:
            if !model.unsure { DhInfoBanner(title: "transfer.check.title", description: String(localized: "transfer.check.body"), warning: true) }
        case .settled:
            LiveBanner(title: "transfer.settled.title", text: String(localized: "transfer.settled.body"), warning: false)
            DhInfoBanner(title: "transfer.twice.title", description: String(localized: "transfer.twice.body"), warning: true)
        case .carried: LiveBanner(title: "transfer.carried.title", text: String(localized: "transfer.carried.body"))
        case .invoiceVoid: LiveBanner(title: "transfer.void.title", text: String(localized: "transfer.void.body"), warning: false)
        case .confirmed, .rejected: EmptyView()
        }
    }

    @ViewBuilder private var debtRow: some View {
        if let id = data.invoice.studentId {
            DhListGroup {
                DhListRow(title: "debt.fromInvoice", onTap: { if model.sending == nil { onOpenDebt(id, data.invoice.studentName) } }) { DhChevron() }
                    .accessibilityIdentifier("transfer.debt")
            }
        }
    }

    @ViewBuilder private var amountForm: some View {
        let note = data.debt.flatMap { amountNote(form, $0) }
        let error = note.flatMap { $0.blocks ? amountText($0) : nil }
        SectionLabel(key: "transfer.form")
        DhTextField(
            label: "transfer.amount",
            text: Binding(get: { thousands(form.typed) }, set: { model.setAmount(typedAmount($0, shown: thousands(form.typed))) }),
            prompt: "0",
            helper: error == nil ? note.flatMap(amountText).map { LocalizedStringKey(String(localized: $0)) } : nil,
            error: error.map { LocalizedStringKey(String(localized: $0)) },
            identifier: "transfer.amount",
            suffix: "đ"
        )
        .keyboardType(.numberPad)
        .focused($amountFocused)
        .disabled(model.locked)
        .id(Anchor.amount)
        dateField
        DebtCaption(text: String(localized: "transfer.method"))
    }

    private var dateField: some View {
        let first = firstPayDay(form.invoice, timeZone)
        let invalid = form.rejected.contains(.paidOn)
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text("record.paid.on").font(.subheadline.weight(.medium)).foregroundStyle(colors.onSurface).accessibilityHidden(true)
            DateSelect(
                date: parseIsoDate(form.paidOn), invalid: invalid, minDate: first.flatMap(parseIsoDate), maxDate: calendarToday(in: timeZone),
                fallback: calendarToday(in: timeZone)
            ) { model.setPaidOn(isoDate($0)) }
            .accessibilityLabel(Text("record.paid.on"))
            .accessibilityValue(Text(verbatim: invoiceDayMonthYear(form.paidOn)))
            .accessibilityIdentifier("transfer.paidOn")
            .accessibilityFocused($dateFocused)
            .disabled(model.locked)
            if invalid {
                ErrorText(text: first.map { String(localized: "record.paid.on.range \(invoiceDayMonthYear($0))") } ?? String(localized: "fees.field.invalid"),
                          identifier: "transfer.paidOn.error")
            }
        }
        .id(Anchor.date)
    }

    // MARK: - Thanh đáy

    @ViewBuilder private var bottomBanner: some View {
        if model.unsure {
            LiveBanner(title: "transfer.unsure.title", text: String(localized: "transfer.unsure.body"))
        } else if mode == .open {
            if data.debt == nil {
                let text = String(localized: "transfer.debt.failed.body")
                DhInfoBanner(
                    title: "transfer.debt.failed", description: text, actionTitle: "record.reload", onAction: { Task { await model.refresh() } },
                    warning: true, actionEnabled: !model.loading && !model.locked
                )
                .announced("\(String(localized: "transfer.debt.failed")). \(text)")
            } else if let banner {
                ClaimBannerView(banner: banner, hasClass: data.studying)
            }
        }
    }

    @ViewBuilder private func actionButton(_ proxy: ScrollViewProxy) -> some View {
        if model.unsure {
            DhPrimaryButton(title: "record.reload", isLoading: model.loading, identifier: "transfer.reload") { Task { await model.refresh() } }
        } else if mode == .open {
            let amount = form.amount > 0 ? formatVnd(form.amount) : nil
            let sending = model.sending == .confirm
            let button = DhPrimaryButton(
                title: amount.map { "transfer.confirm \($0)" } ?? "transfer.form", loadingTitle: "record.sending", isLoading: sending, identifier: "transfer.confirm"
            ) { askConfirm(proxy) }
            .disabled(!model.canConfirm)
            if let amount, !sending {
                button.accessibilityLabel(Text("transfer.confirm.description \(amount.replacing(" đ", with: ""))"))
            } else {
                button
            }
        } else {
            SendButton(title: "transfer.close", sending: model.sending != nil, identifier: "transfer.close") {
                model.askClose()
                if model.reasonProblem != nil {
                    reasonFocused = true
                    reveal(proxy, .reason)
                }
            }
            .disabled(model.locked)
        }
    }

    /// Bị chặn thì đưa về ô sai đầu tiên và đọc câu lỗi.
    private func askConfirm(_ proxy: ScrollViewProxy) {
        model.askConfirm()
        if model.confirming { amountFocused = false }
        guard !model.confirming, let now = model.form, let debt = data.debt else { return }
        if let note = amountNote(now, debt), note.blocks {
            amountFocused = true
            reveal(proxy, .amount)
            if let text = amountText(note) { AccessibilityNotification.Announcement(String(localized: text)).post() }
        } else if now.rejected.contains(.paidOn) {
            amountFocused = false
            dateFocused = true
            reveal(proxy, .date)
        }
    }
}

/// Nút viền gửi lệnh không ghi tiền.
private struct SendButton: View {
    let title: LocalizedStringKey
    let sending: Bool
    let identifier: String
    let action: () -> Void

    var body: some View { DhSecondaryButton(title: sending ? "transfer.sending" : title, identifier: identifier, action: action) }
}

private struct ClaimErrorView: View {
    let error: ClaimIssue

    var body: some View {
        if error == .offline {
            LiveBanner(title: "transfer.offline.title", text: String(localized: "transfer.offline.body"))
        } else {
            ErrorText(text: text, identifier: "transfer.error")
        }
    }

    private var text: String {
        switch error {
        case .stillPending: String(localized: "transfer.still.pending")
        case .inProgress: String(localized: "fees.error.inProgress")
        case .rateLimited: String(localized: "fees.error.rate")
        case .offline, .generic: String(localized: "transfer.error.generic")
        }
    }
}

private struct ClaimBannerView: View {
    let banner: ClaimBanner
    let hasClass: Bool

    var body: some View {
        switch banner {
        case .record(let b): RecordBannerView(banner: b, hasClass: hasClass)
        case .splitOther(let amount):
            LiveBanner(title: "transfer.split.title \(formatVnd(amount))", text: String(localized: "transfer.split.other"), warning: false)
        case .splitCarried(let amount):
            LiveBanner(title: "transfer.split.title \(formatVnd(amount))", text: String(localized: "transfer.split.carried"), warning: false)
        case .overclaimed(let claimed, let excess):
            LiveBanner(
                title: "transfer.over.title \(formatVnd(excess))",
                text: hasClass ? String(localized: "transfer.over.next \(formatVnd(claimed))") : String(localized: "transfer.over.keep \(formatVnd(claimed))"),
                warning: false
            )
        }
    }
}

// MARK: - Thẻ của lần báo

/// Đã xác nhận thì số to là số đã ghi, lấy từ khoản thu chứ không từ số phụ huynh khai (D16).
private struct ClaimCard: View {
    let data: ClaimData
    let timeZone: TimeZone
    let loading: Bool
    let onRetry: () -> Void

    @Environment(\.dhColors) private var colors

    private var claim: ClaimDTO { data.claim }

    var body: some View {
        DhCard {
            if data.mode == .confirmed {
                DebtCaption(text: String(localized: "transfer.recorded"))
                if let payment = data.payment {
                    bigAmount(payment.amount)
                } else {
                    let failed = String(localized: "transfer.payment.failed")
                    DebtCaption(text: failed).announced(failed)
                    DhTextButton(title: "retry", action: onRetry).disabled(loading)
                }
            } else {
                DebtCaption(text: String(localized: "transfer.claimed"))
                bigAmount(claim.amount)
            }
            chip
            if data.mode == .open {
                Text(verbatim: difference).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            }
            rows
            InfoRow(label: "transfer.student", value: studentText(data.invoice))
            InfoRow(label: "transfer.invoice", value: [String(localized: "transfer.period \(invoicePeriod(data.invoice.periodMonth))"), data.invoice.code]
                .compactMap { $0 }.joined(separator: " · "))
            InfoRow(label: "transfer.claimed.by", value: claim.claimedBy?.name)
            InfoRow(label: "transfer.claimed.at", value: timeDay(claim.createdAt, timeZone))
            if let note = claim.note, !note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text("transfer.note").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                DialogText(text: note)
            }
        }
    }

    private func bigAmount(_ amount: Int) -> some View {
        Text(verbatim: formatVnd(amount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityIdentifier("transfer.bigAmount")
    }

    @ViewBuilder private var chip: some View {
        switch data.mode {
        case .open, .settled, .carried: DhChip(text: String(localized: "fees.status.pending"), style: .dashed)
        case .invoiceVoid: DhChip(text: String(localized: "transfer.chip.void"), style: .dashed)
        case .rejected: liveChip("transfer.not.received")
        case .confirmed:
            if data.payment?.voidedAt != nil {
                liveChip("transfer.chip.voided")
                DebtCaption(text: String(localized: "transfer.voided.body"))
            } else {
                liveChip("transfer.chip.confirmed", .success)
            }
        }
    }

    private func liveChip(_ key: String.LocalizationValue, _ style: DhChipStyle = .outline) -> some View {
        let text = String(localized: key)
        return DhChip(text: text, style: style).announced(text)
    }

    private var difference: String {
        let remaining = data.bill.remainingAmount
        if claim.amount == remaining { return String(localized: "transfer.diff.exact") }
        return claim.amount < remaining
            ? String(localized: "transfer.diff.short \(formatVnd(remaining - claim.amount))")
            : String(localized: "transfer.diff.over \(formatVnd(claim.amount - remaining))")
    }

    @ViewBuilder private var rows: some View {
        let resolvedAt = claim.resolvedAt.map { timeDay($0, timeZone) }
        switch data.mode {
        case .open, .settled, .carried:
            if data.bill.paidAmount > 0 { InfoRow(label: "transfer.paid", value: formatVnd(data.bill.paidAmount)) }
            InfoRow(label: "transfer.remaining", value: formatVnd(data.bill.remainingAmount), bold: true)
        case .confirmed:
            InfoRow(label: "record.paid.on", value: data.payment.map { invoiceDayMonthYear($0.paidOn) })
            InfoRow(label: "transfer.confirmed.by", value: claim.resolvedBy?.name)
            InfoRow(label: "transfer.confirmed.at", value: resolvedAt)
            InfoRow(label: "transfer.claimed.amount", value: formatVnd(claim.amount))
        case .rejected:
            InfoRow(label: "transfer.rejected.by", value: claim.resolvedBy?.name)
            InfoRow(label: "transfer.rejected.at", value: resolvedAt)
        case .invoiceVoid: EmptyView()
        }
    }
}

/// Nhãn và giá trị, VoiceOver đọc liền; giá trị dài xuống dòng, căn phải; chữ rất lớn thì giá trị nằm dưới nhãn. Không có giá trị thì ẩn.
private struct InfoRow: View {
    let label: LocalizedStringKey
    let value: String?
    var bold = false

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if let value, !value.isEmpty {
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(alignment: .top, spacing: TeachHubTokens.Dimens.spacingControl))
            layout {
                Text(label).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant).layoutPriority(1)
                Text(verbatim: value).dhText(bold ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    .multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
                    .frame(maxWidth: .infinity, alignment: typeSize.isAccessibilitySize ? .leading : .trailing)
            }
            .accessibilityElement(children: .combine)
        }
    }
}

// MARK: - Ảnh biên lai

private struct PhotoCard: View {
    let data: ClaimData
    let photo: ReceiptPhoto
    let timeZone: TimeZone
    let onRetry: () -> Void
    let onView: () -> Void

    var body: some View {
        if case .failed = photo {
            PhotoFailedCard(text: String(localized: "transfer.photo.failed.body"), onRetry: onRetry)
        } else {
            DhCard {
                Button(action: onView) {
                    ZStack {
                        if case .ready(let image) = photo {
                            // Ảnh cao hơn khung: khung quyết định bố cục, ảnh chỉ phủ kín.
                            Color.clear.overlay { Image(decorative: image, scale: 1).resizable().scaledToFill() }
                        } else {
                            DhSpinner()
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: 180)
                    .clipShape(RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("transfer.photo.description \(data.claim.claimedBy?.name ?? "") \(timeDay(data.claim.createdAt, timeZone))"))
                .accessibilityIdentifier("transfer.photo")
                DhTextButton(title: "transfer.view.photo", action: onView).frame(maxWidth: .infinity, alignment: .trailing)
            }
        }
    }
}

/// Ảnh lỗi, dùng ở T11c và T11b.
struct PhotoFailedCard: View {
    let text: String
    let onRetry: () -> Void

    var body: some View {
        DhCard {
            LiveBanner(title: "transfer.photo.failed", text: text)
            DhSecondaryButton(title: "transfer.photo.retry", identifier: "transfer.photo.retry", action: onRetry)
        }
    }
}

// MARK: - Hộp thoại, sheet

/// Ô lý do bắt buộc kèm bộ đếm.
private struct ReasonField: View {
    let text: String
    let problem: FieldProblem?
    let identifier: String
    let onChange: (String) -> Void

    var body: some View {
        DhTextField(
            label: "transfer.reason",
            text: Binding(get: { text }, set: { onChange($0) }),
            helper: "transfer.reason.count \(text.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count) \(reasonMax)",
            error: problemKey(problem, nil, reasonMax),
            identifier: identifier,
            maxLines: 4
        )
    }
}

/// Bước hai trước khi ghi tiền: số tiền, học sinh, ngày, hóa đơn và phần thừa hoặc còn thiếu.
private struct ConfirmDialog: View {
    let data: ClaimData
    let debt: StudentDebtDTO
    let form: RecordForm
    let model: TransferClaimModel

    var body: some View {
        DhDialog(onDismiss: model.dismissConfirm, buttons: {
            DhDialogButtons(
                dismissTitle: "transfer.dialog.back", onDismiss: model.dismissConfirm, confirmTitle: "transfer.dialog.confirm",
                onConfirm: { Task { await model.confirm() } }, dismissIdentifier: "transfer.dialog.back", confirmIdentifier: "transfer.dialog.confirm"
            )
        }) {
            DialogTitle(text: "transfer.dialog.title \(formatVnd(form.amount)) \(data.invoice.studentName)")
            DialogText(text: effect)
            if data.studying { DialogText(text: String(localized: "transfer.dialog.receipt")) }
        }
    }

    private var effect: String {
        let day = invoiceDayMonthYear(form.paidOn)
        let period = invoicePeriod(data.invoice.periodMonth)
        let invoice = data.invoice.code.map { String(localized: "transfer.dialog.invoice \($0) \(period)") } ?? String(localized: "transfer.period \(period)")
        switch amountNote(form, debt) {
        case .short(let missing): return String(localized: "transfer.dialog.short \(day) \(invoice) \(formatVnd(missing))")
        case .over(let excess):
            return data.studying
                ? String(localized: "transfer.dialog.over.next \(day) \(invoice) \(formatVnd(excess))")
                : String(localized: "transfer.dialog.over.keep \(day) \(invoice) \(formatVnd(excess))")
        default: return String(localized: "transfer.dialog.paid \(day) \(invoice)")
        }
    }
}

/// Sheet Chưa nhận được: lý do bắt buộc, không điền sẵn; lỗi báo ngay trong sheet.
private struct RejectSheet: View {
    let model: TransferClaimModel

    @Environment(\.dhColors) private var colors
    @FocusState private var reasonFocused: Bool

    private var studying: Bool { model.data?.studying == true }
    private let quick: [String] = [String(localized: "transfer.reject.quick.missing"), String(localized: "transfer.reject.quick.photo")]

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "transfer.reject.title", onClose: model.dismissReject)
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    DialogText(text: String(localized: "transfer.reject.body"))
                    ReasonField(text: model.rejectReason, problem: model.reasonProblem, identifier: "transfer.reject.reason", onChange: model.setRejectReason)
                        .focused($reasonFocused)
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(quick, id: \.self) { text in
                            DhFilterPill(text: text, selected: model.rejectReason.trimmingCharacters(in: .whitespacesAndNewlines) == text) { model.setRejectReason(text) }
                        }
                    }
                    DebtCaption(text: studying ? String(localized: "transfer.reject.effect") : String(localized: "transfer.reject.effect.left"))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // Viền ô nhập vẽ lấn ra ngoài nửa nét.
                .padding(1)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .disabled(model.locked)
            if let error = model.error { ClaimErrorView(error: error).id(error) }
            SendButton(title: "transfer.reject.submit", sending: model.sending != nil, identifier: "transfer.reject.submit") {
                Task { await model.reject() }
                if let problem = textProblem(model.rejectReason, max: reasonMax) {
                    reasonFocused = true
                    let text = problem == .required ? String(localized: "fees.field.required") : String(localized: "fees.field.tooLong \(reasonMax)")
                    AccessibilityNotification.Announcement(text).post()
                }
            }
            .disabled(model.locked)
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .interactiveDismissDisabled(model.sending != nil)
        .presentationDetents([.large])
        .presentationBackground(colors.surface)
    }
}
