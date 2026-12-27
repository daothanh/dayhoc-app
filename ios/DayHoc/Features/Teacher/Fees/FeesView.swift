import SwiftUI

/// Mục của tab Học phí, theo thứ tự tab con.
enum FeesSection: Int { case period, debts, overview }

/// [T10] Thân tab Học phí: tab con Kỳ này · Công nợ (T11) · Tổng quan (làm ở PR kế, tạm hiện "đang hoàn thiện").
/// `section` do nơi gọi giữ để đổi tab rồi quay lại vẫn đúng mục, và để Hôm nay mở thẳng Công nợ.
/// Nơi gọi tự gọi `refresh()` của `model` khi mở tab và báo toast theo `notice`, `refreshFailures`.
/// `onOpenInvoice` mở T10a; `nil` = dòng không chạm được.
struct FeesView: View {
    let model: FeesModel
    let debts: ReceivablesModel
    let claims: PendingClaimsModel
    let overview: OverviewModel
    let timeZone: TimeZone
    @Binding var section: FeesSection
    @Binding var toast: String?
    let onOpenStudent: (ReceivableRowDTO) -> Void
    /// Lần báo chuyển khoản ở mục Công nợ (T11c).
    let onOpenClaim: (PendingClaimDTO) -> Void
    var onOpenInvoice: ((String) -> Void)?
    /// Mở thẳng màn thêm tài khoản nhận tiền (M18).
    let onAddPayout: () -> Void
    /// T12: chạm ô Phải thu → mở kỳ đó ở mục Kỳ này.
    let onOpenPeriod: (String) -> Void
    /// T12: chạm ô Công nợ → sang mục Công nợ.
    let onOpenDebts: () -> Void
    /// T12: chạm ô Đã thu → mở khoản thu của tháng.
    let onOpenPayments: (String) -> Void
    /// T12: chạm dòng lớp → mở lớp.
    let onOpenClass: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhTabs(labels: ["fees.tab.period", "fees.tab.debts", "fees.tab.overview"], selected: section.rawValue) {
                if $0 == FeesSection.period.rawValue { Task { await model.showPeriod(nil) } }
                section = FeesSection(rawValue: $0) ?? .period
            }
            switch section {
            case .period: FeesPeriodTab(model: model, timeZone: timeZone, onOpenInvoice: onOpenInvoice)
            case .debts:
                ReceivablesView(model: debts, claims: claims, timeZone: timeZone, toast: $toast, onOpenStudent: onOpenStudent, onOpenClaim: onOpenClaim)
            case .overview:
                OverviewView(
                    model: overview,
                    toast: $toast,
                    onOpenPeriod: onOpenPeriod,
                    onOpenPayments: onOpenPayments,
                    onOpenDebts: onOpenDebts,
                    onOpenClass: onOpenClass
                )
            }
        }
        .overlay {
            if section == .period, let period = model.confirmPeriod { IssueAllDialog(period: period, model: model, today: dayString(Date(), timeZone)) }
            if model.notice == .failed(.payoutMissing) {
                PayoutMissingDialog(action: String(localized: "fees.issue.confirm"), onDismiss: model.noticeShown) {
                    model.noticeShown()
                    onAddPayout()
                }
            }
        }
        // Rời tab hoặc đổi mục lúc hộp thoại đang mở (hay đang kiểm số liệu) rồi quay lại: số trong hộp có thể đã cũ.
        .onAppear { model.dismissIssue() }
        .onChange(of: section) { model.dismissIssue() }
    }
}

/// M18: chốt bị chặn vì chưa có tài khoản nhận tiền. Dùng chung cho T10 và T10a; `action` là nhãn nút chốt của màn đang mở.
struct PayoutMissingDialog: View {
    let action: String
    let onDismiss: () -> Void
    let onAdd: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhDialog(onDismiss: onDismiss, buttons: {
            DhDialogButtons(dismissTitle: "classArchive.later", onDismiss: onDismiss, confirmTitle: "payout.add", onConfirm: onAdd, confirmIdentifier: "payoutMissing.add")
        }) {
            Text("payout.emptyTitle").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text("fees.payout.body \(action)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
        }
    }
}

/// Về từ màn thêm tài khoản: nhắc bấm chốt lại, không tự chốt.
func payoutAddedText(_ action: String) -> String { String(localized: "fees.payout.added \(action)") }

/// [T10b] Xác nhận chốt mọi bản nháp của kỳ (Figma IR15): số hóa đơn thay thế, tổng tiền, cảnh báo hạn đã qua.
private struct IssueAllDialog: View {
    let period: BillingPeriodDTO
    let model: FeesModel
    let today: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhDialog(onDismiss: model.dismissIssue, buttons: {
            DhDialogButtons(dismissTitle: "fees.issue.review", onDismiss: model.dismissIssue, confirmTitle: "fees.issue.confirm",
                            onConfirm: { Task { await model.issue() } }, confirmIdentifier: "fees.confirm")
        }) {
            Text("fees.issue.title \(issueCount(period))")
                .dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            Text("fees.period.title \(invoicePeriod(period.periodMonth))")
                .dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            Group {
                if period.replacementDraftCount > 0 { Text("fees.issue.replacements \(period.replacementDraftCount)") }
                Text("fees.issue.body \(formatVnd(period.draftTotalAmount))")
            }
            .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            if duePassed(period.dueDate, today: today) {
                DhInfoBanner(title: "fees.duePassed.title \(invoiceDayMonth(period.dueDate))", description: String(localized: "fees.issue.duePassed"), warning: true)
            }
        }
    }
}

