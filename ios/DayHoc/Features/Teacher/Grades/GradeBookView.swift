import SwiftUI

extension GradeBookModel {
    convenience init(app: AppModel, classId: String) {
        self.init(source: GradesAPI(api: app.api), classId: classId, cache: app.attendance.store, owner: { await app.currentOwner() })
    }
}

extension View {
    /// Tải mỗi khi sổ điểm hiện lên (mở tab, quay lại từ form, mở lại app) và khi mạng vừa đổi.
    func loadsGradeBook(_ model: GradeBookModel, visible: Bool, online: Bool) -> some View { modifier(GradeBookLoad(model: model, visible: visible, online: online)) }
}

private struct GradeBookLoad: ViewModifier {
    let model: GradeBookModel
    let visible: Bool
    let online: Bool

    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .onAppear(perform: load)
            .onChange(of: [visible, online]) { load() }
            .onChange(of: scenePhase) { _, phase in if phase == .active { load() } }
    }

    private func load() { if visible { Task { await model.refresh() } } }
}

/// [T20] Nội dung sổ điểm (Figma G01–G04), đặt trong danh sách cuộn của màn chứa nó. `writable`: lớp còn tạo, sửa được đầu điểm.
/// shortcut: `onOpen` mở form sửa vì chưa có màn nhập điểm; PR T20b cho mở màn đó, kể cả khi lớp chỉ xem, lưu trữ (`nil` = dòng không chạm được).
struct GradeBook: View {
    let model: GradeBookModel
    let offline: Bool
    let writable: Bool
    let onOpen: ((GradeItemDTO) -> Void)?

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
                        DhListRow(title: "\(d.name)", subtitle: gradeItemSubtitle(d), onTap: onOpen.map { open in { open(d) } }) { if onOpen != nil { DhChevron() } }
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
    let className: String
    let onBack: () -> Void
    let onMessage: (String) -> Void

    @State private var model: GradeBookModel
    @State private var online: Bool

    init(app: AppModel, route: ArchivedGradesRoute, onBack: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.app = app
        className = route.className
        self.onBack = onBack
        self.onMessage = onMessage
        _model = State(initialValue: GradeBookModel(app: app, classId: route.classId))
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        ArchivedGradesView(model: model, className: className, online: online, onBack: onBack, onMessage: onMessage)
            .trackOnline(app.connectivity, $online)
    }
}

/// Sổ điểm của lớp đã lưu trữ (Figma G04): chỉ xem, không có tab.
private struct ArchivedGradesView: View {
    let model: GradeBookModel
    let className: String
    let online: Bool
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
                    GradeBook(model: model, offline: !online || model.offline, writable: false, onOpen: nil)
                }
            }
            .refreshable { await model.refresh() }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .loadsGradeBook(model, visible: true, online: online)
        .onChange(of: model.message) { _, m in
            if let m {
                onMessage(m)
                model.message = nil
            }
        }
    }
}
