import SwiftUI

/// Ô nhập của DS: nhãn phía trên, viền `outline`, bo `fieldRadius`; có lỗi thì viền và
/// dòng chú thích đổi sang `error`. Kiểu bàn phím, `textContentType`… gắn từ ngoài.
struct DhTextField: View {
    /// `nil` = không có nhãn nổi (form tự đặt nhãn phía trên, kèm dòng lỗi riêng).
    let label: LocalizedStringKey?
    @Binding var text: String
    /// Tra bản dịch rồi hiện nguyên văn: `LocalizedStringKey` hiểu markdown và tô `ten@email.com` thành link.
    var prompt: LocalizedStringResource?
    var helper: LocalizedStringKey?
    var error: LocalizedStringKey?
    /// Định danh cho UI test: gắn cho ô nhập; dòng lỗi (nếu có) nhận `"<identifier>.error"`.
    var identifier: String?
    /// Chữ cố định bên phải trong ô, vd "đ".
    var suffix: String?
    /// Viền đổi sang `error` mà không hiện dòng lỗi (form tự vẽ dòng lỗi có icon).
    var invalid = false
    /// Ký hiệu SF dẫn trước ô nhập, vd "magnifyingglass" cho ô tìm.
    var leadingIcon: String?
    /// > 1: ô nhiều dòng (ghi chú), cao tới `maxLines` dòng rồi cuộn trong ô.
    var maxLines = 1

    /// VoiceOver đọc khi form tự đặt nhãn phía trên (`label` `nil`).
    var spokenLabel: LocalizedStringKey?

    /// Ô nhập riêng thay cho `TextField` (`DhMoneyField`); khung, nhãn, dòng lỗi giữ nguyên.
    var input: AnyView?

    @Environment(\.dhColors) private var colors
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingInline) {
            if let label {
                Text(label)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(colors.onSurface)
            }
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                if let leadingIcon {
                    Image(systemName: leadingIcon).font(.system(size: 18)).foregroundStyle(colors.onSurfaceVariant)
                }
                if let input {
                    input.accessibilityIdentifier(identifier ?? "")
                } else {
                    TextField(label ?? spokenLabel ?? "", text: $text,
                              prompt: prompt.map { Text(String(localized: $0)).foregroundStyle(colors.placeholder) } ?? spokenLabel.map { _ in Text(verbatim: "") },
                              axis: maxLines > 1 ? .vertical : .horizontal)
                        .lineLimit(1...maxLines)
                        .foregroundStyle(isEnabled ? colors.onSurface : colors.onSurfaceVariant)
                        .accessibilityIdentifier(identifier ?? "")
                }
                if let suffix {
                    Text(verbatim: suffix).foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .padding(TeachHubTokens.Dimens.spacingContent)
            .background(isEnabled ? colors.surface : colors.surfaceContainerLow, in: shape)
            .overlay(shape.stroke(error != nil || invalid ? colors.error : isEnabled ? colors.outline : colors.outlineVariant))
            if let message = error ?? helper {
                Text(message)
                    .font(.footnote)
                    .foregroundStyle(error == nil ? colors.onSurfaceVariant : colors.error)
                    .accessibilityIdentifier(error == nil ? helperIdentifier : errorIdentifier)
            }
        }
    }

    private var errorIdentifier: String { identifier.map { "\($0).error" } ?? "" }

    private var helperIdentifier: String { identifier.map { "\($0).helper" } ?? "" }
}
