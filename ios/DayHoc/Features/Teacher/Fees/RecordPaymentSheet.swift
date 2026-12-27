import SwiftUI

/// [T11a] Đánh dấu đã thu: đầu và chân sheet đứng yên, phần nhập liệu cuộn. Gửi mà mất phản hồi thì sheet đổi thành lần ghi chưa rõ
/// (TR21), không sửa được nội dung. Cùng màn với `RecordPaymentSheet` bên Android.
struct RecordPaymentSheet: View {
    let form: RecordForm
    let debt: StudentDebtDTO
    let model: StudentDebtModel
    let timeZone: TimeZone
    let onViewPayments: () -> Void

    private enum Anchor { case amount, date, note, banner }

    @Environment(\.dhColors) private var colors
    @FocusState private var amountFocused: Bool
    @State private var height: CGFloat = .infinity
    /// Vùng thấp hơn mức này (nhân theo cỡ chữ) thì banner cuộn cùng phần nhập liệu.
    // shortcut: ngưỡng ước tính như Android, chỉnh khi thử trên máy thấp.
    @ScaledMetric private var compactHeight: CGFloat = 340

    private var id: String { form.invoice.id }
    private var hasClass: Bool { !debt.enrollments.isEmpty }
    private var note: AmountNote? { amountNote(form, debt) }

