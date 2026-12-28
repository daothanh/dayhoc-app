import SwiftUI

/// [T06f] Tab Cài đặt của lớp (Figma I17): Thông tin lớp · Nhắc lịch & bản tin · Thông báo cho phụ huynh (một dòng tóm tắt, mở
/// `ParentNoticesView`) · Vùng cẩn thận. Ba dòng Thông tin lớp / Lịch học / Học phí mở màn sửa riêng (J02, J03, J05).
/// Lớp chỉ đọc (`editable` = `false`, Figma I22): banner nằm ở `ClassDetailView`; khóa các dòng sửa, nhắc lịch, thông báo và công tắc,
/// lưu trữ vẫn được.
struct ClassSettingsTab: View {
    let detail: ClassEditDTO
    let model: ClassDetailModel
    let editable: Bool
    let onEdit: (ClassSection) -> Void
    let onNotices: () -> Void
    let onReminder: () -> Void
    let onArchive: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            SectionTitle(key: "classForm.sectionInfo")
            DhListGroup {
                DhListRow(title: "classForm.sectionInfo", subtitle: infoLine(detail, withCapacity: true), onTap: editable ? { onEdit(.info) } : nil) { DhChevron() }
                    .accessibilityIdentifier("classSettings.info")
                DhListRow(
                    title: "classSettings.schedule",
                    subtitle: scheduleLine(detail.scheduleRules) ?? String(localized: "classDetail.noSchedule"),
                    onTap: editable ? { onEdit(.schedule) } : nil
                ) { DhChevron() }
                .accessibilityIdentifier("classSettings.schedule")
                DhListRow(title: "classForm.sectionFee", subtitle: feeLine(detail, withType: true), onTap: editable ? { onEdit(.fee) } : nil) { DhChevron() }
                    .accessibilityIdentifier("classSettings.fee")
            }

            SectionTitle(key: "classSettings.reminderSection")
            DhListGroup {
                DhListRow(title: "classSettings.reminder", onTap: editable ? onReminder : nil) {
                    HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                        Text(reminderLabel(detail.reminderMinutes)).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                        DhChevron()
                    }
                }
                .accessibilityIdentifier("classSettings.reminder")
                switchRow("classSettings.digest", "classSettings.digestSub", detail.weeklyDigest) { on in
                    Task { await model.setWeeklyDigest(on) }
                }
                .disabled(!editable)
                .accessibilityIdentifier("classSettings.digest")
            }

            SectionTitle(key: "classSettings.notify")
            DhListGroup {
                DhListRow(title: "classSettings.notify", subtitle: noticeSummary(detail.notificationSettings), onTap: editable ? onNotices : nil) { DhChevron() }
                    .accessibilityIdentifier("classSettings.notify")
            }

            SectionTitle(key: "classForm.sectionDanger")
            DhCard(onTap: model.archiving ? nil : onArchive) {
                HStack {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("classForm.archive").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                        Text("classForm.archiveSub").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    }
                    Spacer(minLength: 0)
                    if model.archiving { DhSpinner() } else { DhChevron() }
                }
            }
            .accessibilityIdentifier("classSettings.archive")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(TeachHubTokens.Dimens.spacingPage)
    }

    private func switchRow(_ title: LocalizedStringKey, _ subtitle: LocalizedStringKey, _ on: Bool, _ set: @escaping @Sendable (Bool) -> Void) -> some View {
        SwitchRow(title: title, subtitle: subtitle, isOn: Binding(get: { on }, set: { set($0) }))
            .padding(TeachHubTokens.Dimens.spacingControl)
            .background(colors.surface)
    }
}

/// "60 phút"; trong sheet mốc mặc định thêm "(mặc định)" (Figma I21).
func reminderLabel(_ minutes: Int?, inSheet: Bool = false) -> String {
    guard let minutes else { return String(localized: "classSettings.reminderOff") }
    return inSheet && minutes == defaultReminderMinutes
        ? String(localized: "classSettings.reminderDefault \(minutes)")
        : String(localized: "classSettings.reminderValue \(minutes)")
}

/// [T06i] Màn "Thông báo cho phụ huynh" (Figma I18): 5 loại theo thứ tự Figma, mỗi hàng là công tắc; chạm tên loại (gạch chân)
/// mở sheet xem trước (I20). Tắt Hóa đơn mới phải xác nhận (I19). Dùng chung `ClassDetailModel` với màn chi tiết lớp nên công tắc,
/// PATCH tuần tự và trả về khi lỗi giống hệt; lỗi báo toast ngay trên màn này.
struct ParentNoticesView: View {
    let model: ClassDetailModel
    let onBack: () -> Void

