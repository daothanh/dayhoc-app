import SwiftUI

/// [T10a] Màn đẩy từ dòng hóa đơn ở T10. `replaced` = hóa đơn thay thế vừa tạo, mở ngay sau khi hủy hóa đơn cũ.
struct TeacherInvoiceRoute: Identifiable, Hashable {
    let id = UUID()
    let invoiceId: String
    var replaced = false
}

/// Một chỗ trong ngăn xếp T10a; `context.onChanged` báo T10 tô dòng và tải lại.
/// Hủy xong thì hóa đơn thay thế thế chỗ hóa đơn cũ với model mới; link sang hóa đơn nằm ngay dưới (`below`) thì quay về nó.
/// Mở công nợ mà T11d của học sinh đó đã có bên dưới (`debtBelow`) thì quay về màn đó.
struct TeacherInvoiceHost: View {
    let context: FeesContext
    let below: String?
    let debtBelow: OpenStudentDebt?
    let onClose: () -> Void

    @State private var route: TeacherInvoiceRoute
    @State private var linked: TeacherInvoiceRoute?
    @State private var debt: StudentDebtRoute?
    /// Lời nhắc khi thêm xong tài khoản nhận tiền; khác `nil` = màn thêm đang mở (M18).
    @State private var payoutAdded: String?
    @State private var claim: TransferClaimRoute?

    init(context: FeesContext, invoiceId: String, below: String? = nil, debtBelow: OpenStudentDebt? = nil, onClose: @escaping () -> Void) {
        self.context = context
        self.below = below
        self.debtBelow = debtBelow
        self.onClose = onClose
        _route = State(initialValue: TeacherInvoiceRoute(invoiceId: invoiceId))
    }

