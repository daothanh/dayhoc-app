import SwiftUI

/// [T05a] Bottom sheet Chi tiết buổi (Figma A02). `loadRepeat` trả "T2-T4-T6" từ quy tắc lặp của lớp
/// (`GET /classes/{id}`); không có thì dòng ngày bỏ phần "lặp". Dời / Tạo buổi bù / Hủy buổi (T05b, T05c)
/// chỉ hiện khi buổi cho phép (`changeActions`).
struct SessionSheet: View {
    let session: TodaySession
    let timeZone: TimeZone
    let loadRepeat: @Sendable (String) async -> String?
    let onAttend: () -> Void
    let onDismiss: () -> Void
    let onReschedule: () -> Void
    let onMakeup: () -> Void
    let onCancel: () -> Void
    let online: Bool
    /// Đang hiện dữ liệu cũ: khóa dời, hủy, tạo buổi bù.
    let usingSaved: Bool
    let onHistory: () -> Void

    @State private var repeatText: String?
    @Environment(\.dhColors) private var colors

    var body: some View {
        let day = "\(formatSheetDay(session.start, timeZone)) · \(formatTimeRange(session.start, session.end, timeZone))"
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            HStack {
                Text(verbatim: session.className)
                    .dhText(TeachHubTokens.Typo.h2)
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                DhIconButton(icon: "ic_close", label: "session.sheet.close", action: onDismiss)
            }
            Text(repeatText.map { String(localized: "session.sheet.repeat \(day) \($0)") } ?? day)
                .dhText(TeachHubTokens.Typo.body)
                .foregroundStyle(colors.onSurfaceVariant)
            if session.needsNetwork {
                Text("session.needsNetwork")
                    .dhText(TeachHubTokens.Typo.body)
                    .foregroundStyle(colors.onSurface)
            } else {
                switch sheetAction(status: session.status, pending: session.pending) {
                case .attend: DhPrimaryButton(title: "today.attendance", action: onAttend)
                case .edit: DhPrimaryButton(title: "session.sheet.edit", action: onAttend)
                case .none: EmptyView()
                }
            }
            if hasHistory(session.status) {
                chevron("history.row", online ? String(localized: "history.rowHint") : String(localized: "history.offline"), online ? onHistory : nil)
            }
            let can = changeActions(session)
            let lockChange = session.readOnly || usingSaved
            if can.reschedule { chevron("session.sheet.reschedule", String(localized: "session.sheet.rescheduleHint"), lockChange ? nil : onReschedule) }
            if can.makeup { chevron("session.sheet.makeup", nil, lockChange ? nil : onMakeup) }
            if can.cancel { chevron("session.sheet.cancel", String(localized: "session.sheet.cancelHint"), lockChange ? nil : onCancel) }
            let hasChange = can.reschedule || can.makeup || can.cancel
            Text(verbatim: sessionSheetNote(readOnly: session.readOnly, usingSaved: usingSaved, hasChange: hasChange))
                .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.top, TeachHubTokens.Dimens.spacingControl)
        .padding(.bottom, TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: session.classId) { repeatText = await loadRepeat(session.classId) }
    }

    private func chevron(_ title: LocalizedStringKey, _ subtitle: String?, _ action: (() -> Void)?) -> some View {
        DhListRow(title: title, subtitle: subtitle, onTap: action) {
            DhChevron()
        }
    }
}
