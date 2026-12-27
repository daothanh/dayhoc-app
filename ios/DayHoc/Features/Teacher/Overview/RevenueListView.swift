import SwiftUI

/// [T12b] Khoản thu của tháng [month] (`YYYY-MM`).
struct PaymentsRoute: Identifiable, Hashable {
    let id = UUID()
    let month: String
}

/// Màn đẩy Khoản thu của một tháng; mở hóa đơn thì đẩy tiếp T10a.
struct PaymentsHost: View {
    let context: FeesContext
    let route: PaymentsRoute
    let onClose: () -> Void

    @State private var model: RevenueListModel
    @State private var invoice: TeacherInvoiceRoute?

    init(context: FeesContext, reports: any ReportsDataSource, route: PaymentsRoute, onClose: @escaping () -> Void) {
        self.context = context
        self.route = route
        self.onClose = onClose
        _model = State(initialValue: RevenueListModel { [reports] page in
            try await reports.payments(month: route.month, page: page, pageSize: reportsPageSize)
        })
    }

    var body: some View {
        PaymentsView(model: model, month: route.month, onBack: onClose) {
            if invoice == nil { invoice = TeacherInvoiceRoute(invoiceId: $0) }
        }
        .overviewRefreshToast(model.refreshError, context.toast, onShown: model.refreshErrorShown)
        .navigationDestination(item: $invoice) { next in
            TeacherInvoiceHost(context: context, invoiceId: next.invoiceId, onClose: { invoice = nil })
        }
    }
}

/// [T12b] Khoản thu của tháng [month].
struct PaymentsView: View {
    let model: RevenueListModel
    let month: String
    let onBack: () -> Void
    let onOpenInvoice: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "pay.title \(monthLabel(month))", onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            RevenueList(model: model, totalTitle: String(localized: "pay.total"), emptyText: String(localized: "pay.empty"), onOpenInvoice: onOpenInvoice)
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task { await model.refresh() }
    }
}

/// Tổng, các khoản thu và "Xem thêm". Tải lại mỗi lần hiện ra (mở màn, quay về từ hóa đơn).
struct RevenueList: View {
    let model: RevenueListModel
    let totalTitle: String
    let emptyText: String
    var note: String?
    let onOpenInvoice: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let error = model.error {
            DhEmptyState(
                title: error.kind == .offline ? "ov.offline.title" : "pay.failed",
                description: error.kind == .offline ? String(localized: "pay.offline.body") : nil,
                actionTitle: "retry",
                illustration: .wallet
            ) { Task { await model.refresh() } }
        } else if model.totalAmount == nil {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonCard()
                ForEach(0..<5, id: \.self) { _ in DhSkeletonRow() }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    DhCard {
                        OverviewCaption(text: totalTitle)
                        Text(verbatim: signedVnd(model.totalAmount ?? 0)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                        if model.total > 0 { OverviewCaption(text: String(localized: "pay.count \(model.total)")) }
                    }
                    if model.entries.isEmpty {
                        OverviewCaption(text: emptyText)
                    } else {
                        // shortcut: cả nhóm là một item (khung bo chung) nên dựng hết các dòng, tách theo trang khi có người mở tới vài trăm dòng.
                        DhListGroup { ForEach(model.entries) { EntryRow(entry: $0, onOpen: onOpenInvoice) } }
                    }
                    if model.hasMore { More(model: model) }
                    if let note { OverviewCaption(text: note) }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
    }
}

private struct More: View {
    let model: RevenueListModel

    var body: some View {
        if model.loadingMore {
            DhSpinner().frame(maxWidth: .infinity)
        } else if model.moreFailed {
            HStack {
                OverviewCaption(text: String(localized: "pay.more.failed"))
                Spacer()
                DhTextButton(title: "retry") { Task { await model.more() } }
            }
        } else {
            DhSecondaryButton(title: "pay.more") { Task { await model.more() } }
        }
    }
}

private struct EntryRow: View {
    let entry: RevenueEntryDTO
    let onOpen: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let method = methodText(entry.method) ?? String(localized: "pay.method.other")
        let subtitle = [entryDay(entry.entryDate), method, entry.invoiceCode].compactMap { $0 }.joined(separator: " · ")
        OverviewMoneyRow(
            title: entry.reversal ? String(localized: "pay.reversal \(entry.studentName)") : entry.studentName,
            subtitle: subtitle,
            amount: entry.amount,
            onTap: { onOpen(entry.invoiceId) },
            color: entry.reversal ? colors.error : colors.onSurface,
            description: entry.reversal ? String(localized: "pay.reversal.spoken \(entry.studentName) \(spokenVnd(entry.amount)) \(subtitle)") : nil,
            hint: String(localized: "debt.openInvoice")
        )
    }
}

private func entryDay(_ date: String) -> String { parseDay(date) != nil ? invoiceDayMonth(date) : date }