    var body: some View {
        TeacherInvoiceScreen(
            model: TeacherInvoiceModel(source: context.fees, invoiceId: route.invoiceId, replaced: route.replaced, connectivity: context.app.connectivity,
                                       onChanged: context.onChanged),
            timeZone: context.timeZone,
            onToast: context.onToast,
            onClose: onClose,
            onReplaced: { route = TeacherInvoiceRoute(invoiceId: $0, replaced: true) },
            onOpenInvoice: { if $0 == below { onClose() } else if linked == nil { linked = TeacherInvoiceRoute(invoiceId: $0) } },
            onOpenDebt: openDebt,
            onAddPayout: { payoutAdded = $0 },
            onOpenClaim: { if claim == nil { claim = TransferClaimRoute(invoiceId: route.invoiceId) } }
        )
        .id(route.id)
        .navigationDestination(item: $linked) { next in
            TeacherInvoiceHost(context: context, invoiceId: next.invoiceId, below: route.invoiceId, debtBelow: debtBelow, onClose: { linked = nil })
        }
        .navigationDestination(item: $debt) { next in
            StudentDebtHost(context: context, route: next, invoiceBelow: route.invoiceId, onClose: { debt = nil })
        }
        .navigationDestination(isPresented: Binding(get: { payoutAdded != nil }, set: { if !$0 { payoutAdded = nil } })) {
            PayoutHost(app: context.app, adding: true, onClose: { added in
                if added, let payoutAdded { context.onToast(payoutAdded) }
                payoutAdded = nil
            })
        }
        .navigationDestination(item: $claim) { next in
            TransferClaimHost(context: context, route: next, debtBelow: debtBelow, onClose: { claim = nil })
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

/// Giữ `TeacherInvoiceModel` suốt đời một hóa đơn.
private struct TeacherInvoiceScreen: View {
    @State var model: TeacherInvoiceModel
    let timeZone: TimeZone
    let onToast: (String) -> Void
    let onClose: () -> Void
    let onReplaced: (String) -> Void
    let onOpenInvoice: (String) -> Void
    let onOpenDebt: (String, String) -> Void
    let onAddPayout: (String) -> Void
    let onOpenClaim: () -> Void

    var body: some View {
        TeacherInvoiceView(model: model, timeZone: timeZone, onToast: onToast, onClose: onClose, onReplaced: onReplaced, onOpenInvoice: onOpenInvoice,
                           onOpenDebt: onOpenDebt, onAddPayout: onAddPayout, onOpenClaim: onOpenClaim)
    }
}

/// [T10a] Chi tiết hóa đơn của giáo viên (Figma 40:3143): thẻ tổng, từng buổi, khác, điều chỉnh. Cùng màn với `InvoiceDetailScreen` bên Android.
/// Bản nháp: [+ Giảm trừ] [+ Phụ thu] mở sheet (Figma 40:3307; phụ thu dựng theo cùng mẫu). Đã phát hành chưa thu: menu "Hủy hóa đơn".
/// Bản nháp chốt riêng được (Figma 329:2577). Hóa đơn thay thế (Figma 292:1994): so với hóa đơn đã hủy, khoản chưa thêm lại.
struct TeacherInvoiceView: View {
    @Environment(\.coverCloses) private var coverCloses
    @Bindable var model: TeacherInvoiceModel
    let timeZone: TimeZone
    let onToast: (String) -> Void
    let onClose: () -> Void
    /// Vừa hủy, mở hóa đơn thay thế thế chỗ màn này.
    let onReplaced: (String) -> Void
    /// Link giữa hóa đơn cũ và hóa đơn thay thế.
    let onOpenInvoice: (String) -> Void
    /// Công nợ của học sinh (T11d): mã và tên học viên.
    let onOpenDebt: (String, String) -> Void
    /// Mở thẳng màn thêm tài khoản nhận tiền (M18), kèm lời nhắc khi thêm xong.
    let onAddPayout: (String) -> Void
    /// Lần báo chuyển khoản đang chờ của hóa đơn này (T11c).
    let onOpenClaim: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.invoice.map { String(localized: "fees.invoice.title \($0.studentName)") } ?? "",
                subtitle: model.invoice.map(subtitle),
                onBack: { if !model.issuing { onClose() } },
                leading: { EmptyView() },
                trailing: { if let inv = model.invoice { VoidMenu(action: voidAction(inv)) { model.askVoid() } } }
            )
            content.frame(maxHeight: .infinity, alignment: .top)
            if let invoice = model.invoice, showIssue(invoice) { IssueBar(invoice: invoice, model: model) }
        }
        // Tải lại thấy hóa đơn đã đổi (đã gửi, đủ 20 dòng): sheet tự ẩn.
        .sheet(item: Binding(
            get: { model.invoice.map(canAdjust) == true ? model.adjusting : nil },
            set: { if $0 == nil { model.dismissAdjust() } }
        )) { type in
            AdjustSheet(type: type, model: model)
        }
        .overlay {
            if model.confirmingVoid, let inv = model.invoice, voidAction(inv) == .enabled {
                VoidDialog(invoice: inv, model: model, today: dayString(Date(), timeZone))
            }
            if model.confirmingIssue, let inv = model.invoice {
                IssueDialog(invoice: inv, model: model, today: dayString(Date(), timeZone))
            }
            if model.notice == .issueFailed(.payoutMissing), let inv = model.invoice {
                let settle = issueMode(inv) == .settle
                let action = settle ? String(localized: "fees.replacement.settle") : String(localized: "fees.issue.confirm")
                PayoutMissingDialog(action: action, onDismiss: model.noticeShown) {
                    model.noticeShown()
                    // Hóa đơn 0 đ chỉ chốt, không gửi.
                    onAddPayout(settle ? String(localized: "fees.payout.addedSettle \(action)") : payoutAddedText(action))
                }
            }
        }
        .onChange(of: model.notice) { _, notice in
            guard let notice, let text = teacherInvoiceNoticeText(notice, model.invoice) else { return }
            onToast(text)
            model.noticeShown()
        }
        .reportUnsaved(model.hasUnsavedChanges, saving: model.saving || model.voiding || model.issuing, model.writeError?.unsure == true ? .sent : .form)
        .onChange(of: model.openReplacement) { _, id in
            guard let id else { return }
            model.replacementOpened()
            onReplaced(id)
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .task(id: coverCloses) { await model.reload() }
        .task { await model.watchConnectivity() }
    }

    private func subtitle(_ inv: TeacherInvoiceDTO) -> String {
        let period = invoicePeriod(inv.periodMonth)
        let classes = Set(inv.lines.compactMap(\.className))
        if classes.count == 1, let cls = classes.first { return String(localized: "fees.invoice.subtitleClass \(period) \(cls)") }
        return String(localized: "fees.invoice.subtitle \(period)")
    }

    @ViewBuilder private var content: some View {
        if let invoice = model.invoice {
            TeacherInvoiceBody(invoice: invoice, model: model, timeZone: timeZone, onOpenInvoice: onOpenInvoice, onOpenDebt: onOpenDebt,
                               onOpenClaim: onOpenClaim)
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
    private static let top = "top"

    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel
    let timeZone: TimeZone
    let onOpenInvoice: (String) -> Void
    let onOpenDebt: (String, String) -> Void
    let onOpenClaim: () -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let isReplacement = invoice.replacesInvoiceId != nil
        let status = InvoiceStatus(rawValue: invoice.status)
        let groups = groupLines(invoice.lines)
        // Nháp thường không có phát sinh: không có thanh nút nên lý do nằm dưới thẻ tổng.
        let explainZero = isDraftInvoice(invoice) && !isReplacement && issueMode(invoice) == .blocked
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if status == .void {
                        let parts = [
                            invoice.voidedAt.flatMap(parseInstant).map { String(localized: "fees.void.bannerAt \(formatTime($0, timeZone)) \(invoiceDayMonthYear(dayString($0, timeZone)))") },
                            invoice.voidReason.flatMap { $0.isEmpty ? nil : String(localized: "fees.void.bannerReason \($0)") },
                            invoice.replacementInvoiceId == nil ? String(localized: "fees.void.noReplacement") : nil,
                        ].compactMap { $0 }
                        DhInfoBanner(title: "fees.void.bannerTitle", description: parts.joined(separator: "\n"), warning: true)
                        if let id = invoice.replacementInvoiceId {
                            DhListGroup {
                                DhListRow(title: "fees.replacement", subtitle: String(localized: "fees.replacement.linkSub \(invoicePeriod(invoice.periodMonth))"),
                                          onTap: { onOpenInvoice(id) }) { DhChevron() }
                                    .accessibilityIdentifier("invoice.replacement")
                            }
                        }
                    }
                    DhCard {
                        Text("fees.invoice.total").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        Text(verbatim: formatVnd(invoice.totalAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                            .accessibilityIdentifier("invoice.total")
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: TeachHubTokens.Dimens.spacingControl) { chips(status) }
                            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) { chips(status) }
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
                    .id(Self.top)
                    if typeSize.isAccessibilitySize, showIssue(invoice) { IssueNotes(invoice: invoice, model: model) }
                    if explainZero { ZeroBanner(changed: model.totalChanged).id(model.totalChanged) }
                    if isDraftInvoice(invoice) {
                        ForEach(Array((invoice.unresolvedAdjustments ?? []).enumerated()), id: \.offset) { _, u in
                            DhInfoBanner(
                                title: "fees.unresolvedTitle \(String(u.month.suffix(2)))",
                                description: String(localized: "fees.unresolvedBody \(u.className) \((u.sessionDates ?? []).map { dayMonth($0) }.joined(separator: ", "))"),
                                warning: true
                            )
                        }
                    }
                    if status == .pendingConfirmation { PendingClaimEntry(onOpen: onOpenClaim) }
                    if let id = debtStudentId(invoice) {
                        DhListGroup {
                            DhListRow(title: "debt.fromInvoice", onTap: { onOpenDebt(id, invoice.studentName) }) { DhChevron() }
                                .accessibilityIdentifier("invoice.debt")
                        }
                    }
                    // Hóa đơn thay thế: Điều chỉnh đứng ngay dưới các khoản chưa thêm lại.
                    if isReplacement {
                        CompareSection(invoice: invoice, model: model, onOpenInvoice: onOpenInvoice)
                        if isDraftInvoice(invoice), !model.missing.isEmpty { MissingBanner(missing: model.missing) }
                        adjustSection(groups.adjustments)
                    }
                    if !groups.sessions.isEmpty {
                        SectionLabel(key: "fees.section.sessions")
                        DhListGroup {
                            ForEach(visibleSessions(groups.sessions, expanded: model.sessionsExpanded)) { SessionRow(line: $0) }
                        }
                        let hidden = hiddenSessions(groups.sessions, expanded: model.sessionsExpanded)
                        if hidden > 0 { DhTextButton(title: "fees.sessions.more \(hidden)") { model.sessionsExpanded = true } }
                    }
                    if !groups.other.isEmpty {
                        SectionLabel(key: "fees.section.other")
                        DhListGroup { ForEach(groups.other) { LineRow(line: $0, invoice: invoice) } }
                    }
                    if !isReplacement { adjustSection(groups.adjustments) }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            // Nút chốt vừa biến mất, hoặc banner số mới nằm trong phần cuộn (cỡ chữ trợ năng): đưa vào tầm nhìn.
            .onChange(of: (explainZero || typeSize.isAccessibilitySize) && model.totalChanged) { _, gone in if gone { withAnimation { proxy.scrollTo(Self.top, anchor: .top) } } }
        }
    }

    @ViewBuilder private func chips(_ status: InvoiceStatus?) -> some View {
        if status == .draft {
            DhChip(text: String(localized: "fees.invoice.draft"), style: .dashed)
        } else if let badge = invoiceBadge(status, dueDate: invoice.dueDate, remaining: invoice.remainingAmount, today: dayString(Date(), timeZone)) {
            InvoiceBadgeChip(badge: badge, dueDate: invoice.dueDate)
        }
        if invoice.replacesInvoiceId != nil { DhChip(text: String(localized: "fees.replacement.chip")) }
    }

    @ViewBuilder private func adjustSection(_ adjustments: [InvoiceLineDTO]) -> some View {
        if !adjustments.isEmpty || showAdjust(invoice) {
            SectionLabel(key: "fees.section.adjust")
            if !adjustments.isEmpty {
                DhListGroup { ForEach(adjustments) { LineRow(line: $0, invoice: invoice) } }
            }
            if showAdjust(invoice) {
                HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                    DhSecondaryButton(title: "fees.adjust.discount", icon: "plus", identifier: "invoice.discount") { model.openAdjust(.discount) }
                    DhSecondaryButton(title: "fees.adjust.surcharge", icon: "plus", identifier: "invoice.surcharge") { model.openAdjust(.surcharge) }
                }
                .disabled(!canAdjust(invoice) || model.issuing)
                if adjustLimitReached(invoice) {
                    Text("fees.adjust.limit \(maxAdjustments)").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
            }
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
}

/// "So với hóa đơn đã hủy": tổng cũ (chạm mở), tổng mới, chênh lệch; đang tải, tải lỗi kèm Thử lại. Còn nháp thì thêm chú thích điểm danh.
private struct CompareSection: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel
    let onOpenInvoice: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let mode = issueMode(invoice)
        SectionLabel(key: "fees.compare.title")
        if let original = model.original {
            let diff = invoice.totalAmount - original.totalAmount
            DhListGroup {
                DhListRow(title: "fees.void.bannerTitle", onTap: { onOpenInvoice(original.id) }) {
                    LineAmount(amount: original.totalAmount)
                    DhChevron()
                }
                .accessibilityIdentifier("invoice.original")
                DhListRow(title: "fees.replacement") { LineAmount(amount: invoice.totalAmount) }
                    .accessibilityElement(children: .combine)
                DhListRow(title: diff == 0 ? "fees.compare.equal" : diff < 0 ? "fees.compare.less" : "fees.compare.more") {
                    if diff != 0 { LineAmount(amount: abs(diff)) }
                }
                .accessibilityElement(children: .combine)
            }
        } else if model.originalFailed {
            let text = !isDraftInvoice(invoice) || mode == .blocked ? String(localized: "fees.compare.failed")
                : mode == .settle ? String(localized: "fees.compare.failedSettle") : String(localized: "fees.compare.failedSend")
            HStack {
                Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .announced(text)
                DhTextButton(title: "retry") { Task { await model.loadOriginal() } }
            }
        } else {
            DhListGroup { DhSkeletonRow().padding(.vertical, TeachHubTokens.Dimens.spacingContent) }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text("fees.compare.loading"))
        }
        if isDraftInvoice(invoice) {
            Text(mode == .blocked ? "fees.replacement.attendanceBlocked" : "fees.replacement.attendance")
                .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
    }
}

private struct MissingBanner: View {
    let missing: [InvoiceLineDTO]

    var body: some View {
        let lines = missing.map { String(localized: "fees.missing.line \($0.description) \(signedVnd($0.amount))") }
        DhInfoBanner(
            title: "fees.missing.title \(missing.count)",
            description: ([String(localized: "fees.missing.intro")] + lines + [String(localized: "fees.missing.hint")]).joined(separator: "\n"),
            warning: true
        )
    }
}

/// Nháp thường không có phát sinh (Figma 329:2954). `changed`: vừa đổi thành 0 đ, VoiceOver tự đọc.
private struct ZeroBanner: View {
    let changed: Bool

    var body: some View {
        let body = String(localized: "fees.one.zeroBody")
        let banner = DhInfoBanner(title: changed ? "fees.one.zeroChangedTitle" : "fees.one.zeroTitle", description: body)
        if changed { banner.announced("\(String(localized: "fees.one.zeroChangedTitle")). \(body)") } else { banner }
    }
}

/// Nút chốt riêng, ngay trên nút là `IssueNotes`; cỡ chữ trợ năng thì phần đó nằm trong phần cuộn, thanh chỉ còn nút.
private struct IssueBar: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let mode = issueMode(invoice)
        let label: LocalizedStringKey = mode == .settle ? "fees.replacement.settle" : "fees.replacement.send"
        // VoiceOver đọc lý do nút bị khóa.
        let locked = mode == .blocked ? notSentReason(invoice) : model.originalPending ? String(localized: "fees.compare.loading") : offlineReason(invoice, model)
        DhBottomActionBar {
            if !typeSize.isAccessibilitySize { IssueNotes(invoice: invoice, model: model) }
            DhPrimaryButton(
                title: label,
                loadingTitle: !model.issuing ? label : mode == .settle ? "fees.replacement.settling" : "fees.issue.sending",
                isLoading: model.checkingIssue || model.issuing,
                identifier: "invoice.issue"
            ) { Task { await model.askIssue() } }
            .disabled(!model.canIssue)
            .accessibilityValue(Text(verbatim: locked ?? ""))
        }
        // Cỡ chữ lớn: phần cuộn nhường chỗ, không cắt câu nêu số tiền hay nhãn nút.
        .fixedSize(horizontal: false, vertical: true)
    }
}

