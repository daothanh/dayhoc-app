import SwiftUI

/// [T14] Gói của bạn (P01–P09).
struct PlanScreen: View {
    let model: PlanModel
    let onBack: () -> Void
    let onMessage: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "plan.title", onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            Group {
                if model.error != nil {
                    errorView
                } else if let plan = model.plan {
                    planContent(plan)
                } else {
                    loading
                }
            }
        }
        .safeAreaInset(edge: .bottom) { if model.plan?.canTry == true { bottomBar } }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .task { await model.refresh() }
        .onChange(of: model.started) { _, started in
            guard let started else { return }
            onMessage(String(localized: "plan.trialDone \(started)"))
            model.startedShown()
        }
    }

    private var errorView: some View {
        let offline = model.error == .offline
        let title: LocalizedStringKey = offline ? "plan.offlineTitle" : "more.plan.failed"
        let description = String(localized: offline ? "plan.offlineBody" : "plan.failedBody")
        return DhEmptyState(title: title, description: description, actionTitle: "retry", illustration: .error) {
            Task { await model.refresh() }
        }
    }

    private var loading: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhCard {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        DhSkeletonBar(width: 180, height: 24)
                        DhSkeletonBar(height: 12)
                    }
                }
                DhSkeletonBar(width: 140, height: 12)
                DhSkeletonBar(height: 48)
                DhSkeletonBar(width: 140, height: 12)
                DhSkeletonBar(height: 48)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private func planContent(_ plan: PlanView) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                // Gói đổi mà không còn thử được: không có thanh dưới, vẫn phải báo.
                if !plan.canTry, let problem = model.problem { TrialProblemBanner(problem: problem) }
                PlanBody(plan: plan, timeZone: model.timeZone)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
    }

    private var bottomBar: some View {
        DhBottomActionBar {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                if let problem = model.problem {
                    TrialProblemBanner(problem: problem)
                } else {
                    PlanCaption(text: String(localized: "plan.trialNote"))
                }
                let retry = model.problem != nil && model.problem != .changed
                DhPrimaryButton(
                    title: retry ? "retry" : "plan.trialCta",
                    loadingTitle: "plan.trialStarting",
                    isLoading: model.starting,
                    identifier: "plan.trial"
                ) { Task { await model.startTrial() } }
            }
        }
    }
}

/// Giữ model suốt đời của màn đẩy T14.
struct PlanHost: View {
    private let app: AppModel
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var model: PlanModel

    init(app: AppModel, onBack: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        self.onBack = onBack
        self.onMessage = onMessage
        _model = State(initialValue: PlanModel(
            client: PlanClient(api: PlanAPI(api: app.api), onPro: app.attendance.resumeReadOnly),
            timeZone: app.today.timeZone
        ))
    }

    var body: some View {
        PlanScreen(model: model, onBack: onBack, onMessage: onMessage)
    }
}

private struct PlanBody: View {
    let plan: PlanView
    let timeZone: TimeZone

    @Environment(\.dhColors) private var colors

