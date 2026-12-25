import SwiftUI

/// [T10a] Màn đẩy từ dòng hóa đơn ở T10.
struct TeacherInvoiceRoute: Identifiable, Hashable {
    let id = UUID()
    let invoiceId: String
}

/// Giữ `TeacherInvoiceModel` suốt đời màn; toast qua `onToast` của không gian giáo viên, `onChanged` báo T10 tô dòng và tải lại.
struct TeacherInvoiceHost: View {
    let timeZone: TimeZone
    let onToast: (String) -> Void
    let onClose: () -> Void

    @State private var model: TeacherInvoiceModel

    init(source: any FeesDataSource, invoiceId: String, timeZone: TimeZone, onChanged: @escaping (String) -> Void,
         onToast: @escaping (String) -> Void, onClose: @escaping () -> Void) {
        self.timeZone = timeZone
        self.onToast = onToast
        self.onClose = onClose
        _model = State(initialValue: TeacherInvoiceModel(source: source, invoiceId: invoiceId, onChanged: onChanged))
    }

    var body: some View {
        TeacherInvoiceView(model: model, timeZone: timeZone, onToast: onToast, onClose: onClose)
    }
}

/// [T10a] Chi tiết hóa đơn của giáo viên (Figma 40:3143): thẻ tổng, từng buổi, khác, điều chỉnh. Cùng màn với `InvoiceDetailScreen` bên Android.
/// Bản nháp: [+ Giảm trừ] [+ Phụ thu] mở sheet (Figma 40:3307; phụ thu dựng theo cùng mẫu). Đã phát hành chưa thu: menu "Hủy hóa đơn".
struct TeacherInvoiceView: View {
    @Bindable var model: TeacherInvoiceModel
    let timeZone: TimeZone
    let onToast: (String) -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.invoice.map { String(localized: "fees.invoice.title \($0.studentName)") } ?? "",
                subtitle: model.invoice.map(subtitle),
                onBack: onClose,
                leading: { EmptyView() },
                trailing: { if let inv = model.invoice { VoidMenu(action: voidAction(inv)) { model.askVoid() } } }
            )
            .accessibilityAddTraits(.isHeader)
            content.frame(maxHeight: .infinity, alignment: .top)
        }
        // Tải lại thấy hóa đơn đã đổi (đã gửi, đủ 20 dòng): sheet tự ẩn.
        .sheet(item: Binding(
            get: { model.invoice.map(canAdjust) == true ? model.adjusting : nil },
            set: { if $0 == nil { model.dismissAdjust() } }
        )) { type in
            AdjustSheet(type: type, model: model)
        }
        .overlay {
            if model.confirmingVoid, let inv = model.invoice, voidAction(inv) == .enabled { VoidDialog(model: model) }
        }
        .onChange(of: model.notice) { _, notice in
            guard let notice else { return }
            onToast(teacherInvoiceNoticeText(notice))
            model.noticeShown()
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .task { await model.load() }
    }

    private func subtitle(_ inv: TeacherInvoiceDTO) -> String {
        let period = invoicePeriod(inv.periodMonth)
        let classes = Set(inv.lines.compactMap(\.className))
        if classes.count == 1, let cls = classes.first { return String(localized: "fees.invoice.subtitleClass \(period) \(cls)") }
        return String(localized: "fees.invoice.subtitle \(period)")
    }

    @ViewBuilder private var content: some View {
        if let invoice = model.invoice {
            TeacherInvoiceBody(invoice: invoice, model: model, timeZone: timeZone)
        } else if model.loading {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonText()
                DhSkeletonCard()
                DhSkeletonCard()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        } else if model.notFound {
            DhEmptyState(title: "fees.invoice.notFound", actionTitle: "back", action: onClose)
        } else {
            DhEmptyState(title: "invoices.loadFailed", actionTitle: "retry") { Task { await model.load() } }
        }
    }
}

private struct VoidMenu: View {
    let action: VoidAction
    let onVoid: () -> Void

    var body: some View {
        if action != .hidden {
            Menu {
                Button(action: onVoid) {
                    Text("fees.void.action")
                    if action == .paymentsFirst { Text("fees.void.paymentsFirst") }
                }
                .disabled(action != .enabled)
            } label: {
                Image("ic_dots_three").renderingMode(.template).resizable().frame(width: 24, height: 24).frame(width: 44, height: 44)
            }
            .accessibilityLabel(Text("fees.invoice.more"))
            .accessibilityIdentifier("invoice.more")
        }
    }
}

