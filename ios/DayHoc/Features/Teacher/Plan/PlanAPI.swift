import Foundation

/// Nguồn gói của tenant; test thay bằng bản giả.
protocol PlanService: Sendable {
    func usage() async throws -> PlanUsageDTO
    func startTrial(key: String) async throws -> PlanUsageDTO
}

struct PlanAPI: PlanService {
    let api: APIClient

    func usage() async throws -> PlanUsageDTO { try await api.request("GET", "plan-usage") }

    func startTrial(key: String) async throws -> PlanUsageDTO {
        try await api.request("POST", "subscription/trial", headers: ["Idempotency-Key": key])
    }
}

enum TrialResult: Equatable {
    /// Đang là Pro hoặc đang thử, kể cả khi máy khác vừa bật.
    case active(PlanUsageDTO)
    case used(PlanUsageDTO?)
    case stale(PlanUsageDTO?)
    case failed(TrialProblem)
}

/// Đọc gói và bật dùng thử; mỗi màn một bản, giữ khóa của lệnh bật thử tới khi rõ kết quả. `onPro`: vừa có Pro.
@MainActor
final class PlanClient {
    private let api: any PlanService
    private let onPro: () -> Void
    private let keys = IdempotencyKeys()
    private let sleep: (Duration) async throws -> Void
    /// Có lần bật thử mất phản hồi.
    private(set) var unsure = false

    init(
        api: any PlanService,
        onPro: @escaping () -> Void = {},
        sleep: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        self.api = api
        self.onPro = onPro
        self.sleep = sleep
    }

    func usage() async throws -> PlanUsageDTO { try await api.usage() }

    /// `onWait`: server đang xử lý lần trước, app tự gửi lại.
    func startTrial(onWait: @escaping () -> Void = {}) async -> TrialResult {
        var unsent = false
        do {
            return active(
                try await keys.run("trial", "trial") { key in
                    try await self.waitInProgress(onWait: {
                        self.unsure = true
                        onWait()
                    }) {
                        do {
                            return try await self.api.startTrial(key: key)
                        } catch let e as APIError {
                            unsent = e.neverLeftDevice
                            throw e
                        }
                    }
                }
            )
        } catch let e as APIError {
            let http = e.kind == .http ? e : nil
            if http?.status == 429 { return .failed(.rateLimited) }
            if http?.status == 401 { return .failed(.failed) }
            if e.retryable {
                unsure = unsure || !unsent
                return .failed(unsure ? .unsure : .offline)
            }
            unsure = false
            return await refused(http?.code)
        } catch {
            // Không phải `APIError` (vd hủy giữa chừng): không rõ đã gửi chưa, giữ khóa như lỗi retryable.
            unsure = unsure || !unsent
            return .failed(.unsure)
        }
    }

    private func refused(_ code: String?) async -> TrialResult {
        if code != "CONFLICT_STALE" && code != "TRIAL_ALREADY_USED" { return .failed(.failed) }
        let now = try? await usage()
        if let now, now.isPro { return active(now) }
        if code == "TRIAL_ALREADY_USED" { return .used(now) }
        return .stale(now)
    }

    private func active(_ usage: PlanUsageDTO) -> TrialResult {
        unsure = false
        onPro()
        return .active(usage)
    }

    /// Server đang xử lý lần gửi trước (`IDEMPOTENCY_IN_PROGRESS`): đợi rồi gửi lại cùng khóa.
    func waitInProgress<T: Sendable>(onWait: () -> Void = {}, call: () async throws -> T) async throws -> T {
        for _ in 0..<Self.busyRetries {
            do {
                return try await call()
            } catch let e as APIError {
                if e.code != "IDEMPOTENCY_IN_PROGRESS" { throw e }
                onWait()
                try await sleep(.seconds(Self.busyWaitSeconds))
            }
        }
        return try await call()
    }

    private static let busyRetries = 3
    private static let busyWaitSeconds: Int64 = 2
}
