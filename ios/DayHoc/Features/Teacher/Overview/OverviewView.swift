import SwiftUI
import UIKit

/// "tháng 11 năm 2026" cho VoiceOver.
func spokenMonth(_ month: String) -> String {
    guard let (y, m) = parseMonth(month) else { return month }
    // Năm là chữ: để số thì iOS chèn dấu hàng nghìn, VoiceOver đọc "2.026".
    return String(localized: "ov.month.spoken \(m) \(String(y))")
}

/// [T12] Mục Tổng quan của tab Học phí. Tải lại mỗi lần hiện ra; lỗi làm mới báo qua `toast` của không gian giáo viên.
struct OverviewView: View {
    let model: OverviewModel
    @Binding var toast: String?
    let onOpenPeriod: (String) -> Void
    let onOpenPayments: (String) -> Void
    let onOpenDebts: () -> Void
    let onOpenClass: (String) -> Void

    var body: some View {
        Group {
            if model.dead {
                DhEmptyState(
                    title: model.offline ? "ov.offline.title" : "ov.all.failed.title",
                    description: model.offline ? String(localized: "ov.offline.body") : String(localized: "ov.all.failed.body"),
                    actionTitle: "retry",
                    illustration: .wallet
                ) { Task { await model.refresh() } }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        MonthPicker(model: model)
                        Numbers(model: model, onOpenPeriod: onOpenPeriod, onOpenPayments: onOpenPayments, onOpenDebts: onOpenDebts)
                        if model.now != nil || !model.numbers.failed {
                            OverviewCaption(text: String(localized: "ov.explain"))
                        }
                        SectionLabel(key: "ov.class.section")
                        Classes(model: model, onOpen: onOpenClass)
                        Chart(model: model) { model.retryChart() }
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                .refreshable { await model.pull() }
            }
        }
        .task { await model.refresh() }
        .overviewRefreshToast(model.refreshError, $toast) { model.refreshErrorShown() }
    }
}

extension View {
    /// Báo làm mới lỗi khi đã có số: chờ toast khác đang hiện tắt đã.
    func overviewRefreshToast(_ failed: Bool, _ toast: Binding<String?>, onShown: @escaping () -> Void) -> some View {
        let text = String(localized: "ov.refresh.failed")
        return onChange(of: failed && (toast.wrappedValue == nil || toast.wrappedValue == text)) { _, due in
            guard due else { return }
            toast.wrappedValue = text
            onShown()
        }
    }
}

private struct MonthPicker: View {
    let model: OverviewModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        HStack {
            DhIconButton(icon: "ic_arrow_back", label: "ov.month.previous", action: { Task { await model.previous() } }, enabled: model.canGoBack)
            if let month = model.month {
                Text("ov.month \(monthLabel(month))")
                    .dhText(TeachHubTokens.Typo.h3)
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
            } else {
                HStack { DhSkeletonBar(width: 120, height: 12) }.frame(maxWidth: .infinity)
            }
            DhIconButton(icon: "ic_arrow_right", label: "ov.month.next", action: { Task { await model.next() } }, enabled: model.canGoForward)
        }
    }
}

/// Nội dung một ô; `value` `nil` = đang tải.
private struct TileData {
    let label: String
    let value: String?
    let note: String?
    let description: String
    let color: Color
    let onClickLabel: String?
    let onClick: (() -> Void)?
}

private let dhH2Font = UIFont(name: "BeVietnamPro-SemiBold", size: TeachHubTokens.Typo.h2.fontSize)
    ?? .systemFont(ofSize: TeachHubTokens.Typo.h2.fontSize, weight: .semibold)

/// Hai cột chỉ khi giá trị rộng nhất vẫn vừa nửa chiều ngang.
private func valuesFit(_ tiles: [TileData], width: CGFloat) -> Bool {
    let widest = tiles.compactMap(\.value).map { ($0 as NSString).size(withAttributes: [.font: dhH2Font]).width }.max() ?? 0
    return widest <= (width - TeachHubTokens.Dimens.spacingControl) / 2 - TeachHubTokens.Dimens.spacingContent * 2
}

/// Bốn ô số: hai cột; có số không vừa một dòng, hoặc chữ lớn, thì cả bốn thành một cột.
private struct Numbers: View {
    let model: OverviewModel
    let onOpenPeriod: (String) -> Void
    let onOpenPayments: (String) -> Void
    let onOpenDebts: () -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var width: CGFloat = 0

