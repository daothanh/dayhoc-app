import SwiftUI

/// Mở P04 cho một con (màn đẩy từ tab Con).
struct AbsenceRoute: Hashable, Identifiable {
    let studentId: String
    let studentName: String
    var sessionId: String?

    var id: String { studentId }
}

/// [P04] Báo vắng (Figma C11, C12 bản web, chuyển sang màn native): chọn buổi, lý do, ghi chú; [P04a] sau khi gửi (C14).
/// Đóng khi đã nhập thì hỏi (C13). "Xem quy định" của C11 chưa làm: chưa có API quy định học phí cho phụ huynh (teachhub-backend#233).
struct AbsenceView: View {
    let model: AbsenceModel
    let studentName: String
    let onClose: () -> Void

    @State private var discard = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            if model.phase != .done {
                DhAppBar(
                    verbatimTitle: String(localized: "absence.title \(studentName)"),
                    onBack: close,
                    backIcon: "ic_close",
                    backLabel: "absence.close",
                    leading: { EmptyView() },
                    trailing: { EmptyView() }
                )
                .accessibilityAddTraits(.isHeader)
                if model.offline { DhOfflineBanner(title: "absence.offline.title", description: "absence.offline.body") }
            }
            content.frame(maxHeight: .infinity, alignment: .top)
            if model.phase == .form, !model.options.isEmpty { actionBar }
        }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .task { await model.watchConnectivity() }
        .task { await model.load() }
        .onChange(of: model.consentRequired) { if model.consentRequired { onClose() } }
        .overlay {
            if discard {
                DhDialog(onDismiss: { discard = false }) {
                    Text("absence.discard.title").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                    Text("absence.discard.body").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                        DhSecondaryButton(title: "absence.discard.stay") { discard = false }
                        DhPrimaryButton(title: "absence.discard.confirm", identifier: "absence.discard.confirm") {
                            discard = false
                            onClose()
                        }
                    }
                    .padding(.top, TeachHubTokens.Dimens.spacingInline)
                }
            }
        }
    }

    private func close() {
        guard !model.sending else { return }
        if model.hasInput { discard = true } else { onClose() }
    }

    @ViewBuilder private var content: some View {
        switch model.phase {
        case .loading:
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonText()
                DhSkeletonCard()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        case .failed:
            DhEmptyState(title: "absence.loadFailed", actionTitle: "retry") { Task { await model.load() } }
        case .done:
            let day = model.done.flatMap { isoDate($0.sessionStartsAt) }.map { formatDay($0, timeZone: model.timeZone) }
                ?? model.selected.map { formatDay($0.start, timeZone: model.timeZone) } ?? ""
            DhEmptyState(
                title: "absence.done.title \(day)",
                description: String(localized: "absence.done.body"),
                actionTitle: "absence.done.back",
                action: onClose
            )
            .frame(maxHeight: .infinity)
        case .form where model.options.isEmpty:
            VStack(spacing: 0) {
                // 409/404 rồi tải lại mà hết buổi: thanh gửi (chỗ hiện lỗi) đã ẩn, nên báo lỗi ngay trên trạng thái trống.
                if let error = model.error {
                    Text(String(localized: error.message)).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(TeachHubTokens.Dimens.spacingPage)
                }
                DhEmptyState(title: "absence.empty.title", description: String(localized: "absence.empty.body"))
            }
        case .form:
            AbsenceForm(model: model)
        }
    }

    private var actionBar: some View {
        DhBottomActionBar {
            if let error = model.error {
                // Figma C25 là snackbar có "Thử lại"; ở đây đặt ngay trên nút gửi.
                HStack {
                    Text(String(localized: error.message)).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if error == .network { DhTextButton(title: "retry") { Task { await model.submit() } } }
                }
                .padding(.bottom, TeachHubTokens.Dimens.spacingControl)
                .accessibilityElement(children: .combine)
            }
            DhPrimaryButton(title: "absence.send", loadingTitle: "absence.sending", isLoading: model.sending, identifier: "absence.send") {
                model.errorShown()
                Task { await model.submit() }
            }
            .disabled(!model.canSubmit)
        }
    }
}

private struct AbsenceForm: View {
    @Bindable var model: AbsenceModel

    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                section("absence.section.session")
                DhListGroup {
                    ForEach(model.options) { o in
                        let label = formatOption(o, timeZone: model.timeZone)
                        Button { model.select(o.sessionId) } label: {
                            HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                                DhRadio(selected: o.sessionId == model.selectedId)
                                Text(o.reported ? String(localized: "absence.reportedSuffix \(label)") : label)
                                    .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .padding(.horizontal, TeachHubTokens.Dimens.spacingContent)
                            .padding(.vertical, TeachHubTokens.Dimens.spacingControl)
                            .frame(minHeight: 48)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(o.reported)
                        .opacity(o.reported ? 0.38 : 1)
                        .accessibilityAddTraits(o.sessionId == model.selectedId ? .isSelected : [])
                        if o.id != model.options.last?.id { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
                    }
                }
                section("absence.section.reason")
                let reasons = AbsenceReason.allCases
                DhSegmented(
                    options: reasons.map { String(localized: $0.label) },
                    selectedIndex: model.reason.flatMap { reasons.firstIndex(of: $0) } ?? -1
                ) { model.reason = reasons[$0] }
                DhTextField(
                    label: model.reason == .other ? "absence.note.labelRequired" : "absence.note.label",
                    text: $model.note,
                    prompt: "absence.note.placeholder",
                    helper: "absence.note.count \(model.note.utf16.count) \(absenceNoteMax)",
                    identifier: "absence.note",
                    maxLines: 4
                )
                // AC4: banner chung tới khi backend trả buổi vắng có tính tiền không (teachhub-backend#233).
                Text("absence.feeNotice").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private func section(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
    }
}
