import Foundation
import Observation

/// Trạng thái một cài đặt chung của tenant (T18, T19). `saved` `nil` = đang tải hoặc `failed`.
struct SettingState<T: Equatable & Sendable>: Equatable {
    /// Bản server đang giữ.
    var saved: T?
    /// Bản đang sửa.
    var draft: T?
    var failed = false
    var saving = false
    var error: SettingSaveError?
    /// Có lần gửi chưa rõ kết quả: sửa về như `saved` vẫn phải lưu lại, vì server có thể đã nhận bản khác.
    var unsure = false
    /// Vừa lưu xong bản này: màn báo rồi gọi `doneShown`.
    var done: T?

    var dirty: Bool { draft != saved || unsure }
}

/// Một cài đặt chung của tenant: tải, sửa trong form, lưu cả bản. Dùng cho T18 và T19.
/// Cùng ca kiểm thử với `SettingsTest` bên Android.
@Observable @MainActor
final class SettingModel<T: Equatable & Sendable> {
    var state = SettingState<T>()

    @ObservationIgnored private let load: () async throws -> T
    @ObservationIgnored private let saveValue: (T) async throws -> T
    @ObservationIgnored private var loading = false
    /// Tăng mỗi lần lưu: lượt tải bắt đầu trước đó về muộn thì bỏ.
    @ObservationIgnored private var generation = 0

    init(load: @escaping () async throws -> T, save: @escaping (T) async throws -> T) {
        self.load = load
        self.saveValue = save
    }

    /// Mỗi lần màn hiện, và Thử lại. Đang sửa hoặc đang lưu thì giữ nguyên.
    /// shortcut: hai máy cùng sửa thì bản lưu sau thắng, cần `If-Match` ở server khi có báo nhầm.
    func refresh() async {
        if loading || state.dirty || state.saving { return }
        state.failed = false
        loading = true
        let started = generation
        do {
            let value = try await load()
            guard started == generation else { return }
            if !state.dirty && !state.saving {
                state.saved = value
                state.draft = value
            }
        } catch {
            guard started == generation else { return }
            state.failed = state.saved == nil
        }
        loading = false
    }

    func edit(_ change: (T) -> T) {
        guard !state.saving, let draft = state.draft else { return }
        state.draft = change(draft)
        state.error = nil
    }

    func save() async {
        guard let draft = state.draft, !state.saving, state.dirty else { return }
        generation += 1
        loading = false
        state.saving = true
        state.error = nil
        do {
            let saved = try await saveValue(draft)
            state.saved = saved
            state.draft = saved
            state.saving = false
            state.unsure = false
            state.done = saved
        } catch let e {
            let error = saveError(e as? APIError ?? APIError(kind: .invalidResponse))
            state.saving = false
            state.error = error
            state.unsure = state.unsure || error == .unknown
        }
    }

    func doneShown() { state.done = nil }
}

extension SettingModel where T == DunningSettingsDTO {
    func setEnabled(_ on: Bool) { edit { var c = $0; c.enabled = on; return c } }

    func add(_ offset: Int) {
        edit { c in
            var c = c
            if c.offsetsDays.count >= maxOffsets || c.offsetsDays.contains(offset) { return c }
            c.offsetsDays = (c.offsetsDays + [offset]).sorted()
            return c
        }
    }

    func remove(_ offset: Int) {
        edit { c in
            var c = c
            if c.offsetsDays.count <= 1 { return c }
            c.offsetsDays.removeAll { $0 == offset }
            return c
        }
    }
}

/// T18b: nội dung email do server dựng.
struct PreviewState: Equatable, Identifiable {
    let offset: Int
    var body: DunningPreviewDTO?
    var failed = false
    var id: Int { offset }
}

/// Bản xem trước mốc nhắc (T18b); tách khỏi `SettingModel` để mốc sau không bị mốc trước về muộn đè.
@Observable @MainActor
final class DunningPreviewModel {
    private(set) var preview: PreviewState?
    @ObservationIgnored private let load: (Int) async throws -> DunningPreviewDTO
    @ObservationIgnored private var task: Task<Void, Never>?

    init(load: @escaping (Int) async throws -> DunningPreviewDTO) {
        self.load = load
    }

    func open(_ offset: Int) {
        task?.cancel()
        preview = PreviewState(offset: offset)
        task = Task { [weak self] in await self?.loadPreview(offset) }
    }

    func close() {
        task?.cancel()
        preview = nil
    }

    private func loadPreview(_ offset: Int) async {
        do {
            let body = try await load(offset)
            guard !Task.isCancelled else { return }
            preview = PreviewState(offset: offset, body: body)
        } catch {
            guard !Task.isCancelled else { return }
            preview = PreviewState(offset: offset, failed: true)
        }
    }
}