    var body: some View {
        Group {
            let now = model.now
            if now == nil && model.numbers.failed {
                FailedCard(text: String(localized: "ov.numbers.failed")) { model.retryNumbers() }
            } else {
                let current = String(localized: "ov.now")
                let inMonth = model.month.map { " " + spokenMonth($0) } ?? ""
                let byMonth: [TileData]? = model.numbers.failed ? nil : byMonthTiles(inMonth: inMonth)
                let always = alwaysTiles(current: current)
                let stacked = typeSize >= .xxxLarge || (width > 0 && !valuesFit((byMonth ?? []) + always, width: width))
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    if let byMonth {
                        tileRow(byMonth, stacked: stacked)
                    } else {
                        FailedCard(text: String(localized: "ov.month.failed")) { model.retryNumbers() }
                    }
                    tileRow(always, stacked: stacked)
                }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }

    private func byMonthTiles(inMonth: String) -> [TileData] {
        let n = model.numbers.data
        let billedLabel = String(localized: "ov.billed")
        let collectedLabel = String(localized: "ov.collected")
        var billedValue: String?
        var draft: String?
        var spoken: String?
        if let billed = n?.billed {
            switch billed {
            case .none:
                billedValue = String(localized: "ov.billed.none")
                spoken = billedValue?.lowercased()
            case .unsent:
                billedValue = String(localized: "ov.billed.unsent")
                draft = String(localized: "ov.billed.draft")
                spoken = billedValue?.lowercased()
            case .amount(let a, _, let has):
                billedValue = signedVnd(a)
                draft = has ? String(localized: "ov.billed.draft") : nil
                spoken = spokenVnd(a)
            }
        }
        return [
            TileData(
                label: billedLabel,
                value: billedValue,
                note: draft,
                description: [billedLabel + inMonth, spoken, draft?.lowercased()].compactMap { $0 }.joined(separator: ", "),
                color: colors.onSurface,
                onClickLabel: String(localized: "ov.billed.open"),
                onClick: n?.billed.periodId.map { id in { onOpenPeriod(id) } }
            ),
            TileData(
                label: collectedLabel,
                value: n.map { signedVnd($0.collected) },
                note: String(localized: "ov.collected.note"),
                description: [collectedLabel + inMonth, n.map { spokenVnd($0.collected) }].compactMap { $0 }.joined(separator: ", "),
                color: n?.collected == 0 ? colors.onSurface : colors.success,
                onClickLabel: String(localized: "ov.collected.open"),
                onClick: (n != nil && model.month != nil) ? { onOpenPayments(model.month!) } : nil
            ),
        ]
    }

    private func alwaysTiles(current: String) -> [TileData] {
        let now = model.now
        let debtLabel = String(localized: "ov.debt")
        let studentsLabel = String(localized: "ov.students")
        return [
            TileData(
                label: debtLabel,
                value: now.map { signedVnd($0.debt) },
                note: current,
                description: [debtLabel, now.map { spokenVnd($0.debt) }, current.lowercased()].compactMap { $0 }.joined(separator: ", "),
                color: (now?.debt ?? 0) > 0 ? colors.error : colors.onSurface,
                onClickLabel: String(localized: "ov.debt.open"),
                onClick: now != nil ? { onOpenDebts() } : nil
            ),
            TileData(
                label: studentsLabel,
                value: now.map { plainNumber($0.students) },
                note: current,
                description: [studentsLabel, now.map { plainNumber($0.students) }, current.lowercased()].compactMap { $0 }.joined(separator: ", "),
                color: colors.onSurface,
                onClickLabel: nil,
                onClick: nil
            ),
        ]
    }

    @ViewBuilder
    private func tileRow(_ tiles: [TileData], stacked: Bool) -> some View {
        if stacked {
            VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                ForEach(Array(tiles.enumerated()), id: \.offset) { Tile(data: $0.element) }
            }
        } else {
            HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingControl) {
                ForEach(Array(tiles.enumerated()), id: \.offset) {
                    Tile(data: $0.element).frame(maxWidth: .infinity, alignment: .topLeading)
                }
            }
        }
    }
}

private struct Tile: View {
    let data: TileData

    var body: some View {
        DhCard(onTap: data.onClick) {
            VStack(alignment: .leading, spacing: data.value == nil ? TeachHubTokens.Dimens.spacingControl : 0) {
                HStack {
                    OverviewCaption(text: data.label).frame(maxWidth: .infinity, alignment: .leading)
                    if data.onClick != nil { DhChevron() } else { Spacer().frame(width: 20, height: 20) }
                }
                if let value = data.value {
                    Text(verbatim: value).dhText(TeachHubTokens.Typo.h2).foregroundStyle(data.color)
                    if let note = data.note { OverviewCaption(text: note) }
                } else {
                    DhSkeletonBar(width: 110, height: 16)
                    DhSkeletonBar(width: 80, height: 9)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: data.description))
        .accessibilityHint(Text(verbatim: data.onClickLabel ?? ""))
    }
}

private struct FailedCard: View {
    let text: String
    let onRetry: () -> Void