private struct FeesPeriodTab: View {
    let model: FeesModel
    let timeZone: TimeZone
    let onOpenInvoice: ((String) -> Void)?

    @State private var opening: Task<Void, Never>?
    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.failed {
            ScrollView {
                DhEmptyState(title: "invoices.loadFailed", actionTitle: "retry") { Task { await model.refresh() } }
            }
        } else if model.loading {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonCard()
                ForEach(0..<4, id: \.self) { _ in DhSkeletonRow() }
                Spacer(minLength: 0)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        } else {
            VStack(spacing: 0) {
                ScrollView {
                    LazyVStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                        if let skipped = skippedSummary(model.skipped) { SkippedBanner(summary: skipped) }
                        if let banner = model.replacement {
                            PendingReplacementBanner(banner: banner, enabled: !model.openingReplacement) {
                                opening = Task {
                                    if let id = await model.openReplacement(), !Task.isCancelled { onOpenInvoice?(id) }
                                }
                            }
                        }
                        if let period = model.period {
                            if model.older {
                                DhTextButton(title: "fees.period.latest") { Task { await model.showPeriod(nil) } }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            PeriodCard(period: period)
                            chips
                            if model.listLoading {
                                DhSpinner()
                            } else if model.listFailed {
                                HStack {
                                    Text("fees.list.failed").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                                    Spacer()
                                    DhTextButton(title: "retry") { Task { await model.refresh() } }
                                }
                            } else if model.invoices.isEmpty {
                                Text("fees.list.empty").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.vertical, TeachHubTokens.Dimens.spacingContent)
                            }
                            ForEach(model.invoices) { inv in
                                InvoiceRow(invoice: inv, highlighted: inv.id == model.highlightId, onOpen: openRow)
                                    .task { await model.loadMoreIfLast(inv.id) }
                            }
                            if model.loadingMore { DhSpinner() }
                            if model.loadMoreFailed { DhTextButton(title: "retry") { Task { await model.loadMore() } } }
                        } else {
                            DhEmptyState(
                                title: "fees.empty.title \(currentMonth)",
                                description: String(localized: "fees.empty.body"),
                                illustration: .wallet
                            )
                        }
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                .refreshable { await model.refresh() }
                issueBar
            }
            // Rời tab hoặc mở màn khác trong lúc tìm hóa đơn thay thế thì thôi, không tự mở sau đó.
            .onDisappear { opening?.cancel() }
        }
    }

    /// Chạm một dòng thì bỏ lượt tìm của nút "Mở" ở banner, nếu không nó mở chồng hóa đơn khác.
    private var openRow: ((String) -> Void)? {
        onOpenInvoice.map { open in
            { id in
                opening?.cancel()
                open(id)
            }
        }
    }

    private var currentMonth: Int {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        return cal.component(.month, from: Date())
    }

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                ForEach(FeeChip.allCases, id: \.self) { chip in
                    DhFilterPill(text: chipLabel(chip), selected: chip == model.chip) { Task { await model.select(chip) } }
                }
            }
        }
    }

    private func chipLabel(_ chip: FeeChip) -> String {
        switch chip {
        case .all: String(localized: "fees.chip.all")
        case .draft: String(localized: "fees.chip.draft")
        case .unpaid: String(localized: "fees.chip.unpaid")
        case .partiallyPaid: String(localized: "fees.chip.partial")
        case .paid: String(localized: "fees.chip.paid")
        }
    }

    /// Nút "Chốt & gửi N hóa đơn" dính đáy, ngay trên Bottom Nav.
    private var issueBar: some View {
        let n = issueCount(model.period)
        let title: LocalizedStringKey = n > 0 ? "fees.issue.cta \(n)" : "fees.issue.ctaNone"
        return DhBottomActionBar {
            DhPrimaryButton(
                title: title,
                loadingTitle: model.sending ? "fees.issue.sending" : title,
                isLoading: model.sending || model.checking,
                identifier: "fees.issue"
            ) { Task { await model.askIssue() } }
            .disabled(!canIssue(model.period, sending: model.sending || model.checking))
        }
    }
}

