import SwiftUI

/// Những thứ T10a, T11d và T11c cùng cần khi mở lẫn nhau: nguồn dữ liệu, múi giờ, báo T10 khi hóa đơn đổi, toast.
struct FeesContext {
    let app: AppModel
    let fees: any FeesDataSource
    let receivables: any ReceivablesDataSource
    let claims: any TransferClaimDataSource
    let images: any ImageLoading
    let timeZone: TimeZone
    /// Dấu của lần ghi thu chưa rõ kết quả, và chủ của chúng.
    let attempts: any PaymentAttemptStore
    let owner: @MainActor () async -> OutboxOwner?
    let onChanged: (TeacherInvoiceDTO) -> Void
    let onToast: (String) -> Void
    /// Toast đang hiện của app.
    let toast: Binding<String?>
    let connectivity: any ConnectivityMonitor
    /// Ngày của lịch chuyển lớp đang chờ của em.
    let transferOn: @MainActor (_ studentId: String) async throws -> String?

    @MainActor
    init(app: AppModel, onChanged: @escaping (TeacherInvoiceDTO) -> Void, onToast: @escaping (String) -> Void) {
        self.app = app
        fees = FeesAPI(api: app.api)
        receivables = ReceivablesAPI(api: app.api)
        let classes = ClassesAPI(api: app.api)
        transferOn = { transferDate(try await classes.studentProfile($0)) }
        claims = TransferClaimAPI(api: app.api)
        images = SignedImages(api: app.api)
        timeZone = app.today.timeZone
        attempts = app.attendance.store
        owner = { await app.currentOwner() }
        self.onChanged = onChanged
        self.onToast = onToast
        connectivity = app.connectivity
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
    @State private var claim: TransferClaimRoute?
    @State private var online: Bool

    init(context: FeesContext, route: StudentDebtRoute, invoiceBelow: String? = nil, onClose: @escaping () -> Void) {
        self.context = context
        self.route = route
        self.invoiceBelow = invoiceBelow
        self.onClose = onClose
        let connectivity = context.connectivity
        _model = State(initialValue: StudentDebtModel(
            source: context.receivables, studentId: route.studentId, store: context.attempts, owner: context.owner, timeZone: context.timeZone,
            online: { connectivity.isOnline }, transferOn: { try await context.transferOn(route.studentId) }
        ))
        _online = State(initialValue: connectivity.isOnline)
    }

    var body: some View {
        StudentDebtView(
            model: model,
            name: route.studentName,
            timeZone: context.timeZone,
            online: online,
            onBack: onClose,
            onOpenInvoice: { if $0 == invoiceBelow { onClose() } else if invoice == nil { invoice = TeacherInvoiceRoute(invoiceId: $0) } },
            onOpenClaim: { if claim == nil { claim = TransferClaimRoute(invoiceId: $0) } }
        )
        .trackOnline(context.connectivity, $online)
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
        .navigationDestination(item: $claim) { next in
            TransferClaimHost(context: context, route: next, debtBelow: OpenStudentDebt(studentId: route.studentId) { claim = nil }, onClose: { claim = nil })
        }
    }

    private func noticeText(_ n: DebtNotice) -> String {
        switch n {
        case .paymentVoided(let amount): String(localized: "debt.void.done \(formatVnd(amount))")
        case .paymentGone: String(localized: "debt.void.gone")
        case .reminderSent: String(localized: "debt.remind.done \(model.debt?.studentName ?? route.studentName)")
        case .invoiceGone: String(localized: "fees.write.notFound")
        case .paymentRecorded(let amount): String(localized: "record.done \(formatVnd(amount))")
        case .recordedThenVoided: String(localized: "record.done.voided")
        case .notRecorded(.claimPending): String(localized: "record.blocked.claim")
        case .notRecorded(.paid): String(localized: "record.blocked.paid")
        case .notRecorded(.void): String(localized: "record.blocked.void")
        case .notRecorded(.carried): String(localized: "record.blocked.carried")
        case .notRecorded(nil): String(localized: "record.error.generic")
        case .attemptSeen(let amount): String(localized: "unsure.seen.done \(formatVnd(amount))")
        case .attemptDiscarded(let amount): String(localized: "unsure.discard.done \(formatVnd(amount))")
        case .resendOffline: String(localized: "unsure.still")
        case .storeFailed: String(localized: "unsure.store.failed")
        case .dunningChanged(let on):
            on ? String(localized: "studentDunning.doneOn \(model.debt?.studentName ?? route.studentName)")
                : String(localized: "studentDunning.doneOff \(model.debt?.studentName ?? route.studentName)")
        case .dunningFailed: String(localized: "studentDunning.failed")
        }
    }
}

/// [T11d] Công nợ của học sinh: nợ ròng, hóa đơn, khoản thu, lời nhắc; chạm hóa đơn mở T10a. Ghi thu (T11a), hủy khoản thu (T11e),
/// gửi lời nhắc (T11f). Hóa đơn còn lần ghi chưa rõ kết quả: chỉ gửi lại, hoặc đối chiếu ở mục Khoản thu (L16b).
/// Tải lại mỗi lần hiện ra, kể cả quay về từ T10a. Cùng màn với `StudentDebtScreen` bên Android.
struct StudentDebtView: View {
    @Environment(\.coverCloses) private var coverCloses
    let model: StudentDebtModel
    let name: String
    let timeZone: TimeZone
    let online: Bool
    let onBack: () -> Void
    let onOpenInvoice: (String) -> Void
    /// Lần báo đang chờ của hóa đơn (T11c).
    let onOpenClaim: (String) -> Void

