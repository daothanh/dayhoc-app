import SwiftUI

/// [T20c] Chọn điểm, nhận xét đúng cho từng em vừa được sửa ở máy khác (Figma G14, G23, G26).
struct GradeConflictView: View {
    let model: GradeEntryModel
    let online: Bool
    let noParents: Bool

    @Environment(\.dhColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let s = model.s
        let cells = Dictionary(s.rows.map { ($0.id, $0) }) { $1 }
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: String(localized: "gradeConflict.title"), subtitle: s.item.name, onBack: model.leaveConflicts, leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            ScrollView {
                LazyVStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                    Text(verbatim: notSavedText(s) + " " + String(localized: "gradeConflict.body")).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                    if !s.left.isEmpty { leavers(s) }
                    ForEach(s.conflicts, id: \.studentId) { c in
                        if let cell = cells[c.studentId], !liveParts(cell, c).isEmpty { card(cell, c) }
                    }
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            let after = resolved(s.rows, s.conflicts)
            GradeSaveBar(
                note: note(s, after), title: s.nothingToSend ? "gradeEntry.done" : willNotify(after) ? "gradeEntry.saveNotify" : "gradeEntry.save",
                enabled: s.canSave && (online || s.nothingToSend), saving: s.saving, onSave: { Task { await model.save() } }
            )
        }
    }

    private func note(_ s: GradeEntryState, _ after: [GradeCell]) -> String? {
        if s.open > 0 { return String(localized: "gradeConflict.open \(s.open)") }
        if s.nothingToSend { return nil }
        if !online { return String(localized: "gradeEntry.offlineEdit") }
        return unsavedNote(after, noParents: noParents, short: typeSize >= .xxxLarge)
    }

    private func leavers(_ s: GradeEntryState) -> some View {
        let (partly, names) = (s.savedBefore > 0, s.left.joined(separator: ", "))
        let body = if s.left.count == 1 {
            String(localized: partly ? "gradeEntry.leftLostPartly" : "gradeEntry.leftLost")
        } else {
            partly ? String(localized: "gradeEntry.leftLostPartlyMany \(names)") : String(localized: "gradeEntry.leftLostMany \(names)")
        }
        return DhInfoBanner(title: "\(leftText(s.left))", description: body, warning: true).announced("\(leftText(s.left)). \(body)")
    }

    private func card(_ cell: GradeCell, _ c: GradeConflict) -> some View {
        DhCard {
            Text(verbatim: cell.row.fullName).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            ForEach(Array(liveParts(cell, c).enumerated()), id: \.element) { i, part in
                if i > 0 { Rectangle().fill(colors.outlineVariant).frame(height: 1) }
                let score = part == .score
                // Giá trị gốc lúc này là giá trị máy khác vừa lưu.
                let theirs = score ? cell.score?.base.map(formatDecimal) : cleanNote(cell.comment?.base)
                let mine = score ? (cell.scoreText.isEmpty ? nil : cell.scoreText) : cleanNote(cell.commentText)
                VStack(spacing: 0) {
                    choice(cell, c, part, .theirs, score ? "gradeConflict.scoreTheirs" : "gradeConflict.commentTheirs", theirs)
                    choice(cell, c, part, .mine, score ? "gradeConflict.scoreMine" : "gradeConflict.commentMine", mine)
                }
            }
        }
    }

    private func choice(_ cell: GradeCell, _ c: GradeConflict, _ part: GradePart, _ side: Side, _ label: LocalizedStringResource, _ value: String?) -> some View {
        let selected = c.choices[part] == side
        return Button { model.choose(cell.id, part, side) } label: {
            HStack(spacing: TeachHubTokens.Dimens.spacingPageLarge) {
                DhRadio(selected: selected)
                VStack(alignment: .leading, spacing: 0) {
                    Text(label).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: value ?? String(localized: part == .score ? "gradeEntry.noAverage" : "gradeConflict.noComment"))
                        .dhText(part == .score ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
            .padding(.vertical, TeachHubTokens.Dimens.spacingInline)
            .frame(minHeight: 56)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("gradeConflict.\(cell.id).\(part.rawValue).\(side.rawValue)")
    }
}
