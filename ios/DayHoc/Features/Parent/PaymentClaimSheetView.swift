import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// [P03] Sheet "Báo đã chuyển khoản" (Figma C08 chưa chọn ảnh, H01 đã chọn, H02 ảnh không hợp lệ). Cùng màn với `PaymentClaimSheet` bên Android.
/// Ảnh chọn bằng PhotosPicker (không cần quyền thư viện). `testReceipt` (UI test): chạm ô chọn ảnh thì lấy ảnh này, vì không điều khiển được PhotosPicker.
struct PaymentClaimSheetView: View {
    let model: PaymentClaimModel
    var testReceipt: PickedFile?

    @State private var item: PhotosPickerItem?
    @State private var showPicker = false
    @Environment(\.dhColors) private var colors

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSheetHeader(title: "claim.title", onClose: model.dismiss)
                if model.offline { DhOfflineBanner(title: "parent.offline.title", description: "claim.offline.body") }
                Text("claim.body").dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
                DhTextField(
                    label: "claim.amount",
                    text: Binding(get: { thousands(model.amount) }, set: { model.setAmount($0) }),
                    prompt: "claim.amount.placeholder",
                    identifier: "claim.amount",
                    suffix: "đ"
                )
                .keyboardType(.numberPad)
                .disabled(model.sending)
                photoBlock
                DhTextField(
                    label: "claim.note",
                    text: Binding(get: { model.note }, set: { model.setNote($0) }),
                    prompt: "claim.note.hint",
                    identifier: "claim.note",
                    maxLines: 3
                )
                .disabled(model.sending)
                if let error = model.error {
                    Text(errorKey(error)).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                        .accessibilityIdentifier("claim.error")
                }
                DhPrimaryButton(title: "claim.send", loadingTitle: "claim.sending", isLoading: model.sending, identifier: "claim.send") {
                    Task { await model.send() }
                }
                .disabled(!model.canSend)
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
        .task { await model.watchConnectivity() }
        .photosPicker(isPresented: $showPicker, selection: $item, matching: .images)
        .onChange(of: item) {
            guard let item else { return }
            self.item = nil
            Task { model.pick(await Self.load(item)) }
        }
        .interactiveDismissDisabled(model.sending)
        .presentationDetents([.large])
        .presentationBackground(colors.surface)
    }

    @ViewBuilder private var photoBlock: some View {
        if let photo = model.photo {
            if let problem = model.problem {
                DhInfoBanner(title: problemTitle(problem), description: String(localized: "claim.photo.rule"), warning: true)
                picker { Text("claim.pickOther").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                    .accessibilityIdentifier("claim.pickOther")
            } else {
                DhCard(style: .muted) {
                    HStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                        thumbnail(photo)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("claim.picked").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                            Text(verbatim: "\(photo.fileName) · \(formatMegabytes(photo.size))")
                                .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        picker { Text("claim.change").dhText(TeachHubTokens.Typo.buttonSmall).foregroundStyle(colors.secondary) }
                            .disabled(model.sending)
                    }
                }
            }
        } else {
            picker {
                DhCard(style: .muted) {
                    VStack(spacing: TeachHubTokens.Dimens.spacingInline) {
                        Image(systemName: "plus").font(.system(size: 24)).foregroundStyle(colors.onSurface)
                        Text("claim.pick").dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.secondary)
                        Text("claim.pick.hint").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, TeachHubTokens.Dimens.spacingContent)
                }
            }
            .accessibilityIdentifier("claim.pick")
        }
    }

    /// PhotosPicker, hoặc nút lấy `testReceipt` khi chạy UI test.
    private func picker<Label: View>(@ViewBuilder _ label: () -> Label) -> some View {
        Button {
            if let testReceipt { model.pick(testReceipt) } else { showPicker = true }
        } label: { label() }
        .buttonStyle(.plain)
    }

    private func thumbnail(_ photo: PickedFile) -> some View {
        let shape = RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius)
        return ZStack {
            shape.fill(colors.surfaceContainerHighest)
            if let image = UIImage(data: photo.data) {
                Image(uiImage: image).resizable().scaledToFill()
            }
        }
        .frame(width: 56, height: 56)
        .clipShape(shape)
        .accessibilityHidden(true)
    }

    private func problemTitle(_ p: ReceiptProblem) -> LocalizedStringKey {
        switch p {
        case .type: "claim.photo.type"
        case .tooLarge(let size): "claim.photo.tooLarge \(formatMegabytes(size))"
        }
    }

    private func errorKey(_ e: ClaimError) -> LocalizedStringKey {
        switch e {
        case .network: "claim.error.network"
        case .rateLimited: "claim.error.rateLimited"
        case .invalidPhoto: "claim.error.invalidPhoto"
        case .upload: "claim.error.upload"
        case .generic: "claim.error.generic"
        }
    }

    /// Đọc ảnh đã chọn. JPEG/PNG ≤ 10 MB gửi nguyên; HEIC và ảnh khác, ảnh quá lớn: vẽ lại (xoay theo EXIF), thu nhỏ, nén JPEG.
    /// Không đọc được: tệp rỗng để màn báo "Ảnh không được hỗ trợ" (H02).
    private static func load(_ item: PhotosPickerItem) async -> PickedFile? {
        guard let data = try? await item.loadTransferable(type: Data.self) else { return PickedFile(data: Data(), mimeType: "", fileName: "") }
        return receipt(from: data, type: item.supportedContentTypes.first)
    }

    /// Cạnh dài tối đa khi phải nén lại: đủ đọc chữ trên biên lai.
    private static let maxEdge: CGFloat = 2560

    static func receipt(from data: Data, type: UTType?) -> PickedFile {
        if data.count <= receiptMaxBytes, let type {
            if type.conforms(to: .jpeg) { return PickedFile(data: data, mimeType: "image/jpeg", fileName: "bien-lai.jpg") }
            if type.conforms(to: .png) { return PickedFile(data: data, mimeType: "image/png", fileName: "bien-lai.png") }
        }
        guard let image = UIImage(data: data) else { return PickedFile(data: Data(), mimeType: "", fileName: "") }
        let scale = min(1, maxEdge / max(image.size.width, image.size.height))
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let jpeg = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        return PickedFile(data: jpeg, mimeType: "image/jpeg", fileName: "bien-lai.jpg")
    }
}