/// Thẻ kỳ (T10): tháng, chip Bản nháp / Đã chốt, ngày chốt và hạn, tổng phải thu, số hóa đơn.
private struct PeriodCard: View {
    let period: BillingPeriodDTO

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhCard {
            HStack {
                Text("fees.period.title \(invoicePeriod(period.periodMonth))").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                Spacer()
                if isDrafting(period) {
                    DhChip(text: String(localized: "fees.period.draft"), style: .dashed)
                } else {
                    DhChip(text: String(localized: "fees.period.sent"), style: .success)
                }
            }
            Text("fees.period.dates \(invoiceDayMonth(period.closeDate)) \(invoiceDayMonth(period.dueDate))")
                .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            HStack(alignment: .bottom) {
                VStack(alignment: .leading) {
                    Text("fees.period.total").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: formatVnd(periodTotal(period))).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                }
                Spacer()
                VStack(alignment: .trailing) {
                    Text("fees.period.count").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: String(periodInvoiceCount(period))).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                }
            }
        }
    }
}

/// Dòng hóa đơn rút gọn theo `InvoiceSummary`: chữ tắt, tên học viên, trạng thái, số tiền.
private struct InvoiceRow: View {
    let invoice: InvoiceSummaryDTO
    let highlighted: Bool
    let onOpen: ((String) -> Void)?

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhListRow(
            title: "\(invoice.studentName)",
            subtitle: invoice.replacesInvoiceId == nil ? statusText : String(localized: "fees.row.replacement \(statusText)"),
            onTap: onOpen.map { open in { open(invoice.id) } },
            highlighted: highlighted,
            leading: { DhAvatar(name: invoice.studentName) },
            trailing: { Text(verbatim: formatVnd(invoice.totalAmount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface) }
        )
        .accessibilityValue(highlighted ? Text("fees.row.updated") : Text(verbatim: ""))
    }

    private var statusText: String {
        switch rowStatus(invoice.status) {
        case .draft: String(localized: "fees.status.draft")
        case .issued: String(localized: "fees.status.issued")
        case .pendingConfirmation: String(localized: "fees.status.pending")
        case .partiallyPaid: String(localized: "fees.status.partial")
        case .paid: String(localized: "fees.status.paid")
        case .void: String(localized: "fees.status.void")
        }
    }
}

/// Banner sau khi chốt mà còn hóa đơn bị bỏ qua (Figma 42:5068, không có nút gửi lại vì server không gửi được các hóa đơn này).
private struct SkippedBanner: View {
    let summary: SkippedSummary

    var body: some View {
        let names = summary.names.joined(separator: ", ")
        let who = summary.more > 0 ? String(localized: "fees.skipped.more \(names) \(summary.more)") : names
        let reason = switch summary.reason {
        case .zeroAmount: String(localized: "fees.skip.zero")
        case .notDraft: String(localized: "fees.skip.notDraft")
        case .mixed: String(localized: "fees.skip.mixed")
        }
        DhInfoBanner(title: "fees.skipped.title \(summary.count)", description: String(localized: "fees.skipped.body \(who) \(reason)"), warning: true)
    }
}

/// Hóa đơn thay thế chưa chốt mà nút chốt tất cả không gồm (Figma IR16, IR25).
private struct PendingReplacementBanner: View {
    let banner: ReplacementBanner
    let enabled: Bool
    let onOpen: () -> Void

    var body: some View {
        let period = invoicePeriod(banner.periodMonth)
        let description = if banner.count > 1 {
            String(localized: "fees.pending.bodyMany")
        } else if let name = banner.studentName {
            String(localized: "fees.pending.body \(period) \(name)")
        } else {
            String(localized: "fees.pending.bodyUnnamed \(period)")
        }
        DhInfoBanner(
            title: "fees.pending.title \(banner.count)",
            description: description,
            actionTitle: "fees.pending.open",
            onAction: onOpen,
            warning: true,
            actionDescription: banner.studentName.map { String(localized: "fees.pending.openLabel \($0) \(period)") }
                ?? String(localized: "fees.pending.openLabelUnnamed \(period)"),
            actionEnabled: enabled
        )
    }
}

/// Chữ toast cho kết quả "Chốt & gửi" và "Mở" hóa đơn thay thế; `nil` = báo bằng `PayoutMissingDialog`.
func feesNoticeText(_ n: FeesNotice) -> String? {
    switch n {
    case .sent(let count): String(localized: "fees.issue.sent \(count)")
    case .nothingToIssue: String(localized: "fees.nothingToIssue")
    case .replacementOpenFailed: String(localized: "fees.pending.failed")
    case .replacementGone: String(localized: "fees.replacement.notDraft")
    case .failed(let e): issueErrorText(e)
    }
}

/// Dùng chung cho "Chốt & gửi" cả kỳ (T10b) và chốt riêng một hóa đơn (T10a). `nil` = `PayoutMissingDialog`.
func issueErrorText(_ e: IssueError) -> String? {
    switch e {
    case .network: String(localized: "fees.error.network")
    case .payoutMissing: nil
    case .stale: String(localized: "fees.error.stale")
    case .inProgress: String(localized: "fees.error.inProgress")
    case .rateLimited: String(localized: "fees.error.rate")
    case .notFound: String(localized: "fees.error.notFound")
    case .generic: String(localized: "fees.error.generic")
    }
}
