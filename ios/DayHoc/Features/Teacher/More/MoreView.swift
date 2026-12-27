import SwiftUI

/// [T15] Tab Thêm (Figma M01): chỉ mục chạy được.
struct MoreView: View {
    let model: MoreModel
    let onPayout: () -> Void
    let onDunning: () -> Void
    let onQuietHours: () -> Void
    let onCompliance: () -> Void
    let onLogout: () async -> Void
    let onDeleteAccount: () -> Void

    @Environment(\.openURL) private var openURL
    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                block("more.section.plan") { planRow }
                block("nav.fees") {
                    payoutRow
                    settingLine("debt.autoDunning", model.dunning, { $0.enabled ? String(localized: "more.dunningOn \($0.offsetsDays.count)") : String(localized: "debt.autoDunning.off") }, onDunning)
                    complianceRow
                }
                block("notifications.title") { settingLine("quiet.title", model.quiet, quietRange, onQuietHours) }
                block("more.section.about") {
                    link("login.termsLinkTerms", DayHocLinks.terms)
                    link("login.termsLinkPrivacy", DayHocLinks.privacy)
                    DhListRow(title: "more.version") { value(Self.version) }.accessibilityElement(children: .combine)
                }
                AccountSection(onLogout: onLogout, onDelete: onDeleteAccount)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private static let version: String = {
        let info = Bundle.main.infoDictionary ?? [:]
        return "\(info["CFBundleShortVersionString"] ?? "") (\(info["CFBundleVersion"] ?? ""))"
    }()

    private func block(_ title: LocalizedStringResource, @ViewBuilder content: @escaping () -> some View) -> some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
            SectionLabel(key: title)
            DhListGroup(content: content)
        }
    }

    private func link(_ title: LocalizedStringKey, _ url: URL) -> some View {
        DhListRow(title: title, onTap: { openURL(url) }) { DhChevron() }.accessibilityAddTraits(.isLink)
    }

    private func value(_ text: String) -> some View {
        Text(text).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
    }

    @ViewBuilder private var planRow: some View {
        if let plan = model.plan {
            DhListRow(title: name(plan.kind), subtitle: plan.until.map { String(localized: "more.plan.until \($0)") }) {
                if let days = plan.daysLeft { value(String(localized: "more.plan.daysLeft \(days)")) }
            }
            .accessibilityElement(children: .combine)
        } else if model.failed {
            DhListRow(title: "more.plan.failed") { DhTextButton(title: "retry") { Task { await model.refresh() } } }
        } else {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                DhSkeletonBar(width: 140, height: 12)
                DhSkeletonBar(width: 100, height: 9)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(TeachHubTokens.Dimens.spacingContent)
        }
    }

    /// Lỗi thì bỏ phụ đề, dòng vẫn mở được T17.
    @ViewBuilder private var payoutRow: some View {
        switch model.payout {
        case .loading:
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                Text("payout.title").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                DhSkeletonBar(width: 140, height: 9)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(TeachHubTokens.Dimens.spacingContent)
        case .missing: payoutRow(String(localized: "payout.missing"))
        case .failed: payoutRow(nil)
        case .primary(let name, let bin, let last4):
            let bank = bankTitle(name, bin)
            payoutRow("\(bank) · \(maskedNumber(last4))", spoken: "\(bank), \(maskedSpoken(last4))")
        }
    }

    private func payoutRow(_ subtitle: String?, spoken: String? = nil) -> some View {
        DhListRow(title: "payout.title", subtitle: subtitle, onTap: onPayout) { DhChevron() }
            .accessibilityLabel([String(localized: "payout.title"), spoken ?? subtitle].compactMap { $0 }.joined(separator: ", "))
    }

    private var complianceRow: some View {
        DhListRow(
            title: "tax.title",
            subtitle: model.tax.map { tax in
                tax.level == .exceeded
                    ? String(localized: "more.taxReached \(shortVnd(tax.thresholdAmount))")
                    : String(localized: "more.taxNear \(shortVnd(tax.thresholdAmount))")
            },
            onTap: onCompliance
        ) { DhChevron() }
    }

    /// Dòng cài đặt chung: đang tải, lỗi (bỏ phụ đề, dòng vẫn mở được), hoặc giá trị.
    @ViewBuilder private func settingLine<T>(_ title: LocalizedStringKey, _ row: SettingRow<T>, _ subtitle: (T) -> String, _ onOpen: @escaping () -> Void) -> some View {
        switch row {
        case .loading:
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                Text(title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                DhSkeletonBar(width: 140, height: 9)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(TeachHubTokens.Dimens.spacingContent)
        case .failed:
            DhListRow(title: title, onTap: onOpen) { DhChevron() }
        case .loaded(let value):
            DhListRow(title: title, subtitle: subtitle(value), onTap: onOpen) { DhChevron() }
        }
    }

    private func name(_ kind: PlanKind) -> LocalizedStringKey {
        switch kind {
        case .free: "more.plan.free"
        case .pro: "more.plan.pro"
        case .trial: "more.plan.trial"
        }
    }
}
