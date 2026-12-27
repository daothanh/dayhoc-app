import SwiftUI

/// [T03b] Thông báo (Figma A33 danh sách, A34 trống). Màn đẩy, không có bottom nav.
struct NotificationsView: View {
    let model: NotificationsModel
    let onClose: () -> Void
    /// Chạm dòng, hoặc push vừa chạm có màn đích.
    var onOpen: (NotificationItem) -> Void = { _ in }
    let onError: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                title: "notifications.title",
                onBack: onClose,
                leading: { EmptyView() },
                trailing: { NotificationsReadAllButton(model: model) }
            )
            NotificationsList(model: model, onOpen: onOpen, onError: onError)
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .onChange(of: model.open) { _, item in
            guard let item else { return }
            model.opened()
            onOpen(item)
        }
        .task { await model.refresh() }
    }
}

/// "Đọc hết" trên App Bar, chỉ hiện khi còn tin chưa đọc (kể cả tin loại lạ bị ẩn).
struct NotificationsReadAllButton: View {
    let model: NotificationsModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.hasUnread {
            Button { Task { await model.markAllRead() } } label: {
                Text("notifications.readAll")
                    .dhText(TeachHubTokens.Typo.buttonSmall)
                    .foregroundStyle(colors.secondary)
                    .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("notifications.readAll")
        }
    }
}

/// Thân màn Thông báo (skeleton, lỗi, danh sách kéo để làm mới, trống A34) không kèm App Bar: màn đẩy của giáo viên
/// và tab Thông báo của phụ huynh. Nơi gọi tự gọi `refresh()`.
struct NotificationsList: View {
    let model: NotificationsModel
    var emptyBody: LocalizedStringResource = "notifications.empty.body"
    /// Chạm dòng (sau khi đánh dấu đã đọc): mở màn đích theo loại, ví dụ hóa đơn của phụ huynh.
    var onOpen: (NotificationItem) -> Void = { _ in }
    let onError: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Group {
            if model.loading {
                skeleton
            } else if model.failed {
                ScrollView {
                    DhEmptyState(title: "notifications.loadFailed", description: nil, actionTitle: "today.retry") {
                        Task { await model.refresh() }
                    }
                }
            } else {
                content
            }
        }
        .onChange(of: model.errorCount) { onError() }
    }

    @ViewBuilder
    private var content: some View {
        if model.items.isEmpty {
            ScrollView {
                DhEmptyState(
                    title: "notifications.empty.title",
                    description: String(localized: emptyBody),
                    illustration: .bell
                )
                .containerRelativeFrame(.vertical)
            }
            .refreshable { await model.refresh() }
            .accessibilityIdentifier("notifications.empty")
        } else {
            list
        }
    }

    private var list: some View {
        let days = groupByDay(model.items, now: .now, timeZone: model.timeZone)
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                ForEach(days, id: \.label) { day in
                    Text(headerText(day.label).uppercased())
                        .dhText(TeachHubTokens.Typo.section)
                        .foregroundStyle(colors.onSurfaceVariant)
                    ForEach(day.items) { item in
                        NotificationRow(item: item) {
                            // shortcut: màn đích mới có hóa đơn của phụ huynh, lần báo chuyển khoản của giáo viên (`onOpen`); kỳ học phí, buổi học làm khi có màn.
                            Task { await model.markRead(item.id) }
                            onOpen(item)
                        }
                        .task { await model.loadMoreIfLast(item.id) }
                    }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
    }

    private func headerText(_ label: NotificationDayLabel) -> String {
        switch label {
        case .today: String(localized: "notifications.day.today")
        case .yesterday: String(localized: "notifications.day.yesterday")
        case .date(let text): text
        }
    }

    private var skeleton: some View {
        VStack(spacing: 0) {
            ForEach(0..<6, id: \.self) { _ in DhSkeletonRow().padding(.vertical, TeachHubTokens.Dimens.spacingControl) }
            Spacer()
        }
        .padding(TeachHubTokens.Dimens.spacingPage)
        .accessibilityHidden(true)
    }
}

/// C08 List Row biến thể thông báo: chưa đọc nền primary-subtle + viền primary 2 bo 12; đã đọc nền surface + gạch chân.
private struct NotificationRow: View {
    let item: NotificationItem
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhAvatar(name: item.avatarName, size: 36)
                VStack(alignment: .leading, spacing: 0) {
                    Text(item.title).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface).lineLimit(1)
                    Text(item.subtitle).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image("ic_arrow_right").renderingMode(.template).resizable().frame(width: 20, height: 20)
                    .foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(TeachHubTokens.Dimens.spacingControl)
            .frame(minHeight: 56)
            .background(item.read ? colors.surface : colors.primaryContainer)
            .overlay {
                if !item.read {
                    RoundedRectangle(cornerRadius: 12).stroke(colors.primary, lineWidth: 2)
                }
            }
            .overlay(alignment: .bottom) {
                if item.read { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
            }
            .clipShape(RoundedRectangle(cornerRadius: item.read ? 0 : 12))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("notifications.row")
    }
}