private struct TeacherInvoiceBody: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel
    let timeZone: TimeZone

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = InvoiceStatus(rawValue: invoice.status)
        let groups = groupLines(invoice.lines)
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                if status == .void {
                    let parts = [
                        invoice.voidedAt.flatMap(parseInstant).map { String(localized: "fees.void.bannerAt \(formatTime($0, timeZone)) \(invoiceDayMonthYear(dayString($0, timeZone)))") },
                        invoice.voidReason.flatMap { $0.isEmpty ? nil : String(localized: "fees.void.bannerReason \($0)") },
                    ].compactMap { $0 }
                    DhInfoBanner(title: "fees.void.bannerTitle", description: parts.joined(separator: "\n"), warning: true)
                }
                DhCard {
                    Text("fees.invoice.total").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: formatVnd(invoice.totalAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                        .accessibilityIdentifier("invoice.total")
                    if status == .draft {
                        DhChip(text: String(localized: "fees.invoice.draft"), style: .dashed)
                    } else if let badge = invoiceBadge(status, dueDate: invoice.dueDate, remaining: invoice.remainingAmount, today: dayString(Date(), timeZone)) {
                        InvoiceBadgeChip(badge: badge, dueDate: invoice.dueDate)
                    }
                    ForEach(moneyRows(invoice).filter { $0.row != .total }, id: \.row) { line in
                        HStack {
                            Text(moneyLabel(line.row)).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                            Spacer()
                            Text(verbatim: formatVnd(line.amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                        }
                    }
                    Text(verbatim: meta).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                if !groups.sessions.isEmpty {
                    section("fees.section.sessions")
                    DhListGroup {
                        ForEach(visibleSessions(groups.sessions, expanded: model.sessionsExpanded)) { SessionRow(line: $0) }
                    }
                    let hidden = hiddenSessions(groups.sessions, expanded: model.sessionsExpanded)
                    if hidden > 0 { DhTextButton(title: "fees.sessions.more \(hidden)") { model.sessionsExpanded = true } }
                }
                if !groups.other.isEmpty {
                    section("fees.section.other")
                    DhListGroup { ForEach(groups.other) { LineRow(line: $0, invoice: invoice) } }
                }
                if !groups.adjustments.isEmpty || showAdjust(invoice) {
                    section("fees.section.adjust")
                    if !groups.adjustments.isEmpty {
                        DhListGroup { ForEach(groups.adjustments) { LineRow(line: $0, invoice: invoice) } }
                    }
                    if showAdjust(invoice) {
                        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                            DhSecondaryButton(title: "fees.adjust.discount", icon: "plus", identifier: "invoice.discount") { model.openAdjust(.discount) }
                            DhSecondaryButton(title: "fees.adjust.surcharge", icon: "plus", identifier: "invoice.surcharge") { model.openAdjust(.surcharge) }
                        }
                        .disabled(!canAdjust(invoice))
                        if adjustLimitReached(invoice) {
                            Text("fees.adjust.limit \(maxAdjustments)").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        }
                    }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private var meta: String {
        [String(localized: "fees.invoice.due \(invoiceDayMonthYear(invoice.dueDate))"), invoice.code.map { String(localized: "fees.invoice.code \($0)") }]
            .compactMap { $0 }
            .joined(separator: " · ")
    }

    private func moneyLabel(_ row: MoneyRow) -> LocalizedStringKey {
        switch row {
        case .paid: "fees.invoice.paid"
        case .remaining: "fees.invoice.remaining"
        case .carried: "fees.invoice.carried"
        case .total: "fees.invoice.total"
        }
    }

    private func section(_ key: LocalizedStringResource) -> some View {
        Text(String(localized: key).uppercased()).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
    }
}

private struct SessionRow: View {
    let line: InvoiceLineDTO

    var body: some View {
        let title = [line.sessionDate.map(invoiceDayMonth), line.className].compactMap { $0 }.joined(separator: " · ")
        DhListRow(title: "\(title.isEmpty ? line.description : title)", subtitle: notCharged(line).map(reasonText)) {
            LineAmount(amount: line.amount)
        }
    }

    private func reasonText(_ r: NotCharged) -> String {
        switch r {
        case .excused: String(localized: "fees.line.excused")
        case .unexcused: String(localized: "fees.line.unexcused")
        case .cancelled: String(localized: "fees.line.cancelled")
        case .makeup: String(localized: "fees.line.makeup")
        case .notMarked: String(localized: "fees.line.notMarked")
        }
    }
}

private struct LineRow: View {
    let line: InvoiceLineDTO
    let invoice: TeacherInvoiceDTO

    var body: some View {
        let title = switch lineLabel(line, invoice) {
        case .prevAdjustment: String(localized: "fees.line.prev")
        case .installment: String(localized: "fees.line.installment \(invoice.installmentNo ?? 0) \(invoice.installmentCount ?? 0)")
        case nil: line.description
        }
        let parts = lineSubtitleParts(line, invoice)
        DhListRow(title: "\(title)", subtitle: parts.isEmpty ? nil : parts.joined(separator: " · ")) { LineAmount(amount: line.amount) }
    }
}

private struct LineAmount: View {
    let amount: Int

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: signedVnd(amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
    }
}

/// Sheet "Thêm giảm trừ" / "Thêm phụ thu": số tiền dương (dấu theo loại), mô tả, lý do (chip gợi ý điền sẵn, vẫn gõ tay được).
private struct AdjustSheet: View {
    let type: AdjustType
    let model: TeacherInvoiceModel

    @Environment(\.dhColors) private var colors

    private var suggestions: [String] {
        let keys: [String.LocalizationValue] = type == .discount
            ? ["fees.suggest.siblings", "fees.suggest.scholarship", "fees.suggest.trial"]
            : ["fees.suggest.material", "fees.suggest.extra", "fees.suggest.exam"]
        return keys.map { String(localized: $0) }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: type == .discount ? "fees.adjust.titleDiscount" : "fees.adjust.titleSurcharge", onClose: model.dismissAdjust)
                DhTextField(
                    label: "fees.adjust.amount",
                    text: Binding(get: { thousands(model.amount) }, set: { model.setAmount($0) }),
                    prompt: "fees.adjust.amountHint",
                    error: problemKey(model.problems[.amount], .amount, 0),
                    identifier: "adjust.amount",
                    suffix: "đ"
                )
                .keyboardType(.numberPad)
                DhTextField(
                    label: "fees.adjust.description",
                    text: Binding(get: { model.description }, set: { model.setDescription($0) }),
                    prompt: "fees.adjust.descriptionHint",
                    error: problemKey(model.problems[.description], .description, descriptionMax),
                    identifier: "adjust.description",
                    maxLines: 2
                )
                Text("fees.adjust.reason").font(.subheadline.weight(.medium)).foregroundStyle(colors.onSurface)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                        ForEach(suggestions, id: \.self) { text in
                            DhFilterPill(text: text, selected: model.reason.trimmingCharacters(in: .whitespaces) == text) { model.pickSuggestion(text) }
                        }
                    }
                }
                DhTextField(
                    label: nil,
                    text: Binding(get: { model.reason }, set: { model.setReason($0) }),
                    prompt: "fees.adjust.reasonHint",
                    error: problemKey(model.problems[.reason], .reason, reasonMax),
                    identifier: "adjust.reason",
                    maxLines: 3
                )
                if let e = model.writeError { WriteErrorText(error: e, voiding: false) }
                DhPrimaryButton(title: "fees.adjust.save", loadingTitle: "fees.adjust.saving", isLoading: model.saving, identifier: "adjust.save") {
                    Task { await model.saveAdjust() }
                }
            }
            .disabled(model.saving)
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .interactiveDismissDisabled(model.saving)
        .presentationDetents([.large])
        .presentationBackground(colors.surface)
    }
}

