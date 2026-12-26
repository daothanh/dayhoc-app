import SwiftUI
import Testing
import UIKit
@testable import DayHoc

/// Chỉ có ở iOS (Android dùng `Dialog`): cửa sổ phủ phải gỡ hết nội dung khi màn gọi bị bỏ (hết phiên, đổi vai trò).
@MainActor
struct WindowCoverTests {
    private final class Model {}

    private struct Caller: View {
        let model: Model
        let sheet: Bool

        var body: some View {
            Color.clear.windowCover(isPresented: true) { Content(model: model, sheet: sheet) }
        }
    }

    private struct Content: View {
        let model: Model
        let sheet: Bool

        var body: some View {
            Text(verbatim: "\(ObjectIdentifier(model).hashValue)")
                .reportUnsaved(true, saving: false, .absence)
                .sheet(isPresented: .constant(sheet)) { Text(verbatim: "sheet").reportUnsaved(false, saving: true) }
        }
    }

    private func wait(_ done: () -> Bool) async throws -> Bool {
        for _ in 0..<100 where !done() { try await Task.sleep(for: .milliseconds(50)) }
        return done()
    }

    @Test(arguments: [false, true])
    func droppingTheCallerReleasesTheContent(sheet: Bool) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let changes = UnsavedChanges.shared
        weak var model: Model?
        let window = UIWindow(windowScene: scene)
        do {
            let made = Model()
            model = made
            window.rootViewController = UIHostingController(rootView: Caller(model: made, sheet: sheet))
        }
        window.isHidden = false
        #expect(try await wait { changes.prompt == .absence && changes.saving == sheet }, "cửa sổ đã mở")
        // Qua hết hoạt ảnh mở.
        try await Task.sleep(for: .seconds(1.5))

        window.rootViewController = nil

        #expect(try await wait { changes.prompt == nil && !changes.saving }, "dấu phải hết")
        #expect(try await wait { model == nil }, "model của tài khoản trước phải được bỏ")
        window.isHidden = true
    }
}
