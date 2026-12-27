import SwiftUI

/// Những thứ T10a và T11d cùng cần khi mở lẫn nhau: nguồn dữ liệu, múi giờ, báo T10 khi hóa đơn đổi, toast.
struct FeesContext {
    let app: AppModel
    let fees: any FeesDataSource
    let receivables: any ReceivablesDataSource
    let timeZone: TimeZone
    let onChanged: (TeacherInvoiceDTO) -> Void
    let onToast: (String) -> Void
    /// Toast đang hiện của app.
    let toast: Binding<String?>

    @MainActor
    init(app: AppModel, onChanged: @escaping (TeacherInvoiceDTO) -> Void, onToast: @escaping (String) -> Void) {
        self.app = app
        fees = FeesAPI(api: app.api)
        receivables = ReceivablesAPI(api: app.api)
        timeZone = app.today.timeZone
        self.onChanged = onChanged
        self.onToast = onToast
        toast = Binding(get: { app.toast }, set: { app.toast = $0 })
    }
}

/// [T11d] Màn đẩy; `studentName` hiện trên thanh đầu khi đang tải.
struct StudentDebtRoute: Identifiable, Hashable {
    let id = UUID()
    let studentId: String
    let studentName: String
}

/// T11d gần nhất bên dưới một T10a (có thể cách vài hóa đơn): `pop` đóng mọi màn phía trên nó.
struct OpenStudentDebt {
    let studentId: String
    let pop: () -> Void
}

/// Một chỗ trong ngăn xếp T11d. Hóa đơn nằm ngay dưới (`invoiceBelow`) thì quay về nó, không chồng thêm màn.
struct StudentDebtHost: View {
    let context: FeesContext
    let route: StudentDebtRoute
    let invoiceBelow: String?
    let onClose: () -> Void

    @State private var model: StudentDebtModel
    @State private var invoice: TeacherInvoiceRoute?

    init(context: FeesContext, route: StudentDebtRoute, invoiceBelow: String? = nil, onClose: @escaping () -> Void) {
        self.context = context
        self.route = route
        self.invoiceBelow = invoiceBelow
        self.onClose = onClose
        _model = State(initialValue: StudentDebtModel(source: context.receivables, studentId: route.studentId))
    }

    var body: some View {
        StudentDebtView(
            model: model,
            name: route.studentName,
            timeZone: context.timeZone,
            onBack: onClose,
            onOpenInvoice: { if $0 == invoiceBelow { onClose() } else if invoice == nil { invoice = TeacherInvoiceRoute(invoiceId: $0) } }
        )
        .onChange(of: model.notice) { _, notice in
            guard let notice else { return }
            context.onToast(noticeText(notice))
            model.noticeShown()
        }
        .refreshFailureToast(model.refreshError, context.toast, onShown: model.refreshErrorShown)
        .navigationDestination(item: $invoice) { next in
            TeacherInvoiceHost(context: context, invoiceId: next.invoiceId,
                               debtBelow: OpenStudentDebt(studentId: route.studentId) { invoice = nil }, onClose: { invoice = nil })
        }
    }

    private func noticeText(_ n: DebtNotice) -> String {
        switch n {
        case .paymentVoided(let amount): String(localized: "debt.void.done \(formatVnd(amount))")
        case .paymentGone: String(localized: "debt.void.gone")
        case .reminderSent: String(localized: "debt.remind.done \(model.debt?.studentName ?? route.studentName)")
        case .invoiceGone: String(localized: "fees.write.notFound")
        }
    }
}

