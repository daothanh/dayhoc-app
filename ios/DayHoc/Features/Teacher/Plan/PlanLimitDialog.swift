import SwiftUI

/// Hộp thoại chạm giới hạn gói (P10–P14). Đặt một lần trong màn có form.
struct PlanLimitDialog: View {
    let gate: PlanGate

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let d = gate.dialog {
            let text = limitText(d.limit, d.usage)
            let used = d.usage != nil && !d.canTry
            let retry = d.usage == nil || (d.problem.map { $0 != .changed && $0 != .inProgress } == true)
            DhDialog(onDismiss: gate.dismiss, buttons: {
                VStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    DhPrimaryButton(
                        title: used ? "plan.understood" : retry ? "retry" : "plan.trialCta",
                        loadingTitle: d.usage == nil ? "retry" : "plan.trialStarting",
                        isLoading: d.busy,
                        identifier: "planLimit.primary"
                    ) { Task { await gate.primary() } }
                    if !used {
                        DhSecondaryButton(title: "plan.later", identifier: "planLimit.later", action: gate.dismiss)
                            .disabled(d.busy)
                    }
                }
            }) {
                Text(verbatim: text.title).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                    .accessibilityAddTraits(.isHeader)
                ForEach(text.body, id: \.self) { line in
                    Text(verbatim: line).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                }
                if text.archive {
                    DhInfoBanner(title: "plan.limitArchiveTitle", description: String(localized: "plan.limitArchiveBody"), warning: true)
                    Text("plan.limitArchiveHow").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                    caption(String(localized: "classArchive.final"))
                }
                if d.usage == nil {
                    DhInfoBanner(title: "plan.problemUnchecked", warning: true)
                } else if used {
                    caption(String(localized: "plan.trialUsed"))
                } else {
                    caption(String(localized: "plan.limitTrialNote"))
                }
                if d.usage != nil, let problem = d.problem { TrialProblemBanner(problem: problem) }
            }
            .onAppear { Self.hideKeyboard() }
        }
    }

    private func caption(_ text: String) -> some View {
        Text(verbatim: text).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }

    private static func hideKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
}

/// Thứ đang lưu, cho dòng "Đang lưu…" và câu báo lưu xong.
enum SaveSubject {
    case `class`, student, `import`, `return`

    var saving: String {
        switch self {
        case .class: String(localized: "plan.noteSavingClass")
        case .student: String(localized: "plan.noteSavingStudent")
        case .import: String(localized: "plan.noteSavingImport")
        case .return: String(localized: "plan.noteSavingReturn")
        }
    }

    var saved: String {
        switch self {
        case .class: String(localized: "plan.savedClass")
        case .student: String(localized: "plan.savedStudent")
        case .import: String(localized: "plan.savedImport")
        case .return: String(localized: "plan.savedReturn")
        }
    }
}

/// Dòng báo ngay trên nút lưu (P15, P16). `button`: chữ trên nút lưu; `savedCount`, `left` chỉ có khi thêm nhiều em.
struct PlanNoteLine: View {
    let note: SaveNote?
    let subject: SaveSubject
    let button: String
    var savedCount = 0
    var left = 0

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let note {
            let text: String = switch note {
            case .later: savedCount > 0 ? String(localized: "plan.noteStopped \(savedCount) \(left)") : String(localized: "plan.noteLater")
            case .laterUnsure: String(localized: "plan.noteLaterUnsure \(button)")
            case .saving: subject.saving
            case .rejected(let reason): String(localized: "plan.noteRejected \(reason)")
            case .classPartly(let reason): String(localized: "plan.noteClassPartly \(reason)")
            case .unsure: String(localized: "plan.noteUnsure")
            case .partly: String(localized: "plan.notePartly \(savedCount) \(left)")
            }
            Text(verbatim: text)
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(note == .saving ? colors.onSurfaceVariant : colors.error)
                .frame(maxWidth: .infinity, alignment: .leading)
                .announced(text)
                .id(text)
        }
    }
}