/// Số vừa đổi (Figma 329:2827): banner số cũ, số mới; câu giải thích hóa đơn 0 đ và mất mạng.
private struct IssueNotes: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.totalChanged, model.newTotalFailed || issueMode(invoice) != .blocked { changedBanner }
        ForEach([notSentReason(invoice), offlineReason(invoice, model)].compactMap { $0 }, id: \.self) {
            Text(verbatim: $0).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
        }
    }

    private var changedBanner: some View {
        let failed = model.newTotalFailed
        let text = failed ? String(localized: "fees.one.changedFailed")
            : String(localized: "fees.one.changedBody \(formatVnd(model.changedFrom ?? 0)) \(formatVnd(invoice.totalAmount))")
        return DhInfoBanner(
            title: "fees.one.changedTitle", description: text, actionTitle: failed ? "retry" : nil,
            onAction: { Task { await model.loadNewTotal() } }, warning: true, actionEnabled: !model.checkingIssue
        )
        .padding(.bottom, TeachHubTokens.Dimens.spacingContent)
        .announced("\(String(localized: "fees.one.changedTitle")). \(text)")
        // Chữ đổi thì đọc lại.
        .id(text)
    }
}

@MainActor private func offlineReason(_ invoice: TeacherInvoiceDTO, _ model: TeacherInvoiceModel) -> String? {
    model.offline && issueMode(invoice) != .blocked ? String(localized: "fees.one.offline") : nil
}

