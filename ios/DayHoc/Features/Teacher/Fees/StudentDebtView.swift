import SwiftUI

/// Những thứ T10a và T11d cùng cần khi mở lẫn nhau: nguồn dữ liệu, múi giờ, báo T10 khi hóa đơn đổi, toast.
struct FeesContext {
    let fees: any FeesDataSource
    let receivables: any ReceivablesDataSource
    let timeZone: TimeZone
    let onChanged: (TeacherInvoiceDTO) -> Void
    let onToast: (String) -> Void

    @MainActor
    init(app: AppModel, onChanged: @escaping (TeacherInvoiceDTO) -> Void, onToast: @escaping (String) -> Void) {
        fees = FeesAPI(api: app.api)
        receivables = ReceivablesAPI(api: app.api)
        timeZone = app.today.timeZone
        self.onChanged = onChanged
        self.onToast = onToast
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
        .onChange(of: model.refreshError) { _, failed in
            guard failed else { return }
            context.onToast(String(localized: "today.refreshFailed"))
            model.refreshErrorShown()
        }
        .navigationDestination(item: $invoice) { next in
            TeacherInvoiceHost(context: context, invoiceId: next.invoiceId,
                               debtBelow: OpenStudentDebt(studentId: route.studentId) { invoice = nil }, onClose: { invoice = nil })
        }
    }
}

/// [T11d] Công nợ của học sinh: nợ ròng, hóa đơn, khoản thu, lời nhắc; chạm hóa đơn mở T10a. Chỉ xem.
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
        .task { await model.refresh() }
    }

    @ViewBuilder private var content: some View {
        if let debt = model.debt {
            StudentDebtBody(debt: debt, today: dayString(Date(), timeZone), timeZone: timeZone, onOpenInvoice: onOpenInvoice)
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

    var body: some View {
        let open = debt.invoices.filter(isOpenInvoice)
        let other = debt.invoices.filter { !isOpenInvoice($0) }
        let reminders = sentReminders(debt)
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                NetCard(debt: debt, today: today)
                if !open.isEmpty {
                    SectionLabel(key: "debt.section.open \(open.count)")
                    ForEach(open) { inv in OpenInvoiceCard(invoice: inv, today: today) { onOpenInvoice(inv.id) } }
                }
                SectionLabel(key: "debt.section.payments")
                if debt.payments.isEmpty {
                    DebtCaption(text: String(localized: "debt.noPayments"))
                } else {
                    DhListGroup { ForEach(debt.payments) { PaymentRow(payment: $0) } }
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
    let onOpen: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = rowStatus(invoice.status)
        let paid = invoice.paidAmount > 0
            ? String(localized: "debt.paidOf \(formatVnd(invoice.paidAmount)) \(formatVnd(invoice.totalAmount))")
            : String(localized: "fees.status.issued")
        DhCard(onTap: onOpen) {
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
        .accessibilityHint(Text("debt.openInvoice"))
        .accessibilityIdentifier("debt.invoice.\(invoice.id)")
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
            if voided { DhChip(text: String(localized: "fees.status.void"), style: .filled) }
        }
        .accessibilityElement(children: .combine)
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
        let iso = reminder.sentAt ?? reminder.scheduledFor
        return parseInstant(iso).map { "\(formatTime($0, timeZone)) \(invoiceDayMonthYear(dayString($0, timeZone)))" } ?? iso
    }
}
