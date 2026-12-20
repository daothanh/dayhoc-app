import SwiftUI

/// [J04] Xác nhận đổi lịch: số buổi đổi giờ / bỏ / thêm (chỉ dòng khác 0), giữ nguyên, áp dụng từ buổi sớm nhất bị ảnh hưởng;
/// "Báo phụ huynh" chỉ khi server sẽ gửi thông báo Đổi lịch cho ít nhất một phụ huynh.
struct ScheduleImpactSheet: View {
    let impact: ScheduleImpactDTO
    let onConfirm: () -> Void
    let onClose: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        ImpactSheet(title: "classImpact.scheduleTitle", confirmTitle: "classImpact.scheduleConfirm", identifier: "classImpact.scheduleConfirm", onConfirm: onConfirm, onClose: onClose) {
            if let day = impact.firstAffectedOn.flatMap(impactDayLabel) {
                Text("classImpact.applyFrom \(day)").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
            }
            VStack(spacing: 0) {
                let counts: [(LocalizedStringKey, Int)] = [
                    ("classImpact.changed", impact.sessionsChanged),
                    ("classImpact.removed", impact.sessionsRemoved),
                    ("classImpact.added", impact.sessionsAdded),
                ]
                ForEach(counts.indices, id: \.self) { i in
                    if counts[i].1 > 0 { countRow(counts[i].0, nil, counts[i].1) }
                }
                countRow("classImpact.kept", String(localized: "classImpact.keptSub"), impact.sessionsKept)
                if impact.parentsToNotify > 0 {
                    DhListRow(title: "classImpact.notify", subtitle: String(localized: "classImpact.notifySub \(impact.parentsToNotify)")) {
                        Text("classImpact.notifyNow").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    }
                }
            }
            Text("classImpact.scheduleNote").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
        }
    }

    private func countRow(_ title: LocalizedStringKey, _ subtitle: String?, _ n: Int) -> some View {
        DhListRow(title: title, subtitle: subtitle) {
            Text("classImpact.sessions \(n)").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
        }
    }
}

/// [J06] Xác nhận đổi học phí: cũ → mới, kỳ bắt đầu áp dụng; có giá riêng thì chọn bỏ hay giữ (`feeOverrides`).
struct FeeImpactSheet: View {
    let change: FeeChangeDTO
    @Binding var clearOverrides: Bool
    let onConfirm: () -> Void
    let onClose: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let lines = feeChangeLines(change)
        ImpactSheet(title: "classImpact.feeTitle", confirmTitle: "classImpact.feeConfirm", identifier: "classImpact.feeConfirm", onConfirm: onConfirm, onClose: onClose) {
            VStack(spacing: 0) {
                DhListRow(title: LocalizedStringKey(lines.title), subtitle: lines.detail) {
                    if let amount = change.after.feeAmount {
                        Text(verbatim: formatVnd(amount)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    }
                }
                DhListRow(
                    title: "classImpact.feeApply",
                    subtitle: String(localized: "classImpact.feeApplySub \(periodLabel(change.appliesFromPeriod, monthsBack: 1))")
                ) {
                    Text(verbatim: periodLabel(change.appliesFromPeriod)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                }
            }
            if change.overrideCount > 0 {
                Text("classImpact.feeOverrides \(change.overrideCount)").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                VStack(spacing: 0) {
                    ForEach([true, false], id: \.self) { clear in
                        DhListRow(
                            title: clear ? "classImpact.feeClear" : "classImpact.feeKeep",
                            onTap: { clearOverrides = clear },
                            leading: { DhRadio(selected: clearOverrides == clear) },
                            trailing: { EmptyView() }
                        )
                        .accessibilityAddTraits(clearOverrides == clear ? .isSelected : [])
                    }
                }
            }
        }
    }
}

/// Khung chung của J04, J06: đầu sheet có ✕, nội dung, nút lưu thật.
private struct ImpactSheet<Content: View>: View {
    let title: LocalizedStringKey
    let confirmTitle: LocalizedStringKey
    let identifier: String
    let onConfirm: () -> Void
    let onClose: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: title, onClose: onClose)
                content()
                DhPrimaryButton(title: confirmTitle, identifier: identifier, action: onConfirm)
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.vertical, TeachHubTokens.Dimens.spacingSection)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