/// Vì sao hóa đơn không gửi cho phụ huynh; `nil` = gửi bình thường.
private func notSentReason(_ invoice: TeacherInvoiceDTO) -> String? {
    let sum = incurred(invoice)
    return switch issueMode(invoice) {
    case .blocked: String(localized: "fees.replacement.blocked")
    case .send: nil
    case .settle where sum > 0: String(localized: "fees.replacement.covered \(formatVnd(sum))")
    case .settle where sum < 0: String(localized: "fees.replacement.negative \(formatVnd(-sum))")
    case .settle: String(localized: "fees.replacement.settleAdjusted")
    }
}

/// Xác nhận chốt riêng: còn phải thu (kèm cảnh báo hạn đã qua) hoặc 0 đ, không hủy được sau khi chốt.
private struct IssueDialog: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel
    let today: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        let settle = issueMode(invoice) == .settle
        DhDialog(onDismiss: model.dismissIssue, buttons: {
            DhDialogButtons(
                dismissTitle: "fees.issue.review",
                onDismiss: model.dismissIssue,
                confirmTitle: settle ? "fees.replacement.settleConfirm" : "fees.issue.confirm",
                onConfirm: { Task { await model.issue() } },
                confirmIdentifier: "invoice.issue.confirm"
            )
        }) {
            Text(settle ? "fees.replacement.settleTitle" : "fees.replacement.sendTitle")
                .dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Group {
                if settle {
                    Text("fees.replacement.settleBody \(invoice.studentName)")
                    if incurred(invoice) < 0 { Text("fees.replacement.settleNegative \(formatVnd(-incurred(invoice)))") }
                    if incurred(invoice) == 0 { Text("fees.replacement.settleAdjusted") }
                    Text("fees.replacement.settleFinal")
                } else {
                    Text("fees.replacement.sendBody \(invoice.studentName) \(formatVnd(invoice.totalAmount))")
                }
                if !model.missing.isEmpty { Text("fees.missing.confirm \(model.missing.count)") }
            }
            .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            if !settle, duePassed(invoice.dueDate, today: today) {
                DhInfoBanner(title: "fees.duePassed.title \(invoiceDayMonth(invoice.dueDate))", description: String(localized: "fees.duePassed.body"), warning: true)
            }
        }
    }
}

