import SwiftUI

/// [T15] Tab Thêm (Figma M01): chỉ mục chạy được. Tài khoản nhận tiền thêm vào khi có màn T17.
struct MoreView: View {
    let model: MoreModel
    let onLogout: () async -> Void
    let onDeleteAccount: () -> Void

    @Environment(\.openURL) private var openURL
    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                block("more.section.plan") { planRow }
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

    private func name(_ kind: PlanKind) -> LocalizedStringKey {
        switch kind {
        case .free: "more.plan.free"
        case .pro: "more.plan.pro"
        case .trial: "more.plan.trial"
        }
    }
}
