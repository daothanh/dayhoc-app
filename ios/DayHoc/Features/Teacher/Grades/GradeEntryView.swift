import SwiftUI

/// Bàn phím mở mà danh sách còn thấp hơn mức này thì ẩn thanh Lưu.
private let listMin: CGFloat = 200

/// Màn đẩy của một đầu điểm. `item` `nil` = form thêm; có `item` = bảng điểm, kèm form sửa khi `form` khác `nil`.
/// `form`, `entry` = nội dung đang dở khi app bị dừng.
struct GradeRoute: Identifiable, Hashable {
    let id = UUID()
    var item: GradeItemDTO?
    var form: KeptGradeItem?
    var entry: KeptGrades?

    init(item: GradeItemDTO?) { self.item = item }
    init(form: KeptGradeItem) { (item, self.form) = (form.base, form) }
    init(entry: KeptGrades) { (item, self.entry) = (entry.item, entry) }

    static func == (a: Self, b: Self) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// Giữ `GradeEntryModel` suốt đời của màn, và sở hữu form sửa đầu điểm mở từ đây.
struct GradeEntryHost: View {
    let app: AppModel
    let classId: String
    let className: String
    let archived: Bool
    /// Biết chắc lớp chưa có phụ huynh nào kết nối.
    let noParents: () -> Bool
    let onBack: () -> Void
    /// Đầu điểm đã bị xóa: `.deleted` ở form sửa, `nil` ở máy khác.
    let onGone: (GradeFormDone?) -> Void

    @State private var model: GradeEntryModel
    @State private var form: GradeItemRoute?
    @State private var plan = false
    @State private var online: Bool

    init(
        app: AppModel, classId: String, className: String, item: GradeItemDTO, route: GradeRoute, archived: Bool = false,
        noParents: @escaping () -> Bool = { false }, onBack: @escaping () -> Void, onGone: @escaping (GradeFormDone?) -> Void
    ) {
        (self.app, self.classId, self.className, self.archived) = (app, classId, className, archived)
        (self.noParents, self.onBack, self.onGone) = (noParents, onBack, onGone)
        let store = app.gradeEntryDrafts
        _model = State(initialValue: GradeEntryModel(
            source: GradesAPI(api: app.api), classId: classId, className: route.entry?.className ?? route.form?.className ?? className, item: item, kept: route.entry,
            cache: app.attendance.store, owner: { await app.currentOwner() }, timeZone: app.today.timeZone
        ) { await store.keep($0) })
        _form = State(initialValue: route.form.map { GradeItemRoute(kept: $0) })
        _online = State(initialValue: app.connectivity.isOnline)
    }

    var body: some View {
        GradeEntryView(
            model: model, online: online, archived: archived, noParents: noParents(), onBack: onBack, onEditItem: { form = GradeItemRoute(item: $0) },
            onOpenPlan: { plan = true }, onGone: { onGone(nil) }
        )
        .trackOnline(app.connectivity, $online)
        .refreshesWhenShown(online: online) { await model.refresh() }
        .navigationDestination(item: $form) { route in
            GradeItemHost(app: app, classId: classId, className: className, route: route, onClose: { form = nil }, onDone: { done, _ in
                guard done == .saved else { return onGone(done) }
                form = nil
                model.itemSaved()
            })
        }
        .navigationDestination(isPresented: $plan) {
            PlanHost(app: app, onBack: { plan = false }, onMessage: { app.toast = $0 })
        }
    }
}

private enum Leaving { case back, edit }

/// [T20b] Nhập điểm cả lớp (Figma G08–G21, G24, G25), kèm [T20c] khi có em lệch.
private struct GradeEntryView: View {
    let model: GradeEntryModel
    let online: Bool
    let archived: Bool
    let noParents: Bool
    let onBack: () -> Void
    let onEditItem: (GradeItemDTO) -> Void
    let onOpenPlan: () -> Void
    let onGone: () -> Void

    @State private var leaving: Leaving?

    private func leave(_ to: Leaving) {
        if model.s.saving { return }
        if model.s.unsaved { leaving = to } else { go(to) }
    }