private struct SessionRow: View {
    let line: InvoiceLineDTO

    var body: some View {
        let title = [line.sessionDate.map(invoiceDayMonth), line.className].compactMap { $0 }.joined(separator: " · ")
        DhListRow(title: "\(title.isEmpty ? lineDescription(kind: line.kind, line.description) : title)", subtitle: notCharged(line).map(reasonText), stackTrailingAt: .accessibility1) {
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
        DhListRow(title: "\(title)", subtitle: parts.isEmpty ? nil : parts.joined(separator: " · "), stackTrailingAt: .accessibility1) { LineAmount(amount: line.amount) }
    }
}

/// Số tiền ở cuối dòng: không cắt, không xuống dòng; tên bên trái nhường chỗ.
struct LineAmount: View {
    let amount: Int

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: signedVnd(amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).fixedSize()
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
                DhMoneyField(
                    label: "fees.adjust.amount",
                    digits: { model.amount },
                    prompt: "fees.adjust.amountHint",
                    error: problemKey(model.problems[.amount], .amount, 0),
                    identifier: "adjust.amount",
                    onInput: model.setAmount
                )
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
func problemKey(_ p: FieldProblem?, _ field: AdjustField?, _ max: Int) -> LocalizedStringKey? {
    switch p {
    case nil: nil
    case .required: field == .amount ? "fees.field.amountRequired" : "fees.field.required"
    case .tooLong: field == .amount ? "fees.field.amountMax" : "fees.field.tooLong \(max)"
    case .invalid: "fees.field.invalid"
    }
}

/// Hộp thoại "Hủy hóa đơn" (Figma IR01–IR06): chọn một trong hai cách hủy, lý do bắt buộc; lỗi giữ hộp thoại thay chỗ banner nhắc.
private struct VoidDialog: View {
    let invoice: TeacherInvoiceDTO
    let model: TeacherInvoiceModel
    let today: String