    /// Tăng một = cuộn tới mục Khoản thu.
    @State private var toPayments = 0
    /// Bấm "Xem khoản thu" trong sheet: đợi sheet đóng hẳn, VoiceOver mới chuyển được sang màn dưới.
    @State private var viewPaymentsOnClose = false

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.debt?.studentName ?? name,
                subtitle: model.debt.map { classText($0.enrollments.map(\.className)) },
                // Đang đổi nhắc nợ: chờ biết kết quả.
                onBack: { if !model.dunning.busy { onBack() } },
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            content.frame(maxHeight: .infinity, alignment: .top)
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .overlay { dialog }
        .sheet(item: Binding(get: { model.record }, set: { if $0 == nil { Task { await model.dismissRecord() } } }), onDismiss: {
            if viewPaymentsOnClose { toPayments += 1 }
            viewPaymentsOnClose = false
        }) { _ in
            if let form = model.record, let debt = model.debt {
                RecordPaymentSheet(form: form, debt: debt, model: model, timeZone: timeZone) {
                    viewPaymentsOnClose = true
                    Task { await model.dismissRecord() }
                }
            }
        }
        .task(id: coverCloses) { await model.refresh() }
        // Lần ghi thu chưa rõ kết quả đã lưu trên máy, rời màn không mất.
        .reportUnsaved(
            model.voiding != nil && !model.voidReason.isBlank || model.hasUnsavedRecord,
            saving: model.dunning.busy || model.sending || model.record?.sending == true || model.resending != nil,
            model.voiding != nil && model.writeError?.unsure == true ? .sent : .form
        )
    }

