import SwiftUI

/// [T05] Lịch — Ngày (Figma D01, D30, D31): hàng tuần ‹ ›, dải 7 ngày có chấm, danh sách buổi của ngày chọn.
/// Chạm buổi → `onSession` (sheet T05a). `pending`, `failed`, `awaitingUpgrade` là lô điểm danh trong outbox (đọc từ Hôm nay).
struct ScheduleView: View {
    let model: ScheduleModel
    let pending: Set<String>
    let failed: Set<String>
    var awaitingUpgrade: Set<String> = []
    let onSession: (TodaySession) -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    private var tz: TimeZone { model.timeZone }

    var body: some View {
        let sessions = model.sessions.map { mergePending($0, pendingIds: pending, failedIds: failed, upgradeIds: awaitingUpgrade) }
        let day = sessions?.filter { dayString($0.start, tz) == dayString(model.selected, tz) }
        VStack(spacing: 0) {
            SavedDataBanner(offline: model.offline, stale: model.stale)
            weekRow
            dayStrip(sessions.map { dotsByDay($0, tz) } ?? [:])
            if model.usingSaved, let updatedAt = model.updatedAt {
                Text("saved.updated \(formatUpdatedAt(updatedAt, now: .now, tz))")
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                    .padding(.top, 8)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    Text(formatSheetDay(model.selected, tz).uppercased())
                        .dhText(TeachHubTokens.Typo.section)
                        .foregroundStyle(colors.onSurfaceVariant)
                    if let day {
                        if model.usingSaved, model.savedDays?.contains(dayString(model.selected, tz)) == false {
                            DhEmptyState(title: "saved.dayMissing", description: nil, actionTitle: "retry") { Task { await model.refresh() } }
                        } else if day.isEmpty {
                            DhEmptyState(title: "schedule.empty.title", description: String(localized: "schedule.empty.body"))
                        } else {
                            let clash = conflicts(day)
                            ForEach(day) { row($0, clashWith: clash[$0.id]) }
                        }
                    } else if model.nothingSaved {
                        NothingSaved { Task { await model.refresh() } }
                    } else if model.failed {
                        DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refresh() } }
                    } else {
                        ForEach(0..<3, id: \.self) { _ in DhSkeletonCard() }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .refreshable { await model.refresh() }
        }
    }

    private var weekRow: some View {
        HStack {
            DhIconButton(icon: "ic_arrow_right", label: "schedule.prevWeek") { model.shiftWeek(-1) }
                .rotationEffect(.degrees(180))
            Text(weekLabel(model.week, tz))
                .dhText(TeachHubTokens.Typo.bodyBold)
                .foregroundStyle(colors.onSurface)
                .frame(maxWidth: .infinity)
            DhIconButton(icon: "ic_arrow_right", label: "schedule.nextWeek") { model.shiftWeek(1) }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, 8)
    }

