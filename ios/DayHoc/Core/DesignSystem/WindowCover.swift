import SwiftUI

extension View {
    /// Phủ kín bằng một cửa sổ riêng: màn, sheet và form đang mở bên dưới giữ nguyên. `fullScreenCover` thì SwiftUI đóng mất sheet đang mở.
    /// Nội dung không thừa hưởng environment của nơi gọi, chỉ có `dhTheme`. `level` lớn hơn thì nằm trên; `clear` để hộp thoại thấy màn bên dưới.
    func windowCover<Cover: View>(
        isPresented: Bool, level: CGFloat = 1, clear: Bool = false, onDismiss: @escaping () -> Void = {}, @ViewBuilder content: () -> Cover
    ) -> some View {
        background(WindowCover(isPresented: isPresented, level: level, clear: clear, onDismiss: onDismiss, content: content()))
    }
}

private struct WindowCover<Cover: View>: UIViewRepresentable {
    let isPresented: Bool
    let level: CGFloat
    let clear: Bool
    let onDismiss: () -> Void
    let content: Cover

    @MainActor
    final class Coordinator {
        /// Bản mới nhất của màn gọi.
        var cover: WindowCover?
        private var window: UIWindow?
        private var host: UIHostingController<AnyView>?
        private weak var previous: UIWindow?

        /// `scene` `nil` khi màn gọi đang bị màn đẩy khác che.
        func sync(_ scene: UIWindowScene?) {
            guard let cover else { return }
            guard cover.isPresented else { return close(animated: true) }
            let root = AnyView(cover.content.dhTheme())
            if let host {
                host.rootView = root
                return
            }
            guard let scene = scene ?? UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
            let host = UIHostingController(rootView: root)
            host.modalPresentationStyle = .fullScreen
            if cover.clear {
                host.modalPresentationStyle = .overFullScreen
                host.modalTransitionStyle = .crossDissolve
                host.view.backgroundColor = .clear
            }
            let window = UIWindow(windowScene: scene)
            window.windowLevel = .normal + cover.level
            window.accessibilityViewIsModal = true
            window.rootViewController = UIViewController()
            // Bàn phím và ô đang gõ bên dưới trở lại khi cửa sổ này đóng.
            previous = scene.keyWindow
            window.makeKeyAndVisible()
            window.rootViewController?.present(host, animated: true)
            self.window = window
            self.host = host
        }

        func close(animated: Bool) {
            guard let window, let host, let cover else { return }
            self.window = nil
            self.host = nil
            let done = { [previous] in
                // Cửa sổ trước có thể vừa đóng (đổi vai trò gỡ màn Thông báo phủ): trả phím cho cửa sổ còn hiện.
                if window.isKeyWindow {
                    let next = previous?.isHidden == false ? previous : window.windowScene?.windows.first { $0 !== window && !$0.isHidden }
                    next?.makeKey()
                }
                window.isHidden = true
                // Gỡ hẳn, kể cả sheet đang mở trên đó: UIKit còn giữ cửa sổ một lúc, dữ liệu và dấu chưa lưu của phiên cũ thì không được ở lại.
                window.rootViewController?.dismiss(animated: false)
                host.rootView = AnyView(EmptyView())
                window.rootViewController = nil
                cover.onDismiss()
            }
            // Gọi ở gốc để đóng cả sheet đang mở trong cửa sổ; gọi ở `host` thì chỉ đóng sheet.
            if animated, !host.isBeingPresented, let root = window.rootViewController {
                root.dismiss(animated: true, completion: done)
            } else {
                done()
            }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }
    func makeUIView(context: Context) -> UIView { UIView() }

    /// Mở, đóng cửa sổ sau lượt dựng giao diện này: đổi cửa sổ nhận phím làm đổi state giữa lượt.
    func updateUIView(_ view: UIView, context: Context) {
        let coordinator = context.coordinator
        coordinator.cover = self
        DispatchQueue.main.async { coordinator.sync(view.window?.windowScene) }
    }

    /// Màn gọi bị bỏ (đăng xuất, đổi vai trò).
    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        DispatchQueue.main.async {
            coordinator.close(animated: false)
            coordinator.cover = nil
        }
    }
}
