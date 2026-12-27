import SwiftUI

/// Công tắc nhắc nợ của một em (V05 ở T07, V23 ở T11d). Cả hàng là một nút, đổi xong mới kết luận theo server.
/// Cùng thành phần với `StudentDunningRow` bên Android.
struct StudentDunningRow: View {
    let debt: StudentDebtDTO
    let dunning: DunningSwitch
    let online: Bool
    /// Màn đang bận việc khác.
    var locked = false
    var reloading = false
    /// `yyyy-MM-dd`: đang chờ chuyển lớp (C10).
    var lockedUntil: String?
    let onChange: (Bool) -> Void
    let onReload: () -> Void

    @Environment(\.dhColors) private var colors

    private var on: Bool { debt.dunningEnabled }

    var body: some View {
        if debt.enrollments.isEmpty {
            DebtMoneyLine(label: "debt.autoDunning", value: on ? String(localized: "debt.autoDunning.on") : String(localized: "debt.autoDunning.off"))
            DebtCaption(text: String(localized: "studentDunning.noClass"))
        } else {
            toggle
            if debt.tenantDunningEnabled == false { DebtCaption(text: String(localized: "studentDunning.tenantOff")) }
            if dunning.unknown {
                banner(String(localized: "studentDunning.unknown"), nil, action: "studentDunning.reload", enabled: !reloading, onReload)
            } else if !dunning.unsaved.isEmpty, !dunning.busy {
                partial(dunning.unsaved.map(\.className).joined(separator: ", "))
            }
        }
    }

    private var toggle: some View {
        let enabled = online && !locked && lockedUntil == nil && !dunning.busy && !dunning.unknown
        let lock = lockedUntil.map { String(localized: "class.lockedTransfer \(dayMonth($0))") }
        return Toggle(isOn: Binding(get: { on }, set: { onChange($0) })) {
            VStack(alignment: .leading, spacing: 0) {
                Text("debt.autoDunning").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                Text(verbatim: lock ?? String(localized: "studentDunning.sub \(debt.studentName)")).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
            .multilineTextAlignment(.leading)
            .frame(minHeight: TeachHubTokens.Dimens.touchTarget)
        }
        .toggleStyle(DhSwitchStyle(colors: colors, busy: dunning.busy))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("studentDunning.a11y \(debt.studentName)"))
        .accessibilityValue(Text(verbatim: [on ? String(localized: "studentDunning.stateOn") : String(localized: "studentDunning.stateOff"), lock].compactMap { $0 }.joined(separator: ". ")))
        .accessibilityAddTraits(.isToggle)
        .accessibilityAction { if enabled { onChange(!on) } }
        .accessibilityIdentifier("studentDunning.switch")
        // Sau `accessibilityElement`: đặt trước thì VoiceOver không đọc trạng thái khóa.
        .disabled(!enabled)
    }

    @ViewBuilder private func partial(_ classes: String) -> some View {
        banner(
            dunning.on ? String(localized: "studentDunning.partialOnTitle") : String(localized: "studentDunning.partialOffTitle"),
            dunning.on
                ? String(localized: "studentDunning.partialOnBody \(classes)")
                : String(localized: "studentDunning.partialOffBody \(classes) \(debt.studentName)"),
            action: "retry", enabled: online && !locked && lockedUntil == nil
        ) { onChange(dunning.on) }
    }

    private func banner(_ title: String, _ body: String?, action: LocalizedStringKey, enabled: Bool, _ run: @escaping () -> Void) -> some View {
        DhInfoBanner(title: "\(title)", description: body, actionTitle: action, onAction: run, warning: true, actionEnabled: enabled)
            .announced([title, body].compactMap { $0 }.joined(separator: ". "))
            .id(title + (body ?? ""))
    }
}
