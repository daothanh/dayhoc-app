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
            if typeSize >= .xxxLarge {
                // Chip không co: chữ lớn đẩy cả màn tràn ngang, chỉ giữ biểu tượng (kèm số buổi chờ) và nhãn VoiceOver.
                HStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                    Image(systemName: sync.icon).font(.system(size: 20))
                    if let count = sync.count { Text(verbatim: "\(count)").dhText(TeachHubTokens.Typo.label) }
                }
                .foregroundStyle(colors.onSurface)
                .accessibilityElement(children: .ignore)
                .accessibilityAddTraits(.isImage)
                .accessibilityLabel(Text(verbatim: sync.text))
            } else {
                DhChip(text: sync.text, style: .dashed)
            }
            DhBellButton(unread: model.data?.unread ?? 0, label: "today.notifications", action: onBell)
        }
    }

    private var sync: (text: String, icon: String, count: Int?) {
        // Số buổi còn chờ đồng bộ đọc từ outbox (Figma A25): hiện cả khi mất mạng.
        let waiting = model.pendingSessions.subtracting(model.failedSessions).subtracting(model.awaitingUpgradeSessions).count
        if waiting > 0 { return (String(localized: "today.sync.pending \(waiting)"), "icloud.and.arrow.up", waiting) }
        if model.offline || model.nothingSaved { return (String(localized: "today.sync.offline"), "icloud.slash", nil) }
        if model.syncing { return (String(localized: "today.sync.busy"), "arrow.triangle.2.circlepath", nil) }
        if model.stale { return (String(localized: "saved.stale.title"), "exclamationmark.icloud", nil) }
        return (String(localized: "today.sync.done"), "checkmark.icloud", nil)
    }
}