/// [T11d] Công nợ của học sinh: nợ ròng, hóa đơn, khoản thu, lời nhắc; chạm hóa đơn mở T10a. Hủy khoản thu (T11e), gửi lời nhắc (T11f).
/// Tải lại mỗi lần hiện ra, kể cả quay về từ T10a. Cùng màn với `StudentDebtScreen` bên Android.
struct StudentDebtView: View {
    let model: StudentDebtModel
    let name: String
    let timeZone: TimeZone
    let onBack: () -> Void
    let onOpenInvoice: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.debt?.studentName ?? name,
                subtitle: model.debt.map { classText($0.enrollments.map(\.className)) },
                onBack: onBack,
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            content.frame(maxHeight: .infinity, alignment: .top)
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .overlay { dialog }
        .task { await model.refresh() }
    }

    @ViewBuilder private var dialog: some View {
        let student = model.debt?.studentName ?? name
        if let payment = model.voiding {
            VoidPaymentDialog(payment: payment, model: model, autoReminds: model.debt.flatMap(autoDunning) == true)
        } else if let invoice = model.reminding {
            RemindDialog(invoice: invoice, studentName: student, model: model, today: dayString(Date(), timeZone))
        } else if let rejection = model.rejection {
            RejectionDialog(text: rejectionText(rejection, student), onClose: model.dismissRejection)
        }
    }

    private func rejectionText(_ r: RemindRejection, _ student: String) -> String {
        switch r {
        case .tooSoon(let until?): String(localized: "debt.remind.tooSoon \(timeDay(until, timeZone))")
        case .tooSoon(nil): String(localized: "debt.remind.tooSoonUnknown")
        case .noParentAccount: String(localized: "debt.remind.noParent \(student)")
        case .studentLeft: String(localized: "debt.remind.left \(student)")
        case .classDunningDisabled: String(localized: "debt.remind.classOff")
        case .settled: String(localized: "debt.remind.settled")
        case .changed(.paid): String(localized: "debt.remind.changedPaid")
        case .changed(.void): String(localized: "debt.remind.changedVoid")
        case .changed: String(localized: "debt.remind.changedPending")
        case .other: String(localized: "debt.remind.other")
        }
    }

    @ViewBuilder private var content: some View {
        if let debt = model.debt {
            StudentDebtBody(
                debt: debt, today: dayString(Date(), timeZone), timeZone: timeZone, onOpenInvoice: onOpenInvoice,
                onRemind: model.askRemind, onVoid: { p in Task { await model.askVoid(p) } }
            )
        } else if model.notFound {
            ScrollView { DhEmptyState(title: "debt.notFound", actionTitle: "back", illustration: .wallet, action: onBack) }
        } else if model.failed {
            ScrollView {
                DhEmptyState(title: "debt.loadFailed", description: String(localized: "debts.checkNetwork"), actionTitle: "retry", illustration: .wallet) {
                    Task { await model.refresh() }
                }
            }
        } else {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                ForEach(0..<3, id: \.self) { _ in DhSkeletonCard() }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        }
    }
}

private struct StudentDebtBody: View {
    let debt: StudentDebtDTO
    let today: String
    let timeZone: TimeZone
    let onOpenInvoice: (String) -> Void
    let onRemind: (DebtInvoiceDTO) -> Void
    let onVoid: (DebtPaymentDTO) -> Void

    var body: some View {
        let open = debt.invoices.filter(isOpenInvoice)
        let other = debt.invoices.filter { !isOpenInvoice($0) }
        let reminders = sentReminders(debt)
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                NetCard(debt: debt, today: today)
                if !open.isEmpty {
                    SectionLabel(key: "debt.section.open \(open.count)")
                    ForEach(open) { inv in OpenInvoiceCard(invoice: inv, today: today, onRemind: { onRemind(inv) }) { onOpenInvoice(inv.id) } }
                }
                SectionLabel(key: "debt.section.payments")
                if debt.payments.isEmpty {
                    DebtCaption(text: String(localized: "debt.noPayments"))
                } else {
                    DhListGroup { ForEach(debt.payments) { p in PaymentRow(payment: p) { onVoid(p) } } }
                }
                if debt.payments.count >= debtPaymentsMax { DebtCaption(text: String(localized: "debt.cap.payments \(debtPaymentsMax)")) }
                if !other.isEmpty {
                    SectionLabel(key: "debt.section.other")
                    DhListGroup { ForEach(other) { inv in OtherInvoiceRow(invoice: inv) { onOpenInvoice(inv.id) } } }
                }
                if debt.invoices.count >= debtInvoicesMax { DebtCaption(text: String(localized: "debt.cap.invoices \(debtInvoicesMax)")) }
                SectionLabel(key: "debt.section.reminders")
                if reminders.isEmpty {
                    DebtCaption(text: String(localized: "debt.noReminders"))
                } else {
                    DhListGroup { ForEach(Array(reminders.enumerated()), id: \.offset) { ReminderRow(reminder: $1, timeZone: timeZone) } }
                }
                if debt.reminders.count >= debtRemindersMax { DebtCaption(text: String(localized: "debt.cap.reminders \(debtRemindersMax)")) }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }
}

