import SwiftUI

/// Phần phải của App Bar `Root` ở mọi tab giáo viên (Figma A01, A10, A18…): chip đồng bộ nét đứt + chuông có chấm
/// khi còn thông báo chưa đọc. Phản ánh lần tải gần nhất của Hôm nay; đổi tab không gọi thêm API.
struct TeacherAppBarActions: View {
    let model: TodayModel
    let onBell: () -> Void

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
            if typeSize.isAccessibilitySize {
                // Chip không co: chữ cỡ trợ năng đẩy cả màn tràn ngang, chỉ giữ biểu tượng và nhãn VoiceOver.
                Image(systemName: sync.icon).font(.system(size: 20)).foregroundStyle(colors.onSurface).accessibilityLabel(Text(verbatim: sync.text))
            } else {
                DhChip(text: sync.text, style: .dashed)
            }
            DhBellButton(unread: model.data?.unread ?? 0, label: "today.notifications", action: onBell)
        }
    }

    private var sync: (text: String, icon: String) {
        // Số buổi còn chờ đồng bộ đọc từ outbox (Figma A25): hiện cả khi mất mạng.
        let waiting = model.pendingSessions.subtracting(model.failedSessions).subtracting(model.awaitingUpgradeSessions).count
        if waiting > 0 { return (String(localized: "today.sync.pending \(waiting)"), "icloud.and.arrow.up") }
        if model.offline || model.nothingSaved { return (String(localized: "today.sync.offline"), "icloud.slash") }
        if model.syncing { return (String(localized: "today.sync.busy"), "arrow.triangle.2.circlepath") }
        if model.stale { return (String(localized: "saved.stale.title"), "exclamationmark.icloud") }
        return (String(localized: "today.sync.done"), "checkmark.icloud")
    }
}