    var body: some View {
        if plan.soon {
            if plan.kind == .trial {
                DhInfoBanner(title: "plan.soonTrial \(plan.daysLeft ?? 0)", description: String(localized: "plan.afterKept"), warning: true)
            } else {
                DhInfoBanner(title: "plan.soonPro \(plan.daysLeft ?? 0)", description: String(localized: "plan.afterKept"), warning: true)
            }
        }
        PlanCard(plan: plan, timeZone: timeZone)
        SectionLabel(key: "plan.usageSection")
        DhListGroup {
            UsageRow(
                title: String(localized: "plan.usageClasses"),
                used: plan.classes,
                max: plan.maxClasses,
                spokenUsed: String(localized: "plan.spokenClasses \(plan.classes)"),
                note: plan.readOnlyClasses > 0 ? String(localized: "plan.usageReadOnly \(plan.classes - plan.readOnlyClasses) \(plan.readOnlyClasses)") : nil
            )
            UsageRow(
                title: String(localized: "plan.usageStudents"),
                used: plan.students,
                max: plan.maxStudents,
                spokenUsed: String(localized: "plan.spokenStudents \(plan.students)"),
                note: plan.maxStudents.flatMap { plan.students >= $0 ? String(localized: "plan.usageStudentsFull") : nil }
            )
        }
        if plan.kind == .free || plan.canTry {
            SectionLabel(key: "plan.benefits")
            DhListGroup {
                DhListRow(title: "plan.benefitClasses") { EmptyView() }
                DhListRow(title: "plan.benefitStudents") { EmptyView() }
            }
        }
        let afterFree = (plan.kind == .free && plan.canTry) ? plan.maxClasses.map { String(localized: "plan.afterFree \($0)") } : nil
        let after = afterFree ?? ((plan.kind == .trial && !plan.soon) ? String(localized: "plan.after") : nil)
        if let after {
            SectionLabel(key: "plan.afterSection")
            DhCard {
                Text("plan.kept").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                Text(verbatim: after).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
        }
        if plan.readOnlyClasses > 0 {
            DhCard {
                Text("plan.roTitle").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
                Text("plan.roBody").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                PlanCaption(text: String(localized: "plan.roFee"))
            }
        } else if plan.soon {
            PlanCaption(text: String(localized: "plan.roFee"))
        }
        if plan.soon {
            PlanCaption(text: String(localized: "plan.noSale"))
        } else if !plan.isPro && !plan.canTry {
            PlanCaption(text: String(localized: "plan.trialUsed"))
        }
    }
}

private struct PlanCard: View {
    let plan: PlanView
    let timeZone: TimeZone

    @Environment(\.dhColors) private var colors

    var body: some View {
        let title: LocalizedStringKey = switch plan.kind {
        case .free: "more.plan.free"
        case .trial: "plan.trial"
        case .pro: "more.plan.pro"
        case .expired: "plan.expired"
        }
        let time = plan.endsAt.map { formatTime($0, timeZone) }
        let date = plan.endsAt.map { planDay($0, timeZone) }
        let ends: String? = {
            guard let time, let date else { return nil }
            if plan.isPro, let days = plan.daysLeft { return String(localized: "plan.leftUntil \(days) \(time) \(date)") }
            if plan.kind == .expired { return String(localized: "plan.ended \(time) \(date)") }
            return nil
        }()
        let limits: String? = {
            if plan.isPro || plan.maxClasses == nil || plan.maxStudents == nil { return nil }
            if plan.kind == .expired { return String(localized: "plan.expiredLimits \(plan.maxClasses!) \(plan.maxStudents!)") }
            return String(localized: "plan.freeLimits \(plan.maxClasses!) \(plan.maxStudents!)")
        }()
        DhCard {
            Text(title).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            ForEach([ends, limits].compactMap { $0 }, id: \.self) { line in
                Text(verbatim: line).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
        }
    }
}

private struct UsageRow: View {
    let title: String
    let used: Int
    let max: Int?
    let spokenUsed: String
    let note: String?

    @Environment(\.dhColors) private var colors

    var body: some View {
        let unlimited = String(localized: "plan.unlimited")
        let subtitle = note ?? (max == nil ? unlimited : nil)
        let value = max.map { "\(used)/\($0)" } ?? "\(used)"
        let spokenLimit = max.map { String(localized: "plan.spokenLimit \($0)") }
        let spoken = [title, spokenUsed, spokenLimit, subtitle].compactMap { $0 }.joined(separator: ", ")
        DhListRow(title: "\(title)", subtitle: subtitle) {
            Text(verbatim: value).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: spoken))
    }
}

struct TrialProblemBanner: View {
    let problem: TrialProblem

    var body: some View {
        let (title, body): (LocalizedStringKey, String?) = switch problem {
        case .unsure: ("plan.problemUnsure", String(localized: "plan.problemUnsureBody"))
        case .offline: ("plan.offlineTitle", String(localized: "plan.problemOfflineBody"))
        case .inProgress: ("plan.problemInProgress", nil)
        case .changed: ("plan.problemChanged", nil)
        case .rateLimited: ("invite.rateLimited", nil)
        case .failed: ("plan.problemFailed", nil)
        }
        DhInfoBanner(title: title, description: body, warning: problem != .inProgress)
    }
}

private struct PlanCaption: View {
    let text: String

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}