/// Thẻ nợ ròng: số nợ, chip, dòng chênh khi có số dư sổ, hạn, nhắc tự động.
private struct NetCard: View {
    let debt: StudentDebtDTO
    let today: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        let ledger = debt.ledgerBalanceAmount
        DhCard {
            DebtCaption(text: String(localized: "fees.invoice.remaining"))
            Text(verbatim: formatVnd(debt.outstandingAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                .accessibilityIdentifier("debt.net")
            chip
            if neverInvoiced(debt) { DebtCaption(text: String(localized: "debt.neverInvoiced")) }
            if ledger != 0 {
                DebtMoneyLine(label: "debt.onInvoices", value: formatVnd(debt.invoiceOutstandingAmount))
                DebtMoneyLine(label: ledger > 0 ? "debt.ledger.debt" : "debt.ledger.credit", value: signedVnd(ledger))
            }
            // Nợ cũ: câu giải thích đứng ngay dưới dòng chênh; trả thừa: sau dòng hạn (mẫu TR11, TR12).
            if ledger > 0 { note }
            if let due = dueNote(debt) { DebtCaption(text: dueNoteText(due)) }
            if ledger < 0 { note }
            if let on = autoDunning(debt) {
                DebtMoneyLine(label: "debt.autoDunning", value: on ? String(localized: "debt.autoDunning.on") : String(localized: "debt.autoDunning.off"))
            }
        }
    }

    @ViewBuilder private var chip: some View {
        switch netChip(debt, today: today) {
        case nil: EmptyView()
        case .byDue(let due): DhChip(text: dueText(due), style: dueStyle(due))
        case .stillOpen: DhChip(text: String(localized: "debt.chip.stillOpen"), style: .warning)
        case .settled: DhChip(text: String(localized: "debt.chip.settled"), style: .success)
        }
    }

    private func dueStyle(_ due: DueState) -> DhChipStyle {
        switch due {
        case .overdue: .dangerFilled
        case .today: .warning
        case .due: .outline
        }
    }

    private func dueNoteText(_ due: DueNote) -> String {
        let date = invoiceDayMonthYear(due.date)
        return switch due.kind {
        case .plain: String(localized: "debts.dueOn \(date)")
        case .original: String(localized: "debt.due.original \(date)")
        case .carried: String(localized: "debt.due.carried \(date)")
        }
    }

    @ViewBuilder private var note: some View {
        if let note = ledgerNote(debt) { DebtCaption(text: noteText(note)) }
    }

    private func noteText(_ note: LedgerNote) -> String {
        switch note {
        case .debtNextInvoice: String(localized: "debt.note.debtNext")
        case .debtNoClass: String(localized: "debt.note.debtNoClass")
        case .creditNextInvoice: String(localized: "debt.note.creditNext")
        case .creditNoClass: String(localized: "debt.note.creditNoClass")
        case .creditNextInvoiceOpen: String(localized: "debt.note.creditNextOpen")
        case .creditNoClassOpen: String(localized: "debt.note.creditNoClassOpen")
        }
    }
}

private struct OpenInvoiceCard: View {
    let invoice: DebtInvoiceDTO
    let today: String
    let onRemind: () -> Void
    let onOpen: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = rowStatus(invoice.status)
        let paid = invoice.paidAmount > 0
            ? String(localized: "debt.paidOf \(formatVnd(invoice.paidAmount)) \(formatVnd(invoice.totalAmount))")
            : String(localized: "fees.status.issued")
        // Nút nhắc là nút riêng trong thẻ, nên chỉ phần thông tin mở hóa đơn.
        DhCard {
            Button(action: onOpen) { info(status, paid).contentShape(Rectangle()) }
                .buttonStyle(.plain)
                .accessibilityHint(Text("debt.openInvoice"))
                .accessibilityIdentifier("debt.invoice.\(invoice.id)")
            if canRemind(invoice) { DhSecondaryButton(title: "debt.remind", identifier: "debt.remind.\(invoice.id)", action: onRemind) }
            if status == .pendingConfirmation {
                DhInfoBanner(title: "debt.pending.title", description: String(localized: "debt.pending.body"))
            }
        }
    }