    @ViewBuilder private var dialog: some View {
        let student = model.debt?.studentName ?? name
        if let payment = model.voiding {
            VoidPaymentDialog(payment: payment, model: model, autoReminds: model.debt.flatMap(autoDunning) == true)
        } else if let invoice = model.reminding {
            RemindDialog(invoice: invoice, studentName: student, model: model, today: dayString(Date(), timeZone))
        } else if let attempt = model.discarding {
            DiscardDialog(attempt: attempt, model: model)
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
                debt: debt, model: model, today: dayString(Date(), timeZone), timeZone: timeZone, online: online, toPayments: $toPayments,
                onOpenInvoice: onOpenInvoice, onOpenClaim: onOpenClaim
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
    let model: StudentDebtModel
    let today: String
    let timeZone: TimeZone
    let online: Bool
    @Binding var toPayments: Int
    let onOpenInvoice: (String) -> Void
    let onOpenClaim: (String) -> Void

    @AccessibilityFocusState private var paymentsFocused: Bool

    var body: some View {
        let open = debt.invoices.filter(isOpenInvoice)
        let other = debt.invoices.filter { !isOpenInvoice($0) }
        let reminders = sentReminders(debt)
        ScrollViewReader { proxy in
            ScrollView { sections(open, other, reminders) }
                .onChange(of: toPayments) {
                    withAnimation { proxy.scrollTo(Self.payments, anchor: .top) }
                    paymentsFocused = true
                }
        }
    }

    private static let payments = "payments"

    private func card(_ inv: DebtInvoiceDTO) -> some View {
        InvoiceCard(invoice: inv, model: model, today: today, onViewPayments: { toPayments += 1 }, onOpenClaim: { onOpenClaim(inv.id) }) { onOpenInvoice(inv.id) }
    }

    @ViewBuilder private func sections(_ open: [DebtInvoiceDTO], _ other: [DebtInvoiceDTO], _ reminders: [DebtReminderDTO]) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            if model.attemptsUnread {
                DhInfoBanner(
                    title: "unsure.unread.title", description: String(localized: "unsure.unread.body"), actionTitle: "retry",
                    onAction: { Task { await model.refresh() } }, warning: true, actionEnabled: !model.loading
                )
            }
            NetCard(debt: debt, today: today, model: model, online: online)
            if !open.isEmpty {
                SectionLabel(key: "debt.section.open \(open.count)")
                ForEach(open) { card($0) }
            }
            SectionLabel(key: "debt.section.payments").accessibilityFocused($paymentsFocused).id(Self.payments)
            ForEach(model.attempts) { a in
                ReconcileCard(attempt: a, listed: debt.invoices.contains { $0.id == a.mark.invoiceId }, model: model, timeZone: timeZone)
            }
            if debt.payments.isEmpty {
                DebtCaption(text: String(localized: "debt.noPayments"))
            } else {
                DhListGroup { ForEach(debt.payments) { p in PaymentRow(payment: p) { Task { await model.askVoid(p) } } } }
            }
            if debt.payments.count >= debtPaymentsMax { DebtCaption(text: String(localized: "debt.cap.payments \(debtPaymentsMax)")) }
            if !other.isEmpty {
                SectionLabel(key: "debt.section.other")
                let settled = other.filter { model.attemptFor($0.id) == nil }
                ForEach(other.filter { model.attemptFor($0.id) != nil }) { card($0) }
                if !settled.isEmpty { DhListGroup { ForEach(settled) { inv in OtherInvoiceRow(invoice: inv) { onOpenInvoice(inv.id) } } } }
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

/// Thẻ nợ ròng: số nợ, chip, dòng chênh khi có số dư sổ, hạn, nhắc tự động.
private struct NetCard: View {
    let debt: StudentDebtDTO
    let today: String
    let model: StudentDebtModel
    let online: Bool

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
            if debt.tenantDunningEnabled != nil {
                StudentDunningRow(debt: debt, dunning: model.dunning, online: online, lockedUntil: model.transferOn) { on in
                    Task { await model.setDunning(on) }
                } onReload: {
                    Task { await model.refresh() }
                }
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

private struct InvoiceCard: View {
    let invoice: DebtInvoiceDTO
    let model: StudentDebtModel
    let today: String
    let onViewPayments: () -> Void
    let onOpenClaim: () -> Void
    let onOpen: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = rowStatus(invoice.status)
        let paid = invoice.paidAmount > 0
            ? String(localized: "debt.paidOf \(formatVnd(invoice.paidAmount)) \(formatVnd(invoice.totalAmount))")
            : String(localized: "fees.status.issued")
        // Nút ghi thu, nhắc là nút riêng trong thẻ, nên chỉ phần thông tin mở hóa đơn.
        DhCard {
            Button(action: onOpen) { info(status, paid).contentShape(Rectangle()) }
                .buttonStyle(.plain)
                .accessibilityHint(Text("debt.openInvoice"))
                .accessibilityIdentifier("debt.invoice.\(invoice.id)")
            if let attempt = model.attemptFor(invoice.id) {
                UnsureActions(attempt: attempt, model: model, onViewPayments: onViewPayments)
            } else if canRecord(invoice), !model.attemptsUnread {
                DhPrimaryButton(title: "record.action", identifier: "debt.record.\(invoice.id)") { model.askRecord(invoice) }
                DhSecondaryButton(title: "debt.remind", identifier: "debt.remind.\(invoice.id)") { model.askRemind(invoice) }
            } else if status == .pendingConfirmation {
                PendingClaimEntry(onOpen: onOpenClaim)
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

/// Banner và lối xử lý thay nút ghi thu và nhắc khi hóa đơn còn lần ghi chưa rõ (TR62, TR64, TR65).
private struct UnsureActions: View {
    let attempt: UnsureAttempt
    let model: StudentDebtModel
    let onViewPayments: () -> Void

    var body: some View {
        let id = attempt.mark.invoiceId
        let refused = attempt.problem?.refused == true
        let sending = model.resending == id
        LiveBanner(title: refused ? "unsure.refused.title" : "unsure.card.title \(formatVnd(attempt.body.amount))", text: text(refused))
        if attempt.resendable, !refused {
            ResendButton(identifier: "unsure.resend.\(id)", sending: sending) { Task { await model.resend(id) } }
        } else {
            DhPrimaryButton(title: "unsure.view.payments", loadingTitle: "unsure.resending", isLoading: sending, identifier: "unsure.viewPayments.\(id)", action: onViewPayments)
            if attempt.resendable {
                DhTextButton(title: "unsure.resend") { Task { await model.resend(id) } }.frame(maxWidth: .infinity).disabled(sending)
                    .accessibilityIdentifier("unsure.resend.\(id)")
            }
        }
    }

    private func text(_ refused: Bool) -> String {
        if let problem = attempt.problem, refused { return "\(problemReason(problem)) \(String(localized: "unsure.refused.check"))" }
        if !attempt.resendable { return String(localized: "unsure.expired") }
        return attempt.problem.map(problemReason) ?? String(localized: "unsure.card.body")
    }
}

/// Khối đối chiếu đầu mục Khoản thu, mỗi lần ghi chưa rõ một khối. `listed` = hóa đơn có thẻ riêng trên màn.
private struct ReconcileCard: View {
    let attempt: UnsureAttempt
    let listed: Bool
    let model: StudentDebtModel
    let timeZone: TimeZone

    @Environment(\.dhColors) private var colors

    var body: some View {
        let id = attempt.mark.invoiceId
        DhCard {
            if !listed {
                if let problem = attempt.problem { DialogText(text: problemReason(problem)).announced(problemReason(problem)).id(problemReason(problem)) }
                if attempt.resendable { ResendButton(identifier: "unsure.resend.\(id)", sending: model.resending == id) { Task { await model.resend(id) } } }
            }
            Text("unsure.question \(formatVnd(attempt.body.amount)) \(attempt.mark.invoiceCode ?? "")")
                .dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            if model.loading {
                DebtCaption(text: String(localized: "unsure.loading"))
            } else if model.fresh {
                let b = attempt.body
                DebtCaption(text: String(localized: "unsure.detail \(methodText(b.method) ?? "") \(invoiceDayMonthYear(b.paidOn)) \(sentAt(attempt, timeZone))"))
            } else {
                DebtCaption(text: String(localized: "unsure.not.loaded"))
                DhTextButton(title: "retry") { Task { await model.refresh() } }.frame(maxWidth: .infinity)
            }
            Group {
                DhSecondaryButton(title: "unsure.seen", identifier: "unsure.seen.\(id)") { Task { await model.markSeen(id) } }
                DhSecondaryButton(title: "unsure.discard", identifier: "unsure.discard.\(id)") { model.askDiscard(id) }
            }
            .disabled(!model.canReconcile)
        }
    }
}

/// TR67.
private struct DiscardDialog: View {
    let attempt: UnsureAttempt
    let model: StudentDebtModel

    var body: some View {
        DhDialog(onDismiss: model.dismissDiscard, buttons: {
            DhDialogButtons(
                dismissTitle: "back", onDismiss: model.dismissDiscard, confirmTitle: "unsure.discard.confirm",
                onConfirm: { Task { await model.confirmDiscard() } }, dismissIdentifier: "unsure.discard.back", confirmIdentifier: "unsure.discard.confirm"
            )
        }) {
            DialogTitle(text: "unsure.discard.title \(formatVnd(attempt.body.amount))")
            DialogText(text: String(localized: "unsure.discard.body \(attempt.mark.invoiceCode ?? "")"))
            DialogText(text: String(localized: "unsure.discard.warning"))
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
        let lines = [
            [methodText(payment.method), invoiceDayMonthYear(payment.paidOn), payment.invoiceCode].compactMap { $0 }.joined(separator: " · "),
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
func timeDay(_ iso: String, _ tz: TimeZone) -> String {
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

struct DialogTitle: View {
    let text: LocalizedStringKey

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(text).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
    }
}

struct DialogText: View {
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
