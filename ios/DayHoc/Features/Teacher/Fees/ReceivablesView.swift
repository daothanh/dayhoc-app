import SwiftUI

/// [T11] Mục Công nợ: thẻ tổng, chip lọc, sắp xếp, học viên còn nợ. Tải lại mỗi lần hiện ra (mở mục, quay về từ màn khác).
/// Làm mới lỗi thì báo ở `toast`, chờ toast khác đang hiện tắt đã. Cùng màn với `ReceivablesContent` bên Android.
struct ReceivablesView: View {
    let model: ReceivablesModel
    let timeZone: TimeZone
    @Binding var toast: String?
    let onOpenStudent: (ReceivableRowDTO) -> Void

    private let top = "top"

    var body: some View {
        // `VStack` giữ `.task` chạy đúng một lần khi nội dung đổi nhánh.
        VStack(spacing: 0) { content }
            .task { await model.refresh() }
            .refreshFailureToast(model.refreshError, $toast, onShown: model.refreshErrorShown)
    }

    @ViewBuilder private var content: some View {
        if model.failed {
            ScrollView {
                DhEmptyState(title: "debts.loadFailed", description: String(localized: "debts.checkNetwork"), actionTitle: "retry", illustration: .wallet) {
                    Task { await model.refresh() }
                }
            }
        } else if let summary = model.summary {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        if summary.totalAmount == 0 {
                            DhEmptyState(title: "debts.none.title", description: String(localized: "debts.none.body"), illustration: .wallet)
                        } else {
                            SummaryCard(summary: summary).id(top)
                            DebtChips(selected: model.chip) { chip in
                                proxy.scrollTo(top, anchor: .top)
                                Task { await model.select(chip) }
                            }
                            list(summary) { sort in
                                proxy.scrollTo(top, anchor: .top)
                                Task { await model.sortBy(sort) }
                            }
                        }
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                .refreshable { await model.refresh() }
            }
        } else {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonCard()
                ForEach(0..<5, id: \.self) { _ in DhSkeletonRow() }
                Spacer(minLength: 0)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        }
    }

    @ViewBuilder private func list(_ summary: ReceivablesSummaryDTO, onSort: @escaping (DebtSort) -> Void) -> some View {
        let loaded = !model.listLoading && !model.listFailed
        if loaded, model.rows.isEmpty {
            DebtCaption(text: emptyText)
        } else {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                SectionLabel(key: section(debtorCount(summary, model.chip) ?? model.total))
                Spacer(minLength: 0)
                SortMenu(selected: model.sort, onSelect: onSort)
            }
            if model.listLoading {
                DhSpinner().frame(maxWidth: .infinity)
            } else if model.listFailed {
                HStack {
                    DebtCaption(text: String(localized: "debts.list.failed"))
                    Spacer()
                    DhTextButton(title: "retry") { Task { await model.refresh() } }
                }
            } else {
                // shortcut: cả nhóm là một khối (khung bo chung) nên dựng hết các dòng, tách theo trang khi có giáo viên nhiều hơn vài trăm em nợ.
                let today = dayString(Date(), timeZone)
                DhListGroup { ForEach(model.rows) { DebtorRow(row: $0, today: today, onOpen: onOpenStudent) } }
                if model.hasMore { more }
            }
        }
    }

    private var more: some View {
        Group {
            if model.loadMoreFailed { DhTextButton(title: "retry") { Task { await model.loadMore() } } } else { DhSpinner() }
        }
        .frame(maxWidth: .infinity)
        .task(id: "\(model.page) \(model.updating)") { if !model.loadMoreFailed { await model.loadMore() } }
    }

    private func section(_ count: Int) -> LocalizedStringResource {
        switch model.chip {
        case .all: "debts.section.all \(count)"
        case .overdue: "debts.section.overdue \(count)"
        case .upTo30: "debts.section.30 \(count)"
        case .upTo60: "debts.section.60 \(count)"
        case .over60: "debts.section.over60 \(count)"
        }
    }

    private var emptyText: String {
        switch model.chip {
        case .all: String(localized: "debts.none.body")
        case .overdue: String(localized: "debts.empty.overdue")
        case .upTo30: String(localized: "debts.empty.30")
        case .upTo60: String(localized: "debts.empty.60")
        case .over60: String(localized: "debts.empty.over60")
        }
    }
}

extension View {
    /// Báo làm mới lỗi, chờ toast khác đang hiện (vd. "Đã hủy khoản thu") tắt đã.
    func refreshFailureToast(_ failed: Bool, _ toast: Binding<String?>, onShown: @escaping () -> Void) -> some View {
        let text = String(localized: "today.refreshFailed")
        return onChange(of: failed && (toast.wrappedValue == nil || toast.wrappedValue == text)) { _, due in
            guard due else { return }
            toast.wrappedValue = text
            onShown()
        }
    }
}

