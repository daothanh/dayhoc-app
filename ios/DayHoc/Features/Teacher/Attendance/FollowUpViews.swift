import SwiftUI

/// Hộp sau khi lưu (W17): "Mở Công nợ" chỉ có khi giáo viên phải tự xử lý tiền.
struct FollowUpDialog: View {
    let followUp: AttendanceFollowUp
    let onClose: () -> Void
    let onOpenDebts: () -> Void

    var body: some View {
        DhDialog(onDismiss: onClose, buttons: {
            if followUp.byHand.isEmpty {
                DhPrimaryButton(title: "followup.close", identifier: "followup.close", action: onClose)
            } else {
                DhDialogButtons(dismissTitle: "followup.close", onDismiss: onClose, confirmTitle: "followup.openDebts", onConfirm: onOpenDebts,
                                dismissIdentifier: "followup.close", confirmIdentifier: "followup.openDebts")
            }
        }) {
            ForEach(Array(followUpTexts(followUp).enumerated()), id: \.offset) { _, t in
                DialogTitle(text: "\(t.title)")
                if !t.body.isEmpty { DialogText(text: t.body) }
            }
        }
    }
}

/// Thẻ cùng nội dung ở Hôm nay khi lô gửi nền xong, còn tới khi bấm "Đã hiểu".
struct FollowUpCard: View {
    let followUp: AttendanceFollowUp
    let onRead: () -> Void
    let onOpenDebts: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        DhCard(style: .emphasis) {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
                ForEach(Array(followUpTexts(followUp).enumerated()), id: \.offset) { _, t in
                    Text(verbatim: t.title).dhText(TeachHubTokens.Typo.bodyBold)
                    if !t.body.isEmpty { Text(verbatim: t.body).dhText(TeachHubTokens.Typo.body) }
                }
            }
            .foregroundStyle(colors.onSurface)
            .accessibilityElement(children: .combine)
            // Chữ lớn không vừa một hàng thì xếp dọc.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: TeachHubTokens.Dimens.spacingControl) { buttons }
                VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingControl) { buttons }
            }
        }
    }

    @ViewBuilder private var buttons: some View {
        DhSecondaryButton(title: "followup.read", fullWidth: false, small: true, identifier: "followup.read", action: onRead)
        if !followUp.byHand.isEmpty {
            DhTextButton(title: "followup.openDebts", action: onOpenDebts).accessibilityIdentifier("followup.openDebts")
        }
    }
}
