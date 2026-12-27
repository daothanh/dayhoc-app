import SwiftUI

private let zoomMax: CGFloat = 5
private let zoomStep: CGFloat = 2.5

/// [T11b] Biên lai toàn màn, chụm hoặc chạm hai lần để phóng to. `caption` = lúc gửi và số tiền khai. Cùng màn với `ReceiptViewer` bên Android.
struct ReceiptViewer: View {
    let photo: ReceiptPhoto
    let studentName: String
    let caption: String
    let onRetry: () -> Void
    let onClose: () -> Void

    @State private var scale: CGFloat = 1
    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: String(localized: "transfer.viewer.title \(studentName)"), onBack: onClose, backIcon: "ic_close",
                backLabel: "session.sheet.close", leading: { EmptyView() }, trailing: { EmptyView() }
            )
            Group {
                switch photo {
                case .loading: DhSpinner(color: colors.onMedia)
                case .failed: PhotoFailedCard(text: String(localized: "transfer.viewer.failed"), onRetry: onRetry).padding(TeachHubTokens.Dimens.spacingPage)
                case .ready(let image): ZoomableImage(image: image, scale: $scale)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            if case .ready = photo, scale == 1 {
                VStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                    Text(verbatim: caption)
                    Text("transfer.viewer.hint")
                }
                .dhText(TeachHubTokens.Typo.caption)
                .foregroundStyle(colors.onMedia)
                .multilineTextAlignment(.center)
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
        }
        .background(colors.mediaBackground.ignoresSafeArea(edges: .bottom))
        .background(colors.surface.ignoresSafeArea())
    }
}

private struct ZoomableImage: View {
    let image: CGImage
    @Binding var scale: CGFloat

    @State private var pan = CGSize.zero
    @State private var size = CGSize.zero
    /// Giá trị lúc bắt đầu cử chỉ; `nil` = không có cử chỉ.
    @State private var startScale: CGFloat?
    @State private var startPan: CGSize?

    var body: some View {
        Image(decorative: image, scale: 1)
            .resizable()
            .scaledToFit()
            .scaleEffect(scale)
            .offset(pan)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .clipped()
            .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
            .gesture(magnify.simultaneously(with: drag))
            .onTapGesture(count: 2) { withAnimation { zoom(scale > 1 ? 1 : zoomStep, .zero) } }
            .accessibilityElement()
            .accessibilityLabel(Text("transfer.viewer.photo"))
            .accessibilityAddTraits(.isImage)
            .accessibilityAction(named: Text("transfer.viewer.zoom.in")) { zoom(scale * zoomStep, pan) }
            .accessibilityAction(named: Text("transfer.viewer.zoom.out")) { zoom(1, .zero) }
            .accessibilityIdentifier("transfer.viewer.image")
    }

    private var magnify: some Gesture {
        MagnifyGesture()
            .onChanged {
                let start = startScale ?? scale
                startScale = start
                zoom(start * $0.magnification, pan)
            }
            .onEnded { _ in startScale = nil }
    }

    private var drag: some Gesture {
        DragGesture()
            .onChanged {
                let start = startPan ?? pan
                startPan = start
                zoom(scale, CGSize(width: start.width + $0.translation.width, height: start.height + $0.translation.height))
            }
            .onEnded { _ in startPan = nil }
    }

    private func zoom(_ next: CGFloat, _ moved: CGSize) {
        scale = min(max(next, 1), zoomMax)
        // Không kéo ảnh ra khỏi khung.
        let maxX = size.width * (scale - 1) / 2, maxY = size.height * (scale - 1) / 2
        pan = CGSize(width: min(max(moved.width, -maxX), maxX), height: min(max(moved.height, -maxY), maxY))
    }
}