    private func info(_ status: InvoiceStatus, _ paid: String) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
            HStack {
                Text("debt.invoiceTitle \(invoicePeriod(invoice.periodMonth))").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                DhChevron()
            }
            if status == .pendingConfirmation {
                DhChip(text: String(localized: "fees.status.pending"), style: .dashed)
            } else if let badge = invoiceBadge(status, dueDate: invoice.dueDate, remaining: invoice.remainingAmount, today: today) {
                InvoiceBadgeChip(badge: badge, dueDate: invoice.dueDate)
            }
            DebtMoneyLine(label: "fees.invoice.remaining", value: formatVnd(invoice.remainingAmount))
            DebtCaption(text: [invoice.code, paid].compactMap { $0 }.joined(separator: " · "))
        }
    }
}

private struct OtherInvoiceRow: View {
    let invoice: DebtInvoiceDTO
    let onOpen: () -> Void

    var body: some View {
        let status = switch rowStatus(invoice.status) {
        case .paid: String(localized: "fees.status.paid")
        case .void: String(localized: "fees.status.void")
        // Hết còn nợ mà chưa trả đủ: phần còn lại đã sang hóa đơn kỳ sau.
        default: String(localized: "invoice.badge.carried")
        }
        DhListRow(
            title: "debt.invoiceTitle \(invoicePeriod(invoice.periodMonth))",
            subtitle: [invoice.code, status].compactMap { $0 }.joined(separator: " · "),
            onTap: onOpen
        ) {
            LineAmount(amount: invoice.totalAmount)
            DhChevron()
        }
        .accessibilityIdentifier("debt.invoice.\(invoice.id)")
    }
}

private struct PaymentRow: View {
    let payment: DebtPaymentDTO
    let onVoid: () -> Void

    var body: some View {
        let voided = payment.voidedAt != nil
        let method: String? = switch payment.method {
        case "bank_transfer": String(localized: "debt.method.transfer")
        case "cash": String(localized: "debt.method.cash")
        default: nil
        }
        let lines = [
            [method, invoiceDayMonthYear(payment.paidOn), payment.invoiceCode].compactMap { $0 }.joined(separator: " · "),
            filled(payment.note).map { String(localized: "debt.payment.note \($0)") },
            voided ? filled(payment.voidReason).map { String(localized: "debt.payment.voidReason \($0)") } : nil,
        ]
        DhListRow(title: "\(formatVnd(payment.amount))", subtitle: lines.compactMap { $0 }.joined(separator: "\n")) {
            if voided {
                DhChip(text: String(localized: "fees.status.void"), style: .filled)
            } else {
                Menu {
                    Button("debt.void.action", action: onVoid)
                } label: {
                    Image("ic_dots_three").renderingMode(.template).resizable().frame(width: 24, height: 24)
                        .frame(width: TeachHubTokens.Dimens.touchTarget, height: TeachHubTokens.Dimens.touchTarget)
                }
                .accessibilityLabel(Text("fees.invoice.more"))
                .accessibilityIdentifier("debt.payment.more.\(payment.id)")
            }
        }
        .accessibilityElement(children: voided ? .combine : .contain)
    }