    private func go(_ to: Leaving) {
        model.discard()
        if to == .back { onBack() } else { onEditItem(model.s.item) }
    }

    var body: some View {
        let s = model.s
        let prompt: DiscardPrompt = s.unsure ? .sent : .form
        Group {
            if s.resolving {
                GradeConflictView(model: model, online: online, noParents: noParents)
            } else {
                EntryTable(
                    model: model, online: online, archived: archived, noParents: noParents, onBack: { leave(.back) }, onEditItem: { leave(.edit) },
                    onOpenPlan: onOpenPlan
                )
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .discardChangesAlert(isPresented: Binding(get: { leaving != nil }, set: { if !$0 { leaving = nil } }), prompt: prompt) { [leaving] in
            if let leaving { go(leaving) }
        }
        .reportUnsaved(s.unsaved, saving: s.saving, prompt)
        .onChange(of: model.message) { _, m in if let m { AccessibilityNotification.Announcement(m).post() } }
        .overlay {
            if s.gone {
                DhDialog(onDismiss: gone, buttons: { DhPrimaryButton(title: "gradeForm.gone.back", identifier: "gradeForm.gone.back", action: gone) }) {
                    DialogTitle(text: "gradeForm.gone.title")
                    if s.dirty { DialogText(text: String(localized: "gradeEntry.goneBody")) }
                }
            }
        }
    }

    private func gone() {
        model.discard()
        onGone()
    }
}

private enum EntryField: Hashable { case score(String), comment(String) }

/// Ô đang có con trỏ, lỗi của ô đó và chỗ trống của bảng.
private struct Spot: Equatable {
    let field: EntryField?
    let error: GradeFieldError?
    let height: CGFloat
}

private struct EntryTable: View {
    @Bindable var model: GradeEntryModel
    let online: Bool
    let archived: Bool
    let noParents: Bool
    let onBack: () -> Void
    let onEditItem: () -> Void
    let onOpenPlan: () -> Void

    private static let top = "top"

    /// Em đang mở nhận xét, mỗi lúc một em.
    @State private var open: String?
    /// Em sẽ nhận con trỏ: "Tiếp", hoặc ô sai đầu tiên khi bấm Lưu. Dòng nằm ngoài màn chưa được dựng nên tự nhận lúc hiện ra.
    @State private var target: String?
    @State private var height: CGFloat = 0
    @State private var barHeight: CGFloat = 0
    @FocusState private var focus: EntryField?
    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.tenantTimeZone) private var timeZone

    var body: some View {
        let s = model.s
        let active = s.rows.filter { !$0.left }
        // Cỡ trợ năng: bàn phím mở thì nhường hết chỗ để tên em và ô đang gõ cùng thấy; bấm Xong là hiện lại.
        let compact = focus != nil && typeSize.isAccessibilitySize
        let showBar = !active.isEmpty && !archived && !compact && !(focus != nil && height - barHeight < listMin)
        let error = active.first { focus == .score($0.id) }?.error(s.scale)
        VStack(spacing: 0) {
            if !compact || typeSize < .accessibility3 {
                let subtitle = String(localized: "gradeEntry.subtitle \(model.className) \(gradeDay(s.item.date)) \(formatDecimal(s.item.weight))")
                DhAppBar(
                    verbatimTitle: s.item.name, subtitle: compact ? nil : subtitle, onBack: onBack, leading: { EmptyView() },
                    trailing: { if !archived, s.cells != nil { editButton(s) } }
                )
            }
            ScrollViewReader { proxy in
                VStack(spacing: 0) {
                    VStack(spacing: 0) {
                        list(s, active)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            // Lúc không có app bar, dòng cuộn qua không lộ dưới thanh trạng thái.
                            .clipped()
                            // Trên thanh Lưu, không che nút.
                            .overlay(alignment: .bottom) { DhToast(text: $model.message, bottomInset: TeachHubTokens.Dimens.spacingControl) }
                        if showBar {
                            VStack(spacing: 0) {
                                SaveNotice(s: s)
                                SaveBar(s: s, online: online, noParents: noParents, keyboard: focus != nil) { save(proxy) }
                            }
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { barHeight = $0 }
                        }
                    }
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
                    if let focus { keyboardBar(focus, active, proxy) }
                }
                // Chỗ trống và chiều cao dòng đổi sau khi có con trỏ: cuộn lại khi đã yên.
                .task(id: Spot(field: compact ? focus : nil, error: error, height: height)) {
                    guard compact, case let .score(id) = focus else { return }
                    try? await Task.sleep(for: .milliseconds(150))
                    // Có dòng lỗi thì dòng cao: căn giữa sẽ đẩy tên xuống dưới đầu cột dính.
                    if !Task.isCancelled { withAnimation { proxy.scrollTo(id, anchor: error == nil ? .center : .bottom) } }
                }
                .onChange(of: s.scaleFrom) { _, from in if from != nil { withAnimation { proxy.scrollTo(Self.top, anchor: .top) } } }
            }
        }
        // Cỡ trợ năng: nhận xét của chính em đó cũng gập, không thì tên và ô điểm không cùng vừa chỗ trống.
        .onChange(of: focus) { _, now in if case let .score(id) = now, open != id || typeSize.isAccessibilitySize { open = nil } }
    }

    @ViewBuilder private func editButton(_ s: GradeEntryState) -> some View {
        let enabled = online && !s.saving && !s.locked && !s.closed && !s.fromCache
        if typeSize >= .accessibility1 {
            DhIconButton(icon: "ic_pencil", label: "gradeForm.editTitle", action: onEditItem, enabled: enabled).accessibilityIdentifier("gradeEntry.edit")
        } else {
            DhTextButton(title: "gradeForm.editTitle", action: onEditItem)
                .multilineTextAlignment(.center)
                // Chữ lớn thì nút hẹp lại để nhãn xuống dòng, nhường chỗ cho tên.
                .frame(maxWidth: typeSize >= .xxxLarge ? 104 : nil)
                .fixedSize(horizontal: typeSize < .xxxLarge, vertical: true)
                .disabled(!enabled)
                .opacity(enabled ? 1 : 0.38)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
                .accessibilityIdentifier("gradeEntry.edit")
        }
    }

    // MARK: Con trỏ

    private func save(_ proxy: ScrollViewProxy) {
        focus = nil
        Task { if let bad = await model.save() { move(to: bad, proxy) } }
    }

    /// Đưa dòng vào giữa: không nằm dưới đầu cột dính, không sau thanh Lưu.
    private func move(to id: String, _ proxy: ScrollViewProxy) {
        target = id
        withAnimation { proxy.scrollTo(id, anchor: .center) }
    }

    /// Bàn phím số của iOS không có phím Tiếp.
    private func keyboardBar(_ field: EntryField, _ active: [GradeCell], _ proxy: ScrollViewProxy) -> some View {
        HStack {
            DhTextButton(title: "gradeEntry.done") { focus = nil }.accessibilityIdentifier("gradeEntry.done")
            Spacer()
            if case let .score(id) = field {
                let next = active.drop { $0.id != id }.dropFirst().first(where: \.row.editable)?.id
                if let next { DhTextButton(title: "gradeEntry.next") { move(to: next, proxy) }.accessibilityIdentifier("gradeEntry.next") }
            }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .background(colors.surfaceContainerLow)
    }

    // MARK: Danh sách

    @ViewBuilder private func list(_ s: GradeEntryState, _ active: [GradeCell]) -> some View {
        if s.cells == nil, s.failed {
            ScrollView {
                DhEmptyState(
                    title: s.offline ? "today.offline.title" : "gradeEntry.loadFailed",
                    description: String(localized: s.offline ? "gradeEntry.offlineNone" : "gradeEntry.loadFailedBody"), actionTitle: "retry", illustration: .error
                ) { Task { await model.refresh() } }
            }
        } else if s.cells == nil {
            VStack(spacing: TeachHubTokens.Dimens.spacingPage) { ForEach(0..<6, id: \.self) { _ in DhSkeletonRow() } }
                .padding(TeachHubTokens.Dimens.spacingPage)
                .frame(maxHeight: .infinity, alignment: .top)
                .accessibilityHidden(true)
        } else {
            ScrollView {
                LazyVStack(spacing: 0, pinnedViews: .sectionHeaders) {
                    topBanners(s).id(Self.top)
                    if s.rows.isEmpty {
                        DhEmptyState(
                            title: "gradeEntry.emptyTitle", description: archived ? nil : String(localized: "gradeEntry.emptyBody"), illustration: .notebook
                        )
                    } else {
                        Section {
                            ForEach(active) { row($0, s) }
                        } header: {
                            columnHeads(s, active)
                        }
                        let left = s.rows.filter(\.left)
                        if !left.isEmpty {
                            VStack(alignment: .leading, spacing: 0) {
                                SectionLabel(key: "gradeEntry.leftTitle")
                                Text("gradeEntry.leftBody").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                            .padding(.top, TeachHubTokens.Dimens.spacingPage)
                            .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                            ForEach(left) { row($0, s) }
                        }
                    }
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .refreshable { await model.refresh() }
        }
    }

    private func row(_ c: GradeCell, _ s: GradeEntryState) -> some View {
        EntryRow(
            c: c, scale: s.scale, input: c.row.editable && !s.fromCache, enabled: !s.saving && !s.closed, expanded: open == c.id, focus: $focus,
            onToggle: { open = open == c.id ? nil : c.id }, onScore: { model.score(c.id, $0) }, onComment: { model.comment(c.id, $0) }
        )
        .onAppear { take(c.id) }
        .onChange(of: target) { take(c.id) }
        .id(c.id)
    }

    private func take(_ id: String) {
        guard target == id else { return }
        target = nil
        // Dòng vừa được dựng thì ô chưa nhận con trỏ ngay, SwiftUI bỏ qua lần gán quá sớm.
        Task {
            for _ in 0..<20 where focus != .score(id) {
                focus = .score(id)
                try? await Task.sleep(for: .milliseconds(50))
            }
        }
    }

    private func columnHeads(_ s: GradeEntryState, _ active: [GradeCell]) -> some View {
        let done = active.count { !$0.scoreText.isEmpty }
        let scale = formatDecimal(s.scale)
        return HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            Text(archived ? "gradeEntry.progressArchived \(done) \(active.count)" : "gradeEntry.progress \(done) \(active.count)")
                .frame(maxWidth: .infinity, alignment: .leading)
            Text(typeSize >= .accessibility1 ? "gradeEntry.scaleShort \(scale)" : "gradeEntry.scale \(scale)")
                .accessibilityLabel(Text("gradeEntry.scaleSpoken \(scale)"))
                .accessibilityIdentifier("gradeEntry.scale")
        }
        .dhText(TeachHubTokens.Typo.label)
        .foregroundStyle(colors.onSurfaceVariant)
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
        .background(colors.scaffoldBackground)
    }

    /// Banner đầu danh sách: bản lưu, lớp chỉ xem, lưu trữ, thang vừa đổi.
    private func topBanners(_ s: GradeEntryState) -> some View {
        VStack(spacing: 0) {
            if s.fromCache {
                DhOfflineBanner(
                    title: !online || s.offline ? "today.offline.title" : "saved.stale.title", description: "grades.savedAt \(savedAtText(s.loadedAt, timeZone))"
                )
            }
            Group {
                if archived {
                    DhInfoBanner(title: "grades.archived.title", description: String(localized: "grades.archived.body")).accessibilityElement(children: .combine)
                } else if s.locked {
                    DhInfoBanner(
                        title: "classReadOnly.title", description: String(localized: "classReadOnly.body"), actionTitle: "plan.open", onAction: onOpenPlan,
                        warning: true, actionDescription: String(localized: "plan.openDescription")
                    )
                }
                if let from = s.scaleFrom {
                    let title = String(localized: "gradeEntry.scaleTitle \(formatDecimal(from)) \(formatDecimal(s.scale))")
                    let bad = s.rows.contains { $0.error(s.scale) != nil }
                    let body = notSavedText(s) + " " + String(localized: bad ? "gradeEntry.scaleReviewErrors" : "gradeEntry.scaleReview")
                    DhInfoBanner(title: "\(title)", description: body, warning: true).announced("\(title). \(body)")
                }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.top, TeachHubTokens.Dimens.spacingContent)
            .padding(.bottom, TeachHubTokens.Dimens.spacingInline)
        }
    }
}

/// "Chưa lưu em nào." hoặc, khi lần gửi trước đã được nhận, số em của lần đó.
func notSavedText(_ s: GradeEntryState) -> String {
    s.savedBefore > 0 ? String(localized: "gradeEntry.savedBefore \(s.savedBefore)") : String(localized: "gradeEntry.noneSaved")
}

/// "Phạm Dũng vừa rời lớp", hoặc "3 em vừa rời lớp".
func leftText(_ names: [String]) -> String {
    names.count == 1 ? String(localized: "gradeEntry.leftOne \(names[0])") : String(localized: "gradeEntry.leftMany \(names.count)")
}

// MARK: - Một em

private struct EntryRow: View {
    let c: GradeCell
    let scale: Double
    /// Có ô nhập; không thì chỉ hiện chữ.
    let input: Bool
    let enabled: Bool
    let expanded: Bool
    let focus: FocusState<EntryField?>.Binding
    let onToggle: () -> Void
    let onScore: (String) -> Void
    let onComment: (String) -> Void

    @ScaledMetric(relativeTo: .body) private var fieldWidth: CGFloat = 76
    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    /// Đang gõ điểm ở cỡ trợ năng: dòng chỉ còn tên, lỗi và ô nhập.
    private var compact: Bool { typeSize.isAccessibilitySize && focus.wrappedValue == .score(c.id) }

    private var problem: String? {
        switch c.error(scale) {
        case nil: nil
        case .decimals: String(localized: "gradeForm.error.decimals")
        default: String(localized: "gradeEntry.errorRange \(formatDecimal(scale))")
        }
    }

    var body: some View {
        let stacked = typeSize >= .xxxLarge
        let comment = cleanNote(c.commentText)
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl))
            : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingContent))
        DhExpandableRow(expanded: expanded) {
            layout {
                StudentButton(c: c, comment: comment, problem: problem, input: input, expanded: expanded, compact: compact, onTap: input || comment != nil ? onToggle : nil)
                score
            }
        } expandedContent: {
            if input {
                commentField
            } else if let comment {
                Text(verbatim: comment).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        // Lề 16 của thiết kế: 8 ở đây, 8 của hàng.
        .padding(.horizontal, TeachHubTokens.Dimens.spacingControl)
        .background(expanded ? colors.surfaceContainerLow : colors.surface)
    }

    @ViewBuilder private var score: some View {
        let spoken = String(localized: "gradeEntry.scoreSpoken \(c.row.fullName) \(formatDecimal(scale))")
        if input {
            let label = c.scoreDirty ? spoken + ", " + String(localized: "gradeEntry.notSavedYet") : spoken
            CleanedInput(
                label: "\(label)", value: c.scoreText, error: problem, identifier: "gradeEntry.score.\(c.id)", prompt: "gradeEntry.noScore", clean: decimalInput,
                onChange: onScore
            )
            .keyboardType(.decimalPad)
            .focused(focus, equals: .score(c.id))
            .frame(width: min(max(fieldWidth, 76), 76 * 1.85))
            .disabled(!enabled)
        } else {
            Text(verbatim: c.scoreText.isEmpty ? String(localized: "gradeEntry.noScore") : c.scoreText)
                .dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                .accessibilityLabel(spoken + ", " + (c.scoreText.isEmpty ? String(localized: "gradeEntry.noAverage") : c.scoreText))
        }
    }

    private var commentField: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            Text("gradeEntry.comment").dhText(TeachHubTokens.Typo.label).foregroundStyle(colors.onSurface).accessibilityHidden(true)
            let spoken = String(localized: "gradeEntry.commentSpoken \(c.row.fullName)")
            CleanedInput(
                label: "\(spoken)", value: c.commentText, error: nil, identifier: "gradeEntry.comment.\(c.id)", maxLines: 4, clean: commentInput, rewrites: { $0.utf16.count > gradeCommentMax }, onChange: onComment
            )
            .textInputAutocapitalization(.sentences)
            .focused(focus, equals: .comment(c.id))
            .disabled(!enabled)
            HStack(alignment: .top, spacing: TeachHubTokens.Dimens.spacingControl) {
                Text("gradeEntry.commentNote").frame(maxWidth: .infinity, alignment: .leading)
                Text("attendance.note.count \(c.commentText.utf16.count) \(gradeCommentMax)")
            }
            .dhText(TeachHubTokens.Typo.caption)
            .foregroundStyle(colors.onSurfaceVariant)
        }
    }
}

/// Phần trái của dòng: tên và phụ đề; chạm để mở nhận xét.
private struct StudentButton: View {
    let c: GradeCell
    let comment: String?
    let problem: String?
    let input: Bool
    let expanded: Bool
    let compact: Bool
    let onTap: (() -> Void)?

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    private var paused: Bool { c.row.status == "paused" }
    private var average: String? { c.left ? nil : averageText(c.row.average) }