    private func dayStrip(_ dots: [String: Int]) -> some View {
        let todayKey = dayString(.now, tz)
        return HStack(spacing: 4) {
            ForEach(weekDays(model.week, tz), id: \.self) { d in
                let selected = dayString(d, tz) == dayString(model.selected, tz)
                let fg = selected ? colors.onPrimary : colors.onSurface
                Button { model.select(d) } label: {
                    VStack(spacing: 0) {
                        Text(weekdayShort(d, tz)).dhText(TeachHubTokens.Typo.caption)
                            .foregroundStyle(selected ? fg : colors.onSurfaceVariant)
                        Text(verbatim: String(dayString(d, tz).suffix(2)))
                            .dhText(TeachHubTokens.Typo.h3)
                            .underline(dayString(d, tz) == todayKey)
                            .foregroundStyle(fg)
                        HStack(spacing: 3) {
                            ForEach(0..<(dots[dayString(d, tz)] ?? 0), id: \.self) { _ in
                                Circle().fill(selected ? fg : colors.secondary).frame(width: 4, height: 4)
                            }
                        }
                        .frame(height: 6)
                    }
                    .frame(maxWidth: .infinity, minHeight: 64, maxHeight: 64)
                    .background(selected ? colors.primary : .clear, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(.horizontal, 8)
        // 7 cột chung một hàng: chữ to hơn nữa thì số ngày thành "…".
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    private func row(_ s: TodaySession, clashWith: String?) -> some View {
        let cancelled = s.kind == .cancelled
        var parts = [formatTimeRange(s.start, s.end, tz)]
        if cancelled {
            parts.append(String(localized: "schedule.notCharged"))
        } else if s.showsNeedsNetwork {
            parts.append(String(localized: "session.noRoster"))
        } else {
            if let n = s.enrolled { parts.append(String(localized: "today.students \(n)")) }
            if let l = s.location { parts.append(l) }
        }
        let stacked = typeSize >= .xxxLarge
        return HStack(alignment: .top, spacing: 8) {
            // Chữ lớn: cột giờ hẹp làm "18:00" gãy đôi, mà giờ đã có trong thẻ.
            if !stacked {
                Text(formatTime(s.start, tz))
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(width: 48, alignment: .leading)
                    .padding(.top, 14)
            }
            DhCard(style: cancelled || s.kind == .taught ? .muted : .default, onTap: { onSession(s) }) {
                DhTextWithChips {
                    if s.isMakeup { DhChip(text: String(localized: "today.chip.makeup")) }
                    chip(s, clashWith: clashWith)
                } text: {
                    Text(s.className).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                        .strikethrough(cancelled).lineLimit(stacked ? nil : 1)
                    Text(parts.joined(separator: " · ")).dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(colors.onSurfaceVariant).lineLimit(stacked ? nil : 1)
                }
                if s.syncFailed {
                    DhChip(text: String(localized: "today.chip.syncFailed"), style: .danger)
                } else if s.awaitingUpgrade {
                    DhChip(text: String(localized: "today.chip.awaitingUpgrade"), style: .warning)
                } else if s.pending {
                    DhChip(text: String(localized: "today.chip.pending"), style: .dashed)
                }
            }
        }
    }

    @ViewBuilder
    private func chip(_ s: TodaySession, clashWith: String?) -> some View {
        if s.kind == .cancelled {
            DhChip(text: String(localized: "today.chip.cancelled"), style: .dangerFilled)
        } else if s.showsNeedsNetwork {
            DhChip(text: String(localized: "session.chip.needsNetwork"))
        } else if let clashWith {
            DhChip(text: String(localized: "schedule.conflict \(clashWith)"), style: .warning)
        } else {
            switch s.kind {
            case .taught: if !s.pending { DhChip(text: String(localized: "today.chip.taught"), style: .success) }
            case .teaching: DhChip(text: String(localized: "today.chip.teaching"), style: .filled)
            case .missed: DhChip(text: String(localized: "today.chip.missed"), style: .filled)
            default: DhChip(text: String(localized: "today.chip.upcoming"))
            }
        }
    }
}

/// Điểm đến của T05b trong NavigationStack: buổi cần dời, hoặc buổi đã hủy cần tạo buổi bù.
struct SessionChangeRoute: Hashable, Identifiable {
    let session: TodaySession
    let makeup: Bool
    var id: String { session.id }
    static func == (a: Self, b: Self) -> Bool { a.session.id == b.session.id && a.makeup == b.makeup }
    func hash(into h: inout Hasher) { h.combine(session.id); h.combine(makeup) }
}

/// [T05b] Dời buổi / Tạo buổi bù (Figma D03), toàn màn. Giữ thời lượng buổi gốc; giờ mặc định = giờ buổi gốc.
/// `onConfirm` nhận `startsAt` ISO 8601.
struct SessionChangeView: View {
    let session: TodaySession
    let makeup: Bool
    let timeZone: TimeZone
    let busy: Bool
    let onClose: () -> Void
    let onConfirm: (String) -> Void

    @State private var date: Date?
    @State private var minutes: Int
    @Environment(\.dhColors) private var colors

    init(session: TodaySession, makeup: Bool, timeZone: TimeZone, busy: Bool, onClose: @escaping () -> Void, onConfirm: @escaping (String) -> Void) {
        self.session = session
        self.makeup = makeup
        self.timeZone = timeZone
        self.busy = busy
        self.onClose = onClose
        self.onConfirm = onConfirm
        _minutes = State(initialValue: minutesOf(formatTime(session.start, timeZone)))
    }

    private var title: String {
        makeup ? String(localized: "schedule.makeup.title \(session.className)") : String(localized: "schedule.reschedule.title \(session.className)")
    }

    private var duration: Int { Int(session.end.timeIntervalSince(session.start) / 60) }
    private var originMinutes: Int { minutesOf(formatTime(session.start, timeZone)) }

    var body: some View {
        let tz = timeZone
        let future = date.map { isFuture($0, minutes: minutes, tz, now: .now) } ?? false
        // Giữ nguyên ngày giờ cũ thì không có gì để dời.
        let same = date.map { dayString($0, tz) == dayString(session.start, tz) } == true && minutes == originMinutes
        let originLine = "\(formatShortDay(session.start, tz)) · \(formatTimeRange(session.start, session.end, tz))"
        return VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: title,
                onBack: onClose,
                backIcon: "ic_close",
                backLabel: "session.sheet.close",
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            .accessibilityAddTraits(.isHeader)
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    Text("schedule.original \(originLine)")
                        .dhText(TeachHubTokens.Typo.body)
                        .foregroundStyle(colors.onSurfaceVariant)
                    FormField(label: "schedule.newDate", required: true) {
                        DateSelect(
                            date: date,
                            minDate: Calendar(identifier: .gregorian).startOfDay(for: .now),
                            fallback: max(session.start, .now),
                            placeholder: "schedule.newDateHint",
                            onPick: { date = $0 }
                        )
                    }
                    FormField(label: "schedule.start", required: true) {
                        TimeField(value: hhmm(minutes), suffix: String(localized: "schedule.startSuffix \(duration)")) { minutes = minutesOf($0) }
                    }
                    if date != nil, !future {
                        Text("schedule.past").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                    }
                    if let d = date {
                        let span = "\(hhmm(minutes))–\(hhmm((minutes + duration) % (24 * 60)))"
                        Text("schedule.preview").textCase(.uppercase)
                            .dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
                        Text(makeup
                            ? "schedule.preview.makeup \(session.className) \(formatShortDay(d, tz)) \(span)"
                            : "schedule.preview.reschedule \(session.className) \(formatShortDay(session.start, tz)) \(formatShortDay(d, tz)) \(span)")
                            .dhText(TeachHubTokens.Typo.body)
                            .foregroundStyle(colors.onSurface)
                            .padding(TeachHubTokens.Dimens.spacingContent)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(colors.surfaceContainerLow, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.cardRadius))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .safeAreaInset(edge: .bottom) {
                DhBottomActionBar {
                    DhPrimaryButton(title: makeup ? "schedule.confirm.makeup" : "schedule.confirm.reschedule", isLoading: busy) {
                        if let d = date { onConfirm(startsAtIso(d, minutes: minutes, tz)) }
                    }
                    .disabled(!future || same)
                }
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
    }
}

/// [T05c] Dialog hủy buổi (Figma D05).
struct CancelSessionDialog: View {
    let session: TodaySession
    let timeZone: TimeZone
    let busy: Bool
    let onDismiss: () -> Void
    let onConfirm: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        ZStack {
            Color.black.opacity(0.4).ignoresSafeArea().onTapGesture(perform: onDismiss)
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                Text("schedule.cancel.title \(formatShortDay(session.start, timeZone))")
                    .dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                Text("schedule.cancel.body").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                    DhSecondaryButton(title: "schedule.cancel.no", action: onDismiss)
                    DhPrimaryButton(title: "schedule.cancel.yes", isLoading: busy, action: onConfirm)
                }
                .padding(.top, 4)
            }
            .padding(20)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.dialogRadius))
            .padding(.horizontal, 32)
            .accessibilityAddTraits(.isModal)
        }
    }
}

/// Chữ thông báo (snackbar) cho kết quả đổi lịch.
func scheduleNoticeText(_ n: ScheduleNotice) -> String {
    switch n {
    case .rescheduled: String(localized: "schedule.done.rescheduled")
    case .madeUp: String(localized: "schedule.done.madeUp")
    case .cancelled: String(localized: "schedule.done.cancelled")
    case .failed(let e):
        switch (e.kind, e.code) {
        case (.offline, _), (.timeout, _): String(localized: "error.offline")
        case (_, "SESSION_HAS_ATTENDANCE"): String(localized: "schedule.error.hasAttendance")
        case (_, "SESSION_CANCELLED"): String(localized: "schedule.error.cancelled")
        case (_, "CONFLICT_STALE"): String(localized: "schedule.error.stale")
        case (_, "READONLY_PLAN_LIMIT"): String(localized: "classSettings.readOnly")
        case (_, "VALIDATION_FAILED"): String(localized: "schedule.error.past")
        default: String(localized: "schedule.error.generic")
        }
    }
}