/// Chữ lỗi dưới ô; `field` `nil` = lý do hủy.
private func problemKey(_ p: FieldProblem?, _ field: AdjustField?, _ max: Int) -> LocalizedStringKey? {
    switch p {
    case nil: nil
    case .required: field == .amount ? "fees.field.amountRequired" : "fees.field.required"
    case .tooLong: field == .amount ? "fees.field.amountMax" : "fees.field.tooLong \(max)"
    case .invalid: "fees.field.invalid"
    }
}

/// Hộp thoại "Hủy hóa đơn" (không có Figma, dựng theo DhDialog): lý do bắt buộc, không hoàn tác.
private struct VoidDialog: View {
    let model: TeacherInvoiceModel

    var body: some View {
        DhDialog(onDismiss: model.dismissVoid) {
            Text("fees.void.title").dhText(TeachHubTokens.Typo.h3)
            Text("fees.void.body").dhText(TeachHubTokens.Typo.body)
            DhTextField(
                label: "fees.void.reason",
                text: Binding(get: { model.voidReason }, set: { model.setVoidReason($0) }),
                error: problemKey(model.voidProblem, nil, reasonMax),
                identifier: "void.reason",
                maxLines: 3
            )
            .disabled(model.voiding)
            if let e = model.writeError { WriteErrorText(error: e, voiding: true) }
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSecondaryButton(title: "fees.void.keep") { model.dismissVoid() }
                DhPrimaryButton(title: "fees.void.confirm", isLoading: model.voiding, identifier: "void.confirm") { Task { await model.confirmVoid() } }
            }
            .padding(.top, TeachHubTokens.Dimens.spacingInline)
        }
    }
}

/// Lỗi ghi ngay trên nút của sheet / hộp thoại; VoiceOver tự đọc khi hiện.
private struct WriteErrorText: View {
    let error: InvoiceWriteError
    let voiding: Bool

    @Environment(\.dhColors) private var colors

    var body: some View {
        let text = writeErrorText(error, voiding: voiding)
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
            .accessibilityIdentifier("invoice.writeError")
            .onAppear { AccessibilityNotification.Announcement(text).post() }
    }
}

/// Chữ toast cho kết quả điều chỉnh / hủy.
func teacherInvoiceNoticeText(_ n: TeacherInvoiceNotice) -> String {
    switch n {
    case .adjusted: String(localized: "fees.adjust.saved")
    case .voided: String(localized: "fees.void.done")
    case .failed(let e): writeErrorText(e)
    }
}

private func writeErrorText(_ e: InvoiceWriteError, voiding: Bool = false) -> String {
    switch e {
    case .network: voiding ? String(localized: "fees.void.network") : String(localized: "fees.write.network")
    case .immutable: String(localized: "fees.write.immutable")
    case .stale: String(localized: "fees.write.stale")
    case .inProgress: String(localized: "fees.error.inProgress")
    case .rateLimited: String(localized: "fees.error.rate")
    case .notFound: String(localized: "fees.write.notFound")
    case .validation, .generic: String(localized: "fees.write.generic")
    }
}