private struct SummaryCard: View {
    let summary: ReceivablesSummaryDTO

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhCard {
            DebtCaption(text: String(localized: "debts.total"))
            Text(verbatim: formatVnd(summary.totalAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
            DebtCaption(text: String(localized: "debts.students \(debtorCount(summary, .all) ?? 0)"))
            DebtMoneyLine(label: "debts.bucket.30", value: formatVnd(bucketAmount(summary, .upTo30)))
            DebtMoneyLine(label: "debts.bucket.60", value: formatVnd(bucketAmount(summary, .upTo60)))
            DebtMoneyLine(label: "debts.bucket.over60", value: formatVnd(bucketAmount(summary, .over60)))
            DebtCaption(text: String(localized: "debts.bucket.hint"))
        }
    }
}

/// Chip đang chọn tự cuộn vào khung nhìn (mở từ Hôm nay, chữ lớn).
private struct DebtChips: View {
    let selected: DebtChip
    let onSelect: (DebtChip) -> Void

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    ForEach(DebtChip.allCases, id: \.self) { chip in
                        let (text, spoken) = label(chip)
                        DhFilterPill(text: text, selected: chip == selected) { onSelect(chip) }
                            .accessibilityLabel(Text(verbatim: spoken ?? text))
                            .id(chip)
                    }
                }
            }
            .onChange(of: selected, initial: true) { _, chip in withAnimation { proxy.scrollTo(chip, anchor: .center) } }
        }
    }

    /// Chữ trên chip và chữ VoiceOver đọc thay khi chip viết tắt.
    private func label(_ chip: DebtChip) -> (String, String?) {
        switch chip {
        case .all: (String(localized: "fees.chip.all"), nil)
        case .overdue: (String(localized: "debts.chip.overdue"), nil)
        case .upTo30: (String(localized: "debts.bucket.30"), nil)
        case .upTo60: (String(localized: "debts.chip.60"), String(localized: "debts.bucket.60"))
        case .over60: (String(localized: "debts.chip.over60"), String(localized: "debts.bucket.over60"))
        }
    }
}

private struct SortMenu: View {
    let selected: DebtSort
    let onSelect: (DebtSort) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Menu {
            Picker("debts.sort.title", selection: Binding(get: { selected }, set: { onSelect($0) })) {
                Text("debts.sort.amount").tag(DebtSort.amount)
                Text("debts.sort.overdue").tag(DebtSort.overdue)
                Text("debts.sort.name").tag(DebtSort.name)
            }
            .pickerStyle(.inline)
            .labelsHidden()
        } label: {
            Text(title)
                .dhText(TeachHubTokens.Typo.buttonSmall)
                .foregroundStyle(colors.secondary)
                .multilineTextAlignment(.trailing)
                .frame(minHeight: TeachHubTokens.Dimens.touchTarget)
                .contentShape(Rectangle())
        }
        .accessibilityIdentifier("debts.sort")
    }

    private var title: LocalizedStringKey {
        switch selected {
        case .amount: "debts.sort.byAmount"
        case .overdue: "debts.sort.byOverdue"
        case .name: "debts.sort.byName"
        }
    }
}

private struct DebtorRow: View {
    let row: ReceivableRowDTO
    let today: String
    let onOpen: (ReceivableRowDTO) -> Void

    var body: some View {
        let due = dueState(oldestDueDate: row.oldestDueDate, overdueDays: row.overdueDays, today: today).map(dueText)
        DhListRow(
            title: "\(row.studentName)",
            subtitle: [due, classText(row.classNames)].compactMap { $0 }.joined(separator: " · "),
            onTap: { onOpen(row) },
            leading: { DhAvatar(name: row.studentName) },
            trailing: {
                LineAmount(amount: row.outstandingAmount)
                DhChevron()
            }
        )
    }
}

func dueText(_ due: DueState) -> String {
    switch due {
    case .overdue(let days): String(localized: "debts.overdueDays \(days)")
    case .today: String(localized: "debts.dueToday")
    case .due(let date): String(localized: "debts.dueOn \(invoiceDayMonth(date))")
    }
}

func classText(_ names: [String]) -> String {
    names.isEmpty ? String(localized: "debts.noClass") : names.joined(separator: ", ")
}

struct DebtCaption: View {
    let text: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}

/// Dòng nhãn và giá trị trong thẻ; nhãn xuống dòng, giá trị không bị cắt. VoiceOver đọc liền một câu.
struct DebtMoneyLine: View {
    let label: LocalizedStringKey
    let value: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingControl) {
            Text(label).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)
            Text(verbatim: value).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).fixedSize()
        }
        .accessibilityElement(children: .combine)
    }
}
