import SwiftUI

/// Khối Điểm ở tab Con (P02, Figma H01) của `studentId`. Không có lớp nào thì ẩn.
struct GradesBlock: View {
    let state: FamilyGradesState
    let studentId: String
    let timeZone: TimeZone
    let onRetry: () -> Void
    let onOpen: (FamilyGradeClassDTO) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let mine = state.studentId == studentId
        let classes = mine ? state.classes.map(gradeClasses) : nil
        if classes?.isEmpty != true {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) {
                SectionLabel(key: "parent.grades.section")
                if let classes {
                    DhListGroup {
                        ForEach(classes, id: \.classId) { c in
                            let canOpen = !c.items.isEmpty
                            DhListRow(
                                title: "\(c.className)", subtitle: gradeClassSubtitle(c, today: dayString(.now, timeZone)), onTap: canOpen ? { onOpen(c) } : nil
                            ) { if canOpen { DhChevron() } }
                                .accessibilityElement(children: .combine)
                                .accessibilityIdentifier("parent.grades.class.\(c.classId)")
                        }
                    }
                } else if mine && state.failed {
                    DhCard {
                        Text("parent.grades.blockFailed").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        DhTextButton(title: "retry", action: onRetry).accessibilityIdentifier("parent.grades.retry")
                    }
                } else {
                    DhSkeletonRow().accessibilityHidden(true)
                }
            }
        }
    }
}

/// Đang xem bản tải lần trước. `offline` `false` = có mạng nhưng máy chủ chưa trả lời được.
struct SavedGradesBanner: View {
    let loadedAt: Date
    let offline: Bool
    let timeZone: TimeZone

    var body: some View {
        DhOfflineBanner(title: offline ? "parent.offline.title" : "saved.stale.title", description: "grades.savedAt \(savedAtText(loadedAt, timeZone))")
    }
}

/// P20 đang mở. `ref.itemId`: đầu điểm của tin "có điểm mới", cuộn tới và tô.
struct ChildGradesRoute: Identifiable, Hashable {
    let id = UUID()
    let studentId: String
    let studentName: String
    let ref: GradeRef
}

/// [P20] Điểm của một con ở một lớp (Figma H02–H04). Kho điểm dùng chung với tab Con.
/// `onRefused`: máy chủ không cho xem con này nữa. `onClassGone`: lớp không còn điểm nào.
struct ChildGradesView: View {
    let model: FamilyGradesModel
    let route: ChildGradesRoute
    let online: Bool
    let timeZone: TimeZone
    let onMessage: (String) -> Void
    let onBack: () -> Void
    let onRefused: () -> Void
    let onClassGone: () -> Void

    @State private var told = false
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        // Chưa phải con của màn này thì coi như đang tải.
        let s = model.state.studentId == route.studentId ? model.state : FamilyGradesState(studentId: route.studentId, loading: true)
        let data = s.classes?.first { $0.classId == route.ref.classId && !$0.items.isEmpty }
        let offline = !online || s.offline
        let opened = openedGrade(s, classId: route.ref.classId, itemId: route.ref.itemId)
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: String(localized: "parent.grades.title \(data?.className ?? route.ref.className)"),
                subtitle: route.studentName.isEmpty ? nil : route.studentName, onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() }
            )
            if let data {
                if offline || s.stale { SavedGradesBanner(loadedAt: s.loadedAt, offline: offline, timeZone: timeZone) }
                ClassGrades(data: data, itemId: route.ref.itemId)
                    .refreshable { await model.refresh()?.value }
            } else if s.failed || (s.offline || s.stale) && !s.loading {
                // Bản lưu chưa có lớp của tin thì như chưa có gì để xem.
                ScrollView {
                    DhEmptyState(
                        title: offline ? "parent.offline.title" : "parent.grades.loadFailed",
                        description: offline ? String(localized: "parent.grades.offlineNone") : nil,
                        actionTitle: "retry", illustration: .notebook
                    ) { model.refresh() }
                }
            } else {
                VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                    DhSkeletonCard()
                    ForEach(0..<3, id: \.self) { _ in DhSkeletonRow() }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
                .accessibilityHidden(true)
                Spacer(minLength: 0)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .onAppear(perform: load)
        .onChange(of: online) { load() }
        .onChange(of: scenePhase) { _, phase in if phase == .active { load() } }
        .onChange(of: s.gone, initial: true) { _, gone in if gone { onRefused() } }
        .onChange(of: opened, initial: true) { _, opened in
            if opened == .classGone { onClassGone() }
            if opened == .itemGone, !told {
                told = true
                onMessage(String(localized: "parent.grades.gone"))
            }
        }
    }

    private func load() { model.show(route.studentId) }
}

private struct ClassGrades: View {
    let data: FamilyGradeClassDTO
    let itemId: String?

    @State private var scrolled = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    DhCard {
                        DhTextWithChips {
                            if let label = oldClassLabel(data) { DhChip(text: label, style: .dashed) }
                        } text: {
                            Text("parent.grades.average").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                        }
                        Text(verbatim: data.average.map(formatAverage) ?? String(localized: "parent.grades.none"))
                            .dhText(data.average == nil ? TeachHubTokens.Typo.h3 : TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                            .accessibilityIdentifier("parent.grades.average")
                        if data.average != nil {
                            Text("parent.grades.averageNote").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                        }
                    }
                    SectionLabel(key: "parent.grades.list")
                    DhListGroup {
                        ForEach(data.items) { g in
                            let isNew = g.id == itemId
                            // Khung nhóm vẽ đè lên mép dòng: dòng tô lùi vào để thấy đủ viền.
                            GradeRow(grade: g, isNew: isNew).padding(isNew ? 2 : 0).id(g.id)
                        }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .task(id: data.items.contains { $0.id == itemId }) {
                guard !scrolled, let itemId, data.items.contains(where: { $0.id == itemId }) else { return }
                scrolled = true
                proxy.scrollTo(itemId)
            }
        }
    }
}

private struct GradeRow: View {
    let grade: FamilyGradeDTO
    let isNew: Bool

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // Chữ lớn: điểm xuống dưới tên, trên nhận xét.
        let stacked = typeSize >= .xxxLarge
        DhListRow(
            title: "\(grade.name)", subtitle: gradeSubtitle(grade), highlighted: isNew,
            below: AnyView(VStack(alignment: .leading, spacing: 0) {
                if stacked {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) { score }
                        .padding(.top, TeachHubTokens.Dimens.spacingInline)
                }
                if let comment = grade.comment, !comment.isBlank {
                    Text("parent.grades.comment \(comment)").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                }
            }),
            alignment: .top,
            leading: { EmptyView() },
            trailing: { if !stacked { VStack(alignment: .trailing, spacing: TeachHubTokens.Dimens.spacingInline) { score } } }
        )
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("parent.grades.item.\(grade.id)")
    }

    @ViewBuilder private var score: some View {
        if isNew { DhChip(text: String(localized: "parent.grades.new")) }
        if let score = grade.score {
            Text(verbatim: "\(formatDecimal(score))/\(formatDecimal(grade.scale))").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
        } else {
            Text("parent.grades.none").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
    }
}
