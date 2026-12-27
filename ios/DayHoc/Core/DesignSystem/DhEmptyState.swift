import SwiftUI

/// Empty State (Figma C17/A24): minh hoạ, tiêu đề H3, mô tả Caption (rộng tối đa 300), nút chính nhỏ (bỏ qua khi không có hành động, vd A34).
/// `loading`: nút đang chạy, hiện `loadingTitle`; `error`: dòng lỗi dưới nút.
struct DhEmptyState: View {
    let title: LocalizedStringKey
    var description: String?
    var actionTitle: LocalizedStringKey?
    var illustration: DhIllustrationType = .calendar
    var loading = false
    var loadingTitle: LocalizedStringKey?
    var error: String?
    var action: (() -> Void)?

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
            DhIllustration(type: illustration)
            Text(title).dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
            if let description {
                Text(description).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: 300)
            }
            if let actionTitle, let action {
                let button = DhPrimaryButton(title: actionTitle, loadingTitle: loadingTitle, isLoading: loading, small: true, action: action)
                // Ôm chữ; chữ lớn không vừa bề ngang thì xuống dòng.
                ViewThatFits(in: .horizontal) {
                    button.fixedSize(horizontal: true, vertical: false)
                    button
                }
            }
            if let error {
                Text(error).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                    .frame(maxWidth: 300)
                    .announced(error)
            }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.vertical, 32)
    }
}
