import SwiftUI

extension GradeBookModel {
    convenience init(app: AppModel, classId: String) {
        self.init(source: GradesAPI(api: app.api), classId: classId, cache: app.attendance.store, owner: { await app.currentOwner() })
    }
}

extension View {
    /// Tải mỗi khi màn hiện lên (mở tab, quay lại từ màn con, mở lại app) và khi mạng vừa đổi.
    func refreshesWhenShown(visible: Bool = true, online: Bool, _ refresh: @escaping () async -> Void) -> some View {
        modifier(RefreshWhenShown(visible: visible, online: online, refresh: refresh))
    }
}

private struct RefreshWhenShown: ViewModifier {
    let visible: Bool
    let online: Bool
    let refresh: () async -> Void

    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .onAppear(perform: load)
            .onChange(of: [visible, online]) { load() }
            .onChange(of: scenePhase) { _, phase in if phase == .active { load() } }
    }

    private func load() { if visible { Task { await refresh() } } }
}

/// [T20] Nội dung sổ điểm (Figma G01–G04), đặt trong danh sách cuộn của màn chứa nó. `writable`: lớp còn tạo, sửa được đầu điểm.
/// `onOpen`: mở bảng điểm [T20b] của đầu điểm, kể cả khi lớp chỉ xem hay mất mạng.
struct GradeBook: View {
    let model: GradeBookModel
    let offline: Bool
    let writable: Bool
    let onOpen: (GradeItemDTO) -> Void

    @Environment(\.tenantTimeZone) private var timeZone

    var body: some View {
        if let items = model.items {
            if offline || model.stale {
                DhOfflineBanner(title: offline ? "today.offline.title" : "saved.stale.title", description: "grades.savedAt \(savedAtText(model.loadedAt, timeZone))")
            }
            if items.isEmpty {
                DhEmptyState(
                    title: writable ? "grades.empty.title" : "grades.empty.viewOnly",
                    description: writable ? String(localized: "grades.empty.body") : nil, illustration: .notebook
                )
            } else {
                DhListGroup {
                    ForEach(items) { d in
                        DhListRow(title: "\(d.name)", subtitle: gradeItemSubtitle(d), onTap: { onOpen(d) }) { DhChevron() }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("grades.item.\(d.id)")
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        } else if model.failed {
            DhEmptyState(
                title: offline ? "today.offline.title" : "grades.loadFailed", description: offline ? String(localized: "grades.offlineNone") : nil,
                actionTitle: "retry", illustration: .notebook
            ) { Task { await model.refresh() } }
        } else {
            VStack(spacing: TeachHubTokens.Dimens.spacingPage) { ForEach(0..<4, id: \.self) { _ in DhSkeletonRow() } }
                .padding(TeachHubTokens.Dimens.spacingPage)
                .accessibilityHidden(true)
        }
    }
}

/// Màn đẩy sổ điểm của lớp đã lưu trữ đang mở.
struct ArchivedGradesRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
    let className: String
}

struct ArchivedGradesHost: View {
    let app: AppModel
    let route: ArchivedGradesRoute
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var model: GradeBookModel
    @State private var entry: GradeRoute?
    @State private var online: Bool

    init(app: AppModel, route: ArchivedGradesRoute, onBack: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        self.route = route
        self.onBack = onBack
        self.onMessage = onMessage
        _model = State(initialValue: GradeBookModel(app: app, classId: route.classId))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        ArchivedGradesView(model: model, className: route.className, online: online, onOpen: { entry = GradeRoute(item: $0) }, onBack: onBack, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
            .navigationDestination(item: $entry) { opened in
                if let item = opened.item {
                    GradeEntryHost(
                        app: app, classId: route.classId, className: route.className, item: item, route: opened, archived: true,
                        onBack: { entry = nil }, onGone: { _ in entry = nil }
                    )
                }
            }
    }
}

/// Sổ điểm của lớp đã lưu trữ (Figma G04): chỉ xem, không có tab.
private struct ArchivedGradesView: View {
    let model: GradeBookModel
    let className: String
    let online: Bool
    let onOpen: (GradeItemDTO) -> Void
    let onBack: () -> Void
    let onMessage: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(verbatimTitle: className, onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    DhInfoBanner(title: "grades.archived.title", description: String(localized: "grades.archived.body"))
                        .accessibilityElement(children: .combine)
                        .padding(TeachHubTokens.Dimens.spacingPage)
                    SectionLabel(key: "grades.section").padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                    GradeBook(model: model, offline: !online || model.offline, writable: false, onOpen: onOpen)
                }
            }
            .refreshable { await model.refresh() }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .refreshesWhenShown(online: online) { await model.refresh() }
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
    }
}