    private enum Anchor { case choice, reason, error }

    @Environment(\.dhColors) private var colors
    @FocusState private var reasonFocused: Bool
    @AccessibilityFocusState private var choiceFocused: Bool

    var body: some View {
        ScrollViewReader { proxy in
            DhDialog(onDismiss: model.dismissVoid, buttons: {
                DhDialogButtons(
                    dismissTitle: "fees.void.keep",
                    onDismiss: model.dismissVoid,
                    confirmTitle: confirmTitle,
                    onConfirm: confirm,
                    loading: model.voiding,
                    loadingTitle: "fees.void.sending",
                    dismissIdentifier: "void.keep",
                    confirmIdentifier: "void.confirm"
                )
            }) {
                Text("fees.void.title").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
                Text("fees.void.body \(invoice.studentName) \(formatVnd(invoice.totalAmount))").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                    DhListGroup {
                        choiceRow(.replace, "fees.void.replace", String(localized: "fees.void.replaceSub"), "void.choice.replace")
                            .accessibilityFocused($choiceFocused)
                        choiceRow(.voidOnly, "fees.void.only", String(localized: "fees.void.onlySub"), "void.choice.only")
                    }
                    .disabled(model.voiding)
                    .opacity(model.voiding ? 0.38 : 1)
                    if model.voidChoiceMissing { ErrorText(text: String(localized: "fees.void.choiceRequired"), identifier: "void.choice.error") }
                }
                .id(Anchor.choice)
                if model.voidChoice == .replace, model.writeError == nil {
                    DhInfoBanner(title: "fees.void.attendanceTitle", description: attendanceNote, warning: true)
                        .announced("\(String(localized: "fees.void.attendanceTitle")). \(attendanceNote)")
                }
                DhTextField(
                    label: "fees.void.reason",
                    text: Binding(get: { model.voidReason }, set: { model.setVoidReason($0) }),
                    prompt: "fees.void.reasonHint",
                    error: problemKey(model.voidProblem, nil, reasonMax),
                    identifier: "void.reason",
                    maxLines: 3
                )
                .focused($reasonFocused)
                .disabled(model.voiding)
                .id(Anchor.reason)
                if let e = model.writeError { WriteErrorText(error: e, voiding: true).id(Anchor.error) }
            }
            .onChange(of: model.voidChoice) { _, choice in if choice != nil { scroll(proxy, .reason) } }
            .onChange(of: model.voidChoiceMissing) { _, missing in if missing { scroll(proxy, .choice) } }
            .onChange(of: model.writeError) { _, error in if error != nil { scroll(proxy, .error) } }
            // Bàn phím mở: hệ thống chỉ cuộn đủ thấy con trỏ, viền dưới ô còn bị cắt.
            .onChange(of: reasonFocused) { _, focused in if focused { scroll(proxy, .reason) } }
        }
    }