    var body: some View {
        DhCard {
            HStack {
                OverviewCaption(text: text).frame(maxWidth: .infinity, alignment: .leading)
                DhTextButton(title: "retry", action: onRetry)
            }
        }
    }
}

private struct Classes: View {
    let model: OverviewModel
    let onOpen: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.classes.failed {
            FailedCard(text: String(localized: "ov.class.failed")) { model.retryClasses() }
        } else if let rows = model.classes.data {
            if rows.isEmpty {
                DhCard { OverviewCaption(text: String(localized: "ov.class.empty")) }
            } else {
                DhListGroup {
                    ForEach(Array(rows.enumerated()), id: \.offset) { ClassRow(row: $0.element, onOpen: onOpen) }
                }
            }
        } else {
            DhCard {
                ForEach(0..<3, id: \.self) { _ in
                    DhSkeletonBar(width: 160, height: 12)
                    DhSkeletonBar(width: 110, height: 9)
                }
            }
        }
    }
}

private struct ClassRow: View {
    let row: ClassRevenueDTO
    let onOpen: (String) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let id = row.classId
        let rate = row.attendancePercent.map { String(localized: "ov.class.rate \(percentText($0))") } ?? String(localized: "ov.class.norate")
        OverviewMoneyRow(
            title: id == nil ? String(localized: "ov.class.other") : (row.className ?? ""),
            subtitle: id == nil ? String(localized: "ov.class.other.note") : (row.archived ? String(localized: "ov.class.archived \(rate)") : rate),
            amount: row.collectedAmount,
            onTap: id.map { classId in { onOpen(classId) } },
            color: colors.onSurface,
            description: nil,
            hint: String(localized: "ov.class.open"),
            end: id != nil ? AnyView(DhChevron()) : AnyView(Spacer().frame(width: 20, height: 20))
        )
    }
}

/// Dòng có số tiền bên phải; chữ lớn thì số tiền xuống dưới tên.
struct OverviewMoneyRow: View {
    let title: String
    let subtitle: String
    let amount: Int
    let onTap: (() -> Void)?
    var color: Color
    let description: String?
    let hint: String?
    var end: AnyView? = nil

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let stacked = typeSize >= .xxxLarge
        let money = Text(verbatim: signedVnd(amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(color)
        Group {
            if let description {
                dhRow(stacked: stacked, money: money).accessibilityLabel(Text(verbatim: description))
            } else {
                dhRow(stacked: stacked, money: money)
            }
        }
        .accessibilityHint(Text(verbatim: hint ?? ""))
    }

    private func dhRow<M: View>(stacked: Bool, money: M) -> some View {
        DhListRow(
            title: "\(title)",
            subtitle: subtitle,
            onTap: onTap,
            below: stacked ? AnyView(money) : nil,
            stackTrailingAt: .xxxLarge,
            leading: { EmptyView() },
            trailing: {
                if !stacked { money }
                end
            }
        )
    }
}

private struct Chart: View {
    let model: OverviewModel
    let onRetry: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.chart.failed {
            FailedCard(text: String(localized: "ov.chart.failed"), onRetry: onRetry)
        } else {
            DhCard {
                Text("ov.chart.title").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
                chartBody
            }
        }
    }

    @ViewBuilder
    private var chartBody: some View {
        let months = model.chart.data
        if months == nil {
            DhSkeletonBar(width: 180, height: 12)
            DhSkeletonBar(height: 120)
        } else if months!.allSatisfy({ $0.collectedAmount == 0 }) {
            OverviewCaption(text: String(localized: "ov.chart.empty"))
        } else {
            let hint = String(localized: "ov.chart.hint")
            let shown = months!.first { $0.month == (model.picked ?? model.month) }
            Text(verbatim: shown.map { String(localized: "ov.chart.value \(monthLabel($0.month)) \(signedVnd($0.collectedAmount))") } ?? hint)
                .dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            let viewing = String(localized: "ov.chart.viewing")
            let fractions = barFractions(months!.map(\.collectedAmount))
            let bars = months!.enumerated().map { i, m -> DhBar in
                let spoken = spokenMonth(m.month).capitalizedFirst + ", " + spokenVnd(m.collectedAmount)
                return DhBar(
                    label: String(localized: "ov.chart.label \(parseMonth(m.month)?.month ?? 0)"),
                    fraction: fractions[i],
                    description: m.month == model.month ? "\(spoken), \(viewing)" : spoken
                )
            }
            let indexOf: (String?) -> Int? = { month in
                guard let month else { return nil }
                return months!.firstIndex { $0.month == month }
            }
            DhBarChart(bars: bars, highlighted: indexOf(model.month), picked: indexOf(model.picked)) { model.pick(months![$0].month) }
            let range = String(localized: "ov.chart.range \(monthLabel(months!.first!.month)) \(monthLabel(months!.last!.month))")
            OverviewCaption(text: shown == nil ? range : "\(range) \(hint).").accessibilityHidden(true)
        }
    }
}

struct OverviewCaption: View {
    let text: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
