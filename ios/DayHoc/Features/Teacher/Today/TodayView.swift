import SwiftUI

/// [T03] Hôm nay: nội dung dưới App Bar. Chạm thẻ → `onSession` (sheet T05a); nút "Điểm danh" và thẻ đã điểm danh →
/// `onAttendance` (T04). `onOverdue`: dòng "Học sinh quá hạn" → Công nợ, chip Quá hạn (T11).
struct TodayView: View {
    let model: TodayModel
    /// Việc cần báo của các buổi đã gửi nền.
    let followUps: [AttendanceFollowUp]
    let onFollowUpRead: (AttendanceFollowUp) -> Void
    let onFollowUpDebts: (AttendanceFollowUp) -> Void
    let onOverdue: () -> Void
    let onSession: (TodaySession) -> Void
    let onAttendance: (TodaySession) -> Void
    let onOpenSchedule: () -> Void
    let onContinueSetup: (OnboardingStep) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(spacing: 0) {
            SavedDataBanner(offline: model.offline, stale: model.stale)
            if let data = model.data {
                // Giờ trôi qua thì thẻ buổi tự chuyển trạng thái; sang ngày mới thì tải lại.
                TimelineView(.everyMinute) { context in
                    content(data, now: context.date)
                        .onChange(of: dayString(context.date, model.timeZone)) { _, day in
                            if day != dayString(data.date, model.timeZone) { Task { await model.refresh() } }
                        }
                }
            } else if model.failed {
                ScrollView {
                    if model.nothingSaved {
                        NothingSaved { Task { await model.refresh() } }
                    } else {
                        DhEmptyState(title: "today.loadFailed", description: nil, actionTitle: "today.retry") {
                            Task { await model.refresh() }
                        }
                    }
                }
            } else {
                skeleton
            }
        }
    }

    private func content(_ data: TodayData, now: Date) -> some View {
        let sessions = arrange(data.sessions, now: now, pendingIds: model.pendingSessions, failedIds: model.failedSessions,
                                   upgradeIds: model.awaitingUpgradeSessions)
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                let dateLine = formatDateLine(data.date, model.timeZone)
                Text(model.usingSaved
                    ? String(localized: "saved.dateUpdated \(dateLine) \(formatUpdatedAt(data.updatedAt, now: now, model.timeZone))")
                    : dateLine)
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                ForEach(followUps, id: \.sessionId) { f in
                    FollowUpCard(followUp: f, onRead: { onFollowUpRead(f) }, onOpenDebts: { onFollowUpDebts(f) })
                }
                if sessions.isEmpty {
                    empty(data.next, canCreate: !model.usingSaved)
                } else {
                    section(String(localized: "today.section.sessions \(sessions.count)"))
                    ForEach(sessions) { sessionCard($0) }
                }
                let setup = bannerSteps(data.setupSteps, sessionsEmpty: sessions.isEmpty, next: data.next)
                if !setup.isEmpty { setupBanner(setup) }
                if let overdue = data.overdue, overdue.studentCount > 0 {
                    section(String(localized: "today.section.todo"))
                    DhListRow(
                        title: "today.overdue.title",
                        subtitle: String(localized: "today.overdue.total \(formatVnd(overdue.totalAmount))"),
                        onTap: onOverdue
                    ) { DhChip(text: "\(overdue.studentCount)", style: .counter) }
                        .accessibilityLabel(Text("today.overdue.a11y \(overdue.studentCount) \(thousands(String(overdue.totalAmount)))"))
                        .accessibilityIdentifier("today.overdue")
                }
                if model.usingSaved {
                    Text("today.saved.footer")
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
    }

    private func section(_ text: String) -> some View {
        Text(text.uppercased()).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
    }

    private var skeleton: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSkeletonText()
            ForEach(0..<3, id: \.self) { _ in DhSkeletonCard() }
            ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }
            Spacer()
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private func sessionCard(_ s: TodaySession) -> some View {
        switch s.kind {
        case .teaching where s.showsNeedsNetwork, .missed where s.showsNeedsNetwork:
            DhCard(style: .default, onTap: { onSession(s) }) { header(s) }
        case .teaching, .missed:
            // Nút "Điểm danh" nằm trong thẻ: vùng bấm của thẻ là phần tiêu đề (Button riêng), không lồng Button trong Button.
            DhCard(style: .emphasis) {
                Button { onSession(s) } label: { header(s) }.buttonStyle(.plain)
                DhPrimaryButton(title: "today.attendance") { onAttendance(s) }
            }
        case .upcoming:
            DhCard(style: .default, onTap: { onSession(s) }) { header(s) }
        case .taught:
            DhCard(style: .muted, onTap: { onAttendance(s) }) {
                header(s)
                // Lô chờ đồng bộ: phụ huynh chưa được báo (US-3.5), đọc từ outbox nên không cần mạng.
                if s.syncFailed {
                    DhChip(text: String(localized: "today.chip.syncFailed"), style: .danger)
                } else if s.awaitingUpgrade {
                    DhChip(text: String(localized: "today.chip.awaitingUpgrade"), style: .warning)
                } else if s.pending {
                    DhChip(text: String(localized: "today.chip.pending"), style: .dashed)
                }
            }
        case .cancelled:
            DhCard(style: .muted, onTap: { onSession(s) }) { header(s) }
        }
    }

    private func header(_ s: TodaySession) -> some View {
        let parts = [formatTimeRange(s.start, s.end, model.timeZone)]
            + (s.showsNeedsNetwork
                ? [String(localized: "session.noRoster")]
                : (s.enrolled.map { [String(localized: "today.students \($0)")] } ?? []) + (s.location.map { [$0] } ?? []))
        // Chip không co: cỡ chữ trợ năng thì chip xuống dòng dưới tên lớp.
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline))
            : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingControl))
        return layout {
            VStack(alignment: .leading, spacing: 0) {
                Text(s.className).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).lineLimit(1)
                Text(parts.joined(separator: " · "))
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if s.isMakeup { DhChip(text: String(localized: "today.chip.makeup")) }
            if s.showsNeedsNetwork {
                DhChip(text: String(localized: "session.chip.needsNetwork"))
            } else if let chip = chip(s) {
                chip
            }
        }
        .contentShape(Rectangle())
    }

    private func chip(_ s: TodaySession) -> DhChip? {
        switch s.kind {
        case .teaching: DhChip(text: String(localized: "today.chip.teaching"), style: .filled)
        case .missed: DhChip(text: String(localized: "today.chip.missed"), style: .filled)
        case .upcoming: DhChip(text: String(localized: "today.chip.upcoming"))
        case .cancelled: DhChip(text: String(localized: "today.chip.cancelled"))
        case .taught where s.pending: nil
        case .taught:
            if let a = s.attended, let t = s.total {
                DhChip(text: String(localized: "today.chip.taughtCount \(a) \(t)"), style: .success)
            } else {
                DhChip(text: String(localized: "today.chip.taught"), style: .success)
            }
        }
    }

    private func setupBanner(_ steps: [OnboardingStep]) -> some View {
        let names = steps.map { step -> String in
            switch step {
            case .addStudents: String(localized: "today.setup.addStudents")
            default: String(localized: "today.setup.setSchedule")
            }
        }
        return DhInfoBanner(
            title: "today.setup.title \(steps.count)",
            description: names.joined(separator: " · "),
            actionTitle: "today.setup.continue",
            onAction: { onContinueSetup(steps[0]) }
        )
    }

    @ViewBuilder
    private func empty(_ next: NextSession?, canCreate: Bool) -> some View {
        switch todayEmptyVariant(next: next) {
        case .nextSession:
            let description = next.map {
                String(localized: "today.empty.next \($0.className) \(formatShortDay($0.day, model.timeZone)) \($0.time)")
            }
            DhEmptyState(title: "today.empty.title", description: description, actionTitle: "today.empty.action", action: onOpenSchedule)
        case .noSchedule:
            DhEmptyState(
                title: "today.empty.title",
                description: canCreate ? String(localized: "today.empty.none") : nil,
                actionTitle: canCreate ? "today.empty.create" : nil,
                illustration: .calendarPlus,
                action: { onContinueSetup(.setSchedule) }
            )
        }
    }
}

/// Banner khi đang hiện dữ liệu lưu (Figma M22): mất mạng, hoặc có mạng mà server lỗi hay chậm.
struct SavedDataBanner: View {
    let offline: Bool
    let stale: Bool

    var body: some View {
        if offline {
            DhOfflineBanner(title: "today.offline.title", description: "today.offline.body")
        } else if stale {
            DhOfflineBanner(title: "saved.stale.title", description: "saved.stale.body")
        }
    }
}

/// Mất mạng mà máy chưa lưu lịch.
struct NothingSaved: View {
    let onRetry: () -> Void

    var body: some View {
        DhEmptyState(title: "saved.none.title", description: String(localized: "saved.none.body"), actionTitle: "retry", action: onRetry)
    }
}