    var body: some View {
        let unsure = form.sending ? nil : model.attemptFor(id)
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "record.action", onClose: { Task { await model.dismissRecord() } })
            if let unsure { unsureBody(unsure) } else { formBody }
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        .interactiveDismissDisabled(form.sending || model.resending == id)
        .presentationDetents([.large])
        .presentationBackground(colors.surface)
    }

    /// `banner` rỗng thì không chiếm chỗ; vùng thấp thì banner vào cuối phần cuộn.
    private func layout(
        @ViewBuilder content: () -> some View, @ViewBuilder banner: () -> some View, @ViewBuilder footer: () -> some View
    ) -> some View {
        let compact = height < compactHeight
        return VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    content()
                    if compact { banner() }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // Viền ô nhập vẽ lấn ra ngoài nửa nét.
                .padding(1)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            if !compact { banner() }
            footer()
        }
    }

    private var invoiceLine: some View {
        Text("record.invoice \(debt.studentName) \(invoicePeriod(form.invoice.periodMonth)) \(form.invoice.code ?? "")")
            .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
    }

    // MARK: - Nhập liệu

    private var formBody: some View {
        ScrollViewReader { proxy in
            layout {
                fields.disabled(form.busy)
            } banner: {
                if form.claimPending {
                    LiveBanner(title: "debt.pending.title", text: String(localized: "debt.pending.body")).id(Anchor.banner)
                } else if let banner = recordBanner(form, debt) {
                    RecordBannerView(banner: banner, hasClass: hasClass).id(Anchor.banner)
                }
            } footer: {
                if let error = form.error { ErrorText(text: errorText(error), identifier: "record.error").id(error) }
                DhPrimaryButton(
                    title: submitTitle, loadingTitle: form.sending ? "record.sending" : submitTitle, isLoading: form.busy, identifier: "record.submit",
                    action: submit
                )
                .disabled(form.claimPending)
            }
            // Sang "Một phần" thì bàn phím số tự mở.
            .onChange(of: form.full) { _, full in amountFocused = !full }
            .onChange(of: form.rejected) { reveal(proxy) }
            .onChange(of: form.stale) { reveal(proxy) }
            .onChange(of: form.reload) { reveal(proxy) }
            .onChange(of: form.claimPending) { _, pending in
                if pending {
                    amountFocused = false
                    reveal(proxy)
                }
            }
        }
    }

    private var submitTitle: LocalizedStringKey {
        if form.reload != nil { return "record.reload" }
        return form.amount > 0 ? "record.submit \(formatVnd(form.amount))" : "record.submit.empty"
    }

    private func submit() {
        Task { await model.submitRecord() }
        // Bị chặn vì ô tiền: đưa con trỏ về ô và đọc câu lỗi.
        var pressed = form
        pressed.missing = true
        if !form.busy, form.reload == nil, let note = amountNote(pressed, debt), note.blocks {
            amountFocused = !form.full
            if let key = amountText(note) { AccessibilityNotification.Announcement(String(localized: key)).post() }
        }
    }

    /// Đợi khối vừa hiện có trong bố cục rồi mới cuộn.
    private func reveal(_ proxy: ScrollViewProxy) {
        let anchor: Anchor? = if form.claimPending {
            .banner
        } else if note?.blocks == true {
            .amount
        } else if form.rejected.contains(.paidOn) {
            .date
        } else if form.rejected.contains(.note) {
            .note
        } else if form.stale || form.reload == .failed {
            .banner
        } else {
            nil
        }
        if let anchor { Task { withAnimation { proxy.scrollTo(anchor, anchor: .bottom) } } }
    }

    @ViewBuilder private var fields: some View {
        let remaining = formatVnd(form.invoice.remainingAmount)
        let error = note.flatMap { $0.blocks ? amountText($0) : nil }
        invoiceLine
        Text("record.remaining \(remaining)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
        if debt.ledgerBalanceAmount < 0 {
            let credit = formatVnd(-debt.ledgerBalanceAmount)
            Text(hasClass ? "record.credit \(credit) \(remaining)" : "record.credit.no.class \(credit) \(remaining)")
                .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
        DhSegmented(options: [String(localized: "record.full"), String(localized: "record.part")], selectedIndex: form.full ? 0 : 1) { model.setFull($0 == 0) }
        DhMoneyField(
            label: "record.amount",
            digits: {
                let form = model.record ?? form
                return form.full ? String(form.invoice.remainingAmount) : form.typed
            },
            prompt: "0",
            helper: error == nil ? note.flatMap(amountText).map { LocalizedStringKey(String(localized: $0)) } : nil,
            error: error.map { LocalizedStringKey(String(localized: $0)) },
            identifier: "record.amount",
            onInput: model.setAmount
        )
        .focused($amountFocused)
        .disabled(form.full)
        .id(Anchor.amount)
        DhSegmented(options: [String(localized: "debt.method.transfer"), String(localized: "debt.method.cash")], selectedIndex: form.method == .transfer ? 0 : 1) {
            model.setMethod($0 == 0 ? .transfer : .cash)
        }
        dateField
        DhTextField(
            label: "record.note",
            text: Binding(get: { form.note }, set: { model.setNote($0) }),
            prompt: "record.note.hint",
            error: noteTooLong(form.note) ? "fees.field.tooLong \(paymentNoteMax)" : form.rejected.contains(.note) ? "fees.field.invalid" : nil,
            identifier: "record.note",
            maxLines: 3
        )
        .id(Anchor.note)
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
            .accessibilityIdentifier("record.paidOn")
            if invalid {
                ErrorText(text: first.map { String(localized: "record.paid.on.range \(invoiceDayMonthYear($0))") } ?? String(localized: "fees.field.invalid"),
                          identifier: "record.paidOn.error")
            }
        }
        .id(Anchor.date)
    }

    private func errorText(_ e: RecordError) -> String {
        switch e {
        case .notSaved: String(localized: "record.error.not.saved")
        case .rateLimited: String(localized: "fees.error.rate")
        case .generic: String(localized: "record.error.generic")
        }
    }

    // MARK: - Chưa rõ kết quả

    private func unsureBody(_ a: UnsureAttempt) -> some View {
        let sending = model.resending == id
        return layout {
            invoiceLine
            Text(verbatim: [
                String(localized: "unsure.last \(formatVnd(a.body.amount)) \(methodText(a.body.method) ?? "")"),
                String(localized: "unsure.sent \(invoiceDayMonthYear(a.body.paidOn)) \(sentAt(a, timeZone))"),
                a.body.note.map { String(localized: "debt.payment.note \($0)") },
            ].compactMap { $0 }.joined(separator: "\n"))
            .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        } banner: {
            LiveBanner(
                title: "unsure.sheet.title",
                text: a.resendable ? a.problem.map(problemReason) ?? String(localized: "unsure.sheet.body") : String(localized: "unsure.expired")
            )
        } footer: {
            if a.resendable {
                ResendButton(identifier: "unsure.resend", sending: sending) { Task { await model.resend(id) } }
                DhTextButton(title: "unsure.view.payments", action: onViewPayments).frame(maxWidth: .infinity).disabled(sending)
                    .accessibilityIdentifier("unsure.viewPayments")
            } else {
                DhPrimaryButton(title: "unsure.view.payments", identifier: "unsure.viewPayments", action: onViewPayments)
            }
        }
    }
}

