import SwiftUI

/// [T06L] Danh sách lớp (Figma I01 đang mở, I02 trống, I03 đã lưu trữ), nội dung tab Lớp.
/// shortcut: chạm thẻ lớp đang mở mở form sửa T06c tạm tới khi có T06, thẻ đã lưu trữ mở sổ điểm chỉ xem; chưa có "Khôi phục" vì backend chưa có API bỏ lưu trữ;
/// chưa có banner hết Pro (I04) vì app chưa đọc gói. Làm khi có các màn và API đó.
struct ClassesView: View {
    let model: ClassesModel
    let onOpenClass: (String) -> Void
    let onOpenArchived: (ClassCard) -> Void
    let onCreate: () -> Void

    @State private var filter = 0
    @Environment(\.dhColors) private var colors

    var body: some View {
        if model.loading {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                ForEach(0..<3, id: \.self) { _ in DhSkeletonCard() }
                Spacer()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
            .accessibilityHidden(true)
        } else if model.failed {
            ScrollView {
                DhEmptyState(title: "today.loadFailed", actionTitle: "today.retry") { Task { await model.refresh() } }
            }
        } else if model.activeTotal == 0 && model.archivedTotal == 0 {
            ScrollView {
                DhEmptyState(
                    title: "classes.empty.title",
                    description: String(localized: "classes.empty.body"),
                    actionTitle: "classes.empty.action",
                    illustration: .notebook,
                    action: onCreate
                )
                .containerRelativeFrame(.vertical)
            }
            .refreshable { await model.refresh() }
        } else {
            list
        }
    }

    private var list: some View {
        let archived = filter == 1
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSegmented(
                    options: [
                        String(localized: "classes.filter.active \(model.activeTotal)"),
                        String(localized: "classes.filter.archived \(model.archivedTotal)"),
                    ],
                    selectedIndex: filter,
                    onSelect: { filter = $0 }
                )
                if archived {
                    Text("classes.archived.caption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                } else if model.active.isEmpty {
                    DhEmptyState(title: "classes.noActive.title", description: String(localized: "classes.noActive.body"), illustration: .notebook)
                }
                ForEach(archived ? model.archived : model.active) { c in
                    ClassCardView(card: c, archived: archived) { if archived { onOpenArchived(c) } else { onOpenClass(c.id) } }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .refreshable { await model.refresh() }
        .safeAreaInset(edge: .bottom) {
            if !archived {
                DhBottomActionBar { DhPrimaryButton(title: "classes.create", action: onCreate) }
            }
        }
    }
}

private struct ClassCardView: View {
    let card: ClassCard
    let archived: Bool
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhCard(style: archived ? .muted : .default, onTap: onTap) {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    Text(card.name).dhText(TeachHubTokens.Typo.h3)
                        .foregroundStyle(archived ? colors.onSurfaceVariant : colors.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if archived {
                        DhChip(text: String(localized: "classes.archived.tag"), style: .dashed)
                    } else {
                        DhChip(text: size, style: card.full ? .warning : .outline)
                    }
                }
                Text(info).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                if let schedule = card.schedule {
                    Text(schedule).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var size: String {
        if let cap = card.capacity { String(localized: "classes.size.of \(card.enrolled) \(cap)") } else { String(localized: "classes.size \(card.enrolled)") }
    }

    private var info: String {
        let mode = card.online ? String(localized: "classes.mode.online") : String(localized: "classes.mode.offline")
        return String(localized: "classes.info \(card.subject) \(card.grade) \(mode)")
    }
}