    private var spoken: String {
        let add = String(localized: "gradeEntry.addComment")
        return [
            c.row.fullName, paused ? String(localized: "studentProfile.statusPaused").lowercased() : nil, average.map { $0.prefix(1).lowercased() + $0.dropFirst() },
            comment.map { String(localized: "gradeEntry.commentValue \($0)") } ?? (input ? add.lowercased() : nil),
        ].compactMap(\.self).joined(separator: ", ")
    }

    var body: some View {
        if let onTap {
            Button(action: onTap) { content }
                .buttonStyle(.plain)
                .accessibilityLabel(spoken)
                .accessibilityIdentifier("gradeEntry.student.\(c.id)")
        } else {
            content.accessibilityElement(children: .ignore).accessibilityLabel(spoken).accessibilityIdentifier("gradeEntry.student.\(c.id)")
        }
    }

    private var content: some View {
        let stacked = typeSize >= .xxxLarge
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline)) : AnyLayout(HStackLayout(spacing: TeachHubTokens.Dimens.spacingControl))
        return VStack(alignment: .leading, spacing: paused ? TeachHubTokens.Dimens.spacingInline : 0) {
            Text(verbatim: c.row.fullName).dhText(TeachHubTokens.Typo.body).foregroundStyle(c.left ? colors.onSurfaceVariant : colors.onSurface).lineLimit(stacked ? nil : 2)
            layout {
                if paused, !compact { DhChip(text: String(localized: "studentProfile.statusPaused"), style: .dashed) }
                if let detail {
                    detail
                        .dhText(TeachHubTokens.Typo.caption)
                        .foregroundStyle(problem != nil ? colors.error : colors.onSurfaceVariant)
                        // Chữ lớn: đủ chỗ cho cả nhãn "Thêm nhận xét"; nhận xét dài vẫn gọn vì mở ra đọc được.
                        .lineLimit(stacked ? 3 : 1)
                }
            }
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .contentShape(Rectangle())
    }