    @State private var preview: ParentNotice?
    @State private var confirmInvoiceOff = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(title: "classSettings.notify", subtitle: model.detail?.name, onBack: onBack, leading: { EmptyView() }, trailing: { EmptyView() })
                .accessibilityAddTraits(.isHeader)
            if let d = model.detail {
                ScrollView {
                    VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                        SectionTitle(key: "classSettings.notifyTypes")
                        DhListGroup {
                            ForEach(ParentNotice.allCases) { n in
                                NoticeRow(notice: n, on: d.notificationSettings[n], onChange: { set(n, $0) }, onPreview: { preview = n })
                            }
                        }
                        Text("classSettings.notifyCaption").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
            } else {
                DhSpinner().frame(maxHeight: .infinity)
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .invoiceOffAlert(isPresented: $confirmInvoiceOff, className: model.detail?.name ?? "") {
            Task { await model.setNotice(.invoice, false) }
        }
        .sheet(item: $preview) { n in
            NoticePreviewSheet(notice: n, model: model) { preview = nil }
                .presentationDetents([.medium, .large])
                .presentationBackground(colors.surface)
        }
    }

    private func set(_ n: ParentNotice, _ on: Bool) {
        if confirmsNotice(n, on) { confirmInvoiceOff = true } else { Task { await model.setNotice(n, on) } }
    }
}

/// Hàng công tắc của một loại: chạm cả hàng để bật/tắt; tên loại là nút riêng "Xem trước <loại>".
/// VoiceOver: nút xem trước, rồi công tắc đọc tên, phụ đề và trạng thái.
private struct NoticeRow: View {
    let notice: ParentNotice
    let on: Bool
    let onChange: @MainActor (Bool) -> Void
    let onPreview: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let title = String(localized: notice.titleResource)
        let subtitle = String(localized: notice.subtitle)
        HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            VStack(alignment: .leading, spacing: 0) {
                Button(action: onPreview) {
                    Text(verbatim: title)
                        .dhText(TeachHubTokens.Typo.body)
                        .underline()
                        .foregroundStyle(colors.onSurface)
                        .padding(.vertical, TeachHubTokens.Dimens.spacingInline)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("classSettings.preview \(title)"))
                .accessibilityIdentifier("classSettings.preview.\(notice.rawValue)")
                Text(verbatim: subtitle)
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .accessibilityHidden(true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Toggle("", isOn: Binding(get: { on }, set: { onChange($0) }))
                .labelsHidden()
                .toggleStyle(DhSwitchStyle(colors: colors))
                .fixedSize()
                .accessibilityLabel(Text(verbatim: "\(title), \(subtitle)"))
                .accessibilityIdentifier("classSettings.notice.\(notice.rawValue)")
        }
        .padding(TeachHubTokens.Dimens.spacingControl)
        .background(colors.surface)
        .contentShape(Rectangle())
        .onTapGesture { onChange(!on) }
    }
}

extension View {
    /// Hỏi trước khi tắt thông báo hóa đơn mới (Figma I19); dùng ở màn Thông báo và sheet xem trước.
    func invoiceOffAlert(isPresented: Binding<Bool>, className: String, onConfirm: @escaping () -> Void) -> some View {
        alert("classSettings.invoiceOffTitle", isPresented: isPresented) {
            Button("classSettings.invoiceOffKeep", role: .cancel) {}
            Button("classSettings.invoiceOffConfirm", role: .destructive, action: onConfirm)
        } message: {
            Text("classSettings.invoiceOffBody \(className)")
        }
    }
}

/// [T06h] Sheet nhắc trước buổi học (Figma I21): Tắt, 15, 30, 60 (mặc định), 120 phút; "Lưu" mới gửi.
struct ReminderSheet: View {
    let current: Int?
    let onSave: (Int?) -> Void
    let onClose: () -> Void

    @State private var picked: Int?
    @Environment(\.dhColors) private var colors

    init(current: Int?, onSave: @escaping (Int?) -> Void, onClose: @escaping () -> Void) {
        self.current = current
        self.onSave = onSave
        self.onClose = onClose
        _picked = State(initialValue: current)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            DhSheetHeader(title: "classSettings.reminder", onClose: onClose)
            VStack(spacing: 0) {
                ForEach(reminderOptions, id: \.self) { m in
                    DhListRow(
                        title: LocalizedStringKey(reminderLabel(m, inSheet: true)),
                        onTap: { picked = m },
                        leading: { DhRadio(selected: picked == m) },
                        trailing: { EmptyView() }
                    )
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

    @State private var confirmInvoiceOff = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        let on = model.detail?.notificationSettings[notice] ?? true
        let title = String(localized: notice.titleResource)
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "classSettings.previewTitle \(title)", onClose: onClose)
                DhCard {
                    HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                        Image(systemName: "bell").dhText(TeachHubTokens.Typo.caption).accessibilityHidden(true)
                        Text("classSettings.previewNow").dhText(TeachHubTokens.Typo.caption)
                    }
                    .foregroundStyle(colors.onSurfaceVariant)
                    Text(LocalizedStringKey("notice.\(notice.rawValue).pushTitle")).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    Text(LocalizedStringKey("notice.\(notice.rawValue).pushBody")).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                }
                if notice == .grade { Text("notice.grade.once").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant) }
                Text("classSettings.previewChannel").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                DhListGroup {
                    SwitchRow(
                        title: "classSettings.previewSwitch \(title.lowercased(with: Locale(identifier: "vi")))",
                        subtitle: "classSettings.previewSwitchSub",
                        isOn: Binding(get: { on }, set: { set($0) })
                    )
                    .padding(TeachHubTokens.Dimens.spacingControl)
                }
                DhSecondaryButton(title: "session.sheet.close", identifier: "classSettings.previewClose", action: onClose)
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.vertical, TeachHubTokens.Dimens.spacingSection)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .invoiceOffAlert(isPresented: $confirmInvoiceOff, className: model.detail?.name ?? "") {
            Task { await model.setNotice(.invoice, false) }
        }
    }

    private func set(_ on: Bool) {
        if confirmsNotice(notice, on) { confirmInvoiceOff = true } else { Task { await model.setNotice(notice, on) } }
    }
}