    private func filled(_ s: String?) -> String? {
        s.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
    }
}

private struct ReminderRow: View {
    let reminder: DebtReminderDTO
    let timeZone: TimeZone

    var body: some View {
        let kind = reminder.kind == "manual" ? String(localized: "debt.reminder.manual") : String(localized: "debt.reminder.auto")
        let offset = if reminder.offsetDays > 0 {
            String(localized: "debt.reminder.overdue \(reminder.offsetDays)")
        } else if reminder.offsetDays < 0 {
            String(localized: "debt.reminder.before \(-reminder.offsetDays)")
        } else {
            String(localized: "debt.reminder.due")
        }
        DhListRow(title: "\(kind) · \(time)", subtitle: [reminder.invoiceCode, offset].compactMap { $0 }.joined(separator: " · ")) { EmptyView() }
            .accessibilityElement(children: .combine)
    }

    private var time: String {
        timeDay(reminder.sentAt ?? reminder.scheduledFor, timeZone)
    }
}

/// "HH:mm dd/MM/yyyy"; không đọc được thì giữ nguyên.
private func timeDay(_ iso: String, _ tz: TimeZone) -> String {
    parseInstant(iso).map { "\(formatTime($0, tz)) \(invoiceDayMonthYear(dayString($0, tz)))" } ?? iso
}

/// [T11e] Hủy khoản thu: nói số tiền và hậu quả, lý do bắt buộc. Lỗi hiện ngay trong hộp, đang gửi thì khóa cả hộp.
private struct VoidPaymentDialog: View {
    let payment: DebtPaymentDTO
    let model: StudentDebtModel
    let autoReminds: Bool

    private enum Anchor { case reason, error }

    @FocusState private var reasonFocused: Bool

    var body: some View {
        let removed = model.voidInvoice.map { overpaidRemoved($0, amount: payment.amount) } ?? 0
        ScrollViewReader { proxy in
            DhDialog(onDismiss: dismiss, buttons: {
                DhDialogButtons(
                    dismissTitle: "debt.void.keep",
                    onDismiss: dismiss,
                    confirmTitle: "debt.void.action",
                    onConfirm: confirm,
                    loading: model.sending,
                    loadingTitle: "fees.void.sending",
                    dismissIdentifier: "debt.void.keep",
                    confirmIdentifier: "debt.void.confirm"
                )
            }) {
                DialogTitle(text: "debt.void.title \(formatVnd(payment.amount))")
                DialogText(text: effect(removed))
                if removed > 0 { DialogText(text: String(localized: "debt.void.overpaid \(formatVnd(removed))")) }
                DialogText(text: autoReminds ? String(localized: "debt.void.parentReminded") : String(localized: "debt.void.parent"))
                DialogText(text: String(localized: "debt.void.final"))
                DhTextField(
                    label: "fees.void.reason",
                    text: Binding(get: { model.voidReason }, set: { model.setVoidReason($0) }),
                    prompt: "debt.void.reasonHint",
                    error: problemKey(model.voidProblem, nil, reasonMax),
                    identifier: "debt.void.reason",
                    maxLines: 3
                )
                .focused($reasonFocused)
                .disabled(model.sending)
                .id(Anchor.reason)
                if let e = model.writeError {
                    ErrorText(text: debtWriteErrorText(e, network: String(localized: "debt.void.network"), failed: String(localized: "debt.void.failed")),
                              identifier: "debt.writeError").id(Anchor.error)
                }
            }
            .onChange(of: model.writeError) { _, error in if error != nil { scroll(proxy, .error) } }
            // Bàn phím mở: hệ thống chỉ cuộn đủ thấy con trỏ, viền dưới ô còn bị cắt.
            .onChange(of: reasonFocused) { _, focused in if focused { scroll(proxy, .reason) } }
        }
    }