    private var detail: Text? {
        if let problem { return Text(verbatim: problem) }
        if compact { return nil }
        if expanded { return average.map { Text(verbatim: $0) } }
        if let comment {
            return Text(verbatim: [average, comment.replacing("\n", with: " ")].compactMap(\.self).joined(separator: " · "))
        }
        guard let average else { return nil }
        return input ? Text(verbatim: average + " · ") + Text("gradeEntry.addComment").underline() : Text(verbatim: average)
    }
}

// MARK: - Thanh Lưu

/// Kết quả lần lưu gần nhất, ngay trên thanh Lưu (Figma G12, G13, G15).
private struct SaveNotice: View {
    let s: GradeEntryState

    @Environment(\.dhColors) private var colors

    private var text: (title: String, body: String)? {
        if s.saving { return nil }
        if s.unsure { return (String(localized: "gradeForm.unsure.title"), String(localized: "gradeEntry.unsureBody")) }
        if let problem = s.problem {
            let kept = s.savedBefore > 0 ? notSavedText(s) : String(localized: "gradeEntry.kept")
            let body = switch problem {
            case .network: kept + " " + String(localized: "gradeEntry.checkNetwork")
            case .later: kept + " " + String(localized: "gradeForm.notDeleted.later")
            case .tooBig: kept + " " + String(localized: "gradeEntry.tooBig")
            case .readOnly: String(localized: "gradeForm.readOnly")
            case .archived: String(localized: "gradeForm.archived")
            }
            return (String(localized: "gradeForm.notSaved.title"), body)
        }
        guard s.onlyLeavers else { return nil }
        let (rest, one, names) = (s.rows.count(where: \.dirty), s.left.count == 1, s.left.joined(separator: ", "))
        let dropped = if s.savedBefore > 0 {
            one ? String(localized: "gradeEntry.leftLostPartly") : String(localized: "gradeEntry.leftLostPartlyMany \(names)")
        } else {
            one ? String(localized: "gradeEntry.leftDropped") : String(localized: "gradeEntry.leftDroppedMany \(names)")
        }
        return (String(localized: "gradeEntry.leftUnsaved \(leftText(s.left))"), rest > 0 ? dropped + " " + String(localized: "gradeEntry.leftSaveRest \(rest)") : dropped)
    }

