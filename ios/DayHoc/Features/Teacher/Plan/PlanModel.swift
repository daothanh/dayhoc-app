import Foundation
import Observation

/// [T14] Gói của bạn. Cùng ca kiểm thử với `PlanViewModelTest` bên Android.
@Observable @MainActor
final class PlanModel {
    /// `nil` và không `error` = đang tải lần đầu.
    private(set) var plan: PlanView?
    private(set) var error: PlanLoadError?
    private(set) var refreshing = false
    private(set) var starting = false
    private(set) var problem: TrialProblem?
    /// Vừa bật dùng thử: số ngày còn lại, báo một lần.
    private(set) var started: Int?

    private let client: PlanClient
    let timeZone: TimeZone
    @ObservationIgnored private var loading = false
    /// Tăng mỗi khi có lựa chọn mới; lượt tải cũ về muộn bị bỏ.
    @ObservationIgnored private var generation = 0

    init(client: PlanClient, timeZone: TimeZone) {
        self.client = client
        self.timeZone = timeZone
    }

    /// Tải lỗi thì bỏ cả số cũ: không để số cũ trông như số mới.
    func refresh() async {
        guard !loading, !starting else { return }
        loading = true
        generation += 1
        let gen = generation
        // Bật thử giữa chừng thì lượt này đã bị bỏ, cờ thuộc lượt sau.
        defer {
            if gen == generation {
                loading = false
                refreshing = false
            }
        }
        refreshing = plan != nil
        error = nil
        do {
            let usage = try await client.usage()
            try Task.checkCancellation()
            guard gen == generation else { return }
            plan = planView(usage)
            problem = nil
        } catch {
            guard !Task.isCancelled, gen == generation else { return }
            plan = nil
            problem = nil
            self.error = Self.loadError(error)
        }
    }

    func startTrial() async {
        guard !starting, plan?.canTry == true else { return }
        generation += 1
        loading = false
        starting = true
        refreshing = false
        problem = nil
        let result = await client.startTrial { [weak self] in self?.problem = .inProgress }
        await finishTrial(result)
    }

    func startedShown() { started = nil }

    private func finishTrial(_ result: TrialResult) async {
        switch result {
        case .active(let usage):
            let view = planView(usage)
            starting = false
            plan = view
            error = nil
            problem = nil
            refreshing = false
            started = view.kind == .trial ? view.daysLeft : nil
        case .used(let usage):
            starting = false
            plan = usage.map(planView) ?? plan?.withoutTrial()
            error = nil
            problem = nil
            refreshing = false
        case .stale(let usage):
            starting = false
            plan = usage.map(planView)
            error = nil
            refreshing = false
            problem = usage == nil ? nil : .changed
            if usage == nil { await refresh() }
        case .failed(let problem):
            starting = false
            self.problem = problem
            refreshing = false
        }
    }

    private static func loadError(_ e: any Error) -> PlanLoadError {
        let api = e as? APIError
        return api?.kind == .offline || api?.kind == .timeout ? .offline : .other
    }
}