    private func effect(_ removed: Int) -> String {
        guard let inv = model.voidInvoice else { return String(localized: "debt.void.effectUnknown \(payment.invoiceCode ?? "")") }
        let code = inv.code ?? payment.invoiceCode ?? ""
        let period = invoicePeriod(inv.periodMonth)
        return removed == 0 ? String(localized: "debt.void.effect \(code) \(period)") : String(localized: "debt.void.effectOver \(code) \(period)")
    }

    private func dismiss() { Task { await model.dismissVoid() } }

    private func confirm() {
        // Hạ bàn phím để câu lỗi dưới ô lý do không bị khuất.
        reasonFocused = false
        Task {
            await model.confirmVoid()
            if model.voidProblem != nil { reasonFocused = true }
        }
    }

    private func scroll(_ proxy: ScrollViewProxy, _ anchor: Anchor) {
        Task { withAnimation { proxy.scrollTo(anchor, anchor: .bottom) } }
    }
}

/// [T11f] Gửi lời nhắc cho một hóa đơn.
private struct RemindDialog: View {
    let invoice: DebtInvoiceDTO
    let studentName: String
    let model: StudentDebtModel
    let today: String

    var body: some View {
        ScrollViewReader { proxy in
            DhDialog(onDismiss: dismiss, buttons: {
                DhDialogButtons(
                    dismissTitle: "cancel",
                    onDismiss: dismiss,
                    confirmTitle: "debt.remind.confirm",
                    onConfirm: { Task { await model.confirmRemind() } },
                    loading: model.sending,
                    loadingTitle: "debt.remind.sending",
                    dismissIdentifier: "debt.remind.cancel",
                    confirmIdentifier: "debt.remind.confirm"
                )
            }) {
                DialogTitle(text: "debt.remind.title \(studentName)")
                DialogText(text: String(
                    localized: "debt.remind.body \(invoicePeriod(invoice.periodMonth)) \(invoice.code ?? "") \(formatVnd(invoice.remainingAmount)) \(due)"
                ))
                DialogText(text: String(localized: "debt.remind.quiet"))
                if let e = model.writeError {
                    ErrorText(text: debtWriteErrorText(e, network: String(localized: "debt.remind.network"), failed: String(localized: "debt.remind.failed")),
                              identifier: "debt.writeError").id("error")
                }
            }
            .onChange(of: model.writeError) { _, error in
                if error != nil { Task { withAnimation { proxy.scrollTo("error", anchor: .bottom) } } }
            }
        }
    }

    private var due: String {
        switch invoiceDue(invoice.dueDate, today: today) {
        case nil: ""
        case .overdue(let days): String(localized: "debt.remind.overdue \(days)")
        case .today: String(localized: "debt.remind.dueToday")
        case .due(let date): String(localized: "debt.remind.due \(invoiceDayMonth(date))")
        }
    }

    private func dismiss() { Task { await model.dismissRemind() } }
}

private struct RejectionDialog: View {
    let text: String
    let onClose: () -> Void

    var body: some View {
        DhDialog(onDismiss: onClose, buttons: { DhPrimaryButton(title: "debt.remind.close", identifier: "debt.remind.close", action: onClose) }) {
            DialogTitle(text: "debt.remind.rejected")
            DialogText(text: text)
        }
    }
}

private struct DialogTitle: View {
    let text: LocalizedStringKey

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(text).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
    }
}

private struct DialogText: View {
    let text: String

    @Environment(\.dhColors) private var colors

    var body: some View { Text(verbatim: text).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface) }
}

private func debtWriteErrorText(_ e: InvoiceWriteError, network: String, failed: String) -> String {
    switch e {
    case .network: network
    case .inProgress: String(localized: "fees.error.inProgress")
    case .rateLimited: String(localized: "fees.error.rate")
    default: failed
    }
}