    var body: some View {
        if let text {
            DhInfoBanner(title: "\(text.title)", description: text.body, warning: true)
                .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
                .padding(.top, TeachHubTokens.Dimens.spacingControl)
                .padding(.bottom, TeachHubTokens.Dimens.spacingContent)
                .announced("\(text.title). \(text.body)")
                // Chữ đổi thì đọc lại.
                .id(text.title + text.body)
        }
    }
}

private extension GradeEntryState {
    /// Lần lưu bị trả lại chỉ vì có em vừa rời lớp.
    var onlyLeavers: Bool { !left.isEmpty && conflicts.isEmpty }
}

private struct SaveBar: View {
    let s: GradeEntryState
    let online: Bool
    let noParents: Bool
    let keyboard: Bool
    let onSave: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    private var note: String? {
        // Bàn phím mở thì bỏ chú thích, nhường chỗ cho danh sách.
        if s.saving || keyboard { return nil }
        if s.fromCache { return String(localized: "gradeEntry.offlineView") }
        if s.locked { return String(localized: "gradeEntry.locked") }
        if !online { return String(localized: s.unsaved ? "gradeEntry.offlineEdit" : "settings.offlineBody") }
        if s.unsure || s.problem != nil || s.onlyLeavers { return nil }
        if s.scaleFrom != nil { return String(localized: "gradeEntry.scaleNote \(formatDecimal(s.scale))") }
        return unsavedNote(s.rows, noParents: noParents, short: typeSize >= .xxxLarge)
    }

    var body: some View {
        GradeSaveBar(
            note: note,
            title: s.unsure || s.problem == .network || s.problem == .later ? "retry" : willNotify(s.rows) && !s.closed ? "gradeEntry.saveNotify" : "gradeEntry.save",
            enabled: s.canSave && online, saving: s.saving, onSave: onSave
        )
    }
}

struct GradeSaveBar: View {
    let note: String?
    let title: LocalizedStringKey
    let enabled: Bool
    let saving: Bool
    let onSave: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhBottomActionBar {
            if let note {
                Text(verbatim: note).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    .multilineTextAlignment(.center)
                    .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
            }
            DhPrimaryButton(title: title, loadingTitle: "onboarding.saving", isLoading: saving, identifier: "gradeEntry.save", action: onSave).disabled(!enabled)
        }
    }
}
