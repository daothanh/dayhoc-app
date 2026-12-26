import Foundation
import Observation

/// Dòng "Tài khoản nhận tiền".
enum PayoutRow: Equatable {
    case loading, missing, failed
    /// `bank` `nil` khi chưa tra được tên: hiện BIN.
    case primary(bank: String?, bin: String, last4: String)
}

/// [T15] Tab Thêm. Cùng ca kiểm thử với `MoreTest` bên Android.
@Observable @MainActor
final class MoreModel {
    /// `nil` và không `failed` = đang tải lần đầu.
    private(set) var plan: PlanView?
    private(set) var failed = false
    private(set) var payout = PayoutRow.loading

    private let load: () async throws -> PlanUsageDTO
    private let timeZone: TimeZone
    private let loadPayouts: () async throws -> [PayoutAccountDTO]
    private let loadBanks: () async throws -> [BankDTO]
    @ObservationIgnored private var loading = false
    @ObservationIgnored private var payoutTask: Task<Void, Never>?

    init(
        timeZone: TimeZone,
        loadPayouts: @escaping () async throws -> [PayoutAccountDTO],
        loadBanks: @escaping () async throws -> [BankDTO],
        load: @escaping () async throws -> PlanUsageDTO
    ) {
        self.timeZone = timeZone
        self.loadPayouts = loadPayouts
        self.loadBanks = loadBanks
        self.load = load
    }

    /// Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. Task riêng: rời tab rồi quay lại ngay không làm mất lần tải.
    func refresh() async {
        let payout = refreshPayout()
        await Task { await reload() }.value
        await payout.value
    }

    /// Vừa đổi ở T17 về thì lần tải cũ bị bỏ, không ghi đè.
    private func refreshPayout() -> Task<Void, Never> {
        payoutTask?.cancel()
        let task = Task {
            let row: PayoutRow
            do {
                if let primary = try await loadPayouts().first {
                    row = .primary(bank: bankShortName(try? await loadBanks(), primary.bankBin), bin: primary.bankBin, last4: last4(primary.accountNoMasked))
                } else {
                    row = .missing
                }
            } catch {
                row = .failed
            }
            if !Task.isCancelled { payout = row }
        }
        payoutTask = task
        return task
    }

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