    private var confirmTitle: LocalizedStringKey {
        switch model.voidChoice {
        case nil: "fees.void.confirm"
        case .replace: "fees.void.confirmReplace"
        case .voidOnly: "fees.void.only"
        }
    }

    private var attendanceNote: String {
        [String(localized: "fees.void.attendanceBody"), hasLockedSession(invoice, today: today) ? String(localized: "fees.void.attendanceLocked") : nil]
            .compactMap { $0 }.joined(separator: " ")
    }

    private func choiceRow(_ choice: VoidChoice, _ title: LocalizedStringKey, _ subtitle: String, _ identifier: String) -> some View {
        let selected = model.voidChoice == choice
        let position = (VoidChoice.allCases.firstIndex(of: choice) ?? 0) + 1
        let count = VoidChoice.allCases.count
        return DhListRow(title: title, subtitle: subtitle, onTap: { model.chooseVoid(choice) }, leading: { DhRadio(selected: selected) }, trailing: { EmptyView() })
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityValue(selected ? Text("fees.void.choice \(position) \(count)") : Text("fees.void.choiceUnselected \(position) \(count)"))
            .accessibilityIdentifier(identifier)
    }

    private func confirm() {
        // Hạ bàn phím để câu lỗi dưới ô lý do không bị khuất.
        reasonFocused = false
        Task {
            await model.confirmVoid()
            // Thiếu dữ liệu: đưa focus về mục thiếu đầu tiên.
            if model.voidChoiceMissing { choiceFocused = true } else if model.voidProblem != nil { reasonFocused = true }
        }
    }

