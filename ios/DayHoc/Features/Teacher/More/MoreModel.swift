import Foundation
import Observation

/// [T15] Tab Thêm. Cùng ca kiểm thử với `MoreTest` bên Android.
@Observable @MainActor
final class MoreModel {
    /// `nil` và không `failed` = đang tải lần đầu.
    private(set) var plan: PlanView?
    private(set) var failed = false

    private let load: () async throws -> PlanUsageDTO
    private let timeZone: TimeZone
    @ObservationIgnored private var loading = false

    init(timeZone: TimeZone, load: @escaping () async throws -> PlanUsageDTO) {
        self.timeZone = timeZone
        self.load = load
    }

    /// Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. Task riêng: rời tab rồi quay lại ngay không làm mất lần tải.
    func refresh() async { await Task { await reload() }.value }

    private func reload() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        failed = false
        do {
            plan = planView(try await load().plan, timeZone)
        } catch {
            failed = plan == nil
        }
    }
}
