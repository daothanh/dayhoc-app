import SwiftUI

/// [T06f] Tab Cài đặt của lớp (Figma I17–I19): Thông tin lớp, Quy tắc buổi vắng (chỉ lớp thu theo buổi), Nhắc lịch, Thông
/// báo cho phụ huynh, Bản tin tuần, Vùng cẩn thận. Ba dòng thông tin mở form sửa lớp (đã có đủ thông tin, lịch, học phí).
/// shortcut: bản chỉ đọc khi hết Pro (I22) chưa có banner vì API lớp chưa trả cờ chỉ đọc; server từ chối thì báo toast.
struct ClassSettingsTab: View {
    let detail: ClassEditDTO
    let model: ClassDetailModel
    let onEdit: () -> Void
    let onPreview: (ParentNotice) -> Void
    let onReminder: () -> Void
    let onArchive: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            SectionTitle(key: "classForm.sectionInfo")
            VStack(spacing: 0) {
                DhListRow(title: "classForm.sectionInfo", subtitle: detail.name, onTap: onEdit) { DhChevron() }
                DhListRow(title: "classSettings.schedule", subtitle: scheduleLine(detail.scheduleRules), onTap: onEdit) { DhChevron() }
                DhListRow(title: "classForm.sectionFee", onTap: onEdit) { DhChevron() }
            }

            if detail.feeType == FeeTypes.perSession, let rules = detail.feeRules {
                SectionTitle(key: "classForm.absenceRules")
                VStack(spacing: 0) {
                    switchRow("classForm.chargeExcused", "classForm.chargeExcusedSub", rules.chargeExcused) { on in
                        Task { await model.setAbsenceRule(excused: true, on) }
                    }
                    switchRow("classForm.chargeUnexcused", "classForm.chargeUnexcusedSub", rules.chargeUnexcused) { on in
                        Task { await model.setAbsenceRule(excused: false, on) }
                    }
                }
            }

            SectionTitle(key: "classSettings.reminderSection")
            DhListRow(title: "classSettings.reminder", subtitle: reminderLabel(detail.reminderMinutes), onTap: onReminder) { DhChevron() }
                .accessibilityIdentifier("classSettings.reminder")

            SectionTitle(key: "classSettings.notify")
            VStack(spacing: 0) {
                ForEach(ParentNotice.allCases) { n in
                    let on = detail.notificationSettings[n]
                    DhListRow(title: n.title, subtitle: String(localized: n.subtitle), onTap: { Task { await model.setNotice(n, !on) } }) {
                        HStack(spacing: 4) {
                            Button { onPreview(n) } label: {
                                Text("classSettings.preview")
                                    .dhText(TeachHubTokens.Typo.buttonSmall)
                                    .foregroundStyle(colors.secondary)
                                    .frame(minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("classSettings.preview.\(n.rawValue)")
                            noticeToggle(n, on)
                        }
                    }
                }
            }
            Text("classSettings.notifyCaption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)

            SectionTitle(key: "classSettings.digestSection")
            switchRow("classSettings.digest", "classSettings.digestSub", detail.weeklyDigest) { on in
                Task { await model.setWeeklyDigest(on) }
            }

            SectionTitle(key: "classForm.sectionDanger")
            DhCard(onTap: onArchive) {
                HStack {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("classForm.archive").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                        Text("classForm.archiveSub").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    }
                    Spacer(minLength: 0)
                    DhChevron()
                }
            }
            .accessibilityIdentifier("classSettings.archive")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(TeachHubTokens.Dimens.spacingPage)
    }

    private func noticeToggle(_ n: ParentNotice, _ on: Bool) -> some View {
        Toggle("", isOn: Binding(get: { on }, set: { v in Task { await model.setNotice(n, v) } }))
            .labelsHidden()
            .toggleStyle(DhSwitchStyle(colors: colors))
            .accessibilityLabel(Text(n.title))
            .accessibilityIdentifier("classSettings.notice.\(n.rawValue)")
    }

    private func switchRow(_ title: LocalizedStringKey, _ subtitle: LocalizedStringKey, _ on: Bool, _ set: @escaping @Sendable (Bool) -> Void) -> some View {
        SwitchRow(title: title, subtitle: subtitle, isOn: Binding(get: { on }, set: set))
            .padding(TeachHubTokens.Dimens.spacingControl)
            .background(colors.surface)
            .overlay(alignment: .bottom) { Rectangle().fill(colors.surfaceContainerLow).frame(height: 1) }
    }
}

func reminderLabel(_ minutes: Int?) -> String {
    minutes.map { String(localized: "classSettings.reminderValue \($0)") } ?? String(localized: "classSettings.reminderOff")
}

/// [T06h] Sheet nhắc trước buổi học (Figma I21): Tắt, 15, 30, 60, 120 phút; "Lưu" mới gửi.
struct ReminderSheet: View {
    let current: Int?
    let onSave: (Int?) -> Void

    @State private var picked: Int?
    @Environment(\.dhColors) private var colors

    init(current: Int?, onSave: @escaping (Int?) -> Void) {
        self.current = current
        self.onSave = onSave
        _picked = State(initialValue: current)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            Text("classSettings.reminder").dhText(TeachHubTokens.Typo.h2)
            VStack(spacing: 0) {
                ForEach(reminderOptions, id: \.self) { m in
                    DhListRow(title: LocalizedStringKey(reminderLabel(m)), onTap: { picked = m }) { DhRadio(selected: picked == m) }
                        .accessibilityAddTraits(picked == m ? .isSelected : [])
                }
            }
            Text("classSettings.reminderCaption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            DhPrimaryButton(title: "classSettings.save", identifier: "classSettings.reminderSave") { onSave(picked) }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// [T06g] Sheet xem trước thông báo (Figma I20): khung thông báo như phụ huynh nhận, công tắc của loại này, "Đóng".
struct NoticePreviewSheet: View {
    let notice: ParentNotice
    let model: ClassDetailModel
    let onClose: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let on = model.detail?.notificationSettings[notice] ?? true
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            Text("classSettings.previewTitle \(String(localized: notice.titleResource))").dhText(TeachHubTokens.Typo.h2)
            DhCard {
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                    Image(systemName: "bell").font(.system(size: 14)).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: "DayHoc").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
                Text(LocalizedStringKey("notice.\(notice.rawValue).pushTitle")).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                Text(LocalizedStringKey("notice.\(notice.rawValue).pushBody")).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
            }
            Text("classSettings.previewChannel").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            SwitchRow(
                title: "classSettings.previewSwitch",
                subtitle: LocalizedStringKey("notice.\(notice.rawValue).sub"),
                isOn: Binding(get: { on }, set: { v in Task { await model.setNotice(notice, v) } })
            )
            DhSecondaryButton(title: "session.sheet.close", identifier: "classSettings.previewClose", action: onClose)
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

extension ParentNotice {
    var title: LocalizedStringKey { LocalizedStringKey("notice.\(rawValue)") }
    var titleResource: LocalizedStringResource { LocalizedStringResource(stringLiteral: "notice.\(rawValue)") }
    var subtitle: LocalizedStringResource { LocalizedStringResource(stringLiteral: "notice.\(rawValue).sub") }
}