    /// Đợi khối vừa hiện có trong bố cục rồi mới cuộn.
    private func scroll(_ proxy: ScrollViewProxy, _ anchor: Anchor) {
        Task { withAnimation { proxy.scrollTo(anchor, anchor: anchor == .choice ? .top : .bottom) } }
    }
}

/// Lỗi ghi ngay trên nút của sheet / hộp thoại.
private struct WriteErrorText: View {
    let error: InvoiceWriteError
    let voiding: Bool

    var body: some View { ErrorText(text: writeErrorText(error, voiding: voiding), identifier: "invoice.writeError") }
}

/// VoiceOver tự đọc khi hiện.
struct ErrorText: View {
    let text: String
    let identifier: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
            .accessibilityIdentifier(identifier)
            .announced(text)
    }
}

/// Chữ toast cho kết quả điều chỉnh, hủy, chốt; `nil` = báo bằng `PayoutMissingDialog`.
func teacherInvoiceNoticeText(_ n: TeacherInvoiceNotice, _ invoice: TeacherInvoiceDTO? = nil) -> String? {
    let name = invoice?.studentName ?? ""
    let replacement = invoice?.replacesInvoiceId != nil
    return switch n {
    case .adjusted: String(localized: "fees.adjust.saved")
    case .voided: String(localized: "fees.void.done")
    case .failed(let e): writeErrorText(e)
    case .replaced: String(localized: "fees.void.doneReplaced")
    case .issueSent: replacement ? String(localized: "fees.replacement.sent") : String(localized: "fees.one.sent \(name)")
    case .issueSettled: replacement ? String(localized: "fees.replacement.settled") : String(localized: "fees.one.settled \(name)")
    case .issueZeroAmount: String(localized: "fees.replacement.zero")
    case .issueNotDraft: String(localized: "fees.replacement.notDraft")
    case .issueUnknown(let settle): settle ? String(localized: "fees.replacement.settleUnknown") : String(localized: "fees.replacement.sendUnknown")
    case .issueFailed(let e): issueErrorText(e)
    case .refreshFailed: String(localized: "today.refreshFailed")
    }
}

func writeErrorText(_ e: InvoiceWriteError, voiding: Bool = false) -> String {
    switch e {
    case .network: voiding ? String(localized: "fees.void.network") : String(localized: "fees.write.network")
    case .immutable: String(localized: "fees.write.immutable")
    case .stale: String(localized: "fees.write.stale")
    case .inProgress: String(localized: "fees.error.inProgress")
    case .rateLimited: String(localized: "fees.error.rate")
    case .notFound: String(localized: "fees.write.notFound")
    case .validation, .generic: String(localized: "fees.write.generic")
    case .newerPeriod: String(localized: "fees.void.newerPeriod")
    case .nothingToBill: String(localized: "fees.void.nothingToBill")
    case .overLimit: String(localized: "fees.void.overLimit")
    case .notIssued: String(localized: "fees.void.notIssued")
    case .carryOver: String(localized: "fees.void.carryOver")
    case .alreadyVoid: String(localized: "fees.void.already")
    }
}
