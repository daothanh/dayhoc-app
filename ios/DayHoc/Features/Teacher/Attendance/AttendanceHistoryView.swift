import SwiftUI

/// Điểm đến của [T05d] trong NavigationStack.
struct AttendanceHistoryRoute: Hashable, Identifiable {
    let sessionId: String
    let subtitle: String
    let pending: Bool
    var id: String { sessionId }
}

/// Giữ `AttendanceHistoryModel` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct AttendanceHistoryHost: View {
    let route: AttendanceHistoryRoute
    let timeZone: TimeZone
    let onClose: () -> Void

    @State private var model: AttendanceHistoryModel

    init(app: AppModel, route: AttendanceHistoryRoute, timeZone: TimeZone, onClose: @escaping () -> Void) {
        self.route = route
        self.timeZone = timeZone
        self.onClose = onClose
        _model = State(initialValue: AttendanceHistoryModel(service: app.attendance.service, sessionId: route.sessionId))
    }

    var body: some View {
        AttendanceHistoryView(model: model, subtitle: route.subtitle, pending: route.pending, timeZone: timeZone, onBack: onClose)
    }
}

/// [T05d] Lịch sử sửa điểm danh (V15). `pending`: còn điểm danh của buổi chờ gửi, chưa có trong lịch sử.
struct AttendanceHistoryView: View {
    let model: AttendanceHistoryModel
    let subtitle: String
    let pending: Bool
    let timeZone: TimeZone
    let onBack: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "history.title", subtitle: subtitle, onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    if pending {
                        Text("history.pending").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    }
                    if let edits = model.edits {
                        if edits.isEmpty {
                            DhEmptyState(
                                title: "history.empty.title",
                                description: String(localized: "history.empty.body"),
                                illustration: .calendar
                            )
                        } else {
                            DhListGroup {
                                ForEach(Array(edits.enumerated()), id: \.element.id) { i, edit in
                                    if i > 0 { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
                                    EditRow(edit: edit, timeZone: timeZone)
                                }
                            }
                            more
                        }
                    } else if model.error != nil {
                        DhEmptyState(
                            title: "history.load.failed",
                            description: String(localized: model.error?.kind == .offline || model.error?.kind == .timeout ? "history.offline" : "debts.checkNetwork"),
                            actionTitle: "retry",
                            illustration: .error,
                            action: { Task { await model.load() } }
                        )
                    } else {
                        ForEach(0..<5, id: \.self) { _ in DhSkeletonRow() }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .task { if model.edits == nil { await model.load() } }
    }

    @ViewBuilder private var more: some View {
        if model.error != nil {
            HStack {
                Text("history.more.failed").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    .announced(String(localized: "history.more.failed"))
                Spacer()
                DhTextButton(title: "retry") { Task { await model.load() } }
            }
        } else if model.nextCursor != nil {
            DhTextButton(title: model.loadingMore ? "history.loadingMore" : "history.more") { Task { await model.load() } }
                .disabled(model.loadingMore)
        }
    }
}

private struct EditRow: View {
    let edit: HistoryEdit
    let timeZone: TimeZone

    @Environment(\.dhColors) private var colors

    var body: some View {
        let none = String(localized: "history.note.none")
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text(edit.studentName).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            if edit.statusChanged {
                Text("history.change \(statusText(edit.from)) \(statusText(edit.to))")
                    .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    .accessibilityLabel(Text("history.changeSpoken \(statusText(edit.from)) \(statusText(edit.to))"))
                if edit.noteChanged { Text("history.note \(edit.noteAfter ?? none)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface) }
            } else {
                Text("history.note.only \(statusText(edit.to))").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text("history.note.before \(edit.noteBefore ?? none)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text("history.note.after \(edit.noteAfter ?? none)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
            let by = edit.by ?? String(localized: "history.unknownEditor")
            Text([by, edit.at.map { historyTime($0, timeZone) }].compactMap { $0 }.joined(separator: " · "))
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(colors.onSurfaceVariant)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(TeachHubTokens.Dimens.spacingContent)
        .accessibilityElement(children: .combine)
    }

    private func statusText(_ wire: String) -> String { AttStatus(rawValue: wire)?.title ?? wire }

    private func historyTime(_ date: Date, _ tz: TimeZone) -> String {
        let d = dayString(date, tz).split(separator: "-")
        return "\(formatTime(date, tz)) \(d[2])/\(d[1])"
    }
}