/// Câu dưới ô số tiền; thu thừa thì báo ở banner.
func amountText(_ note: AmountNote) -> LocalizedStringResource? {
    switch note {
    case .over: nil
    case .full: "record.amount.full"
    case .short(let missing): "record.amount.short \(formatVnd(missing))"
    case .exact: "record.amount.exact"
    case .required: "fees.field.amountRequired"
    case .tooLarge: "record.amount.max"
    case .otherOpen: "record.amount.other.open"
    case .carriedMax(let max): "record.amount.carried \(formatVnd(max))"
    case .invalid: "fees.field.invalid"
    }
}

/// Banner của luật tiền, dùng chung với màn xử lý báo chuyển khoản (T11c).
struct RecordBannerView: View {
    let banner: RecordBanner
    let hasClass: Bool

    var body: some View {
        switch banner {
        case .over(let excess):
            let excess = formatVnd(excess)
            return LiveBanner(title: "record.over.title", text: hasClass ? String(localized: "record.over.next \(excess)") : String(localized: "record.over.keep \(excess)"))
        case .changed(let from, let to, let excess):
            let changed = from.map { String(localized: "record.stale.changed \(formatVnd($0)) \(formatVnd(to))") }
            let next = excess.map(formatVnd).map {
                hasClass ? String(localized: "record.stale.over.next \($0)") : String(localized: "record.stale.over.keep \($0)")
            } ?? String(localized: "record.stale.check")
            return LiveBanner(title: "record.stale.title", text: [changed, next].compactMap { $0 }.joined(separator: " "))
        case .reloadFailed:
            return LiveBanner(title: "record.stale.title", text: String(localized: "record.stale.failed"))
        }
    }
}

/// Banner cảnh báo (`warning` `false`: thông tin); VoiceOver đọc khi hiện và mỗi khi nội dung đổi.
struct LiveBanner: View {
    let title: LocalizedStringResource
    let text: String
    var warning = true

    var body: some View {
        let heading = String(localized: title)
        DhInfoBanner(title: "\(heading)", description: text, warning: warning)
            .accessibilityElement(children: .combine)
            .announced("\(heading). \(text)")
            .id(text)
    }
}

struct ResendButton: View {
    let identifier: String
    let sending: Bool
    let action: () -> Void

    var body: some View {
        DhPrimaryButton(title: "unsure.resend", loadingTitle: "unsure.resending", isLoading: sending, identifier: identifier, action: action)
    }
}

/// "14:32"; khác hôm nay thì "14:32 04/12/2026".
func sentAt(_ a: UnsureAttempt, _ zone: TimeZone, now: Date = .now) -> String {
    let at = Date(timeIntervalSince1970: Double(a.mark.createdAt) / 1000)
    let day = dayString(at, zone)
    return day == dayString(now, zone) ? formatTime(at, zone) : "\(formatTime(at, zone)) \(invoiceDayMonthYear(day))"
}

func methodText(_ wire: String) -> String? {
    switch PayMethod(rawValue: wire) {
    case .transfer: String(localized: "debt.method.transfer")
    case .cash: String(localized: "debt.method.cash")
    case nil: nil
    }
}

/// Vì sao lần gửi lại chưa xong.
func problemReason(_ p: ResendProblem) -> String {
    switch p {
    case .remainingChanged(let from, let to?): String(localized: "unsure.reason.changed \(formatVnd(from)) \(formatVnd(to))")
    case .remainingChanged: String(localized: "unsure.reason.changed.unknown")
    case .blocked(.claimPending): String(localized: "unsure.reason.claim")
    case .blocked(.paid): String(localized: "unsure.reason.paid")
    case .blocked(.void): String(localized: "unsure.reason.void")
    case .blocked(.carried): String(localized: "unsure.reason.carried")
    case .gone: String(localized: "fees.write.notFound")
    case .other: String(localized: "unsure.reason.other")
    case .rateLimited: String(localized: "fees.error.rate")
    case .inProgress: String(localized: "unsure.in.progress")
    }
}
